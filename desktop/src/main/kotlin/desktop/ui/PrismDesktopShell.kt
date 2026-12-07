package desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.onPreviewKeyEvent
import com.prism.music.data.model.PlaylistItem
import desktop.data.EmptyMusicSource
import desktop.data.MusicSource
import desktop.player.PlayerController
import desktop.player.RepeatMode
import desktop.signin.SignInController
import desktop.signin.SignInStrings
import desktop.ui.about.AboutScreen
import desktop.ui.chrome.BottomPlayerBar
import desktop.ui.chrome.UpdateBanner
import desktop.app.DesktopUpdates
import desktop.ui.chrome.DesktopSidebar
import desktop.ui.chrome.DesktopTitleBar
import desktop.ui.input.ShortcutActions
import desktop.ui.input.handleDesktopKeyEvent
import desktop.ui.lyrics.LyricsLoader
import desktop.ui.screens.AlbumScreen
import desktop.ui.screens.ArtistScreen
import desktop.ui.screens.ExploreScreen
import desktop.ui.screens.FullPlayerView
import desktop.ui.screens.HomeScreen
import desktop.ui.screens.LibraryScreen
import desktop.ui.screens.MoodScreen
import desktop.ui.screens.PlaceholderSectionScreen
import desktop.ui.screens.PlaylistScreen
import desktop.ui.screens.SearchScreen
import desktop.ui.signin.SignInScreen
import desktop.ui.signin.BringLibraryCard
import desktop.ui.signin.StartupNotice
import desktop.data.backup.LibraryImporter
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.FullPlayerTab
import desktop.ui.state.Route
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme

/**
 * Root desktop shell combining the custom title bar, sidebar, page router, bottom player bar,
 * full-player overlay, and keyboard shortcuts.
 */
@Composable
fun PrismDesktopShell(
    player: PlayerController,
    searchSource: SearchSource,
    lyricsLoader: LyricsLoader = LyricsLoader.None,
    musicSource: MusicSource = EmptyMusicSource,
    isLoggedIn: Boolean = false,
    onSignIn: () -> Unit = {},
    navigator: DesktopNavigator = remember { DesktopNavigator() },
    darkTheme: Boolean = false,
    onToggleTheme: () -> Unit = {},
    miniPlayerOpen: Boolean = false,
    onToggleMiniPlayer: () -> Unit = {},
    onMinimize: () -> Unit = {},
    onToggleMaximize: () -> Unit = {},
    onClose: () -> Unit = {},
    initialFullPlayerOpen: Boolean = false,
    titleBarWrapper: @Composable (@Composable () -> Unit) -> Unit = { it() },
    modifier: Modifier = Modifier,
    /** The sign-in (from the phone or a backup); null shows the sign-in page as a placeholder. */
    signIn: SignInController? = null,
    /** Brings a phone backup's library into this computer's database; null when there is no database this run. */
    libraryImporter: LibraryImporter? = null,
    /** A line across the top at start: the library couldn't be opened (from a newer Prism, or unreadable). */
    startupNotice: String? = null,
    /** GitHub's latest release, offered across the top when it is newer; null in tests and checks. */
    updates: DesktopUpdates? = null,
    /** Quits Prism (the update's installer is open and needs Prism's files). */
    onQuit: () -> Unit = {},
) {
    val playerState by player.state.collectAsState()
    val account = signIn?.account?.collectAsState()?.value
    // With a sign-in controller the account decides: Library, the sidebar's playlists and every "Sign in" follow it.
    val signedIn = if (signIn != null) account != null else isLoggedIn
    val openSignIn: () -> Unit = if (signIn != null) ({ navigator.navigate(Route.SignIn) }) else onSignIn
    val colors = PrismDesktopTheme.colors

    var searchQuery by remember { mutableStateOf("") }
    var isSearchFocused by remember { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }

    var fullPlayerOpen by remember { mutableStateOf(initialFullPlayerOpen) }
    var fullPlayerTab by remember { mutableStateOf(FullPlayerTab.UP_NEXT) }
    var likedIds by remember { mutableStateOf(setOf<String>()) }
    var volumeBeforeMute by remember { mutableFloatStateOf(0.65f) }
    var sidebarPlaylists by remember { mutableStateOf<List<PlaylistItem>>(emptyList()) }

    LaunchedEffect(signedIn, account, musicSource) {
        sidebarPlaylists = if (signedIn) {
            runCatching { musicSource.library().playlists }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }

    val currentId = playerState.current?.id
    val isCurrentLiked = currentId != null && currentId in likedIds

    fun toggleLike() {
        val id = playerState.current?.id ?: return
        likedIds = if (id in likedIds) likedIds - id else likedIds + id
    }

    fun cycleRepeat() {
        val next = when (playerState.repeat) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        player.setRepeat(next)
    }

    fun toggleMute() {
        if (playerState.volume > 0.001f) {
            volumeBeforeMute = playerState.volume
            player.setVolume(0f)
        } else {
            player.setVolume(volumeBeforeMute.coerceAtLeast(0.25f))
        }
    }

    // Any page asked for (the sidebar, a link, the tray's "About Prism") shows that page, not the full player over it.
    val navigations = navigator.navigations
    LaunchedEffect(navigations) { if (navigations > 0) fullPlayerOpen = false }

    fun focusSearch() {
        fullPlayerOpen = false
        if (navigator.current !is Route.Search) {
            navigator.navigate(Route.Search(searchQuery))
        }
        runCatching { searchFocusRequester.requestFocus() }
    }

    val shortcutActions = remember(player, navigator, onToggleMiniPlayer) {
        ShortcutActions(
            onTogglePlay = { player.togglePlay() },
            onNext = { player.next() },
            onPrevious = { player.previous() },
            onVolumeDelta = { delta -> player.setVolume((player.state.value.volume + delta).coerceIn(0f, 1f)) },
            onToggleLyrics = {
                fullPlayerTab = FullPlayerTab.UP_NEXT
                fullPlayerOpen = !fullPlayerOpen
            },
            onToggleMiniPlayer = onToggleMiniPlayer,
            onFocusSearch = ::focusSearch,
            onBack = {
                if (fullPlayerOpen) fullPlayerOpen = false else navigator.back()
            },
            onForward = {
                if (!fullPlayerOpen) navigator.forward()
            },
            onEscape = {
                if (fullPlayerOpen) {
                    fullPlayerOpen = false
                    true
                } else false
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.windowGradientEnd)
            .drawBehind {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(colors.windowGradientStart, colors.windowGradientMid, colors.windowGradientEnd),
                        center = Offset(size.width * 0.75f, -size.height * 0.1f),
                        radius = size.maxDimension * 1.1f,
                    )
                )
            }
            .onPreviewKeyEvent { event ->
                handleDesktopKeyEvent(event, isSearchFocused, shortcutActions)
            },
    ) {
        titleBarWrapper {
            DesktopTitleBar(
                canGoBack = fullPlayerOpen || navigator.canGoBack,
                canGoForward = !fullPlayerOpen && navigator.canGoForward,
                onBack = {
                    if (fullPlayerOpen) fullPlayerOpen = false else navigator.back()
                },
                onForward = { navigator.forward() },
                isDark = darkTheme,
                onToggleTheme = onToggleTheme,
                onToggleMiniPlayer = onToggleMiniPlayer,
                onMinimize = onMinimize,
                onToggleMaximize = onToggleMaximize,
                onClose = onClose,
                onDarkSurface = fullPlayerOpen,
                modifier = if (fullPlayerOpen) Modifier.background(colors.fullPlayerBg) else Modifier,
            )
        }

        if (updates != null && !fullPlayerOpen) {
            val update by updates.available.collectAsState()
            val progress by updates.progress.collectAsState()
            update?.let { u ->
                UpdateBanner(
                    u, progress,
                    onUpdate = { updates.install(u, onHandedOver = onQuit) },
                    onWhatsNew = { updates.openPage(u) },
                    onNotNow = { updates.dismiss() },
                )
            }
        }

        var noticeShown by remember(startupNotice) { mutableStateOf(startupNotice != null) }
        if (startupNotice != null && noticeShown && !fullPlayerOpen) {
            StartupNotice(startupNotice, onDismiss = { noticeShown = false })
        }

        if (fullPlayerOpen) {
            FullPlayerView(
                state = playerState,
                liked = isCurrentLiked,
                activeTab = fullPlayerTab,
                onSelectTab = { fullPlayerTab = it },
                onClose = { fullPlayerOpen = false },
                onToggleLike = ::toggleLike,
                onToggleShuffle = { player.setShuffle(!playerState.shuffle) },
                onPrevious = { player.previous() },
                onTogglePlay = { player.togglePlay() },
                onNext = { player.next() },
                onSeek = { player.seekTo(it) },
                onSkipTo = { player.skipTo(it) },
                onRemoveAt = { player.removeAt(it) },
                onMove = { from, to -> player.move(from, to) },
                lyricsLoader = lyricsLoader,
                positionNow = { player.positionNow() },
                modifier = Modifier.weight(1f),
            )
        } else {
            Row(Modifier.weight(1f)) {
                DesktopSidebar(
                    currentRoute = navigator.current,
                    searchQuery = searchQuery,
                    searchFocusRequester = searchFocusRequester,
                    onSearchQueryChange = { q ->
                        searchQuery = q
                        if (navigator.current is Route.Search) {
                            navigator.navigate(Route.Search(q))
                        }
                    },
                    onSearchSubmit = { q ->
                        navigator.navigate(Route.Search(q))
                    },
                    onSearchFocusChanged = { isSearchFocused = it },
                    onNavigate = { route ->
                        navigator.navigate(route)
                    },
                    playlists = sidebarPlaylists,
                    accountName = account?.let { it.name.ifBlank { SignInStrings.SIGNED_IN } },
                )

                Box(Modifier.weight(1f).fillMaxHeight()) {
                    when (val route = navigator.current) {
                        Route.Home -> HomeScreen(
                            musicSource = musicSource,
                            onPlaySongs = { songs, startIndex -> player.playQueue(songs, startIndex) },
                            onNavigate = { navigator.navigate(it) },
                        )
                        Route.Explore -> ExploreScreen(
                            musicSource = musicSource,
                            onPlaySongs = { songs, startIndex -> player.playQueue(songs, startIndex) },
                            onNavigate = { navigator.navigate(it) },
                        )
                        Route.Library -> LibraryScreen(
                            isLoggedIn = signedIn,
                            musicSource = musicSource,
                            onPlaySongs = { songs, startIndex -> player.playQueue(songs, startIndex) },
                            onNavigate = { navigator.navigate(it) },
                            onSignIn = openSignIn,
                        )
                        Route.Replay -> PlaceholderSectionScreen(
                            title = "Replay",
                            subtitle = "Listening stats across your devices",
                            tag = "screen_replay",
                        )
                        is Route.Search -> SearchScreen(
                            query = route.query.ifEmpty { searchQuery },
                            searchSource = searchSource,
                            onPlaySongs = { songs, startIndex -> player.playQueue(songs, startIndex) },
                            onNavigate = { navigator.navigate(it) },
                        )
                        is Route.Album -> AlbumScreen(
                            albumId = route.id,
                            initialTitle = route.title,
                            musicSource = musicSource,
                            onPlaySongs = { songs, startIndex -> player.playQueue(songs, startIndex) },
                            onNavigate = { navigator.navigate(it) },
                        )
                        is Route.Artist -> ArtistScreen(
                            artistId = route.id,
                            initialTitle = route.title,
                            musicSource = musicSource,
                            onPlaySongs = { songs, startIndex -> player.playQueue(songs, startIndex) },
                            onNavigate = { navigator.navigate(it) },
                        )
                        is Route.PlaylistPage -> PlaylistScreen(
                            playlistId = route.id,
                            initialTitle = route.title,
                            musicSource = musicSource,
                            onPlaySongs = { songs, startIndex -> player.playQueue(songs, startIndex) },
                            onNavigate = { navigator.navigate(it) },
                        )
                        is Route.Mood -> MoodScreen(
                            browseId = route.browseId,
                            params = route.params,
                            title = route.title,
                            musicSource = musicSource,
                            onPlaySongs = { songs, startIndex -> player.playQueue(songs, startIndex) },
                            onNavigate = { navigator.navigate(it) },
                        )
                        Route.About -> AboutScreen()
                        Route.SignIn -> if (signIn != null) SignInScreen(signIn, extra = {
                            if (libraryImporter != null || startupNotice != null) BringLibraryCard(libraryImporter, signIn.pickBackup)
                        }) else PlaceholderSectionScreen(
                            title = SignInStrings.SIGN_IN,
                            subtitle = SignInStrings.TITLE,
                            tag = "screen_signin",
                        )
                    }
                }
            }

            BottomPlayerBar(
                state = playerState,
                liked = isCurrentLiked,
                lyricsActive = fullPlayerOpen,
                queueActive = fullPlayerOpen && fullPlayerTab == FullPlayerTab.UP_NEXT,
                onToggleLike = ::toggleLike,
                onToggleShuffle = { player.setShuffle(!playerState.shuffle) },
                onPrevious = { player.previous() },
                onTogglePlay = { player.togglePlay() },
                onNext = { player.next() },
                onCycleRepeat = ::cycleRepeat,
                onSeek = { player.seekTo(it) },
                onVolumeChange = { player.setVolume(it) },
                onToggleMute = ::toggleMute,
                onOpenLyrics = {
                    fullPlayerTab = FullPlayerTab.UP_NEXT
                    fullPlayerOpen = true
                },
                onOpenQueue = {
                    fullPlayerTab = FullPlayerTab.UP_NEXT
                    fullPlayerOpen = true
                },
                onOpenFullPlayer = { fullPlayerOpen = true },
            )
        }
    }
}
