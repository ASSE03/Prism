package desktop.canvas

import android.content.FilePrefs
import androidx.compose.runtime.staticCompositionLocalOf
import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.data.canvas.CanvasRepository
import com.prism.music.data.canvas.SpotifyCanvasSource
import com.prism.music.data.canvas.playerCanvas
import com.prism.music.data.canvas.playerLoopFirst
import com.prism.music.data.canvas.spotifyCanvasOn
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.spotify.SpotifyCanvas
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.io.File

/**
 * Canvas on the desktop (B29): the phone's own [CanvasRepository] finds a song's animated cover (Apple Music, Tidal, the
 * community list), remembers what it found in the data folder (`canvas/`) as the phone does in its files, and the
 * phone's [playerCanvas] decides what shows for the song playing, in the phone's order. [shown] is that picture (null:
 * the song's still cover); the full player draws it ([CanvasLoop]).
 *
 * Two seams for later work:
 * - **Spotify's canvas** ([connectSpotify]): the phone's [SpotifyCanvasSource], asked first while "Spotify's canvas
 *   first" is on and Prism is signed in with the web-player session. The session (B7) gives its GraphQL reader; nothing
 *   else here changes.
 * - **Loops cut from music videos** ([loops], B30): set by the clip finder; null asks for none.
 *
 * [settings] are the ones Prism uses (Performance mode's `effective()`: Canvas reads as off there).
 */
class DesktopCanvas(
    http: OkHttpClient,
    dir: File,
    private val settings: () -> AppSettings,
    private val scope: CoroutineScope,
) {
    val repo = CanvasRepository(http).apply {
        dir.mkdirs()
        // The phone's prefs files, by their names: songs whose animated cover (ids), loop (loops) or Spotify canvas
        // (spotify) was switched off from the player, and covers kept for good.
        hiddenPrefs = FilePrefs(File(dir, "canvas_hidden.json"))
        savedPrefs = FilePrefs(File(dir, "canvas_saved.json"))
        useIndex(File(dir, "canvas_index.json"))
        prismCovers = { com.prism.music.data.canvas.prismCoversOn(this@DesktopCanvas.settings()) }
    }

    private val _shown = MutableStateFlow<CanvasArtwork?>(null)
    /** The picture for [following]'s song: its animated cover, Spotify's canvas or its loop; null for the still cover. */
    val shown: StateFlow<CanvasArtwork?> = _shown.asStateFlow()

    /** The song [shown] is for (null: nothing playing). */
    @Volatile var following: Song? = null; private set
    private var job: Job? = null

    /**
     * B30: the song's loop cut from its music video, for whether it has an animated cover and whether that cover is
     * Spotify's canvas (the phone's `loop` of [playerCanvas]); null asks for no loops.
     */
    @Volatile var loops: (suspend (song: Song, hasCover: Boolean, spotifys: Boolean) -> CanvasArtwork?)? = null

    /**
     * B30: the loops from music videos ([DesktopClips]); sets [loops], and the song's own "Use:" choice and the early
     * look-up beside the cover's come from it. Null without a database (the loops' choices are kept there).
     */
    @Volatile var clips: DesktopClips? = null
        set(value) {
            field = value
            loops = value?.let { c -> { song, hasCover, spotifys -> c.loop(song, hasCover, spotifys, hidden = song.id in repo.hiddenLoops.value) } }
        }

    /**
     * The seam for Spotify's own canvas (B31): [read] is the web-player session's GraphQL reader (the phone's
     * `SpotifyCanvas(read)`), [signedIn] whether that session is there now. Spotify is then asked first while "Spotify's
     * canvas first" is on, as on the phone; its answers are kept in `spotify_canvas.json` beside the covers' index.
     */
    fun connectSpotify(read: suspend (op: String, variables: JsonObject) -> JsonObject, signedIn: () -> Boolean, dir: File) {
        repo.spotify = SpotifyCanvasSource(
            scope,
            enabled = { spotifyCanvasOn(settings(), signedIn()) },
            finder = { SpotifyCanvas(read) },
            file = File(dir, "spotify_canvas.json"),
        )
    }

    /** Spotify's canvas may be asked (its switch, and the session). */
    fun spotifyAsked(): Boolean = repo.spotifyAsked()

    /** The song playing changed (or played again): what shows is looked up afresh, the last lookup dropped. */
    fun follow(song: Song?) {
        if (song?.id == following?.id && job?.isActive == true) return
        following = song
        job?.cancel()
        if (song == null || !isSong(song)) { _shown.value = null; return }
        // A picture already known for the song shows at once; else the still cover until one is found.
        _shown.value = null
        job = scope.launch {
            val s = settings()
            val loopHidden = song.id in repo.hiddenLoops.value
            val coverHidden = song.id in repo.hidden.value
            val spotifyHidden = song.id in repo.hiddenSpotify.value
            val spotifyTried = repo.spotifyAsked() && !spotifyHidden
            val clips = clips
            // The video's look-up runs beside the cover's (the phone's 1.8.7: seconds less before a loop shows).
            if (clips != null && !loopHidden) launch { clips.findAhead(song) }
            val choice = if (s.behavior.canvas.useVideos) clips?.choice(song) else null
            val loopFirst = s.behavior.canvas.useVideos &&
                playerLoopFirst(s, metered = false, songChoice = choice, hidden = loopHidden, isSong = true, spotifyTried = spotifyTried)
            playerCanvas(
                s, song, repo, coverHidden = coverHidden, metered = false, coverAllowed = true, loopFirst = loopFirst,
                loop = { hasCover, spotifys -> if (loopHidden) null else loops?.invoke(song, hasCover, spotifys) },
                shown = { _shown.value },
                show = { art -> if (following?.id == song.id) _shown.value = art },
                spotifyHidden = spotifyHidden,
            )
        }
    }

    /** Settings changed in a way that changes what shows (Canvas switched on or off): look again. */
    fun refresh() {
        val song = following ?: return
        following = null
        follow(song)
    }

    /** The ⋯ menu's "Animated cover" for [song]: off hides its animated cover (as the phone's per-song switch). */
    fun setCoverHidden(song: Song, hidden: Boolean) {
        repo.setHidden(song.id, hidden)
        if (following?.id == song.id) refresh()
    }

    fun coverHidden(song: Song): Boolean = song.id in repo.hidden.value

    /** The ⋯ menu's "Prism Canvas" for [song]: off hides its loop from the music video. */
    fun setLoopHidden(song: Song, hidden: Boolean) {
        repo.setLoopHidden(song.id, hidden)
        if (following?.id == song.id) refresh()
    }

    fun loopHidden(song: Song): Boolean = song.id in repo.hiddenLoops.value

    /** The ⋯ menu's "Not this video" for [song]: its loop's video is set aside and another looked for (B30). */
    fun notThisVideo(song: Song) {
        val c = clips ?: return
        scope.launch {
            runCatching { c.repo.rejectVideo(song.id) }
            if (following?.id == song.id) refresh()
        }
    }
}

/** A song a canvas is looked up for (the phone's ClipGate.isSong): not a feed's episode, a file, an upload or a live station. */
fun isSong(song: Song): Boolean = com.prism.music.data.canvas.ClipGate.isSong(song)

/**
 * Keeps [canvas] on the song [player] is playing, and looks again when Canvas's own settings change (switched on or
 * off, Performance mode): what [DesktopCanvas.shown] holds follows. Runs until cancelled.
 */
suspend fun followPlayer(canvas: DesktopCanvas, player: desktop.player.PlayerController, settings: kotlinx.coroutines.flow.Flow<AppSettings>) =
    kotlinx.coroutines.coroutineScope {
        launch {
            player.state.map { it.current }.distinctUntilChanged { a, b -> a?.id == b?.id }.collect { canvas.follow(it) }
        }
        settings.map { it.effective().behavior.canvas }.distinctUntilChanged().drop(1).collect { canvas.refresh() }
    }

/** The app's Canvas (null in tests and screens that don't show one). */
val LocalDesktopCanvas = staticCompositionLocalOf<DesktopCanvas?> { null }
