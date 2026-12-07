package desktop.foryou

import com.prism.music.data.foryou.RadioTopUp
import com.prism.music.data.model.Song
import desktop.player.PlayerController
import desktop.player.PlayerState
import desktop.player.RepeatMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Radio when the queue ends (the phone's PlaybackService.maybeAutoplay), from outside the player: it watches the
 * player's state and, when the queue is down to its last few songs (three, as on the phone), asks for more and adds
 * them with [PlayerController.addToQueue]. Not with Repeat on (the queue comes round again), not after a podcast
 * episode, and only with Autoplay on, except for a song's radio ([startSongRadio]), which keeps going whatever Autoplay
 * says, as on the phone. One look per queue: while it looks, and after a look that found nothing, the same queue isn't
 * asked about again; a queue replaced meanwhile doesn't get the songs.
 */
class QueueEndRadio(
    private val player: PlayerController,
    /** The phone's radio rules ([RadioFeeder.more]); null or empty: nothing to add. */
    private val more: suspend (queue: List<Song>, seed: String, continuation: String?, songRadio: Boolean) -> RadioTopUp.Answer?,
    /** The phone's Autoplay setting (on by default there). */
    private val autoplay: () -> Boolean = { true },
) {
    /** The radio a queue carries on with: the queue it started as, the song it follows and where YouTube's list is. */
    private class Run(val base: List<String>, val seed: String, val continuation: String?, val songRadio: Boolean)

    private var run: Run? = null
    private var job: Job? = null
    /** The queue a look was made for (in progress, or found nothing). */
    private var triedFor: List<String>? = null

    /** Follows the player in [scope] until the scope ends. */
    fun watch(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) { player.state.collect { onState(it, this) } }

    /** [songs] start as a song's radio (the first is the song): when they near their end, the radio carries on. */
    @Synchronized
    fun startSongRadio(songs: List<Song>, continuation: String?) {
        if (songs.isEmpty()) return
        job?.cancel()
        job = null
        triedFor = null
        player.playQueue(songs, 0)
        run = Run(songs.map { it.id }, songs.first().id, continuation, songRadio = true)
    }

    /** One state of the player; a look for more starts in [scope] when it's due. */
    @Synchronized
    fun onState(s: PlayerState, scope: CoroutineScope) {
        val queue = s.queue
        if (queue.isEmpty() || s.index < 0) return
        val ids = queue.map { it.id }
        // A queue that isn't the radio's any more (replaced by another) starts afresh.
        val current = run?.takeIf { startsWith(ids, it.base) }
        if (current == null) run = null
        val songRadio = current?.songRadio == true
        if (!autoplay() && !songRadio) return
        if (s.current?.isEpisode == true) return
        if (!songRadio && s.repeat != RepeatMode.OFF) return
        if (queue.size - s.index > LEFT) return
        if (job?.isActive == true || triedFor == ids) return
        triedFor = ids
        val seed = current?.seed ?: queue.last().id.takeIf { it.isNotBlank() } ?: return
        job = scope.launch(Dispatchers.Default) {
            val answer = runCatching { more(queue, seed, current?.continuation, songRadio) }
                .onFailure { System.err.println("radio: couldn't add more: $it") }.getOrNull()
            synchronized(this@QueueEndRadio) {
                // Replaced, or Autoplay switched off, while it looked.
                if (!startsWith(player.state.value.queue.map { it.id }, ids)) return@launch
                if (!autoplay() && !songRadio) return@launch
                if (answer == null || answer.add.isEmpty()) return@launch
                run = Run(current?.base ?: ids, answer.seed, answer.continuation, songRadio)
                player.addToQueue(answer.add)
            }
        }
    }

    private fun startsWith(list: List<String>, prefix: List<String>) = list.size >= prefix.size && list.subList(0, prefix.size) == prefix

    companion object {
        /** Songs left in the queue (the playing one included) when more are looked for: the phone's. */
        const val LEFT = 3
    }
}
