package com.prism.music.ui.theme

import androidx.compose.ui.graphics.Color
import com.prism.music.R
import com.prism.music.tr

// Desktop stand-in for the plain names and values at the head of the phone's ui/theme/Backdrops.kt (the rest of that
// file draws the backgrounds with Android and is a later task): the screens, the backgrounds' names, kinds, groups and
// colors, and how a stored value is read. Copied as they are (lines 55-206 of that file, 1.8.9.5); the shared LookStore
// and the Theme & colors page read them. For the `:core-ui` move: this part of Backdrops.kt moves as is.

enum class BackdropScreen(val label: String) { HOME(tr(R.string.home)), SEARCH(tr(R.string.search)), LIBRARY(tr(R.string.library)), REPLAY(tr(R.string.replay_2)), SETTINGS(tr(R.string.settings)) }

/**
 * The player's own background (1.7.4), kept in the same map as the screens' (so Looks keep its photo too), but not a
 * screen: "Same on every screen" leaves it alone. Missing, the player's "A background" shows Home's.
 */
const val PLAYER_BACKDROP = "PLAYER"

/** The screens' backgrounds alone, without the player's. */
val Map<String, String>.screensOnly: Map<String, String> get() = filterKeys { it != PLAYER_BACKDROP }

/** How a ready-made background is drawn. */
enum class BackdropKind {
    /** Default, Now playing and Your photo: drawn specially. */
    SPECIAL,
    /** A base color with three slow-drifting light fields. */
    FIELDS,
    /** A quiet top-to-bottom blend of two colors. */
    BLEND,
    /** The theme's accent, softly, over the theme's background (follows the accent color). */
    TINT,
    /** Simple line patterns in the accent color over the theme's background. */
    DOTS, PAPER, PINSTRIPE, WAVES, RIPPLES, DIAMONDS, ZIGZAG, HALFTONE, CROSSES, SCALES, CONFETTI,
    /** Detailed illustrations in their own palettes ([Design]). */
    CONSTELLATION, CONTOURS, MOSAIC, BOKEH, SILK, HORIZON,
    /** The seasonal scenes (1.8.0, [SeasonalDesigns]): Thanksgiving's harvest and Christmas. */
    HARVEST, HOLIDAY,
}

/** Which row of the picker a background sits in. */
enum class BackdropGroup(val label: String) { YOURS(tr(R.string.yours)), COLOR(tr(R.string.color_2)), SIMPLE(tr(R.string.simple)), DESIGNS(tr(R.string.designs)) }

/**
 * Ready-made backgrounds. Each has a dark and a light version (base color first, then its light
 * fields), so the same pick looks at home in either theme: deep and glowing in dark mode, airy
 * pastels in light mode. Pattern designs take their ink from the theme's accent instead.
 * Names are stored in settings, so keep them stable.
 */
enum class Backdrop(
    val label: String,
    val kind: BackdropKind,
    val group: BackdropGroup,
    val dark: List<Long> = emptyList(),
    val light: List<Long> = emptyList(),
    /** Only offered in this season's month (a seasonal Look's own background); null for always. */
    val season: com.prism.music.data.looks.Season? = null,
) {
    /** Ambient: frost from what's playing (Aura × Spectrum's own look), or the plain page with frosted pages off. */
    DEFAULT(tr(R.string.ambient), BackdropKind.SPECIAL, BackdropGroup.YOURS),
    ARTWORK(tr(R.string.widget_now_playing), BackdropKind.SPECIAL, BackdropGroup.YOURS),
    PHOTO(tr(R.string.your_photo), BackdropKind.SPECIAL, BackdropGroup.YOURS),
    /** #413 (1.8.4): one color of your own, flat. Saved with the color ("COLOR|#RRGGBB"), as a photo is with its file. */
    COLOR(tr(R.string.solid_color), BackdropKind.SPECIAL, BackdropGroup.YOURS),

    /** The prism's split light as three slow fields: red, green and violet (1.7). */
    SPECTRUM(tr(R.string.spectrum), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF0B0910, 0xFFFF4D5E, 0xFF3DDC97, 0xFF7C5CFF), listOf(0xFFF8F5F9, 0xFFFF9AA6, 0xFF8FE5C0, 0xFFBBA9FF)),
    AURORA(tr(R.string.aurora), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF07122A, 0xFF2EE59D, 0xFF7C5CFF, 0xFF00C2FF), listOf(0xFFEEF6F5, 0xFF7FE6BE, 0xFFB3A3FF, 0xFF8ADDFF)),
    PRISM(tr(R.string.app_name), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF0E0E12, 0xFFFF7A9C, 0xFFFFD36B, 0xFF6BE3FF), listOf(0xFFFBF8F4, 0xFFFFA9BE, 0xFFFFDE94, 0xFF9AE8FF)),
    SUNSET(tr(R.string.sunset), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF2A0E1A, 0xFFFF6B3D, 0xFFFF3B7F, 0xFFFFC145), listOf(0xFFFFF4EE, 0xFFFFA57D, 0xFFFF8FB3, 0xFFFFD685)),
    OCEAN(tr(R.string.ocean), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF031827, 0xFF0077B6, 0xFF00B4D8, 0xFF48CAE4), listOf(0xFFEEF7FC, 0xFF6DBDEA, 0xFF7ADBEE, 0xFFAAE7F3)),
    FOREST(tr(R.string.forest), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF07150E, 0xFF2D6A4F, 0xFF52B788, 0xFFB7E4C7), listOf(0xFFF2F7F1, 0xFF8EC3A4, 0xFFA8D9B9, 0xFFDDF0DA)),
    NEON(tr(R.string.neon), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF0A0014, 0xFFFF00E5, 0xFF00F0FF, 0xFF7B2FFF), listOf(0xFFF8F3FF, 0xFFFF8CF2, 0xFF7FF3FF, 0xFFB394FF)),
    ROSE(tr(R.string.ros), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF1C0B12, 0xFFF4A3B4, 0xFFE76F8A, 0xFFFFD6A5), listOf(0xFFFFF5F6, 0xFFF8BECB, 0xFFF0A3B6, 0xFFFFE1C0)),
    MIDNIGHT(tr(R.string.midnight), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF04040A, 0xFF1B1F3B, 0xFF3A2E6E, 0xFF0F3460), listOf(0xFFEFF1F8, 0xFFB4BDE6, 0xFFC2B5EC, 0xFFA8C2E0)),
    EMBER(tr(R.string.ember), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF140604, 0xFFB5361B, 0xFFFF7B00, 0xFF5A0F0F), listOf(0xFFFFF5EF, 0xFFEE9A80, 0xFFFFBC7A, 0xFFE3A0A0)),
    GRAPHITE(tr(R.string.graphite), BackdropKind.FIELDS, BackdropGroup.COLOR,
        listOf(0xFF111113, 0xFF2C2C31, 0xFF44444C, 0xFF1C1C20), listOf(0xFFF5F5F7, 0xFFDDDDE3, 0xFFD2D2D9, 0xFFE8E8EC)),

    TINT(tr(R.string.soft_tint), BackdropKind.TINT, BackdropGroup.SIMPLE),
    DUSK(tr(R.string.dusk), BackdropKind.BLEND, BackdropGroup.SIMPLE,
        listOf(0xFF221338, 0xFF0B1B2E), listOf(0xFFFCE8F1, 0xFFE2ECFF)),
    SAND(tr(R.string.sand), BackdropKind.BLEND, BackdropGroup.SIMPLE,
        listOf(0xFF221D18, 0xFF141210), listOf(0xFFF7F0E6, 0xFFEDE3D3)),
    MIST(tr(R.string.mist), BackdropKind.BLEND, BackdropGroup.SIMPLE,
        listOf(0xFF0F1E22, 0xFF0D1218), listOf(0xFFEAF5F3, 0xFFE6ECF4)),
    DOTS(tr(R.string.dots), BackdropKind.DOTS, BackdropGroup.SIMPLE),
    PAPER(tr(R.string.paper), BackdropKind.PAPER, BackdropGroup.SIMPLE),
    PINSTRIPE(tr(R.string.pinstripe), BackdropKind.PINSTRIPE, BackdropGroup.SIMPLE),
    WAVES(tr(R.string.waves), BackdropKind.WAVES, BackdropGroup.SIMPLE),
    RIPPLES(tr(R.string.ripples), BackdropKind.RIPPLES, BackdropGroup.SIMPLE),
    DIAMONDS(tr(R.string.diamonds), BackdropKind.DIAMONDS, BackdropGroup.SIMPLE),
    ZIGZAG(tr(R.string.zigzag), BackdropKind.ZIGZAG, BackdropGroup.SIMPLE),
    HALFTONE(tr(R.string.halftone), BackdropKind.HALFTONE, BackdropGroup.SIMPLE),
    CROSSES(tr(R.string.crosses), BackdropKind.CROSSES, BackdropGroup.SIMPLE),
    SCALES(tr(R.string.scales), BackdropKind.SCALES, BackdropGroup.SIMPLE),
    CONFETTI(tr(R.string.confetti), BackdropKind.CONFETTI, BackdropGroup.SIMPLE),

    CONSTELLATION(tr(R.string.constellation), BackdropKind.CONSTELLATION, BackdropGroup.DESIGNS,
        listOf(0xFF070B1A, 0xFFA9C6FF, 0xFF6B4CFF, 0xFF00C2D1), listOf(0xFFF3F5FC, 0xFF3D4F8A, 0xFFB8A8FF, 0xFF8EE3EA)),
    CONTOURS(tr(R.string.contours), BackdropKind.CONTOURS, BackdropGroup.DESIGNS,
        listOf(0xFF0B1414, 0xFF3FD0A0, 0xFF3F8FB0, 0xFFE0B354), listOf(0xFFF4F8F3, 0xFF2E8B6E, 0xFF4F8FA8, 0xFFD9A441)),
    MOSAIC(tr(R.string.mosaic), BackdropKind.MOSAIC, BackdropGroup.DESIGNS,
        listOf(0xFF120F1E, 0xFF5B3FD9, 0xFFE0457B, 0xFF1FA2C9), listOf(0xFFFAF7F2, 0xFFC4B5FF, 0xFFFFB3C7, 0xFFA8E0F0)),
    BOKEH(tr(R.string.bokeh), BackdropKind.BOKEH, BackdropGroup.DESIGNS,
        listOf(0xFF0E0A14, 0xFFFFB347, 0xFFFF5E8A, 0xFF7A6BFF), listOf(0xFFFFF8F1, 0xFFFFB866, 0xFFFF8FB0, 0xFF9C90FF)),
    SILK(tr(R.string.silk), BackdropKind.SILK, BackdropGroup.DESIGNS,
        listOf(0xFF0A0E18, 0xFF9C84FF, 0xFF27C4E8, 0xFFFF6B9D), listOf(0xFFF6F4FB, 0xFF7C5CFF, 0xFF1AA6CC, 0xFFE8558A)),
    HORIZON(tr(R.string.horizon), BackdropKind.HORIZON, BackdropGroup.DESIGNS,
        listOf(0xFF0D0420, 0xFFFFB03D, 0xFFFF2E88, 0xFFB08CFF), listOf(0xFFFFF3EA, 0xFFFFB27A, 0xFFFF86B8, 0xFF9B7BFF)),
    // Seasonal (1.8.0): base, then the glows' colors; the scenes keep their own inks ([SeasonalDesigns]).
    HARVEST(tr(R.string.harvest), BackdropKind.HARVEST, BackdropGroup.DESIGNS,
        listOf(0xFF1A0F09, 0xFFE8892B, 0xFFB8432A, 0xFFE0B04A), listOf(0xFFFBF3E7, 0xFFF0A65A, 0xFFE07F62, 0xFFEBC77A),
        season = com.prism.music.data.looks.Season.HARVEST),
    HOLIDAY(tr(R.string.holiday), BackdropKind.HOLIDAY, BackdropGroup.DESIGNS,
        listOf(0xFF08150F, 0xFFD7263D, 0xFF2E8B57, 0xFFF2C14E), listOf(0xFFF5F8F6, 0xFFE8707C, 0xFF6DB88C, 0xFFEBC66C),
        season = com.prism.music.data.looks.Season.HOLIDAY),
    ;

    fun colors(dark: Boolean): List<Long> = if (dark) this.dark else light

    /** Whether the pickers offer it on [date]: always, or a seasonal one in its month. */
    fun offeredOn(date: java.time.LocalDate): Boolean = season?.contains(date) ?: true

    companion object {
        /**
         * Stored as "NAME", "PHOTO|/path/to/image" or "COLOR|#RRGGBB"; the second part is the photo's file or the color
         * ("#RRGGBB", read with [solidColor]). A color not written exactly so is the default.
         */
        fun parse(v: String?): Pair<Backdrop, String?> {
            if (v.isNullOrBlank()) return DEFAULT to null
            val name = v.substringBefore('|')
            if (name == COLOR.name) {
                val argb = com.prism.music.data.looks.Backgrounds.colorOf(v) ?: return DEFAULT to null
                return COLOR to colorValue(argb).substringAfter('|')
            }
            val path = v.substringAfter('|', "").ifBlank { null }
            // #378: a word this isn't, with a file after it, is a photo saved under a translated name ("FOTO|…").
            val style = entries.firstOrNull { it.name == name } ?: if (path?.startsWith("/") == true) PHOTO else DEFAULT
            return style to path
        }

        /** What's saved for a photo of your own. The word is a key, not text: it's the same in every language (#378). */
        fun photoValue(path: String) = "${PHOTO.name}|$path"

        /** What's saved for a solid color (#413): "COLOR|#RRGGBB". */
        fun colorValue(argb: Int): String = com.prism.music.data.looks.Backgrounds.colorValue(argb)

        /** The color in [parse]'s second part ("#RRGGBB"), or null when that isn't one. */
        fun solidColor(detail: String?): Color? =
            detail?.let { com.prism.music.data.looks.Backgrounds.colorOf("${COLOR.name}|$it") }?.let { Color(it) }
    }
}
