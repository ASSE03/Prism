package desktop.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.ui.theme.PrismIcons

/**
 * Words the phone has no string for: a desktop version of a phone setting (the sidebar for the tab bar, keys and mouse
 * for gestures) or something only a window has. English for now; they join the translations with the next batch.
 */
object DesktopWords {
    const val SIDEBAR_PLAYER_BAR = "Sidebar & player bar"
    const val KEYS_MOUSE = "Keys & mouse"
    const val SIDEBAR = "Sidebar"
    const val PLAYER_BAR = "Player bar"
    const val SIDEBAR_STYLE = "Sidebar style"
    const val SIDEBAR_LABELS = "Sidebar labels"
    const val SIDEBAR_ITEMS = "Sidebar items"
    const val SIDEBAR_SIZE = "Sidebar size"
    const val SIDEBAR_FILL = "Sidebar fill"
    const val SIDEBAR_TINT = "Sidebar in accent color"
    const val SIDEBAR_ICON_COLOR = "Sidebar icon color"
    const val SIDEBAR_MARK_HIDDEN = "Hide the mark beside the open page"
    const val JOINED = "Sidebar and player bar as one"
    const val PLAYER_BAR_STYLE = "Player bar style"
    const val PLAYER_BAR_BUTTONS = "Player bar buttons"
    const val PLAYER_BAR_PROGRESS = "Player bar progress"
    const val PLAYER_BAR_COVER = "Larger cover in the player bar"
    const val COVER_CLICK = "Click on the cover"
    const val COVER_DOUBLE_CLICK = "Double-click on the cover"
    const val COVER_RIGHT_CLICK = "Right-click on the cover"
    const val SCROLL_ON_COVER = "Scroll on the cover"
    const val SIDE_SCROLL_LEFT = "Scroll left on the cover"
    const val SIDE_SCROLL_RIGHT = "Scroll right on the cover"
    const val BAR_SCROLL_LEFT = "Scroll left on the player bar"
    const val BAR_SCROLL_RIGHT = "Scroll right on the player bar"
    const val BAR_SCROLL_UP = "Scroll up on the player bar"
    const val BAR_SCROLL_DOWN = "Scroll down on the player bar"
    const val HOLD_ARROW = "Holding an arrow key seeks"
    const val ARROW_STEP = "Shift + arrow keys seek"
    const val MEDIA_BUTTONS = "Tray and mini player buttons"
    const val HOVER_ADD = "Add to queue button on hover"
    const val WHOLE_PLAYER = "Cover's mouse actions over the whole player"
    const val COVER_BESIDE_LYRICS = "Click the small cover beside the lyrics to play or pause"
    const val CLOSE_BUTTON = "Closing the window stops the music"
    const val CLOSE_BUTTON_INFO = "Off: Prism keeps playing in the tray when the window is closed."
    const val PAUSE_ON_MUTE = "Pause when Windows is muted"
    const val WINDOWS_NOTIFICATION = "Windows notifications for new releases"
    const val FULL_WINDOW = "Full window"
    const val FULL_WINDOW_VIEW = "Full window view"
    const val KEEP_SCREEN_ON = "Keep the screen awake in full window"
    const val LYRICS_WINDOW = "Lyrics in a window on top"
    const val PERFORMANCE_PAUSES = "Performance mode pauses"
    const val SETTINGS_SEARCH_EMPTY = "Type to search every setting"
    const val NOT_ON_A_COMPUTER = "Not on a computer"
    const val RESET_PAGE_CONFIRM = "Reset"
    const val LOOK_COPIED = "Look code copied"
    const val COPY_LOOK_CODE = "Copy the Look code"
    const val ITEM_NAMES = "Names in the sidebar"
    const val PLAYER_BAR_PROGRESS_COLOR = "Player bar progress color"
    const val EVERY_TAB = "Every tab"
    const val ALWAYS_ON_TOP_LYRICS_INFO = "A small window with the line being sung, kept over your other windows."
    const val HUE = "Hue"
    const val LIGHTNESS = "Lightness"
}

/** The Settings root's groups, top to bottom: the phone's five (SettingsMap.kt's SettingsRootGroup). */
enum class SettingsRootGroup {
    MAKE_IT_YOURS, LISTENING, YOUR_MUSIC, CONNECTIONS, APP;

    val title: String get() = when (this) {
        MAKE_IT_YOURS -> tr(R.string.make_it_yours)
        LISTENING -> tr(R.string.root_listening)
        YOUR_MUSIC -> tr(R.string.your_music)
        CONNECTIONS -> tr(R.string.connections)
        APP -> tr(R.string.root_app)
    }
}

/**
 * The phone's 17 settings pages (SettingsMap.kt's SettingsPageId), in its order, with its keys, names and marks. Two
 * become their desktop version ([SIDEBAR_PLAYER_BAR], [KEYS_MOUSE]); two have nothing that means something on a
 * computer yet and aren't [shown] (Car: Android Auto; Speakers, TVs & browser: waits for Connect on the desktop).
 */
enum class SettingsPage(val key: String, val group: SettingsRootGroup, val shown: Boolean = true) {
    LOOKS("looks", SettingsRootGroup.MAKE_IT_YOURS),
    THEME_COLORS("theme_colors", SettingsRootGroup.MAKE_IT_YOURS),
    TEXT_ICONS("text_icons", SettingsRootGroup.MAKE_IT_YOURS),
    PLAYER("player", SettingsRootGroup.MAKE_IT_YOURS),
    LYRICS_SING("lyrics_sing", SettingsRootGroup.MAKE_IT_YOURS),
    HOME_LIBRARY("home_library", SettingsRootGroup.MAKE_IT_YOURS),
    SIDEBAR_PLAYER_BAR("tabs_mini_player", SettingsRootGroup.MAKE_IT_YOURS),
    PLAYBACK("playback", SettingsRootGroup.LISTENING),
    SOUND_QUALITY("sound_quality", SettingsRootGroup.LISTENING),
    KEYS_MOUSE("gestures_buttons", SettingsRootGroup.LISTENING),
    DOWNLOADS_DATA("downloads_data", SettingsRootGroup.YOUR_MUSIC),
    RECOMMENDATIONS_HISTORY("recommendations_history", SettingsRootGroup.YOUR_MUSIC),
    CAR("car", SettingsRootGroup.CONNECTIONS, shown = false),
    SPEAKERS_TVS_BROWSER("speakers_tvs_browser", SettingsRootGroup.CONNECTIONS, shown = false),
    ACCOUNTS_SHARING("accounts_sharing", SettingsRootGroup.CONNECTIONS),
    LANGUAGE_REGION("language_region", SettingsRootGroup.APP),
    BACKUP_ABOUT("backup_about", SettingsRootGroup.APP);

    /** The page's name: the phone's, or its desktop version's. */
    val title: String get() = when (this) {
        LOOKS -> tr(R.string.looks)
        THEME_COLORS -> tr(R.string.root_theme_colors)
        TEXT_ICONS -> tr(R.string.root_text_icons)
        PLAYER -> tr(R.string.player)
        LYRICS_SING -> tr(R.string.lyrics_sing)
        HOME_LIBRARY -> tr(R.string.home_library)
        SIDEBAR_PLAYER_BAR -> DesktopWords.SIDEBAR_PLAYER_BAR
        PLAYBACK -> tr(R.string.playback)
        SOUND_QUALITY -> tr(R.string.root_sound_quality)
        KEYS_MOUSE -> DesktopWords.KEYS_MOUSE
        DOWNLOADS_DATA -> tr(R.string.root_downloads_data)
        RECOMMENDATIONS_HISTORY -> tr(R.string.root_recommendations_history)
        CAR -> tr(R.string.root_car)
        SPEAKERS_TVS_BROWSER -> tr(R.string.speakers_tvs_browser)
        ACCOUNTS_SHARING -> tr(R.string.root_accounts_sharing)
        LANGUAGE_REGION -> tr(R.string.language_and_region)
        BACKUP_ABOUT -> tr(R.string.backup_about)
    }

    /** The page's mark on the root: the phone's drawing. */
    val icon: ImageVector get() = when (this) {
        LOOKS -> PrismIcons.Looks
        THEME_COLORS -> PrismIcons.Palette
        TEXT_ICONS -> PrismIcons.Signature
        PLAYER -> PrismIcons.PlayCircle
        LYRICS_SING -> PrismIcons.Lyrics
        HOME_LIBRARY -> PrismIcons.Home
        SIDEBAR_PLAYER_BAR -> PrismIcons.Customize
        PLAYBACK -> PrismIcons.PlaylistPlay
        SOUND_QUALITY -> PrismIcons.Equalizer
        KEYS_MOUSE -> PrismIcons.Touch
        DOWNLOADS_DATA -> PrismIcons.DownloadCircle
        RECOMMENDATIONS_HISTORY -> PrismIcons.History
        CAR -> PrismIcons.Car
        SPEAKERS_TVS_BROWSER -> PrismIcons.Cast
        ACCOUNTS_SHARING -> PrismIcons.Groups
        LANGUAGE_REGION -> PrismIcons.Globe
        BACKUP_ABOUT -> PrismIcons.Info
    }

    companion object {
        /** The pages shown on this computer, in the root's order. */
        val onDesktop: List<SettingsPage> get() = entries.filter { it.shown }

        fun of(key: String?): SettingsPage? = entries.firstOrNull { it.key == key }
    }
}

/** What a page is, for the screen: its keys (for Reset this page and the reach test), its root line, its content. */
interface PageSpec {
    /** Every stored key this page's rows write (Reset this page puts them back). */
    val keys: List<String>

    /** The page's line on the root: its state in a few words. */
    fun value(s: AppSettings): String = ""

    @Composable
    fun Content(ctx: PageContext)
}
