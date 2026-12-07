package desktop.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.skia.Image as SkiaImage
import java.util.Collections

/** Simple in-memory remote image loader backed by OkHttp + Skia. Null in headless/offline tests. */
class DesktopImageLoader(private val http: OkHttpClient) {
    private val cache: MutableMap<String, ImageBitmap> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > 120
        }
    )

    suspend fun load(url: String): ImageBitmap? {
        cache[url]?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(url).build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val bytes = resp.body.bytes()
                    SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap().also { cache[url] = it }
                }
            }.getOrNull()
        }
    }
}

val LocalDesktopImageLoader = staticCompositionLocalOf<DesktopImageLoader?> { null }

/** Prism's rainbow spectrum badge used in the title bar and tray. */
@Composable
fun PrismLogo(size: Dp = 16.dp, modifier: Modifier = Modifier) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val sweep = remember(colors.spectrum) { colors.spectrum + colors.spectrum.first() }
    Canvas(modifier.size(size).clip(shapes.rounded(4.dp))) {
        drawRect(brush = Brush.sweepGradient(sweep))
    }
}

/**
 * Displays remote artwork when [thumbnail] loads, or a deterministic gradient swatch from
 * [PrismDesktopTheme.colors.placeholderSwatches] while loading / offline / in placeholder views.
 */
@Composable
fun CoverArt(
    thumbnail: String?,
    seedKey: String,
    shape: Shape = PrismDesktopTheme.shapes.smallArt,
    modifier: Modifier = Modifier,
    useSpectrumSwatch: Boolean = false,
    contentDescription: String? = null,
) {
    val colors = PrismDesktopTheme.colors
    val loader = LocalDesktopImageLoader.current
    var bitmap by remember(thumbnail) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(thumbnail, loader) {
        bitmap = if (!thumbnail.isNullOrBlank() && thumbnail.startsWith("http") && loader != null) {
            loader.load(thumbnail)
        } else null
    }

    val brush = remember(seedKey, useSpectrumSwatch, colors) {
        if (useSpectrumSwatch) {
            Brush.sweepGradient(colors.spectrum + colors.spectrum.first())
        } else {
            val palette = colors.placeholderSwatches
            val idx = (seedKey.hashCode().and(0x7fffffff)) % palette.size
            Brush.linearGradient(palette[idx])
        }
    }

    Box(modifier.clip(shape).background(brush)) {
        bitmap?.let { bmp ->
            Image(
                bitmap = bmp,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Interactive horizontal progress / volume bar. */
@Composable
fun InteractiveBar(
    fraction: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    trackColor: Color = PrismDesktopTheme.colors.trackUnfilled,
    fillColor: Color? = null,
    useSpectrumFill: Boolean = false,
    barHeight: Dp = 4.dp,
) {
    val colors = PrismDesktopTheme.colors
    val clamped = fraction.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(20.dp)
            .pointerInput(onChange) {
                detectTapGestures { offset ->
                    if (size.width > 0) onChange((offset.x / size.width).coerceIn(0f, 1f))
                }
            }
            .pointerInput(onChange) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    if (size.width > 0) onChange((change.position.x / size.width).coerceIn(0f, 1f))
                }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val h = barHeight.toPx()
            val top = (size.height - h) / 2f
            val radius = CornerRadius(h / 2f, h / 2f)
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(0f, top),
                size = Size(size.width, h),
                cornerRadius = radius,
            )
            val fillW = size.width * clamped
            if (fillW > 0f) {
                if (useSpectrumFill) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(colors.spectrum, endX = size.width.coerceAtLeast(1f)),
                        topLeft = Offset(0f, top),
                        size = Size(fillW, h),
                        cornerRadius = radius,
                    )
                } else {
                    drawRoundRect(
                        color = fillColor ?: colors.volumeFilled,
                        topLeft = Offset(0f, top),
                        size = Size(fillW, h),
                        cornerRadius = radius,
                    )
                }
            }
        }
    }
}

fun formatTimeMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
