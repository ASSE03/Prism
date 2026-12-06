package com.prism.music.playback

/** Spike stand-in: on Android, Tempo sits in MixTempo.kt beside MediaCodec code; a :core would move the data class out. */
data class Tempo(val bpm: Double, val confidence: Double, val firstSoundMs: Long, val lastSoundMs: Long, val firstBeatMs: Long, val outroBeatMs: Long, val steady: Boolean = true) {
    val periodMs: Double get() = 60_000.0 / bpm
}
