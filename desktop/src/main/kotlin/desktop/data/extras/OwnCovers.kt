package desktop.data.extras

import android.content.FilePrefs
import androidx.compose.runtime.mutableStateMapOf
import com.prism.music.data.SongVersions
import com.prism.music.data.model.Song
import java.io.File

/**
 * Pictures the listener picked (the phone's PlaylistCovers, #305 and 1.7.6): a song's or an album's own cover, an artist's
 * own photo, a playlist's cover. Kept on this computer by the phone's keys (`song:<id>`, `album:<id>`, `artist:<id>`, a
 * playlist's id), in [dir] (`<data>\covers`, in backups with the library): either a web address (another version's
 * cover) or a photo picked with Windows' file dialog, kept there as a square JPEG at most [MAX_PX] (the original is never
 * touched). Compose state, so every cover on screen follows a change at once.
 */
class OwnCovers(val dir: File) {
    private val prefs = FilePrefs(File(dir, INDEX))
    private val covers = mutableStateMapOf<String, String>().apply {
        prefs.all.forEach { (k, v) -> (v as? String)?.let { put(k, it) } }
    }

    /** What is kept for [key], as it shows (a photo of ours as a `file:` address), or null. */
    fun custom(key: String): String? = covers[key]?.let(::shown)

    /** [song]'s picture as Prism shows it: the one picked for it, else for its album, else its picked version's, else its own. */
    fun art(song: Song): String? = picked(song) ?: SongVersions.shared?.coverOf(song.id) ?: song.thumbnail

    /** The picture picked for [song] (or its album), if any. */
    fun picked(song: Song): String? =
        if (covers.isEmpty()) null else (covers[songKey(song.id)] ?: song.album?.id?.let { covers[albumKey(it)] })?.let(::shown)

    fun albumArt(id: String, fallback: String?): String? = covers[albumKey(id)]?.let(::shown) ?: fallback
    fun artistArt(id: String, fallback: String?): String? = covers[artistKey(id)]?.let(::shown) ?: fallback
    fun playlistArt(id: String, fallback: String?): String? = covers[id]?.let(::shown) ?: fallback

    /** Another version's cover (a web address) for [key]. */
    fun useImage(key: String, url: String) = put(key, url)

    /** Keeps [photo] (a picture file) for [key], cut to a centered square; false when it isn't a picture. */
    fun usePhoto(key: String, photo: File): Boolean {
        val bytes = runCatching { photo.readBytes() }.getOrNull() ?: return false
        val jpeg = Pictures.squareJpeg(bytes, MAX_PX) ?: return false
        dir.mkdirs()
        // A fresh name each time, so the new picture isn't served from the image cache.
        val file = File(dir, "${safe(key)}-${System.currentTimeMillis()}.jpg")
        if (runCatching { file.writeBytes(jpeg) }.isFailure) return false
        put(key, OWN + file.name)
        return true
    }

    /** Back to its own picture. */
    fun reset(key: String) {
        val old = covers.remove(key) ?: return
        prefs.edit().remove(key).apply()
        deleteIfOurs(old)
    }

    private fun put(key: String, value: String) {
        val old = covers[key]
        covers[key] = value
        prefs.edit().putString(key, value).apply()
        if (old != null && old != value) deleteIfOurs(old)
    }

    /** A kept value as it's drawn: our own photos are kept by file name (a restore on another computer finds them). */
    private fun shown(value: String): String =
        if (value.startsWith(OWN)) "file:" + File(dir, value.removePrefix(OWN)).absolutePath else value

    private fun deleteIfOurs(value: String) {
        if (!value.startsWith(OWN)) return
        val f = File(dir, value.removePrefix(OWN))
        if (f.canonicalFile.parentFile == dir.canonicalFile) f.delete()
    }

    init { shared = this }

    companion object {
        const val MAX_PX = 1200
        private const val INDEX = "covers.json"
        private const val OWN = "own:"

        fun songKey(id: String) = "song:$id"
        fun albumKey(id: String) = "album:$id"
        fun artistKey(id: String) = "artist:$id"

        private fun safe(key: String) = key.replace(Regex("[^A-Za-z0-9_-]"), "_")

        /** This computer's covers, for what draws a song without them at hand (a row, the player bar). */
        @Volatile var shared: OwnCovers? = null
            internal set

        /** Any item's picture: a playlist's, album's or song's picked cover, or an artist's own photo, in place of YouTube's. */
        fun itemArt(item: com.prism.music.data.model.BrowseItem): String? {
            val c = shared
            return when (item) {
                is com.prism.music.data.model.SongItem -> artOf(item.song)
                is com.prism.music.data.model.PlaylistItem -> c?.playlistArt(item.id, item.thumbnail) ?: item.thumbnail
                is com.prism.music.data.model.AlbumItem -> c?.albumArt(item.id, item.thumbnail) ?: item.thumbnail
                is com.prism.music.data.model.ArtistItem -> c?.artistArt(item.id, item.thumbnail) ?: item.thumbnail
                else -> item.thumbnail
            }
        }

        /** [art] for [song], or its own picture with no covers kept. */
        fun artOf(song: Song): String? = shared?.art(song) ?: SongVersions.shared?.coverOf(song.id) ?: song.thumbnail
    }
}

/** A song's picture as Prism shows it (the phone's `Song.art`): the picked cover, its album's, its version's, or its own. */
val Song.art: String? get() = OwnCovers.artOf(this)

/** Pictures picked on this computer, made ready to keep (the phone's Pictures, without Android's Bitmap). */
object Pictures {
    /** [bytes] (a JPEG, PNG, WebP, BMP or GIF) cut to a centered square at most [max] px, as a JPEG; null when it isn't a picture. */
    fun squareJpeg(bytes: ByteArray, max: Int): ByteArray? = runCatching {
        val image = org.jetbrains.skia.Image.makeFromEncoded(bytes)
        val side = minOf(image.width, image.height)
        if (side <= 0) return null
        val out = minOf(side, max)
        val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(out, out)
        val left = (image.width - side) / 2f
        val top = (image.height - side) / 2f
        surface.canvas.drawImageRect(
            image, org.jetbrains.skia.Rect.makeXYWH(left, top, side.toFloat(), side.toFloat()), org.jetbrains.skia.Rect.makeWH(out.toFloat(), out.toFloat()),
            org.jetbrains.skia.SamplingMode.MITCHELL, null, true,
        )
        surface.makeImageSnapshot().encodeToData(org.jetbrains.skia.EncodedImageFormat.JPEG, 90)?.bytes
    }.getOrNull()
}
