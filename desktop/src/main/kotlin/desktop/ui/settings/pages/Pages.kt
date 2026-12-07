package desktop.ui.settings.pages

import androidx.compose.runtime.Composable
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame

/** Each page of Settings, by its place in the map. */
fun pageSpec(page: SettingsPage): PageSpec = when (page) {
    SettingsPage.LOOKS -> Todo(page)
    SettingsPage.THEME_COLORS -> ThemeColorsPage
    SettingsPage.TEXT_ICONS -> Todo(page)
    SettingsPage.PLAYER -> Todo(page)
    SettingsPage.LYRICS_SING -> Todo(page)
    SettingsPage.HOME_LIBRARY -> Todo(page)
    SettingsPage.SIDEBAR_PLAYER_BAR -> Todo(page)
    SettingsPage.PLAYBACK -> Todo(page)
    SettingsPage.SOUND_QUALITY -> Todo(page)
    SettingsPage.KEYS_MOUSE -> Todo(page)
    SettingsPage.DOWNLOADS_DATA -> Todo(page)
    SettingsPage.RECOMMENDATIONS_HISTORY -> Todo(page)
    SettingsPage.CAR, SettingsPage.SPEAKERS_TVS_BROWSER -> Todo(page)
    SettingsPage.ACCOUNTS_SHARING -> Todo(page)
    SettingsPage.LANGUAGE_REGION -> Todo(page)
    SettingsPage.BACKUP_ABOUT -> Todo(page)
}

private class Todo(val page: SettingsPage) : PageSpec {
    override val keys: List<String> = emptyList()
    @Composable override fun Content(ctx: PageContext) = SettingsPageFrame(page, ctx, keys) {}
}
