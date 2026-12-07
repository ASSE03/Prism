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
) {
    val current: Song? get() = queue.getOrNull(index)
}
