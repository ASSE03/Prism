package desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.withKeyDown
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import desktop.ui.debug.FakePlayer
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DesktopShellUiTest {
    @get:Rule
    val rule = createComposeRule()

    private val emptySearch = SearchSource { SearchSections() }

    @Test
    fun sidebarNavigationAndHistoryBackForward() {
        val player = FakePlayer.withDemoQueue()
        val nav = DesktopNavigator()
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = emptySearch, navigator = nav)
            }
        }

        rule.onNodeWithTag("screen_home").assertIsDisplayed()

        rule.onNodeWithTag("nav_explore").performClick()
        rule.onNodeWithTag("screen_explore").assertIsDisplayed()

        rule.onNodeWithTag("nav_library").performClick()
        rule.onNodeWithTag("screen_library").assertIsDisplayed()

        rule.onNodeWithTag("nav_replay").performClick()
        rule.onNodeWithTag("screen_replay").assertIsDisplayed()

        rule.onNodeWithTag("nav_back").performClick()
        rule.onNodeWithTag("screen_library").assertIsDisplayed()

        rule.onNodeWithTag("nav_forward").performClick()
        rule.onNodeWithTag("screen_replay").assertIsDisplayed()
    }

    @Test
    fun searchBoxNavigatesToSearchAndClickingSongCallsPlayQueue() {
        val player = FakePlayer()
        val songs = listOf(
            Song("s1", "Midnight Signal", listOf(ArtistRef("Aurora Wave")), durationSec = 200),
            Song("s2", "Silver Tide", listOf(ArtistRef("Coastline")), durationSec = 185),
        )
        val fakeSource = SearchSource { _ ->
            SearchSections(
                songs = songs,
                albums = listOf(AlbumItem("a1", "Signal Album", "Album · Aurora Wave", null)),
                artists = listOf(ArtistItem("ar1", "Solar Drift", "Artist", null)),
                playlists = listOf(PlaylistItem("p1", "Night Synth", "Playlist", null)),
            )
        }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = fakeSource)
            }
        }

        rule.onNodeWithTag("sidebar_search_input").performClick()
        rule.onNodeWithTag("sidebar_search_input").performTextInput("midnight")
        rule.waitForIdle()

        rule.onNodeWithTag("screen_search").assertIsDisplayed()
        rule.onNodeWithText("Midnight Signal").assertIsDisplayed()
        rule.onNodeWithText("Signal Album").assertIsDisplayed()

        rule.onNodeWithTag("search_tab_artists").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Solar Drift").assertIsDisplayed()

        rule.onNodeWithTag("search_tab_playlists").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Night Synth").assertIsDisplayed()

        rule.onNodeWithTag("search_tab_songs").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("search_song_s2").performClick()
        rule.waitForIdle()

        assertEquals(1, player.playQueueCalls.size)
        assertEquals(songs, player.playQueueCalls.first().first)
        assertEquals(1, player.playQueueCalls.first().second)
        assertEquals("Silver Tide", player.state.value.current?.title)
        assertTrue(player.state.value.playing)
    }

    @Test
    fun searchShowsLoadingAndErrorStates() {
        val player = FakePlayer()
        val gate = CompletableDeferred<SearchSections>()
        var fail = true
        val source = SearchSource {
            if (fail) {
                gate.await()
                error("Offline")
            } else {
                SearchSections(songs = listOf(Song("ok1", "Recovered Track", listOf(ArtistRef("Prism")), durationSec = 180)))
            }
        }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = source)
            }
        }

        rule.onNodeWithTag("sidebar_search_input").performClick()
        rule.onNodeWithTag("sidebar_search_input").performTextInput("test")
        rule.onNodeWithTag("search_loading").assertIsDisplayed()

        gate.complete(SearchSections())
        rule.waitForIdle()
        rule.onNodeWithTag("search_error").assertIsDisplayed()

        fail = false
        rule.onNodeWithTag("search_retry").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Recovered Track").assertIsDisplayed()
    }

    @Test
    fun playerBarReflectsPlayerStateAndSeek() {
        val player = FakePlayer.withDemoQueue()
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = emptySearch)
            }
        }

        rule.onNodeWithTag("player_bar_title", useUnmergedTree = true).assertTextEquals("Neon Harbor")
        rule.onNodeWithTag("player_bar_artist", useUnmergedTree = true).assertTextEquals("Lumen Bay")
        rule.onNodeWithTag("player_bar_position").assertTextEquals("1:24")
        rule.onNodeWithTag("player_bar_duration").assertTextEquals("3:41")
        rule.onNodeWithContentDescription("Play").assertIsDisplayed()

        rule.onNodeWithTag("player_bar_play_pause").performClick()
        rule.waitForIdle()
        assertTrue(player.state.value.playing)
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed()

        // Seek via player state update reflects in position label
        player.seekTo(125_000L)
        rule.waitForIdle()
        rule.onNodeWithTag("player_bar_position").assertTextEquals("2:05")
    }

    @Test
    fun spaceIsIgnoredWhileSearchFieldHasFocus() {
        val player = FakePlayer.withDemoQueue()
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = emptySearch)
            }
        }

        assertFalse(player.state.value.playing)
        rule.onNodeWithTag("sidebar_search_input").performClick()
        rule.onNodeWithTag("sidebar_search_input").performKeyInput {
            pressKey(Key.Spacebar)
        }
        rule.waitForIdle()

        assertFalse("Space must not toggle playback while search box is focused", player.state.value.playing)
    }

    @Test
    fun queueReorderRemoveAndClickToPlay() {
        val player = FakePlayer.withDemoQueue()
        rule.setContent {
            // Songs already played move only with Player → In the queue → "Move songs you've played" (the phone's rule).
            PrismDesktopTheme(settings = com.prism.music.data.prefs.AppSettings().let { it.copy(themeMode = com.prism.music.data.prefs.ThemeMode.LIGHT, view = it.view.copy(queuePlayedMoves = true)) }) {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    initialFullPlayerOpen = true,
                )
            }
        }

        rule.onNodeWithTag("full_player_view").assertIsDisplayed()
        assertEquals("Neon Harbor", player.state.value.queue[0].title)
        assertEquals("Paper Moons", player.state.value.queue[1].title)

        // Click third item to play it
        rule.onNodeWithTag("queue_item_2").performClick()
        rule.waitForIdle()
        assertEquals(2, player.state.value.index)
        assertEquals("Slow Static", player.state.value.current?.title)

        // Drag first item down past the second item to reorder
        rule.onNodeWithTag("queue_drag_0", useUnmergedTree = true).performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 130f, durationMillis = 150)
        }
        rule.waitForIdle()
        assertEquals("Paper Moons", player.state.value.queue[0].title)

        // Remove item at index 0
        val countBefore = player.state.value.queue.size
        rule.onNodeWithTag("queue_remove_0").performClick()
        rule.waitForIdle()
        assertEquals(countBefore - 1, player.state.value.queue.size)
        assertTrue(player.state.value.queue.none { it.title == "Paper Moons" })
    }

    @Test
    fun miniPlayerToggleViaButtonAndShortcut() {
        val player = FakePlayer.withDemoQueue()
        var miniOpen by mutableStateOf(false)
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    miniPlayerOpen = miniOpen,
                    onToggleMiniPlayer = { miniOpen = !miniOpen },
                )
            }
        }

        assertFalse(miniOpen)
        rule.onNodeWithTag("title_mini_player").performClick()
        rule.waitForIdle()
        assertTrue(miniOpen)

        // Toggle back off with Ctrl+M
        rule.onNodeWithTag("sidebar_search_input").performKeyInput {
            withKeyDown(Key.CtrlLeft) {
                pressKey(Key.M)
            }
        }
        rule.waitForIdle()
        assertFalse(miniOpen)
    }
}
