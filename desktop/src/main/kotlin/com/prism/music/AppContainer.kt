package com.prism.music

import com.prism.music.data.prefs.SettingsRepository

/**
 * Desktop stand-in for the phone's AppContainer, as far as the shared theme reaches for it (ui/theme/Theme.kt's
 * LocalContainer). The desktop wires its parts in desktop.app.Main; screens take what they need directly.
 */
class AppContainer(val settings: SettingsRepository)
