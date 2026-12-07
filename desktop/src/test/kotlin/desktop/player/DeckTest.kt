package desktop.player

import desktop.player.EngineTest.StallingDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

class DeckTest {
    /** [frames] of a tone, then the read that finds the end waits for [gate] (a network read still on its way). */
    private class GatedEndDecoder(private val frames: Int) : Decoder {
        override val sampleRate = 48000
        override val channels = 2
        override val durationFrames = frames.toLong()
        override val codec = "test"
        val atEnd = CountDownLatch(1)
        val gate = Semaphore(0)
        private var at = 0L
        override fun seek(frame: Long) { at = frame }
        override fun read(): PcmChunk? {
            if (at >= frames) { atEnd.countDown(); gate.acquire(); return null }
            val n = minOf(960L, frames - at).toInt()
            return PcmChunk(FloatArray(n * 2) { 0.1f }, n, at).also { at += n }
        }
        override fun close() { gate.release(100) }
    }

    /** Pulls everything the deck lets out (waiting a little for more), and the keys it came from. */
    private fun pullAll(deck: Deck): Pair<Int, Set<Long>> {
        val buf = FloatArray(4800 * 2)
        val keys = HashSet<Long>()
        var got = 0
        var idle = 0
        while (idle < 20) {
            val n = deck.pull(buf, 0, 4800) { key, _, _ -> keys += key }
            if (n == 0) { idle++; Thread.sleep(10) } else { idle = 0; got += n }
        }
        return got to keys
    }

    /**
     * The deck took B and decoded all of it; B is then let go ([Deck.stopBefore]) and C becomes next. C mustn't be
     * taken behind B's fenced sound: the deck would never read as drained and playback would hang at A's end.
     */
    @Test fun aNextSongSetAfterAFencedOneEndedWaitsForThePlayer() {
        val deck = Deck("T")
        val bEnded = CountDownLatch(1)
        deck.listener = object : DeckListener {
            override fun onDecodedToEnd(deck: Deck, key: Long) { if (key == 2L) bEnded.countDown() }
        }
        try {
            deck.load(Track(1, StallingDecoder(4800, stallMs = 0)))
            deck.setNext(Track(2, StallingDecoder(4800, stallMs = 0)))
            assertTrue("B decoded to its end", bEnded.await(5, TimeUnit.SECONDS))
            assertEquals(2L, deck.currentKey)
            deck.stopBefore(2)
            deck.setNext(Track(3, StallingDecoder(4800, stallMs = 0)))
            Thread.sleep(100) // time to decode C if it had been taken
            val (got, keys) = pullAll(deck)
            assertEquals("only A is let out", setOf(1L), keys)
            assertEquals(4800, got)
            assertTrue("drained once A is out", deck.drained)
            assertEquals("C is left for the player to start", 3L, deck.nextKey)
        } finally { deck.close() }
    }

    /** The same, when B's last read was still on its way as B was let go: its end mustn't take C either. */
    @Test fun aFencedSongReachingItsEndDoesntTakeTheNextOne() {
        val deck = Deck("T")
        val b = GatedEndDecoder(4800)
        try {
            deck.load(Track(1, StallingDecoder(4800, stallMs = 0)))
            deck.setNext(Track(2, b))
            assertTrue("B's last read started", b.atEnd.await(5, TimeUnit.SECONDS))
            deck.stopBefore(2)
            deck.setNext(Track(3, StallingDecoder(4800, stallMs = 0)))
            b.gate.release()
            Thread.sleep(100)
            val (got, keys) = pullAll(deck)
            assertEquals("only A is let out", setOf(1L), keys)
            assertEquals(4800, got)
            assertTrue("drained once A is out", deck.drained)
            assertEquals("C is left for the player to start", 3L, deck.nextKey)
        } finally { deck.close() }
    }
}
