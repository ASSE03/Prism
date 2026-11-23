package com.prism.music

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.TapSong
import com.prism.music.playback.HistoryShuffleOrder
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 1.8.8.5, on the real [com.prism.music.playback.PlayerConnection] with a real player:
 * - Q2 (#453): with "Tapping a song in a list: Plays it now, keeps your queue", a tapped song plays now and the queue
 *   that was coming carries on after it; with the choice as it comes, the list replaces the queue as before.
 * - Q1 (#554): with "Add to queue puts songs: Next, in the order added", three adds while a playlist plays come next,
 *   in their order, and the playlist carries on after them.
 */
@RunWith(RobolectricTestRunner::class)
class TapKeepsQueueTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private fun songs(vararg ids: String) = ids.map { Song(it, "Song $it") }
    private val playlist = QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLtest")
    private val album = QueueSource(QueueKind.ALBUM, "An album", originId = "MPREtest")

    private fun settled(until: (AppSettings) -> Boolean) = runBlocking { withTimeout(10_000) { c.settings.flow.first(until) } }

    /** The queue's ids in the order they'll play, from the playing song. */
    private fun comingFromNow(): List<String> {
        val t = player.currentTimeline
        val out = ArrayList<String>()
        var i = player.currentMediaItemIndex
        while (i != C.INDEX_UNSET && out.size < t.windowCount) {
            out += player.getMediaItemAt(i).mediaId
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        }
        return out
    }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        settled { it.behavior.tapSong == TapSong.PLAYS_THE_LIST && it.behavior.addToQueue == AddToQueue.AT_THE_END }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    @Test fun asItComesATapPlaysTheListFromThatSong() {
        c.player.playQueue(songs("p0", "p1", "p2", "p3", "p4"), 0, playlist)
        c.player.playTapped(songs("a0", "a1", "a2"), 1, album)
        assertEquals(listOf("a1", "a2"), comingFromNow())
        assertEquals(QueueKind.ALBUM, c.queue.source.value.kind)
    }

    @Test fun keepsTheQueueATappedSongPlaysNowAndTheFourStillFollow() {
        c.settings.setTapSong(TapSong.KEEPS_THE_QUEUE)
        settled { it.behavior.tapSong == TapSong.KEEPS_THE_QUEUE }
        c.player.playQueue(songs("p0", "p1", "p2", "p3", "p4"), 0, playlist)
        c.player.playTapped(songs("a0", "a1", "a2"), 1, album)
        assertEquals("a1", player.currentMediaItem?.mediaId)
        assertEquals(listOf("a1", "p1", "p2", "p3", "p4"), comingFromNow())
        assertEquals("the list it plays from stays", QueueKind.PLAYLIST, c.queue.source.value.kind)
    }

    @Test fun keepsTheQueueASongAlreadyComingUpIsNotPlayedTwice() {
        c.settings.setTapSong(TapSong.KEEPS_THE_QUEUE)
        settled { it.behavior.tapSong == TapSong.KEEPS_THE_QUEUE }
        c.player.playQueue(songs("p0", "p1", "p2", "p3"), 0, playlist)
        c.player.playTapped(songs("x", "p3"), 1, album)
        assertEquals(listOf("p3", "p1", "p2"), comingFromNow())
    }

    @Test fun keepsTheQueueWithNothingPlayingTheListPlaysAsBefore() {
        c.settings.setTapSong(TapSong.KEEPS_THE_QUEUE)
        settled { it.behavior.tapSong == TapSong.KEEPS_THE_QUEUE }
        c.player.playTapped(songs("a0", "a1", "a2"), 1, album)
        assertEquals(listOf("a1", "a2"), comingFromNow())
    }

    @Test fun nextInOrderThreeAddsPlayInTheOrderAddedThenThePlaylist() {
        c.settings.setAddToQueue(AddToQueue.NEXT_IN_ORDER)
        settled { it.behavior.addToQueue == AddToQueue.NEXT_IN_ORDER }
        c.player.playQueue(songs("p0", "p1", "p2"), 0, playlist)
        c.player.addToQueue(songs("A"), null)
        c.player.addToQueue(songs("B"), null)
        c.player.addToQueue(songs("C"), null)
        assertEquals(listOf("p0", "A", "B", "C", "p1", "p2"), comingFromNow())
    }

    /** I24 (Ege on Ko-fi): Spotify's "Next in queue" stays when another playlist starts; Prism's queued songs went with it. */
    @Test fun nextInOrderQueuedSongsStayWhenANewListStarts() {
        c.settings.setAddToQueue(AddToQueue.NEXT_IN_ORDER)
        settled { it.behavior.addToQueue == AddToQueue.NEXT_IN_ORDER }
        c.player.playQueue(songs("p0", "p1", "p2"), 0, playlist)
        c.player.addToQueue(songs("A"), null)
        c.player.addToQueue(songs("B"), null)
        c.player.playQueue(songs("a0", "a1", "a2"), 0, album)
        assertEquals(listOf("a0", "A", "B", "a1", "a2"), comingFromNow())
        assertEquals("still the listener's", setOf("A", "B"), c.queue.userQueued.value)
        // A third list keeps them too, and a song added now goes after them.
        c.player.addToQueue(songs("C"), null)
        c.player.playQueue(songs("b0", "b1"), 0, playlist)
        assertEquals(listOf("b0", "A", "B", "C", "b1"), comingFromNow())
    }

    @Test fun nextInOrderShuffledTheQueuedSongsStillComeNext() {
        c.settings.setAddToQueue(AddToQueue.NEXT_IN_ORDER)
        settled { it.behavior.addToQueue == AddToQueue.NEXT_IN_ORDER }
        c.player.playQueue(songs("p0", "p1"), 0, playlist)
        c.player.addToQueue(songs("A"), null)
        c.player.addToQueue(songs("B"), null)
        c.player.playQueue(songs("a0", "a1", "a2", "a3", "a4", "a5"), 0, album, shuffle = true)
        val coming = comingFromNow()
        assertEquals(listOf("A", "B"), coming.drop(1).take(2))
        assertEquals(8, coming.size)
    }

    @Test fun atTheEndANewListStillReplacesTheQueue() {
        c.player.playQueue(songs("p0", "p1"), 0, playlist)
        c.player.addToQueue(songs("A"), null)
        c.player.playQueue(songs("a0", "a1"), 0, album)
        assertEquals(listOf("a0", "a1"), comingFromNow())
        assertEquals(emptySet<String>(), c.queue.userQueued.value)
    }

    @Test fun atTheEndAddsStillGoAfterThePlaylist() {
        c.player.playQueue(songs("p0", "p1", "p2"), 0, playlist)
        c.player.addToQueue(songs("A"), null)
        c.player.addToQueue(songs("B"), null)
        assertEquals(listOf("p0", "p1", "p2", "A", "B"), comingFromNow())
    }
}
