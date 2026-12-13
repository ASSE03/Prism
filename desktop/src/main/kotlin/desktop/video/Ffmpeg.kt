package desktop.video

import desktop.player.ByteSource
import org.bytedeco.ffmpeg.avformat.AVIOContext
import org.bytedeco.ffmpeg.avformat.Read_packet_Pointer_BytePointer_int
import org.bytedeco.ffmpeg.avformat.Seek_Pointer_long_int
import org.bytedeco.ffmpeg.avformat.Write_packet_Pointer_BytePointer_int
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_FORCE
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_SIZE
import org.bytedeco.ffmpeg.global.avformat.avio_alloc_context
import org.bytedeco.ffmpeg.global.avformat.avio_context_free
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EOF
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.Pointer
import java.io.File

/**
 * FFmpeg on the desktop (F2: music videos, Canvas and live stations), through bytedeco's JavaCPP presets (Apache-2.0).
 * The build is FFmpeg's LGPL one (`--enable-version3`, no `--enable-gpl`, no `--enable-nonfree`: LGPL-3.0-or-later, so
 * fine beside Prism's GPL-3.0-or-later); only the Windows x64 natives ship. [FfmpegLicenseTest] holds that.
 *
 * Its libraries are unpacked once into the data folder (`natives`), not the user's home, the first time a picture or a
 * live station needs them; until then Prism never loads them (a song plays on the pure-Java decoders as before).
 */
object Ffmpeg {
    private val loaded: Result<Unit> by lazy {
        runCatching {
            if (System.getProperty(CACHE_PROPERTY).isNullOrBlank()) {
                System.setProperty(CACHE_PROPERTY, File(desktop.data.DesktopPaths.dataDir, "natives").absolutePath)
            }
            // Loading the classes loads their libraries (JavaCPP); FFmpeg's own log stays quiet (errors come back as codes).
            avutil.av_log_set_level(avutil.AV_LOG_QUIET)
            org.bytedeco.ffmpeg.global.avcodec.avcodec_version()
            org.bytedeco.ffmpeg.global.avformat.avformat_version()
            org.bytedeco.ffmpeg.global.swscale.swscale_version()
            org.bytedeco.ffmpeg.global.swresample.swresample_version()
            // Network inputs (HLS: Apple's animated covers, live stations) through FFmpeg's own http(s).
            org.bytedeco.ffmpeg.global.avformat.avformat_network_init()
            Unit
        }
    }

    private const val CACHE_PROPERTY = "org.bytedeco.javacpp.cachedir"

    /** Loads FFmpeg (once); false when its libraries can't load on this computer (then pictures stay still). */
    fun ready(): Boolean = loaded.isSuccess

    /** Loads FFmpeg or throws why it couldn't. */
    fun require() { loaded.getOrThrow() }

    /** "LGPL version 3 or later", as libavutil says of itself. */
    fun license(): String { require(); return avutil.avutil_license().string }

    /** The build's configure line. */
    fun configuration(): String { require(); return avutil.avutil_configuration().string }

    /** FFmpeg's words for an error code (for diagnostics, never shown to the listener). */
    fun error(code: Int): String {
        val buf = BytePointer(256L)
        return try {
            avutil.av_strerror(code, buf, 256)
            val bytes = ByteArray(256).also { buf.position(0).get(it) }
            val end = bytes.indexOf(0).let { if (it < 0) bytes.size else it }
            "${String(bytes, 0, end, Charsets.UTF_8)} ($code)"
        } finally { buf.close() }
    }
}

/**
 * FFmpeg reading through Prism's own reader ([ByteSource]: [desktop.player.HttpSource] asks googlevideo only for
 * bounded ranges, renews a refused link and carries on from the same byte; FFmpeg's own http was refused there in the
 * audio spike). Kept alive by its owner as long as the format context uses it; [close] after avformat_close_input.
 */
internal class ByteSourceIo(private val src: ByteSource) : AutoCloseable {
    private var pos = 0L
    private val tmp = ByteArray(BUFFER)

    private val readCb = object : Read_packet_Pointer_BytePointer_int() {
        override fun call(opaque: Pointer?, buf: BytePointer, size: Int): Int = try {
            val n = src.read(pos, tmp, 0, minOf(size, tmp.size))
            if (n <= 0) AVERROR_EOF else { buf.position(0).put(tmp, 0, n); pos += n; n }
        } catch (e: Exception) {
            AVERROR_EOF.also { failure = e }
        }
    }

    private val seekCb = object : Seek_Pointer_long_int() {
        override fun call(opaque: Pointer?, offset: Long, whence: Int): Long {
            when (whence and AVSEEK_FORCE.inv()) {
                AVSEEK_SIZE -> return src.length
                0 -> pos = offset
                1 -> pos += offset
                2 -> pos = src.length + offset
                else -> return -1
            }
            src.willRead(pos)
            return pos
        }
    }

    /** The reader's last failure (the network gave up), so a stop isn't taken for the file's end. */
    @Volatile var failure: Exception? = null; private set

    val context: AVIOContext = avio_alloc_context(
        BytePointer(avutil.av_malloc(BUFFER.toLong())), BUFFER, 0, null, readCb, null as Write_packet_Pointer_BytePointer_int?, seekCb,
    )

    override fun close() {
        // FFmpeg may have swapped the buffer for a bigger one: free the one it holds now.
        runCatching { avutil.av_free(context.buffer()) }
        runCatching { avio_context_free(context) }
        runCatching { src.close() }
    }

    private companion object { const val BUFFER = 64 * 1024 }
}
