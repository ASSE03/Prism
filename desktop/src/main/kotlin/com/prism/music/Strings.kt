package com.prism.music

/** Desktop: Prism's English strings, read from the app's strings.xml in the build's resources (spike: English only). */
object Strings {
    private val english: Map<String, String> by lazy {
        val xml = Strings::class.java.getResourceAsStream("/values/strings.xml")?.readBytes()?.decodeToString().orEmpty()
        Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(xml)
            .associate { m -> m.groupValues[1] to m.groupValues[2].replace("\\'", "'").replace("\\\"", "\"").replace("&amp;", "&").trim('"') }
    }
    /** English plurals: each one's forms by quantity ("one", "other"). */
    private val plurals: Map<String, Map<String, String>> by lazy {
        val xml = Strings::class.java.getResourceAsStream("/values/strings.xml")?.readBytes()?.decodeToString().orEmpty()
        val item = Regex("<item quantity=\"(\\w+)\">(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
        Regex("<plurals name=\"([^\"]+)\"[^>]*>(.*?)</plurals>", RegexOption.DOT_MATCHES_ALL).findAll(xml).associate { m ->
            m.groupValues[1] to item.findAll(m.groupValues[2]).associate {
                it.groupValues[1] to it.groupValues[2].replace("\\'", "'").replace("\\\"", "\"").replace("&amp;", "&").trim('"')
            }
        }
    }

    /** The English plural [id] for [n] ("one" or "other"), with [args] put in ([n] itself when none are given). */
    fun plural(id: Int, n: Int, args: Array<out Any?>): String {
        val name = PLURAL_NAMES.getOrNull(id - 0x7f110000) ?: return "$n"
        val forms = plurals[name] ?: return "$n"
        val t = (if (n == 1) forms["one"] else null) ?: forms["other"] ?: return "$n"
        val a: Array<out Any?> = if (args.isEmpty()) arrayOf(n) else args
        return runCatching { String.format(t, *a) }.getOrDefault(t)
    }

    fun get(id: Int, args: Array<out Any?> = emptyArray()): String {
        val name = STRING_NAMES.getOrNull(id - 0x7f100000) ?: return "#$id"
        val t = english[name] ?: name
        return if (args.isEmpty()) t else runCatching { String.format(t, *args) }.getOrDefault(t)
    }
}

fun tr(id: Int): String = Strings.get(id)
fun tr(id: Int, vararg args: Any?): String = Strings.get(id, args)

/** An English plural ("one" or "other"), as the phone's trp; the other languages come with the translations. */
fun trp(id: Int, n: Int, vararg args: Any?): String = Strings.plural(id, n, args)

object BuildConfig {
    const val VERSION_CODE = 90; const val VERSION_NAME = "1.9.0-desktop-spike"; const val DEBUG = true
    /** No Last.fm key on the desktop (the phone reads one from local.properties): its extra genre tags are skipped, as on a phone built without one. */
    const val LASTFM_API_KEY = ""
}
