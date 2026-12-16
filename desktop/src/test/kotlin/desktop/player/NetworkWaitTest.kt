package desktop.player

import com.prism.music.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList

/** W7: a network drop is waited out, as on the phone, instead of running through the queue and stopping. */
class NetworkWaitTest {
    /** A network the test takes away and gives back; [noticed] false: the check hasn't seen the drop yet. */
    private class Net(val files: Set<String> = emptySet()) : PlayerNetwork {
        @Volatile var up = true
        @Volatile var noticed = true
        @Volatile var asked = 0
        override fun online() = up || !noticed
        override fun lookAgain() { asked++ }
        override fun noNetwork(e: Throwable) = desktop.offline.DesktopNetwork.noNetwork(e)
        override fun here(song: Song) = song.id in files
    }

    private class Opener(private val net: Net, private val inner: PlayerTest.FileOpener, private val dropAt: Long = Long.MAX_VALUE) : TrackOpener {
        val opens = CopyOnWriteArrayList<String>()
        override fun open(song: Song, startMs: Long, key: Long): Track {
            opens += "${song.id}@$startMs"
            if (!net.up && !net.here(song)) throw java.io.IOException("You're offline", UnknownHostException("www.youtube.com"))
            val t = inner.open(song, startMs, key)
            if (net.here(song)) return t
            val d = t.decoder
            return Track(key, object : Decoder by d {
                override fun read(): PcmChunk? {
                    val c = d.read() ?: return null
                    if (!net.up && c.startFrame + c.frames > dropAt) throw UnknownHostException("rr1.googlevideo.com")
                    return c
                }
            }, "test")
        }
    }

    private val players = ArrayList<DesktopPlayer>()
    @After fun close() = players.forEach { it.close() }

    private fun player(opener: TrackOpener, net: Net) =
        DesktopPlayer(opener, NullOutput(paced = true, speed = 4.0), initialVolume = 0f, skipAfterFailureMs = 100, tickMs = 50, watch = false,
            network = net, onlineWaitsMs = listOf(100, 200, 300), moveOnMs = 400).also { players += it }

    private fun await(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun song(id: String, seconds: Int = 3) = Song(id, "Song $id", durationSec = seconds)
    private fun files(vararg ids: String, seconds: Double = 3.0) =
        PlayerTest.FileOpener(TestMedia.sine("netwait_$seconds", 48000, 0.0, seconds, "opus").let { f -> ids.associateWith { f } })

    /** The soak of 16 Dec: the Wi-Fi went for a minute, 14 songs failed in a row, and the music stayed stopped. */
    @Test fun aDropIsWaitedOutAndTheSongPlaysOn() {
        val net = Net().apply { up = false }
        val opener = Opener(net, files("a", "b", "c"))
        val p = player(opener, net)
        p.playQueue(listOf(song("a"), song("b"), song("c")))
        await("told it's offline") { p.state.value.error != null }
        Thread.sleep(1_500)
        assertEquals("still the same song", 0, p.state.value.index)
        assertTrue("still set to play", p.state.value.playing)
        assertEquals("opened once and tried twice more, then it waits", listOf("a@0", "a@0", "a@0"), opener.opens.toList())
        assertTrue(net.asked > 0)
        net.up = true
        await("it plays") { p.state.value.index == 0 && p.positionNow() > 200 }
        assertNull("the offline notice is gone", p.state.value.error)
        await("and the next one after it") { p.state.value.index == 1 && p.positionNow() > 200 }
    }

    @Test fun aDropMidSongGoesOnFromWhereItBrokeOff() {
        val net = Net()
        val opener = Opener(net, files("a", "b", seconds = 6.0), dropAt = 96_000)
        val p = player(opener, net)
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a", 6), song("b", 6)))
        await("opened") { opener.opens.isNotEmpty() && p.state.value.format != null }
        net.up = false; net.noticed = true
        await("told it's offline") { p.state.value.error != null }
        Thread.sleep(1_000)
        assertEquals(0, p.state.value.index)
        assertTrue(p.state.value.playing)
        net.up = true
        await("the next song") { p.state.value.index == 1 }
        p.pause()
        val from = opener.opens.last { it.startsWith("a@") }.substringAfter('@').toLong()
        assertTrue("went on from where it broke off, not the start ($from)", from in 1_500..2_100)
        assertTrue("none of it was left out (${cap.frames()} frames)", cap.frames() >= 6 * 48_000)
    }

    @Test fun offlineASongOnThisComputerTakesOver() {
        val net = Net(files = setOf("c")).apply { up = false }
        val opener = Opener(net, files("a", "b", "c"))
        val p = player(opener, net)
        p.playQueue(listOf(song("a"), song("b"), song("c")))
        await("the song kept here plays") { p.state.value.index == 2 && p.positionNow() > 200 }
        assertTrue("b wasn't tried", opener.opens.none { it.startsWith("b@") })
    }

    @Test fun pausedItStaysPausedAndReady() {
        val net = Net(files = setOf("b")).apply { up = false }
        val p = player(Opener(net, files("a", "b")), net)
        p.playQueue(listOf(song("a"), song("b")))
        p.pause()
        await("told it's offline") { p.state.value.error != null }
        Thread.sleep(1_000)
        assertEquals("no moving on while paused", 0, p.state.value.index)
        net.up = true
        await("ready") { p.state.value.format != null }
        Thread.sleep(300)
        assertTrue(!p.state.value.playing && p.positionNow() == 0L)
    }

    /** The network is said to be there, but this song's server never answers: a few waits, then skipped with the reason. */
    @Test fun withTheNetworkThereItIsSkippedAfterAFewWaits() {
        val net = Net(files = setOf("b")).apply { up = false; noticed = false }
        val opener = Opener(net, files("a", "b"))
        val p = player(opener, net)
        p.playQueue(listOf(song("a"), song("b")))
        await("on to the next") { p.state.value.index == 1 && p.positionNow() > 100 }
        assertEquals("opened, two tries, three waits", 6, opener.opens.count { it.startsWith("a@") })
    }

    @Test fun aSeekWhileWaitingIsWhereItGoesOn() {
        val net = Net().apply { up = false }
        val opener = Opener(net, files("a", seconds = 6.0))
        val p = player(opener, net)
        p.playQueue(listOf(song("a", 6)))
        await("told it's offline") { p.state.value.error != null }
        p.seekTo(3_000)
        Thread.sleep(400)
        net.up = true
        await("plays from there") { p.positionNow() > 3_100 }
        assertEquals("a@3000", opener.opens.last())
    }
}
