package desktop.app

import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.asItComes

/**
 * Where Prism for Windows comes differently from the phone (owner 2026-12-14, the recommendations taken as they were):
 * the Previous button shows on the player bar. On the phone a swipe on the mini player goes back, so it hides there; a
 * mouse has only the button. Everything else comes as on the phone (floating sidebar, controls fading over the lyrics,
 * the Ambient frost, "Download liked songs automatically" on).
 */
object DesktopDefaults {
    const val PREVIOUS = "mini_prev_button"

    /** How Prism comes on this computer: what Settings' changed dots compare with. */
    fun comes(s: AppSettings): AppSettings = s.asItComes().copy(miniPrevButton = true)

    /** The first run, before onboarded is stored (so Looks takes it as Prism's own, not a change of the listener's). */
    fun firstRun(settings: SettingsRepository) = settings.setMiniPrevButton(true)

    /** After look settings went back to how Prism comes ([keys], or every one when null): the desktop's own put back. */
    fun afterReset(settings: SettingsRepository, keys: Collection<String>? = null) {
        if (keys == null || PREVIOUS in keys) settings.setMiniPrevButton(true)
    }
}
