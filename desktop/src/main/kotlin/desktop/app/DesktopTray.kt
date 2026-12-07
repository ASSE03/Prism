package desktop.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Tray
import desktop.player.PlayerState
import desktop.ui.about.AboutStrings
import java.awt.SystemTray

@Composable
fun ApplicationScope.DesktopTray(
    state: PlayerState,
    liked: Boolean = false,
    signedIn: Boolean = false,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onToggleLike: () -> Unit = {},
    onOpenMain: () -> Unit,
    onToggleMiniPlayer: () -> Unit,
    onOpenAbout: () -> Unit,
    onQuit: () -> Unit,
) {
    if (!runCatching { SystemTray.isSupported() }.getOrDefault(false)) return
    val icon = AppIcon.painter
    val header = state.current?.let { "${it.title} · ${it.artistText}" } ?: "Prism"
    val hasTrack = state.current != null
    val likeLabel = when {
        !signedIn -> "Sign in to like"
        liked -> "Unlike"
        else -> "Like"
    }

    Tray(
        icon = icon,
        tooltip = header,
        onAction = onOpenMain,
        menu = {
            Item(header, enabled = false, onClick = {})
            Separator()
            Item(if (state.playing) "Pause" else "Play", onClick = onTogglePlay)
            Item("Next", onClick = onNext)
            Item(likeLabel, enabled = hasTrack, onClick = onToggleLike)
            Separator()
            Item("Open Prism", onClick = onOpenMain)
            Item("Mini player", onClick = onToggleMiniPlayer)
            Item(AboutStrings.ABOUT_PRISM, onClick = onOpenAbout)
            Separator()
            Item("Quit", onClick = onQuit)
        },
    )
}
