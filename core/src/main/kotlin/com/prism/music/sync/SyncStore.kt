package com.prism.music.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.TreeMap
import java.util.UUID

/** One local change to write ([SyncStore.write]): [value] null deletes. [after]: a stamp the new one must be above. */
data class Edit(val kind: String, val id: String, val value: String?, val after: Stamp? = null)

/**
 * One device's sync data: the winning change of every item it knows (its own and other devices'), what it has seen
 * from each device, and its clock. Kept in a [SyncStorage] as a snapshot plus an append-only log of frames; each write
 * is one frame, so it lands whole or not at all.
 *
 * - Local edits: [put], [delete], [write] (several in one frame).
 * - Exchange: [hello] → the other side's [batchFor] → [apply] here; then the other way round.
 * - Reading: [get], [live], [scan].
 * - [compact] folds the log into a new snapshot and drops deletion markers older than [TOMBSTONE_KEEP_MS]. It runs by
 *   itself when the log has grown to a quarter of the snapshot (at least [MIN_LOG_BYTES]).
 *
 * Thread-safe (one lock). Open with [open].
 */
class SyncStore private constructor(
    /** This device's id: made once when the store is first opened, kept in the snapshot. */
    val device: String,
    private val storage: SyncStorage,
    private val now: () -> Long,
    maxDriftMs: Long,
) {
    val clock = HybridClock(device, now, null, maxDriftMs)

    private val items = TreeMap<ItemKey, Change>()
    private val seen = HashMap<String, Long>()
    private var snapshotBytes = 0
    private var logBytes = 0

    /**
     * Entry kind → parent kind (`playlist.song` → `playlist`), set by [SyncEngine] from its [ListKind]s: when a parent's
     * deletion marker expires in [compact], its lists' entries and order go with it.
     */
    @Volatile var listParents: Map<String, String> = emptyMap()

    // ------------------------------------------------------------ Reading

    /** What this device has seen from each device (its own count included). */
    @Synchronized fun seen(): VersionVector = HashMap(seen)

    /** The item's winning change (a deletion marker included), or null when this device never heard of it. */
    @Synchronized fun get(kind: String, id: String): Change? = items[ItemKey(kind, id)]

    /** The item's current value, or null when it is deleted or unknown. */
    fun value(kind: String, id: String): String? = get(kind, id)?.value

    /** Every live item of [kind]: id → value. */
    @Synchronized fun live(kind: String): Map<String, String> =
        range(kind, "").mapNotNull { c -> c.value?.let { c.id to it } }.toMap(LinkedHashMap())

    /** Every item of [kind] whose id starts with [idPrefix], deletion markers included, in id order. */
    @Synchronized fun scan(kind: String, idPrefix: String = ""): List<Change> = range(kind, idPrefix).toList()

    /** How many items (deletion markers included) the store holds. */
    @Synchronized fun size(): Int = items.size

    private fun range(kind: String, prefix: String): Collection<Change> =
        items.subMap(ItemKey(kind, prefix), true, ItemKey(kind, prefix + '￿'), true).values

    // ------------------------------------------------------------ Local changes

    /** Records this device's new value for an item; its stamp is above the item's current one and above [after]. */
    fun put(kind: String, id: String, value: String, after: Stamp? = null): Change = write(listOf(Edit(kind, id, value, after))).single()

    /** Records a deletion marker for the item; null (nothing written) when it is already deleted or unknown. */
    @Synchronized fun delete(kind: String, id: String): Change? {
        if (items[ItemKey(kind, id)]?.value == null) return null
        return write(listOf(Edit(kind, id, null))).single()
    }

    /** Records several local changes in one frame (all of them land, or none). */
    @Synchronized fun write(edits: List<Edit>): List<Change> {
        if (edits.isEmpty()) return emptyList()
        var seq = seen[device] ?: 0L
        val made = LinkedHashMap<ItemKey, Change>()
        val out = ArrayList<Change>(edits.size)
        for (e in edits) {
            val key = ItemKey(e.kind, e.id)
            require(validKey(e.kind, e.id)) { "bad item: $key" }
            require(e.value == null || e.value.length <= MAX_VALUE) { "value too long: $key" }
            val current = made[key] ?: items[key]
            val after = listOfNotNull(current?.stamp, e.after).maxOrNull()
            val c = Change(++seq, e.kind, e.id, clock.tickAfter(after), e.value)
            made[key] = c
            out += c
        }
        persist(Frame(out, emptyMap(), clock.last))
        for (c in out) put(c)
        maybeCompact()
        return out
    }

    // ------------------------------------------------------------ Exchange

    /** The first message to another device: what this one has seen. */
    @Synchronized fun hello(): SyncHello = SyncHello(device, HashMap(seen))

    /**
     * The answer to another device's [hello]: every change this one holds that it hasn't seen, by origin and seq. An
     * empty batch (with an empty vector) for a newer protocol than this one knows.
     */
    @Synchronized fun batchFor(hello: SyncHello): SyncBatch {
        if (hello.protocol > SyncHello.PROTOCOL) return SyncBatch(device, emptyList(), emptyMap())
        val missing = items.values.filter { it.seq > (hello.seen[it.origin] ?: 0L) }
            .sortedWith(compareBy<Change>({ it.origin }, { it.seq }))
        return SyncBatch(device, missing, HashMap(seen))
    }

    /**
     * Applies another device's batch, made in answer to this device's own [hello]. All or nothing, and idempotent: a
     * change already held (or beaten) is skipped, so applying the same batch twice changes nothing the second time.
     *
     * [beforeCommit] gets the changes that won (they changed this device's items) while they are already readable here
     * ([get], [live], [scan]) but before anything is written: the app writes them into its own store there. If it
     * throws, the store is put back as it was and nothing is written.
     *
     * Returns the changes that won.
     */
    @Synchronized fun apply(batch: SyncBatch, beforeCommit: (List<Change>) -> Unit = {}): List<Change> {
        if (batch.protocol > SyncHello.PROTOCOL) return emptyList()
        val rolledBack = (batch.seen[device] ?: 0L) > (seen[device] ?: 0L)
        val won = LinkedHashMap<ItemKey, Change>()
        val raise = HashMap<String, Long>()
        for (c in batch.changes) {
            if (!valid(c)) continue
            if (c.seq > (seen[c.origin] ?: 0L) && c.seq > (raise[c.origin] ?: 0L)) raise[c.origin] = c.seq
            if (Merge.wins(c, won[c.key] ?: items[c.key])) won[c.key] = c
        }
        for ((d, n) in batch.seen) if (d.isNotBlank() && d.length <= MAX_DEVICE && n > (seen[d] ?: 0L) && n > (raise[d] ?: 0L)) raise[d] = n
        if (won.isEmpty() && raise.isEmpty()) return emptyList()

        val before = won.keys.associateWith { items[it] }
        val seenBefore = HashMap(seen)
        val changes = won.values.toList()
        for (c in changes) put(c)
        for ((d, n) in raise) seen[d] = maxOf(seen[d] ?: 0L, n)
        try {
            beforeCommit(changes)
        } catch (t: Throwable) {
            for ((k, old) in before) if (old == null) items.remove(k) else items[k] = old
            seen.clear(); seen.putAll(seenBefore)
            throw t
        }
        for (c in changes) clock.receive(c.stamp)
        persist(Frame(changes, raise, clock.last))
        if (rolledBack) reissueOwn()
        maybeCompact()
        return changes
    }

    /**
     * The other side has seen more of this device's changes than this device holds: its sync data went back to an older
     * copy (it must never be restored from a backup, but if it is). Changes it made since could carry numbers the
     * others count as seen, so every item this device's own change still holds is written again, with new numbers.
     */
    private fun reissueOwn() {
        val own = items.values.filter { it.origin == device }
        if (own.isEmpty()) return
        write(own.map { Edit(it.kind, it.id, it.value) })
    }

    // ------------------------------------------------------------ Compaction

    /**
     * Writes a snapshot of everything and empties the log. Deletion markers older than [TOMBSTONE_KEEP_MS] by their
     * stamp are dropped, with the entries and order of lists whose parent such a marker deleted ([listParents]).
     */
    @Synchronized fun compact() {
        val cutoff = now() - TOMBSTONE_KEEP_MS
        val expired = items.values.filter { it.deleted && it.stamp.wall < cutoff }
        if (expired.isNotEmpty()) {
            val goneParents = expired.mapTo(HashSet()) { it.key }
            expired.forEach { items.remove(it.key) }
            for ((entryKind, parentKind) in listParents) {
                for (kind in listOf(entryKind, OrderedLists.orderKind(entryKind))) {
                    val drop = range(kind, "").filter { c ->
                        ItemKey(parentKind, if (kind == entryKind) OrderedLists.listOf(c.id) else c.id) in goneParents
                    }
                    drop.forEach { items.remove(it.key) }
                }
            }
        }
        val bytes = json.encodeToString(Snapshot.serializer(), Snapshot(FORMAT, device, clock.last, HashMap(seen), items.values.toList())).toByteArray()
        storage.writeSnapshot(bytes)
        storage.clearLog()
        snapshotBytes = bytes.size
        logBytes = 0
    }

    private fun maybeCompact() {
        if (logBytes > maxOf(MIN_LOG_BYTES, snapshotBytes / 4)) compact()
    }

    // ------------------------------------------------------------ Inside

    private fun put(c: Change) {
        if (Merge.wins(c, items[c.key])) items[c.key] = c
        if (c.seq > (seen[c.origin] ?: 0L)) seen[c.origin] = c.seq
    }

    private fun persist(frame: Frame) {
        val bytes = Frames.encode(json.encodeToString(Frame.serializer(), frame).toByteArray())
        storage.appendLog(bytes)
        logBytes += bytes.size
    }

    private fun validKey(kind: String, id: String) = kind.isNotEmpty() && kind.length <= MAX_KIND && id.isNotEmpty() && id.length <= MAX_ID

    private fun valid(c: Change) = validKey(c.kind, c.id) && c.seq > 0 && c.stamp.wall >= 0 && c.stamp.counter >= 0 &&
        c.origin.isNotBlank() && c.origin.length <= MAX_DEVICE && (c.value == null || c.value.length <= MAX_VALUE)

    @Serializable
    private class Snapshot(val format: Int, val device: String, val clock: Stamp, val seen: Map<String, Long>, val items: List<Change>)

    @Serializable
    private class Frame(val changes: List<Change>, val seen: Map<String, Long>, val clock: Stamp? = null)

    companion object {
        /** The snapshot's format. A snapshot of a higher one (a newer Prism) isn't opened. */
        const val FORMAT = 1

        /**
         * How long a deletion marker is kept: 400 days. Long enough that a device away for a month (or a year: a PC in
         * a cupboard, a phone kept for summer) still learns of the deletion and doesn't bring the item back; short
         * enough that markers don't pile up forever. A device away for longer may bring back items deleted while it
         * was away: never lose something, at worst see it again.
         */
        const val TOMBSTONE_KEEP_MS = 400L * 24 * 60 * 60 * 1000

        /** The log is folded into the snapshot once it passes a quarter of the snapshot's size, and at least this. */
        const val MIN_LOG_BYTES = 256 * 1024

        const val MAX_KIND = 64
        const val MAX_ID = 512
        const val MAX_DEVICE = 64
        /** The longest value an item may have (a playlist's order, own synced lyrics): 1 MB of text. */
        const val MAX_VALUE = 1_000_000

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /**
         * Opens the store kept in [storage]; a new one is made (with a device id from [newDeviceId]) when there's
         * none. A log cut short at its end is dropped from where it tore, and the store is compacted at once so new
         * frames never follow a torn one.
         *
         * @throws SyncStoreException when the snapshot can't be read or is from a newer Prism. Nothing is changed.
         */
        fun open(
            storage: SyncStorage,
            newDeviceId: () -> String = { UUID.randomUUID().toString() },
            now: () -> Long = System::currentTimeMillis,
            maxDriftMs: Long = HybridClock.MAX_DRIFT_MS,
        ): SyncStore {
            val snapBytes = storage.readSnapshot()
            val snap = snapBytes?.let {
                runCatching { json.decodeFromString(Snapshot.serializer(), it.decodeToString()) }
                    .getOrElse { e -> throw SyncStoreException("the sync snapshot can't be read", e) }
            }
            if (snap != null && snap.format > FORMAT) throw SyncStoreException("the sync snapshot is from a newer Prism (format ${snap.format})")
            val device = snap?.device ?: newDeviceId()
            require(device.isNotBlank() && device.length <= MAX_DEVICE) { "bad device id" }
            val store = SyncStore(device, storage, now, maxDriftMs)
            // The clock as last written (the snapshot's, then each frame's): restored exactly, so it never runs backward.
            var lastClock: Stamp? = snap?.clock
            snap?.items?.forEach { store.items[it.key] = it }
            snap?.seen?.let { store.seen.putAll(it) }
            store.snapshotBytes = snapBytes?.size ?: 0

            val log = Frames.read(storage.readLog())
            for (payload in log.payloads) {
                val frame = runCatching { json.decodeFromString(Frame.serializer(), payload.decodeToString()) }
                    .getOrElse { e -> throw SyncStoreException("a sync log frame can't be read", e) }
                frame.changes.forEach(store::put)
                for ((d, n) in frame.seen) if (n > (store.seen[d] ?: 0L)) store.seen[d] = n
                frame.clock?.let { c -> if (lastClock == null || c > lastClock!!) lastClock = c }
            }
            store.logBytes = log.goodBytes
            lastClock?.let(store.clock::restore)
            if (snap == null || log.torn) store.compact()
            return store
        }
    }
}
