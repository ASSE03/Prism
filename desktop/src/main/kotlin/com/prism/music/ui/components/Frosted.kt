package com.prism.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalIsDark

// Desktop stand-in for the pieces of the phone's ui/components/Frosted.kt that the shared glass (Glass.kt) and the settings kit
// (SettingsGroup.kt, SettingsKit.kt: [pane]) read.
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

/**
 * A card's fill (the phone's Frosted.kt `pane`, unchanged): on frosted pages a see-through pane with a lit top edge,
 * else a soft card in the theme's container color with the same edge.
 */
@Composable
fun Modifier.pane(shape: Shape, fallback: Color = Color.Unspecified): Modifier {
    if (LocalFrosted.current) {
        val dark = LocalIsDark.current
        if (LocalAppSettings.current.glassEverywhere) return clip(shape)
            .background(frostFill())
            .background(Brush.verticalGradient(0f to Color.White.copy(alpha = if (dark) 0.09f else 0.30f), 0.55f to Color.Transparent))
            .border(1.dp, glassEdge(), shape)
        return clip(shape).background(frostFill())
            .border(0.7.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = if (dark) 0.16f else 0.7f), Color.White.copy(alpha = 0.02f))), shape)
    }
    val scheme = MaterialTheme.colorScheme
    return clip(shape).background(if (fallback != Color.Unspecified) fallback else scheme.surfaceContainerHigh)
        .border(1.dp, glassEdge(), shape)
}
