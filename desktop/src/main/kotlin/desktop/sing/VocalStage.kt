package desktop.sing

import com.prism.music.playback.sing.Fft
import com.prism.music.playback.sing.StemStore
import desktop.player.SongStage
import java.io.Closeable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Sing's step on the player's sound: the phone's VocalStemProcessor, on a deck's song before skip silence and speed &
 * pitch ([SongStage]), so Sing's key and the listener's speed change the music with the voice already out. It takes the
 * song's separated vocals ([StemStore], 16-bit stereo at [rate], the deck's rate) out of the music, as much as the level
 * says (output = music − (1 − level) × vocals); where they don't reach yet, the quick way's stand-ins instead.
 *
 * Subtracting only works when the vocals line up with the music to the sample, so nothing is assumed: a thread of its
 * own keeps the last seconds of the song as decoded and finds where they match the vocals best (cross-correlation over
 * ±150 ms); only once they clearly match does the subtraction glide in, and it glides out again if they stop matching.
 * Each piece the deck hands over says which song and which moment it is, so seeks and gapless joins need no telling.
 */
class VocalStage(
    private val sing: Source,
    /** The song id a deck's key is, or null (not a song Sing works with). */
    private val songOf: (Long) -> String?,
    val rate: Int = 48_000,
) : SongStage, Closeable {
    /** What the step needs from Sing: whether it's on, how much voice to leave, and the vocals. */
    interface Source {
        val onNow: Boolean
        val levelNow: Float
        val store: StemStore
        /** The quick way's stand-ins, used wherever [store]'s vocals don't reach yet. */
        val quickStore: StemStore? get() = store.quick
    }

    /** One store's vocals for the playing song, opened again every quarter second while they're missing or short. */
    private inner class Stems(private val store: () -> StemStore?) {
        var reader: StemStore.Reader? = null
        var readerFor: String? = null
        var retryIn = 0
        var short = false
        var buf = FloatArray(0)

        fun read(id: String, at: Long, frames: Int): Int {
            if (readerFor == id && (reader == null || short)) retryIn -= frames
            if (readerFor != id || retryIn <= 0) {
                reader?.close()
                reader = store()?.reader(id)?.let { r -> if (r.meta.rate == rate) r else { r.close(); null } }
                readerFor = id
                retryIn = rate / 4
            }
            if (buf.size < frames * 2) buf = FloatArray(frames * 2)
            val r = reader
            val real = r?.read(at, frames, buf) ?: run { java.util.Arrays.fill(buf, 0, frames * 2, 0f); 0 }
            short = real < frames
            return real
        }

        fun close() { reader?.close(); reader = null; readerFor = null }
    }

    private val full = Stems { sing.store }
    private val quick = Stems { sing.quickStore }
    /** How much of the song's own vocals (rather than the quick way's) is subtracted, gliding between the two. */
    private var blend = 1f

    private var key = Long.MIN_VALUE
    private var songId: String? = null
    /** The song frame the next input frame is. */
    private var position = Long.MIN_VALUE
    private var fade = 0f
    private var gain = 0f

    // What's been playing (mono), for the alignment thread; held only while Sing is on.
    private val ringLock = Any()
    private var ring = FloatArray(0)
    private var ringEnd = 0L
    private var ringSong: String? = null
    private var ringFilled = 0
    private var monoBuf = FloatArray(0)

    @Volatile private var lag = 0L
    @Volatile private var matchedFor: String? = null
    @Volatile private var recheck = false
    @Volatile private var closed = false

    /** The offset the vocals are read at, and the song it was found for (null until they line up). */
    val alignment: Pair<String?, Long> get() = matchedFor to lag

    /** The gain the voice is taken out with now (0: none; 1 − level once lined up). */
    val gainNow: Float get() = gain

    @Volatile private var alignerParked = false
    private val aligner = Thread({ alignLoop() }, "prism-sing-align").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }

    override fun process(data: FloatArray, frames: Int, key: Long, startUs: Double) {
        if (frames <= 0) return
        val at = Math.round(startUs * rate / 1e6)
        // Another song (a gapless join, a new one) or a jump in this one (a seek): start afresh at its place.
        if (key != this.key || abs(at - position) > 2) {
            if (key != this.key) { this.key = key; songId = songOf(key) }
            position = at
            fade = 0f
            synchronized(ringLock) { ringFilled = 0 }
            recheck = true
        }
        val id = songId
        // Sing is off and nothing is being taken out (or gliding out): the sound goes straight through, and Sing holds
        // nothing while off.
        if (!sing.onNow && gain < 1e-5f && fade < 1e-4f) {
            gain = 0f; fade = 0f
            releaseBuffers()
            position += frames
            return
        }
        if (!sing.onNow) releaseRing()
        val on = sing.onNow && id != null
        if (on) ensureRing()
        if (on && alignerParked) java.util.concurrent.locks.LockSupport.unpark(aligner)
        val shift = lag
        val realFull = if (on) full.read(id!!, position + shift, frames) else 0
        val realQuick = if (on) quick.read(id!!, position + shift, frames) else 0
        val haveAny = on && (full.reader != null || quick.reader != null)
        val matched = on && matchedFor == id
        // Subtract only where the vocals are written and known to line up; in the song's last moments, what's there.
        val total = full.reader?.meta?.totalFrames ?: quick.reader?.meta?.totalFrames ?: -1L
        val nearEnd = total > 0 && position + frames + rate / 10 >= total
        fun reaches(real: Int) = real == frames || (nearEnd && real > 0)
        val ownHere = reaches(realFull)
        val target = if (matched && (ownHere || reaches(realQuick))) 1f else 0f
        val blendTarget = if (ownHere) 1f else 0f
        val vf = full.buf
        val vq = quick.buf
        val stemsFit = vf.size >= frames * 2 && vq.size >= frames * 2
        val level = sing.levelNow
        val glide = 1f - exp(-1f / (0.03f * rate))
        val mono: FloatArray? = if (haveAny) {
            if (monoBuf.size < frames) monoBuf = FloatArray(frames)
            monoBuf
        } else null
        for (f in 0 until frames) {
            fade += (target - fade) * glide
            gain += ((1f - level) * fade - gain) * glide
            blend += (blendTarget - blend) * glide
            val l = data[f * 2]
            val r = data[f * 2 + 1]
            if (haveAny && stemsFit && gain >= 1e-5f) {
                data[f * 2] = l - gain * (blend * vf[f * 2] + (1 - blend) * vq[f * 2])
                data[f * 2 + 1] = r - gain * (blend * vf[f * 2 + 1] + (1 - blend) * vq[f * 2 + 1])
            }
            if (mono != null) mono[f] = (l + r) * 0.5f
        }
        if (mono != null) remember(id!!, mono, frames, position)
        position += frames
    }

    override fun close() {
        closed = true
        aligner.interrupt()
        releaseBuffers()
    }

    private fun ensureRing() = synchronized(ringLock) {
        val want = rate * RING_SECONDS
        if (ring.size != want) { ring = FloatArray(want); ringFilled = 0; ringSong = null }
    }

    private fun releaseRing() = synchronized(ringLock) {
        if (ring.isNotEmpty()) { ring = FloatArray(0); ringFilled = 0; ringSong = null }
    }

    private fun releaseBuffers() {
        releaseRing()
        if (monoBuf.isNotEmpty()) monoBuf = FloatArray(0)
        full.close(); quick.close()
        if (full.buf.isNotEmpty()) full.buf = FloatArray(0)
        if (quick.buf.isNotEmpty()) quick.buf = FloatArray(0)
    }

    /** Keeps [mono] (song frames from [start]) for the alignment thread; a jump or another song starts afresh. */
    private fun remember(id: String, mono: FloatArray, count: Int, start: Long) = synchronized(ringLock) {
        if (ring.isEmpty() || start < 0) return@synchronized
        if (ringSong != id || ringEnd != start) ringFilled = 0
        ringSong = id
        for (i in 0 until count) ring[((start + i) % ring.size).toInt()] = mono[i]
        ringEnd = start + count
        ringFilled = minOf(ring.size, ringFilled + count)
    }

    // ------------------------------------------------------------------ Alignment

    private fun alignLoop() {
        var lastCheck = 0L
        var misses = 0
        while (!closed) {
            try { Thread.sleep(if (matchedFor == null) 250 else 400) } catch (_: InterruptedException) { return }
            // Nothing to line up with Sing off: asleep till it's on.
            if (!sing.onNow) {
                releaseRing()
                alignerParked = true
                while (!sing.onNow && !closed) {
                    java.util.concurrent.locks.LockSupport.parkNanos(PARK_NS)
                    if (Thread.currentThread().isInterrupted) return
                }
                alignerParked = false
                continue
            }
            val (id, music, end) = synchronized(ringLock) {
                if (ring.isEmpty() || ringSong == null || ringFilled < rate * ALIGN_SECONDS) return@synchronized Triple(null, null, 0L)
                val n = rate * ALIGN_SECONDS
                val copy = FloatArray(n)
                for (i in 0 until n) copy[i] = ring[((ringEnd - n + i) % ring.size).toInt()]
                Triple(ringSong, copy, ringEnd)
            }
            if (id == null || music == null) continue
            val locked = matchedFor == id
            val now = System.currentTimeMillis()
            if (locked && !recheck && now - lastCheck < RECHECK_MS) continue
            lastCheck = now
            recheck = false
            val result = runCatching { match(id, music, end - music.size) }.getOrNull() ?: continue
            if (result.second >= MIN_MATCH) {
                misses = 0
                lag = result.first
                matchedFor = id
            } else if (result.second >= 0f && locked && ++misses >= 2) {
                matchedFor = null
            }
        }
    }

    private fun match(id: String, music: FloatArray, start: Long): Pair<Long, Float>? =
        match(sing.store, id, music, start) ?: sing.quickStore?.let { match(it, id, music, start) }

    /**
     * Where [music] (mono, from song frame [start]) best matches [store]'s vocals: the offset to read them at, and how
     * strongly they match there (normalized cross-correlation; -1 when either is too quiet to say).
     */
    private fun match(store: StemStore, id: String, music: FloatArray, start: Long): Pair<Long, Float>? {
        val r = store.reader(id) ?: return null
        r.use { reader ->
            if (reader.meta.rate != rate) return null
            val maxLag = rate * MAX_LAG_MS / 1000
            val span = music.size + 2 * maxLag
            val stereo = FloatArray(span * 2)
            if (reader.read(start - maxLag, span, stereo) < span - maxLag) return null
            val vocals = FloatArray(span) { (stereo[it * 2] + stereo[it * 2 + 1]) * 0.5f }
            var ve = 0.0; for (v in vocals) ve += v * v
            var me = 0.0; for (m in music) me += m * m
            if (ve / span < 1e-6 || me / music.size < 1e-6) return 0L to -1f
            var size = 1
            while (size < span) size = size shl 1
            val fft = Fft(size)
            val ar = DoubleArray(size); val ai = DoubleArray(size)
            val br = DoubleArray(size); val bi = DoubleArray(size)
            for (i in music.indices) ar[i] = music[i].toDouble()
            for (i in vocals.indices) br[i] = vocals[i].toDouble()
            fft.transform(ar, ai); fft.transform(br, bi)
            // conj(A)·B: c[L] = Σ a[n]·b[n+L]
            for (k in 0 until size) {
                val re = ar[k] * br[k] + ai[k] * bi[k]
                val im = ar[k] * bi[k] - ai[k] * br[k]
                ar[k] = re; ai[k] = im
            }
            fft.transform(ar, ai, inverse = true)
            var best = 0; var bestV = Double.NEGATIVE_INFINITY
            for (l in 0..2 * maxLag) if (ar[l] > bestV) { bestV = ar[l]; best = l }
            var ve2 = 0.0; for (i in best until best + music.size) ve2 += vocals[i] * vocals[i]
            val rho = (bestV / sqrt(me * ve2.coerceAtLeast(1e-12))).toFloat()
            return (best - maxLag).toLong() to rho
        }
    }

    companion object {
        private const val RING_SECONDS = 4
        /** How much of the song is matched against the vocals (2 s, as on the phone). */
        private const val ALIGN_SECONDS = 2
        private const val MAX_LAG_MS = 150
        /** How strongly the music must match the vocals to subtract them (the vocals are part of the music). */
        private const val MIN_MATCH = 0.2f
        private const val RECHECK_MS = 20_000L
        private const val PARK_NS = 30_000_000_000L
    }
}
