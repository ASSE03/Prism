package desktop.foryou

import android.content.FilePrefsContext
import com.prism.music.data.db.GenreEntity
import com.prism.music.data.db.MetaDao
import com.prism.music.data.db.MotionArtEntity
import com.prism.music.data.foryou.Discover
import com.prism.music.data.foryou.Discovery
import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.foryou.ForYou
import com.prism.music.data.foryou.GenreSource
import com.prism.music.data.foryou.Mix
import com.prism.music.data.foryou.MixMaker
import com.prism.music.data.foryou.RecFeedback
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.meta.MetaRepository
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.Related
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import desktop.data.DesktopDatabase
import desktop.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** What Home and the mix page see of Made for you. */
interface ForYouHome {
    /** Made for you (the time-of-day mix first, then the Daily Mixes); null until first read, empty when there are none. */
    val mixes: StateFlow<List<Mix>?>
    /** New to you and Deep cuts, by id. */
    val discovered: StateFlow<Map<String, Mix>>
    /** Whether New to you and Deep cuts are on Home: on the phone only once Customize Home adds them (off at first). */
    val discoverOnHome: Boolean
    /** Home came into view: what's saved shows at once, and what's due is made (off the UI thread). */
    fun onHomeShown()
    suspend fun mix(id: String): Mix?

    /** Nothing at all (tests of other pages, no database). */
    object None : ForYouHome {
        override val mixes: StateFlow<List<Mix>?> = MutableStateFlow(emptyList())
        override val discovered: StateFlow<Map<String, Mix>> = MutableStateFlow(emptyMap())
        override val discoverOnHome = false
        override fun onHomeShown() {}
        override suspend fun mix(id: String): Mix? = null
    }
}

/**
 * Made for you and radio on the desktop, put together: the mixes ([ForYou], [Discover]), their feedback and exclusions
 * (kept in `prefs` in the data folder, as the phone keeps them in its prefs), YouTube's radio ([YouTubeRadio]) and the
 * queue-end watcher ([QueueEndRadio]).
 */
class ForYouService(
    val forYou: ForYou,
    val discover: Discover?,
    private val radio: RadioSource,
    val queueEnd: QueueEndRadio?,
    private val scope: CoroutineScope,
    override val discoverOnHome: Boolean = false,
) : ForYouHome {
    override val mixes: StateFlow<List<Mix>?> get() = forYou.mixes
    override val discovered: StateFlow<Map<String, Mix>> get() = forYou.discovered

    override fun onHomeShown() {
        // In the app's scope, not Home's: leaving Home doesn't stop a mix half made.
        scope.launch(Dispatchers.Default) {
            runCatching { forYou.reload() }
            runCatching { forYou.refresh() }.onFailure { System.err.println("made for you: $it") }
            if (discoverOnHome) discover?.let { d ->
                runCatching { d.refresh(Discover.NEW); d.refresh(Discover.DEEP) }.onFailure { System.err.println("discover: $it") }
            }
        }
    }

    override suspend fun mix(id: String): Mix? = forYou.mix(id)

    /**
     * A song's radio (the phone's "Start radio"): YouTube's radio of [song], the song first, played at once; it carries
     * on by itself when it nears its end. False when YouTube had nothing.
     */
    suspend fun startRadio(song: Song): Boolean {
        val r = runCatching { radio.radio(song.id, "RDAMVM${song.id}", null, true) }
            .onFailure { System.err.println("radio for ${song.id}: $it") }.getOrNull() ?: return false
        val songs = listOf(song) + r.songs.filter { it.id != song.id }
        if (songs.size < 2) return false
        val watcher = queueEnd ?: return false
        withContext(Dispatchers.Default) { watcher.startSongRadio(songs, r.continuation) }
        forYou.recFeedback.served(songs.drop(1).map { it.id })
        return true
    }

    companion object {
        /**
         * Everything from the app's parts. The queue-end watcher follows [player] in [scope]; Autoplay and "songs only"
         * come from [settings] (both on by default, as on the phone).
         */
        fun create(
            database: DesktopDatabase,
            ytm: YouTubeMusic,
            http: OkHttpClient,
            settings: () -> AppSettings,
            player: PlayerController,
            scope: CoroutineScope,
            dataDir: File = desktop.data.DesktopPaths.dataDir,
        ): ForYouService {
            val ctx = FilePrefsContext(File(dataDir, "prefs"))
            val feedback = RecFeedback(ctx)
            val exclusions = Exclusions(ctx)
            // Not yet on the desktop: dislikes (a song's "Not interested"). The rules take them once they come.
            val disliked: () -> Set<String> = { emptySet() }
            val meta = MetaRepository(http, CurrentMetaDao(database))
            val genres = MetaGenres(meta)
            val radio = YouTubeRadio(ytm, { settings().radioSongsOnly }, disliked)
            val sources = { YouTubeMixSources(ytm, radio) }
            val forYou = ForYou(database, sources, ctx, feedback, exclusions, disliked, genres)
            val discover = Discover(database, forYou, sources, ctx, disliked)
            val feeder = RadioFeeder(radio, OwnRadio(database, feedback, exclusions, disliked, genres), database, feedback, exclusions, disliked)
            val watcher = QueueEndRadio(player, feeder::more) { settings().autoplay }
            watcher.watch(scope)
            return ForYouService(forYou, discover, radio, watcher, scope)
        }
    }
}

/** The phone's genre lookups (Deezer and iTunes, kept in the database for good), as the mixes ask them. */
class MetaGenres(private val meta: MetaRepository) : GenreSource {
    override suspend fun cachedGenres(songs: List<Song>): Map<String, String> = meta.cachedGenres(songs)
    override suspend fun artistGenre(name: String): String? = meta.artistGenre(name)
}

/** The genre cache on whichever database is current (a phone's library can be swapped in). */
private class CurrentMetaDao(private val database: DesktopDatabase) : MetaDao {
    override suspend fun genre(key: String) = database.db.meta().genre(key)
    override suspend fun genres(keys: List<String>) = database.db.meta().genres(keys)
    override suspend fun putGenre(e: GenreEntity) = database.db.meta().putGenre(e)
    override suspend fun clearGenresBefore(before: Long) = database.db.meta().clearGenresBefore(before)
    override suspend fun motion(key: String) = database.db.meta().motion(key)
    override suspend fun putMotion(e: MotionArtEntity) = database.db.meta().putMotion(e)
}

/**
 * Where new songs come from, as on the phone (ForYou.sources and Discover.Asks): YouTube Music's radio of a song, its
 * Related tab, its similar artists' top songs, and for Deep cuts an artist's page and albums. Each asked once per run.
 */
class YouTubeMixSources(private val ytm: YouTubeMusic, private val radio: RadioSource) : Discovery.Sources {
    private val radios = ConcurrentHashMap<String, List<Song>>()
    private val related = ConcurrentHashMap<String, Related>()
    private val tops = ConcurrentHashMap<String, List<Song>>()

    override suspend fun radio(seed: Song) = radios[seed.id] ?: radio.radio(seed.id, "RDAMVM${seed.id}", null, false).songs.also { radios[seed.id] = it }

    override suspend fun related(seed: Song) = related[seed.id] ?: withContext(Dispatchers.IO) { ytm.related(seed.id, seed.title) }.also { related[seed.id] = it }

    override suspend fun artistTop(artist: ArtistItem) = tops[artist.id] ?: withContext(Dispatchers.IO) { ytm.artistTopSongs(artist.id) }.also { tops[artist.id] = it }

    override suspend fun catalog(artist: Discovery.LovedArtist): Discovery.Catalog? = withContext(Dispatchers.IO) {
        val id = artist.id ?: ytm.artistIdByName(artist.name) ?: return@withContext null
        val shelves = ytm.artist(id).shelves
        val top = shelves.firstOrNull { s -> s.items.any { it is SongItem && !it.song.isVideo } }?.items.orEmpty().filterIsInstance<SongItem>().map { it.song }
        val all = shelves.flatMap { it.items }.filterIsInstance<AlbumItem>()
        // Albums, where it can tell: a single is mostly its hit.
        val albums = all.filter { it.subtitle.contains("Album") }.ifEmpty { all }
        Discovery.Catalog(top, albums)
    }

    override suspend fun album(item: AlbumItem) = withContext(Dispatchers.IO) { ytm.album(item.id) }
}
