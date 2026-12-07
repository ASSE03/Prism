package desktop.data

import android.content.Context
import androidx.datastore.preferences.DesktopDataStores
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * Prism's settings on this computer: the phone's own model (Settings.kt: AppSettings, its groups, the key names,
 * SettingsRepository), in the phone's DataStore file (`datastore/prism_settings.preferences_pb` in the data folder).
 * So a Look or a backup's settings move between the phone and the computer as they are, and values the desktop doesn't
 * use yet are kept. The YouTube sign-in is not in that file: it stays sealed in `sign-in.bin` (desktop.signin.SignInStore)
 * and is held in memory only.
 */
object DesktopSettings {
    /** The store's name, the phone's (Settings.kt: `preferencesDataStore("prism_settings")`). */
    const val STORE = "prism_settings"

    /** The settings in [dataDir] (the data folder, [DesktopPaths]). Writes run in [scope], one at a time. */
    fun open(
        dataDir: File = DesktopPaths.dataDir,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    ): SettingsRepository = SettingsRepository(Context(dataDir), scope)

    /** The settings' file in [dataDir]. */
    fun file(dataDir: File = DesktopPaths.dataDir): File = DesktopDataStores.fileOf(dataDir, STORE)
}
