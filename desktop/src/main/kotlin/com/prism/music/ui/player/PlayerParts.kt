package com.prism.music.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.tr

// Desktop stand-ins for the few pieces of the phone's player files that the shared lyrics and player backgrounds reach
// (PlayerLyrics.kt, LyricStyles.kt) but that live in files the desktop doesn't share (PlayerControls.kt, CanvasPlayer.kt,
// LyricShareCard.kt). [scrubberFill] is the phone's own; the rest are the desktop's versions. For `:core-ui`: move
// scrubberFill out of PlayerControls.kt (it's plain Compose) and LyricShare's pick rules out of LyricShareCard.kt.

/**
 * The progress bar's played part in [color] (Settings → Player, 1.7.4); null keeps the split light. The phone's
 * PlayerControls.kt `scrubberFill`, unchanged.
 */
@Composable
fun scrubberFill(color: com.prism.music.data.prefs.ScrubberColor, cover: String?): Brush? = when (color) {
    com.prism.music.data.prefs.ScrubberColor.SPECTRUM -> null
    com.prism.music.data.prefs.ScrubberColor.WHITE -> androidx.compose.ui.graphics.SolidColor(Color.White.copy(alpha = 0.92f))
    com.prism.music.data.prefs.ScrubberColor.ACCENT -> androidx.compose.ui.graphics.SolidColor(onDark(MaterialTheme.colorScheme.primary))
    com.prism.music.data.prefs.ScrubberColor.COVER -> {
        val palette = com.prism.music.ui.components.rememberArtPalette(cover)
        androidx.compose.ui.graphics.SolidColor(onDark(palette?.vibrant ?: MaterialTheme.colorScheme.primary))
    }
}

/** [c] lightened until it reads on the player's dark background (the phone's own). */
private fun onDark(c: Color): Color {
    var out = c.copy(alpha = 1f)
    var n = 0
    while (out.luminance() < 0.28f && n++ < 6) out = androidx.compose.ui.graphics.lerp(out, Color.White, 0.18f)
    return out
}

/** A picture that couldn't be had: not the last song's for the whole of this one (the phone's NowPlaying.kt rule). */
internal fun <T> lastPictureWhile(last: T?, newFailed: Boolean): T? = if (newFailed) null else last

/** The in-app tests' window on the line a canvas shows (CanvasPlayer.kt); read by nothing on the desktop. */
internal object CanvasStats {
    @Volatile var lyricLine: String? = null
}

/** Canvas (a song's moving cover) isn't on the desktop yet (milestone 5): nothing is drawn. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun CanvasPlayer(
    canvas: CanvasArtwork,
    saved: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    bottomFade: Float = 0f,
    presentationAlpha: () -> Float = { 1f },
    onCoverChanged: (Float) -> Unit = {},
    hold: Boolean = false,
) {}

/** The two shapes of a shared lyric card on the phone; the desktop copies the lines as text instead. */
enum class LyricCardShape(val width: Int, val height: Int) { STORY(1080, 1920), SQUARE(1080, 1080) }

enum class LyricCardGround { COLORS, BLUR }

/**
 * Picking lyric lines (hold a line, as on the phone: a long press with the mouse). The phone's pick rules, unchanged;
 * on the desktop the picked lines are copied as text ([share]) rather than drawn as a picture card (a follow-up).
 */
object LyricShare {
    const val MAX_LINES = 5

    fun toggle(picked: List<Int>, index: Int): List<Int>? = when {
        index in picked -> picked - index
        picked.size >= MAX_LINES -> null
        else -> (picked + index).sorted()
    }

    fun canPick(line: LyricLine, synced: Boolean): Boolean {
        if (line.isGap || line.text.isBlank()) return false
        if (!synced && line.text.trim().let { it.startsWith("[") && it.endsWith("]") }) return false
        return true
    }

    /** Copies [texts] (one line each) to the clipboard. */
    @Suppress("UNUSED_PARAMETER", "LongParameterList", "RedundantSuspendModifier")
    suspend fun share(
        context: android.content.Context, texts: List<String>, title: String, artist: String, art: String?,
        shape: LyricCardShape, ground: LyricCardGround, chooser: String,
    ): Boolean = runCatching {
        java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(texts.joinToString("\n")), null)
    }.isSuccess
}

/** The bar at the bottom of the lyrics while lines are picked: how many, Copy and Cancel. */
@Suppress("UNUSED_PARAMETER", "LongParameterList")
@Composable
internal fun LyricShareBar(
    count: Int,
    shape: LyricCardShape,
    onShape: (LyricCardShape) -> Unit,
    ground: LyricCardGround,
    onGround: (LyricCardGround) -> Unit,
    onShare: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val white = Color.White
    @Composable
    fun Pill(label: String, tag: String, onClick: () -> Unit) = Text(
        label, color = white, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(white.copy(alpha = 0.18f)).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp).testTag(tag),
    )
    Row(
        modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.82f)).padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr(R.string.lyric_share_count, count, LyricShare.MAX_LINES), color = white, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        Pill(tr(R.string.cancel), "lyric_pick_cancel", onCancel)
        Pill(tr(R.string.copy), "lyric_pick_copy", onShare)
    }
}
