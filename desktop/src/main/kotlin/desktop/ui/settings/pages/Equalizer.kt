package desktop.ui.settings.pages

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.prefs.EqSettings
import com.prism.music.playback.EqPresets
import com.prism.music.playback.EqProfile
import com.prism.music.playback.responseDb
import com.prism.music.tr
import com.prism.music.ui.components.PrismChip
import com.prism.music.ui.components.PrismSheet
import com.prism.music.ui.components.PrismSwitch
import com.prism.music.ui.components.SearchField
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SliderRow
import com.prism.music.ui.screens.settings.SwitchRow
import com.prism.music.ui.theme.PrismIcons
import desktop.data.HeadphoneCorrections
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.StateLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** Tags for tests (the file is not named …Page.kt: the settings index reads only the pages themselves). */
object EqualizerTags {
    const val LINK = "eq_link"
    const val PAGE = "eq_page"
    const val BACK = "eq_back"
    const val SWITCH = "eq_switch"
    const val CURVE = "eq_curve"
    const val SPATIAL = "eq_spatial"
    const val CORRECTION_PICK = "eq_correction_pick"
    const val CORRECTION_IMPORT = "eq_correction_import"
    const val CORRECTION_REMOVE = "eq_correction_remove"
    const val CORRECTION_NAME = "eq_correction_name"
    const val CORRECTION_ERROR = "eq_correction_error"
    fun preset(name: String) = "eq_preset_$name"
}

/** What the Equalizer page writes: Sound & quality's own setters (so the page that owns the keys calls them). */
class EqWrites(
    val eq: (EqSettings) -> Unit,
    val spatial: (Boolean) -> Unit,
    val spatialAmount: (Float) -> Unit,
)

/** The 10-band curve reaches this far up and down, as on the phone. */
internal const val EQ_MAX_DB = 12f

/** The band at [x] across a curve [width] wide (ten equal columns). */
internal fun eqBandAt(x: Float, width: Float): Int = (x / (width / 10f)).toInt().coerceIn(0, 9)

/** The gain at [y] down a curve [height] high (±[EQ_MAX_DB], in half dB steps, as the phone's drag). */
internal fun eqDbAt(y: Float, height: Float): Float {
    val db = ((height / 2 - y) / (height / 2 - 16f) * EQ_MAX_DB).coerceIn(-EQ_MAX_DB, EQ_MAX_DB)
    return (db * 2).roundToInt() / 2f
}

/**
 * Settings → Sound & quality → Equalizer, the phone's Equalizer screen in a window: headphone correction first (it's
 * applied first), the 10-band curve (drag a band with the mouse, click to set it, or turn the wheel over it), Prism's
 * presets, the tone (preamp, bass boost, loudness) and Prism Spatial. Writes the phone's keys (`eq`, `soft_spatial`,
 * `soft_spatial_amount`) through [writes]; the correction is kept per sound device by [corrections].
 */
@Composable
fun EqualizerPage(
    ctx: PageContext,
    writes: EqWrites,
    corrections: HeadphoneCorrections?,
    onBack: () -> Unit,
    pickFile: () -> File? = ::pickEqFile,
) {
    val s = ctx.s
    var eq by remember { mutableStateOf(s.eq) }
    // The stored settings moved on (a reset, a Look, another window): the page follows.
    LaunchedEffect(s.eq) { eq = s.eq }
    fun update(new: EqSettings) { if (new != eq) { eq = new; writes.eq(new) } }

    Column(Modifier.fillMaxSize().testTag(EqualizerTags.PAGE)) {
        // As wide as the cards below (24 + 760), so the switch sits over their right edge.
        Row(
            Modifier.widthIn(max = 808.dp).fillMaxWidth().padding(start = 20.dp, end = 24.dp, top = 16.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag(EqualizerTags.BACK)) {
                Icon(PrismIcons.ArrowBack, tr(R.string.back), Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text(tr(R.string.equalizer), style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (eq.enabled) tr(R.string.on, EqPresets.label(eq.preset)) else tr(R.string.off),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            PrismSwitch(eq.enabled, { update(eq.copy(enabled = it)) }, Modifier.testTag(EqualizerTags.SWITCH))
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
            Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                if (corrections != null) CorrectionGroup(corrections, pickFile)
                // Read at the moment of each change (a drag sends many before the page is drawn again).
                BandsGroup(
                    eq,
                    onBand = { band, db -> update(eq.copy(enabled = true, preset = CUSTOM, bands = withBand(eq.bands, band, db))) },
                    onPreset = { name, bands -> update(eq.copy(enabled = true, preset = name, bands = bands)) },
                )
                Group(tr(R.string.tone)) {
                    SliderRow(tr(R.string.preamp), eq.preampDb, -12f..6f, { tr(R.string.t_1f_db).format(it) }, steps = 35) {
                        update(eq.copy(enabled = true, preampDb = (it * 2).roundToInt() / 2f))
                    }
                    SliderRow(tr(R.string.bass_boost), eq.bassBoost.toFloat(), 0f..1000f, { "${it.toInt() / 10}%" }) {
                        update(eq.copy(enabled = true, bassBoost = it.toInt()))
                    }
                    SliderRow(tr(R.string.loudness), eq.loudnessGainMb.toFloat(), 0f..1500f, { tr(R.string.t_1f_db_2).format(it / 100f) }) {
                        update(eq.copy(enabled = true, loudnessGainMb = it.toInt()))
                    }
                }
                Group(tr(R.string.prism_spatial)) {
                    SwitchRow(
                        tr(R.string.software_spatial_audio), s.spatial, Modifier.testTag(EqualizerTags.SPATIAL),
                        info = tr(R.string.software_spatial_audio_a_wider_stage), changed = s.spatial != ctx.d.spatial,
                    ) { writes.spatial(it) }
                    if (s.spatial) SliderRow(tr(R.string.intensity), s.spatialAmount, 0.1f..1f, { "${(it * 100).roundToInt()}%" }) { writes.spatialAmount(it) }
                }
            }
        }
    }
}

/** The 10-band curve, its frequencies and Prism's presets. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BandsGroup(eq: EqSettings, onBand: (Int, Float) -> Unit, onPreset: (String, List<Float>) -> Unit) {
    Group(tr(R.string.t_10_band_equalizer, EqPresets.label(eq.preset))) {
        EqCurveEditor(eq, Modifier.fillMaxWidth().height(240.dp).padding(horizontal = 16.dp, vertical = 8.dp), onBand)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            EqPresets.labels.forEach {
                Text(it, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EqPresets.presets.forEach { (name, bands) ->
                PrismChip(eq.enabled && eq.preset == name, { onPreset(name, bands) }, EqPresets.label(name), Modifier.testTag(EqualizerTags.preset(name)))
            }
        }
    }
}

/** The stored name of a curve drawn by hand (shown in the listener's language by [EqPresets.label]). */
private const val CUSTOM = "Custom"

/** [bands] (ten, filled with 0 if fewer) with [band] at [db]. */
internal fun withBand(bands: List<Float>, band: Int, db: Float): List<Float> =
    List(10) { if (it == band) db else bands.getOrElse(it) { 0f } }

/**
 * The draggable 10-band curve, drawn as the phone's EqGraph: a smooth line through each band's gain over ten equal
 * columns. Press anywhere to set the band under the mouse, drag to move it (and sweep across bands), or turn the wheel
 * over a band for half a dB at a time.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun EqCurveEditor(eq: EqSettings, modifier: Modifier, onBand: (Int, Float) -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val alpha = if (eq.enabled) 1f else 0.4f
    val bands by rememberUpdatedState(eq.bands)
    val set by rememberUpdatedState(onBand)
    Box(
        modifier.clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f))
            .testTag(EqualizerTags.CURVE)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun at(p: Offset) = set(eqBandAt(p.x, size.width.toFloat()), eqDbAt(p.y, size.height.toFloat()))
                    at(down.position)
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (change.positionChanged()) { at(change.position); change.consume() }
                    }
                }
            }
            .onPointerEvent(PointerEventType.Scroll) { e ->
                val c = e.changes.firstOrNull() ?: return@onPointerEvent
                val band = eqBandAt(c.position.x, size.width.toFloat())
                val now = bands.getOrElse(band) { 0f }
                val step = if (c.scrollDelta.y < 0) 0.5f else if (c.scrollDelta.y > 0) -0.5f else 0f
                if (step != 0f) { set(band, (now + step).coerceIn(-EQ_MAX_DB, EQ_MAX_DB)); c.consume() }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width / 10
            fun y(db: Float) = size.height / 2 - (db / EQ_MAX_DB) * (size.height / 2 - 16f)
            listOf(-EQ_MAX_DB, -6f, 0f, 6f, EQ_MAX_DB).forEach { d -> drawLine(grid.copy(alpha = if (d == 0f) 0.9f else 0.35f), Offset(0f, y(d)), Offset(size.width, y(d)), 2f) }
            val pts = (0 until 10).map { i -> Offset(w * i + w / 2, y(eq.bands.getOrElse(i) { 0f })) }
            val path = Path().apply {
                moveTo(pts.first().x, pts.first().y)
                for (i in 1 until pts.size) {
                    val p0 = pts[i - 1]; val p1 = pts[i]
                    val mx = (p0.x + p1.x) / 2
                    cubicTo(mx, p0.y, mx, p1.y, p1.x, p1.y)
                }
            }
            val fill = Path().apply { addPath(path); lineTo(pts.last().x, size.height); lineTo(pts.first().x, size.height); close() }
            drawPath(fill, Brush.verticalGradient(listOf(primary.copy(alpha = 0.35f * alpha), tertiary.copy(alpha = 0.02f))))
            drawPath(path, Brush.horizontalGradient(listOf(primary.copy(alpha = alpha), tertiary.copy(alpha = alpha))), style = Stroke(5f, cap = StrokeCap.Round))
            pts.forEach { drawCircle(primary.copy(alpha = alpha), 10f, it); drawCircle(Color.White, 4.5f, it) }
        }
    }
}

/**
 * Headphone correction (AutoEq), for the sound device Windows plays to: the correction picked for it (its curve and
 * strength), a search of AutoEq's measured headphones, importing a ParametricEQ file, and the corrections kept for
 * other devices (removable while they aren't playing).
 */
@Composable
private fun CorrectionGroup(corrections: HeadphoneCorrections, pickFile: () -> File?) {
    val scope = rememberCoroutineScope()
    val bindings by corrections.bindings.collectAsState()
    var out by remember { mutableStateOf<HeadphoneCorrections.Output?>(null) }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { out = withContext(Dispatchers.IO) { corrections.refreshOutput() } }
    val output = out
    val binding = output?.let { bindings[it.key] }

    Group(tr(R.string.headphone_correction), info = tr(R.string.d_eq_correction_info)) {
        when {
            output == null -> Busy()
            binding == null -> LinkRow(
                tr(R.string.not_corrected, output.name), Modifier.testTag(EqualizerTags.CORRECTION_PICK),
                value = tr(R.string.pick_these_headphones_from_thousands_measured), icon = PrismIcons.Search,
            ) { picking = true }
            else -> {
                Row(
                    Modifier.fillMaxWidth().clickable { picking = true }.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(binding.profile.name, Modifier.testTag(EqualizerTags.CORRECTION_NAME), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${output.name} · ${binding.profile.source.ifBlank { "AutoEq" }}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { corrections.unbind(output.key) }, modifier = Modifier.testTag(EqualizerTags.CORRECTION_REMOVE)) { Text(tr(R.string.remove)) }
                }
                CorrectionCurve(binding.profile, binding.strength, Modifier.fillMaxWidth().height(150.dp).padding(horizontal = 16.dp, vertical = 6.dp))
                SliderRow(tr(R.string.strength), binding.strength, 0f..1f, { "${(it * 100).roundToInt()}%" }) { corrections.setStrength(output.key, it) }
            }
        }
        if (output != null) LinkRow(
            tr(R.string.import_a_parametriceq_file), Modifier.testTag(EqualizerTags.CORRECTION_IMPORT),
            value = tr(R.string.an_autoeq_or_equalizerapo_txt_preamp), action = true,
        ) {
            val file = pickFile() ?: return@LinkRow
            scope.launch {
                val profile = withContext(Dispatchers.IO) {
                    runCatching {
                        val name = file.name.substringBeforeLast('.').removeSuffix(" ParametricEQ").ifBlank { tr(R.string.imported) }
                        EqProfile.parse(name, file.readText(), tr(R.string.imported))
                    }.getOrNull()
                }
                if (profile == null) error = tr(R.string.that_file_has_no_parametriceq_filters)
                else { error = null; corrections.bind(output, profile) }
            }
        }
        error?.let { Text(it, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag(EqualizerTags.CORRECTION_ERROR), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        // Corrections picked for other devices, so they can be removed while those aren't playing.
        bindings.filterKeys { it != output?.key }.forEach { (key, b) ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(b.deviceName, style = MaterialTheme.typography.bodyLarge)
                    Text(b.profile.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { corrections.unbind(key) }) { Text(tr(R.string.remove)) }
            }
        }
    }

    if (picking && output != null) HeadphonePicker(corrections, HeadphoneCorrections.modelOf(output.name), onDismiss = { picking = false }) { entry, done ->
        scope.launch {
            runCatching { corrections.profile(entry) }
                .onSuccess { corrections.bind(output, it); error = null; picking = false }
                .onFailure { error = tr(R.string.couldn_t_get_that_correction, it.message ?: ""); picking = false }
            done()
        }
    }
}

/** Searching AutoEq's index (downloaded the first time, ~1 MB). */
@Composable
private fun HeadphonePicker(
    corrections: HeadphoneCorrections,
    initial: String,
    onDismiss: () -> Unit,
    onPick: (HeadphoneCorrections.Entry, done: () -> Unit) -> Unit,
) {
    var query by remember { mutableStateOf(initial) }
    var results by remember { mutableStateOf<List<HeadphoneCorrections.Entry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var fetching by remember { mutableStateOf<HeadphoneCorrections.Entry?>(null) }
    LaunchedEffect(query) {
        delay(250)
        if (query.isBlank()) { results = emptyList(); return@LaunchedEffect }
        loading = true
        runCatching { corrections.search(query) }
            .onSuccess { results = it; error = null }
            .onFailure { error = tr(R.string.couldn_t_load_autoeq_s_list, it.message ?: "") }
        loading = false
    }
    PrismSheet(onDismiss) { _ ->
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text(tr(R.string.your_headphones), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 10.dp))
            SearchField(query, tr(R.string.search_headphones_e_g_sony_wh), { query = it })
            Spacer(Modifier.height(8.dp))
            when {
                loading -> Busy()
                error != null -> StateLine(error!!)
                query.isNotBlank() && results.isEmpty() -> StateLine(tr(R.string.no_headphones_match_autoeq_only_has, query.trim()))
            }
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(results, key = { it.path.joinToString("/") + it.name }) { e ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = fetching == null) { fetching = e; onPick(e) { fetching = null } }
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(PrismIcons.named("Headphones"), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr(R.string.measured_by, e.by), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** The correction's curve, 20 Hz to 20 kHz on a log scale, ±12 dB, with 0 dB marked (the phone's CorrectionCurve). */
@Composable
private fun CorrectionCurve(profile: EqProfile, strength: Float, modifier: Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val points = remember(profile, strength) {
        (0..120).map { i -> val hz = 20.0 * 1000.0.pow(i / 120.0); hz to profile.responseDb(hz, strength = strength.toDouble()) }
    }
    Canvas(modifier.clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f))) {
        val range = 12f
        fun x(hz: Double) = (log10(hz / 20) / 3).toFloat() * size.width
        fun y(db: Double) = size.height / 2 - (db.toFloat().coerceIn(-range, range) / range) * (size.height / 2 - 8f)
        listOf(-12.0, -6.0, 0.0, 6.0, 12.0).forEach { d -> drawLine(grid.copy(alpha = if (d == 0.0) 0.9f else 0.3f), Offset(0f, y(d)), Offset(size.width, y(d)), 2f) }
        listOf(100.0, 1000.0, 10000.0).forEach { hz -> drawLine(grid.copy(alpha = 0.3f), Offset(x(hz), 0f), Offset(x(hz), size.height), 2f) }
        val path = Path().apply { points.forEachIndexed { i, (hz, db) -> if (i == 0) moveTo(x(hz), y(db)) else lineTo(x(hz), y(db)) } }
        drawPath(path, Brush.horizontalGradient(listOf(primary, primary.copy(alpha = 0.7f))), style = Stroke(5f, cap = StrokeCap.Round))
    }
}

/** A small spinner while something is looked up. */
@Composable
private fun Busy() {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    }
}

/** Windows' file dialog for a ParametricEQ .txt; null when nothing was picked. */
fun pickEqFile(): File? = runCatching {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, tr(R.string.import_a_parametriceq_file), java.awt.FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.endsWith(".txt", true) || name.endsWith(".cfg", true) }
    dialog.isVisible = true
    val name = dialog.file ?: return@runCatching null
    File(dialog.directory, name)
}.getOrNull()
