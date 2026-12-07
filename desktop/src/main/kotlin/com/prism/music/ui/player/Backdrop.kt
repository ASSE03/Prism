package com.prism.music.ui.player

// Desktop stand-in for the plain values of the phone's ui/player/Backdrop.kt (the rest of that file draws with
// Android). Settings.kt and Looks.kt read these; the values and formulas are the phone's, unchanged.

/** The lowest stored "Show background": below 0 the player's background darkens on to black (#309, 1.8.1). */
const val BACKDROP_SHOW_MIN = -0.25f

/** How much of the black veil a stored "Show background" [show] puts over the player's background (0 = none, 1 = solid). */
fun backdropBlackout(show: Float): Float = (show / BACKDROP_SHOW_MIN).coerceIn(0f, 1f)

/** Where on the slider (0..1) a stored "Show background" [show] sits. */
fun backdropShowOnSlider(show: Float): Float = ((show - BACKDROP_SHOW_MIN) / (1f - BACKDROP_SHOW_MIN)).coerceIn(0f, 1f)

/** The stored "Show background" for a place [at] (0..1) on the slider. */
fun backdropShowFromSlider(at: Float): Float = BACKDROP_SHOW_MIN + at.coerceIn(0f, 1f) * (1f - BACKDROP_SHOW_MIN)
