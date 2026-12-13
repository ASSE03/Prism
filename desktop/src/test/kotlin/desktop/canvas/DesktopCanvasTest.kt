package desktop.canvas

import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

/** B29: the desktop's Canvas follows the song playing through the phone's own rules, with no network (every ask: 404). */
class DesktopCanvasTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val asked = CopyOnWriteArrayList<String>()
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        asked += chain.request().url.toString()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("no")
            .body("".toResponseBody(null)).build()
    }.build()
    private var settings = AppSettings()
    private fun canvasOn(covers: Boolean = true, videos: Boolean = true, enabled: Boolean = true) {
        settings = settings.copy(behavior = settings.behavior.copy(canvas = settings.behavior.canvas.copy(enabled = enabled, covers = covers, useVideos = videos)))
    }

    @After fun end() = scope.cancel()

    private fun until(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < end) Thread.sleep(10)
    }

    @Test
    fun aSongsLoopShowsWhenItHasNoAnimatedCover() {
        canvasOn(covers = false)
        val canvas = DesktopCanvas(http, tmp.root, { settings }, scope)
        val loop = CanvasArtwork(url = "loop-of-a")
        canvas.loops = { song, hasCover, _ -> if (song.id == "a" && !hasCover) loop else null }
        canvas.follow(Song("a", "Made-up song"))
        until { canvas.shown.value != null }
        assertEquals(loop, canvas.shown.value)
        // The next song has none: the still cover.
        canvas.follow(Song("b", "Another"))
        until { canvas.following?.id == "b" }
        Thread.sleep(200)
        assertNull(canvas.shown.value)
    }

    @Test
    fun liveStationsFilesAndEpisodesGetNoCanvasAndAskNothing() {
        canvasOn()
        val canvas = DesktopCanvas(http, tmp.root, { settings }, scope)
        var loopsAsked = 0
        canvas.loops = { _, _, _ -> loopsAsked++; CanvasArtwork(url = "x") }
        for (s in listOf(Song("l", "Radio", isLive = true), Song(Song.LOCAL_PREFIX + "f", "File"), Song("e", "Ep", isEpisode = true))) {
            canvas.follow(s)
            Thread.sleep(100)
            assertNull(canvas.shown.value)
        }
        assertEquals(0, loopsAsked)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun canvasOffShowsNothing() {
        canvasOn(enabled = false)
        val canvas = DesktopCanvas(http, tmp.root, { settings }, scope)
        canvas.loops = { _, _, _ -> CanvasArtwork(url = "x") }
        canvas.follow(Song("a", "Made-up song"))
        Thread.sleep(300)
        assertNull(canvas.shown.value)
        assertTrue("nothing asked of the network", asked.isEmpty())
    }

    @Test
    fun performanceModeTurnsCanvasOff() {
        canvasOn()
        settings = settings.copy(performanceMode = true)
        // Prism hands Canvas the settings it draws with (Main.kt: settingsRepo.current.effective()).
        val canvas = DesktopCanvas(http, tmp.root, { settings.effective() }, scope)
        var loopsAsked = 0
        canvas.loops = { _, _, _ -> loopsAsked++; CanvasArtwork(url = "x") }
        canvas.follow(Song("a", "Made-up song"))
        Thread.sleep(300)
        assertNull(canvas.shown.value)
        assertEquals(0, loopsAsked)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aSongsCoverSwitchedOffIsKeptAndLooksAgain() {
        canvasOn(covers = false)
        val canvas = DesktopCanvas(http, tmp.root, { settings }, scope)
        val song = Song("a", "Made-up song")
        canvas.setCoverHidden(song, true)
        assertTrue(canvas.coverHidden(song))
        // Kept in the data folder, as the phone keeps it in its prefs.
        val again = DesktopCanvas(http, tmp.root, { settings }, scope)
        assertTrue(again.coverHidden(song))
        again.setCoverHidden(song, false)
        assertTrue(!again.coverHidden(song))
    }
}
