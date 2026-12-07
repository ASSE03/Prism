package desktop.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.prism.music.data.db.LyricsDao
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.db.PrismDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The database is from a newer Prism than this one: it is left exactly as it is. */
class DatabaseTooNewException(val file: File, val version: Int) :
    IOException("${file.name} is from a newer Prism (database version $version; this Prism reads up to ${PrismDatabase.VERSION}). Update Prism to open it; nothing was changed.")

/** The file isn't an SQLite database (or isn't one of Prism's). */
class NotADatabaseException(val file: File, why: String) : IOException("${file.name} isn't a Prism database: $why")

/**
 * The desktop's database: the phone's schema (version 13) in one file, `prism.db` in [DesktopPaths.dataDir]. Opened
 * once at start ([open]) and closed at exit. An older file is migrated with the phone's migrations; a newer one is
 * refused before anything opens it, so it stays as it was.
 *
 * [db] can change when a phone's library replaces this one ([replaceWith]): keep this holder, not a DAO taken from
 * [db]. [lyrics] always reaches the current one.
 */
class DesktopDatabase private constructor(val file: File, @Volatile private var room: PrismDatabase) : AutoCloseable {
    val db: PrismDatabase get() = room

    /** The lyric cache (the `lyrics` table), always on the current database. */
    val lyrics: LyricsDao = object : LyricsDao {
        override suspend fun get(songId: String, source: String) = room.lyrics().get(songId, source)
        override suspend fun allFor(songId: String) = room.lyrics().allFor(songId)
        override suspend fun put(e: LyricsEntity) = room.lyrics().put(e)
    }

    /** Whether it holds anything of the listener's (songs, plays, imported plays, tags, transitions, Blends, recognitions). */
    suspend fun hasLibrary(): Boolean = room.desktopLibrary().libraryRows() > 0

    /**
     * Puts [prepared] (a database already migrated to this version and closed, with no -wal beside it) in this one's
     * place. The current file is closed and moved to [keepIn] first and stays there; if the new one doesn't open, the
     * old one is put back. Returns the kept copy. Blocking; nothing else should be writing meanwhile (a write that
     * comes in during the swap fails, as on a closed database).
     */
    @Synchronized
    fun replaceWith(prepared: File, keepIn: File): File {
        require(prepared.isFile) { "nothing to put in place: $prepared" }
        require(!sidecar(prepared, "-wal").exists()) { "the prepared database still has a write-ahead log" }
        keepIn.mkdirs()
        room.close()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val kept = generateSequence(0) { it + 1 }.map { n -> File(keepIn, "prism-$stamp${if (n == 0) "" else "-$n"}.db") }.first { !it.exists() }
        val moved = mutableListOf<Pair<File, File>>()
        try {
            if (file.exists()) moveOrCopy(file, kept).also { moved += file to kept }
            for (s in SIDECARS) {
                val f = sidecar(file, s)
                if (f.exists()) sidecar(kept, s).let { to -> moveOrCopy(f, to); moved += f to to }
            }
            moveOrCopy(prepared, file)
            room = build(file).also { forceOpen(it) }
            return kept
        } catch (e: Throwable) {
            // Back as it was: the new file goes, the old one comes back and is opened again.
            runCatching { room.close() }
            file.delete(); SIDECARS.forEach { sidecar(file, it).delete() }
            moved.forEach { (from, to) -> runCatching { moveOrCopy(to, from) } }
            room = build(file).also { runCatching { forceOpen(it) } }
            throw e
        }
    }

    override fun close() = room.close()

    companion object {
        private val SIDECARS = listOf("-wal", "-shm", "-journal")
        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        /**
         * Opens [file] (made if missing), migrating an older one. Throws [DatabaseTooNewException] for a file from a
         * newer Prism and [NotADatabaseException] for something else, both before anything is written.
         */
        fun open(file: File = DesktopPaths.databaseFile): DesktopDatabase {
            checkVersion(file)
            file.parentFile?.mkdirs()
            val room = build(file)
            try {
                forceOpen(room)
            } catch (e: Throwable) {
                room.close()
                throw e
            }
            return DesktopDatabase(file, room)
        }

        /** Room on the bundled SQLite, with the phone's migrations and none of its fallbacks: nothing is ever wiped. */
        internal fun build(file: File): PrismDatabase =
            Room.databaseBuilder<PrismDatabase>(name = file.absolutePath)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .addMigrations(*PrismDatabase.MIGRATIONS)
                .build()

        /** Room opens (and migrates) on first use: done here, so a problem shows at start and not mid-song. */
        internal fun forceOpen(room: PrismDatabase) {
            runBlocking { room.desktopLibrary().songCount() }
        }

        /** Refuses [file] when it is newer than this Prism reads, or not a database; a missing or empty file is fine. */
        internal fun checkVersion(file: File) {
            val v = versionOf(file) ?: return
            if (v > PrismDatabase.VERSION) throw DatabaseTooNewException(file, v)
        }

        /**
         * The schema version of [file] (SQLite's user_version), without changing it; null when there's no file yet. Read
         * from the header, or, when a write-ahead log beside it may hold a newer one, from a copy of both.
         */
        fun versionOf(file: File): Int? {
            if (!file.exists() || file.length() == 0L) return null
            if (file.length() < 100) throw NotADatabaseException(file, "too short")
            val header = ByteArray(100)
            RandomAccessFile(file, "r").use { it.readFully(header) }
            if (!header.copyOfRange(0, 16).contentEquals(SQLITE_MAGIC)) throw NotADatabaseException(file, "not an SQLite file")
            val wal = sidecar(file, "-wal")
            if (!wal.exists() || wal.length() == 0L) {
                return ((header[60].toInt() and 0xff) shl 24) or ((header[61].toInt() and 0xff) shl 16) or
                    ((header[62].toInt() and 0xff) shl 8) or (header[63].toInt() and 0xff)
            }
            val dir = Files.createTempDirectory("prism-version").toFile()
            try {
                val copy = File(dir, "check.db")
                file.copyTo(copy)
                wal.copyTo(sidecar(copy, "-wal"))
                return userVersion(copy)
            } finally {
                dir.deleteRecursively()
            }
        }

        /** SQLite's user_version of [file], read through the driver (it may fold a write-ahead log in: only for copies). */
        internal fun userVersion(file: File): Int {
            val c = BundledSQLiteDriver().open(file.absolutePath)
            try {
                return c.prepare("PRAGMA user_version").use { s -> if (s.step()) s.getLong(0).toInt() else 0 }
            } finally {
                c.close()
            }
        }

        /** Folds [file]'s write-ahead log into it and leaves it in rollback-journal mode, one self-contained file. */
        internal fun foldLog(file: File) {
            val c = BundledSQLiteDriver().open(file.absolutePath)
            try {
                c.execSQL("PRAGMA wal_checkpoint(TRUNCATE)")
                c.prepare("PRAGMA journal_mode=DELETE").use { it.step() }
            } finally {
                c.close()
            }
        }

        internal fun sidecar(file: File, suffix: String) = File(file.path + suffix)

        private fun moveOrCopy(from: File, to: File) {
            to.parentFile?.mkdirs()
            try {
                Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
                Files.delete(from.toPath())
            }
        }
    }
}
