package desktop.ui.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import desktop.app.DesktopUpdate
import desktop.app.DesktopUpdateProgress
import desktop.ui.theme.PrismDesktopTheme

/** The words of the update line (English for now; they join the translated strings with the settings). */
object UpdateStrings {
    const val IS_OUT = "Prism %1\$s is out"
    const val UPDATE = "Update"
    const val WHATS_NEW = "What's new"
    const val NOT_NOW = "Not now"
    const val DOWNLOADING = "Downloading Prism %1\$s…"
    const val DOWNLOADING_PERCENT = "Downloading Prism %1\$s… %2\$d%%"
    const val INSTALLING = "Opening the installer. Prism closes so it can update."
}

/** "Prism 1.9.1 is out" across the top, with Update, What's new and Not now (plan-desktop.md §6). */
@Composable
fun UpdateBanner(
    update: DesktopUpdate,
    progress: DesktopUpdateProgress,
    onUpdate: () -> Unit,
    onWhatsNew: () -> Unit,
    onNotNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    Row(
        modifier.fillMaxWidth().background(colors.material.primaryContainer).padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("update_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val text = when (progress) {
            is DesktopUpdateProgress.Downloading -> progress.fraction?.let { UpdateStrings.DOWNLOADING_PERCENT.format(update.version, (it * 100).toInt()) }
                ?: UpdateStrings.DOWNLOADING.format(update.version)
            DesktopUpdateProgress.Installing -> UpdateStrings.INSTALLING
            is DesktopUpdateProgress.Failed -> progress.message
            DesktopUpdateProgress.Idle -> UpdateStrings.IS_OUT.format(update.version)
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.material.onPrimaryContainer, modifier = Modifier.weight(1f).testTag("update_text"))
        val busy = progress is DesktopUpdateProgress.Downloading || progress == DesktopUpdateProgress.Installing
        TextButton(onClick = onWhatsNew, modifier = Modifier.testTag("update_whats_new")) { Text(UpdateStrings.WHATS_NEW, color = colors.material.onPrimaryContainer) }
        if (!busy) {
            TextButton(onClick = onNotNow, modifier = Modifier.testTag("update_not_now")) { Text(UpdateStrings.NOT_NOW, color = colors.material.onPrimaryContainer) }
            Button(onClick = onUpdate, modifier = Modifier.testTag("update_install")) { Text(UpdateStrings.UPDATE) }
        }
    }
}
