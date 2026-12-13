package com.prism.music.playback

import android.net.ConnectivityManager
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.TestHooks
import com.prism.music.data.model.Song
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/**
 * C27 (1.8.9.6): with no network, a streamed song that can't be had held playback up (1.8.9.5's night hunt: a streamed
 * song lost the network at 6:24 and sat stopped 73 s, until the Wi-Fi came back; 1.8.9's: a streamed song tapped
 * offline took about 3 s to fail each time). Now, offline, the stream fails at its first try, and the next song on the
 * phone plays at once; paused, nothing moves or starts.
 */
@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(UnstableApi::class)
class OfflineWaitC27Test {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private var service: ServiceController<PlaybackService>? = null
    private var player: ExoPlayer? = null

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Lets [ms] of test time go by (the player's own thread schedules its work and retries on this clock). */
    private fun tick(ms: Long = 10) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    private fun waitFor(what: String, timeoutMs: Long = 10_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!ok()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < until)
            tick()
            Thread.sleep(5)
        }
    }

    @After fun tearDown() {
        player?.release()
        player = null
        service?.let { runCatching { it.destroy() } }
        service = null
        PlaybackServices.running = null
        idle()
    }

    // ------------------------------------------------------------ the load: one try offline, not four over 3 s

    /** "prism://audio/stream…" fails as an unreachable host (counted); anything else is a silent WAV. */
    private inner class OfflineSource(private val tries: AtomicInteger) : BaseDataSource(true) {
        private var uri: Uri? = null
        private var pos = 0
        private var left = 0
        override fun open(dataSpec: DataSpec): Long {
            if (dataSpec.uri.lastPathSegment.orEmpty().startsWith("stream")) {
                tries.incrementAndGet()
                throw HttpDataSource.HttpDataSourceException(
                    UnknownHostException("Unable to resolve host \"rr1---sn-test.googlevideo.com\""), dataSpec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            pos = dataSpec.position.toInt().coerceIn(0, WAV.size)
            left = WAV.size - pos
            transferStarted(dataSpec)
            return left.toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left == 0) return C.RESULT_END_OF_INPUT
            val n = minOf(length, left)
            System.arraycopy(WAV, pos, buffer, offset, n)
            pos += n; left -= n
            bytesTransferred(n)
            return n
        }
        override fun getUri(): Uri? = uri
        override fun close() { if (uri != null) { uri = null; transferEnded() } }
    }

    private class SilentAudioRenderer : BaseRenderer(C.TRACK_TYPE_AUDIO) {
        private val buf = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        private var ended = false
        override fun getName() = "SilentAudioRenderer"
        override fun supportsFormat(format: Format): Int =
            RendererCapabilities.create(if (MimeTypes.isAudio(format.sampleMimeType)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) { ended = false }
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            while (!ended) {
                buf.clear()
                when (readSource(formatHolder, buf, 0)) {
                    C.RESULT_BUFFER_READ -> if (buf.isEndOfStream) ended = true else if (buf.timeUs > positionUs + 100_000L) return
                    C.RESULT_FORMAT_READ -> Unit
                    else -> return
                }
            }
        }
        override fun isReady() = true
        override fun isEnded() = ended
    }

    /** Plays a streamed song with [offline] as the factory reads it: how many tries before the error, and how long it took (test time). */
    private fun streamFails(offline: Boolean): Pair<Int, Long> {
        val tries = AtomicInteger()
        val dsf = DataSource.Factory { OfflineSource(tries) }
        val p = ExoPlayer.Builder(app, RenderersFactory { _, _, _, _, _ -> arrayOf(SilentAudioRenderer()) })
            .setMediaSourceFactory(PrismMediaSourceFactory(dsf, dsf, offline = { offline }))
            .build().also { player = it }
        p.setMediaItem(MediaItem.Builder().setMediaId("stream1").setUri("prism://audio/stream1").build())
        val from = SystemClock.uptimeMillis()
        p.prepare()
        p.play()
        waitFor("the stream's error (tries so far: $tries)", 20_000) { p.playerError != null }
        return tries.get() to SystemClock.uptimeMillis() - from
    }

    /**
     * 1.8.9's hunt (03:19:37 to :40, :48 to :51) and 1.8.9.5's (23:46:35 to :38): offline, each play of a streamed song took
     * 3.1 s to fail, Media3's retries 0 + 1 + 2 s apart (four tries). Offline the first failed try is the answer (the
     * immediate second try may slip in before the player asks).
     */
    @Test(timeout = 30_000) fun offlineAStreamFailsAtItsFirstTry() {
        val (tries, ms) = streamFails(offline = true)
        // (Media3 tries a second time at once, 0 ms after the first; the third try waits 1 s, the fourth 2 s more.)
        assertTrue("tries before the error, offline: $tries", tries in 1..2)
        assertTrue("offline the error came after $ms ms of test time", ms < 1_000)
    }

    /** Online nothing changes: a failed connection still gets Media3's retries (a blip mid-song mustn't end the song). */
    @Test(timeout = 30_000) fun onlineAStreamStillGetsItsRetries() {
        val (tries, ms) = streamFails(offline = false)
        assertTrue("tries before the error, online: $tries", tries >= 4)
        assertTrue("online the retries take their time: $ms ms", ms >= 2_500)
    }

    // ------------------------------------------------------------ the service: on to the next song on the phone

    /** The phone offline (no network), as [com.prism.music.data.NetworkState.isOnline] reads it. */
    private fun offline() {
        val shadow = shadowOf(app.getSystemService(ConnectivityManager::class.java))
        shadow.setDefaultNetworkActive(false)
        shadow.setActiveNetworkInfo(null)
    }

    /** [id] saved whole in the song cache: it plays with no network ([com.prism.music.AppContainer.availableOffline]). */
    private fun onThePhone(id: String) {
        val spec = DataSpec.Builder().setUri("https://example.invalid/$id").setKey(c.songCacheKey(id)).build()
        CacheWriter(CacheDataSource(c.playerCache, ByteArrayDataSource(WAV)), spec, null, null).cache()
        assertTrue(c.availableOffline(id))
    }

    private fun serviceWith(songs: List<Song>, playing: Boolean): PlaybackService {
        offline()
        service = Robolectric.buildService(PlaybackService::class.java).create()
        idle()
        val s = service!!.get()
        // Not got ready: the streamed song's own loading isn't wanted here (the error comes by hand, as offline).
        s.player.setMediaItems(songs.map { it.toMediaItem() }, 0, 0)
        s.player.playWhenReady = playing
        idle()
        return s
    }

    /** What the player reports when a streamed song's connection can't be made offline (the hunts' "UnknownHostException (no network)"). */
    private fun noNetwork() = PlaybackException(
        "Source error",
        HttpDataSource.HttpDataSourceException(UnknownHostException("Unable to resolve host"), DataSpec(Uri.parse("https://x.invalid")),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_OPEN),
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    )

    private val streamed = Song("c27stream1", "Streamed", durationSec = 449)
    private val streamed2 = Song("c27stream2", "Streamed too", durationSec = 200)
    private val download = Song("c27download", "On the phone", durationSec = 60)

    /**
     * The hunt's case: playing, offline, a streamed song's stream fails; a song on the phone comes later in the queue
     * (past another streamed one). It plays within 5 s: before, the player sat on the streamed song till the network
     * came back (73 s that night).
     */
    @Test(timeout = 60_000) fun offlineAFailedStreamGivesWayToTheNextSongOnThePhone() {
        onThePhone(download.id)
        val s = serviceWith(listOf(streamed, streamed2, download), playing = true)
        val at = SystemClock.elapsedRealtime()
        s.onPlayerError(noNetwork())
        idle()
        assertEquals("the song on the phone is the one now", download.id, s.player.currentMediaItem?.mediaId)
        assertTrue("and it's meant to play", s.player.playWhenReady)
        val until = System.currentTimeMillis() + 15_000
        while (s.player.playbackState != Player.STATE_READY && SystemClock.elapsedRealtime() - at < 5_000 && System.currentTimeMillis() < until) { tick(); Thread.sleep(5) }
        assertEquals("the song on the phone is ready to play within 5 s", Player.STATE_READY, s.player.playbackState)
        assertTrue("within 5 s of test time: ${SystemClock.elapsedRealtime() - at} ms", SystemClock.elapsedRealtime() - at < 5_000)
    }

    /** Paused: nothing moves on and nothing starts (it waits for the network, as before). */
    @Test(timeout = 60_000) fun pausedNothingMovesOrStarts() {
        onThePhone(download.id)
        val s = serviceWith(listOf(streamed, download), playing = false)
        s.onPlayerError(noNetwork())
        idle()
        assertEquals(streamed.id, s.player.currentMediaItem?.mediaId)
        assertFalse(s.player.playWhenReady)
    }

    /** With no song on the phone ahead, it stops where it is (waiting for the network), and doesn't skip through the queue. */
    @Test(timeout = 60_000) fun withNoSongOnThePhoneAheadItStaysPut() {
        val s = serviceWith(listOf(streamed, streamed2), playing = true)
        s.onPlayerError(noNetwork())
        idle()
        assertEquals(streamed.id, s.player.currentMediaItem?.mediaId)
        assertEquals(0, s.player.currentMediaItemIndex)
        assertNotNull(s.player.currentMediaItem)
    }

    companion object {
        /** 20 s of silent 8 kHz 16-bit mono WAV. */
        private val WAV: ByteArray by lazy {
            val rate = 8_000
            val data = rate * 2 * 20
            val out = ByteArray(44 + data)
            ByteBuffer.wrap(out, 0, 44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + data); put("WAVE".toByteArray())
                put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
                put("data".toByteArray()); putInt(data)
            }
            out
        }

        /** Nothing reaches the internet from these tests: every request fails as it does with no network. */
        @BeforeClass @JvmStatic fun noInternet() {
            TestHooks.network = okhttp3.Interceptor { throw UnknownHostException("offline (test)") }
        }

        @AfterClass @JvmStatic fun internetBack() { TestHooks.network = null }
    }
}
