package desktop.data

import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

private class RecordingLibraryRemote : LibraryRemote {
    val likes = mutableListOf<Pair<String, Boolean>>()
    val adds = mutableListOf<Pair<String, String>>()
    val creates = mutableListOf<Pair<String, List<String>>>()
    val edits = mutableListOf<Pair<String, String>>()
    val removes = mutableListOf<Triple<String, String, String?>>()
    val deletes = mutableListOf<String>()

    var onLike: suspend (String, Boolean) -> Unit = { _, _ -> }
    var onAdd: suspend (String, String) -> Boolean = { _, _ -> true }
    var onCreate: suspend (String, List<String>) -> String? = { _, _ -> "PL_NEW_1" }
    var onEdit: suspend (String, String) -> Unit = { _, _ -> }
    var onRemove: suspend (String, String, String?) -> Unit = { _, _, _ -> }
    var onDelete: suspend (String) -> Unit = { _ -> }

    override suspend fun like(videoId: String, liked: Boolean) {
        likes += videoId to liked
        onLike(videoId, liked)
    }

    override suspend fun addToPlaylist(playlistId: String, videoId: String): Boolean {
        adds += playlistId to videoId
        return onAdd(playlistId, videoId)
    }

    override suspend fun createPlaylist(title: String, videoIds: List<String>): String? {
        creates += title to videoIds
        return onCreate(title, videoIds)
    }

    override suspend fun editPlaylist(playlistId: String, title: String) {
        edits += playlistId to title
        onEdit(playlistId, title)
    }

    override suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String?) {
        removes += Triple(playlistId, videoId, setVideoId)
        onRemove(playlistId, videoId, setVideoId)
    }

    override suspend fun deletePlaylist(playlistId: String) {
        deletes += playlistId
        onDelete(playlistId)
    }
}

class LibraryActionsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val song1 = Song("vid_1", "Signal Drift", listOf(ArtistRef("Lumen Bay")), durationSec = 204)
    private val song2 = Song("vid_2", "Night Harbor", listOf(ArtistRef("Coastline")), durationSec = 188)

    private fun openDb(): DesktopDatabase = DesktopDatabase.open(File(tmp.newFolder("db"), "prism.db"))

    @Test
    fun likeUpdatesDatabaseOptimisticallyBeforeRemoteCompletes() = runBlocking {
        val db = openDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val remote = RecordingLibraryRemote()
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            remote.onLike = { _, _ ->
                started.complete(Unit)
                finish.await()
            }
            val actions = YouTubeLibraryActions(remote, db.db.songs(), isSignedIn = { true }, scope = scope, now = { 10_000L })

            val job = async { actions.setLiked(song1, true) }
            started.await()

            // Before YouTube responds, the DB and live flow already reflect the like.
            assertTrue(db.db.songs().get(song1.id)?.liked == true)
            assertTrue(song1.id in actions.likedIds.value)

            finish.complete(Unit)
            val result = job.await()
            assertTrue(result is LibraryActionResult.Done)
            assertEquals(listOf(song1.id to true), remote.likes)
            assertTrue(db.db.songs().get(song1.id)?.liked == true)
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun likeRollsBackDatabaseAndFlowWhenRemoteFails() = runBlocking {
        val db = openDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val remote = RecordingLibraryRemote().apply {
                onLike = { _, _ -> throw IOException("YouTube refused") }
            }
            val actions = YouTubeLibraryActions(remote, db.db.songs(), isSignedIn = { true }, scope = scope, now = { 20_000L })

            val result = actions.setLiked(song1, true)

            assertTrue(result is LibraryActionResult.Failed)
            assertEquals("Couldn't like song", (result as LibraryActionResult.Failed).message)
            assertFalse(db.db.songs().get(song1.id)?.liked == true)
            assertFalse(song1.id in actions.likedIds.value)
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun unlikeRollsBackToLikedWhenRemoteFails() = runBlocking {
        val db = openDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val remote = RecordingLibraryRemote()
            val actions = YouTubeLibraryActions(remote, db.db.songs(), isSignedIn = { true }, scope = scope, now = { 5_000L })
            assertTrue(actions.setLiked(song1, true) is LibraryActionResult.Done)

            remote.onLike = { _, _ -> throw IOException("Network error") }
            val result = actions.setLiked(song1, false)

            assertTrue(result is LibraryActionResult.Failed)
            assertEquals("Couldn't remove like", (result as LibraryActionResult.Failed).message)
            val row = db.db.songs().get(song1.id)
            assertTrue(row?.liked == true)
            assertEquals(5_000L, row?.likedAt)
            assertTrue(song1.id in actions.likedIds.value)
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun removeFromPlaylistUsesSetVideoId() = runBlocking {
        val remote = RecordingLibraryRemote()
        val actions = YouTubeLibraryActions(remote, songDao = null, isSignedIn = { true })

        val result = actions.removeFromPlaylist("PL_MINE", song1, "SET_SLOT_99")

        assertTrue(result is LibraryActionResult.Done)
        assertEquals(listOf(Triple("PL_MINE", song1.id, "SET_SLOT_99")), remote.removes)
    }

    @Test
    fun createPlaylistReturnsNewIdAndRefreshesList() = runBlocking {
        val remote = RecordingLibraryRemote().apply {
            onCreate = { _, _ -> "PL_CREATED_42" }
        }
        val actions = YouTubeLibraryActions(remote, songDao = null, isSignedIn = { true })
        val beforeVersion = actions.playlistsVersion.value

        val result = actions.createPlaylist("  Road Trip  ", firstSong = song1)

        assertTrue(result is LibraryActionResult.Created)
        assertEquals("PL_CREATED_42", (result as LibraryActionResult.Created).playlistId)
        assertEquals(listOf("Road Trip" to listOf(song1.id)), remote.creates)
        assertEquals(beforeVersion + 1, actions.playlistsVersion.value)
    }

    @Test
    fun renameAndDeletePlaylistBumpPlaylistsVersion() = runBlocking {
        val remote = RecordingLibraryRemote()
        val actions = YouTubeLibraryActions(remote, songDao = null, isSignedIn = { true })

        assertTrue(actions.renamePlaylist("PL_1", "Late Drive") is LibraryActionResult.Done)
        assertEquals(1, actions.playlistsVersion.value)
        assertEquals(listOf("PL_1" to "Late Drive"), remote.edits)

        assertTrue(actions.deletePlaylist("PL_1") is LibraryActionResult.Done)
        assertEquals(2, actions.playlistsVersion.value)
        assertEquals(listOf("PL_1"), remote.deletes)
    }

    @Test
    fun signedOutDoesNothingAndAsksForSignIn() = runBlocking {
        val db = openDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val remote = RecordingLibraryRemote()
            val actions = YouTubeLibraryActions(remote, db.db.songs(), isSignedIn = { false }, scope = scope)

            assertEquals(LibraryActionResult.SignInRequired, actions.setLiked(song1, true))
            assertEquals(LibraryActionResult.SignInRequired, actions.addToPlaylist("PL_1", song1))
            assertEquals(LibraryActionResult.SignInRequired, actions.createPlaylist("Mix", song1))
            assertEquals(LibraryActionResult.SignInRequired, actions.removeFromPlaylist("PL_1", song1, "SET_1"))
            assertEquals(LibraryActionResult.SignInRequired, actions.renamePlaylist("PL_1", "Renamed"))
            assertEquals(LibraryActionResult.SignInRequired, actions.deletePlaylist("PL_1"))

            assertTrue(remote.likes.isEmpty())
            assertTrue(remote.adds.isEmpty())
            assertTrue(remote.creates.isEmpty())
            assertTrue(remote.removes.isEmpty())
            assertTrue(remote.edits.isEmpty())
            assertTrue(remote.deletes.isEmpty())
            assertEquals(null, db.db.songs().get(song1.id))
            assertEquals(0, actions.playlistsVersion.value)
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun seedLikedFromRemotePopulatesDatabaseAndFlow() = runBlocking {
        val db = openDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val remote = RecordingLibraryRemote()
            val actions = YouTubeLibraryActions(remote, db.db.songs(), isSignedIn = { true }, scope = scope, now = { 50_000L })

            actions.seedLikedFromRemote(listOf(song1, song2))

            val ids = withTimeout(5_000) {
                actions.likedIds.first { song1.id in it && song2.id in it }
            }
            assertTrue(song1.id in ids)
            assertTrue(song2.id in ids)
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
