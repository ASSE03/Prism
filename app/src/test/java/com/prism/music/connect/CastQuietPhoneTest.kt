package com.prism.music.connect

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * 1.8.8.5, battery (a supporter's Galaxy S25 playing on a Prism TV, the phone's screen off): while the music plays
 * elsewhere, the phone's own player keeps its place and its queue but fetches and decodes nothing: its sound is off,
 * not only muted. Picking the phone again brings its sound back. On the real [Cast] with a real player, cast to a
 * pretend renderer on this PC ([FakeRenderer]); a Prism TV goes through the same switch ([Cast.soundHere]).
 */
@RunWith(RobolectricTestRunner::class)
class CastQuietPhoneTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer
    private lateinit var fake: FakeRenderer

    private val hooks = object : Cast.Hooks {
        override fun beforeCasting() = Unit
        override fun afterCasting() = Unit
        override fun remoteChanged() = Unit
    }

    private fun audioOff(p: Player) = C.TRACK_TYPE_AUDIO in p.trackSelectionParameters.disabledTrackTypes

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!ok()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Before fun setUp() {
        player = ExoPlayer.Builder(app).build()
        fake = FakeRenderer()
        c.cast.attach(player, hooks)
    }

    @After fun tearDown() {
        c.cast.disconnect(keepPlaying = true)
        c.cast.detach(player)
        player.release()
        fake.close()
    }

    /** Fails on the old code: the phone's player was only muted, so it went on fetching and decoding every song. */
    @Test fun whileCastingThePhonesPlayerFetchesAndDecodesNothing() {
        // A video's track type turned off elsewhere (a live stream's) is left as it was.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        assertFalse(audioOff(player))
        val r = Describe.fetch(c.http, fake.location)!!
        c.cast.connect(r)
        waitFor("casting") { c.cast.state.value is CastState.Casting }

        assertTrue("the phone's player still fetches and decodes the song while the renderer plays it", audioOff(player))
        assertEquals(0f, player.volume)
        assertTrue(C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes)

        // The phone picked again: its sound is back, playing on.
        c.cast.disconnect(keepPlaying = true)
        assertEquals(CastState.Idle, c.cast.state.value)
        assertFalse("the phone's own sound didn't come back", audioOff(player))
        assertEquals(1f, player.volume)
        assertTrue(C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes)
    }

    /** The switch itself: only the audio track type, and nothing changes when it's already so. */
    @Test fun theSwitchOnlyTouchesTheSound() {
        player.setMediaItem(MediaItem.fromUri("https://example.invalid/a.m4a"))
        val before = player.trackSelectionParameters
        Cast.soundHere(player, on = true)
        assertTrue("already on: left alone", before === player.trackSelectionParameters)
        Cast.soundHere(player, on = false)
        assertEquals(setOf(C.TRACK_TYPE_AUDIO), player.trackSelectionParameters.disabledTrackTypes)
        val off = player.trackSelectionParameters
        Cast.soundHere(player, on = false)
        assertTrue("already off: left alone", off === player.trackSelectionParameters)
        Cast.soundHere(player, on = true)
        assertTrue(player.trackSelectionParameters.disabledTrackTypes.isEmpty())
    }
}
