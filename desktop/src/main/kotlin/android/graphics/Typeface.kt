package android.graphics

import java.io.File

/**
 * Desktop stand-in for the parts of Android's Typeface the shared AppFonts touches when a font file is imported
 * (ui/theme/Tokens.kt). It checks the file the way Android does: Skia must be able to read it as a font.
 */
class Typeface private constructor() {
    class CustomFallbackBuilder(@Suppress("UNUSED_PARAMETER") family: android.graphics.fonts.FontFamily) {
        fun build(): Typeface = Typeface()
    }

    companion object {
        @JvmStatic
        fun createFromFile(file: File): Typeface? =
            runCatching { org.jetbrains.skia.FontMgr.default.makeFromFile(file.absolutePath) }.getOrNull()?.let { Typeface() }
    }
}

/** Desktop stand-in: the desktop lists no installed fonts yet ([android.graphics.fonts.SystemFonts] is empty). */
class Paint {
    var typeface: Typeface? = null
    @Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
    fun hasGlyph(text: String): Boolean = false
}
