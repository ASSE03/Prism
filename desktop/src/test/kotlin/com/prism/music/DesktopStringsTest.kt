package com.prism.music

import com.prism.music.data.prefs.AppSettings
import desktop.app.WindowCloseAction
import desktop.app.windowCloseAction
import desktop.data.keepPlayingInTray
import desktop.data.setKeepPlayingInTray
import desktop.data.LibraryStrings
import desktop.data.backup.BringLibraryStrings
import desktop.signin.SignInStrings
import desktop.ui.about.AboutStrings
import desktop.ui.chrome.UpdateStrings
import desktop.ui.settings.DesktopWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Tests for 31-language lookup, desktop `d_*` strings, plural rules, formatting args,
 * locale file completeness, and window-close decision from `stop_on_swipe_away`.
 */
class DesktopStringsTest {
    @Test
    fun germanReturnsPhoneTranslationViaTestHookAndProperty() {
        val enSettings = Strings.withLanguage("en") { tr(R.string.settings) }
        val deSettings = Strings.withLanguage("de") { tr(R.string.settings) }
        assertEquals("Settings", enSettings)
        assertEquals("Einstellungen", deSettings)

        // Also verify `-Dprism.lang=de` directly when no test override is set.
        val prevProp = System.getProperty("prism.lang")
        val prevOverride = Strings.currentLanguageOverride()
        try {
            Strings.setLanguageForTest(null)
            System.setProperty("prism.lang", "de")
            assertEquals("Einstellungen", tr(R.string.settings))
        } finally {
            if (prevProp == null) System.clearProperty("prism.lang") else System.setProperty("prism.lang", prevProp)
            Strings.setLanguageForTest(prevOverride)
        }
    }

    @Test
    fun unknownLanguageFallsBackToEnglish() {
        val fallback = Strings.withLanguage("xx-ZZ") { tr(R.string.settings) }
        assertEquals("Settings", fallback)
        assertEquals("en", Strings.withLanguage("xx-ZZ") { Strings.activeLanguageKey() })
    }

    @Test
    fun specialAndroidLocaleFoldersResolve() {
        val enSettings = Strings.withLanguage("en") { tr(R.string.settings) }
        val samples = listOf(
            "fil" to "values-b+fil",
            "tl" to "values-b+fil",
            "id" to "values-in",
            "in" to "values-in",
            "he" to "values-iw",
            "iw" to "values-iw",
            "pt-BR" to "values-pt-rBR",
            "pt-PT" to "values-pt-rPT",
            "zh-CN" to "values-zh-rCN",
            "zh-TW" to "values-zh-rTW",
            "zh-Hant" to "values-zh-rTW",
        )
        for ((tag, expectedFolder) in samples) {
            assertEquals("folder for $tag", expectedFolder, Strings.folderFor(tag))
            val translated = Strings.withLanguage(tag) { tr(R.string.settings) }
            assertTrue("Expected non-blank translation for $tag", translated.isNotBlank())
            assertNotEquals("Expected $tag translation of 'settings' to differ from English", enSettings, translated)
        }
    }

    @Test
    fun desktopIdsResolve() {
        Strings.withLanguage("en") {
            assertEquals("Sidebar & player bar", tr(R.string.d_sidebar_player_bar))
            assertEquals("Sidebar & player bar", DesktopWords.SIDEBAR_PLAYER_BAR)
            assertEquals("Keep playing in the tray", DesktopWords.CLOSE_BUTTON)
            assertEquals("Bring your YouTube Music", SignInStrings.TITLE)
            assertEquals("About Prism", AboutStrings.ABOUT_PRISM)
            assertEquals("Bring your library from your phone", BringLibraryStrings.TITLE)
            assertEquals("Prism %1\$s is out", UpdateStrings.IS_OUT)
            assertEquals("Couldn't sync like: %1\$s", LibraryStrings.COULDNT_SYNC_LIKE)
        }
    }

    @Test
    fun formattingArgsWorkInTranslatedString() {
        val deMin = Strings.withLanguage("de") { tr(R.string.min, 15) }
        val enMin = Strings.withLanguage("en") { tr(R.string.min, 15) }
        assertTrue("German formatted string should contain 15: $deMin", deMin.contains("15"))
        assertTrue("English formatted string should contain 15: $enMin", enMin.contains("15"))
        assertTrue("Formatted string must not leave raw %1\$d: $deMin", !deMin.contains("%1\$d"))

        val deSongs1 = Strings.withLanguage("de") { trp(R.plurals.n_songs, 1) }
        val deSongs5 = Strings.withLanguage("de") { trp(R.plurals.n_songs, 5) }
        assertTrue("German singular should contain 1: $deSongs1", deSongs1.contains("1"))
        assertTrue("German plural should contain 5: $deSongs5", deSongs5.contains("5"))
        assertNotEquals("German singular and plural should differ", deSongs1, deSongs5)
    }

    @Test
    fun everyDesktopIdExistsInEachPresentLocaleFile() {
        val resDir = listOf(File("src/main/resources"), File("desktop/src/main/resources"))
            .firstOrNull { File(it, "values/desktop_strings.xml").isFile }
            ?: error("desktop_strings.xml not found")
        val enFile = File(resDir, "values/desktop_strings.xml")
        val idRegex = Regex("<string name=\"([^\"]+)\"")
        val enIds = idRegex.findAll(enFile.readText()).map { it.groupValues[1] }.toSet()
        assertTrue("Expected desktop strings in English file", enIds.isNotEmpty())
        val badPrefix = enIds.filterNot { it.startsWith("d_") }
        assertTrue("All desktop string ids must start with d_: $badPrefix", badPrefix.isEmpty())

        val localeDirs = resDir.listFiles { f -> f.isDirectory && f.name.startsWith("values-") }.orEmpty()
        for (dir in localeDirs) {
            val file = File(dir, "desktop_strings.xml")
            if (!file.isFile) continue
            val locIds = idRegex.findAll(file.readText()).map { it.groupValues[1] }.toSet()
            val missing = enIds - locIds
            assertTrue("${dir.name}/desktop_strings.xml is missing ids: $missing", missing.isEmpty())
        }
    }

    @Test
    fun closingTheWindowFollowsTheDesktopsOwnKeepPlayingInTray() {
        // The desktop's own "Keep playing in the tray", off by default: closing quits. The phone's swipe-away key plays no part.
        val settings = desktop.test.TestSettings.fresh()
        assertEquals(WindowCloseAction.QUIT, windowCloseAction(settings.keepPlayingInTray))
        settings.setStopOnSwipeAway(true)
        assertEquals("the phone's key doesn't decide", WindowCloseAction.QUIT, windowCloseAction(settings.keepPlayingInTray))
        settings.setKeepPlayingInTray(true)
        assertEquals(WindowCloseAction.HIDE_TO_TRAY, windowCloseAction(settings.keepPlayingInTray))
        settings.setKeepPlayingInTray(false)
        assertEquals(WindowCloseAction.QUIT, windowCloseAction(settings.keepPlayingInTray))
    }
}
