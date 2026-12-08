package desktop.ui.mini

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import com.prism.music.R
import com.prism.music.tr
import desktop.player.PlayerState
import desktop.ui.components.CoverArt
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File

const val MINI_PLAYER_WIDTH_DP = 340
const val MINI_PLAYER_HEIGHT_DP = 120

/** Always-on-top mini player window matching mockup-mini-signin (top-right). */
@Composable
fun MiniPlayerWindow(
    state: PlayerState,
    liked: Boolean,
    positionFile: File,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onToggleLike: () -> Unit,
    onClose: () -> Unit,
) {
    val initialPos = remember(positionFile) {
        val saved = MiniPlayerPosition.load(positionFile)
        MiniPlayerPosition.resolve(saved, MINI_PLAYER_WIDTH_DP, MINI_PLAYER_HEIGHT_DP)
    }
    val windowState = rememberWindowState(
        size = DpSize(MINI_PLAYER_WIDTH_DP.dp, MINI_PLAYER_HEIGHT_DP.dp),
        position = WindowPosition(initialPos.first.dp, initialPos.second.dp),
    )

    LaunchedEffect(windowState, positionFile) {
        snapshotFlow { windowState.position }
            .distinctUntilChanged()
            .collect { pos ->
                if (pos is WindowPosition.Absolute) {
                    MiniPlayerPosition.save(positionFile, pos.x.value.toInt(), pos.y.value.toInt())
                }
            }
    }

    Window(
        onCloseRequest = onClose,
        state = windowState,
        title = tr(R.string.d_prism_mini_player),
        icon = desktop.app.AppIcon.painter,
        undecorated = true,
        transparent = true,
        resizable = false,
        alwaysOnTop = true,
    ) {
        desktop.ui.theme.PrismWindowLocals {
        WindowDraggableArea(Modifier.fillMaxSize()) {
            MiniPlayerContent(
                state = state,
                liked = liked,
                onPrevious = onPrevious,
                onTogglePlay = onTogglePlay,
                onNext = onNext,
                onToggleLike = onToggleLike,
                onClose = onClose,
            )
        }
        }
    }
}

@Composable
fun MiniPlayerContent(
    state: PlayerState,
    liked: Boolean,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onToggleLike: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val song = state.current

    Box(
        modifier = modifier
            .size(MINI_PLAYER_WIDTH_DP.dp, MINI_PLAYER_HEIGHT_DP.dp)
            .clip(shapes.miniPlayer)
            .background(Brush.linearGradient(listOf(colors.miniPlayerBgStart, colors.miniPlayerBgEnd)))
            .padding(14.dp)
            .testTag("mini_player_content"),
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverArt(
                thumbnail = song?.thumbnail,
                seedKey = song?.title ?: "prism-mini",
                shape = shapes.rounded(12.dp),
                modifier = Modifier.size(92.dp),
                contentDescription = song?.title ?: tr(R.string.d_cover),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song?.title ?: tr(R.string.widget_nothing),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.miniPlayerOnBg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = song?.artistText ?: "Prism",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.miniPlayerOnBg.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = tr(R.string.d_mini_lyric_placeholder),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.miniPlayerOnBg.copy(alpha = 0.9f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = PrismIcons.SkipPrevious,
                        contentDescription = tr(R.string.widget_previous),
                        tint = colors.miniPlayerOnBg,
                        modifier = Modifier.size(18.dp).clickable(onClick = onPrevious).testTag("mini_prev"),
                    )
                    Icon(
                        imageVector = if (state.playing) PrismIcons.Pause else PrismIcons.Play,
                        contentDescription = if (state.playing) tr(R.string.widget_pause) else tr(R.string.widget_play),
                        tint = colors.miniPlayerOnBg,
                        modifier = Modifier.size(18.dp).clickable(onClick = onTogglePlay).testTag("mini_play_pause"),
                    )
                    Icon(
                        imageVector = PrismIcons.SkipNext,
                        contentDescription = tr(R.string.widget_next),
                        tint = colors.miniPlayerOnBg,
                        modifier = Modifier.size(18.dp).clickable(onClick = onNext).testTag("mini_next"),
                    )
                    Icon(
                        imageVector = if (liked) PrismIcons.HeartFilled else PrismIcons.HeartOutline,
                        contentDescription = if (liked) tr(R.string.unlike) else tr(R.string.widget_like),
                        tint = if (liked) colors.likeActive else colors.miniPlayerOnBg,
                        modifier = Modifier.size(16.dp).clickable(onClick = onToggleLike).testTag("mini_like"),
                    )
                }
            }
        }

        Icon(
            imageVector = PrismIcons.Close,
            contentDescription = tr(R.string.d_close_mini_player),
            tint = colors.miniPlayerOnBg.copy(alpha = 0.65f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(16.dp)
                .clickable(onClick = onClose)
                .testTag("mini_close"),
        )
    }
}
