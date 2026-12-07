package desktop.data

import com.prism.music.data.HistoryPause
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.BehaviorPrefs
import desktop.player.PlayerController
import desktop.player.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Keeps the play history the way the phone does (PlaybackService.flushPlayTime), from the player's state alone, so the
 * player itself is unchanged:
 * - a song's time is counted while it is heard (playing and not waiting for data), by the clock, as on the phone;
 * - when the song changes (or the same song starts over from its end: Repeat one, or the same song twice in a row),
 *   and when Prism closes, the song that was on is written to `play_events` if the phone's rule keeps it
 *   ([HistoryPause.keepsPlay]: heard at least the "counts as played" time, 10 s unless changed, history not paused,
 *   not a podcast episode), with the time it ended and how long it was heard;
 * - as each song starts (history not paused) it is saved in `songs` with its "last played" time, as the phone's
 *   LibraryRepository.recordPlayed does, so History can show it.
 * Not yet on the desktop: the queue kind as the play's `source` (null here) and taste exclusions (`excluded` false).
 *
 * Writes go one at a time on a thread of their own; [close] writes the song still on and waits for every write.
 */
class PlayHistory(
    private val database: () -> PrismDatabase,
    private val prefs: () -> BehaviorPrefs = { BehaviorPrefs() },
    /** A clock that only goes forward, in ms (heard time). */
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 },
    /** The wall clock (when a play happened). */
    private val now: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "prism-history").apply { isDaemon = true } }

    private var tracked: Song? = null
    private var heardMs = 0L
    /** When the song started being heard (elapsed clock), or -1 while it isn't. */
    private var heardSince = -1L
    private var lastPositionMs = 0L
    private var lastDurationMs = 0L
    private var closed = false

    /** Follows [player]'s state in [scope] until the scope ends. */
    fun watch(player: PlayerController, scope: CoroutineScope): Job = scope.launch { player.state.collect { onState(it) } }

    /** One state of the player. */
    @Synchronized
    fun onState(s: PlayerState) {
        if (closed) return
        val t = elapsedMs()
        // Time heard up to this state belongs to the song that was on.
        if (heardSince >= 0) heardMs += t - heardSince
        heardSince = -1
        val song = s.current
        val startedOver = song != null && song.id == tracked?.id && endedBefore() && s.positionMs < NEAR_MS
        if (song?.id != tracked?.id || startedOver) {
            flush()
            tracked = song
            if (song != null) started(song)
        }
        if (song != null && s.playing && !s.buffering) heardSince = t
        lastPositionMs = s.positionMs
        lastDurationMs = s.durationMs
    }

    /** The last state seen was at (or past) the song's end. */
    private fun endedBefore(): Boolean = lastDurationMs > 0 && lastPositionMs >= lastDurationMs - NEAR_MS

    /** Writes the song that was on, if the phone's rule keeps it, and starts counting from nothing. */
    private fun flush() {
        val song = tracked ?: return
        val ms = heardMs
        heardMs = 0
        if (!HistoryPause.keepsPlay(prefs(), ms, song.isEpisode, now())) return
        val event = PlayEventEntity(songId = song.id, timestamp = now(), playedMs = ms, source = null, excluded = false)
        write("play of ${song.id}") { db ->
            // The song's row first, so History's join finds it even if the start's write was missed.
            if (db.songs().get(song.id) == null) db.songs().upsert(song.toEntity())
            db.plays().insert(event)
        }
    }

    /** A song started: "last played" (Recently played), unless history is paused. */
    private fun started(song: Song) {
        if (song.isRss || HistoryPause.paused(prefs(), now())) return
        val at = now()
        write("start of ${song.id}") { db -> db.songs().upsert(song.toEntity(db.songs().get(song.id)).copy(lastPlayed = at)) }
    }

    private fun write(what: String, block: suspend (PrismDatabase) -> Unit) {
        writer.execute {
            runCatching { runBlocking { block(database()) } }
                .onFailure { System.err.println("history: couldn't save the $what: $it") }
        }
    }

    /** Waits for the writes so far (tests). */
    fun awaitWrites() {
        writer.submit {}.get(10, TimeUnit.SECONDS)
    }

    /** Writes the song still on (as the phone does when it closes) and waits for every write. */
    override fun close() {
        synchronized(this) {
            if (closed) return
            if (heardSince >= 0) heardMs += elapsedMs() - heardSince
            heardSince = -1
            flush()
            tracked = null
            closed = true
        }
        writer.shutdown()
        writer.awaitTermination(10, TimeUnit.SECONDS)
    }

    private companion object {
        /** How near a song's end and start a jump back has to be to count as starting over. */
        const val NEAR_MS = 3_000L
    }
}
