package com.prism.music.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap

/**
 * Desktop stand-in for the phone's ui/theme/PrismIcons.kt, as far as the shared settings kit and the settings pages
 * reach for it: Prism's own icons, read from the phone's drawings (the SVG files in design/icons, packed under `icons/prism/` by
 * desktop/build.gradle.kts) the way the phone's GeneratePrismIcons reads them: path, circle and rect, class "f" filled,
 * 1.5-unit lines with round ends on a 24-unit grid. Only Prism's own pack, regular weight, outline (the icon style
 * choices are the phone's for now).
 */
object PrismIcons {
    private val cache = ConcurrentHashMap<String, ImageVector>()

    /** The drawing [name] (`design/icons/<name>.svg`); a missing drawing is a build mistake and fails loudly. */
    fun named(name: String): ImageVector = cache.getOrPut(name) { load(name) }

    val ArrowBack get() = named("ArrowBack")
    val Check get() = named("Check")
    val CheckCircle get() = named("CheckCircle")
    val ChevronDown get() = named("ChevronDown")
    val ChevronRight get() = named("ChevronRight")
    val Close get() = named("Close")
    val Copy get() = named("Copy")
    val Delete get() = named("Delete")
    val Edit get() = named("Edit")
    val Info get() = named("Info")
    val OpenInNew get() = named("OpenInNew")
    val Refresh get() = named("Refresh")
    val Search get() = named("Search")
    val Share get() = named("Share")
    val Undo get() = named("Undo")

    // The settings pages' marks (the phone's SettingsMap).
    val Looks get() = named("Looks")
    val Palette get() = named("Palette")
    val Signature get() = named("Signature")
    val PlayCircle get() = named("PlayCircle")
    val Lyrics get() = named("Lyrics")
    val Home get() = named("Home")
    val Customize get() = named("Customize")
    val PlaylistPlay get() = named("PlaylistPlay")
    val Equalizer get() = named("Equalizer")
    val Touch get() = named("Touch")
    val DownloadCircle get() = named("DownloadCircle")
    val History get() = named("History")
    val Car get() = named("Car")
    val Cast get() = named("Cast")
    val Groups get() = named("Groups")
    val Globe get() = named("Globe")
    val Settings get() = named("Settings")
    // The shared lyrics' strip and source sheet.
    val Song get() = named("Song")
    // Replay (the shared Replay cards, the desktop's Replay page and its story). The phone's filled Replay mark is its
    // outline here (the desktop draws Prism's outline pack only).
    val Replay get() = named("Replay")
    val ReplayFilled get() = named("Replay")
    val Person get() = named("Person")
    val Calendar get() = named("Calendar")
    val Play get() = named("Play")
    val Shuffle get() = named("Shuffle")
    val Download get() = named("Download")
    val PlaylistAdd get() = named("PlaylistAdd")

    private fun num(v: Double): String = java.math.BigDecimal(v).setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    private fun load(name: String): ImageVector {
        val stream = PrismIcons::class.java.getResourceAsStream("/icons/prism/$name.svg") ?: error("No drawing for icon $name in design/icons")
        val root = stream.use { javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }.documentElement
        val baseWidth = root.getAttribute("stroke-width").toDoubleOrNull() ?: 1.5
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = root.getAttribute("data-mirror") == "true")
        val children = root.childNodes
        for (i in 0 until children.length) {
            val el = children.item(i) as? org.w3c.dom.Element ?: continue
            fun a(n: String) = el.getAttribute(n).toDoubleOrNull() ?: 0.0
            val d = when (el.tagName) {
                "path" -> el.getAttribute("d")
                "circle" -> {
                    val (cx, cy, r) = Triple(a("cx"), a("cy"), a("r"))
                    "M ${num(cx + r)} ${num(cy)} A ${num(r)} ${num(r)} 0 1 1 ${num(cx - r)} ${num(cy)} A ${num(r)} ${num(r)} 0 1 1 ${num(cx + r)} ${num(cy)} Z"
                }
                "rect" -> {
                    val (x, y) = a("x") to a("y")
                    val (w, h) = a("width") to a("height")
                    val r = minOf(a("rx"), w / 2, h / 2)
                    if (r <= 0.0) "M ${num(x)} ${num(y)} H ${num(x + w)} V ${num(y + h)} H ${num(x)} Z"
                    else "M ${num(x + r)} ${num(y)} H ${num(x + w - r)} A ${num(r)} ${num(r)} 0 0 1 ${num(x + w)} ${num(y + r)} " +
                        "V ${num(y + h - r)} A ${num(r)} ${num(r)} 0 0 1 ${num(x + w - r)} ${num(y + h)} " +
                        "H ${num(x + r)} A ${num(r)} ${num(r)} 0 0 1 ${num(x)} ${num(y + h - r)} " +
                        "V ${num(y + r)} A ${num(r)} ${num(r)} 0 0 1 ${num(x + r)} ${num(y)} Z"
                }
                else -> continue
            }
            val nodes = addPathNodes(d)
            if (el.getAttribute("class") == "f") {
                b.addPath(nodes, fill = SolidColor(Color.Black))
            } else {
                val width = el.getAttribute("stroke-width").toDoubleOrNull() ?: baseWidth
                b.addPath(
                    nodes, stroke = SolidColor(Color.Black), strokeLineWidth = width.toFloat(),
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }
        return b.build()
    }
}
