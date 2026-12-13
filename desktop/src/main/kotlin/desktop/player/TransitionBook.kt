package desktop.player

import com.prism.music.data.db.TransitionEntity
import com.prism.music.playback.Transition
import com.prism.music.playback.TransitionStyle
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Mix it yourself's saved transitions (milestone 5, B21), as the phone's TransitionStore keeps them: rows of the
 * database's `transitions` table by playlist ([TransitionEntity], the same columns), so a backup carries them between a
 * phone and a computer either way, and [exportJson] / [importJson] read and write the phone's own file of them
 * (`transitions.json`, `{"rows":[…]}`).
 *
 * The player asks [cached] on its thread: from memory, for the playlist playing (read once when first asked).
 */
class TransitionBook(private val rows: Rows, private val now: () -> Long = System::currentTimeMillis) {
    /** Where the rows live: the database's table ([forDatabase]), or a list in tests. Calls block. */
    interface Rows {
        fun forPlaylist(playlistId: String): List<TransitionEntity>
        fun get(playlistId: String, from: String, to: String): TransitionEntity?
        fun put(e: TransitionEntity)
        fun delete(playlistId: String, from: String, to: String)
        fun used(playlistId: String, from: String, to: String, at: Long) {}
        fun all(): List<TransitionEntity>
    }

    private class Loaded(val playlistId: String, val rows: Map<Pair<String, String>, TransitionEntity>)
    @Volatile private var loaded: Loaded? = null

    /** The transition saved for [from] into [to] in [playlistId], or null (from memory after the playlist's first read). */
    fun cached(playlistId: String, from: String, to: String): Transition? {
        val l = loaded?.takeIf { it.playlistId == playlistId } ?: reload(playlistId)
        return l.rows[from to to]?.let(::toTransition)
    }

    private fun reload(playlistId: String): Loaded {
        val all = ids(playlistId).flatMap { runCatching { rows.forPlaylist(it) }.getOrDefault(emptyList()) }
        return Loaded(playlistId, all.sortedBy { it.changedAt }.associateBy { it.fromId to it.toId }).also { loaded = it }
    }

    fun get(playlistId: String, from: String, to: String): Transition? =
        ids(playlistId).mapNotNull { rows.get(it, from, to) }.maxByOrNull { it.changedAt }?.let(::toTransition)

    /** Saves [t] (a change in the editor: saved at once, as on the phone). */
    @Synchronized
    fun save(playlistId: String, from: String, to: String, t: Transition) {
        val old = rows.get(playlistId, from, to)
        rows.put(TransitionEntity(playlistId, from, to, t.outMs, t.inMs, t.lengthMs, t.style.key, t.snap, now(), old?.usedAt ?: 0))
        if (loaded?.playlistId == playlistId) reload(playlistId)
    }

    /** Back to automatic: the row goes. */
    @Synchronized
    fun reset(playlistId: String, from: String, to: String) {
        for (id in ids(playlistId)) rows.delete(id, from, to)
        if (loaded?.playlistId == playlistId) reload(playlistId)
    }

    /** [from] ran into [to] by its saved transition (the phone's yearly prune leaves it). */
    fun used(playlistId: String, from: String, to: String) = runCatching { rows.used(playlistId, from, to, now()) }

    /** Every saved transition as the phone writes them (its backup's `transitions.json`). */
    fun exportJson(): String = JSON.encodeToString(TransitionsFile.serializer(), TransitionsFile(rows.all()))

    /** The phone's file of transitions read in: each row put in place (a newer one here is kept). How many went in. */
    @Synchronized
    fun importJson(json: String): Int {
        val file = JSON.decodeFromString(TransitionsFile.serializer(), json)
        var n = 0
        for (r in file.rows) {
            val here = rows.get(r.playlistId, r.fromId, r.toId)
            if (here == null || here.changedAt <= r.changedAt) { rows.put(r); n++ }
        }
        loaded = null
        return n
    }

    /** The phone's TransitionsFile: the same field, so the same file. */
    @Serializable
    data class TransitionsFile(val rows: List<TransitionEntity> = emptyList())

    companion object {
        // The phone's own settings (InnerTube.json), so the file it writes and this one are the same.
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        /** A playlist is known by its YouTube id with and without "VL" (the phone keeps either): both are read. */
        fun ids(playlistId: String): List<String> =
            listOf(playlistId, if (playlistId.startsWith("VL")) playlistId.removePrefix("VL") else "VL$playlistId").distinct()

        fun toTransition(e: TransitionEntity) = Transition(e.outMs, e.inMs, e.lengthMs, TransitionStyle.of(e.style), e.snap)

        /** The database's `transitions` table. */
        fun forDatabase(db: desktop.data.DesktopDatabase) = TransitionBook(object : Rows {
            override fun forPlaylist(playlistId: String) = db.read { it.transitions().forPlaylist(playlistId) }
            override fun get(playlistId: String, from: String, to: String) = db.read { it.transitions().get(playlistId, from, to) }
            override fun put(e: TransitionEntity) { db.write { it.transitions().put(e) } }
            override fun delete(playlistId: String, from: String, to: String) { db.write { it.transitions().delete(playlistId, from, to) } }
            override fun used(playlistId: String, from: String, to: String, at: Long) { db.write { it.transitions().used(playlistId, from, to, at) } }
            override fun all() = db.read { it.transitions().all() }
        })
    }
}
