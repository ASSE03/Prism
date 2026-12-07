package desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import com.prism.music.ui.theme.GlassSurface
import com.prism.music.ui.theme.LocalHazeState
import com.prism.music.ui.theme.glassSamplesThePage
import com.prism.music.ui.theme.glassSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.prism.music.data.model.Song
import desktop.player.PlayerState
import desktop.ui.components.CoverArt
import desktop.ui.components.InteractiveBar
import desktop.ui.components.formatTimeMs
import desktop.ui.lyrics.FullPlayerLyricsPane
import desktop.ui.lyrics.LyricsLoader
import desktop.ui.state.FullPlayerTab
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons
import kotlin.math.roundToInt

/** Full-window atmospheric player view matching mockup-player. */
@Composable
fun FullPlayerView(
    state: PlayerState,
    liked: Boolean,
    activeTab: FullPlayerTab,
    onSelectTab: (FullPlayerTab) -> Unit,
    onClose: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkipTo: (Int) -> Unit,
    onRemoveAt: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    lyricsLoader: LyricsLoader = LyricsLoader.None,
    positionNow: () -> Long = { state.positionMs },
    modifier: Modifier = Modifier,
    /** "Start radio" from the song playing (Up next's header); null hides it. */
    onStartRadio: (() -> Unit)? = null,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val song = state.current

    val settings = PrismDesktopTheme.settings
    // Glass as on the phone's player (Settings → Glass: Liquid, Frosted, or none): the side panel is the phone's own
    // GlassSurface over this backdrop, which it samples only when some glass is on.
    val haze = rememberHazeState()
    val glassOn = glassSamplesThePage(android.os.Build.VERSION.SDK_INT, settings.liquidGlass, settings.frostedGlass)

    Box(modifier = modifier.fillMaxSize().testTag("full_player_view")) {
        // The backdrop: the cover, blurred (the phone's "Now playing" background), under the accent's glows.
        Box(Modifier.fillMaxSize().glassSource(haze, glassOn, colors.fullPlayerBg).background(colors.fullPlayerBg)) {
            CoverArt(
                thumbnail = song?.thumbnail,
                seedKey = song?.title ?: "prism-full",
                shape = RectangleShape,
                modifier = Modifier.fillMaxSize().blur(70.dp).graphicsLayer { alpha = 0.5f }.testTag("full_player_backdrop"),
            )
            Box(
                Modifier.fillMaxSize().drawBehind {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(colors.fullPlayerGlowWarm.copy(alpha = 0.85f), Color.Transparent),
                            center = Offset(size.width * 0.2f, size.height * 0.3f),
                            radius = size.maxDimension * 0.65f,
                        )
                    )
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(colors.fullPlayerGlowCool.copy(alpha = 0.85f), Color.Transparent),
                            center = Offset(size.width * 0.9f, size.height * 0.9f),
                            radius = size.maxDimension * 0.6f,
                        )
                    )
                    // Keeps white text readable over a bright cover.
                    drawRect(Color.Black.copy(alpha = 0.25f))
                },
            )
        }
        Row(Modifier.fillMaxSize()) {
            // Left column: cover, title, seek, transport
            Column(
                modifier = Modifier
                    .width(420.dp)
                    .fillMaxHeight()
                    .padding(start = 52.dp, top = 64.dp, end = 24.dp, bottom = 24.dp),
            ) {
                CoverArt(
                    thumbnail = song?.thumbnail,
                    seedKey = song?.title ?: "prism-full",
                    shape = shapes.card,
                    modifier = Modifier
                        .size(340.dp)
                        .shadow(24.dp, shapes.card, ambientColor = Color.Black.copy(alpha = 0.5f)),
                    contentDescription = song?.title ?: com.prism.music.tr(com.prism.music.R.string.d_cover),
                )
                Spacer(Modifier.height(22.dp))
                Text(
                    text = song?.title ?: com.prism.music.tr(com.prism.music.R.string.widget_nothing),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.fullPlayerOnBg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("full_player_title"),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = listOfNotNull(song?.artistText, song?.album?.title).joinToString(" · ").ifBlank { com.prism.music.tr(com.prism.music.R.string.d_player_queue_hint) },
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.fullPlayerMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(16.dp))

                val progress = if (state.durationMs > 0) {
                    (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
                } else 0f

                Row(
                    modifier = Modifier.width(340.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = formatTimeMs(state.positionMs),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                        color = colors.fullPlayerMuted,
                    )
                    InteractiveBar(
                        fraction = progress,
                        onChange = { frac -> if (state.durationMs > 0) onSeek((frac * state.durationMs).toLong()) },
                        trackColor = colors.fullPlayerOnBg.copy(alpha = 0.18f),
                        fillColor = colors.fullPlayerOnBg,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = formatTimeMs(state.durationMs),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                        color = colors.fullPlayerMuted,
                    )
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    modifier = Modifier.width(340.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayerIcon(
                        icon = PrismIcons.Shuffle,
                        description = com.prism.music.tr(com.prism.music.R.string.shuffle),
                        tint = if (state.shuffle) colors.spectrum.first() else colors.fullPlayerOnBg,
                        onClick = onToggleShuffle,
                    )
                    PlayerIcon(
                        icon = PrismIcons.SkipPrevious,
                        description = com.prism.music.tr(com.prism.music.R.string.widget_previous),
                        tint = colors.fullPlayerOnBg,
                        onClick = onPrevious,
                    )
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(shapes.pill)
                            .background(colors.fullPlayerButtonBg)
                            .clickable(onClick = onTogglePlay)
                            .testTag("full_player_play_pause"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (state.playing) PrismIcons.Pause else PrismIcons.Play,
                            contentDescription = if (state.playing) com.prism.music.tr(com.prism.music.R.string.widget_pause) else com.prism.music.tr(com.prism.music.R.string.widget_play),
                            tint = colors.fullPlayerButtonIcon,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    PlayerIcon(
                        icon = PrismIcons.SkipNext,
                        description = com.prism.music.tr(com.prism.music.R.string.widget_next),
                        tint = colors.fullPlayerOnBg,
                        onClick = onNext,
                    )
                    PlayerIcon(
                        icon = if (liked) PrismIcons.HeartFilled else PrismIcons.HeartOutline,
                        description = if (liked) com.prism.music.tr(com.prism.music.R.string.unlike) else com.prism.music.tr(com.prism.music.R.string.widget_like),
                        tint = if (liked) colors.likeActive else colors.fullPlayerOnBg,
                        onClick = onToggleLike,
                        modifier = Modifier.testTag("full_player_like"),
                    )
                }
            }

            // Center column: Real lyrics
            FullPlayerLyricsPane(
                song = song,
                positionMs = state.positionMs,
                playing = state.playing,
                positionNow = positionNow,
                lyricsLoader = lyricsLoader,
                onSeek = onSeek,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(start = 16.dp, top = 52.dp, end = 24.dp, bottom = 24.dp),
            )

            // Right column: Up next / Related / About panel
            CompositionLocalProvider(LocalHazeState provides haze) {
                GlassSurface(
                    modifier = Modifier.width(310.dp).fillMaxHeight().padding(top = 44.dp, end = 12.dp, bottom = 12.dp)
                        .testTag("full_player_panel"),
                    shape = shapes.card,
                    onMedia = true,
                    elevation = 8.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.fullPlayerPanelBg)
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FullPlayerTab.entries.forEach { tab ->
                                val selected = activeTab == tab
                                Box(
                                    modifier = Modifier
                                        .clip(shapes.pill)
                                        .then(
                                            if (selected) Modifier.background(colors.fullPlayerButtonBg)
                                            else Modifier.border(1.dp, colors.fullPlayerOnBg.copy(alpha = 0.22f), shapes.pill)
                                        )
                                        .clickable { onSelectTab(tab) }
                                        .padding(horizontal = 12.dp, vertical = 5.dp)
                                        .testTag("queue_tab_${tab.name.lowercase()}"),
                                ) {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) colors.fullPlayerButtonIcon else colors.fullPlayerOnBg,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(14.dp))

                        when (activeTab) {
                            FullPlayerTab.UP_NEXT -> {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = com.prism.music.tr(com.prism.music.R.string.d_player_up_next_count, state.queue.size),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.fullPlayerMuted,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (onStartRadio != null && song != null) {
                                        Text(
                                            text = com.prism.music.tr(com.prism.music.R.string.start_radio),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.fullPlayerOnBg,
                                            modifier = Modifier.clip(shapes.pill).clickable(onClick = onStartRadio)
                                                .padding(horizontal = 10.dp, vertical = 4.dp).testTag("start_radio"),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                QueueList(
                                    queue = state.queue,
                                    currentIndex = state.index,
                                    onSkipTo = onSkipTo,
                                    onRemoveAt = onRemoveAt,
                                    onMove = onMove,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            FullPlayerTab.RELATED -> {
                                Text(
                                    text = com.prism.music.tr(com.prism.music.R.string.d_player_related_placeholder),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fullPlayerMuted,
                                )
                            }
                            FullPlayerTab.ABOUT -> {
                                Text(
                                    text = song?.let { "${it.title}\n${it.artistText}\n${it.album?.title.orEmpty()}".trim() }
                                        ?: com.prism.music.tr(com.prism.music.R.string.d_player_no_track),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fullPlayerMuted,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Top-left Esc pill button
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 20.dp, top = 14.dp)
                .clip(shapes.pill)
                .border(1.dp, colors.fullPlayerOnBg.copy(alpha = 0.2f), shapes.pill)
                .clickable(onClick = onClose)
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag("full_player_close"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = PrismIcons.ChevronDown,
                contentDescription = com.prism.music.tr(com.prism.music.R.string.d_close_player),
                tint = colors.fullPlayerMuted,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = "Esc",
                style = MaterialTheme.typography.labelMedium,
                color = colors.fullPlayerMuted,
            )
        }
    }
}

@Composable
private fun QueueList(
    queue: List<Song>,
    currentIndex: Int,
    onSkipTo: (Int) -> Unit,
    onRemoveAt: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val rowHeightPx = with(LocalDensity.current) { 58.dp.toPx() }
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    if (queue.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = com.prism.music.tr(com.prism.music.R.string.d_player_queue_empty),
                style = MaterialTheme.typography.bodySmall,
                color = colors.fullPlayerMuted,
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("queue_list"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        itemsIndexed(queue, key = { idx, s -> "${s.id}_$idx" }) { index, song ->
            val isCurrent = index == currentIndex
            val isDragging = draggingIndex == index
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(if (isDragging) 1f else 0f)
                    .graphicsLayer { translationY = if (isDragging) dragOffsetY else 0f }
                    .clip(shapes.smallArt)
                    .background(
                        when {
                            isDragging -> colors.fullPlayerActiveRow.copy(alpha = 0.28f)
                            isCurrent -> colors.fullPlayerActiveRow
                            else -> Color.Transparent
                        }
                    )
                    .clickable { onSkipTo(index) }
                    .padding(horizontal = 6.dp, vertical = 6.dp)
                    .testTag("queue_item_$index"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .pointerInput(index, queue.size) {
                            detectDragGestures(
                                onDragStart = {
                                    draggingIndex = index
                                    dragOffsetY = 0f
                                },
                                onDragEnd = {
                                    val from = draggingIndex
                                    if (from != null) {
                                        val deltaRows = (dragOffsetY / rowHeightPx).roundToInt()
                                        val target = (from + deltaRows).coerceIn(0, queue.lastIndex)
                                        if (target != from) onMove(from, target)
                                    }
                                    draggingIndex = null
                                    dragOffsetY = 0f
                                },
                                onDragCancel = {
                                    draggingIndex = null
                                    dragOffsetY = 0f
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragOffsetY += dragAmount.y
                                },
                            )
                        }
                        .testTag("queue_drag_$index"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = PrismIcons.DragHandle,
                        contentDescription = com.prism.music.tr(com.prism.music.R.string.d_player_drag_reorder),
                        tint = colors.fullPlayerMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
                CoverArt(
                    thumbnail = song.thumbnail,
                    seedKey = song.id,
                    shape = shapes.rounded(8.dp),
                    modifier = Modifier.size(40.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.fullPlayerOnBg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = song.artistText,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fullPlayerMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(shapes.pill)
                        .clickable { onRemoveAt(index) }
                        .testTag("queue_remove_$index"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = PrismIcons.Close,
                        contentDescription = com.prism.music.tr(com.prism.music.R.string.d_player_remove_from_queue),
                        tint = colors.fullPlayerMuted,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerIcon(
    icon: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(34.dp)
            .clip(PrismDesktopTheme.shapes.pill)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(20.dp))
    }
}
