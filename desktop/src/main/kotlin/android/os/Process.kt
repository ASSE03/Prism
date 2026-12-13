package android.os

/** desktop/picture (B28): Android's thread priorities, for the shared VideoSync's threads (a computer leaves them be). */
object Process {
    const val THREAD_PRIORITY_BACKGROUND = 10
    @JvmStatic fun setThreadPriority(@Suppress("UNUSED_PARAMETER") priority: Int) {}
}
