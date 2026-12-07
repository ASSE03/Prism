package com.prism.music.ui.theme

import com.prism.music.R
import com.prism.music.tr

// Desktop stand-in for the icon style names in the phone's ui/theme/PrismIcons.kt (the icons themselves are drawn by
// the desktop). A Look carries them by name (Looks.kt checks them); the entries, order and labels are the phone's.

/** Which icon set Prism draws with. */
enum class IconPack(val label: String, val detail: String) {
    PRISM(tr(R.string.prism_s_own), tr(R.string.prism_s_own_icons)),
    CUPERTINO(tr(R.string.cupertino), tr(R.string.in_the_style_of_apple_s)),
    FACET(tr(R.string.facet), tr(R.string.straight_lines_and_sharp_corners_every)),
    DOTS(tr(R.string.dots), tr(R.string.drawn_in_dots_like_a_dot)),
    CLASSIC(tr(R.string.classic), tr(R.string.prism_1_6_s_icons_a)),
}

/** How Prism's icons are filled (1.7.7): lines, a light second tone inside, or solid. */
enum class IconFill(val label: String, val detail: String) {
    OUTLINE(tr(R.string.outline), tr(R.string.lines_filled_in_when_picked)),
    DUOTONE(tr(R.string.duotone), tr(R.string.lines_with_a_light_tone_inside)),
    FILLED(tr(R.string.filled), tr(R.string.solid_shapes)),
}
