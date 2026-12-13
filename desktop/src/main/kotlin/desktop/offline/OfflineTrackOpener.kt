package desktop.offline

import com.prism.music.data.model.Song
import desktop.player.Decoders
import desktop.player.FileSource
import desktop.player.Track
import desktop.player.TrackOpener
import java.io.File

/** A file a song plays from on this computer: a download, the song cache, or one of the listener's own files. */
data class PlayFile(val file: File, val mime: String?, val label: String)

/**
 * The player's opener with files first (B22, B25): a song with a file here plays from it (no network), everything else
 * goes to [inner] (the stream). [fileFor] says which file, if any ([OfflineFiles]). A file that won't open (deleted
 * behind Prism's back, broken) falls back to the stream, as a download whose file is gone does on the phone; a song
 * from the listener's folders ([Song.isLocal]) has no stream, so its error is the player's to show.
 */
class OfflineTrackOpener(private val inner: TrackOpener, private val fileFor: (Song) -> PlayFile?) : TrackOpener {
    override fun open(song: Song, startMs: Long, key: Long): Track {
        val f = runCatching { fileFor(song) }.getOrNull() ?: return inner.open(song, startMs, key)
        return try {
            openFile(f, startMs, key)
        } catch (e: Exception) {
            if (song.isLocal) throw e
            System.err.println("offline: ${song.id}'s file didn't open (${e.message}); streaming it")
            inner.open(song, startMs, key)
        }
    }

    override fun forget(song: Song, refused: Boolean, unavailable: Boolean) = inner.forget(song, refused, unavailable)

    companion object {
        fun openFile(f: PlayFile, startMs: Long, key: Long): Track {
            val src = FileSource(f.file)
            try {
                val dec = Decoders.open(src, f.mime)
                if (startMs > 0) dec.seek(startMs * dec.sampleRate / 1000)
                return Track(key, dec, "${f.label} · ${Decoders.describe(dec)}") { src.close() }
            } catch (e: Exception) {
                src.close()
                throw e
            }
        }
    }
}
