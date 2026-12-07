package desktop.player

import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.data.stream.StreamException
import com.prism.music.tr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException
import kotlin.random.Random

/** What to save so the player picks up where it left off (persisting it comes later). */
data class ResumeInfo(
    val songs: List<Song>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    /** The shuffled play order (queue indices). */
    val order: List<Int>,
    val repeat: RepeatMode,
    val volume: Float,
)

/** Numbers for Stats for nerds and the checks. */
data class PlayerStats(
    /** From asking for a song to its first sound going out, plus the output's latency. */
    val timeToFirstSoundMs: Double?,
    /** From the last seek to its sound going out, plus the output's latency. */
    val lastSeekMs: Double?,
    val outputLatencyMs: Double,
    val framesRendered: Long,
    val underruns: Int,
    val outputReopens: Int,
)

/**
 * The desktop's player: Prism's queue rules over our own sound chain ([AudioEngine]: decks, mixing step, limiter, one
 * output). Every call is safe from the UI thread and returns at once; the work happens on the player's own thread, and
 * songs are opened (resolved, fetched, decoded) on loader threads.
 *
 * Like Android: Previous restarts a song that has played more than [restartAfterMs]; a song that won't play is tried
 * again from where it stopped (its link looked up afresh), then skipped with the reason in words after
 * [skipAfterFailureMs]; the next song is opened [prepareNextBeforeEndMs] before the end so it joins without a gap.
 */
class DesktopPlayer(
    private val opener: TrackOpener,
    output: AudioOutput = JavaSoundOutput(),
    initialVolume: Float = 1f,
    private val skipAfterFailureMs: Long = 1_500,
    private val prepareNextBeforeEndMs: Long = 20_000,
    private val restartAfterMs: Long = 3_000,
    private val tickMs: Long = 200,
    random: Random = Random.Default,
    /** Watch for the device stalling or changing and the computer sleeping (on for the real device). */
    watch: Boolean = output is JavaSoundOutput,
) : PlayerController, Closeable {
    val engine = AudioEngine(output)
    private val deck get() = engine.decks[0]

    private val _state = MutableStateFlow(PlayerState(volume = initialVolume))
    override val state: StateFlow<PlayerState> = _state

    private val control = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "prism-player").apply { isDaemon = true } }
    private val loader = Executors.newFixedThreadPool(2) { r -> Thread(r, "prism-open").apply { isDaemon = true } }
    private val ticker: ScheduledFuture<*>

    // Everything below is touched on the player's thread only (keyUid is read by positionNow too).
    private val queue = QueueModel(random)
    private val keyUid = ConcurrentHashMap<Long, Long>()
    private val keySeq = AtomicLong(1)
    @Volatile private var currentKey = -1L
    private var currentUid = -1L
    private var currentTrack: Track? = null
    private var token = 0L
    private var playWhenReady = false
    private var ended = false
    private var recovering = false
    private var failing: Long? = null
    private val retries = HashMap<Long, Int>()
    /**
     * Songs skipped for failing since sound last played: once it's the whole queue, it stops (repeat all would loop).
     * Starts again at 0 when the listener picks songs (a new queue, a skip, Next, Previous, a restore).
     */
    private var failuresInARow = 0
    private var positionMs = 0L
    private var durationMs = 0L
    private var format: String? = null
    private var error: String? = null
    /** [PlayerState.playKey]: one more for each new listen. */
    private var playKey = 0L

    private class Prepared(val uid: Long, val key: Long) { var track: Track? = null; var failed = false }
    private var prepared: Prepared? = null

    // Metrics
    @Volatile private var startNs = 0L
    @Volatile private var seekNs = 0L
    @Volatile private var firstSoundMs: Double? = null
    @Volatile private var seekMs: Double? = null

    /** The last lines of what the player did, for a diagnostics log. */
    val log = java.util.concurrent.ConcurrentLinkedDeque<String>()
    private fun diag(line: String) {
        log.addLast("${java.time.LocalTime.now().withNano(0)} $line")
        while (log.size > 300) log.pollFirst()
        if (System.getProperty("prism.playerLog") != null) System.err.println("player: $line")
    }

    private val watcher = if (watch) OutputWatch(engine, ::diag) else null

    init {
        engine.volume = initialVolume
        engine.listener = object : EngineListener {
            override fun onOutputReopened(reason: String, at: Pair<Long, Double>?) = post { outputReopened(reason, at) }
            override fun onUnderrun(at: Pair<Long, Double>?) = post {
                diag("sound ran out at ${at?.let { (it.second / 1000).toLong() }} ms (ready ${deck.readyFrames} frames)")
            }
            override fun onOutputFailed(error: Exception) = post {
                this@DesktopPlayer.error = tr(R.string.d_override_sound_output_not_responding); diag("sound output: ${error.message}"); publish()
            }
        }
        deck.listener = object : DeckListener {
            override fun onNextTaken(deck: Deck, key: Long) = post { diag("decoding the next song (key $key)") }
            override fun onDecodeError(deck: Deck, key: Long, error: Exception, decodedUs: Long) = post { decodeFailed(key, error, decodedUs) }
        }
        ticker = control.scheduleWithFixedDelay({ runCatching { tick() }.onFailure { diag("tick: $it") } }, tickMs, tickMs, TimeUnit.MILLISECONDS)
    }

    private fun post(block: () -> Unit) {
        if (control.isShutdown) return
        control.execute { runCatching(block).onFailure { diag("error: $it") } }
    }

    // ---------------------------------------------------------------- PlayerController

    override fun playQueue(songs: List<Song>, startIndex: Int, startMs: Long) = post {
        failuresInARow = 0
        queue.set(songs, startIndex)
        if (queue.current == null) stopAll() else startCurrent(startMs, play = true)
    }

    override fun playNext(songs: List<Song>) = post {
        val wasEmpty = queue.current == null
        if (wasEmpty) failuresInARow = 0
        queue.insertNext(songs)
        if (wasEmpty && queue.current != null) startCurrent(0, play = true) else { refreshNext(); publish() }
    }

    override fun addToQueue(songs: List<Song>) = post {
        val wasEmpty = queue.current == null
        if (wasEmpty) failuresInARow = 0
        queue.add(songs)
        if (wasEmpty && queue.current != null) startCurrent(0, play = true) else { refreshNext(); publish() }
    }

    override fun removeAt(index: Int) = post {
        when (queue.removeAt(index)) {
            QueueModel.Removed.NOT_PLAYING -> { refreshNext(); publish() }
            QueueModel.Removed.PLAYING_MOVED_ON -> { failuresInARow = 0; startCurrent(0, play = playWhenReady) }
            QueueModel.Removed.PLAYING_WAS_LAST -> if (queue.current == null) stopAll() else startCurrent(0, play = false)
        }
    }

    override fun move(from: Int, to: Int) = post { queue.move(from, to); refreshNext(); publish() }

    override fun skipTo(index: Int) = post {
        if (index !in 0 until queue.size) return@post
        queue.skipTo(index)
        failuresInARow = 0
        startCurrent(0, play = true)
    }

    override fun play() = post {
        if (queue.current == null) return@post
        playWhenReady = true
        when {
            ended -> { ended = false; startCurrent(0, play = true) }
            // Stopped after a song failed (or before one opened): Play opens it again where it stood, afresh.
            currentTrack == null && !opening -> { retries.clear(); failuresInARow = 0; startCurrent(positionMs, play = true, newPlay = false) }
            else -> engine.play()
        }
        publish()
    }

    override fun pause() = post {
        playWhenReady = false
        engine.pause()
        publish()
    }

    override fun next() = post {
        val i = queue.nextIndex(auto = false) ?: return@post
        queue.moveTo(i)
        failuresInARow = 0
        startCurrent(0, play = playWhenReady)
    }

    override fun previous() = post {
        val pos = positionNowLocked()
        val before = queue.previousIndex()
        if (pos > restartAfterMs || before == null) seekLocked(0)
        else { queue.moveTo(before); failuresInARow = 0; startCurrent(0, play = playWhenReady) }
    }

    override fun seekTo(ms: Long) = post { seekLocked(ms) }

    override fun setVolume(volume: Float) {
        val v = volume.coerceIn(0f, 1f)
        engine.volume = v
        post { publish() }
    }

    override fun setShuffle(on: Boolean) = post { queue.setShuffle(on); refreshNext(); publish() }

    override fun setRepeat(mode: RepeatMode) = post { queue.repeat = mode; refreshNext(); publish() }

    override fun positionNow(): Long {
        val p = engine.position() ?: return _state.value.positionMs
        return if (p.first == currentKey) (p.second / 1000).toLong() else _state.value.positionMs
    }

    // ---------------------------------------------------------------- extras

    /** What to save to pick up where the listener left off. */
    @Volatile var resumeInfo: ResumeInfo? = null; private set

    /** Puts a saved queue back, at its position, without playing. */
    fun restore(info: ResumeInfo) = post {
        queue.restore(info.songs, info.index, info.shuffle, info.order)
        queue.repeat = info.repeat
        failuresInARow = 0
        engine.volume = info.volume.coerceIn(0f, 1f)
        if (queue.current == null) stopAll() else startCurrent(info.positionMs, play = false)
    }

    fun stats() = PlayerStats(
        timeToFirstSoundMs = firstSoundMs,
        lastSeekMs = seekMs,
        outputLatencyMs = engine.outputLatencyMs(),
        framesRendered = engine.framesRendered,
        underruns = engine.underruns,
        outputReopens = engine.reopens,
    )

    /** Opens the sound device again (a "sound output" button; the watch does it by itself when the device goes). */
    fun reopenOutput() { engine.dropOutput(); post { if (playWhenReady) engine.play() } }

    /** The play order as queue indices (tests). */
    fun playOrder(): List<Int> = callOnPlayer { queue.playOrder() }

    /** Runs [block] on the player's thread and waits for it (tests, and saving). */
    fun <T> callOnPlayer(block: () -> T): T = control.submit<T> { block() }.get(10, TimeUnit.SECONDS)

    override fun close() {
        watcher?.close()
        ticker.cancel(false)
        runCatching { control.submit { currentTrack = null; prepared = null }.get(2, TimeUnit.SECONDS) }
        control.shutdownNow()
        loader.shutdownNow()
        engine.close()
    }

    // ---------------------------------------------------------------- on the player's thread

    /** A song is being opened for [startCurrent]. */
    private var opening = false

    private fun newKey(uid: Long): Long = keySeq.getAndIncrement().also { keyUid[it] = uid }

    /**
     * Starts the queue's current song at [startMs] (the old sound stops at once). [newPlay] false: the same listen goes on
     * (a retry, a seek that had to open the song again, the output reopening), unless it is another song.
     */
    private fun startCurrent(startMs: Long, play: Boolean, newPlay: Boolean = true) {
        val e = queue.current ?: return stopAll()
        val myToken = ++token
        if (newPlay || e.uid != currentUid) playKey++
        if (e.uid != currentUid) retries.clear()
        failing = null; ended = false; recovering = false
        playWhenReady = play
        val key = newKey(e.uid)
        // Next pressed (or the song ended) while the next song was already open: it plays at once.
        // Taken back off the deck in one step, so a deck that just took it as its next song keeps it.
        val reuse = prepared?.takeIf { it.uid == e.uid && it.track != null && startMs == 0L }
            ?.takeIf { p -> deck.detachNext()?.let { t -> if (t === p.track) true else { deck.setNext(t); false } } == true }
        if (reuse != null) prepared = null
        cancelPrepared()
        currentUid = e.uid; currentKey = key
        currentTrack = null
        positionMs = startMs
        durationMs = e.song.durationSec * 1000L
        format = null
        startNs = System.nanoTime(); firstSoundMs = null
        deck.clear()
        engine.flush(key, startMs * 1000.0)
        if (play) engine.play() else engine.pause()
        diag("start ${e.song.id} \"${e.song.title}\" at ${startMs} ms${if (reuse != null) " (already open)" else ""}")
        opening = false
        if (reuse != null) {
            keyUid[reuse.key] = e.uid
            currentKey = reuse.key
            engine.flush(reuse.key, 0.0)
            opened(myToken, e.uid, reuse.key, Result.success(reuse.track!!), startMs)
            return
        }
        opening = true
        publish()
        loader.execute {
            val r = runCatching { opener.open(e.song, startMs, key) }
            post { opened(myToken, e.uid, key, r, startMs) }
            if (control.isShutdown) r.getOrNull()?.close()
        }
    }

    private fun opened(myToken: Long, uid: Long, key: Long, r: Result<Track>, startMs: Long) {
        if (myToken != token) { r.getOrNull()?.close(); return }
        opening = false
        r.onSuccess { t ->
            currentTrack = t
            format = t.format
            t.decoder.durationUs.takeIf { it > 0 }?.let { durationMs = it / 1000 }
            deck.load(t)
            if (playWhenReady) engine.play()
            diag("opened $uid: ${t.format}, ${durationMs} ms")
        }.onFailure { e ->
            diag("couldn't open $uid: $e")
            tryAgainOrSkip(uid, key, e as? Exception ?: RuntimeException(e), startMs, midSong = false)
        }
        publish()
    }

    /** A song failed while playing, [decodedUs] in. */
    private fun decodeFailed(key: Long, e: Exception, decodedUs: Long) {
        val uid = keyUid[key] ?: return
        if (deck.currentKey != key) return
        // Not known when it failed before decoding anything of a song opened part-way in: where it was to start.
        val atMs = if (decodedUs >= 0) decodedUs / 1000 else positionMs
        diag("song $uid failed at $atMs ms: $e")
        tryAgainOrSkip(uid, key, e, atMs, midSong = true)
    }

    /**
     * As Android: a song that failed is tried again from where it stopped with its link looked up afresh (once after a
     * refusal, whose link the reader already renewed; twice after network trouble), then skipped with the reason.
     */
    private fun tryAgainOrSkip(uid: Long, key: Long, e: Exception, atMs: Long, midSong: Boolean) {
        val i = queue.indexOf(uid)
        val entry = queue.entries.getOrNull(i) ?: return
        val tries = retries[uid] ?: 0
        val limit = if (e is StreamRefusedException) 1 else 2
        if (tries < limit) {
            retries[uid] = tries + 1
            val code = (e as? StreamRefusedException)?.code
            if (e !is LinkChangedException) opener.forget(entry.song, refused = code == 403, unavailable = code != null && code in 500..599)
            diag("trying $uid again from $atMs ms (${tries + 1} of $limit)")
            if (!midSong) {
                if (uid == currentUid) startCurrent(atMs, playWhenReady, newPlay = false)
                return
            }
            recovering = true
            val myToken = token
            loader.execute {
                val r = runCatching { opener.open(entry.song, atMs, key) }
                post {
                    if (myToken != token || deck.currentKey != key) { r.getOrNull()?.close(); return@post }
                    recovering = false
                    r.onSuccess { t ->
                        if (uid == currentUid) { currentTrack = t; format = t.format }
                        deck.continueWith(t)
                    }.onFailure { e2 -> tryAgainOrSkip(uid, key, e2 as? Exception ?: RuntimeException(e2), atMs, midSong = true) }
                }
            }
            return
        }
        failAndSkip(entry, e)
    }

    private fun failAndSkip(entry: QueueEntry, e: Exception) {
        recovering = false
        val why = friendly(e).trimEnd('.', ' ')
        val title = entry.song.title
        diag("${entry.song.id} won't play: $e")
        if (entry.uid != currentUid) return // the song after this one; its turn opens it again
        failuresInARow++
        // Repeat all wraps: a whole round of songs failing (or a lone song) stops instead of going round forever.
        val next = queue.nextIndex(auto = false)
        val hasNext = next != null && next != queue.index && failuresInARow < queue.size
        if (hasNext) {
            error = tr(R.string.moving_on_after_refusal, title, why)
            failing = entry.uid
            control.schedule({
                runCatching {
                    if (failing == entry.uid && queue.current?.uid == entry.uid) {
                        queue.nextIndex(auto = false)?.let { queue.moveTo(it); startCurrent(0, play = true) }
                    }
                }
            }, skipAfterFailureMs, TimeUnit.MILLISECONDS)
        } else {
            error = tr(R.string.stopped_after_refusal, title, why)
            // Stopped where it was heard; the failed song is let go, so Play opens it again from there.
            positionMs = positionNowLocked()
            playWhenReady = false
            engine.pause()
            currentTrack = null
            deck.clear()
        }
        publish()
    }

    private fun seekLocked(ms: Long) {
        val e = queue.current ?: return
        val target = ms.coerceIn(0, if (durationMs > 0) durationMs else Long.MAX_VALUE)
        val t = currentTrack
        seekNs = System.nanoTime(); seekMs = null
        ended = false
        if (t == null || deck.currentKey != currentKey) { startCurrent(target, playWhenReady, newPlay = false); return }
        positionMs = target
        deck.seek(target * t.decoder.sampleRate / 1000)
        engine.flush(currentKey, target * 1000.0)
        if (playWhenReady) engine.play()
        diag("seek ${e.song.id} to $target ms")
        publish()
    }

    private fun cancelPrepared() {
        val p = prepared ?: return
        prepared = null
        val t = p.track ?: return // still opening: its result is dropped when it comes
        // Taken off the deck in one step. One the deck already took (decoding it behind the playing song) is the
        // deck's to close; it's stopped before, so it isn't heard, and the song's end starts what is next now.
        when {
            deck.detachNext() === t -> t.close()
            deck.currentKey == p.key -> deck.stopBefore(p.key)
            else -> t.close()
        }
    }

    /**
     * After the queue changed: a prepared next song that isn't next any more is let go, also when the deck already took
     * it (onNextTaken arrives later than the deck takes it, so the deck itself is asked).
     */
    private fun refreshNext() {
        val p = prepared ?: return
        val wanted = queue.nextIndex(auto = true)?.let { queue.entries[it].uid }
        if (p.uid != wanted) cancelPrepared()
    }

    private fun prepareNext() {
        val i = queue.nextIndex(auto = true) ?: return
        val e = queue.entries[i]
        val key = newKey(e.uid)
        val p = Prepared(e.uid, key)
        prepared = p
        val myToken = token
        diag("preparing the next song ${e.song.id}")
        loader.execute {
            val r = runCatching { opener.open(e.song, 0, key) }
            post {
                if (myToken != token || prepared !== p) { r.getOrNull()?.close(); return@post }
                r.onSuccess { t -> p.track = t; deck.setNext(t) }
                    .onFailure { ex -> p.failed = true; diag("couldn't prepare ${e.song.id}: $ex") }
            }
        }
    }

    private fun outputReopened(reason: String, at: Pair<Long, Double>?) {
        diag("sound output reopened: $reason")
        if (at == null || at.first != currentKey) return
        val t = currentTrack ?: return
        if (deck.currentKey == currentKey) {
            deck.seek((at.second * t.decoder.sampleRate / 1e6).toLong())
            engine.flush(currentKey, at.second)
        } else startCurrent((at.second / 1000).toLong(), playWhenReady, newPlay = false)
    }

    private fun positionNowLocked(): Long {
        val p = engine.position()
        return if (p != null && p.first == currentKey) (p.second / 1000).toLong() else positionMs
    }

    private fun tick() {
        val p = engine.position()
        if (p != null) {
            val uid = keyUid[p.first]
            if (p.first != currentKey && uid != null && p.first == prepared?.key) advanced(p.first, uid)
            if (p.first == currentKey) positionMs = (p.second / 1000).toLong()
        }
        // Metrics: when the new sound went out.
        val soundAt = engine.soundStartNs
        if (firstSoundMs == null && startNs > 0 && soundAt > startNs) firstSoundMs = (soundAt - startNs) / 1e6 + engine.outputLatencyMs()
        if (seekMs == null && seekNs > 0 && soundAt > seekNs) seekMs = (soundAt - seekNs) / 1e6 + engine.outputLatencyMs()

        // Sound of the current song went out: songs failing in a row start counting again.
        if (p != null && p.first == currentKey && soundAt > startNs) failuresInARow = 0

        val t = currentTrack
        if (t != null && !recovering && failing == null && !ended && playWhenReady && engine.allPlayed() && deck.currentKey != null) onEnded()
        if (t != null && prepared == null && failing == null && !ended && durationMs > 0 && durationMs - positionMs <= prepareNextBeforeEndMs) prepareNext()
        publish()
    }

    /** The next song is being heard now (it joined gaplessly). */
    private fun advanced(key: Long, uid: Long) {
        val p = prepared
        val i = queue.indexOf(uid)
        if (i < 0) return
        queue.moveTo(i)
        if (uid != currentUid) retries.clear()
        playKey++ // the next song, or Repeat one coming round
        currentUid = uid; currentKey = key
        currentTrack = p?.track
        prepared = null
        format = currentTrack?.format
        durationMs = currentTrack?.decoder?.durationUs?.takeIf { it > 0 }?.div(1000) ?: (queue.current!!.song.durationSec * 1000L)
        error = null
        diag("now playing ${queue.current?.song?.id} (gapless)")
    }

    /** Everything was played and nothing follows on the deck. */
    private fun onEnded() {
        val i = queue.nextIndex(auto = true)
        if (i != null) { queue.moveTo(i); startCurrent(0, play = true); return }
        ended = true
        playWhenReady = false
        engine.pause()
        // Where the sound really ended (a WebM's stated length is rounded; its end padding is what's exact).
        positionMs = engine.position()?.takeIf { it.first == currentKey }?.let { (it.second / 1000).toLong() } ?: durationMs
        durationMs = positionMs
        diag("end of the queue")
    }

    private fun stopAll() {
        token++
        cancelPrepared()
        deck.clear()
        engine.pause()
        currentTrack = null; currentKey = -1; currentUid = -1
        playWhenReady = false; positionMs = 0; durationMs = 0; format = null
        publish()
    }

    private fun publish() {
        val buffering = playWhenReady && !ended && failing == null && (currentTrack == null || engine.position()?.first != currentKey ||
            deck.readyFrames == 0 && !deck.drained)
        _state.value = PlayerState(
            queue = queue.entries.map { it.song },
            index = queue.index,
            playing = playWhenReady,
            buffering = buffering,
            positionMs = positionMs,
            durationMs = durationMs,
            volume = engine.volume,
            shuffle = queue.shuffle,
            repeat = queue.repeat,
            error = error,
            format = format,
            playKey = playKey,
            skipping = failing != null,
            remaining = queue.remaining(),
        )
        resumeInfo = ResumeInfo(queue.entries.map { it.song }, queue.index, positionMs, queue.shuffle, queue.playOrder(), queue.repeat, engine.volume)
    }

    /** The listener's words for what went wrong (Prism's own messages, as Android's friendlyMessage). */
    private fun friendly(e: Throwable): String {
        val chain = generateSequence(e) { it.cause }.take(8).toList()
        return when {
            chain.any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException } -> tr(R.string.you_re_offline_check_your_connection)
            chain.any { it is SocketTimeoutException } -> tr(R.string.prism_music_took_too_long_to)
            chain.any { it is SSLException } -> tr(R.string.couldn_t_connect_securely_on_public)
            else -> chain.firstOrNull { it is StreamException }?.message?.takeIf { it.isNotBlank() }
                ?: chain.mapNotNull { it.message }.firstOrNull { it.isNotBlank() && it.length <= 160 && !it.contains("Exception") && !it.startsWith("java.") }
                ?: tr(R.string.playback_failed)
        }
    }
}
