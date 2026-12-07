package com.prism.music

/** Desktop: Prism's English strings, read from the app's strings.xml in the build's resources (spike: English only). */
object Strings {
    private val english: Map<String, String> by lazy {
        val xml = Strings::class.java.getResourceAsStream("/values/strings.xml")?.readBytes()?.decodeToString().orEmpty()
        Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(xml)
            .associate { m -> m.groupValues[1] to m.groupValues[2].replace("\\'", "'").replace("\\\"", "\"").replace("&amp;", "&").trim('"') }
    }
    fun get(id: Int, args: Array<out Any?> = emptyArray()): String {
        val name = STRING_NAMES.getOrNull(id - 0x7f100000) ?: return "#$id"
        val t = english[name] ?: name
        return if (args.isEmpty()) t else runCatching { String.format(t, *args) }.getOrDefault(t)
    }
}

fun tr(id: Int): String = Strings.get(id)
fun tr(id: Int, vararg args: Any?): String = Strings.get(id, args)

/** Spike: English plural, "other" form only. */
fun trp(id: Int, n: Int, vararg args: Any?): String = if (args.isEmpty()) "$n" else args.joinToString(" ")

object BuildConfig {
    const val VERSION_CODE = 90; const val VERSION_NAME = "1.9.0-desktop-spike"; const val DEBUG = true
    /** No Last.fm key on the desktop (the phone reads one from local.properties): its extra genre tags are skipped, as on a phone built without one. */
    const val LASTFM_API_KEY = ""
}
