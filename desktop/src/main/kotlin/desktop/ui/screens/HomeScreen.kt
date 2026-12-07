package desktop.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.Song
import desktop.ui.components.CoverArt
import desktop.ui.debug.FakePlayer
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private data class QuickTile(
    val title: String,
    val seed: String,
    val spectrum: Boolean = false,
    val songIndex: Int? = null,
    val route: Route? = null,
)

private data class MixCardData(
    val title: String,
    val subtitle: String,
    val seed: String,
    val startIndex: Int,
)

private val HomeQuickTiles = listOf(
    QuickTile("Liked songs", "Liked songs", spectrum = true, route = Route.Playlist("Liked songs")),
    QuickTile("Neon Harbor", "Neon Harbor", songIndex = 0),
    QuickTile("Late drive", "Late drive", route = Route.Playlist("Late drive")),
    QuickTile("Glass Hours", "Glass Hours", songIndex = 4),
)

private val HomeMixCards = listOf(
    MixCardData("Your Sunday\nnight pop", "Lumen Bay, Ivory Coastline", "sunday-pop", 0),
    MixCardData("Daily Mix 1", "Paper Moons, Rue Laurel", "daily-mix-1", 1),
    MixCardData("Daily Mix 2", "Night Static, Halcyon", "daily-mix-2", 2),
    MixCardData("New to you", "Fresh finds from your taste", "new-to-you", 3),
    MixCardData("Radio", "Based on Neon Harbor", "radio-nh", 4),
)

fun greetingForHour(hour: Int): String = when (hour) {
    in 5..11 -> "Good morning"
    in 12..16 -> "Good afternoon"
    else -> "Good evening"
}

/** Home page shell matching mockup-home, with live date/greeting and Milestone 2 section placeholders. */
@Composable
fun HomeScreen(
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val spacing = PrismDesktopTheme.spacing

    val dateLabel = remember {
        LocalDate.now()
            .format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US))
            .uppercase(Locale.US)
    }
    val greeting = remember { greetingForHour(LocalTime.now().hour) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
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
                    text = "Space play/pause · Ctrl → next · Ctrl L lyrics",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.hintPillText,
                )
            }
        }

        Spacer(Modifier.height(spacing.md))

        // Bento row: Replay card (left) + 2x2 quick tiles (right)
        Row(
            modifier = Modifier.fillMaxWidth().height(142.dp),
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            // Replay card placeholder
            Box(
                modifier = Modifier
                    .weight(1.25f)
                    .fillMaxSize()
                    .clip(shapes.card)
                    .background(Brush.linearGradient(colors.replayCardGradient))
                    .clickable { onNavigate(Route.Replay) }
                    .padding(20.dp),
                contentAlignment = Alignment.BottomStart,
            ) {
                Column {
                    Text(
                        text = "REPLAY 2026",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.85f),
                    )
                    Text(
                        text = "85h 57m",
                        style = MaterialTheme.typography.displaySmall,
                        color = Color.White,
                    )
                    Text(
                        text = "Lumen Bay · Neon Harbor",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.9f),
                    )
                }
            }

            // Two columns of two quick tiles each
            Column(
                modifier = Modifier.weight(1f).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                HomeQuickTileRow(HomeQuickTiles[0], onPlaySongs, onNavigate, Modifier.weight(1f))
                HomeQuickTileRow(HomeQuickTiles[2], onPlaySongs, onNavigate, Modifier.weight(1f))
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                HomeQuickTileRow(HomeQuickTiles[1], onPlaySongs, onNavigate, Modifier.weight(1f))
                HomeQuickTileRow(HomeQuickTiles[3], onPlaySongs, onNavigate, Modifier.weight(1f))
            }
        }

        Spacer(Modifier.height(spacing.lg))

        // Made for you section
        Text(
            text = "Made for you",
            style = MaterialTheme.typography.headlineSmall,
            color = colors.material.onSurface,
        )
        Text(
            text = "Made on this computer from what you play (placeholder — live feed in milestone 2)",
            style = MaterialTheme.typography.bodySmall,
            color = colors.material.onSurfaceVariant,
        )

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            HomeMixCards.forEach { card ->
                Column(
                    modifier = Modifier
                        .width(158.dp)
                        .clickable { onPlaySongs(FakePlayer.DemoSongs, card.startIndex) },
                ) {
                    Box(
                        modifier = Modifier
                            .size(158.dp)
                            .clip(shapes.tile),
                    ) {
                        CoverArt(
                            thumbnail = null,
                            seedKey = card.seed,
                            shape = shapes.tile,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.42f))
                                    )
                                ),
                        )
                        Text(
                            text = card.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                            color = Color.White,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(12.dp),
                        )
                    }
                    Spacer(Modifier.height(7.dp))
                    Text(
                        text = card.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.material.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(spacing.lg))
    }
}

@Composable
private fun HomeQuickTileRow(
    tile: QuickTile,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.tile)
            .background(colors.tileSurface)
            .clickable {
                when {
                    tile.songIndex != null -> onPlaySongs(FakePlayer.DemoSongs, tile.songIndex)
                    tile.route != null -> onNavigate(tile.route)
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(
            thumbnail = null,
            seedKey = tile.seed,
            shape = shapes.rounded(0.dp),
            useSpectrumSwatch = tile.spectrum,
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.width(14.dp))
        Text(
            text = tile.title,
            style = MaterialTheme.typography.titleSmall,
            color = colors.material.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(end = 12.dp),
        )
    }
}

/** Clean Milestone 2 placeholder screen for Explore, Library, Replay, and Playlist routes. */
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
                text = "Coming in milestone 2 once sign-in, library, and live feeds are connected. Use Search (Ctrl K) to find and queue songs right now.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.material.onSurfaceVariant,
            )
        }
    }
}
