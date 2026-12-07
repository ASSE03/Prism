package desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.model.formatDuration
import desktop.ui.components.CoverArt
import desktop.ui.components.SongActions
import desktop.ui.components.SongMenuButton
import desktop.ui.components.onSecondaryClick
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import com.prism.music.R
import com.prism.music.tr
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme

private enum class SearchTab(private val labelId: Int) {
    ALL(R.string.all),
    SONGS(R.string.songs),
    ALBUMS(R.string.albums),
    ARTISTS(R.string.artists),
    PLAYLISTS(R.string.playlists);

    val label: String get() = tr(labelId)
}

private sealed interface SearchUiState {
    data object Idle : SearchUiState
    data object Loading : SearchUiState
    data class Ready(val sections: SearchSections) : SearchUiState
    data class Error(val message: String) : SearchUiState
}

/** Live Search screen backed by [SearchSource] (Prism's `YouTubeMusic.search` in production). */
@Composable
fun SearchScreen(
    query: String,
    searchSource: SearchSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit = {},
    songActions: SongActions = SongActions.None,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val spacing = PrismDesktopTheme.spacing

    var selectedTab by remember { mutableStateOf(SearchTab.ALL) }
    var retryTick by remember { mutableIntStateOf(0) }
    var uiState by remember { mutableStateOf<SearchUiState>(SearchUiState.Idle) }

    LaunchedEffect(query, retryTick) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            uiState = SearchUiState.Idle
            return@LaunchedEffect
        }
        uiState = SearchUiState.Loading
        uiState = runCatching { searchSource.search(trimmed) }
            .fold(
                onSuccess = { SearchUiState.Ready(it) },
                onFailure = { SearchUiState.Error(it.message ?: tr(R.string.d_search_unreachable)) },
            )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_search"),
    ) {
        Text(
            text = if (query.isBlank()) tr(R.string.search) else tr(R.string.d_search_results_for, query),
            style = MaterialTheme.typography.headlineMedium,
            color = colors.material.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))

        // Filter pills
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            SearchTab.entries.forEach { tab ->
                val active = selectedTab == tab
                Box(
                    modifier = Modifier
                        .clip(shapes.pill)
                        .then(
                            if (active) Modifier.background(colors.chipActiveBg)
                            else Modifier.border(1.dp, colors.chipBorder, shapes.pill)
                        )
                        .clickable { selectedTab = tab }
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .testTag("search_tab_${tab.name.lowercase()}"),
                ) {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) colors.chipActiveText else colors.navText,
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        when (val state = uiState) {
            SearchUiState.Idle -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = tr(R.string.d_search_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.material.onSurfaceVariant,
                    )
                }
            }

            SearchUiState.Loading -> {
                Box(Modifier.fillMaxSize().testTag("search_loading"), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(color = colors.material.primary)
                        Text(
                            text = tr(R.string.d_search_searching),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.material.onSurfaceVariant,
                        )
                    }
                }
            }

            is SearchUiState.Error -> {
                Box(Modifier.fillMaxSize().testTag("search_error"), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = tr(R.string.d_search_failed),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.material.onSurface,
                        )
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.material.onSurfaceVariant,
                        )
                        Button(onClick = { retryTick++ }, modifier = Modifier.testTag("search_retry")) {
                            Text(tr(R.string.d_retry))
                        }
                    }
                }
            }

            is SearchUiState.Ready -> {
                val sections = state.sections
                if (sections.isEmpty) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = tr(R.string.d_search_no_results),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.material.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val showSongs = (selectedTab == SearchTab.ALL || selectedTab == SearchTab.SONGS) && sections.songs.isNotEmpty()
                        val showAlbums = (selectedTab == SearchTab.ALL || selectedTab == SearchTab.ALBUMS) && sections.albums.isNotEmpty()
                        val showArtists = (selectedTab == SearchTab.ALL || selectedTab == SearchTab.ARTISTS) && sections.artists.isNotEmpty()
                        val showPlaylists = (selectedTab == SearchTab.ALL || selectedTab == SearchTab.PLAYLISTS) && sections.playlists.isNotEmpty()

                        if (showSongs) {
                            item("hdr_songs") {
                                SectionHeading(tr(R.string.songs))
                            }
                            val visibleSongs = if (selectedTab == SearchTab.ALL) sections.songs.take(8) else sections.songs
                            itemsIndexed(visibleSongs, key = { idx, s -> "song_${s.id}_$idx" }) { idx, song ->
                                SearchSongRow(
                                    song = song,
                                    onClick = { onPlaySongs(sections.songs, idx) },
                                    songActions = songActions,
                                    modifier = Modifier.testTag("search_song_${song.id}"),
                                )
                            }
                        }

                        if (showAlbums) {
                            item("hdr_albums") {
                                Spacer(Modifier.height(8.dp))
                                SectionHeading(tr(R.string.albums))
                                BrowseCardsRow(sections.albums, circular = false, onNavigate = onNavigate)
                            }
                        }

                        if (showArtists) {
                            item("hdr_artists") {
                                Spacer(Modifier.height(8.dp))
                                SectionHeading(tr(R.string.artists))
                                BrowseCardsRow(sections.artists, circular = true, onNavigate = onNavigate)
                            }
                        }

                        if (showPlaylists) {
                            item("hdr_playlists") {
                                Spacer(Modifier.height(8.dp))
                                SectionHeading(tr(R.string.playlists))
                                BrowseCardsRow(sections.playlists, circular = false, onNavigate = onNavigate)
                            }
                        }

                        item("bottom_pad") { Spacer(Modifier.height(24.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeading(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = PrismDesktopTheme.colors.material.onSurface,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}

@Composable
private fun SearchSongRow(
    song: Song,
    onClick: () -> Unit,
    songActions: SongActions = SongActions.None,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    var menuExpanded by remember(song.id) { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.rounded(12.dp))
            .background(colors.tileSurface)
            .clickable(onClick = onClick)
            .then(
                if (songActions.enabled && !song.unavailable) {
                    Modifier.onSecondaryClick { menuExpanded = true }
                } else Modifier,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CoverArt(
            thumbnail = song.thumbnail,
            seedKey = song.id,
            shape = shapes.smallArt,
            modifier = Modifier.size(46.dp),
            contentDescription = song.title,
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.material.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(song.artistText, song.album?.title?.takeIf { it.isNotBlank() }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = colors.material.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val dur = formatDuration(song.durationSec)
        if (dur.isNotEmpty()) {
            Text(
                text = dur,
                style = MaterialTheme.typography.labelMedium,
                color = colors.material.onSurfaceVariant,
            )
        }
        if (songActions.enabled && !song.unavailable) {
            SongMenuButton(
                song = song,
                actions = songActions,
                expanded = menuExpanded,
                onExpandedChange = { menuExpanded = it },
            )
        }
    }
}

@Composable
private fun BrowseCardsRow(
    items: List<BrowseItem>,
    circular: Boolean,
    onNavigate: (Route) -> Unit,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val artShape = if (circular) shapes.pill else shapes.art
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items.take(12).forEach { item ->
            Column(
                modifier = Modifier
                    .width(140.dp)
                    .clickable {
                        when (item) {
                            is AlbumItem -> onNavigate(Route.Album(item.id, item.title))
                            is ArtistItem -> onNavigate(Route.Artist(item.id, item.title))
                            is PlaylistItem -> onNavigate(Route.PlaylistPage(item.id, item.title))
                            else -> Unit
                        }
                    },
            ) {
                CoverArt(
                    thumbnail = item.thumbnail,
                    seedKey = item.id,
                    shape = artShape,
                    modifier = Modifier.size(140.dp),
                    contentDescription = item.title,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.material.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.subtitle.isNotBlank()) {
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.material.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
