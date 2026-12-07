package desktop.signin

import com.prism.music.data.prefs.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The sign-in never shows up in text: not in the settings' toString, not printed or logged by the sign-in code. */
class SecretHygieneTest {
    @Test fun theSettingsNeverPrintTheSignIn() {
        val s = AppSettings(cookie = "SAPISID=test-secret-sapisid; SID=test-secret-sid", visitorData = "test-secret-visitor", dataSyncId = "test-secret-sync||", authUser = 1)
        val text = s.toString()
        for (secret in listOf("test-secret", "SAPISID", "SID=")) assertFalse("\"$secret\" in $text", text.contains(secret))
        assertTrue(text.contains("authUser=1"))
        // Still a value class: equality and copies untouched.
        assertEquals(s, s.copy())
    }

    /**
     * The phone's HMsg.SignIn (and its values) prints the cookie in its own toString; the desktop's sign-in code never
     * prints or logs anything, so none of it can end up on the console or in a log.
     */
    @Test fun theSignInCodeNeverPrints() {
        val roots = listOf(File("src/main/kotlin/desktop/signin"), File("src/main/kotlin/desktop/ui/signin"))
        val files = roots.flatMap { r -> r.walkTopDown().filter { it.extension == "kt" }.toList() }
        assertTrue("no sign-in sources found from ${File(".").absolutePath}", files.size >= 8)
        val banned = Regex("""\bprintln\(|\bprint\(|System\.(out|err)|printStackTrace|java\.util\.logging|\bLogger\b|\blog\(""")
        for (f in files) {
            f.readLines().forEachIndexed { i, line ->
                assertFalse("${f.name}:${i + 1} prints: ${line.trim()}", banned.containsMatchIn(line))
            }
        }
    }
}
