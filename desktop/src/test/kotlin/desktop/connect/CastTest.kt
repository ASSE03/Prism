package desktop.connect

import com.prism.music.connect.CastNs
import com.prism.music.connect.DesktopBind
import com.prism.music.connect.GoogleCastDevices
import com.prism.music.connect.MediaServer
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.PlayerState
import desktop.ui.debug.FakePlayer
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/**
 * B39 and B40: casting to a fake UPnP speaker and a fake Google Cast device, both on 127.0.0.1 (nothing on the real
 * network is looked for or sent to). The player is the fake one (no sound) with its volume at 0; what's sent is silence.
 */
class CastTest {
    private val songs = listOf(
        Song("aaaaaaaaaaa", "First made-up song", listOf(ArtistRef("Test Artist")), durationSec = 30),
        Song("bbbbbbbbbbb", "Second made-up song", listOf(ArtistRef("Test Artist")), durationSec = 30),
    )
    private val player = FakePlayer(PlayerState(queue = songs, index = 0, playing = true, volume = 0f))
    private val audio = SilentAudio()
    private val loopback = InetAddress.getLoopbackAddress()
    private val closeables = ArrayList<AutoCloseable>()

    private fun cast(server: MediaServer = MediaServer(0), foreignAfterMs: Long = 8_000) = DesktopCast(
        player, audio, OkHttpClient(), home = { loopback }, server = server, pollMs = 50, searchEveryMs = 200, foreignAfterMs = foreignAfterMs,
    ).also { c -> closeables += AutoCloseable { c.close() } }

    @After fun tearDown() { closeables.reversed().forEach { runCatching { it.close() } } }

    private fun waitFor(what: String, ms: Long = 8_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!ok()) {
            check(System.currentTimeMillis() < until) { "timed out waiting for $what" }
            Thread.sleep(20)
        }
    }

    @Test
    fun speakersAreFoundBySsdpOnTheCardAndOnlyWhereTheyAnswerFrom() {
        val speaker = FakeRenderer().also { closeables += it }
        // It also answers for an address that isn't its own: never looked at (nothing is sent to that address).
        val ssdp = speaker.ssdp(listOf(speaker.location, "http://10.9.8.7:${speaker.port}/desc.xml")).also { closeables += it }
        val c = cast(ssdpToFor(speaker))
        val look = c.look()
        waitFor("the speaker") { c.renderers.value.isNotEmpty() }
        val r = c.renderers.value.single()
        assertEquals("Fake Speaker", r.name)
        assertEquals("uuid:fake-speaker", r.id)
        assertTrue(r.avTransport!!.controlUrl.endsWith("/av"))
        Thread.sleep(500)
        assertEquals(1, c.renderers.value.size)
        look.close()
        waitFor("the list emptied") { c.renderers.value.isEmpty() }
        ssdp.close()
    }

    /** A DesktopCast whose searches go to [speaker]'s SSDP port. */
    private fun cast(to: java.net.InetSocketAddress) = DesktopCast(
        player, audio, OkHttpClient(), home = { loopback }, server = MediaServer(0), ssdpTo = to, pollMs = 50, searchEveryMs = 200,
    ).also { c -> closeables += AutoCloseable { c.close() } }

    private fun ssdpToFor(speaker: FakeRenderer) = speaker.ssdpAddress!!

    private fun describedSpeaker(speaker: FakeRenderer) =
        com.prism.music.connect.Describe.fetch(OkHttpClient(), speaker.location)!!

    @Test
    fun castingSendsTheSongAsPcmAndFollowsThePlayer() {
        val speaker = FakeRenderer().also { closeables += it }
        val server = MediaServer(0)
        val c = cast(server)
        c.connect(describedSpeaker(speaker))
        waitFor("casting") { c.state.value is CastState.Casting }
        waitFor("the song sent and playing") { speaker.uri != null && speaker.state == "PLAYING" }
        assertTrue(DesktopBind.lastBound!!.isLoopbackAddress)
        val uri = speaker.uri!!
        assertTrue(uri, uri.startsWith("http://127.0.0.1:${server.port}/cast/") && uri.endsWith("/aaaaaaaaaaa.wav"))
        // What it fetched is WAV, decoded here.
        assertEquals("RIFF", speaker.fetchedHead!!.copyOfRange(0, 4).decodeToString())
        assertTrue(audio.opened.any { it.first == "aaaaaaaaaaa" })
        assertEquals("the player stays silent", 0f, player.state.value.volume)

        player.pause()
        waitFor("paused there") { speaker.state == "PAUSED_PLAYBACK" }
        player.play()
        waitFor("playing there") { speaker.state == "PLAYING" }
        player.next()
        waitFor("the next song sent") { speaker.uri?.endsWith("/bbbbbbbbbbb.wav") == true }

        // The volume slider while casting is the speaker's; the player goes back to 0.
        player.setVolume(0.3f)
        waitFor("the speaker's volume") { speaker.volume == 30 }
        waitFor("the player silent again") { player.state.value.volume == 0f }
        assertEquals(30, (c.state.value as CastState.Casting).volume)

        val sent = speaker.uri!!
        c.disconnect()
        waitFor("stopped") { c.state.value == CastState.Idle && speaker.actions.last() == "Stop" }
        assertFalse(player.state.value.playing)
        // The session's links stop working at once.
        val code = (URL(sent).openConnection() as HttpURLConnection).run { responseCode.also { disconnect() } }
        assertEquals(404, code)
    }

    @Test
    fun aSpeakerThatRefusesWavGetsL16() {
        val speaker = FakeRenderer(refuse = setOf(".wav")).also { closeables += it }
        val c = cast()
        c.connect(describedSpeaker(speaker))
        waitFor("sent as L16") { speaker.uri?.endsWith("/aaaaaaaaaaa.pcm") == true }
        assertEquals(2, speaker.actions.count { it == "SetAVTransportURI" })
    }

    @Test
    fun aSpeakerThatStopsAnsweringEndsCasting() = runBlocking {
        val speaker = FakeRenderer().also { closeables += it }
        val c = cast()
        c.connect(describedSpeaker(speaker))
        waitFor("playing there") { c.state.value is CastState.Casting && speaker.state == "PLAYING" }
        val said = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(10_000) { c.events.first { it.startsWith("Lost") } } }
        speaker.answering = false
        waitFor("given up") { c.state.value == CastState.Idle }
        assertEquals("Lost the connection to Fake Speaker", said.await())
        assertFalse(player.state.value.playing)
    }

    @Test
    fun anUnreachableSpeakerIsSaidAndNothingChanges() = runBlocking {
        val speaker = FakeRenderer().also { closeables += it }
        val r = describedSpeaker(speaker)
        speaker.close()
        val c = cast()
        val said = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(15_000) { c.events.first() } }
        c.connect(r)
        assertTrue(said.await().startsWith("Couldn't reach Fake Speaker"))
        assertEquals(CastState.Idle, c.state.value)
        assertTrue(player.state.value.playing)
    }

    @Test
    fun googleCastPlaysTheSongInTheDefaultMediaReceiverOverTls() {
        val tv = FakeCastReceiver().also { closeables += it }
        val r = GoogleCastDevices.renderer("Fake-Cast-1", "127.0.0.1", tv.port, mapOf("fn" to "Fake Cast", "id" to "fake1"))!!
        val c = cast()
        c.connect(r)
        waitFor("casting", 15_000) { c.state.value is CastState.Casting }
        waitFor("loaded and playing", 15_000) { tv.contentId != null && tv.playerState == "PLAYING" }
        assertEquals(CastNs.DEFAULT_RECEIVER, tv.app)
        assertEquals("audio/wav", tv.contentType)
        assertTrue(tv.contentId!!.endsWith("/aaaaaaaaaaa.wav"))
        player.pause()
        waitFor("paused there") { tv.playerState == "PAUSED" }
        c.setVolume(20)
        waitFor("its volume") { tv.volume == 0.2 }
        c.disconnect()
        waitFor("the receiver closed") { tv.app == null && c.state.value == CastState.Idle }
        assertTrue(tv.received.any { (ns, o) -> ns == CastNs.RECEIVER && o["type"]?.jsonPrimitive?.content == "STOP" })
    }

    @Test
    fun aCastDeviceTakenOverByAnotherAppEndsCasting() {
        val tv = FakeCastReceiver().also { closeables += it }
        val r = GoogleCastDevices.renderer("Fake-Cast-2", "127.0.0.1", tv.port, mapOf("fn" to "Fake Cast"))!!
        val c = cast(foreignAfterMs = 0)
        c.connect(r)
        waitFor("playing", 15_000) { tv.playerState == "PLAYING" }
        val launches = tv.received.count { it.second["type"]?.jsonPrimitive?.content == "LAUNCH" }
        tv.takeOver()
        waitFor("given up", 15_000) { c.state.value == CastState.Idle }
        // Never takes the TV back from the other app.
        assertEquals(launches, tv.received.count { it.second["type"]?.jsonPrimitive?.content == "LAUNCH" })
    }
}
