package desktop.ui.theme

import com.prism.music.data.looks.LookCode
import com.prism.music.data.prefs.SettingsRepository

/**
 * Looks on the desktop, through the phone's own code (data/looks/Looks.kt, shared): a Look code from the phone is read
 * and checked by [LookCode.decode] against what a Look may hold ([SettingsRepository.lookKinds]) and put in place by
 * [SettingsRepository.applyLook], exactly as the phone does, so the theme redraws at once. Values the desktop doesn't
 * draw yet (backgrounds, player layouts, Canvas…) are kept, so phone to desktop to phone loses nothing.
 *
 * Not yet: the Look's icon style (the phone keeps it outside the settings) and a Look's own photos and font files (a
 * code carries their names only; a Look file carries them). The Looks pages are a settings-page task.
 */
class DesktopLooks(private val settings: SettingsRepository) {
    sealed interface Result {
        /** The Look named [name] is in place. */
        data class Applied(val name: String) : Result
        /** No Look code in what was pasted, or one that couldn't be read. */
        data object NotALook : Result
    }

    suspend fun applyCode(text: String): Result {
        val look = LookCode.decode(text, settings.lookKinds) ?: return Result.NotALook
        settings.applyLook(look.values)
        return Result.Applied(look.name)
    }

    /** Every look setting back to how Prism comes (an empty Look: the phone's putLook). */
    suspend fun reset() {
        settings.applyLook(emptyMap())
    }
}
