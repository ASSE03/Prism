package desktop.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {
    /** A tone, [chunk] frames at a time; after the first chunk it waits [stallMs] once (a range that ended too soon). */
    class StallingDecoder(private val totalFrames: Long, private val stallMs: Long, private val chunk: Int = 960) : Decoder {
        override val sampleRate = 48000
        override val channels = 2
        override val durationFrames = totalFrames
        override val codec = "test"
        private var at = 0L
        private var stalled = false
        override fun seek(frame: Long) { at = frame }
        override fun read(): PcmChunk? {
            if (at >= totalFrames) return null
            if (at > 0 && !stalled) { stalled = true; Thread.sleep(stallMs) }
            val n = minOf(chunk.toLong(), totalFrames - at).toInt()
            val data = FloatArray(n * 2) { 0.25f * kotlin.math.sin(2 * Math.PI * 440 * (at + it / 2) / 48000).toFloat() }
            return PcmChunk(data, n, at).also { at += n }
        }
        override fun close() {}
    }

    /** After a new song or a seek, sound starts only once 200 ms are ready, so a slow second read doesn't stutter. */
    @Test fun aSlowStartDoesntStutter() {
        val engine = AudioEngine(NullOutput(paced = true)).apply { volume = 0f }
        try {
            engine.flush(1, 0.0)
            engine.decks[0].load(Track(1, StallingDecoder(48000, stallMs = 300)))
            engine.play()
            val until = System.currentTimeMillis() + 5_000
            while (engine.framesRendered < 24000 && System.currentTimeMillis() < until) Thread.sleep(10)
            assertTrue(engine.framesRendered >= 24000)
            assertEquals("underruns", 0, engine.underruns)
        } finally { engine.close() }
    }

    /** The position follows the frame the device is playing, not what was decoded or written. */
    @Test fun thePositionIsWhatTheDeviceIsPlaying() {
        val out = NullOutput(paced = true, bufferFrames = 4800)
        val engine = AudioEngine(out).apply { volume = 0f }
        try {
            engine.flush(7, 5_000_000.0)
            val d = StallingDecoder(10 * 48000L, stallMs = 0).apply { seek(5 * 48000L) }
            engine.decks[0].load(Track(7, d))
            engine.play()
            Thread.sleep(600)
            val p = engine.position()!!
            val played = out.framesPlayed()
            assertEquals(7L, p.first)
            // 5 s plus what the device has played since the sound began (within one block).
            val heard = p.second - 5_000_000.0
            assertEquals(played * 1e6 / 48000, heard, 10_500.0)
            assertTrue("written ahead of played", out.written > played)
        } finally { engine.close() }
    }

    /** A stage on the mix (the equalizer's place) changes what the taps hear, before the volume. */
    @Test fun aStageWorksOnTheMix() {
        val engine = AudioEngine(NullOutput(paced = false)).apply { volume = 0f }
        var peak = 0f
        try {
            engine.stages += SoundStage { d, n, _ -> for (i in 0 until n * 2) d[i] *= 0.5f }
            engine.taps += SoundTap { d, n, _ -> peak = maxOf(peak, Signal.peak(d, 0, n)) }
            engine.flush(1, 0.0)
            engine.decks[0].load(Track(1, StallingDecoder(24000, stallMs = 0)))
            engine.play()
            val until = System.currentTimeMillis() + 5_000
            while (engine.framesRendered < 24000 && System.currentTimeMillis() < until) Thread.sleep(10)
            assertEquals(0.125, peak.toDouble(), 0.005)
        } finally { engine.close() }
    }
}
