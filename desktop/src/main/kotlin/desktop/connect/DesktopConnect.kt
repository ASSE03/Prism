package desktop.connect

import androidx.compose.runtime.staticCompositionLocalOf
import com.prism.music.connect.DesktopBind
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.SettingsRepository
import desktop.player.PlayerController
import desktop.player.TrackOpener
import desktop.signin.connect.ConnectReceiver
import desktop.signin.connect.PairingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.File

/** Prism Connect's pieces for the pages that show them (Settings → Speakers, TVs & browser). Null outside the app. */
val LocalConnect = staticCompositionLocalOf<DesktopConnect?> { null }

/**
 * One mDNS finder for everything that needs one (looking for devices, being announced), opened on the home card on the
 * first use and closed after the last ([acquire]'s result closes one use).
 */
class SharedFinder(private val open: () -> ServiceFinder?) {
    private var finder: ServiceFinder? = null
    private var uses = 0

    @Synchronized fun acquire(): ServiceFinder? {
        val f = finder ?: runCatching { open() }.getOrNull()?.also { finder = it } ?: return null
        uses++
        var released = false
        return object : ServiceFinder by f {
            override fun close() {
                synchronized(this@SharedFinder) {
                    if (released) return
                    released = true
                    if (--uses == 0) { runCatching { finder?.close() }; finder = null }
                }
            }
        }
    }
}

/**
 * The devices milestone's pieces on this computer (F3, B35-B40), switched by the phone's own settings: "Control from a
 * browser" (`web_remote`) and "Available to other devices" (`handoff_available`), both off by default. Nothing listens
 * on the network, and nothing is looked for, until one is on or a page that lists devices is open; then only on the
 * home network card ([NetworkCard], [DesktopBind]).
 */
class DesktopConnect(
    val player: PlayerController,
    val webRemote: WebRemoteDesktop,
    val cast: DesktopCast,
    val handoff: DesktopHandoff,
    val nearby: Nearby,
    /** Listen Together (B41): hosting a session, or in one. */
    val together: DesktopTogether,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) : Closeable {
    private var watch: Job? = null

    /** Follows the two switches (the web remote, being available) from now on. */
    fun start() {
        watch = scope.launch(Dispatchers.IO) {
            launch {
                settings.flow.map { it.webRemote }.distinctUntilChanged().collect { on ->
                    if (on && useHomeCard()) webRemote.start() else webRemote.stop()
                }
            }
            settings.flow.map { it.handoffAvailable }.distinctUntilChanged().collect { on -> handoff.setAvailable(on) }
        }
    }

    /** A page that lists devices is open: looks for speakers, TVs and Prisms until the result is closed. */
    fun look(): Closeable {
        useHomeCard()
        val a = nearby.look()
        val b = cast.look()
        val c = together.look()
        return Closeable { runCatching { a.close() }; runCatching { b.close() }; runCatching { c.close() } }
    }

    /** The web remote's address to type into a browser ("http://192.168.1.40:47320"), or null when it isn't on. */
    val remoteAddress: String? get() = if (!webRemote.running.value) null else DesktopBind.address?.hostAddress?.let { "http://$it:${webRemote.port}" }

    override fun close() {
        watch?.cancel()
        webRemote.stop()
        handoff.setAvailable(false)
        cast.close()
        together.close()
    }

    companion object {
        /** The servers listen on the home card from now on; false when this computer isn't on a network. */
        fun useHomeCard(): Boolean {
            val home = NetworkCard.home() ?: return false
            DesktopBind.address = home.address
            return true
        }

        fun create(
            player: PlayerController, settings: SettingsRepository, pairings: PairingStore, dataDir: File, http: OkHttpClient,
            opener: TrackOpener, ytm: YouTubeMusic, lyrics: () -> LyricsRepository?, scope: CoroutineScope,
        ): DesktopConnect {
            val name = ConnectReceiver.defaultName()
            val shared = SharedFinder { NetworkCard.home()?.let { JmdnsFinder(it.address, name) } }
            val nearby = Nearby({ shared.acquire() }, { pairings.device }, { NetworkCard.home()?.networks.orEmpty() })
            val remote = WebRemoteDesktop(
                player, RemoteBrowsersFile(File(dataDir, "connect-remote.json")), { name },
                searchSongs = { q -> ytm.search(q, SearchFilter.SONGS).items.filterIsInstance<SongItem>().map { it.song } },
                lyricsOf = { song -> lyrics()?.auto(song) },
            )
            val cast = DesktopCast(player, TrackCastAudio(opener), http, home = { DesktopBind.address }, nearby = nearby)
            val handoff = DesktopHandoff(player, pairings, name, finder = { shared.acquire() })
            // A session introduces this computer by its own name, as a phone does by its model.
            val me = System.getenv("COMPUTERNAME")?.takeIf { it.isNotBlank() }?.lowercase()?.replaceFirstChar { it.uppercase() } ?: name
            val together = DesktopTogether(player, { me }, finder = { shared.acquire() })
            return DesktopConnect(player, remote, cast, handoff, nearby, together, settings, scope).also { it.start() }
        }
    }
}
