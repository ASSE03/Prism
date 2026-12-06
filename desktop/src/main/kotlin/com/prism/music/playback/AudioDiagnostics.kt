package com.prism.music.playback

/** Desktop spike stand-in for the diagnostics log. */
object AudioDiagnostics {
    fun log(kind: String, message: String) { if (System.getenv("PRISM_DIAG") != null) System.err.println("[$kind] $message") }
}
