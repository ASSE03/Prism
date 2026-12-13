package desktop.offline

import com.prism.music.data.local.EmbeddedLyrics
import com.prism.music.data.local.LyricsTags
import com.prism.music.data.lyrics.Lyrics
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Collections

/**
 * Lyrics in your own files (B27): read out of their tags with the phone's EmbeddedLyrics (FLAC and Ogg comments, MP3's
 * ID3 frames, MP4's ©lyr), and written in with the phone's LyricsTags (FLAC, MP3, M4A). A write goes to a new file
 * beside the old one, is checked to hold exactly the same audio, and only then takes the old one's place in one move,
 * so a crash or a failed check leaves the song as it was.
 */
object FileLyrics {
    private class Read(val stamp: String, val text: String?)
    private val known: MutableMap<String, Read> = Collections.synchronizedMap(object : LinkedHashMap<String, Read>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Read>?) = size > 32
    })

    /** The lyrics stored in [file], or null; read again only when the file changes. */
    fun read(file: File): String? {
        if (!file.isFile) return null
        val stamp = "${file.length()}:${file.lastModified()}"
        known[file.path]?.takeIf { it.stamp == stamp }?.let { return it.text }
        val text = runCatching { RandomAccessFile(file, "r").use { EmbeddedLyrics.read(it.channel) } }.getOrNull()
        known[file.path] = Read(stamp, text)
        return text
    }

    /** Whether lyrics can be written into [file] (FLAC, MP3 or M4A). */
    fun canWrite(file: File, mime: String = ""): Boolean = LyricsTags.kindOf(mime, file.name) != null

    /**
     * Writes [lyrics] into [file] (LRC when they're timed; [words]: each word's time too). False, with the file
     * unchanged, when it can't be done safely.
     */
    fun write(file: File, lyrics: Lyrics, words: Boolean = false): Boolean = writeText(file, LyricsTags.text(lyrics, words))

    fun writeText(file: File, text: String): Boolean {
        val kind = LyricsTags.kindOf("", file.name) ?: return false
        if (!file.isFile || text.isBlank()) return false
        val out = File(file.parentFile, ".${file.name}.prism-lyrics.tmp")
        return try {
            if (!LyricsTags.write(file, out, kind, text)) return false
            // The new file has to hold exactly the old one's audio, or it doesn't go in.
            if (!LyricsTags.audioIntact(file, out, kind)) return false
            Files.move(out.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            known.remove(file.path)
            true
        } catch (e: Exception) {
            System.err.println("lyrics not saved into ${file.name}: $e")
            false
        } finally {
            out.delete()
        }
    }
}
