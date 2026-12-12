package desktop.ui.settings.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.PickCardsRow
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame

private fun sharedLinkLabel(youtube: Boolean): String = if (youtube) tr(R.string.youtube) else tr(R.string.youtube_music_2)

/**
 * Settings → Accounts & sharing: the YouTube Music account (opens the sign-in page), Bring your history (Spotify's data
 * download and Google Takeout) and Links you share. Prism's own account, Last.fm, Spotify and Discord wait for those on
 * the desktop.
 */
object AccountsSharingPage : PageSpec {
    override val keys = listOf("share_youtube_links")

    override fun value(s: AppSettings): String = sharedLinkLabel(s.shareYoutubeLinks)

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val a = ctx.actions
        // Bring your history, in this page's place (the phone's own screen, opened from its row here).
        var bringing by remember { mutableStateOf(false) }
        val imports = a.imports
        if (bringing && imports != null) {
            BringHistoryPage(imports, onBack = { bringing = false })
            return
        }
        SettingsPageFrame(SettingsPage.ACCOUNTS_SHARING, ctx, keys) {
            Group(tr(R.string.accounts)) {
                LinkRow(
                    tr(R.string.youtube_music_2),
                    value = if (a.signedIn) a.accountName?.takeIf { it.isNotBlank() }?.let { tr(R.string.cn_signed_in_as, it) } ?: tr(R.string.signed_in_2)
                    else tr(R.string.tv_not_signed_in),
                    info = if (a.signedIn) tr(R.string.cn_youtube_account_info) else tr(R.string.optional_your_library_history_and_recommendation),
                ) { a.openSignIn() }
                if (imports != null) LinkRow(
                    tr(R.string.imp_title), Modifier.testTag(BringHistoryTags.OPEN), value = tr(R.string.d_imp_row_detail), info = tr(R.string.d_imp_group_info),
                ) { bringing = true }
            }
            Group(tr(R.string.sharing_and_links)) {
                PickCardsRow(
                    tr(R.string.links_you_share), listOf(false, true), s.shareYoutubeLinks, { sharedLinkLabel(it) },
                    info = tr(R.string.albums_have_no_page_on_youtube), changed = s.shareYoutubeLinks != ctx.d.shareYoutubeLinks, exampleScale = 1f,
                    onPick = { ctx.prefs.setShareYoutubeLinks(it) },
                ) { youtube ->
                    Column {
                        Text(
                            if (youtube) tr(R.string.youtu_be_fj9ruzimczq) else tr(R.string.music_youtube_com_watch_v_fj9ruzimczq),
                            Modifier.fillMaxWidth().padding(vertical = 10.dp), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        )
                        Text(
                            if (youtube) tr(R.string.opens_in_youtube) else tr(R.string.opens_in_youtube_music),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
