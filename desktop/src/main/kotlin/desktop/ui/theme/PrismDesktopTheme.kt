package desktop.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * Single source of truth for Prism Desktop's colors, typography, shapes, and spacing.
 * Screens read tokens via [PrismDesktopTheme.colors], [PrismDesktopTheme.shapes],
 * [PrismDesktopTheme.spacing], and [MaterialTheme.typography] — never hard-coding visual constants.
 */
@Immutable
data class PrismDesktopColors(
    val material: ColorScheme,
    val windowGradientStart: Color,
    val windowGradientMid: Color,
    val windowGradientEnd: Color,
    val titleBarText: Color,
    val sidebarBorder: Color,
    val searchFieldBg: Color,
    val searchPlaceholder: Color,
    val keycapBorder: Color,
    val keycapText: Color,
    val navActiveBg: Color,
    val navText: Color,
    val navActiveText: Color,
    val sectionEyebrow: Color,
    val tileSurface: Color,
    val playerBarBg: Color,
    val playerBarBorder: Color,
    val playButtonBg: Color,
    val playButtonIcon: Color,
    val trackUnfilled: Color,
    val volumeFilled: Color,
    val chipBorder: Color,
    val chipActiveBg: Color,
    val chipActiveText: Color,
    val likeActive: Color,
    val hintPillBg: Color,
    val hintPillText: Color,
    val spectrum: List<Color>,
    val replayCardGradient: List<Color>,
    val fullPlayerBg: Color,
    val fullPlayerGlowWarm: Color,
    val fullPlayerGlowCool: Color,
    val fullPlayerOnBg: Color,
    val fullPlayerMuted: Color,
    val fullPlayerSubtle: Color,
    val fullPlayerPanelBg: Color,
    val fullPlayerPanelBorder: Color,
    val fullPlayerActiveRow: Color,
    val fullPlayerButtonBg: Color,
    val fullPlayerButtonIcon: Color,
    val miniPlayerBgStart: Color,
    val miniPlayerBgEnd: Color,
    val miniPlayerOnBg: Color,
    val placeholderSwatches: List<List<Color>>,
)

@Immutable
data class PrismDesktopShapes(
    val cornerScale: Float = 1f,
) {
    fun r(base: Dp): Dp = base * cornerScale
    fun rounded(base: Dp): RoundedCornerShape = RoundedCornerShape(r(base))

    val window: Shape get() = rounded(12.dp)
    val tile: RoundedCornerShape get() = rounded(16.dp)
    val card: RoundedCornerShape get() = rounded(22.dp)
    val art: RoundedCornerShape get() = rounded(14.dp)
    val smallArt: RoundedCornerShape get() = rounded(10.dp)
    val playlistArt: RoundedCornerShape get() = rounded(7.dp)
    val navItem: RoundedCornerShape get() = rounded(11.dp)
    val searchBox: RoundedCornerShape get() = rounded(12.dp)
    val keycap: RoundedCornerShape get() = rounded(5.dp)
    val pill: Shape get() = CircleShape
    val hintPill: RoundedCornerShape get() = rounded(9.dp)
    val miniPlayer: RoundedCornerShape get() = rounded(16.dp)

    val materialShapes: Shapes
        get() = Shapes(
            extraSmall = rounded(8.dp),
            small = rounded(12.dp),
            medium = rounded(16.dp),
            large = rounded(22.dp),
            extraLarge = rounded(28.dp),
        )
}

@Immutable
data class PrismDesktopSpacing(
    val density: Float = 1f,
    val titleBarHeight: Dp = 36.dp,
    val sidebarWidth: Dp = 232.dp,
    val playerBarHeight: Dp = 84.dp,
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 14.dp,
    val lg: Dp = 22.dp,
    val xl: Dp = 34.dp,
) {
    fun gap(base: Dp): Dp = base * density
}

private val PrismSpectrumColors = listOf(
    Color(0xFFFF5F6D),
    Color(0xFFFFC371),
    Color(0xFF47E891),
    Color(0xFF3FA7FF),
    Color(0xFFA66BFF),
)

private val PlaceholderGradients = listOf(
    listOf(Color(0xFFC0392B), Color(0xFFF39C12)),
    listOf(Color(0xFF355C7D), Color(0xFF6C5B7B)),
    listOf(Color(0xFFF8B195), Color(0xFFF67280)),
    listOf(Color(0xFF2A9D8F), Color(0xFFE9C46A)),
    listOf(Color(0xFF264653), Color(0xFF2A9D8F)),
    listOf(Color(0xFF1E3C72), Color(0xFF2A5298)),
    listOf(Color(0xFF6A3093), Color(0xFFA044FF)),
    listOf(Color(0xFF0F2027), Color(0xFF2C5364)),
    listOf(Color(0xFFC94B4B), Color(0xFF4B134F)),
    listOf(Color(0xFF134E5E), Color(0xFF71B280)),
)

private val ReplayGradient = listOf(
    Color(0xFF7B4BD6),
    Color(0xFFB65A7D),
    Color(0xFFA49A33),
)

private val LightDesktopColors = PrismDesktopColors(
    material = lightColorScheme(
        primary = Color(0xFF7C5CFF),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFE8E1FF),
        onPrimaryContainer = Color(0xFF1E1348),
        secondary = Color(0xFF5B5650),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFECE6DE),
        onSecondaryContainer = Color(0xFF1D1B19),
        background = Color(0xFFF4F0EA),
        onBackground = Color(0xFF1D1B19),
        surface = Color(0xFFF4F0EA),
        onSurface = Color(0xFF1D1B19),
        surfaceVariant = Color(0xFFEAE4DC),
        onSurfaceVariant = Color(0xFF6D6862),
        outline = Color(0xFFDDD5CB),
        outlineVariant = Color(0xFFE5DFD7),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF8F5F0),
        surfaceContainer = Color(0xFFF1EDE7),
        surfaceContainerHigh = Color(0xFFE9E3DB),
        surfaceContainerHighest = Color(0xFFE2DDD6),
    ),
    windowGradientStart = Color(0xFFEFE6DA),
    windowGradientMid = Color(0xFFF4F0EA),
    windowGradientEnd = Color(0xFFF1EDE7),
    titleBarText = Color(0xFF6D6862),
    sidebarBorder = Color(0x0D000000),
    searchFieldBg = Color(0xBFFFFFFF),
    searchPlaceholder = Color(0xFF8A847D),
    keycapBorder = Color(0xFFDDD5CB),
    keycapText = Color(0xFF9A948C),
    navActiveBg = Color.White,
    navText = Color(0xFF3D3935),
    navActiveText = Color(0xFF1D1B19),
    sectionEyebrow = Color(0xFF948E86),
    tileSurface = Color(0xCCFFFFFF),
    playerBarBg = Color(0xD9FFFFFF),
    playerBarBorder = Color(0x0D000000),
    playButtonBg = Color(0xFF1D1B19),
    playButtonIcon = Color.White,
    trackUnfilled = Color(0xFFE2DDD6),
    volumeFilled = Color(0xFF4D4843),
    chipBorder = Color(0xFFDDD5CB),
    chipActiveBg = Color(0xFF1D1B19),
    chipActiveText = Color.White,
    likeActive = Color(0xFFE0475B),
    hintPillBg = Color(0xEB1D1B19),
    hintPillText = Color.White,
    spectrum = PrismSpectrumColors,
    replayCardGradient = ReplayGradient,
    fullPlayerBg = Color(0xFF1B1416),
    fullPlayerGlowWarm = Color(0xFF7A3B1D),
    fullPlayerGlowCool = Color(0xFF3B1F4A),
    fullPlayerOnBg = Color.White,
    fullPlayerMuted = Color(0xA6FFFFFF),
    fullPlayerSubtle = Color(0x47FFFFFF),
    fullPlayerPanelBg = Color(0x12FFFFFF),
    fullPlayerPanelBorder = Color(0x14FFFFFF),
    fullPlayerActiveRow = Color(0x1AFFFFFF),
    fullPlayerButtonBg = Color.White,
    fullPlayerButtonIcon = Color(0xFF1B1416),
    miniPlayerBgStart = Color(0xEB783214),
    miniPlayerBgEnd = Color(0xEB281428),
    miniPlayerOnBg = Color.White,
    placeholderSwatches = PlaceholderGradients,
)

private val DarkDesktopColors = PrismDesktopColors(
    material = darkColorScheme(
        primary = Color(0xFFA68EFF),
        onPrimary = Color(0xFF1A1038),
        primaryContainer = Color(0xFF3A2B72),
        onPrimaryContainer = Color(0xFFECE6FF),
        secondary = Color(0xFFC4BDB5),
        onSecondary = Color(0xFF1B1917),
        secondaryContainer = Color(0xFF2C2926),
        onSecondaryContainer = Color(0xFFF0ECE7),
        background = Color(0xFF131214),
        onBackground = Color(0xFFF2EFEA),
        surface = Color(0xFF131214),
        onSurface = Color(0xFFF2EFEA),
        surfaceVariant = Color(0xFF252328),
        onSurfaceVariant = Color(0xFFA6A099),
        outline = Color(0xFF3E3B42),
        outlineVariant = Color(0xFF2A282E),
        surfaceContainerLowest = Color(0xFF0E0D0F),
        surfaceContainerLow = Color(0xFF19181B),
        surfaceContainer = Color(0xFF1E1D21),
        surfaceContainerHigh = Color(0xFF27252B),
        surfaceContainerHighest = Color(0xFF312E36),
    ),
    windowGradientStart = Color(0xFF1D1922),
    windowGradientMid = Color(0xFF141316),
    windowGradientEnd = Color(0xFF111013),
    titleBarText = Color(0xFFA6A099),
    sidebarBorder = Color(0x14FFFFFF),
    searchFieldBg = Color(0xFF211F25),
    searchPlaceholder = Color(0xFF8C8680),
    keycapBorder = Color(0xFF3A3740),
    keycapText = Color(0xFF9C968F),
    navActiveBg = Color(0xFF29262E),
    navText = Color(0xFFC8C2BA),
    navActiveText = Color(0xFFF5F2ED),
    sectionEyebrow = Color(0xFF7D7872),
    tileSurface = Color(0xFF211F25),
    playerBarBg = Color(0xE618171B),
    playerBarBorder = Color(0x14FFFFFF),
    playButtonBg = Color(0xFFF5F2ED),
    playButtonIcon = Color(0xFF131214),
    trackUnfilled = Color(0xFF34313A),
    volumeFilled = Color(0xFFC8C2BA),
    chipBorder = Color(0xFF3C3942),
    chipActiveBg = Color(0xFFF5F2ED),
    chipActiveText = Color(0xFF131214),
    likeActive = Color(0xFFFF5C72),
    hintPillBg = Color(0xEB29262E),
    hintPillText = Color(0xFFF2EFEA),
    spectrum = PrismSpectrumColors,
    replayCardGradient = ReplayGradient,
    fullPlayerBg = Color(0xFF1B1416),
    fullPlayerGlowWarm = Color(0xFF7A3B1D),
    fullPlayerGlowCool = Color(0xFF3B1F4A),
    fullPlayerOnBg = Color.White,
    fullPlayerMuted = Color(0xA6FFFFFF),
    fullPlayerSubtle = Color(0x47FFFFFF),
    fullPlayerPanelBg = Color(0x12FFFFFF),
    fullPlayerPanelBorder = Color(0x14FFFFFF),
    fullPlayerActiveRow = Color(0x1AFFFFFF),
    fullPlayerButtonBg = Color.White,
    fullPlayerButtonIcon = Color(0xFF1B1416),
    miniPlayerBgStart = Color(0xEB783214),
    miniPlayerBgEnd = Color(0xEB281428),
    miniPlayerOnBg = Color.White,
    placeholderSwatches = PlaceholderGradients,
)

object PrismDesktopFonts {
    private val cachedOutfit: FontFamily by lazy {
        runCatching {
            val weights = listOf(200, 300, 400, 500, 600, 700)
            FontFamily(
                weights.map { w ->
                    Font(
                        resource = "fonts/outfit.ttf",
                        weight = FontWeight(w),
                        style = FontStyle.Normal,
                        variationSettings = FontVariation.Settings(FontVariation.weight(w)),
                    )
                }
            )
        }.getOrDefault(FontFamily.SansSerif)
    }

    val outfit: FontFamily get() = cachedOutfit
}

private val BaseTypography = Typography()

/** Prism's Spectrum type scale (matching Android's `prismTypography`). */
fun prismDesktopTypography(family: FontFamily = PrismDesktopFonts.outfit): Typography {
    fun style(size: Float, line: Float, weight: Int, tracking: Float = 0f) = TextStyle(
        fontFamily = family,
        fontSize = size.sp,
        lineHeight = line.sp,
        fontWeight = FontWeight(weight),
        letterSpacing = tracking.em,
    )
    return BaseTypography.copy(
        displayLarge = style(56f, 60f, 200, -0.03f),
        displayMedium = style(44f, 50f, 300, -0.02f),
        displaySmall = style(36f, 42f, 300, -0.02f),
        headlineLarge = style(36f, 42f, 300, -0.02f),
        headlineMedium = style(28f, 34f, 300, -0.015f),
        headlineSmall = style(24f, 30f, 400, -0.01f),
        titleLarge = style(22f, 28f, 400, -0.01f),
        titleMedium = style(16f, 22f, 500, -0.003f),
        titleSmall = style(14f, 20f, 500),
        bodyLarge = style(16f, 22f, 400),
        bodyMedium = style(14.5f, 20f, 400),
        bodySmall = style(13f, 18f, 400, 0.003f),
        labelLarge = style(14f, 18f, 500, 0.01f),
        labelMedium = style(12.5f, 16f, 500, 0.02f),
        labelSmall = style(11.5f, 14f, 500, 0.08f),
    )
}

val LocalPrismDesktopColors = staticCompositionLocalOf { LightDesktopColors }
val LocalPrismDesktopShapes = staticCompositionLocalOf { PrismDesktopShapes() }
val LocalPrismDesktopSpacing = staticCompositionLocalOf { PrismDesktopSpacing() }
val LocalPrismIsDark = staticCompositionLocalOf { false }

object PrismDesktopTheme {
    val colors: PrismDesktopColors
        @Composable @ReadOnlyComposable get() = LocalPrismDesktopColors.current

    val shapes: PrismDesktopShapes
        @Composable @ReadOnlyComposable get() = LocalPrismDesktopShapes.current

    val spacing: PrismDesktopSpacing
        @Composable @ReadOnlyComposable get() = LocalPrismDesktopSpacing.current

    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = LocalPrismIsDark.current

    fun spectrumBrush(colors: PrismDesktopColors): Brush = Brush.horizontalGradient(colors.spectrum)
}

@Composable
fun PrismDesktopTheme(
    darkTheme: Boolean = false,
    shapes: PrismDesktopShapes = PrismDesktopShapes(),
    spacing: PrismDesktopSpacing = PrismDesktopSpacing(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkDesktopColors else LightDesktopColors
    val typography = remember { prismDesktopTypography() }

    CompositionLocalProvider(
        LocalPrismDesktopColors provides colors,
        LocalPrismDesktopShapes provides shapes,
        LocalPrismDesktopSpacing provides spacing,
        LocalPrismIsDark provides darkTheme,
    ) {
        MaterialTheme(
            colorScheme = colors.material,
            typography = typography,
            shapes = shapes.materialShapes,
            content = content,
        )
    }
}
