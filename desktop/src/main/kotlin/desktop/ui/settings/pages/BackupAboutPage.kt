package desktop.ui.settings.pages

import androidx.compose.runtime.Composable
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SwitchRow
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame

private const val KOFI_URL = "https://ko-fi.com/yigder"
private const val SOURCE_URL = "https://github.com/Yigder/Prism"

/** Opens [url] in the browser (only on a click). */
private fun openInBrowser(url: String) {
    runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) }
}

/**
 * Settings → Backup & about: About (Support Prism, I've supported Prism, source code, About Prism with its licenses)
 * and Diagnostics. Back up and restore, updates and the Guide are on the desktop's own pages (the account page brings
 * a phone backup; updates show across the top).
 */
object BackupAboutPage : PageSpec {
    override val keys = listOf("supported", "audio_diagnostics")

    override fun value(s: AppSettings): String = tr(R.string.gpl_3_0_or_later)

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val d = ctx.d
        SettingsPageFrame(SettingsPage.BACKUP_ABOUT, ctx, keys) {
            Group(tr(R.string.about_3), info = tr(R.string.d_override_about_data_info)) {
                LinkRow(tr(R.string.support_prism), value = "Ko-fi", info = tr(R.string.d_override_support_prism_info), external = true) { openInBrowser(KOFI_URL) }
                SwitchRow(
                    tr(R.string.i_ve_supported_prism), s.behavior.supported, info = tr(R.string.i_ve_supported_prism_info),
                    changed = s.behavior.supported != d.behavior.supported,
                ) { ctx.prefs.setSupported(it) }
                LinkRow(tr(R.string.source_code), value = tr(R.string.open_on_github), external = true) { openInBrowser(SOURCE_URL) }
                LinkRow(tr(R.string.open_source_licenses), value = tr(R.string.gpl_3_0_or_later)) { ctx.actions.openAbout() }
            }
            Group(tr(R.string.diagnostics)) {
                SwitchRow(
                    tr(R.string.playback_diagnostics), s.audioDiagnostics, info = tr(R.string.d_override_keeps_audio_log),
                    changed = s.audioDiagnostics != d.audioDiagnostics,
                ) { ctx.prefs.setAudioDiagnostics(it) }
            }
        }
    }
}
