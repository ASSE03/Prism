package com.prism.music.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.TreeMap
import java.util.TreeSet
import java.util.UUID

/** One local change to write ([SyncStore.write]): [value] null deletes. [after]: a stamp the new one must be above. */
data class Edit(val kind: String, val id: String, val value: String?, val after: Stamp? = null)

/**
 * One device's sync data:
 * - the winning change of every item it knows, its own and other devices';
 * - what it has seen from each device;
 * - what its direct peers have seen;
 * - which changes from other devices still have to reach the app ([pending]);
 * - its clock.
 *
 * Kept in a [SyncStorage] as a snapshot plus an append-only log of frames. Each write is one frame, written before
 * anything changes in memory, so it lands whole or not at all.
 *
 * - Local edits: [put], [delete], [write] (several in one frame).
 * - Exchange: [hello] → the other side's [batchFor] → [apply] here; again while the batch says [SyncBatch.more].
 * - Delivery: [apply] marks what won as [pending]; [SyncEngine] hands it to the app, then calls [delivered].
 * - Reading: [get], [live], [scan].
 * - [compact] folds the log into a new snapshot. It runs by itself when the log reaches a quarter of the snapshot (at
 *   least [MIN_LOG_BYTES]). There it drops:
 *   - deletion markers held for [TOMBSTONE_KEEP_MS] that every direct peer has seen;
 *   - devices nobody has heard from for as long.
 * - [device] changes if another device turns out to use the same id (a phone set up from another's backup): see [apply].
 *
 * Thread-safe (one lock). Open with [open].
 */
class SyncStore private constructor(
    device: String,
    private val storage: SyncStorage,
    private val now: () -> Long,
    private val maxDriftMs: Long,
    private val floorMs: Long,
    private val newDeviceId: () -> String,
) {
    /** This device's id: made when the store is first opened, kept in the snapshot, replaced only on a clash. */
    @Volatile var device: String = device
        private set

    @Volatile var clock: HybridClock = HybridClock(device, now, null, maxDriftMs, floorMs)
        private set

    private val items = TreeMap<ItemKey, Change>()
    private val seen = HashMap<String, Long>()
    private val pending = TreeSet<ItemKey>()
    /** When each held deletion marker was first held here (this device's time). */
    private val heldSince = HashMap<ItemKey, Long>()
    /** Direct peers: what each has seen, and when it was last heard from. */
    private val peers = HashMap<String, Peer>()
    /** Per origin device: when this device last got a change made by it. */
    private val heard = HashMap<String, Long>()
    /** Per origin device: its highest-numbered change held here (this device's own included). */
    private val heads = HashMap<String, Head>()
    /** Fingerprints of this device's latest hellos: a batch must answer one of them. */
    private val hellos = ArrayDeque<String>()
    private var snapshotBytes = 0
    private var logBytes = 0
    /** An append failed: no frame may follow before a snapshot replaces the log. */
    private var logSuspect = false
    /** Another device writes under this device's id: take a new one at the end of the exchange. */
    private var clash = false

    /**
     * Entry kind → parent kind (`playlist.song` → `playlist`), set by [SyncEngine] from its [ListKind]s: when a parent's
     * deletion marker expires in [compact], its lists' entries, values and order go with it.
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

    /** Items changed by other devices that the app hasn't confirmed it has ([delivered]). */
    @Synchronized fun pending(): Set<ItemKey> = TreeSet(pending)

    /** The devices this one exchanges with directly. */
    @Synchronized fun peers(): Set<String> = HashSet(peers.keys)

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
        val t = localNow()
        persist(Frame(changes = out, clock = clock.last, at = t))
        for (c in out) hold(c, t)
        maybeCompact()
        return out
    }

    // ------------------------------------------------------------ Exchange

    /** The first message to another device: what this one has seen. A batch must answer one of the latest few. */
    @Synchronized fun hello(): SyncHello {
        val h = SyncHello(device, HashMap(seen))
        hellos.remove(h.fingerprint())
        hellos.addLast(h.fingerprint())
        while (hellos.size > HELLOS_KEPT) hellos.removeFirst()
        return h
    }

    /**
     * One page of the answer to another device's [hello]: changes it hasn't seen, by origin and seq, at most
     * [maxChanges] of them and about [maxBytes] (one change at least). [SyncBatch.more] says whether more remain. An
     * empty batch for a protocol this build doesn't know.
     */
    @Synchronized fun batchFor(hello: SyncHello, maxChanges: Int = PAGE_CHANGES, maxBytes: Int = PAGE_BYTES): SyncBatch {
        val answers = hello.fingerprint()
        if (hello.protocol !in 1..SyncHello.PROTOCOL || hello.seen.size > MAX_SEEN) return SyncBatch(device, emptyList(), emptyMap(), answers = answers)
        if (hello.device != device) peers[hello.device]?.let { peers[hello.device] = Peer(hello.seen, localNow()) }
        val missing = items.values.filter { it.seq > (hello.seen[it.origin] ?: 0L) }
            .sortedWith(compareBy<Change>({ it.origin }, { it.seq }))
        val page = ArrayList<Change>()
        var bytes = 0
        for (c in missing) {
            val size = sizeOf(c)
            if (page.isNotEmpty() && (page.size >= maxChanges || bytes + size > maxBytes)) break
            page += c
            bytes += size
        }
        val more = page.size < missing.size
        val yourHead = heads[hello.device]?.takeIf { it.seq == (hello.seen[hello.device] ?: 0L) }
        return SyncBatch(device, page, if (more) emptyMap() else HashMap(seen), answers = answers, more = more, yourHead = yourHead)
    }

    /**
     * Applies a page of another device's answer to one of this device's latest [hello]s. Idempotent: a change already
     * held (or beaten) is skipped, so the same batch twice changes nothing the second time.
     *
     * The frame is written first; then what won is held here and marked [pending] for the app. If the write fails,
     * nothing changed. Changes of kinds this build doesn't know, and values past this build's own limits (up to
     * [MAX_INCOMING_VALUE]), are kept and passed on.
     *
     * Another device writing under this device's id is detected here. That is a change under this id that this
     * device never made, or a vector that has seen more of this id than this device holds. On the last page this
     * device then takes a new id and writes its items again under it ([device] changes).
     *
     * @throws SyncRefusedException (nothing applied): not an answer to this device's hello, protocol below 1, a
     *   malformed change, or over the limits ([MAX_BATCH_CHANGES], [MAX_SEEN]).
     * @return the changes that won.
     */
    @Synchronized fun apply(batch: SyncBatch): List<Change> {
        if (batch.protocol > SyncHello.PROTOCOL) return emptyList()
        if (batch.protocol < 1) throw SyncRefusedException("protocol ${batch.protocol}")
        if (batch.answers == null || batch.answers !in hellos) throw SyncRefusedException("not an answer to this device's hello")
        if (batch.changes.size > MAX_BATCH_CHANGES || batch.seen.size > MAX_SEEN) throw SyncRefusedException("too many changes or devices")
        if (batch.device.isBlank() || batch.device.length > MAX_DEVICE) throw SyncRefusedException("bad device id")
        batch.changes.firstOrNull { !wellFormed(it) }?.let { throw SyncRefusedException("malformed change: ${it.key} ${it.stamp}") }
        if (batch.seen.any { (d, n) -> d.isBlank() || d.length > MAX_DEVICE || n < 0 }) throw SyncRefusedException("malformed vector")

        val t = localNow()
        val won = LinkedHashMap<ItemKey, Change>()
        val raise = HashMap<String, Long>()
        for (c in batch.changes) {
            if (c.seq > maxOf(seen[c.origin] ?: 0L, raise[c.origin] ?: 0L)) raise[c.origin] = c.seq
            if (c.origin == device && (c.seq > (seen[device] ?: 0L) || (items[c.key] != c && Merge.wins(c, items[c.key])))) clash = true
            if (Merge.wins(c, won[c.key] ?: items[c.key])) won[c.key] = c
        }
        batch.yourHead?.let { h -> heads[device]?.let { mine -> if (mine.seq == h.seq && mine != h) clash = true } }
        if (!batch.more) {
            if ((batch.seen[device] ?: 0L) > (seen[device] ?: 0L)) clash = true
            for ((d, n) in batch.seen) if (n > maxOf(seen[d] ?: 0L, raise[d] ?: 0L)) raise[d] = n
        }
        val peerSeen = if (!batch.more && batch.device != device) HashMap(batch.seen) else null
        val peerChanged = peerSeen != null && peers[batch.device]?.seen != peerSeen
        if (won.isNotEmpty() || raise.isNotEmpty() || peerChanged) {
            val changes = won.values.toList()
            for (c in changes) clock.receive(c.stamp)
            persist(Frame(changes = changes, seen = raise, clock = clock.last, at = t, pending = changes.map { it.key },
                peer = peerSeen?.let { batch.device }, peerSeen = peerSeen))
            for (c in changes) { hold(c, t); pending += c.key }
            for ((d, n) in raise) seen[d] = maxOf(seen[d] ?: 0L, n)
            if (peerSeen != null) peers[batch.device] = Peer(peerSeen, t)
        }
        if (clash && !batch.more) takeNewId()
        maybeCompact()
        return won.values.toList()
    }

    /** The app has these items' current values: they are no longer [pending]. */
    @Synchronized fun delivered(keys: Collection<ItemKey>) {
        val done = keys.filter { it in pending }
        if (done.isEmpty()) return
        persist(Frame(clock = clock.last, at = localNow(), delivered = done))
        pending.removeAll(done.toSet())
        maybeCompact()
    }

    /**
     * This device's id is used by another device too. It takes a new id and writes the items whose winning change
     * carries the old id again under the new one. Their stamps keep their time (the counter moves up by one), so a
     * newer edit from any device still wins over them. Nothing is re-stamped as new.
     *
     * The old id becomes just another device's: its count is forgotten, so peers send everything they hold under it,
     * including what the other device wrote. All of it goes to a snapshot at once.
     */
    private fun takeNewId() {
        clash = false
        val old = device
        var fresh = newDeviceId()
        var tries = 0
        while ((fresh == old || fresh.isBlank() || fresh.length > MAX_DEVICE || fresh in seen) && tries++ < 10) fresh = UUID.randomUUID().toString()
        val mine = items.values.filter { it.origin == old }
        val last = clock.last
        device = fresh
        clock = HybridClock(fresh, now, last.copy(device = fresh), maxDriftMs, floorMs)
        seen.remove(old)
        heads.remove(old)
        hellos.clear()
        var seq = 0L
        for (c in mine) {
            val again = Change(++seq, c.kind, c.id, c.stamp.next(fresh), c.value)
            items[c.key] = again
            heads[fresh] = Head.of(again)
        }
        if (seq > 0) seen[fresh] = seq
        compact()
    }

    // ------------------------------------------------------------ Compaction

    /**
     * Writes a snapshot of everything and empties the log. Before that it drops:
     * - deletion markers held here for [TOMBSTONE_KEEP_MS] that every direct peer heard from in that time has seen,
     *   with the entries, values and order of lists whose parent such a marker deleted ([listParents]);
     * - devices (and peers) nobody has heard from for as long, when no item carries their change.
     * If the snapshot can't be written, the log is kept.
     */
    @Synchronized fun compact() {
        val t = localNow()
        val activePeers = peers.filter { (d, p) -> d != device && t - p.at < TOMBSTONE_KEEP_MS }.values
        val expired = items.values.filter { c ->
            c.deleted && t - (heldSince[c.key] ?: t) >= TOMBSTONE_KEEP_MS &&
                activePeers.all { (it.seen[c.origin] ?: 0L) >= c.seq }
        }
        if (expired.isNotEmpty()) {
            val goneParents = expired.mapTo(HashSet()) { it.key }
            expired.forEach { items.remove(it.key); heldSince.remove(it.key); pending.remove(it.key) }
            for ((entryKind, parentKind) in listParents) {
                for (kind in listOf(entryKind, OrderedLists.valueKind(entryKind), OrderedLists.orderKind(entryKind))) {
                    val drop = range(kind, "").filter { c ->
                        ItemKey(parentKind, if (kind == OrderedLists.orderKind(entryKind)) c.id else OrderedLists.listOf(c.id)) in goneParents
                    }
                    drop.forEach { items.remove(it.key); heldSince.remove(it.key); pending.remove(it.key) }
                }
            }
        }
        val origins = items.values.mapTo(HashSet()) { it.origin }
        val quiet = (seen.keys + heard.keys + peers.keys).filter { d ->
            d != device && d !in origins && t - maxOf(heard[d] ?: 0L, peers[d]?.at ?: 0L) >= TOMBSTONE_KEEP_MS
        }
        quiet.forEach { seen.remove(it); heard.remove(it); peers.remove(it); heads.remove(it) }

        val snap = Snapshot(FORMAT, device, clock.last, HashMap(seen), items.values.toList(), pending.toList(),
            heldSince.mapKeys { keyText(it.key) }, HashMap(peers), HashMap(heard), HashMap(heads))
        val bytes = json.encodeToString(Snapshot.serializer(), snap).toByteArray()
        storage.writeSnapshot(bytes)
        storage.clearLog()
        snapshotBytes = bytes.size
        logBytes = 0
        logSuspect = false
    }

    private fun maybeCompact() {
        if (logBytes > maxOf(MIN_LOG_BYTES, snapshotBytes / 4)) compact()
    }

    // ------------------------------------------------------------ Inside

    private fun localNow() = clock.physical()

    /** Holds [c] if it wins, as a change got at time [t]. */
    private fun hold(c: Change, t: Long) {
        if (Merge.wins(c, items[c.key])) {
            items[c.key] = c
            if (c.deleted) heldSince[c.key] = t else heldSince.remove(c.key)
        }
        if (c.seq > (seen[c.origin] ?: 0L)) seen[c.origin] = c.seq
        if (c.seq >= (heads[c.origin]?.seq ?: 0L)) heads[c.origin] = Head.of(c)
        if (c.origin != device && t > (heard[c.origin] ?: 0L)) heard[c.origin] = t
    }

    /** Appends a frame; after a failed append, a snapshot replaces the log first. Memory changes only after it lands. */
    private fun persist(frame: Frame) {
        val bytes = Frames.encode(json.encodeToString(Frame.serializer(), frame).toByteArray())
        if (logSuspect) compact()
        try {
            storage.appendLog(bytes)
        } catch (t: Throwable) {
            logSuspect = true
            throw t
        }
        logBytes += bytes.size
    }

    private fun sizeOf(c: Change) = c.kind.length + c.id.length + c.stamp.device.length + (c.value?.length ?: 0) + 80

    private fun validKey(kind: String, id: String) = kind.isNotEmpty() && kind.length <= MAX_KIND && id.isNotEmpty() && id.length <= MAX_ID

    /** Structurally sound (any kind; values up to [MAX_INCOMING_VALUE], a newer Prism's limits). */
    private fun wellFormed(c: Change) = c.kind.isNotEmpty() && c.kind.length <= MAX_INCOMING_KEY && c.id.isNotEmpty() &&
        c.id.length <= MAX_INCOMING_KEY && c.seq > 0 && c.stamp.wall >= 0 && c.stamp.counter in 0..HybridClock.MAX_COUNTER &&
        c.origin.isNotBlank() && c.origin.length <= MAX_DEVICE && (c.value == null || c.value.length <= MAX_INCOMING_VALUE)

    @Serializable
    private class Peer(val seen: Map<String, Long>, val at: Long)

    @Serializable
    private class Snapshot(
        val format: Int,
        val device: String,
        val clock: Stamp,
        val seen: Map<String, Long>,
        val items: List<Change>,
        val pending: List<ItemKey> = emptyList(),
        val heldSince: Map<String, Long> = emptyMap(),
        val peers: Map<String, Peer> = emptyMap(),
        val heard: Map<String, Long> = emptyMap(),
        val heads: Map<String, Head> = emptyMap(),
    )

    @Serializable
    private class Frame(
        val changes: List<Change> = emptyList(),
        val seen: Map<String, Long> = emptyMap(),
        val clock: Stamp? = null,
        /** This device's time when the frame was written. */
        val at: Long = 0,
        val pending: List<ItemKey> = emptyList(),
        val delivered: List<ItemKey> = emptyList(),
        val peer: String? = null,
        val peerSeen: Map<String, Long>? = null,
    )

    companion object {
        /** The snapshot's format. A snapshot of a higher one (a newer Prism) isn't opened. */
        const val FORMAT = 1

        /**
         * How long a deletion marker is kept at least: 400 days from when this device got it, and after that until
         * every direct peer heard from in that time has seen it. Long enough that a device away for a month (or a
         * year: a PC in a cupboard, a phone kept for summer) still learns of the deletion and doesn't bring the item
         * back. A device silent for longer stops holding markers back. If it ever returns, it may bring back items
         * deleted while it was away: never lose something, at worst see it again. Devices nobody has heard from for
         * as long are forgotten.
         */
        const val TOMBSTONE_KEEP_MS = 400L * 24 * 60 * 60 * 1000

        /** The log is folded into the snapshot once it passes a quarter of the snapshot's size, and at least this. */
        const val MIN_LOG_BYTES = 256 * 1024

        /** One page of an answer: at most this many changes... */
        const val PAGE_CHANGES = 5_000
        /** ...and about this many bytes (2 MB). */
        const val PAGE_BYTES = 2 * 1024 * 1024
        /** A batch with more changes than this is refused. */
        const val MAX_BATCH_CHANGES = 20_000
        /** A hello or batch naming more devices than this is refused. */
        const val MAX_SEEN = 1_000
        /** How many of this device's latest hellos a batch may answer. */
        const val HELLOS_KEPT = 8

        const val MAX_KIND = 64
        const val MAX_ID = 512
        const val MAX_DEVICE = 64
        /** The longest value this device writes (a playlist's order, own synced lyrics): 1 MB of text. */
        const val MAX_VALUE = 1_000_000
        /** Changes from other devices may be bigger (a newer Prism's limits): kept and passed on up to these. */
        const val MAX_INCOMING_VALUE = 8_000_000
        const val MAX_INCOMING_KEY = 4_096

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        private fun keyText(k: ItemKey) = k.kind + "\u0000" + k.id
        private fun keyOf(text: String) = ItemKey(text.substringBefore('\u0000'), text.substringAfter('\u0000'))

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
            floorMs: Long = HybridClock.FLOOR_MS,
        ): SyncStore {
            val snapBytes = storage.readSnapshot()
            val snap = snapBytes?.let {
                runCatching { json.decodeFromString(Snapshot.serializer(), it.decodeToString()) }
                    .getOrElse { e -> throw SyncStoreException("the sync snapshot can't be read", e) }
            }
            if (snap != null && snap.format > FORMAT) throw SyncStoreException("the sync snapshot is from a newer Prism (format ${snap.format})")
            val device = snap?.device ?: newDeviceId()
            require(device.isNotBlank() && device.length <= MAX_DEVICE) { "bad device id" }
            val store = SyncStore(device, storage, now, maxDriftMs, floorMs, newDeviceId)
            // The clock as last written (the snapshot's, then each frame's): restored exactly, so it never runs backward.
            var lastClock: Stamp? = snap?.clock
            if (snap != null) {
                snap.items.forEach { store.items[it.key] = it }
                store.seen.putAll(snap.seen)
                store.pending.addAll(snap.pending)
                snap.heldSince.forEach { (k, v) -> store.heldSince[keyOf(k)] = v }
                store.peers.putAll(snap.peers)
                store.heard.putAll(snap.heard)
                store.heads.putAll(snap.heads)
            }
            store.snapshotBytes = snapBytes?.size ?: 0

            val log = Frames.read(storage.readLog())
            for (payload in log.payloads) {
                val frame = runCatching { json.decodeFromString(Frame.serializer(), payload.decodeToString()) }
                    .getOrElse { e -> throw SyncStoreException("a sync log frame can't be read", e) }
                frame.changes.forEach { store.hold(it, frame.at) }
                for ((d, n) in frame.seen) if (n > (store.seen[d] ?: 0L)) store.seen[d] = n
                store.pending.addAll(frame.pending)
                store.pending.removeAll(frame.delivered.toSet())
                if (frame.peer != null && frame.peerSeen != null) store.peers[frame.peer] = Peer(frame.peerSeen, frame.at)
                frame.clock?.let { c -> if (lastClock == null || c > lastClock!!) lastClock = c }
            }
            store.logBytes = log.goodBytes
            lastClock?.let(store.clock::restore)
            if (snap == null || log.torn) store.compact()
            return store
        }
    }
}
