package desktop.offline

import android.content.FilePrefs
import com.prism.music.data.local.LocalLossless
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.Decoders
import desktop.player.FileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import java.util.logging.Logger

/** One of the listener's own song files, as last read (its tags, its sound). */
@Serializable
data class LocalTrack(
    val path: String,
    val size: Long,
    val modified: Long,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val durationMs: Long = 0,
    val track: Int = 0,
    val year: String = "",
    val mime: String,
    val sampleRate: Int = 0,
    val bits: Int = 0,
    val kbps: Int = 0,
    val lossless: Boolean = false,
    /** Its cover, taken out of its tags, kept in <data>\local_art (null: none). */
    val art: String? = null,
) {
    val id: String get() = LocalLibrary.idOf(path)

    val song: Song
        get() = Song(
            id = id, title = title,
            artists = artist.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { ArtistRef(it, null) },
            album = album.takeIf { it.isNotBlank() }?.let { AlbumRef(it, null) },
            durationSec = (durationMs / 1000).toInt(),
            thumbnail = art?.let { File(it).toURI().toString() },
        )

    /** The shared matcher's description of the file ([com.prism.music.data.local.OwnFiles]). */
    val forMatching: LocalLossless.Track
        get() = LocalLossless.Track(path, title, artist, durationMs, mime, size, File(path).name, modified / 1000, kbps, sampleRate)
}

/**
 * Local files (B25): the music folders the listener picks, read with Jaudiotagger (LGPL-2.1) for their tags and with
 * Prism's own decoders for anything it can't read; kept in <data>\local_files.json so a start doesn't read them all
 * again (a file is read again when its size or time changes). The folders are watched while Prism runs: a song added,
 * changed or deleted shows within seconds. Ids are `local:` and a hash of the path, so they stay put across starts.
 */
class LocalLibrary(private val dataDir: File, private val scope: CoroutineScope) : AutoCloseable {
    private val indexFile = File(dataDir, "local_files.json")
    private val artDir = File(dataDir, "local_art")
    private val prefs = FilePrefs(File(File(dataDir, "prefs"), "$PREFS.json"))
    private val json = Json { ignoreUnknownKeys = true }

    private val _folders = MutableStateFlow(prefs.getStringSet(KEY_FOLDERS, emptySet()).orEmpty().sorted())
    val folders: StateFlow<List<String>> = _folders

    private val _tracks = MutableStateFlow(readIndex())
    val tracks: StateFlow<List<LocalTrack>> = _tracks

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    /** Files opened from outside (Open with, a drop): playable by id, not part of the folders. */
    private val opened = ConcurrentHashMap<String, LocalTrack>()

    private var watcher: WatchService? = null
    private var watchJob: Job? = null
    private val keys = ConcurrentHashMap<WatchKey, Path>()
    @Volatile private var dirty = false

    init {
        Logger.getLogger("org.jaudiotagger").level = Level.OFF
    }

    fun addFolder(dir: File) {
        val path = dir.absoluteFile.path
        if (path in _folders.value) return
        setFolders(_folders.value + path)
    }

    fun removeFolder(path: String) = setFolders(_folders.value - path)

    private fun setFolders(list: List<String>) {
        _folders.value = list.distinct().sorted()
        prefs.edit().putStringSet(KEY_FOLDERS, _folders.value.toSet()).apply()
        scope.launch(Dispatchers.IO) { scan(); rewatch() }
    }

    /** Starts the watch and a first look at the folders. */
    fun start() {
        scope.launch(Dispatchers.IO) { scan(); rewatch() }
    }

    fun trackOf(id: String): LocalTrack? = _tracks.value.firstOrNull { it.id == id } ?: opened[id]

    fun fileOf(id: String): File? = trackOf(id)?.let { File(it.path) }?.takeIf { it.isFile }

    /**
     * Reads every folder: new and changed files are read, gone ones dropped, the rest kept as they were. One scan at a
     * time; a scan asked for meanwhile runs after it.
     */
    @Synchronized
    fun scan() {
        _scanning.value = true
        try {
            val before = _tracks.value.associateBy { it.path }
            val found = ArrayList<LocalTrack>()
            for (folder in _folders.value) {
                val root = File(folder)
                if (!root.isDirectory) continue
                root.walkTopDown().onEnter { !it.isHidden || it == root }.filter { it.isFile && isAudio(it) }.forEach { f ->
                    val old = before[f.path]
                    found += if (old != null && old.size == f.length() && old.modified == f.lastModified()) old else (read(f) ?: return@forEach)
                }
            }
            val list = found.distinctBy { it.path }.sortedWith(compareBy({ it.albumArtist.ifBlank { it.artist }.lowercase() }, { it.album.lowercase() }, { it.track }, { it.title.lowercase() }))
            _tracks.value = list
            writeIndex(list)
            // Covers of files no longer here go.
            val arts = list.mapNotNull { it.art }.toSet()
            artDir.listFiles()?.filter { it.path !in arts }?.forEach { it.delete() }
        } finally {
            _scanning.value = false
        }
    }

    /** A file given from outside (Open with), read now and playable by its id. */
    fun open(file: File): LocalTrack? {
        val f = file.absoluteFile
        _tracks.value.firstOrNull { it.path == f.path }?.let { return it }
        return read(f)?.also { opened[it.id] = it }
    }

    /** Reads one file: its tags (Jaudiotagger), else its sound alone (Prism's decoders) with its name for a title. */
    fun read(f: File): LocalTrack? {
        val ext = f.extension.lowercase()
        val base = LocalTrack(f.path, f.length(), f.lastModified(), f.nameWithoutExtension, mime = mimeOf(ext))
        val tagged = runCatching { readTags(f, base) }.getOrNull()
        if (tagged != null && tagged.durationMs > 0) return tagged
        // No tags this library knows (Opus, a broken header): the decoder says how long it is.
        return runCatching {
            FileSource(f).use { src ->
                val d = Decoders.open(src, null)
                val ms = if (d.durationFrames > 0) d.durationFrames * 1000 / d.sampleRate else 0
                (tagged ?: base).copy(durationMs = ms, sampleRate = d.sampleRate, bits = (d as? desktop.player.HiResInfo)?.bitsPerSample ?: 0)
            }
        }.getOrElse { if (tagged != null) tagged else null }
    }

    private fun readTags(f: File, base: LocalTrack): LocalTrack {
        val af = org.jaudiotagger.audio.AudioFileIO.read(f)
        val h = af.audioHeader
        val tag = af.tag
        fun field(k: org.jaudiotagger.tag.FieldKey) = runCatching { tag?.getFirst(k).orEmpty().trim() }.getOrDefault("")
        val encoding = runCatching { h.encodingType.orEmpty() }.getOrDefault("")
        val alac = encoding.contains("alac", true) || encoding.contains("apple lossless", true)
        val art = runCatching { tag?.firstArtwork?.binaryData }.getOrNull()?.takeIf { it.isNotEmpty() && it.size < 8 * 1024 * 1024 }?.let { saveArt(base.path, it) }
        return base.copy(
            title = field(org.jaudiotagger.tag.FieldKey.TITLE).ifBlank { base.title },
            artist = field(org.jaudiotagger.tag.FieldKey.ARTIST),
            album = field(org.jaudiotagger.tag.FieldKey.ALBUM),
            albumArtist = field(org.jaudiotagger.tag.FieldKey.ALBUM_ARTIST),
            track = field(org.jaudiotagger.tag.FieldKey.TRACK).substringBefore('/').toIntOrNull() ?: 0,
            year = field(org.jaudiotagger.tag.FieldKey.YEAR),
            durationMs = (runCatching { h.preciseTrackLength }.getOrDefault(0.0) * 1000).toLong(),
            sampleRate = runCatching { h.sampleRateAsNumber }.getOrDefault(0),
            bits = runCatching { h.bitsPerSample }.getOrDefault(0),
            kbps = runCatching { h.bitRateAsNumber.toInt() }.getOrDefault(0),
            lossless = alac || runCatching { h.isLossless }.getOrDefault(false),
            mime = if (alac) "audio/alac" else base.mime,
            art = art,
        )
    }

    private fun saveArt(path: String, bytes: ByteArray): String? = runCatching {
        artDir.mkdirs()
        val f = File(artDir, idOf(path).removePrefix(Song.LOCAL_PREFIX) + ".img")
        if (!f.isFile || f.length() != bytes.size.toLong()) {
            val tmp = File.createTempFile(f.name + ".", ".tmp", artDir)
            try { tmp.writeBytes(bytes); desktop.data.moveIntoPlace(tmp, f) } finally { tmp.delete() }
        }
        f.path
    }.getOrNull()

    // ------------------------------------------------------------------ Watching the folders

    private fun rewatch() {
        watchJob?.cancel()
        runCatching { watcher?.close() }
        keys.clear()
        if (_folders.value.isEmpty()) return
        val w = FileSystems.getDefault().newWatchService().also { watcher = it }
        for (folder in _folders.value) {
            val root = File(folder)
            if (root.isDirectory) root.walkTopDown().filter { it.isDirectory }.forEach { register(w, it.toPath()) }
        }
        watchJob = scope.launch(Dispatchers.IO) {
            // Changes come in bursts (a copy, a tag editor's save): the folders are read once things go quiet.
            launch {
                while (true) {
                    delay(WATCH_SETTLE_MS)
                    if (dirty) { dirty = false; runCatching { scan() } }
                }
            }
            try {
                while (true) {
                    val key = w.take()
                    val dir = keys[key]
                    for (event in key.pollEvents()) {
                        val name = event.context() as? Path ?: continue
                        val child = dir?.resolve(name)
                        if (event.kind() == StandardWatchEventKinds.ENTRY_CREATE && child != null && Files.isDirectory(child)) {
                            child.toFile().walkTopDown().filter { it.isDirectory }.forEach { register(w, it.toPath()) }
                        }
                        dirty = true
                    }
                    if (!key.reset()) keys.remove(key)
                }
            } catch (_: ClosedWatchServiceException) {
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun register(w: WatchService, dir: Path) {
        runCatching {
            keys[dir.register(w, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_DELETE, StandardWatchEventKinds.ENTRY_MODIFY)] = dir
        }
    }

    override fun close() {
        watchJob?.cancel()
        runCatching { watcher?.close() }
    }

    // ------------------------------------------------------------------ The kept list

    private fun readIndex(): List<LocalTrack> =
        runCatching { json.decodeFromString(ListSerializer(LocalTrack.serializer()), indexFile.readText()) }.getOrDefault(emptyList())

    private fun writeIndex(list: List<LocalTrack>) {
        runCatching { desktop.data.writeWhole(indexFile, json.encodeToString(ListSerializer(LocalTrack.serializer()), list)) }
    }

    companion object {
        const val PREFS = "local_folders"
        private const val KEY_FOLDERS = "folders"
        const val WATCH_SETTLE_MS = 1_500L

        /** The kinds of file read: what Prism's decoders play. */
        val EXTENSIONS = setOf("mp3", "m4a", "mp4", "flac", "wav", "ogg", "oga", "opus")

        fun isAudio(f: File) = f.extension.lowercase() in EXTENSIONS

        fun mimeOf(ext: String): String = when (ext.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4" -> "audio/mp4"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "opus" -> "audio/opus"
            else -> "audio/ogg"
        }

        fun idOf(path: String): String {
            val d = MessageDigest.getInstance("SHA-1").digest(File(path).absoluteFile.path.lowercase().toByteArray())
            return Song.LOCAL_PREFIX + d.take(10).joinToString("") { "%02x".format(it) }
        }
    }
}
