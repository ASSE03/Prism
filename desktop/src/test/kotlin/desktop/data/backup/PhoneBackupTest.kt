package desktop.data.backup

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.SongEntity
import desktop.data.DesktopDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A phone's backup, built here with made-up rows and a made-up sign-in (never a real backup). */
class PhoneBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val work get() = File(tmp.root, "work")

    private fun manifest(app: String = "com.prism.music", format: Int = 2, parts: String? = "\"SETTINGS\",\"HISTORY\",\"ACCOUNTS\"", bring: Boolean = false) =
        """{"format":$format,"app":"$app","versionCode":72,"versionName":"1.8.9.5","createdAt":1,"withDownloads":false,""" +
            """"downloads":[{"id":"x","title":"Made-up download"}],${parts?.let { "\"parts\":[$it]," } ?: ""}"bring":$bring}"""

    private fun zip(vararg entries: Pair<String, ByteArray>): File {
        val f = File(tmp.root, "backup-${System.nanoTime()}.zip")
        ZipOutputStream(f.outputStream()).use { z -> entries.forEach { (name, bytes) -> z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
        return f
    }

    private fun text(name: String, s: String) = name to s.toByteArray()

    /** A phone database at version 13 with a song, two plays and a lyric. */
    private fun phoneDb(): File {
        val f = File(tmp.newFolder(), "prism.db")
        DesktopDatabase.open(f).use { d ->
            runBlocking {
                d.db.songs().upsert(SongEntity("p1", "Made-up phone song", "Phone Artist", "UCp", null, null, 210, null, liked = true, likedAt = 9, primaryArtist = "Phone Artist"))
                d.db.plays().insert(PlayEventEntity(songId = "p1", timestamp = 100, playedMs = 50_000, source = "album"))
                d.db.plays().insert(PlayEventEntity(songId = "p1", timestamp = 200, playedMs = 60_000))
                d.lyrics.put(LyricsEntity("p1", "LRCLIB", true, "[00:01.00] made-up line", 1))
            }
        }
        return f
    }

    /** A phone database at an older version, made from the phone's exported schema. */
    private fun oldPhoneDb(version: Int): File {
        val f = File(tmp.newFolder(), "prism.db")
        MigrationTestHelper(File("../app/schemas").absoluteFile.toPath(), f.toPath(), BundledSQLiteDriver(), PrismDatabase::class)
            .createDatabase(version).apply {
                execSQL("INSERT INTO songs (id, title, artistName, artistId, albumTitle, albumId, durationSec, thumbnail, isVideo, liked, likedAt, lastPlayed, smartDownload) VALUES ('old1', 'Made-up old song', 'Old Artist', NULL, NULL, NULL, 100, NULL, 0, 0, 0, 0, 0)")
                execSQL("INSERT INTO play_events (songId, timestamp, playedMs) VALUES ('old1', 5, 30000)")
                close()
            }
        return f
    }

    private fun backupWith(db: File?, settings: String? = """{"cookie":"s:SAPISID=test; HSID=test","auth_user":"i:1","dark_mode":"b:true","volume_boost":"f:0.5","saved_at":"l:123","ratio":"d:1.5","pins":"S:[\"a\",\"b\"]","weird":"x:1"}""") =
        zip(*listOfNotNull(
            text("prism-backup.json", manifest()),
            settings?.let { text("settings.json", it) },
            db?.let { "databases/prism.db" to it.readBytes() },
            text("shared_prefs/something.xml", "<map/>"),
        ).toTypedArray())

    @Test
    fun readsTheManifestPartsAndSettings() {
        PhoneBackup.read(backupWith(phoneDb()), work).use { b ->
            assertEquals("com.prism.music", b.manifest.app)
            assertEquals("1.8.9.5", b.manifest.versionName)
            assertEquals(setOf(BackupPart.SETTINGS, BackupPart.HISTORY, BackupPart.ACCOUNTS), b.parts)
            assertEquals("SAPISID=test; HSID=test", b.settings["cookie"])
            assertEquals(1, b.settings["auth_user"])
            assertEquals(true, b.settings["dark_mode"])
            assertEquals(0.5f, b.settings["volume_boost"])
            assertEquals(123L, b.settings["saved_at"])
            assertEquals(1.5, b.settings["ratio"])
            assertEquals(setOf("a", "b"), b.settings["pins"])
            assertFalse("weird" in b.settings)
            assertTrue(b.database!!.db.isFile)
            assertNull(b.database!!.wal)
        }
        // Closing deletes what it unpacked.
        assertEquals(emptyList<String>(), work.list()!!.toList())
    }

    @Test
    fun aBackupFromBefore178HoldsEveryPartButDownloads() {
        PhoneBackup.read(zip(text("prism-backup.json", manifest(format = 1, parts = null))), work).use { b ->
            assertEquals(setOf(BackupPart.SETTINGS, BackupPart.LIBRARY, BackupPart.HISTORY, BackupPart.ACCOUNTS), b.parts)
            assertEquals(emptyMap<String, Any>(), b.settings)
            assertNull(b.database)
        }
    }

    @Test
    fun theDatabasesLogFilesComeOutToo() {
        val f = zip(text("prism-backup.json", manifest()), "databases/prism.db" to phoneDb().readBytes(),
            "databases/prism.db-wal" to ByteArray(0), "databases/prism.db-shm" to ByteArray(32))
        PhoneBackup.read(f, work).use { b ->
            assertNotNull(b.database!!.wal)
            assertEquals(32L, b.database!!.shm!!.length())
        }
    }

    @Test
    fun whatIsntAPrismBackupIsRefused() {
        fun refused(f: File, words: String) {
            try {
                PhoneBackup.read(f, work).close()
                fail("read $f")
            } catch (e: PhoneBackupException) {
                assertEquals(words, e.message)
            }
            assertEquals("nothing left unpacked", emptyList<String>(), work.list()?.toList().orEmpty())
        }
        val notPrism = "That file isn't a Prism backup"
        refused(zip(text("prism-backup.json", manifest(app = ""))), notPrism)
        refused(zip(text("prism-backup.json", manifest(bring = true))), notPrism)
        refused(zip(text("readme.txt", "hello")), notPrism)
        refused(zip(text("prism-backup.json", "{not json")), notPrism)
        refused(File(tmp.root, "plain.zip").apply { writeText("not a zip at all") }, notPrism)
        refused(zip(text("prism-backup.json", manifest(format = 3))), "That backup is from a newer Prism; update first")
    }

    /** Entries that try to climb out, or are bigger than they could be, never land anywhere. */
    @Test
    fun theZipIsNotTrusted() {
        val outside = File(tmp.root, "evil.txt")
        val f = zip(text("prism-backup.json", manifest()), text("../evil.txt", "x"), text("databases/../../evil.txt", "x"),
            text("/evil.txt", "x"), "databases/prism.db" to phoneDb().readBytes())
        PhoneBackup.read(f, work).use { b -> assertTrue(b.database!!.db.canonicalPath.startsWith(work.canonicalPath)) }
        assertFalse(outside.exists())
        // An entry over its limit is refused, whatever it says its size is.
        try {
            PhoneBackup.read(backupWith(phoneDb()), work, PhoneBackup.Limits(database = 1024)).close()
            fail("a database over the limit was read")
        } catch (e: PhoneBackupException) {
            assertTrue(e.cause!!.message!!, "over 1024 bytes" in e.cause!!.message!!)
        }
        try {
            PhoneBackup.read(zip(text("prism-backup.json", manifest() + " ".repeat(5000))), work, PhoneBackup.Limits(manifest = 4096)).close()
            fail("a manifest over the limit was read")
        } catch (_: PhoneBackupException) {
        }
        assertEquals(emptyList<String>(), work.list()!!.toList())
    }

    @Test
    fun aPhoneLibraryReplacesAnEmptyDesktopOne() {
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        val kept = File(tmp.root, "kept")
        DesktopDatabase.open(desktopFile).use { desktop ->
            runBlocking { desktop.lyrics.put(LyricsEntity("d1", "LRCLIB", true, "[00:02.00] desktop line", 2)) }
            val result = PhoneBackup.read(backupWith(phoneDb()), work).use { importLibrary(it, desktop, keepIn = kept) }
            result as LibraryImport.Imported
            assertEquals(13, result.fromVersion)
            assertEquals(1, result.songs)
            assertEquals(2, result.plays)
            // The phone's rows are the desktop's now, through the same holder (and its lyric cache).
            runBlocking {
                assertEquals(2, desktop.db.desktopLibrary().playCount())
                assertEquals("Made-up phone song", desktop.db.songs().get("p1")?.title)
                assertEquals("[00:01.00] made-up line", desktop.lyrics.get("p1", "LRCLIB")?.content)
            }
            // The desktop's own file was kept first.
            assertTrue(result.keptCopy.isFile)
            assertEquals(kept.canonicalFile, result.keptCopy.parentFile.canonicalFile)
        }
        // And it all stays after closing.
        DesktopDatabase.open(desktopFile).use { assertEquals(2, runBlocking { it.db.desktopLibrary().playCount() }) }
        assertEquals(emptyList<String>(), work.list()!!.toList())
    }

    @Test
    fun aDesktopWithItsOwnLibraryIsOnlyReplacedWhenAsked() {
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        val kept = File(tmp.root, "kept")
        DesktopDatabase.open(desktopFile).use { desktop ->
            runBlocking {
                desktop.db.songs().upsert(SongEntity("d1", "Made-up desktop song", "Desk", null, null, null, 100, null))
                desktop.db.plays().insert(PlayEventEntity(songId = "d1", timestamp = 1, playedMs = 20_000))
            }
            PhoneBackup.read(backupWith(phoneDb()), work).use { b ->
                assertEquals(LibraryImport.DesktopHasLibrary, importLibrary(b, desktop, keepIn = kept))
                assertEquals("nothing changed", "Made-up desktop song", runBlocking { desktop.db.songs().get("d1") }?.title)
                assertFalse(kept.exists() && kept.list()!!.isNotEmpty())

                val done = importLibrary(b, desktop, replace = true, keepIn = kept) as LibraryImport.Imported
                assertNull(runBlocking { desktop.db.songs().get("d1") })
                // The desktop's library is in the kept copy, whole.
                DesktopDatabase.open(done.keptCopy).use { old ->
                    assertEquals("Made-up desktop song", runBlocking { old.db.songs().get("d1") }?.title)
                }
            }
        }
    }

    @Test
    fun anOlderPhoneDatabaseIsMigratedOnTheWayIn() {
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        DesktopDatabase.open(desktopFile).use { desktop ->
            val result = PhoneBackup.read(backupWith(oldPhoneDb(4)), work).use { importLibrary(it, desktop, keepIn = File(tmp.root, "kept")) }
            assertEquals(4, (result as LibraryImport.Imported).fromVersion)
            runBlocking {
                assertEquals("Old Artist", desktop.db.songs().get("old1")?.primaryArtist)
                assertEquals(1, desktop.db.desktopLibrary().playCount())
            }
        }
        assertEquals(13, DesktopDatabase.versionOf(desktopFile))
    }

    @Test
    fun aNewerPhoneDatabaseIsRefusedAndTheDesktopsStaysAsItWas() {
        val newer = File(tmp.newFolder(), "prism.db")
        BundledSQLiteDriver().open(newer.absolutePath).apply {
            execSQL("CREATE TABLE songs (id TEXT)")
            execSQL("PRAGMA user_version = 14")
            close()
        }
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        DesktopDatabase.open(desktopFile).use { desktop ->
            runBlocking { desktop.lyrics.put(LyricsEntity("d1", "LRCLIB", true, "[00:02.00] desktop line", 2)) }
            PhoneBackup.read(backupWith(newer), work).use { b ->
                try {
                    importLibrary(b, desktop, keepIn = File(tmp.root, "kept"))
                    fail("a version 14 database was brought in")
                } catch (e: PhoneBackupException) {
                    assertEquals("That backup is from a newer Prism; update first", e.message)
                }
                // The backup's own file wasn't touched either.
                assertArrayEquals(newer.readBytes(), b.database!!.db.readBytes())
            }
            assertEquals("[00:02.00] desktop line", runBlocking { desktop.lyrics.get("d1", "LRCLIB") }?.content)
        }
        assertFalse(File(tmp.root, "kept").exists())
    }

    @Test
    fun aBackupWithoutHistoryHasNoLibraryToBringIn() {
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        DesktopDatabase.open(desktopFile).use { desktop ->
            PhoneBackup.read(backupWith(null), work).use { assertEquals(LibraryImport.NoLibraryInBackup, importLibrary(it, desktop)) }
        }
    }

    @Test
    fun aCorruptDatabaseInABackupIsRefused() {
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        val junk = File(tmp.newFolder(), "prism.db").apply { writeBytes(ByteArray(4096) { 7 }) }
        DesktopDatabase.open(desktopFile).use { desktop ->
            PhoneBackup.read(backupWith(junk), work).use { b ->
                try {
                    importLibrary(b, desktop, keepIn = File(tmp.root, "kept"))
                    fail("junk was brought in")
                } catch (e: PhoneBackupException) {
                    assertEquals("That file isn't a Prism backup", e.message)
                }
            }
            assertEquals(0, runBlocking { desktop.db.desktopLibrary().songCount() })
        }
    }
}
