package desktop.ui.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import com.prism.music.data.prefs.PlayerBackground
import com.prism.music.ui.components.rememberArtPalette
import com.prism.music.ui.player.ArtworkMeshBackdrop
import com.prism.music.ui.player.FullArtworkBlurBackdrop
import com.prism.music.ui.player.PlayerFallbackBackdrop
import com.prism.music.ui.player.backdropBlackout
import com.prism.music.ui.player.rememberArtworkMesh
import com.prism.music.ui.player.rememberFullArtworkBlur
import com.prism.music.ui.theme.Backdrop
import com.prism.music.ui.theme.BackdropLayer
import com.prism.music.ui.theme.BackdropScreen
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalIsDark
import com.prism.music.ui.theme.PLAYER_BACKDROP
import com.prism.music.ui.theme.schemeFromSeed

/**
 * The full player's background as Settings → Player → Background picks it, drawn by the phone's own code (the shared
 * ui/player/Backdrop.kt: the cover's color mesh and the blurred cover; ui/theme/Backdrops.kt: your background), by the
 * phone's rules (NowPlaying.kt's background block, as a wide player draws it: White keeps the mesh, its two panes being
 * drawn for a dark ground). [art] is the playing song's cover. Each background carries a test tag of its name.
 */
@Composable
fun PlayerBackground(art: String?, modifier: Modifier = Modifier) {
    val settings = LocalAppSettings.current
    val pick = settings.player.background
    val show = settings.player.backdropShow
    val usesMesh = pick == PlayerBackground.MESH || pick == PlayerBackground.WHITE
    val mesh = rememberArtworkMesh(art.takeIf { usesMesh })
    val blur = rememberFullArtworkBlur(art.takeIf { pick == PlayerBackground.BLUR }, settings.player.blur)
    Box(modifier.fillMaxSize().background(PlayerFallbackBackdrop).testTag("player_background_${pick.name.lowercase()}")) {
        when (pick) {
            PlayerBackground.MESH, PlayerBackground.WHITE -> ArtworkMeshBackdrop(
                mesh, speed = if (pick == PlayerBackground.MESH) settings.meshSpeed else 0f,
                intensity = settings.meshIntensity, blur = settings.player.blur,
            )
            // "Show background" lifts the darkening: about as before at its default, down to a light veil at full.
            PlayerBackground.BLUR -> {
                FullArtworkBlurBackdrop(blur, scrim = 1.3f - 0.95f * show.coerceAtLeast(0f))
                Blackout(show)
            }
            PlayerBackground.APPEARANCE -> {
                AppearanceBackdrop(show.coerceAtLeast(0f))
                Blackout(show)
            }
            PlayerBackground.THEME -> ThemeBackdrop()
            PlayerBackground.BLACK -> Box(Modifier.fillMaxSize().background(Color.Black))
            // The phone's cover gradients (CoverGradient.kt) draw through Android's own canvas, not shared yet: the cover's
            // main colors, top to bottom, stand in (a follow-up: share CoverGradient.kt with a Compose brush).
            PlayerBackground.GRADIENT, PlayerBackground.ONE_COLOR -> CoverColorsBackdrop(art, oneColor = pick == PlayerBackground.ONE_COLOR, depth = settings.view.gradientDepth)
        }
    }
}

/** #309: "Show background" below 0 darkens on, to black. */
@Composable
private fun Blackout(show: Float) {
    val veil = backdropBlackout(show)
    if (veil > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = veil)))
}

/** The "Theme" player background: a deep wash of the accent color, lighter at the top (the phone's NowPlaying.kt, unchanged). */
@Composable
fun ThemeBackdrop() {
    val scheme = MaterialTheme.colorScheme
    fun Color.deep(f: Float) = Color(red * f, green * f, blue * f, 1f)
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(scheme.primary.deep(0.55f), scheme.tertiary.deep(0.28f), Color.Black.copy(alpha = 0.92f).compositeOver(scheme.primary.deep(0.1f)))),
        ),
    )
}

/**
 * The background picked for the player (else Home's) in Theme & colors → Backgrounds, drawn in its dark version whatever
 * the app's theme, under a veil whose strength [show] sets, heavier toward the bottom (the phone's NowPlaying.kt, unchanged).
 */
@Composable
fun AppearanceBackdrop(show: Float) {
    val s = LocalAppSettings.current
    val (style, photo) = Backdrop.parse(s.backdrops[PLAYER_BACKDROP] ?: s.backdrops[BackdropScreen.HOME.name])
    val primary = MaterialTheme.colorScheme.primary
    val darkScheme = remember(primary) { schemeFromSeed(primary, dark = true, pureBlack = false) }
    val veil = 1f - show
    MaterialTheme(colorScheme = darkScheme) {
        CompositionLocalProvider(LocalIsDark provides true) {
            Box(Modifier.fillMaxSize().background(darkScheme.background)) {
                BackdropLayer(style, photo, dim = 0.7f * veil, motion = s.backdropMotion && !s.reduceMotion, modifier = Modifier.fillMaxSize())
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.10f * veil), 0.55f to Color.Black.copy(alpha = 0.18f * veil + 0.04f),
                            1f to Color.Black.copy(alpha = 0.45f * veil + 0.18f),
                        ),
                    ),
                )
            }
        }
    }
}

/** The cover's main colors from top to bottom, deeper at the foot by [depth] (stand-in for the phone's cover gradients). */
@Composable
private fun CoverColorsBackdrop(art: String?, oneColor: Boolean, depth: Float) {
    val palette = rememberArtPalette(art)
    val top = palette?.vibrant ?: PlayerFallbackBackdrop
    val second = if (oneColor) top else palette?.dominant ?: PlayerFallbackBackdrop
    val foot = lerp(second, Color.Black, (0.55f + 0.35f * depth.coerceIn(0f, 1f)))
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(lerp(top, Color.Black, 0.25f), lerp(second, Color.Black, 0.45f), foot))))
}
