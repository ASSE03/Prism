package desktop.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import desktop.data.MusicSource
import desktop.ui.components.CoverArt
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenErrorState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.ShelfSection
import desktop.ui.components.SongActions
import desktop.ui.components.TrackRow
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons

private sealed interface ArtistUiState {
    data object Loading : ArtistUiState
    data class Ready(val page: ArtistPage) : ArtistUiState
    data class Error(val message: String) : ArtistUiState
}

/** Artist page: header, top songs, albums, singles, and similar artists. */
@Composable
fun ArtistScreen(
    artistId: String,
    initialTitle: String = "",
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    songActions: SongActions = SongActions.None,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val spacing = PrismDesktopTheme.spacing

    var retryTick by remember { mutableIntStateOf(0) }
    var uiState by remember(artistId, musicSource) { mutableStateOf<ArtistUiState>(ArtistUiState.Loading) }

    LaunchedEffect(artistId, musicSource, retryTick) {
        uiState = ArtistUiState.Loading
        uiState = runCatching { musicSource.artist(artistId) }
            .fold(
                onSuccess = { ArtistUiState.Ready(it) },
                onFailure = { ArtistUiState.Error(it.message ?: com.prism.music.tr(com.prism.music.R.string.d_artist_error)) },
            )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_artist"),
    ) {
        when (val state = uiState) {
            ArtistUiState.Loading -> {
                ScreenLoadingState(
                    label = if (initialTitle.isNotBlank()) com.prism.music.tr(com.prism.music.R.string.d_loading_named, initialTitle) else com.prism.music.tr(com.prism.music.R.string.d_artist_loading),
                    tag = "artist_loading",
                    modifier = Modifier.weight(1f),
                )
            }

            is ArtistUiState.Error -> {
                ScreenErrorState(
                    title = com.prism.music.tr(com.prism.music.R.string.d_artist_error),
                    message = state.message,
                    onRetry = { retryTick++ },
                    tag = "artist_error",
                    retryTag = "artist_retry",
                    modifier = Modifier.weight(1f),
                )
            }

            is ArtistUiState.Ready -> {
                val page = state.page
                val nonEmptyShelves = remember(page.shelves) { page.shelves.filter { it.items.isNotEmpty() } }
                val topSongsShelfIndex = remember(nonEmptyShelves) {
                    nonEmptyShelves.indexOfFirst { s ->
                        s.items.all { it is SongItem } && s.items.any { !(it as SongItem).song.isVideo }
                    }
                }
                val topSongs = remember(nonEmptyShelves, topSongsShelfIndex) {
                    if (topSongsShelfIndex >= 0) {
                        nonEmptyShelves[topSongsShelfIndex].items
                            .filterIsInstance<SongItem>()
                            .map { it.song }
                            .filter { !it.unavailable }
                    } else emptyList()
                }

                if (page.name.isBlank() && nonEmptyShelves.isEmpty()) {
                    ScreenEmptyState(
                        title = com.prism.music.tr(com.prism.music.R.string.d_artist_not_found),
                        tag = "artist_empty",
                        modifier = Modifier.weight(1f),
                    )
                    return@Column
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CoverArt(
                            thumbnail = page.thumbnail,
                            seedKey = page.id.ifBlank { page.name },
                            shape = shapes.pill,
                            modifier = Modifier.size(160.dp),
                            contentDescription = page.name,
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = com.prism.music.tr(com.prism.music.R.string.artist).uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.sectionEyebrow,
                            )
                            Text(
                                text = page.name.ifBlank { initialTitle },
                                style = MaterialTheme.typography.displaySmall,
                                color = colors.material.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("artist_name"),
                            )
                            val subscribers = page.subscribers
                            if (!subscribers.isNullOrBlank()) {
                                Text(
                                    text = subscribers,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.material.onSurfaceVariant,
                                )
                            }
                            val description = page.description
                            if (!description.isNullOrBlank()) {
                                Text(
                                    text = description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.material.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (topSongs.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    PrimaryActionButton(
                                        label = com.prism.music.tr(com.prism.music.R.string.widget_play),
                                        icon = PrismIcons.Play,
                                        onClick = { onPlaySongs(topSongs, 0) },
                                        tag = "artist_play",
                                    )
                                    SecondaryActionButton(
                                        label = com.prism.music.tr(com.prism.music.R.string.shuffle),
                                        icon = PrismIcons.Shuffle,
                                        onClick = { onPlaySongs(topSongs.shuffled(), 0) },
                                        tag = "artist_shuffle",
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(spacing.lg))

                    if (nonEmptyShelves.isEmpty()) {
                        ScreenEmptyState(
                            title = com.prism.music.tr(com.prism.music.R.string.d_artist_empty),
                            tag = "artist_empty",
                            modifier = Modifier.fillMaxWidth().height(180.dp),
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(spacing.lg)) {
                            // Top songs as rows
                            if (topSongsShelfIndex >= 0 && topSongs.isNotEmpty()) {
                                val topShelf = nonEmptyShelves[topSongsShelfIndex]
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = topShelf.title.ifBlank { com.prism.music.tr(com.prism.music.R.string.top_songs_2) },
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = colors.material.onSurface,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    topSongs.take(10).forEachIndexed { idx, song ->
                                        TrackRow(
                                            index = idx,
                                            song = song,
                                            showIndex = true,
                                            showCover = true,
                                            onClick = { onPlaySongs(topSongs, idx) },
                                            songActions = songActions,
                                            modifier = Modifier.testTag("artist_song_${song.id}"),
                                        )
                                    }
                                }
                            }

                            // Albums, singles, playlists, similar artists
                            nonEmptyShelves.forEachIndexed { idx, shelf ->
                                if (idx == topSongsShelfIndex) return@forEachIndexed
                                ShelfSection(
                                    shelf = shelf,
                                    tagPrefix = "artist_shelf_$idx",
                                    onPlaySongs = onPlaySongs,
                                    onNavigate = onNavigate,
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
