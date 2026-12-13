package desktop.offline

import androidx.compose.runtime.staticCompositionLocalOf
import com.prism.music.R
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.data.DesktopDatabase
import desktop.player.PlayerController
import desktop.player.TrackOpener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/** Offline and your files for the screens (null where this run has none: tests, or no data folder). */
val LocalOffline = staticCompositionLocalOf<Offline?> { null }

/**
 * Offline and your files (milestone 6, B22-B27), put together once in Main: the downloads, the network check, and what
 * the player plays a song from when a file of it is here. The screens reach it through [LocalOffline]; the player
 * through [opener].
 */
class Offline(
    val downloads: DesktopDownloads,
    val network: DesktopNetwork,
    val covers: OfflineCovers,
    /** Playlists kept downloaded (B23); null without the settings to keep them in. */
    val kept: KeptPlaylists? = null,
    private val scope: CoroutineScope? = null,
) : AutoCloseable {
    /** Download on a playlist's page: it stays downloaded (its new songs come down by themselves), or stops. */
    fun keepPlaylist(id: String, keep: Boolean) {
        val k = kept ?: return
        if (!com.prism.music.download.PlaylistDownloads.canKeep(id)) return
        k.set(id, keep)
        if (keep) scope?.launch(Dispatchers.IO) { runCatching { k.sync(com.prism.music.download.PlaylistDownloads.keepKey(id), force = true) } }
    }

    /** The file [song] plays from on this computer, or null for the stream. */
    fun playFile(song: Song): PlayFile? {
        downloads.fileOf(song.id)?.let { f -> return PlayFile(f, FileFetcher.mimeOfExtension(f.extension), tr(R.string.downloaded)) }
        return null
    }

    /** Whether [song] plays without a network (the phone's availableOffline). */
    fun availableOffline(song: Song): Boolean = playFile(song) != null

    /** The player's opener with this computer's files first. */
    fun opener(inner: TrackOpener): TrackOpener = OfflineTrackOpener(inner, ::playFile)

    /** Follows the player: a played song counts as played for the song cache. */
    fun watch(player: PlayerController, scope: CoroutineScope) {
        scope.launch(Dispatchers.Default) {
            player.state.map { it.current?.id to it.playKey }.distinctUntilChanged().collect { (id, _) ->
                if (id != null) downloads.played(id)
            }
        }
    }

    override fun close() {
        downloads.close()
        network.close()
    }

    companion object {
        /**
         * Everything, for this run: downloads kept in [dataDir] (the list) and the folder picked (the files), fetched
         * through [streamHttp] with the player's resolver ([resolver], set once the player exists), recorded in the
         * songs table of [database], with covers kept in `<data>\covers` and lyrics through [lyrics].
         */
        fun create(
            dataDir: File,
            streamHttp: OkHttpClient,
            http: OkHttpClient,
            resolver: () -> com.prism.music.data.stream.StreamResolver?,
            database: DesktopDatabase?,
            lyrics: () -> com.prism.music.data.lyrics.LyricsRepository?,
            scope: CoroutineScope,
            settings: com.prism.music.data.prefs.SettingsRepository? = null,
            /** A playlist's songs, and whether that's all of it (YouTube Music's playlistAll); null when unreadable. */
            readPlaylist: (suspend (String) -> Pair<List<Song>, Boolean>?)? = null,
        ): Offline {
            val covers = OfflineCovers(File(dataDir, "covers"), http)
            OfflineCovers.installed = covers
            val network = DesktopNetwork(scope).also { it.start() }
            val lyricGate = Semaphore(2)
            val downloads = DesktopDownloads(
                dataDir,
                FileFetcher(streamHttp, ResolverSongSource(resolver)),
                scope,
                // The phone's: the song goes in the songs table when it's asked for (a Smart pick flagged so).
                asked = { song, smart ->
                    database?.write { db ->
                        val old = db.songs().get(song.id)
                        db.songs().upsert(song.toEntity(old).copy(smartDownload = smart || old?.smartDownload == true))
                    }
                },
                // Its cover and its lyrics come with it, so both are there offline (the phone's saveCover, ensureLyrics).
                whenDone = { song ->
                    covers.save(song.thumbnail)
                    if (network.isOnline()) lyricGate.withPermit { runCatching { lyrics()?.download(song) } }
                },
                unmarked = { ids -> database?.write { db -> ids.forEach { db.songs().setSmart(it, false) } } },
            )
            // Downloads that failed for want of a network try again when it's back; covers missed then come now.
            scope.launch(Dispatchers.Default) {
                network.online.collect { on ->
                    if (on) {
                        downloads.onlineAgain()
                        downloads.completedSongs().forEach { covers.save(it.thumbnail) }
                    }
                }
            }
            val kept = if (settings != null && readPlaylist != null) KeptPlaylists(
                reads = android.content.FilePrefs(File(File(dataDir, "prefs"), "${KeptPlaylists.PREFS}.json")),
                kept = { settings.current.behavior.keptPlaylists },
                setKept = settings::setKeptPlaylist,
                downloads = downloads,
                readList = readPlaylist,
                mayFetch = network::isOnline,
            ) else null
            // Kept playlists are looked at a little after start, then every quarter hour (each read at most hourly).
            if (kept != null) scope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(20_000)
                while (true) {
                    runCatching { kept.syncAll() }
                    kotlinx.coroutines.delay(15 * 60_000L)
                }
            }
            return Offline(downloads, network, covers, kept, scope)
        }
    }
}

/**
 * Downloaded songs' covers, kept on this computer so they show offline (the phone's ArtworkStore for downloads, #54):
 * one file per cover link, named by the link's hash, read by the image loader before it asks the network
 * ([installed]).
 */
class OfflineCovers(private val dir: File, private val http: OkHttpClient) {
    fun fileFor(url: String?): File? = url?.takeIf { it.startsWith("http") }?.let { File(dir, nameOf(it)) }?.takeIf { it.isFile }

    /** Keeps [url]'s picture (nothing when it's kept already or can't be fetched). Blocking. */
    fun save(url: String?) {
        if (url == null || !url.startsWith("http") || fileFor(url) != null) return
        runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) return
                val bytes = r.body.source().let { src -> src.request(MAX + 1); if (src.buffer.size > MAX) return; src.readByteArray() }
                dir.mkdirs()
                val tmp = File.createTempFile("cover", ".tmp", dir)
                try {
                    tmp.writeBytes(bytes)
                    java.nio.file.Files.move(tmp.toPath(), File(dir, nameOf(url)).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                } finally { tmp.delete() }
            }
        }
    }

    companion object {
        private const val MAX = 4L shl 20

        /** The covers of this run, for the image loader (desktop.ui.components.DesktopImageLoader); none in tests. */
        @Volatile var installed: OfflineCovers? = null

        fun nameOf(url: String): String =
            MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) } + ".img"
    }
}
