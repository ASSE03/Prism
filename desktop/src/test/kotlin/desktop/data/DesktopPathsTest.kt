package desktop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DesktopPathsTest {
    @Test
    fun theDataFolderIsLocalAppDataPrism() {
        assertEquals(File("C:\\Users\\someone\\AppData\\Local", "Prism"),
            DesktopPaths.resolve(property = null, localAppData = "C:\\Users\\someone\\AppData\\Local", home = "C:\\Users\\someone"))
    }

    @Test
    fun theSystemPropertyWins() {
        assertEquals(File("D:\\elsewhere"), DesktopPaths.resolve(property = "D:\\elsewhere", localAppData = "C:\\x", home = "C:\\y"))
    }

    @Test
    fun withoutLocalAppDataItStaysInTheHomeFolder() {
        assertEquals(File("/home/someone", ".prism"), DesktopPaths.resolve(property = null, localAppData = null, home = "/home/someone"))
    }

    /** The test task points prism.data into the build folder: no test writes to the real one. */
    @Test
    fun testsNeverUseTheRealFolder() {
        val real = System.getenv("LOCALAPPDATA")?.let { File(it, "Prism").canonicalPath }
        val now = DesktopPaths.dataDir.canonicalPath
        assertTrue(now, now.replace('\\', '/').contains("/build/test-data"))
        if (real != null) assertFalse(now.startsWith(real))
        assertEquals(File(DesktopPaths.dataDir, "prism.db"), DesktopPaths.databaseFile)
    }
}
