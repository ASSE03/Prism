package desktop.player

import com.prism.music.data.model.Song
import kotlinx.coroutines.flow.StateFlow

/**
 * What the desktop's screens see of the player: the queue, the song playing and the transport. The screens only ever
 * talk to this; the engine behind it (decoders, output, gapless, later two decks for Mix) is free to change.
 * Everything here is safe to call from the UI thread; nothing blocks.
 */
interface PlayerController {
    val state: StateFlow<PlayerState>

    /** Replaces the queue with [songs] and starts [startIndex] (at [startMs]). */
    fun playQueue(songs: List<Song>, startIndex: Int = 0, startMs: Long = 0)
    fun playNext(songs: List<Song>)
    fun addToQueue(songs: List<Song>)
    fun removeAt(index: Int)
    fun move(from: Int, to: Int)
    fun skipTo(index: Int)

    fun play()
    fun pause()
    fun togglePlay() = if (state.value.playing) pause() else play()
    fun next()
    /** Back to the start of the song when it has played a few seconds, else the song before. */
    fun previous()
    fun seekTo(ms: Long)
    /** 0..1, the player's own volume (never the system's). */
    fun setVolume(volume: Float)
    fun setShuffle(on: Boolean)
    fun setRepeat(mode: RepeatMode)

    /** The position right now (state's [PlayerState.positionMs] is updated a few times a second; this is exact). */
    fun positionNow(): Long
}

enum class RepeatMode { OFF, ALL, ONE }

data class PlayerState(
    val queue: List<Song> = emptyList(),
    val index: Int = -1,
    val playing: Boolean = false,
    /** Loading or waiting for data while it should be playing. */
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val volume: Float = 1f,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    /** The last problem, in words for the listener (from Prism's own messages), or null. */
    val error: String? = null,
    /** What is playing, for Stats for nerds: "itag 251 opus 160 kbps 48 kHz", or null. */
    val format: String? = null,
    /**
     * Goes up each time a song starts as a new listen: another song, or the same one again (Repeat one coming round,
     * picked again, played again after the queue ended). Not on a seek, Previous back to the start, a retry or the
     * output reopening: those are the same listen, as on the phone (a new play there is a media item transition).
     */
    val playKey: Long = 0,
    /** A song that won't play is waiting to be skipped: nothing is heard meanwhile. */
    val skipping: Boolean = false,
    /**
     * Songs left in play order, the playing one included (with Shuffle on, [index] is the queue's own place, not the
     * play order's); -1 when the player doesn't say ([songsLeft] then counts from [index]).
     */
    val remaining: Int = -1,
) {
    val current: Song? get() = queue.getOrNull(index)

    /** Songs left to play, the playing one included: [remaining], or counted from [index] when that isn't known. */
    val songsLeft: Int get() = if (remaining >= 0) remaining else if (index < 0) 0 else (queue.size - index).coerceAtLeast(0)
}
