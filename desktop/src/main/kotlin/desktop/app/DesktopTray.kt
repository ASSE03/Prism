package desktop.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Tray
import desktop.player.PlayerState
import desktop.ui.about.AboutStrings
import java.awt.SystemTray

/** Prism spectrum icon painter for the Windows system tray. */
private class PrismTrayIconPainter : Painter() {
    override val intrinsicSize = Size(32f, 32f)
    private val spectrum = listOf(
        Color(0xFFFF5F6D),
        Color(0xFFFFC371),
        Color(0xFF47E891),
        Color(0xFF3FA7FF),
        Color(0xFFA66BFF),
        Color(0xFFFF5F6D),
    )

    override fun DrawScope.onDraw() {
        drawRoundRect(
            brush = Brush.sweepGradient(spectrum),
            cornerRadius = CornerRadius(size.width * 0.25f, size.height * 0.25f),
        )
    }
}

@Composable
fun ApplicationScope.DesktopTray(
    state: PlayerState,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onOpenMain: () -> Unit,
    onToggleMiniPlayer: () -> Unit,
    onOpenAbout: () -> Unit,
    onQuit: () -> Unit,
) {
    if (!runCatching { SystemTray.isSupported() }.getOrDefault(false)) return
    val icon = remember { PrismTrayIconPainter() }
    val header = state.current?.let { "${it.title} · ${it.artistText}" } ?: "Prism"

    Tray(
        icon = icon,
        tooltip = header,
        onAction = onOpenMain,
        menu = {
            Item(header, enabled = false, onClick = {})
            Separator()
            Item(if (state.playing) "Pause" else "Play", onClick = onTogglePlay)
            Item("Next", onClick = onNext)
            Separator()
            Item("Open Prism", onClick = onOpenMain)
            Item("Mini player", onClick = onToggleMiniPlayer)
            Item(AboutStrings.ABOUT_PRISM, onClick = onOpenAbout)
            Separator()
            Item("Quit", onClick = onQuit)
        },
    )
}
