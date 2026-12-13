package desktop.player

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A step on the mixed sound, in place, before the taps and the volume: where the equalizer, volume leveling and the like
 * go. (Speed and pitch change a song's length, so they belong on each deck before the mix.)
 */
fun interface SoundStage {
    fun process(data: FloatArray, frames: Int, rate: Int)
}

/** Hears the mixed sound before the player's volume (the visualizer, and tests that check samples). */
fun interface SoundTap {
    fun onSound(data: FloatArray, frames: Int, rate: Int)
}

/** What the engine tells the player. Called on the render thread. */
interface EngineListener {
    /**
     * The sound device stopped taking sound (gone, stalled, or after sleep) and was opened again. What was queued for it
     * is lost: [at] is the song and time that was being heard, to carry on from.
     */
    fun onOutputReopened(reason: String, at: Pair<Long, Double>?) {}
    /** The device can't be opened at all right now. */
    fun onOutputFailed(error: Exception) {}
    /** Sound ran out mid-song (the decks had nothing ready); [at] is what was being heard. */
    fun onUnderrun(at: Pair<Long, Double>?) {}
}

/**
 * The sound chain: two decks (each its song, resampled to the output rate, through skip silence and speed & pitch) →
 * mixing step (each deck's gain, for a later crossfade, and each song's volume leveling, [setSongGain]) → the fade
 * (fade on pause, the sleep timer's, [fadeTo]) → [stages] (the equalizer later) → [taps] (the visualizer) → the
 * player's volume → soft limiter → one long-lived output. A render thread pulls [blockFrames] at a
 * time and writes them to the output, which paces it.
 *
 * Every written piece is noted with its song and content time, so the position is exact to the frame the device is
 * playing ([position]), and the song shown changes the moment the next one is heard, not when it's decoded.
 */
class AudioEngine(
    val output: AudioOutput,
    val rate: Int = 48000,
    private val blockFrames: Int = 480,
    /** Sound gathered after a flush before it starts (200 ms). */
    private val prebufferFrames: Int = 9600,
) {
    val decks = arrayOf(Deck("A", rate), Deck("B", rate))
    /** Each deck's gain in the mix (crossfade later); deck B is silent until something uses it. */
    val deckGain = floatArrayOf(1f, 0f)

    @Volatile var listener: EngineListener? = null
    val taps = CopyOnWriteArrayList<SoundTap>()
    /** Steps on the mix, in order (the equalizer later). */
    val stages = CopyOnWriteArrayList<SoundStage>()

    /** The player's own volume, 0..1 (the system's is never touched). Changes ramp over one block. */
    @Volatile var volume: Float = 1f
    /** No sound out at all, whatever [volume] says (casting: the speaker plays instead). */
    @Volatile var silent: Boolean = false
    /**
     * The gain the last block ended at. After a start, Play or a flush it's unset, so the first block is at the volume
     * itself (volume 0 is silent from the first sample; nothing ramps down from an old volume).
     */
    private var gainNow = Float.NaN
    @Volatile private var resetGain = true

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    @Volatile private var playing = false
    @Volatile private var running = true
    private var pendingFlush = false
    /** While a seek's sound is on its way: the song and time to report. */
    @Volatile private var pending: Pair<Long, Double>? = null

    /** What has been written to the output and not yet been passed by the device, in order. */
    private class Piece(val outStart: Long, val frames: Int, val key: Long, val startUs: Double, val usPerFrame: Double)

    // Volume leveling: each song's gain (by its key), eased to over [levelRampSec] of it.
    private class Level(val gain: Float, val rampSec: Float)
    private val levels = java.util.concurrent.ConcurrentHashMap<Long, Level>()
    /** The leveling gain the last block ended at, and the song it was for. */
    private var levelNow = 1f
    private var levelKey = Long.MIN_VALUE

    /**
     * Song [key]'s volume leveling, in dB. Its sound starts at this gain; a change later, once it plays, eases in over
     * [rampSec] (the phone's two seconds mid-song; a tenth before its sound starts).
     */
    fun setSongGain(key: Long, db: Float, rampSec: Float = 0.1f) { levels[key] = Level(Leveling.linear(db), rampSec) }
    fun forgetSongGain(key: Long) { levels.remove(key) }
    /** Forgets every song's leveling but [keys]'. */
    fun keepSongGains(keys: Set<Long>) { levels.keys.retainAll(keys) }
    /** The leveling gain being applied now (diagnostics, tests). */
    val levelGain: Float get() = levelNow

    // The fade (fade on pause and play, the sleep timer's): a gain on the sound before the taps and the volume.
    @Volatile private var fadeTarget = 1f
    @Volatile private var fadeFramesLeft = 0L
    @Volatile private var fadeSquared = false
    private var fadeFrom = 1f
    private var fadeTotal = 0L
    @Volatile private var fadeNew = false
    /** The fade's gain now (1: none). */
    @Volatile var fadeGain = 1f; private set

    /**
     * Fades the sound to [target] (0..1) over [ms] of sound, on a squared curve as the phone's ([squared]: the gain
     * goes as the square of the way through; else straight). [ms] 0 sets it at once.
     */
    fun fadeTo(target: Float, ms: Long, squared: Boolean = true) {
        fadeTarget = target.coerceIn(0f, 1f)
        fadeSquared = squared
        fadeFramesLeft = ms * rate / 1000
        fadeNew = true
        if (ms <= 0) fadeGain = fadeTarget
    }
    private val timeline = ArrayDeque<Piece>()
    private val timelineLock = Any()
    @Volatile private var written = 0L
    /** Frames of the block being written now (counted as not played until the write is done). */
    @Volatile private var inFlight = 0
    private var lastPiece: Piece? = null

    // Stats
    @Volatile var framesRendered = 0L; private set
    @Volatile var underruns = 0; private set
    @Volatile var reopens = 0; private set
    @Volatile var lastWriteStartNs = 0L; private set
    @Volatile var inWrite = false; private set
    /** Wall time the first frame of the current play went to the output (for time-to-first-sound). */
    @Volatile var firstWriteNs = 0L
    /** When sound after the last [flush] (a new song, a seek) first went to the output. */
    @Volatile var soundStartNs = 0L; private set

    /** The song and content time of the block the taps are hearing now (read inside a tap: the visualizer's sync). */
    @Volatile var blockKey = -1L; private set
    @Volatile var blockStartUs = 0.0; private set

    private val mix = FloatArray(blockFrames * 2)
    private val deckBuf = FloatArray(blockFrames * 2)

    private val thread = Thread({ runRender() }, "prism-render").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }

    /** Starts (or carries on) sending sound to the output. */
    fun play() = lock.withLock {
        if (!output.isOpen) {
            val reopen = output.framesPlayed() > 0 || reopens > 0 || timeline.isNotEmpty() || lastPiece != null
            if (reopen) reopenOutput("the sound output was closed while paused") else openOutput()
        }
        output.resume()
        if (!playing) resetGain = true
        playing = true
        changed.signalAll()
    }

    fun pause() = lock.withLock {
        playing = false
        output.pause()
        changed.signalAll()
    }

    val isPlaying get() = playing

    /**
     * Drops everything on its way to the device (a seek, a new song): from now on the position is [key] at [us] until
     * the new sound is heard.
     */
    fun flush(key: Long, us: Double) = lock.withLock {
        pending = key to us
        pendingFlush = true
        resetGain = true
        // While paused the render thread may be blocked in a write; flushing here frees it.
        if (!playing) runCatching { output.flush() }
        changed.signalAll()
    }

    /** The song ([Pair.first], its key) and content time in µs the device is playing now, or null before anything. */
    fun position(): Pair<Long, Double>? {
        pending?.let { return it }
        val played = output.framesPlayed()
        synchronized(timelineLock) {
            while (timeline.size > 1 && timeline.first().let { it.outStart + it.frames <= played }) timeline.removeFirst()
            val p = timeline.firstOrNull() ?: lastPiece ?: return null
            val into = (played - p.outStart).coerceIn(0, p.frames.toLong())
            return p.key to p.startUs + into * p.usPerFrame
        }
    }

    /** Frames written and not played yet: the output latency, as an estimate in ms. */
    fun outputLatencyMs(): Double = (output.queuedFrames() + blockFrames) * 1000.0 / rate

    /**
     * Whether everything written has been played and no deck has more to give. Read under the engine's lock: the render
     * thread takes a block off a deck and marks it [inFlight] in one hold of it, so the last block is never between
     * the two (taken, so the deck reads as drained, but not counted yet). Lock order engine → deck, as the render thread.
     */
    fun allPlayed(): Boolean = lock.withLock {
        if (pending != null || !decks.all { it.drained }) return false
        // The block on its way first: read after the write ends, [written] already has it.
        val f = inFlight
        output.framesPlayed() >= written + f
    }

    /** Reopens the device (after it went away or the default device changed); queued sound is dropped by the caller. */
    fun reopenOutput(reason: String) = lock.withLock {
        val at = position()
        runCatching { output.close() }
        openOutput()
        reopens++
        if (playing) output.resume() else output.pause()
        at?.let { pending = it }
        listener?.let { l -> runCatching { l.onOutputReopened(reason, at) } }
    }

    /**
     * Closes the device from outside the render thread (the watch saw it stall, or the computer slept, or the devices
     * changed): a write blocked on it returns, and the render thread opens the device again ([reopenOutput]); while
     * paused, [play] does.
     */
    fun dropOutput() { runCatching { output.close() } }

    fun close() {
        running = false
        lock.withLock { changed.signalAll() }
        thread.interrupt()
        decks.forEach { it.close() }
        runCatching { output.close() }
    }

    /** Deck A's frames [at] until [at] + [count] (in [deckBuf]) are song [key]'s: its leveling gain, eased. */
    private fun level(at: Int, count: Int, key: Long) {
        val lv = levels[key]
        val target = lv?.gain ?: 1f
        // Another song: its own gain from its first frame (gapless, the join is where the songs meet).
        if (key != levelKey) { levelKey = key; levelNow = target }
        if (levelNow == target && target == 1f) return
        val from = levelNow
        val k = if (from == target) 0f else minOf(1f, count / ((lv?.rampSec ?: 0.1f) * rate))
        val to = from + (target - from) * k
        val step = (to - from) / count
        for (i in 0 until count) {
            val g = from + step * (i + 1)
            deckBuf[2 * (at + i)] *= g; deckBuf[2 * (at + i) + 1] *= g
        }
        levelNow = if (kotlin.math.abs(to - target) < 1e-4f) target else to
    }

    /** The fade on the mixed block. */
    private fun fade(frames: Int) {
        if (fadeNew) { fadeNew = false; fadeFrom = fadeGain; fadeTotal = fadeFramesLeft }
        val left = fadeFramesLeft
        if (left <= 0) {
            val g = fadeGain
            if (g != 1f) for (i in 0 until frames * 2) mix[i] *= g
            return
        }
        val total = fadeTotal.coerceAtLeast(1)
        val target = fadeTarget
        for (i in 0 until frames) {
            val done = (total - left + i + 1).coerceAtMost(total).toFloat() / total
            val w = if (fadeSquared) (if (target < fadeFrom) 1 - (1 - done) * (1 - done) else done * done) else done
            val g = fadeFrom + (target - fadeFrom) * w
            mix[2 * i] *= g; mix[2 * i + 1] *= g
        }
        val nowLeft = (left - frames).coerceAtLeast(0)
        fadeFramesLeft = nowLeft
        val done = (total - nowLeft).toFloat() / total
        val w = if (fadeSquared) (if (target < fadeFrom) 1 - (1 - done) * (1 - done) else done * done) else done
        fadeGain = if (nowLeft == 0L) target else fadeFrom + (target - fadeFrom) * w
    }

    private fun openOutput() {
        output.open()
        written = output.framesPlayed()
        synchronized(timelineLock) { timeline.clear() }
    }

    // ---------------------------------------------------------------- render thread

    private fun runRender() {
        var failures = 0
        var dry = false
        var prebufferSinceNs = 0L
        while (running) {
            var frames: Int
            val pieces = ArrayList<Piece>(4)
            lock.lock()
            try {
                while (running && !playing) { try { changed.await() } catch (_: InterruptedException) {} }
                if (!running) return
                if (pendingFlush) {
                    pendingFlush = false
                    runCatching { output.flush() }
                    written = output.framesPlayed()
                    synchronized(timelineLock) { timeline.clear(); lastPiece = null }
                }
                // After a flush (a new song, a seek), a little sound is gathered first, so the first range's end
                // doesn't make it stutter: [prebufferFrames] ready, or the song has no more, or a second has passed.
                if (pending != null) {
                    val d0 = decks[0]
                    val ready = d0.readyFrames
                    if (ready == 0) prebufferSinceNs = 0
                    else if (ready < prebufferFrames && !d0.drained) {
                        if (prebufferSinceNs == 0L) prebufferSinceNs = System.nanoTime()
                        if (System.nanoTime() - prebufferSinceNs < 1_000_000_000L) {
                            try { changed.awaitNanos(5_000_000) } catch (_: InterruptedException) {}
                            continue
                        }
                    }
                }
                // Mix: each deck's frames times its gain. The block is as long as the shortest deck that has sound.
                java.util.Arrays.fill(mix, 0f)
                frames = 0
                var start = written
                for ((d, deck) in decks.withIndex()) {
                    val g = deckGain[d]
                    if (d > 0 && g == 0f) continue
                    var at = 0
                    val n = deck.pull(deckBuf, 0, if (frames == 0) blockFrames else frames) { key, us, count, perFrame ->
                        if (d == 0 || deckGain[0] == 0f) pieces += Piece(start, count, key, us, perFrame).also { start += count }
                        // Volume leveling, by the song each piece is of.
                        if (d == 0) level(at, count, key)
                        at += count
                    }
                    for (i in 0 until n * 2) mix[i] += deckBuf[i] * g
                    if (frames == 0) frames = n
                }
                if (frames == 0) {
                    // A seek to the end (or past it): the song ended with no sound after the flush. It's over.
                    if (pending != null && decks.all { it.drained } && decks.any { it.finished }) pending = null
                    // Nothing ready: the device runs dry (it plays silence and its position stops). Wait for a deck.
                    // An underrun is counted once, and only mid-sound (not while a song is still opening).
                    if (!dry && pending == null && decks.any { !it.drained }) {
                        underruns++
                        val at = lastPiece?.let { it.key to it.startUs + it.frames * 1e6 / rate }
                        listener?.let { l -> runCatching { l.onUnderrun(at) } }
                    }
                    dry = true
                    try { changed.awaitNanos(5_000_000) } catch (_: InterruptedException) {}
                    continue
                }
                dry = false
                inFlight = frames
                if (pieces.isNotEmpty() && pending != null) { pending = null; soundStartNs = System.nanoTime() }
            } finally { lock.unlock() }

            pieces.firstOrNull()?.let { blockKey = it.key; blockStartUs = it.startUs }
            fade(frames)
            for (st in stages) runCatching { st.process(mix, frames, rate) }
            for (t in taps) runCatching { t.onSound(mix, frames, rate) }
            // The player's volume, ramped across the block, then the limiter.
            val target = if (silent) 0f else volume.coerceIn(0f, 1f)
            if (resetGain) { resetGain = false; gainNow = Float.NaN }
            if (gainNow.isNaN()) gainNow = target
            val step = (target - gainNow) / frames
            for (i in 0 until frames) {
                val g = gainNow + step * (i + 1)
                mix[2 * i] = SoftLimiter.apply(mix[2 * i] * g)
                mix[2 * i + 1] = SoftLimiter.apply(mix[2 * i + 1] * g)
            }
            gainNow = target

            try {
                // The start time first: the watch reads inWrite, then the time.
                lastWriteStartNs = System.nanoTime(); inWrite = true
                if (firstWriteNs == 0L) firstWriteNs = lastWriteStartNs
                output.write(mix, frames)
                failures = 0
            } catch (e: Exception) {
                inWrite = false; inFlight = 0
                if (!running) return
                // Paused meanwhile: Play opens it again.
                if (!playing) continue
                // The device went away (unplugged, default changed, woke from sleep): open it again and carry on.
                failures++
                val ok = runCatching { reopenOutput("the sound output stopped (${e.message})") }
                if (ok.isFailure) {
                    listener?.let { l -> runCatching { l.onOutputFailed(ok.exceptionOrNull() as? Exception ?: e) } }
                    try { Thread.sleep(minOf(5000L, 500L * failures)) } catch (_: InterruptedException) {}
                }
                continue
            } finally { inWrite = false }
            synchronized(timelineLock) {
                for (p in pieces) timeline.addLast(p)
                pieces.lastOrNull()?.let { lastPiece = it }
            }
            written += frames
            inFlight = 0
            framesRendered += frames
        }
    }
}
