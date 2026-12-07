package desktop.data

import com.prism.music.data.db.SongDao
import com.prism.music.data.db.toEntity
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Outcome of a library edit action (like, playlist add/remove/create/rename/delete). */
sealed interface LibraryActionResult {
    data class Done(val message: String? = null) : LibraryActionResult
    data class Created(val playlistId: String, val message: String? = null) : LibraryActionResult
    data object SignInRequired : LibraryActionResult
    data class Failed(val message: String) : LibraryActionResult
}

/**
 * Write endpoints on YouTube Music used by [YouTubeLibraryActions].
 * Split into an interface so unit tests can drive the real optimistic-update / rollback logic
 * against a fake remote without touching the network.
 */
interface LibraryRemote {
    suspend fun like(videoId: String, liked: Boolean)
    suspend fun addToPlaylist(playlistId: String, videoId: String): Boolean
    suspend fun createPlaylist(title: String, videoIds: List<String>): String?
    suspend fun editPlaylist(playlistId: String, title: String)
    suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String?)
    suspend fun deletePlaylist(playlistId: String)
}

/** Live [LibraryRemote] backed by Prism's shared [YouTubeMusic] InnerTube client. */
class YouTubeLibraryRemote(private val ytm: YouTubeMusic) : LibraryRemote {
    override suspend fun like(videoId: String, liked: Boolean) = ytm.like(videoId, liked)
    override suspend fun addToPlaylist(playlistId: String, videoId: String): Boolean = ytm.addToPlaylist(playlistId, videoId)
    override suspend fun createPlaylist(title: String, videoIds: List<String>): String? = ytm.createPlaylist(title, videoIds)
    override suspend fun editPlaylist(playlistId: String, title: String) = ytm.editPlaylist(playlistId, title = title)
    override suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String?) =
        ytm.removeFromPlaylist(playlistId, videoId, setVideoId)
    override suspend fun deletePlaylist(playlistId: String) = ytm.deletePlaylist(playlistId)
}

/**
 * Desktop library editing contract: likes and playlists backed by YouTube Music as shared truth
 * and the local Room database for instant live liked state.
 */
interface LibraryActions {
    /** Live set of liked song IDs (from the local database). */
    val likedIds: StateFlow<Set<String>>

    /** Increments whenever a playlist is created, renamed, or deleted so sidebar and Library refresh. */
    val playlistsVersion: StateFlow<Int>

    suspend fun setLiked(song: Song, liked: Boolean): LibraryActionResult
    suspend fun toggleLike(song: Song): LibraryActionResult = setLiked(song, song.id !in likedIds.value)
    suspend fun addToPlaylist(playlistId: String, song: Song): LibraryActionResult
    suspend fun createPlaylist(title: String, firstSong: Song? = null): LibraryActionResult
    suspend fun removeFromPlaylist(playlistId: String, song: Song, setVideoId: String?): LibraryActionResult
    suspend fun renamePlaylist(playlistId: String, title: String): LibraryActionResult
    suspend fun deletePlaylist(playlistId: String): LibraryActionResult

    /** Seeds liked songs fetched from YouTube's library into the local database. */
    suspend fun seedLikedFromRemote(songs: List<Song>) {}
}

/**
 * Real [LibraryActions] implementation:
 * - Every mutation requires sign-in (returns [LibraryActionResult.SignInRequired] when signed out).
 * - Likes write to [SongDao] immediately, then send to YouTube; if YouTube refuses, the DB flag
 *   is put back to its prior value and a short failure message is returned.
 * - Playlist create/rename/delete bump [playlistsVersion] so UI surfaces refresh.
 */
class YouTubeLibraryActions(
    private val remote: LibraryRemote,
    private val songDao: SongDao?,
    private val isSignedIn: () -> Boolean,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val now: () -> Long = System::currentTimeMillis,
) : LibraryActions {

    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())
    override val likedIds: StateFlow<Set<String>> = _likedIds.asStateFlow()

    private val _playlistsVersion = MutableStateFlow(0)
    override val playlistsVersion: StateFlow<Int> = _playlistsVersion.asStateFlow()

    init {
        if (songDao != null) {
            scope.launch {
                songDao.likedIdsFlow().collect { ids ->
                    _likedIds.value = ids.toSet()
                }
            }
        }
    }

    override suspend fun setLiked(song: Song, liked: Boolean): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        if (song.isRss) return LibraryActionResult.Failed("Podcast episodes can't be liked")

        val prior = withContext(Dispatchers.IO) { songDao?.get(song.id) }
        val wasLiked = prior?.liked ?: (song.id in _likedIds.value)
        val prevLikedAt = prior?.likedAt ?: 0L
        val timestamp = if (liked) now() else 0L

        // Optimistic update: DB + live flow at once.
        withContext(Dispatchers.IO) {
            songDao?.upsert(song.toEntity(prior).copy(liked = liked, likedAt = timestamp))
        }
        _likedIds.update { if (liked) it + song.id else it - song.id }

        return try {
            withContext(Dispatchers.IO) { remote.like(song.id, liked) }
            LibraryActionResult.Done()
        } catch (e: Exception) {
            // Roll back DB and live flow when YouTube refuses.
            withContext(Dispatchers.IO) {
                songDao?.setLiked(song.id, wasLiked, prevLikedAt)
            }
            _likedIds.update { if (wasLiked) it + song.id else it - song.id }
            LibraryActionResult.Failed(if (liked) "Couldn't like song" else "Couldn't remove like")
        }
    }

    override suspend fun addToPlaylist(playlistId: String, song: Song): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        return try {
            val added = withContext(Dispatchers.IO) { remote.addToPlaylist(playlistId, song.id) }
            LibraryActionResult.Done(if (added) "Added to playlist" else "Already in playlist")
        } catch (e: Exception) {
            LibraryActionResult.Failed("Couldn't add to playlist")
        }
    }

    override suspend fun createPlaylist(title: String, firstSong: Song?): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return LibraryActionResult.Failed("Enter a playlist name")
        return try {
            val ids = listOfNotNull(firstSong?.id)
            val createdId = withContext(Dispatchers.IO) { remote.createPlaylist(trimmed, ids) }
            if (createdId.isNullOrBlank()) {
                LibraryActionResult.Failed("Couldn't create playlist")
            } else {
                _playlistsVersion.update { it + 1 }
                LibraryActionResult.Created(createdId, "Playlist created")
            }
        } catch (e: Exception) {
            LibraryActionResult.Failed("Couldn't create playlist")
        }
    }

    override suspend fun removeFromPlaylist(playlistId: String, song: Song, setVideoId: String?): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        return try {
            withContext(Dispatchers.IO) { remote.removeFromPlaylist(playlistId, song.id, setVideoId) }
            LibraryActionResult.Done("Removed from playlist")
        } catch (e: Exception) {
            LibraryActionResult.Failed("Couldn't remove from playlist")
        }
    }

    override suspend fun renamePlaylist(playlistId: String, title: String): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return LibraryActionResult.Failed("Enter a playlist name")
        return try {
            withContext(Dispatchers.IO) { remote.editPlaylist(playlistId, trimmed) }
            _playlistsVersion.update { it + 1 }
            LibraryActionResult.Done("Playlist renamed")
        } catch (e: Exception) {
            LibraryActionResult.Failed("Couldn't rename playlist")
        }
    }

    override suspend fun deletePlaylist(playlistId: String): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        return try {
            withContext(Dispatchers.IO) { remote.deletePlaylist(playlistId) }
            _playlistsVersion.update { it + 1 }
            LibraryActionResult.Done("Playlist deleted")
        } catch (e: Exception) {
            LibraryActionResult.Failed("Couldn't delete playlist")
        }
    }

    override suspend fun seedLikedFromRemote(songs: List<Song>) {
        if (!isSignedIn() || songDao == null || songs.isEmpty()) return
        withContext(Dispatchers.IO) {
            val baseTime = now()
            val existing = songs.map { it.id }.chunked(500).flatMap { songDao.getAll(it) }.associateBy { it.id }
            songDao.upsertAll(
                songs.mapIndexed { idx, song ->
                    song.toEntity(existing[song.id]).copy(liked = true, likedAt = baseTime - idx)
                },
            )
        }
    }
}

/**
 * In-memory fake [LibraryActions] for UI tests and previews. Never touches the network.
 */
class FakeLibraryActions(
    var signedIn: Boolean = true,
    initialLikedIds: Set<String> = emptySet(),
    var failMessage: String? = null,
    private val onCreated: ((id: String, title: String, firstSong: Song?) -> Unit)? = null,
    private val onRenamed: ((id: String, title: String) -> Unit)? = null,
    private val onDeleted: ((id: String) -> Unit)? = null,
) : LibraryActions {

    private val _likedIds = MutableStateFlow(initialLikedIds)
    override val likedIds: StateFlow<Set<String>> = _likedIds.asStateFlow()

    private val _playlistsVersion = MutableStateFlow(0)
    override val playlistsVersion: StateFlow<Int> = _playlistsVersion.asStateFlow()

    val likeCalls = mutableListOf<Pair<String, Boolean>>()
    val addCalls = mutableListOf<Pair<String, String>>()
    val createCalls = mutableListOf<Pair<String, String?>>()
    val removeCalls = mutableListOf<Triple<String, String, String?>>()
    val renameCalls = mutableListOf<Pair<String, String>>()
    val deleteCalls = mutableListOf<String>()

    private var nextPlaylistNum = 1

    fun setExternalLikedIds(ids: Set<String>) {
        _likedIds.value = ids
    }

    override suspend fun setLiked(song: Song, liked: Boolean): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        failMessage?.let { return LibraryActionResult.Failed(it) }
        likeCalls += song.id to liked
        _likedIds.update { if (liked) it + song.id else it - song.id }
        return LibraryActionResult.Done()
    }

    override suspend fun addToPlaylist(playlistId: String, song: Song): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        failMessage?.let { return LibraryActionResult.Failed(it) }
        addCalls += playlistId to song.id
        return LibraryActionResult.Done("Added to playlist")
    }

    override suspend fun createPlaylist(title: String, firstSong: Song?): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return LibraryActionResult.Failed("Enter a playlist name")
        failMessage?.let { return LibraryActionResult.Failed(it) }
        val id = "PL_FAKE_${nextPlaylistNum++}"
        createCalls += trimmed to firstSong?.id
        onCreated?.invoke(id, trimmed, firstSong)
        _playlistsVersion.update { it + 1 }
        return LibraryActionResult.Created(id, "Playlist created")
    }

    override suspend fun removeFromPlaylist(playlistId: String, song: Song, setVideoId: String?): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        failMessage?.let { return LibraryActionResult.Failed(it) }
        removeCalls += Triple(playlistId, song.id, setVideoId)
        return LibraryActionResult.Done("Removed from playlist")
    }

    override suspend fun renamePlaylist(playlistId: String, title: String): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return LibraryActionResult.Failed("Enter a playlist name")
        failMessage?.let { return LibraryActionResult.Failed(it) }
        renameCalls += playlistId to trimmed
        onRenamed?.invoke(playlistId, trimmed)
        _playlistsVersion.update { it + 1 }
        return LibraryActionResult.Done("Playlist renamed")
    }

    override suspend fun deletePlaylist(playlistId: String): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        failMessage?.let { return LibraryActionResult.Failed(it) }
        deleteCalls += playlistId
        onDeleted?.invoke(playlistId)
        _playlistsVersion.update { it + 1 }
        return LibraryActionResult.Done("Playlist deleted")
    }
}
