package com.prism.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** 1.8.8.5: the level a skip-blend matches the chosen song to ([LevelMeter]). */
class LevelMeterTest {
    private val rate = 48_000

    /** [ms] of a sine at [amp], fed in 10 ms buffers (stereo). */
    private fun feed(l: LevelMeter.Level, amp: Double, ms: Int) {
        val n = rate / 100
        repeat(ms / 10) {
            var sum = 0.0
            for (i in 0 until n) { val x = amp * sin(2 * PI * 440 * i / rate); sum += 2 * x * x }
            l.add(sum, 2 * n, 0.01)
        }
    }

    @Test fun notGivenUntilIt_sHeardAMoment() {
        val l = LevelMeter.Level()
        assertTrue(l.db.isNaN())
        feed(l, 0.5, 100)
        assertTrue(l.db.isNaN())
        feed(l, 0.5, 100)
        assertTrue(!l.db.isNaN())
    }

    @Test fun aSineIsItsRmsLevel() {
        val l = LevelMeter.Level()
        feed(l, 0.5, 2_000)
        // A sine's RMS is amp / sqrt 2: 0.354, -9.03 dBFS.
        assertEquals(-9.03f, l.db, 0.1f)
    }

    @Test fun itFollowsAChangeWithinAFewTenthsOfASecond() {
        val l = LevelMeter.Level()
        feed(l, 0.05, 2_000) // -29 dBFS
        feed(l, 0.5, 1_200)  // to -9
        assertEquals(-9.03f, l.db, 0.5f)
    }

    /** [ms] of buffers whose loudest sample is [top] (10 ms each, [amp]'s RMS). */
    private fun feedPeaks(l: LevelMeter.Level, amp: Double, top: Double, ms: Int) {
        val n = rate / 100
        repeat(ms / 10) { l.add(2 * n * amp * amp / 2, 2 * n, 0.01, top) }
    }

    @Test fun itHoldsThePeakAndLetsGoSlowly() {
        // C14 (1.8.9.5 check): the skip-blend keeps two players' peaks under full scale together.
        val l = LevelMeter.Level()
        assertTrue(l.peak.isNaN())
        feedPeaks(l, 0.3, 0.98, 500)
        assertEquals(0.98f, l.peak, 1e-4f)
        // A quiet stretch: the peak is still mostly held a second later (it covers the sound waiting in the player) ...
        feedPeaks(l, 0.05, 0.1, 1_000)
        assertEquals(0.98 * kotlin.math.exp(-1.0 / LevelMeter.Level.PEAK_RELEASE_S), l.peak.toDouble(), 0.01)
        // ... and a louder one is taken at once.
        feedPeaks(l, 0.3, 1.0, 10)
        assertEquals(1f, l.peak, 1e-4f)
        l.clear()
        assertTrue(l.peak.isNaN())
    }

    @Test fun aFlushStartsAfresh() {
        val l = LevelMeter.Level()
        feed(l, 0.5, 1_000)
        l.clear()
        assertTrue(l.db.isNaN())
    }
}
