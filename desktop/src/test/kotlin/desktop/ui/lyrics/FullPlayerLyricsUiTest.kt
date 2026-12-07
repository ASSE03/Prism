package desktop.ui.lyrics

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.LyricsSource
import desktop.player.PlayerState
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class FullPlayerLyricsUiTest {
    @get:Rule
    val rule = createComposeRule()

    private val emptySearch = SearchSource { SearchSections() }

    private val songA = Song("song-a", "Made-up Song A", listOf(ArtistRef("Made-up Artist")), durationSec = 200)
    private val songB = Song("song-b", "Made-up Song B", listOf(ArtistRef("Made-up Artist")), durationSec = 180)

    @Test
    fun showsLoadingThenNoLyricsState() {
        val gate = CompletableDeferred<Lyrics?>()
        val player = FakePlayer(PlayerState(queue = listOf(songA), index = 0, durationMs = 200_000L))
        val loader = LyricsLoader { gate.await() }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = loader,
                    initialFullPlayerOpen = true,
                )
            }
        }

        rule.onNodeWithTag("lyrics_loading").assertIsDisplayed()

        gate.complete(null)
        rule.waitForIdle()

        rule.onNodeWithTag("lyrics_empty").assertIsDisplayed()
        rule.onNodeWithText("No lyrics for this song").assertIsDisplayed()
    }

    @Test
    fun showsPlainLyricsAndDoesNotSeekOnClick() {
        val player = FakePlayer(
            PlayerState(queue = listOf(songA), index = 0, positionMs = 12_000L, durationMs = 200_000L)
        )
        val plain = Lyrics(
            source = LyricsSource.GENIUS,
            synced = false,
            lines = listOf(
                LyricLine(-1L, "First made-up line"),
                LyricLine(-1L, "Second made-up line"),
            ),
        )
        val loader = LyricsLoader { plain }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = loader,
                    initialFullPlayerOpen = true,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag("lyrics_plain").assertIsDisplayed()
        rule.onNodeWithText("First made-up line").assertIsDisplayed()
        rule.onNodeWithText("Second made-up line").assertIsDisplayed()
        rule.onNodeWithTag("lyrics_source").assertTextContains("Plain · Genius")
        rule.onNodeWithTag("lyrics_romanize_toggle").assertDoesNotExist()

        rule.onNodeWithTag("lyric_line_1").performClick()
        rule.waitForIdle()
        assertEquals(12_000L, player.state.value.positionMs)
    }

    @Test
    fun showsSyncedWordTimedLyricsAndSeeksOnClick() {
        val player = FakePlayer(
            PlayerState(queue = listOf(songA), index = 0, positionMs = 6_500L, durationMs = 200_000L)
        )
        val synced = Lyrics(
            source = LyricsSource.LYRICSPLUS,
            synced = true,
            lines = listOf(
                LyricLine(
                    timeMs = 5_000L,
                    text = "First made-up line",
                    endMs = 9_000L,
                    words = listOf(
                        LyricWord(5_000L, 6_000L, "First "),
                        LyricWord(6_000L, 7_500L, "made-up "),
                        LyricWord(7_500L, 9_000L, "line"),
                    ),
                ),
                LyricLine(
                    timeMs = 15_000L,
                    text = "Second made-up line",
                    endMs = 20_000L,
                    words = listOf(
                        LyricWord(15_000L, 17_000L, "Second "),
                        LyricWord(17_000L, 20_000L, "made-up line"),
                    ),
                ),
            ),
        )
        val loader = LyricsLoader { synced }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = loader,
                    initialFullPlayerOpen = true,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag("lyrics_synced").assertIsDisplayed()
        rule.onNodeWithTag("lyric_active_bar", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("lyrics_source").assertTextContains("Word-synced · LyricsPlus")

        // Clicking the second line seeks the player to its timestamp.
        rule.onNodeWithTag("lyric_line_1").performClick()
        rule.waitForIdle()
        assertEquals(15_000L, player.state.value.positionMs)
    }

    @Test
    fun songChangeCancelsPreviousFetchAndLoadsNextSong() {
        val gateA = CompletableDeferred<Lyrics?>()
        var cancelledA = false
        val player = FakePlayer(
            PlayerState(queue = listOf(songA, songB), index = 0, durationMs = 200_000L)
        )
        val lyricsB = Lyrics(
            source = LyricsSource.LRCLIB,
            synced = true,
            lines = listOf(LyricLine(1_000L, "Line for second made-up song")),
        )
        val loader = LyricsLoader { song ->
            if (song.id == songA.id) {
                try {
                    gateA.await()
                } catch (e: CancellationException) {
                    cancelledA = true
                    throw e
                }
            } else {
                lyricsB
            }
        }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = loader,
                    initialFullPlayerOpen = true,
                )
            }
        }

        rule.onNodeWithTag("lyrics_loading").assertIsDisplayed()

        rule.runOnIdle { player.next() }
        rule.waitForIdle()

        assertTrue("In-flight fetch for previous song must be cancelled", cancelledA)
        rule.onNodeWithText("Line for second made-up song").assertIsDisplayed()
        rule.onNodeWithTag("lyrics_source").assertTextContains("Synced · LRCLIB")
    }

    @Test
    fun romanizationToggleIsOffByDefaultAndShowsRomanizedLinesWhenEnabled() {
        val player = FakePlayer(
            PlayerState(queue = listOf(songA), index = 0, positionMs = 2_000L, durationMs = 200_000L)
        )
        val lyrics = Lyrics(
            source = LyricsSource.LRCLIB,
            synced = true,
            lines = listOf(
                LyricLine(1_000L, "안녕하세요"),
                LyricLine(5_000L, "こんにちは"),
            ),
        )
        val loader = LyricsLoader { lyrics }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = loader,
                    initialFullPlayerOpen = true,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag("lyrics_romanize_toggle").assertIsDisplayed()
        rule.onNodeWithTag("lyric_roman_0", useUnmergedTree = true).assertDoesNotExist()

        rule.onNodeWithTag("lyrics_romanize_toggle").performClick()
        rule.waitUntil(timeoutMillis = 3_000L) {
            rule.onAllNodesWithTag("lyric_roman_0", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }

        rule.onNodeWithTag("lyric_roman_0", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("lyric_roman_1", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun lyricsDoNotStealShellKeyboardShortcuts() {
        val player = FakePlayer(
            PlayerState(queue = listOf(songA), index = 0, playing = false, positionMs = 1_000L, durationMs = 200_000L)
        )
        val synced = Lyrics(
            source = LyricsSource.LRCLIB,
            synced = true,
            lines = listOf(
                LyricLine(1_000L, "First made-up line"),
                LyricLine(8_000L, "Second made-up line"),
            ),
        )

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = LyricsLoader { synced },
                    initialFullPlayerOpen = true,
                )
            }
        }
        rule.waitForIdle()

        // Click a lyric line first, then verify Space and Esc still reach the shell.
        rule.onNodeWithTag("lyric_line_1").performClick()
        rule.waitForIdle()
        assertEquals(8_000L, player.state.value.positionMs)

        assertFalse(player.state.value.playing)
        rule.onNodeWithTag("lyric_line_1").performKeyInput {
            pressKey(Key.Spacebar)
        }
        rule.waitForIdle()
        assertTrue("Space must still toggle playback when lyrics are shown", player.state.value.playing)

        rule.onNodeWithTag("lyric_line_1").performKeyInput {
            pressKey(Key.Escape)
        }
        rule.waitForIdle()
        rule.onNodeWithTag("full_player_view").assertDoesNotExist()
    }
}
