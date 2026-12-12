package com.prism.music.playback

/** Desktop stand-in for the diagnostics log. */
object AudioDiagnostics {
    /** The shared effects (headphone correction, Prism Spatial) time their work only while this is on; off on the desktop. */
    @Volatile var enabled: Boolean = false

    fun log(kind: String, message: String) { if (System.getenv("PRISM_DIAG") != null) System.err.println("[$kind] $message") }

    /** An effect's time for [frames] frames at [rate] (the phone's per-effect cost line); unused while [enabled] is off. */
    @Suppress("UNUSED_PARAMETER")
    fun processed(name: String, startNs: Long, frames: Int, rate: Int) {}
}
