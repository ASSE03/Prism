package desktop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B49: what the installed app registers. Nothing here touches the registry. */
class WindowsRegistrationTest {
    private val exe = "C:\\Users\\Test\\AppData\\Local\\Prism\\Prism.exe"

    @Test fun prismLinksOpenTheInstalledApp() {
        val v = WindowsRegistration.values(exe)
        assertTrue(v.contains(WindowsRegistration.RegValue("HKCU\\Software\\Classes\\prism", "URL Protocol", "")))
        assertTrue(v.contains(WindowsRegistration.RegValue("HKCU\\Software\\Classes\\prism\\shell\\open\\command", null, "\"$exe\" \"%1\"")))
    }

    @Test fun musicTypesOnlyGetPrismInOpenWithNeverTheirDefault() {
        val v = WindowsRegistration.values(exe)
        for (ext in SUPPORTED_AUDIO_EXTENSIONS) {
            assertTrue(ext, v.contains(WindowsRegistration.RegValue("HKCU\\Software\\Classes\\.$ext\\OpenWithProgids", WindowsRegistration.PROG_ID, "")))
            // A type's own default value (its handler) is never written.
            assertFalse(ext, v.any { it.key == "HKCU\\Software\\Classes\\.$ext" })
        }
        // Everything stays under the current user.
        assertTrue(v.all { it.key.startsWith("HKCU\\Software\\Classes\\") })
    }

    @Test fun regArgumentsForDefaultAndNamedValues() {
        assertEquals(listOf("reg", "add", "K", "/ve", "/t", "REG_SZ", "/d", "x", "/f"), WindowsRegistration.addArgs(WindowsRegistration.RegValue("K", null, "x")))
        assertEquals(listOf("reg", "add", "K", "/v", "N", "/t", "REG_SZ", "/d", "", "/f"), WindowsRegistration.addArgs(WindowsRegistration.RegValue("K", "N", "")))
    }

    @Test fun writesOnlyWhenSomethingDiffers() {
        val current = "    (Default)    REG_SZ    \"$exe\" \"%1\""
        assertFalse(WindowsRegistration.needsWrite(current, openWithQuery = "Prism.AudioFile REG_SZ", exe = exe))
        assertTrue(WindowsRegistration.needsWrite("", openWithQuery = "x", exe = exe))
        assertTrue(WindowsRegistration.needsWrite(current.replace("Prism.exe", "Old.exe"), "x", exe))
        assertTrue(WindowsRegistration.needsWrite(current, openWithQuery = null, exe = exe))
    }

    @Test fun aDevelopmentRunRegistersNothing() {
        // Not the installed app (no jpackage.app-path): reg.exe is never run.
        var ran = false
        WindowsRegistration.registerIfInstalled { ran = true; null }
        Thread.sleep(50)
        assertFalse(ran)
    }
}
