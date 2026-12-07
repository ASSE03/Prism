package desktop.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import desktop.data.LibraryData
import desktop.data.MusicSource
import desktop.ui.components.FilterPill
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenErrorState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.ShelfSection
import desktop.ui.components.SongActions
import desktop.ui.components.TrackRow
import com.prism.music.R
import com.prism.music.tr
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons

private enum class LibraryTab(private val labelId: Int) {
    ALL(R.string.all),
    PLAYLISTS(R.string.playlists),
    ALBUMS(R.string.albums),
    ARTISTS(R.string.artists),
    LIKED(R.string.liked_songs);

    val label: String get() = tr(labelId)
}

private sealed interface LibraryUiState {
    data object Loading : LibraryUiState
    data class Ready(val data: LibraryData) : LibraryUiState
    data class Error(val message: String) : LibraryUiState
}

/** Library screen: signed-out prompt or account playlists, albums, artists, and liked songs. */
@Composable
fun LibraryScreen(
    isLoggedIn: Boolean,
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    onSignIn: () -> Unit = {},
    songActions: SongActions = SongActions.None,
    playlistsVersion: Int = 0,
    onNewPlaylist: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing

    var selectedTab by remember { mutableStateOf(LibraryTab.ALL) }
    var retryTick by remember { mutableIntStateOf(0) }
    var uiState by remember(isLoggedIn, musicSource) { mutableStateOf<LibraryUiState>(LibraryUiState.Loading) }

    LaunchedEffect(isLoggedIn, musicSource, retryTick, playlistsVersion) {
        if (!isLoggedIn) return@LaunchedEffect
        uiState = LibraryUiState.Loading
        uiState = runCatching { musicSource.library() }
            .fold(
                onSuccess = { LibraryUiState.Ready(it) },
                onFailure = { LibraryUiState.Error(it.message ?: tr(R.string.d_library_error)) },
            )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_library"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = tr(R.string.library),
                style = MaterialTheme.typography.displaySmall,
                color = colors.material.onSurface,
            )
            if (isLoggedIn && onNewPlaylist != null) {
                SecondaryActionButton(
                    label = tr(R.string.new_playlist),
                    icon = PrismIcons.Plus,
                    onClick = onNewPlaylist,
                    tag = "library_new_playlist",
                )
            }
        }

        if (!isLoggedIn) {
            ScreenEmptyState(
                title = tr(R.string.d_library_sign_in_title),
                subtitle = tr(R.string.d_library_sign_in_subtitle),
                tag = "library_signed_out",
                actionLabel = tr(R.string.sign_in),
                onAction = onSignIn,
                actionTag = "library_sign_in",
                modifier = Modifier.weight(1f),
            )
            return@Column
        }

        Spacer(Modifier.height(10.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            LibraryTab.entries.forEach { tab ->
                FilterPill(
                    label = tab.label,
                    active = selectedTab == tab,
                    onClick = { selectedTab = tab },
                    tag = "library_tab_${tab.name.lowercase()}",
                )
            }
        }

        Spacer(Modifier.height(spacing.md))

        when (val state = uiState) {
            LibraryUiState.Loading -> {
                ScreenLoadingState(
                    label = tr(R.string.d_library_loading),
                    tag = "library_loading",
                    modifier = Modifier.weight(1f),
                )
            }

            is LibraryUiState.Error -> {
                ScreenErrorState(
                    title = tr(R.string.d_library_error),
                    message = state.message,
                    onRetry = { retryTick++ },
                    tag = "library_error",
                    retryTag = "library_retry",
                    modifier = Modifier.weight(1f),
                )
            }

            is LibraryUiState.Ready -> {
                val data = state.data
                if (data.isEmpty) {
                    ScreenEmptyState(
                        title = tr(R.string.d_library_empty_title),
                        subtitle = tr(R.string.d_library_empty_subtitle),
                        tag = "library_empty",
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    val showPlaylists = (selectedTab == LibraryTab.ALL || selectedTab == LibraryTab.PLAYLISTS) && data.playlists.isNotEmpty()
                    val showAlbums = (selectedTab == LibraryTab.ALL || selectedTab == LibraryTab.ALBUMS) && data.albums.isNotEmpty()
                    val showArtists = (selectedTab == LibraryTab.ALL || selectedTab == LibraryTab.ARTISTS) && data.artists.isNotEmpty()
                    // The list is read once; an unlike here shows at once: a song seen liked here and no longer is left out.
                    // (One the account has and this computer hasn't synced yet still shows.)
                    val likedIds = songActions.likedIds
                    val seenLiked = remember(data) { HashSet<String>() }
                    seenLiked += likedIds
                    val likedSongs = remember(data, likedIds) {
                        if (!songActions.enabled) data.likedSongs else data.likedSongs.filter { it.id in likedIds || it.id !in seenLiked }
                    }
                    val showLiked = (selectedTab == LibraryTab.ALL || selectedTab == LibraryTab.LIKED) && likedSongs.isNotEmpty()

                    if (!showPlaylists && !showAlbums && !showArtists && !showLiked) {
                        ScreenEmptyState(
                            title = tr(R.string.d_library_tab_empty, selectedTab.label.lowercase()),
                            tag = "library_empty",
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(spacing.lg),
                        ) {
                            if (showPlaylists) {
                                ShelfSection(
                                    shelf = Shelf(title = tr(R.string.playlists), items = data.playlists),
                                    tagPrefix = "library_playlists",
                                    onPlaySongs = onPlaySongs,
                                    onNavigate = onNavigate,
                                )
                            }
                            if (showAlbums) {
                                ShelfSection(
                                    shelf = Shelf(title = tr(R.string.albums), items = data.albums),
                                    tagPrefix = "library_albums",
                                    onPlaySongs = onPlaySongs,
                                    onNavigate = onNavigate,
                                )
                            }
                            if (showArtists) {
                                ShelfSection(
                                    shelf = Shelf(title = tr(R.string.artists), items = data.artists),
                                    tagPrefix = "library_artists",
                                    onPlaySongs = onPlaySongs,
                                    onNavigate = onNavigate,
                                )
                            }
                            if (showLiked) {
                                val playableLiked = remember(likedSongs) { likedSongs.filter { !it.unavailable } }
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = tr(R.string.liked_songs),
                                            style = MaterialTheme.typography.headlineSmall,
                                            color = colors.material.onSurface,
                                        )
                                        if (playableLiked.isNotEmpty()) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                PrimaryActionButton(
                                                    label = tr(R.string.widget_play),
                                                    icon = PrismIcons.Play,
                                                    onClick = { onPlaySongs(playableLiked, 0) },
                                                    tag = "library_liked_play",
                                                )
                                                SecondaryActionButton(
                                                    label = tr(R.string.shuffle),
                                                    icon = PrismIcons.Shuffle,
                                                    onClick = { onPlaySongs(playableLiked.shuffled(), 0) },
                                                    tag = "library_liked_shuffle",
                                                )
                                            }
                                        }
                                    }
                                    val visibleLiked = if (selectedTab == LibraryTab.ALL) likedSongs.take(10) else likedSongs
                                    visibleLiked.forEachIndexed { idx, song ->
                                        TrackRow(
                                            index = idx,
                                            song = song,
                                            showIndex = true,
                                            showCover = true,
                                            onClick = {
                                                val playIdx = playableLiked.indexOfFirst { it.id == song.id }
                                                if (playIdx >= 0) onPlaySongs(playableLiked, playIdx)
                                            },
                                            onArtistClick = { ref ->
                                                ref.id?.takeIf { it.isNotBlank() }?.let { aid ->
                                                    onNavigate(Route.Artist(aid, ref.name))
                                                }
                                            },
                                            songActions = songActions,
                                            modifier = Modifier.testTag("library_song_${song.id}"),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(spacing.lg))
                        }
                    }
                }
            }
        }
    }
}
