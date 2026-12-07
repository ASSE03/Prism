package desktop.ui.settings.pages

import androidx.compose.runtime.Composable
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.Preload
import com.prism.music.tr
import com.prism.music.ui.screens.settings.ChoiceRow
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame

/**
 * Settings → Downloads & data, its one row for a computer: Load ahead. Downloads, Smart downloads and files on this
 * computer wait for downloads on the desktop (D); mobile data and Data saver have no meaning here (C).
 */
object DownloadsDataPage : PageSpec {
    override val keys = listOf("preload")

    override fun value(s: AppSettings): String = s.preload.label

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        SettingsPageFrame(SettingsPage.DOWNLOADS_DATA, ctx, keys) {
            Group(null) {
                ChoiceRow(
                    tr(R.string.load_ahead), Preload.entries, s.preload, { it.label },
                    info = if (s.preload == Preload.START) tr(R.string.now_the_next_song_s_start) else tr(R.string.now_whole_songs_so_they_play),
                    changed = s.preload != ctx.d.preload,
                ) { ctx.prefs.setPreload(it) }
            }
        }
    }
}
