package desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import desktop.data.MusicSource
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenErrorState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.ShelfSection
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import java.time.LocalDate
import com.prism.music.R
import com.prism.music.Strings
import com.prism.music.tr
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

fun greetingForHour(hour: Int): String = when (hour) {
    in 5..11 -> tr(R.string.good_morning)
    in 12..16 -> tr(R.string.good_afternoon)
    else -> tr(R.string.good_evening)
}

private sealed interface HomeUiState {
    data object Loading : HomeUiState
    data class Ready(val shelves: List<Shelf>) : HomeUiState
    data class Error(val message: String) : HomeUiState
}

/** Home page backed by [MusicSource.home] (YouTube Music's real home feed, cached for the session). */
@Composable
fun HomeScreen(
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
    /** Made for you (Prism's own mixes from this computer's plays); none shows nothing. */
    forYou: desktop.foryou.ForYouHome = desktop.foryou.ForYouHome.None,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val spacing = PrismDesktopTheme.spacing

    // Made for you is made (or brought up to date) each time Home opens, off the UI thread.
    LaunchedEffect(forYou) { forYou.onHomeShown() }
    val ownMixes by forYou.mixes.collectAsState()
    val hasOwnMixes = !ownMixes.isNullOrEmpty()

    val dateLabel = remember {
        val locale = Strings.activeLocale()
        LocalDate.now()
            .format(DateTimeFormatter.ofPattern("EEEE, MMMM d", locale))
            .uppercase(locale)
    }
    val greeting = remember { greetingForHour(LocalTime.now().hour) }

    var retryTick by remember { mutableIntStateOf(0) }
    var uiState by remember(musicSource) { mutableStateOf<HomeUiState>(HomeUiState.Loading) }

    LaunchedEffect(musicSource, retryTick) {
        uiState = HomeUiState.Loading
        uiState = runCatching { musicSource.home(forceRefresh = retryTick > 0) }
            .fold(
                onSuccess = { HomeUiState.Ready(it.filter { s -> s.items.isNotEmpty() }) },
                onFailure = { HomeUiState.Error(it.message ?: tr(R.string.d_home_error)) },
            )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_home"),
    ) {
        // Header row: date + greeting left, keyboard hint pill right
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = dateLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.material.onSurfaceVariant,
                    modifier = Modifier.testTag("home_date"),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = greeting,
                    style = MaterialTheme.typography.displayMedium,
                    color = colors.material.onSurface,
                    modifier = Modifier.testTag("home_greeting"),
                )
            }
            Box(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clip(shapes.hintPill)
                    .background(colors.hintPillBg)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    text = tr(R.string.d_home_shortcuts_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.hintPillText,
                )
            }
        }

        Spacer(Modifier.height(spacing.md))

        when (val state = uiState) {
            HomeUiState.Loading -> {
                ScreenLoadingState(
                    label = tr(R.string.d_home_loading),
                    tag = "home_loading",
                    modifier = Modifier.weight(1f),
                )
            }

            is HomeUiState.Error -> {
                ScreenErrorState(
                    title = tr(R.string.d_home_error),
                    message = state.message,
                    onRetry = { retryTick++ },
                    tag = "home_error",
                    retryTag = "home_retry",
                    modifier = Modifier.weight(1f),
                )
            }

            is HomeUiState.Ready -> {
                if (state.shelves.isEmpty() && !hasOwnMixes) {
                    ScreenEmptyState(
                        title = tr(R.string.d_home_empty_title),
                        subtitle = tr(R.string.d_home_empty_subtitle),
                        tag = "home_empty",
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
                        ForYouSections(forYou, onNavigate)
                        state.shelves.forEachIndexed { idx, shelf ->
                            ShelfSection(
                                shelf = shelf,
                                tagPrefix = "home_shelf_$idx",
                                onPlaySongs = onPlaySongs,
                                onNavigate = onNavigate,
                            )
                        }
                        Spacer(Modifier.height(spacing.lg))
                    }
                }
            }
        }
    }
}

/** Placeholder screen for routes not yet connected (e.g., Replay). */
@Composable
fun PlaceholderSectionScreen(
    title: String,
    subtitle: String,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val spacing = PrismDesktopTheme.spacing

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.lg)
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineLarge,
            color = colors.material.onSurface,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.material.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shapes.card)
                .background(colors.tileSurface)
                .padding(24.dp),
        ) {
            Text(
                text = tr(R.string.d_coming_soon_search),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.material.onSurfaceVariant,
            )
        }
    }
}
