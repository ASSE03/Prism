package com.prism.music.sync

import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.SongEntity
import com.prism.music.data.db.SongTagEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.Song
import com.prism.music.playback.together.fromPeer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** The database, as each platform reaches it: one transaction at a time, blocking (the engine's kinds aren't suspending). */
interface SyncDb {
    /** [block] as one transaction (the phone: Room's withTransaction; the desktop: DesktopDatabase.write). */
    fun <T> write(block: suspend (PrismDatabase) -> T): T

    /** One-shot reads. */
    fun <T> read(block: suspend (PrismDatabase) -> T): T
}

/**
 * The sync kinds kept in Prism's database, the same schema on the phone and the desktop: Replay's plays and the tags.
 * Each item carries its song (a YouTube song only, cleaned as one from another device), so the other device can show it
 * even when it has never seen that song.
 */
object DbKinds {
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    /** A play as it travels: the play's own details and its song. The play id is `<songId>@<timestamp>` ([Plays]). */
    @Serializable
    data class SyncPlay(val playedMs: Long, val source: String? = null, val excluded: Boolean = false, val song: Song? = null)

    /** A tag on a song: when it was tagged, and the song. */
    @Serializable
    data class SyncTag(val at: Long, val song: Song? = null)

    /** [e]'s song as it travels, or null for a song that never leaves this device (its own files, a podcast episode). */
    fun songOf(e: SongEntity?): Song? = e?.takeIf { SyncKinds.syncable(it.id) }?.toSong()?.fromPeer()

    private fun clean(s: Song?, id: String): Song? = s?.takeIf { it.id == id }?.fromPeer()

    /** A play's value as [Plays.record] keeps it. */
    fun playValue(e: PlayEventEntity, song: SongEntity?): String =
        json.encodeToString(SyncPlay.serializer(), SyncPlay(e.playedMs, e.source?.take(80), e.excluded, songOf(song)))

    // ------------------------------------------------------------ Plays

    /**
     * Replay plays ([SyncKinds.PLAY]): written as they happen ([record], where the platform writes a play) and once for
     * the history already there ([seed]); never scanned. Another device's play goes into `play_events` unless the same song
     * at the same time is there (BringOver's rule: one play, never two), with its song if this device doesn't know it.
     */
    class PlaysKind(private val db: SyncDb) : RegisterKind {
        override val name = SyncKinds.PLAY
        override fun rows(): Map<String, String>? = null

        override fun applyIncoming(changed: Map<String, String?>) {
            val adds = ArrayList<Pair<PlayEventEntity, Song?>>()
            val gone = ArrayList<Pair<String, Long>>()
            for ((id, v) in changed) {
                val (songId, at) = Plays.parse(id) ?: continue
                if (!SyncKinds.syncable(songId) || at <= 0) continue
                if (v == null) { gone += songId to at; continue }
                val p = runCatching { json.decodeFromString(SyncPlay.serializer(), v) }.getOrNull() ?: continue
                adds += PlayEventEntity(songId = songId, timestamp = at, playedMs = p.playedMs.coerceIn(0, 24 * 3_600_000L), source = p.source?.take(80), excluded = p.excluded) to clean(p.song, songId)
            }
            if (adds.isEmpty() && gone.isEmpty()) return
            db.write { d ->
                val all = adds.map { it.first.timestamp } + gone.map { it.second }
                val held = d.plays().events(all.min(), all.max())
                val have = held.mapTo(HashSet()) { it.songId to it.timestamp }
                val dropIds = held.filter { (it.songId to it.timestamp) in gone.toSet() }.map { it.id }
                if (dropIds.isNotEmpty()) dropIds.chunked(500).forEach { d.plays().deleteByIds(it) }
                for ((e, song) in adds) {
                    if (!have.add(e.songId to e.timestamp)) continue
                    val row = d.songs().get(e.songId)
                    when {
                        row == null && song != null -> d.songs().upsert(song.toEntity().copy(lastPlayed = e.timestamp))
                        row != null && row.lastPlayed < e.timestamp -> d.songs().upsert(row.copy(lastPlayed = e.timestamp))
                    }
                    d.plays().insert(e)
                }
            }
        }
    }

    /**
     * The history already in the database, recorded once as this device's plays (all of it, in a few large writes), so
     * the first sync carries Replay whole. [marker] notes it was done; plays held already are skipped.
     */
    fun seedPlays(store: SyncStore, db: SyncDb, marker: File, chunk: Int = 2_000): Int {
        if (marker.isFile) return 0
        val events = db.read { d -> d.plays().events(0, Long.MAX_VALUE) }.filter { SyncKinds.syncable(it.songId) && it.timestamp > 0 }
        val songs = HashMap<String, SongEntity>()
        events.map { it.songId }.distinct().chunked(500).forEach { ids -> db.read { d -> d.songs().getAll(ids) }.forEach { songs[it.id] = it } }
        var n = 0
        events.distinctBy { it.songId to it.timestamp }.chunked(chunk).forEach { part ->
            val edits = part.mapNotNull { e ->
                val id = Plays.id(e.songId, e.timestamp)
                if (id.length > SyncStore.MAX_ID || store.get(SyncKinds.PLAY, id) != null) null
                else Edit(SyncKinds.PLAY, id, playValue(e, songs[e.songId]))
            }
            n += store.write(edits).size
        }
        marker.parentFile?.mkdirs()
        runCatching { marker.writeText("seeded ${events.size}") }
        return n
    }

    /** A play this device just wrote ([e], of [song]): recorded for the other devices. */
    fun recordPlay(store: SyncStore, e: PlayEventEntity, song: SongEntity?): Change? =
        Plays.record(store, e.songId, e.timestamp, playValue(e, song))

    /** Plays taken out of history here: deletion markers, so they go on the other devices too. */
    fun removePlays(store: SyncStore, events: List<PlayEventEntity>) {
        val edits = events.filter { SyncKinds.syncable(it.songId) }.map { Plays.id(it.songId, it.timestamp) }
            .filter { store.value(SyncKinds.PLAY, it) != null }.distinct().map { Edit(SyncKinds.PLAY, it, null) }
        store.write(edits)
    }

    /** Plays put back here (Undo after removing them): written again, above their deletion markers. */
    fun restorePlays(store: SyncStore, events: List<PlayEventEntity>, songs: Map<String, SongEntity>) {
        val edits = events.filter { SyncKinds.syncable(it.songId) && it.timestamp > 0 }
            .map { Edit(SyncKinds.PLAY, Plays.id(it.songId, it.timestamp), playValue(it, songs[it.songId])) }
        store.write(edits)
    }

    // ------------------------------------------------------------ Tags

    /**
     * Tags on songs ([SyncKinds.TAG], id `<tag>/<songId>`). Only when it was tagged decides whether a tag changed: the
     * song's own details (a fresher cover) don't make a change, so two devices that know a song a little differently
     * don't keep sending it to each other. [store] is the sync store the value is compared with.
     */
    class TagsKind(private val db: SyncDb, private val store: () -> SyncStore?) : RegisterKind {
        override val name = SyncKinds.TAG
        private companion object { const val MAX_TAG = 60 }

        override fun rows(): Map<String, String> {
            val held = LibraryKinds.Held(store(), name)
            val rows = db.read { d -> d.tags().allRows() }.filter { valid(it.tag, it.songId) }
            val out = LinkedHashMap<String, String>()
            val fresh = ArrayList<SongTagEntity>()
            for (r in rows) {
                val id = "${r.tag}/${r.songId}"
                val kept = held.value(id)
                val keptAt = kept?.let { runCatching { json.decodeFromString(SyncTag.serializer(), it) }.getOrNull()?.at }
                if (kept != null && keptAt == r.addedAt) out[id] = kept else fresh += r
            }
            if (fresh.isNotEmpty()) {
                val songs = fresh.map { it.songId }.distinct().chunked(500).flatMap { ids -> db.read { d -> d.songs().getAll(ids) } }.associateBy { it.id }
                for (r in fresh) out["${r.tag}/${r.songId}"] = json.encodeToString(SyncTag.serializer(), SyncTag(r.addedAt, songOf(songs[r.songId])))
            }
            return out
        }

        private fun valid(tag: String, songId: String) =
            tag.isNotBlank() && tag.length <= MAX_TAG && SyncKinds.syncable(songId) && "$tag/$songId".length <= SyncStore.MAX_ID

        override fun applyIncoming(changed: Map<String, String?>) {
            val adds = ArrayList<Pair<SongTagEntity, Song?>>()
            val gone = ArrayList<Pair<String, String>>()
            for ((id, v) in changed) {
                val songId = id.substringAfterLast('/', "")
                val tag = id.substringBeforeLast('/', "")
                if (!valid(tag, songId)) continue
                if (v == null) { gone += tag to songId; continue }
                val t = runCatching { json.decodeFromString(SyncTag.serializer(), v) }.getOrNull() ?: continue
                adds += SongTagEntity(tag, songId, t.at) to clean(t.song, songId)
            }
            if (adds.isEmpty() && gone.isEmpty()) return
            db.write { d ->
                for ((tag, songId) in gone) d.tags().remove(tag, listOf(songId))
                for ((row, song) in adds) if (song != null && d.songs().get(row.songId) == null) d.songs().upsert(song.toEntity())
                // Every tag is kept, its song known here or not (one that isn't shows once the song is), so this device
                // never reads as having taken it off. One tagged again later elsewhere takes the new time.
                val rows = adds.map { it.first }
                for (r in rows) d.tags().remove(r.tag, listOf(r.songId))
                rows.chunked(500).forEach { d.tags().add(it) }
            }
        }
    }
}
