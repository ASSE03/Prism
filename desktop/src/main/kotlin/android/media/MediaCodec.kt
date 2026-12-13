package android.media

import java.nio.ByteBuffer

/*
 * desktop/picture (B28): compile-only stand-ins for the Android media classes the shared VideoSync's own decoding uses.
 * The desktop never runs that decoding (desktop.video.DesktopVideoSync decodes through FFmpeg and uses VideoSync's
 * matching only), so each of these refuses if it is ever called.
 */
private fun notHere(): Nothing = throw UnsupportedOperationException("Android's media decoders are not on the desktop")

class MediaCodec private constructor() {
    class BufferInfo { var offset = 0; var size = 0; var flags = 0; var presentationTimeUs = 0L }

    val outputFormat: MediaFormat get() = notHere()
    fun configure(format: MediaFormat, surface: Any?, crypto: Any?, flags: Int): Unit = notHere()
    fun start(): Unit = notHere()
    fun stop(): Unit = notHere()
    fun release(): Unit = notHere()
    fun dequeueInputBuffer(timeoutUs: Long): Int = notHere()
    fun getInputBuffer(index: Int): ByteBuffer? = notHere()
    fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int): Unit = notHere()
    fun dequeueOutputBuffer(info: BufferInfo, timeoutUs: Long): Int = notHere()
    fun getOutputBuffer(index: Int): ByteBuffer? = notHere()
    fun releaseOutputBuffer(index: Int, render: Boolean): Unit = notHere()

    companion object {
        const val BUFFER_FLAG_END_OF_STREAM = 4
        const val INFO_OUTPUT_FORMAT_CHANGED = -2
        const val INFO_TRY_AGAIN_LATER = -1
        @JvmStatic fun createDecoderByType(type: String): MediaCodec = notHere()
    }
}

class MediaExtractor {
    val trackCount: Int get() = notHere()
    val sampleTime: Long get() = notHere()
    fun setDataSource(path: String): Unit = notHere()
    fun getTrackFormat(index: Int): MediaFormat = notHere()
    fun selectTrack(index: Int): Unit = notHere()
    fun readSampleData(buffer: ByteBuffer, offset: Int): Int = notHere()
    fun advance(): Boolean = notHere()
    fun release() {}
}

class MediaFormat private constructor() {
    fun getString(name: String): String? = notHere()
    fun getInteger(name: String): Int = notHere()
    fun containsKey(name: String): Boolean = notHere()

    companion object {
        const val KEY_MIME = "mime"
        const val KEY_SAMPLE_RATE = "sample-rate"
        const val KEY_CHANNEL_COUNT = "channel-count"
        const val KEY_PCM_ENCODING = "pcm-encoding"
    }
}

object AudioFormat {
    const val ENCODING_PCM_FLOAT = 4
}
