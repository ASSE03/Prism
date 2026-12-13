package desktop.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.prism.music.playback.FxScript
import com.prism.music.playback.TransitionFx
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Automix's effects on one deck (milestone 5, B19): the phone's own [TransitionFx] (the filters, the bass cut and the
 * echo of each move, [com.prism.music.playback.MixMoves.scripts]), fed the deck's sound a piece at a time on the render
 * thread. A script is in its song's own time: each piece says which song and where ([process]); a piece that doesn't
 * follow on from the last (another song, a seek) is a flush that says where it is, as Media3's player does.
 *
 * Idle (nothing armed and nothing fading), the sound isn't touched and costs nothing.
 */
class DeckFx(private val rate: Int) {
    val fx = TransitionFx()
    private var lastKey = -1L
    private var nextUs = Double.NaN
    private var inBuf: ByteBuffer = ByteBuffer.allocateDirect(0)

    init {
        fx.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        fx.flush()
    }

    /** Runs [script] on this deck's song (any thread). */
    fun arm(script: FxScript) = fx.arm(script, 0)

    /** Back to the dry sound over a moment (any thread). */
    fun disarm() = fx.disarm()

    /** Whether anything is armed or still fading out. */
    val active: Boolean get() = fx.asked != null || fx.running

    /** The deck's [frames] frames at [at] in [buf] are song [key] from [us] (µs, [usPerFrame] apart): worked on in place. */
    fun process(buf: FloatArray, at: Int, frames: Int, key: Long, us: Double, usPerFrame: Double) {
        if (frames <= 0) return
        if (!active) { lastKey = -1; return }
        if (key != lastKey || nextUs.isNaN() || kotlin.math.abs(us - nextUs) > usPerFrame) {
            fx.flush(AudioProcessor.StreamMetadata(key, us.toLong()))
            lastKey = key
        }
        nextUs = us + frames * usPerFrame
        val bytes = frames * 2 * 4
        if (inBuf.capacity() < bytes) inBuf = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
        inBuf.clear()
        inBuf.asFloatBuffer().put(buf, 2 * at, frames * 2)
        inBuf.limit(bytes)
        fx.queueInput(inBuf)
        val out = fx.getOutput().order(ByteOrder.nativeOrder())
        out.asFloatBuffer().get(buf, 2 * at, minOf(frames * 2, out.remaining() / 4))
    }

    /** Lets go of everything at once (the deck emptied). */
    fun reset() {
        fx.disarm()
        lastKey = -1
        nextUs = Double.NaN
    }
}
