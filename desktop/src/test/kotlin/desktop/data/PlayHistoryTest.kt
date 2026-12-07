package desktop.data

import com.prism.music.data.HistoryPause
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.BehaviorPrefs
import desktop.player.PlayerState
import desktop.player.RepeatMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Plays are kept as the phone keeps them (HistoryRules.kt, PlaybackService.flushPlayTime), from the player's state. */
class PlayHistoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val a = Song(id = "songA", title = "Made-up A", artists = listOf(ArtistRef("Band A", "UCa")), durationSec = 200)
    private val b = Song(id = "songB", title = "Made-up B", artists = listOf(ArtistRef("Band B", "UCb")), durationSec = 180)
    private val queue = listOf(a, b)

    private var clock = 0L
    private var wall = 1_700_000_000_000L
    private var prefs = BehaviorPrefs()
    private lateinit var file: File
    private lateinit var db: DesktopDatabase
    private lateinit var history: PlayHistory

    private fun open() {
        file = File(tmp.root, "prism.db")
        db = DesktopDatabase.open(file)
        history = PlayHistory({ db.db }, { prefs }, elapsedMs = { clock }, now = { wall })
    }

    @After fun closeAll() {
        if (::history.isInitialized) history.close()
        if (::db.isInitialized) db.close()
    }

    private fun state(index: Int, playing: Boolean = true, positionMs: Long = 0, buffering: Boolean = false, q: List<Song> = queue, repeat: RepeatMode = RepeatMode.OFF) =
        PlayerState(queue = q, index = index, playing = playing, buffering = buffering, positionMs = positionMs,
            durationMs = q.getOrNull(index)?.let { it.durationSec * 1000L } ?: 0, repeat = repeat)

    /** [ms] of listening go by. */
    private fun pass(ms: Long) { clock += ms; wall += ms }

    private fun plays() = runBlocking { db.db.plays().eventsSince(0) }.sortedBy { it.timestamp }

    @Test
    fun aSongHeardLongEnoughIsKeptWhenTheNextStarts() {
        open()
        history.onState(state(0))
        pass(15_000)
        history.onState(state(1))
        history.awaitWrites()
        val p = plays().single()
        assertEquals("songA", p.songId)
        assertEquals(15_000L, p.playedMs)
        assertEquals(wall, p.timestamp)
        assertEquals(null, p.source)
        assertEquals(false, p.excluded)
        // Its song row is there for History's join, and it was played.
        val row = runBlocking { db.db.songs().get("songA") }!!
        assertEquals("Band A", row.primaryArtist)
        assertTrue(row.lastPlayed > 0)
    }

    @Test
    fun aSkipUnderTheThresholdIsNotAPlay() {
        open()
        history.onState(state(0))
        pass(9_999)
        history.onState(state(1))
        history.awaitWrites()
        assertEquals(emptyList<Any>(), plays())
        // Recently played still knows it started, as on the phone.
        assertTrue(runBlocking { db.db.songs().get("songA") }!!.lastPlayed > 0)
    }

    @Test
    fun onlyTimeHeardCounts() {
        open()
        history.onState(state(0, playing = true, buffering = true))
        pass(20_000) // waiting for data
        history.onState(state(0, playing = true))
        pass(6_000)
        history.onState(state(0, playing = false, positionMs = 6_000))
        pass(60_000) // paused
        history.onState(state(0, playing = true, positionMs = 6_000))
        pass(5_000)
        history.onState(state(1))
        history.awaitWrites()
        assertEquals(11_000L, plays().single().playedMs)
    }

    @Test
    fun thePlayCountSettingAndPausingHistoryAreFollowed() {
        open()
        prefs = BehaviorPrefs(playCountSeconds = 30)
        history.onState(state(0)); pass(20_000); history.onState(state(1)) // under 30 s
        pass(31_000)
        prefs = BehaviorPrefs(historyPausedUntil = HistoryPause.FOREVER)
        history.onState(state(0)) // B heard 31 s, but history is paused now
        history.awaitWrites()
        assertEquals(emptyList<Any>(), plays())
        prefs = BehaviorPrefs(playCountSeconds = 0)
        pass(1)
        history.onState(state(1)) // A heard 1 ms counts with "any time"
        history.awaitWrites()
        assertEquals(listOf("songA"), plays().map { it.songId })
    }

    @Test
    fun theSongStillOnIsKeptAtClose() {
        open()
        history.onState(state(1))
        pass(42_000)
        history.close()
        assertEquals(listOf("songB" to 42_000L), plays().map { it.songId to it.playedMs })
    }

    @Test
    fun playsSurviveReopeningTheDatabase() {
        open()
        history.onState(state(0)); pass(30_000); history.onState(state(1)); pass(12_000)
        history.close()
        db.close()
        db = DesktopDatabase.open(file)
        history = PlayHistory({ db.db }, { prefs }, elapsedMs = { clock }, now = { wall })
        assertEquals(listOf("songA" to 30_000L, "songB" to 12_000L), plays().map { it.songId to it.playedMs })
        val historyRows = runBlocking { db.db.plays().historyFlow(10, 0).first() }
        assertEquals(listOf("Made-up B", "Made-up A"), historyRows.map { it.song.title })
    }

    @Test
    fun repeatOneCountsEachTimeRound() {
        open()
        history.onState(state(0, repeat = RepeatMode.ONE))
        pass(199_000)
        history.onState(state(0, positionMs = 199_000, repeat = RepeatMode.ONE))
        pass(1_000)
        history.onState(state(0, positionMs = 200, repeat = RepeatMode.ONE)) // round again
        pass(50_000)
        history.onState(state(1))
        history.awaitWrites()
        assertEquals(listOf(200_000L, 50_000L), plays().map { it.playedMs })
    }

    /** Taking a song out before the one playing moves it up the queue; it's still the same listen. */
    @Test
    fun theQueueChangingAroundTheSongIsNotANewPlay() {
        open()
        val c = Song(id = "songC", title = "Made-up C", artists = emptyList(), durationSec = 100)
        history.onState(state(1, q = listOf(c, a, b)))
        pass(20_000)
        history.onState(state(0, positionMs = 20_000, q = listOf(a, b)))
        pass(20_000)
        history.onState(state(1, q = listOf(a, b)))
        history.awaitWrites()
        assertEquals(listOf("songA" to 40_000L), plays().map { it.songId to it.playedMs })
    }

    @Test
    fun podcastEpisodesAreNeverCounted() {
        open()
        val ep = Song(id = "ep1", title = "Made-up episode", artists = emptyList(), durationSec = 3000, isEpisode = true)
        history.onState(state(0, q = listOf(ep, a)))
        pass(600_000)
        history.onState(state(1, q = listOf(ep, a)))
        history.awaitWrites()
        assertEquals(emptyList<Any>(), plays())
    }
}
