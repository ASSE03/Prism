package desktop.player

import android.content.Context
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.stream.StreamResolver
import desktop.net.StreamHttp
import desktop.test.LiveNetwork
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.categories.Category

/**
 * Real songs through the whole desktop player: Prism's resolver (or NewPipe for AAC 140), Prism's stream interceptor,
 * the reader, decoder, engine and Java's sound output on the default device, at volume 0 (silence leaves the PC).
 * Proven by frames written, the position, and decoded samples that are music at a sane level.
 */
@Category(LiveNetwork::class)
class PlayerLiveTest {
    private val net = StreamHttp()
    private val settings = SettingsRepository(AppSettings())
    private val inner = InnerTube(net.http, { settings.current })
    private val resolver = StreamResolver(Context(), net.http, settings, inner).also { net.resolver = it }

    private fun firstSong(q: String): Song = runBlocking { YouTubeMusic(inner).search(q, SearchFilter.SONGS).items.filterIsInstance<SongItem>().first().song }

    /** Keeps the last track opened, to look at its decoder. */
    private class Keep(private val inner: TrackOpener) : TrackOpener {
        @Volatile var last: Track? = null
        override fun open(song: Song, startMs: Long, key: Long) = inner.open(song, startMs, key).also { last = it }
        override fun forget(song: Song, refused: Boolean, unavailable: Boolean) = inner.forget(song, refused, unavailable)
    }

    private fun await(what: String, timeoutMs: Long, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out: $what"); Thread.sleep(20) }
    }

    /** 20 s of [song] with a seek to 60 s after 8 s; returns what it measured. */
    private fun play20s(opener: TrackOpener, song: Song, codec: String) {
        val keep = Keep(opener)
        val player = DesktopPlayer(keep, JavaSoundOutput(), initialVolume = 0f)
        var peak = 0f; var sumSq = 0.0; var n = 0L
        player.engine.taps += SoundTap { d, frames, _ -> for (i in 0 until frames * 2) { val x = d[i]; peak = maxOf(peak, kotlin.math.abs(x)); sumSq += x * x }; n += frames * 2 }
        try {
            val t0 = System.nanoTime()
            player.playQueue(listOf(song))
            await("8 s played", 30_000) { player.positionNow() >= 8000 }
            val firstSoundMs = player.stats().timeToFirstSoundMs
            player.seekTo(60_000)
            await("the seek", 10_000) { player.positionNow() in 60_000..70_000 }
            await("20 s of sound", 30_000) { player.engine.framesRendered >= 20 * 48000 }
            val st = player.state.value
            val stats = player.stats()
            val d = keep.last!!.decoder
            val trim = when (d) {
                is Mp4AacDecoder -> "priming ${d.priming} frames cut, edit list ${if (d.exactEnd) "gives the end" else "absent"}"
                is WebmOpusDecoder -> "pre-skip ${d.delay}, DiscardPadding ${if (d.sawDiscardPadding) "seen" else "not seen yet"}"
                else -> ""
            }
            println("$codec ${song.id}: ${st.format}; first sound ${firstSoundMs?.toInt()} ms, seek ${stats.lastSeekMs?.toInt()} ms, " +
                "position ${player.positionNow()} ms, frames ${stats.framesRendered}, underruns ${stats.underruns}, " +
                "peak $peak rms ${"%.3f".format(Math.sqrt(sumSq / n))}, $trim; total ${(System.nanoTime() - t0) / 1_000_000} ms")
            player.log.forEach { println("  log: $it") }
            assertTrue(st.format!!.contains(codec))
            assertNull(st.error)
            assertTrue(st.playing)
            assertEquals(1, st.queue.size)
            assertTrue("position ${player.positionNow()}", player.positionNow() in 66_000..80_000)
            // Music at a sane level: not silence, not the 32768-times-too-loud of a wrong scale.
            assertTrue("rms", Math.sqrt(sumSq / n) in 0.01..0.7)
            assertTrue("peak $peak", peak in 0.05f..1.5f)
        } finally { player.close() }
    }

    @Test fun playsARealOpusSongWithASeek() {
        val song = firstSong("Daft Punk Get Lucky")
        play20s(StreamTrackOpener(resolver, net.streamHttp), song, "opus")
    }

    @Test fun playsARealAacSongWithASeek() {
        val song = firstSong("Daft Punk Get Lucky")
        play20s(NewPipeOpener(net.streamHttp, 140), song, "aac")
    }

    /**
     * Gapless on real streams depends on the file saying where its sound ends: decodes a whole real song as fast as it
     * comes (no output) and reports whether YouTube's WebM gives DiscardPadding, and its length against what it states.
     */
    @Test fun aRealOpusSongsEndIsKnown() {
        val song = firstSong("Daft Punk Get Lucky")
        val t = StreamTrackOpener(resolver, net.streamHttp).open(song, 0, 1)
        try {
            val d = t.decoder as WebmOpusDecoder
            var frames = 0L
            while (true) { val c = d.read() ?: break; frames += c.frames }
            println("whole ${song.id}: $frames frames (${frames / 48.0} ms), stated ${d.durationFrames} (${d.durationUs / 1000} ms), DiscardPadding ${if (d.sawDiscardPadding) "given" else "not given"}")
            assertEquals(d.durationFrames.toDouble(), frames.toDouble(), 0.03 * 48000)
        } finally { t.close() }
    }
}
