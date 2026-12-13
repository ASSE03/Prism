package desktop.video

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect

/** How a picture fills its box: [CROP] fills it (the edges cut), [FIT] shows it whole (bars where it doesn't fill). */
enum class VideoFit { CROP, FIT }

/**
 * Where a picture of [srcW]×[srcH] is drawn in a box of [boxW]×[boxH] (pure; [VideoSurface] draws with it): the part of
 * the picture to take and where it lands. [focusX]/[focusY] (0..1) say which part a crop keeps (0.5: the middle).
 */
fun videoRects(srcW: Int, srcH: Int, boxW: Float, boxH: Float, fit: VideoFit, focusX: Float = 0.5f, focusY: Float = 0.5f): Pair<Rect, Rect> {
    if (srcW <= 0 || srcH <= 0 || boxW <= 0f || boxH <= 0f) return Rect.makeWH(0f, 0f) to Rect.makeWH(0f, 0f)
    val src = srcW.toFloat() / srcH
    val box = boxW / boxH
    return when (fit) {
        VideoFit.CROP -> {
            // Take the largest part of the picture with the box's shape.
            val (w, h) = if (src > box) srcH * box to srcH.toFloat() else srcW.toFloat() to srcW / box
            val x = (srcW - w) * focusX.coerceIn(0f, 1f)
            val y = (srcH - h) * focusY.coerceIn(0f, 1f)
            Rect.makeXYWH(x, y, w, h) to Rect.makeWH(boxW, boxH)
        }
        VideoFit.FIT -> {
            val (w, h) = if (src > box) boxW to boxW / src else boxH * src to boxH
            Rect.makeWH(srcW.toFloat(), srcH.toFloat()) to Rect.makeXYWH((boxW - w) / 2, (boxH - h) / 2, w, h)
        }
    }
}

/**
 * A [VideoStream]'s pictures, drawn as [clock] says (F2). The clock is the player's position (a music video: picture
 * only, the sound is the player's) or a loop's own ([LoopClock]: Canvas). [running]: the clock moves, so the view
 * looks for the next frame every screen frame; otherwise it only checks now and then (a paused song, a seek while
 * paused) and the decoder rests with a few frames ready. Nothing here sets the time.
 *
 * The view tells the stream its size, so nothing larger than shown is decoded. [onFrame] hears each frame shown (the
 * first one: the picture is ready, the cover can go).
 */
@Composable
fun VideoSurface(
    stream: VideoStream,
    clock: () -> Long,
    running: Boolean,
    modifier: Modifier = Modifier,
    fit: VideoFit = VideoFit.CROP,
    focusX: Float = 0.5f,
    focusY: Float = 0.5f,
    onFrame: ((VideoFrame) -> Unit)? = null,
) {
    var image by remember(stream) { mutableStateOf<Image?>(null) }
    var drawn by remember(stream) { mutableIntStateOf(0) }
    val clockNow by rememberUpdatedState(clock)
    val frameHeard by rememberUpdatedState(onFrame)
    DisposableEffect(stream) { onDispose { image?.close(); image = null } }
    LaunchedEffect(stream, running) {
        var shownMs: Long? = null
        while (isActive) {
            if (running) withFrameNanos { } else delay(IDLE_CHECK_MS)
            val pick = FramePicker.pick(stream.queuedTimes(), clockNow(), shownMs, stream.seeking)
            pick.seekTo?.let { stream.seek(it) }
            if (!pick.show) continue
            val f = stream.take(pick.drop) ?: continue
            val next = Image.makeRaster(ImageInfo(f.width, f.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), f.pixels, f.width * 4)
            shownMs = f.timeMs
            frameHeard?.invoke(f)
            stream.recycle(f)
            image?.close()
            image = next
            drawn++
        }
    }
    Canvas(modifier.onSizeChanged { stream.setMaxSize(it.width, it.height) }) {
        drawn // a new frame redraws
        val img = image ?: return@Canvas
        val (src, dst) = videoRects(img.width, img.height, size.width, size.height, fit, focusX, focusY)
        drawIntoCanvas { it.nativeCanvas.drawImageRect(img, src, dst, FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE), null, true) }
    }
}

/** How often a resting picture (a paused song) looks at the clock, in ms. */
private const val IDLE_CHECK_MS = 120L
