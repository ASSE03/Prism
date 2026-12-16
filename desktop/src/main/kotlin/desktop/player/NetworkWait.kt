package desktop.player

import com.prism.music.data.model.Song

/** What the player asks about the network when a stream can't be had (desktop/offline answers). */
interface PlayerNetwork {
    /** Whether this computer reached YouTube Music when last looked at. Never blocks. */
    fun online(): Boolean
    /** Something failed for want of a network: look again soon. */
    fun lookAgain()
    /** Whether [e] says the network wasn't there (no name, no connection, no answer in time), not that the song is refused. */
    fun noNetwork(e: Throwable): Boolean
    /** Whether [song] plays from this computer (a download, a file of the listener's). May read the disk. */
    fun here(song: Song): Boolean
}

/**
 * The player waiting for the network (W7, the phone's NetworkRetry): the song stays where it is and plays on once the
 * network is back. Offline it waits as long as it takes. With the network said to be there (a blip the check hasn't
 * noticed, one server that doesn't answer), only [ONLINE_WAITS_MS], one after the other; then the song is skipped with
 * the reason, as any song that won't play.
 */
internal class NetworkWait(val uid: Long, val key: Long, val atMs: Long, val midSong: Boolean, val sinceNs: Long, val waitMs: Long) {
    var lookedForNext = false

    companion object {
        val ONLINE_WAITS_MS = listOf(2_000L, 5_000L, 10_000L)
        /** After the network is back, a moment for it to settle (the phone's BACK_ONLINE_MS). */
        const val BACK_ONLINE_MS = 1_000L
        /** Offline this long, a song on this computer further on takes over (the phone's OFFLINE_GRACE_MS). */
        const val MOVE_ON_MS = 5_000L
    }
}
