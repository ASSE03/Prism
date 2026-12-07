package desktop.foryou

import com.prism.music.data.foryou.Excluded
import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.foryou.RadioTopUp
import com.prism.music.data.foryou.RecFeedback
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.NextResult
import com.prism.music.data.model.Song
import desktop.player.PlayerState
import desktop.player.RepeatMode
import desktop.ui.debug.FakePlayer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Radio when the queue ends: from outside the player, once per queue, never with Repeat on. */
class QueueEndRadioTest {
    private fun song(id: String, artist: String = "Artist $id") = Song(id, "Made-up $id", listOf(ArtistRef(artist, "UC$artist")), durationSec = 200)
    private val queue = (1..5).map { song("q$it") }
    private val more = (1..6).map { song("m$it") }

    private val asked = AtomicInteger()
    private var answer: RadioTopUp.Answer? = RadioTopUp.Answer(more, "next-page", "q5")
    private val player = FakePlayer()

    private fun watcher(autoplay: Boolean = true, gate: CompletableDeferred<Unit>? = null) = QueueEndRadio(player, { _, _, _, _ ->
        asked.incrementAndGet()
        gate?.await()
        answer
    }) { autoplay }

    private fun at(index: Int, repeat: RepeatMode = RepeatMode.OFF, positionMs: Long = 0) =
        player.state.value.copy(index = index, repeat = repeat, positionMs = positionMs)

    /** Feeds [states] to [w] and waits for any look it started. */
    private fun feed(w: QueueEndRadio, vararg states: () -> PlayerState) = runBlocking {
        coroutineScope { states.forEach { w.onState(it(), this) } }
    }

    @Test
    fun songsAreAddedOnceAsTheQueueNearsItsEnd() {
        player.playQueue(queue, 0)
        val w = watcher()
        feed(w, { at(0) }, { at(1) })
        assertEquals("not with four songs still to come", 0, asked.get())
        // The third song from the end, its position going by: one look.
        feed(w, { at(2) }, { at(2, positionMs = 1_000) }, { at(2, positionMs = 2_000) })
        assertEquals(1, asked.get())
        assertEquals(queue + more, player.state.value.queue)
        // Further states of the same (now longer) queue, far from its end: nothing more.
        feed(w, { at(3) }, { at(4) })
        assertEquals(1, asked.get())
    }

    @Test
    fun aLookInProgressIsNotStartedAgain() {
        player.playQueue(queue, 4)
        val gate = CompletableDeferred<Unit>()
        val w = watcher(gate = gate)
        runBlocking {
            coroutineScope {
                w.onState(at(4), this)
                w.onState(at(4, positionMs = 500), this)
                w.onState(at(4, positionMs = 1_000), this)
                gate.complete(Unit)
            }
        }
        assertEquals(1, asked.get())
        assertEquals(queue.size + more.size, player.state.value.queue.size)
    }

    @Test
    fun nothingWithRepeatOn() {
        player.playQueue(queue, 4)
        val w = watcher()
        feed(w, { at(4, RepeatMode.ALL) }, { at(4, RepeatMode.ONE) })
        assertEquals(0, asked.get())
        assertEquals(queue, player.state.value.queue)
    }

    @Test
    fun nothingWithAutoplayOffExceptASongsRadio() {
        player.playQueue(queue, 4)
        val off = watcher(autoplay = false)
        feed(off, { at(4) })
        assertEquals(0, asked.get())

        // A song's radio keeps going whatever Autoplay says, as on the phone.
        val radio = watcher(autoplay = false)
        radio.startSongRadio(queue, "token")
        feed(radio, { at(4) })
        assertEquals(1, asked.get())
        assertEquals(queue + more, player.state.value.queue)
    }

    @Test
    fun aLookThatFoundNothingIsNotRepeatedForTheSameQueue() {
        answer = null
        player.playQueue(queue, 3)
        val w = watcher()
        feed(w, { at(3) }, { at(4) }, { at(4, positionMs = 9_000) })
        assertEquals(1, asked.get())
        assertEquals(queue, player.state.value.queue)
    }

    @Test
    fun aQueueReplacedWhileLookingDoesNotGetTheSongs() {
        player.playQueue(queue, 4)
        val gate = CompletableDeferred<Unit>()
        val w = watcher(gate = gate)
        val other = listOf(song("o1"), song("o2"))
        runBlocking {
            coroutineScope {
                w.onState(at(4), this)
                player.playQueue(other, 0)
                gate.complete(Unit)
            }
        }
        assertEquals(other, player.state.value.queue)
    }

    @Test
    fun watchingThePlayerStateWorksEndToEnd() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val w = watcher()
            w.watch(scope)
            player.playQueue(queue, 4)
            val deadline = System.currentTimeMillis() + 5_000
            while (player.state.value.queue.size == queue.size && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals(queue + more, player.state.value.queue)
            assertEquals(1, asked.get())
        } finally {
            scope.cancel()
        }
    }
}

/** The phone's top-up rules on the desktop: YouTube's radio, the queue's songs and refused songs left out. */
class RadioFeederTest {
    private val kit = ForYouTestKit()

    @After fun tearDown() = kit.close()

    @Test
    fun aTopUpLeavesOutTheQueueDislikedAndExcludedSongs() {
        val queue = (1..3).map { kit.song("q$it", "Band Q") }
        val fromYouTube = queue + (1..10).map { kit.song("n$it", "Band N$it") } + kit.song("bad", "Band Bad") + kit.song("hate", "Band H")
        var askedFor: Pair<String?, String?>? = null
        val radio = RadioSource { videoId, _, continuation, _ ->
            askedFor = videoId to continuation
            NextResult(fromYouTube, "page-2", null, emptyMap())
        }
        val ctx = kit.context()
        val feedback = RecFeedback(ctx)
        val exclusions = Exclusions(ctx).apply { setArtist(Excluded("UC-Band Bad", "Band Bad"), true) }
        val feeder = RadioFeeder(radio, null, kit.db, feedback, exclusions, { setOf("hate") }, now = { kit.now })

        val answer = blocking { feeder.more(queue, "q3", "page-1", songRadio = false) }!!
        val ids = answer.add.map { it.id }
        assertEquals("q3" to "page-1", askedFor)
        assertTrue("new songs added: $ids", ids.size >= 5)
        assertTrue("none already in the queue", ids.none { it.startsWith("q") })
        assertTrue("not the disliked or the excluded", "hate" !in ids && "bad" !in ids)
        assertEquals("page-2", answer.continuation)
        assertEquals("what was added counts as served today", 0, feedback.servedDaysAgo(ids.first()))
    }
}
