package com.prism.music.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalIsDark

// Desktop stand-in for the two pieces of the phone's ui/components/Frosted.kt that the shared glass reads (Glass.kt).
// The values and formula are the phone's, unchanged; the rest of that file (the frost from the cover) is a later task.

/** Whether the page under this is frosted (the phone's frosted pages); the desktop's pages aren't yet. */
val LocalFrosted = compositionLocalOf { false }

/** A frosted panel's fill: the phone's own (Frosted.kt `frostFill`). */
@Composable
fun frostFill(strength: Float = 1f): Color {
    val s = LocalAppSettings.current
    val sliderHere = s.glassEverywhere && (s.liquidGlass || s.frostedGlass) && android.os.Build.VERSION.SDK_INT >= 31
    val k = strength * (if (sliderHere) s.view.glass.frost else 1f)
    return if (LocalIsDark.current) Color.White.copy(alpha = 0.10f * k) else Color.White.copy(alpha = 0.55f * k)
}
