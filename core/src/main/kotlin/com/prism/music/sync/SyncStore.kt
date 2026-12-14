package com.prism.music.sync

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.util.TreeMap
import java.util.TreeSet
import java.util.UUID

/** One local change to write ([SyncStore.write]): [value] null deletes. [after]: a stamp the new one must be above. */
data class Edit(val kind: String, val id: String, val value: String?, val after: Stamp? = null)

/**
 * The limits a [SyncStore] keeps to, so a broken or hostile peer can't fill a device's memory or stall its sync.
 * Sizes are encoded bytes (UTF-8 after JSON escaping). The defaults are the constants in [SyncStore]; tests pass smaller
 * ones.
 */
data class SyncLimits(
    /** One page of an answer: at most this many changes... */
    val pageChanges: Int = SyncStore.PAGE_CHANGES,
    /** ...and about this many bytes. */
    val pageBytes: Int = SyncStore.PAGE_BYTES,
    /** A page with more changes than this is refused. */
    val maxBatchChanges: Int = SyncStore.MAX_BATCH_CHANGES,
    /** The most devices this one keeps count of: a page that would take it past this is refused. */
    val maxDevices: Int = SyncStore.MAX_SEEN,
    /** The most pages in a row that say "more": past it the exchange is refused (a peer that never ends). */
    val maxPages: Int = SyncStore.MAX_PAGES,
    /** The most the store may hold; a page that would take it past this (after dropping unknown kinds) is refused. */
    val maxStoreBytes: Long = SyncStore.MAX_STORE_BYTES,
    /** The most it keeps of kinds this build doesn't know; the oldest beyond it are dropped. */
    val maxUnknownBytes: Long = SyncStore.MAX_UNKNOWN_BYTES,
    /** A change stamped further ahead of this device's time than this is skipped. */
    val maxFutureMs: Long = SyncStore.MAX_FUTURE_MS,
    /** The least time between two new ids taken on one peer's word. */
    val reidEveryMs: Long = SyncStore.REID_EVERY_MS,
)

/**
 * One device's sync data:
 * - the winning change of every item it knows, its own and other devices';
 * - what it has seen from each device;
 * - what its direct peers have seen;
 * - which changes from other devices still have to reach the app ([pending], each with the item as it was before,
 *   [pendingBase]);
 * - its clock.
 *
 * Kept in a [SyncStorage] as a snapshot (written as a stream) plus an append-only log of frames. Each write is one
 * frame, written before anything changes in memory, so it lands whole or not at all.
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
    /** The limits this store keeps to. */
    val limits: SyncLimits,
) {
    /** This device's id: made when the store is first opened, kept in the snapshot, replaced only on a clash. */
    @Volatile var device: String = device
        private set

    @Volatile var clock: HybridClock = HybridClock(device, now, null, maxDriftMs, floorMs)
        private set

    private val items = TreeMap<ItemKey, Change>()
    private val seen = HashMap<String, Long>()
    /** Pending items, each with its change before the first incoming one that made it pending (null: none). */
    private val pending = TreeMap<ItemKey, Change?>()
    /** When each held deletion marker was first held here (this device's time). */
    private val heldSince = HashMap<ItemKey, Long>()
    /** Direct peers: what each has seen, and when it was last heard from. */
    private val peers = HashMap<String, Peer>()
    /** Per origin device: when this device last got a change made by it. */
    private val heard = HashMap<String, Long>()
    /** Per origin device: its highest-numbered change held here (this device's own included). */
    private val heads = HashMap<String, Head>()
    /** Per peer: when this device last took a new id on its word. */
    private val reidAt = HashMap<String, Long>()
    /** Fingerprints of this device's latest hellos: a batch must answer one of them. */
    private val hellos = ArrayDeque<String>()
    private var snapshotBytes = 0L
    private var logBytes = 0L
    /** Encoded size of all items, and of those of unknown kinds. */
    private var totalBytes = 0L
    private var unknownBytes = 0L
    /** An append failed: no frame may follow before a snapshot replaces the log. */
    private var logSuspect = false
    /**
     * Clash evidence on the pages of the exchange in progress: [proof] when a page carried changes under this id that
     * this device never made (acted on at once), [evidence] for the weaker signs (a vector ahead, a different head),
     * which must repeat on the peer's next exchange ([clashVotes]).
     */
    private var proof = false
    private var evidence = false
    private val clashVotes = HashMap<String, Int>()
    /** Ids retired here (a marker said so) whose old device was this one: take a new id at the end of the exchange. */
    private var retiredMe = false
    /** A new id was due but couldn't be written: tried again at the end of the next exchange. */
    private var reidDue = false
    private var pagesInRow = 0

    /** Changes skipped since the store was opened (malformed, too big, or stamped too far ahead). */
    @Volatile var skipped = 0
        private set

    /**
     * Entry kind → parent kind (`playlist.song` → `playlist`), set by [SyncEngine] from its [ListKind]s: when a parent's
     * deletion marker expires in [compact], its lists' entries, values and order go with it.
     */
    @Volatile var listParents: Map<String, String> = emptyMap()

    /**
     * The item kinds this build's app handles, set by [SyncEngine]. Items of other kinds (from a newer Prism) are kept
     * and passed on within [SyncLimits.maxUnknownBytes]. Null: every kind counts as known.
     */
    @Volatile var knownKinds: Set<String>? = null
        set(value) { synchronized(this) { field = value; recount() } }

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

    /** The encoded size of everything the store holds, in bytes. */
    @Synchronized fun bytes(): Long = totalBytes

    /** Items changed by other devices that the app hasn't confirmed it has ([delivered]). */
    @Synchronized fun pending(): Set<ItemKey> = TreeSet(pending.keys)

    /**
     * A pending item as it was before the first incoming change that made it pending (null: it didn't exist here).
     * [SyncEngine] compares the app's value with it: a different one is a local edit made since, and it wins.
     */
    @Synchronized fun pendingBase(key: ItemKey): Change? = pending[key]

    /** The devices this one exchanges with directly. */
    @Synchronized fun peers(): Set<String> = HashSet(peers.keys)

    /** Device ids retired because two devices used them (each holds a marker). */
    @Synchronized fun retired(): Set<String> = range(RETIRED, "").filter { it.value != null }.mapTo(HashSet()) { it.id }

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
            require(e.value == null || jsonSize(e.value) <= MAX_VALUE) { "value too long: $key" }
            val current = made[key] ?: items[key]
            val after = listOfNotNull(current?.stamp, e.after).maxOrNull()
            val c = Change(++seq, e.kind, e.id, clock.tickAfter(after), e.value)
            made[key] = c
            out += c
        }
        val t = localNow()
        persist(Frame(changes = out, clock = clock.last, at = t))
        for (c in out) hold(c, t)
        afterLanding()
        return out
    }

    // ------------------------------------------------------------ Exchange

    /** The first message to another device: what this one has seen. A batch must answer one of the latest few. */
    @Synchronized fun hello(): SyncHello {
        val h = SyncHello(device, HashMap(seen))
        val f = h.fingerprint()
        hellos.remove(f)
        hellos.addLast(f)
        while (hellos.size > HELLOS_KEPT) hellos.removeFirst()
        return h
    }

    /**
     * One page of the answer to another device's [hello]: changes it hasn't seen, by origin and seq, at most
     * [maxChanges] of them and about [maxBytes] (one change at least). [SyncBatch.more] says whether more remain. An
     * empty batch for a protocol this build doesn't know.
     */
    @Synchronized fun batchFor(hello: SyncHello, maxChanges: Int = limits.pageChanges, maxBytes: Int = limits.pageBytes): SyncBatch {
        val answers = hello.fingerprint()
        if (hello.protocol !in 1..SyncHello.PROTOCOL || hello.seen.size > limits.maxDevices) return SyncBatch(device, emptyList(), emptyMap(), answers = answers)
        if (hello.device != device) peers[hello.device]?.let { peers[hello.device] = Peer(hello.seen, localNow()) }
        val missing = items.values.filter { it.seq > (hello.seen[it.origin] ?: 0L) }
            .sortedWith(compareBy<Change>({ it.origin }, { it.seq }))
        val page = ArrayList<Change>()
        var bytes = 0L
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
     * nothing changed. Once a page has landed, nothing after it (a new id, a compaction) makes this call fail.
     *
     * Kept and passed on: changes of kinds this build doesn't know, within [SyncLimits.maxUnknownBytes] (the oldest
     * beyond it are dropped), and values past this build's own limits up to [MAX_INCOMING_VALUE].
     *
     * Skipped one by one, without stopping the page: changes that are malformed, bigger than that, or stamped more
     * than [SyncLimits.maxFutureMs] ahead.
     *
     * Two devices using this device's id are found here. The signs:
     * - a change under this id that this device never made;
     * - a vector that has seen more of this id than this device holds;
     * - a different latest change under this id ([SyncBatch.yourHead]);
     * - a marker retiring this id.
     * Before acting on the signs:
     * - the same peer must show them on two exchanges in a row (a marker counts at once);
     * - at most one new id is taken per peer per [SyncLimits.reidEveryMs].
     * This device then takes a new id, writes its items again under it, and writes a marker retiring the old one.
     * Every device that gets the marker fetches everything under the old id again. Any other device still using it
     * takes a new id in turn, so nothing written under it is lost.
     *
     * @throws SyncRefusedException (nothing applied) for:
     *   - not an answer to this device's hello;
     *   - protocol below 1;
     *   - over the limits: changes per page, devices, pages in a row, the store's size.
     * @return the changes that won.
     */
    @Synchronized fun apply(batch: SyncBatch): List<Change> {
        if (batch.protocol > SyncHello.PROTOCOL) return emptyList()
        if (batch.protocol < 1) throw SyncRefusedException("protocol ${batch.protocol}")
        if (batch.answers == null || batch.answers !in hellos) throw SyncRefusedException("not an answer to this device's hello")
        if (batch.changes.size > limits.maxBatchChanges || batch.seen.size > limits.maxDevices) throw SyncRefusedException("too many changes or devices")
        if (batch.device.isBlank() || batch.device.length > MAX_DEVICE) throw SyncRefusedException("bad device id")
        if (batch.more && ++pagesInRow > limits.maxPages) { pagesInRow = 0; evidence = false; proof = false; throw SyncRefusedException("more than ${limits.maxPages} pages") }
        val t = localNow()
        val usable = ArrayList<Change>(batch.changes.size)
        for (c in batch.changes) if (wellFormed(c, t)) usable += c else skipped++
        val vector = batch.seen.filter { (d, n) -> d.isNotBlank() && d.length <= MAX_DEVICE && n >= 0 }

        // The devices this one would count after the page: never past the cap.
        val devices = HashSet(seen.keys)
        usable.forEach { devices += it.origin }
        if (!batch.more) devices += vector.keys
        if (devices.size > limits.maxDevices) { if (!batch.more) pagesInRow = 0; throw SyncRefusedException("too many devices") }

        val won = LinkedHashMap<ItemKey, Change>()
        val raise = HashMap<String, Long>()
        for (c in usable) {
            if (c.seq > maxOf(seen[c.origin] ?: 0L, raise[c.origin] ?: 0L)) raise[c.origin] = c.seq
            if (c.origin == device && (c.seq > (seen[device] ?: 0L) || (items[c.key] != c && Merge.wins(c, items[c.key])))) proof = true
            if (Merge.wins(c, won[c.key] ?: items[c.key])) won[c.key] = c
        }
        batch.yourHead?.let { h -> heads[device]?.let { mine -> if (mine.seq == h.seq && mine != h) evidence = true } }
        // Ids retired here are fetched whole again: their counts come only from changes, never from vectors.
        val retired = retired() + won.values.filter { it.kind == RETIRED && it.value != null }.map { it.id }
        if (!batch.more) {
            if ((vector[device] ?: 0L) > (seen[device] ?: 0L)) evidence = true
            for ((d, n) in vector) if (d !in retired && n > maxOf(seen[d] ?: 0L, raise[d] ?: 0L)) raise[d] = n
        }

        // Room: unknown kinds beyond their cap go, oldest first; past the store's cap the page is refused.
        val replaced = won.keys.sumOf { k -> items[k]?.let(::sizeOf) ?: 0L }
        val adding = won.values.sumOf(::sizeOf)
        val unknownAdding = won.values.filter { isUnknown(it.kind) }.sumOf(::sizeOf) -
            won.keys.filter { isUnknown(it.kind) }.sumOf { k -> items[k]?.let(::sizeOf) ?: 0L }
        val dropped = oldestUnknown(unknownBytes + unknownAdding - limits.maxUnknownBytes, won.keys)
        val droppedBytes = dropped.sumOf { items[it]?.let(::sizeOf) ?: 0L }
        val keptWon = won.filterKeys { it !in dropped }
        if (totalBytes - replaced + adding - droppedBytes > limits.maxStoreBytes) {
            if (!batch.more) pagesInRow = 0
            throw SyncRefusedException("the sync store is full (${limits.maxStoreBytes} bytes)")
        }

        val peerSeen = if (!batch.more && batch.device != device) HashMap(vector) else null
        val peerChanged = peerSeen != null && peers[batch.device]?.seen != peerSeen
        val changes = keptWon.values.toList()
        if (changes.isNotEmpty() || raise.isNotEmpty() || peerChanged || dropped.isNotEmpty()) {
            for (c in changes) clock.receive(c.stamp)
            val bases = changes.filter { needsDelivery(it.kind) && it.key !in pending }.map { Based(it.key, items[it.key]) }
            persist(Frame(changes = changes, seen = raise, clock = clock.last, at = t, bases = bases,
                peer = peerSeen?.let { batch.device }, peerSeen = peerSeen, dropped = dropped.toList()))
            dropped.forEach(::forget)
            for (b in bases) pending[b.key] = b.base
            for (c in changes) hold(c, t)
            for ((d, n) in raise) seen[d] = maxOf(seen[d] ?: 0L, n)
            retireFrom(changes)
            if (peerSeen != null) peers[batch.device] = Peer(peerSeen, t)
        }
        if (!batch.more) {
            pagesInRow = 0
            val votes = if (evidence) (clashVotes[batch.device] ?: 0) + 1 else 0
            val due = reidDue || retiredMe || proof || votes >= 2
            evidence = false
            proof = false
            clashVotes[batch.device] = votes
            if (due && t - (reidAt[batch.device] ?: Long.MIN_VALUE / 2) >= limits.reidEveryMs) {
                // The page has landed: a new id that can't be written now is tried again on the next exchange.
                reidDue = runCatching { takeNewId(batch.device, t) }.isFailure
            }
        }
        afterLanding()
        return changes
    }

    /** The app has these items' current values: they are no longer [pending]. */
    @Synchronized fun delivered(keys: Collection<ItemKey>) {
        val done = keys.filter { it in pending }.distinct()
        if (done.isEmpty()) return
        persist(Frame(clock = clock.last, at = localNow(), delivered = done))
        done.forEach { pending.remove(it) }
        afterLanding()
    }

    /**
     * This device's id is used by another device too. Takes a new id and writes again, under it, the items whose
     * winning change carries the old id. Their stamps keep their time (the counter moves up by one), so a newer edit
     * from any device still wins over them. Writes a marker retiring the old id ([RETIRED]). The old id becomes just
     * another device's, retired: its count is forgotten, so this device fetches everything written under it again.
     *
     * Written durably first, as a snapshot of the new state; memory and [device] change only after it landed.
     */
    private fun takeNewId(peer: String, t: Long) {
        val old = device
        var fresh = newDeviceId()
        var tries = 0
        while ((fresh == old || fresh.isBlank() || fresh.length > MAX_DEVICE || fresh in seen) && tries++ < 10) fresh = UUID.randomUUID().toString()
        val newClock = HybridClock(fresh, now, clock.last.copy(device = fresh), maxDriftMs, floorMs)
        val newItems = TreeMap(items)
        val newHeads = HashMap(heads).apply { remove(old) }
        var seq = 0L
        for (c in items.values) if (c.origin == old) {
            val again = Change(++seq, c.kind, c.id, c.stamp.next(fresh), c.value)
            newItems[c.key] = again
            newHeads[fresh] = Head.of(again)
        }
        val marker = Change(++seq, RETIRED, old, newClock.tickAfter(items[ItemKey(RETIRED, old)]?.stamp), "1")
        newItems[marker.key] = marker
        newHeads[fresh] = Head.of(marker)
        val newSeen = HashMap(seen).apply { remove(old); put(fresh, seq) }
        val newReid = HashMap(reidAt).apply { put(peer, t) }
        writeSnapshot(Snapshot(FORMAT, fresh, newClock.last, newSeen, newItems.values.toList(), pendingList(), heldList(),
            HashMap(peers), HashMap(heard), newHeads, newReid))
        runCatching { storage.clearLog() }.onFailure { logSuspect = true }
        // Landed: now memory.
        device = fresh
        clock = newClock
        items.clear(); items.putAll(newItems)
        seen.clear(); seen.putAll(newSeen)
        heads.clear(); heads.putAll(newHeads)
        reidAt[peer] = t
        clashVotes.clear()
        retiredMe = false
        reidDue = false
        hellos.clear()
        logBytes = 0
        recount()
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
            expired.forEach { forget(it.key) }
            for ((entryKind, parentKind) in listParents) {
                for (kind in listOf(entryKind, OrderedLists.valueKind(entryKind), OrderedLists.orderKind(entryKind))) {
                    val drop = range(kind, "").filter { c ->
                        ItemKey(parentKind, if (kind == OrderedLists.orderKind(entryKind)) c.id else OrderedLists.listOf(c.id)) in goneParents
                    }.map { it.key }
                    drop.forEach(::forget)
                }
            }
        }
        val origins = items.values.mapTo(HashSet()) { it.origin }
        val quiet = (seen.keys + heard.keys + peers.keys).filter { d ->
            d != device && d !in origins && t - maxOf(heard[d] ?: 0L, peers[d]?.at ?: 0L) >= TOMBSTONE_KEEP_MS
        }
        quiet.forEach { seen.remove(it); heard.remove(it); peers.remove(it); heads.remove(it); reidAt.remove(it) }

        writeSnapshot(Snapshot(FORMAT, device, clock.last, HashMap(seen), items.values.toList(), pendingList(), heldList(),
            HashMap(peers), HashMap(heard), HashMap(heads), HashMap(reidAt)))
        storage.clearLog()
        logBytes = 0
        logSuspect = false
    }

    /** After a frame landed: fold the log if it's grown. A failure here never fails what already landed. */
    private fun afterLanding() {
        if (logBytes > maxOf(MIN_LOG_BYTES.toLong(), snapshotBytes / 4)) runCatching { compact() }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun writeSnapshot(snap: Snapshot) {
        var written = 0L
        storage.writeSnapshotStream { out ->
            val counting = object : java.io.FilterOutputStream(out) {
                override fun write(b: Int) { out.write(b); written++ }
                override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); written += len }
            }
            json.encodeToStream(Snapshot.serializer(), snap, counting)
            counting.flush()
        }
        snapshotBytes = written
    }

    // ------------------------------------------------------------ Inside

    private fun localNow() = clock.physical()

    private fun pendingList() = pending.map { (k, b) -> Based(k, b) }
    private fun heldList() = heldSince.map { (k, v) -> Held(k, v) }

    /** Kinds the app is handed: not this store's own ([RETIRED]); those it doesn't know stay pending until one does. */
    private fun needsDelivery(kind: String) = !kind.startsWith(INTERNAL)

    private fun isUnknown(kind: String): Boolean {
        val known = knownKinds ?: return false
        return !kind.startsWith(INTERNAL) && kind !in known
    }

    /** The oldest items of unknown kinds (by stamp) adding up to at least [over] bytes, never one of [keep]. */
    private fun oldestUnknown(over: Long, keep: Set<ItemKey>): Set<ItemKey> {
        if (over <= 0) return emptySet()
        val out = LinkedHashSet<ItemKey>()
        var freed = 0L
        for (c in items.values.filter { isUnknown(it.kind) && it.key !in keep }.sortedBy { it.stamp }) {
            if (freed >= over) break
            out += c.key
            freed += sizeOf(c)
        }
        return out
    }

    /** Holds [c] if it wins, as a change got at time [t]. */
    private fun hold(c: Change, t: Long) {
        if (Merge.wins(c, items[c.key])) {
            setItem(c.key, c)
            if (c.deleted) heldSince[c.key] = t else heldSince.remove(c.key)
        }
        if (c.seq > (seen[c.origin] ?: 0L)) seen[c.origin] = c.seq
        if (c.seq >= (heads[c.origin]?.seq ?: 0L)) heads[c.origin] = Head.of(c)
        if (c.origin != device && t > (heard[c.origin] ?: 0L)) heard[c.origin] = t
    }

    /**
     * Markers in a frame that just landed (and are held): each retired id is fetched whole again, and this device takes
     * a new id if one is its own. Run after the frame's changes and vector, so the order within a page doesn't matter.
     */
    private fun retireFrom(changes: List<Change>) {
        for (c in changes) {
            if (c.kind != RETIRED || c.value == null || items[c.key] != c) continue
            if (c.id == device) { retiredMe = true; continue }
            seen.remove(c.id)
            heads.remove(c.id)
        }
    }

    private fun setItem(key: ItemKey, c: Change) {
        items.put(key, c)?.let { old -> count(old, -1) }
        count(c, +1)
    }

    /** Drops an item altogether (an expired marker, a dropped unknown one). */
    private fun forget(key: ItemKey) {
        items.remove(key)?.let { count(it, -1) }
        heldSince.remove(key)
        pending.remove(key)
    }

    private fun count(c: Change, sign: Int) {
        val size = sizeOf(c)
        totalBytes += sign * size
        if (isUnknown(c.kind)) unknownBytes += sign * size
    }

    private fun recount() {
        totalBytes = 0; unknownBytes = 0
        items.values.forEach { count(it, +1) }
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

    private fun validKey(kind: String, id: String) =
        kind.isNotEmpty() && kind.length <= MAX_KIND && !kind.startsWith(INTERNAL) && id.isNotEmpty() && id.length <= MAX_ID

    /** Usable as received: any kind; sizes up to a newer Prism's ([MAX_INCOMING_VALUE]); not stamped too far ahead. */
    private fun wellFormed(c: Change, t: Long) = c.kind.isNotEmpty() && c.kind.length <= MAX_INCOMING_KEY && c.id.isNotEmpty() &&
        c.id.length <= MAX_INCOMING_KEY && c.seq > 0 && c.stamp.wall >= 0 && c.stamp.wall <= t + limits.maxFutureMs &&
        c.stamp.counter in 0..HybridClock.MAX_COUNTER && c.origin.isNotBlank() && c.origin.length <= MAX_DEVICE &&
        (c.value == null || jsonSize(c.value) <= MAX_INCOMING_VALUE)

    @Serializable
    private class Peer(val seen: Map<String, Long>, val at: Long)

    @Serializable
    private class Based(val key: ItemKey, val base: Change? = null)

    @Serializable
    private class Held(val key: ItemKey, val at: Long)

    @Serializable
    private class Snapshot(
        val format: Int,
        val device: String,
        val clock: Stamp,
        val seen: Map<String, Long>,
        val items: List<Change>,
        val pending: List<Based> = emptyList(),
        val held: List<Held> = emptyList(),
        val peers: Map<String, Peer> = emptyMap(),
        val heard: Map<String, Long> = emptyMap(),
        val heads: Map<String, Head> = emptyMap(),
        val reidAt: Map<String, Long> = emptyMap(),
    )

    @Serializable
    private class Frame(
        val changes: List<Change> = emptyList(),
        val seen: Map<String, Long> = emptyMap(),
        val clock: Stamp? = null,
        /** This device's time when the frame was written. */
        val at: Long = 0,
        /** Items that became pending here, each with its change before. */
        val bases: List<Based> = emptyList(),
        val delivered: List<ItemKey> = emptyList(),
        val peer: String? = null,
        val peerSeen: Map<String, Long>? = null,
        /** Items dropped (unknown kinds past their cap). */
        val dropped: List<ItemKey> = emptyList(),
    )

    companion object {
        /** The snapshot's format. A snapshot of a higher one (a newer Prism) isn't opened. */
        const val FORMAT = 2

        /** Kinds of the store's own (never registered by an app, never handed to one) start with this. */
        const val INTERNAL = "_"

        /** The kind of the markers retiring a device id that two devices used: id the retired device id, value "1". */
        const val RETIRED = "_retired"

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
        /** ...and about this many bytes (2 MB, encoded). */
        const val PAGE_BYTES = 2 * 1024 * 1024
        /** A batch with more changes than this is refused. */
        const val MAX_BATCH_CHANGES = 20_000
        /** The most devices a store counts; a hello naming more gets an empty answer. */
        const val MAX_SEEN = 1_000
        /** The most pages in a row that say "more". */
        const val MAX_PAGES = 200
        /** How many of this device's latest hellos a batch may answer. */
        const val HELLOS_KEPT = 8
        /** The most the store holds (encoded): 128 MB. */
        const val MAX_STORE_BYTES = 128L * 1024 * 1024
        /** The most it keeps of kinds this build doesn't know: 32 MB. */
        const val MAX_UNKNOWN_BYTES = 32L * 1024 * 1024
        /** Changes stamped more than a year ahead of this device's time are skipped. */
        const val MAX_FUTURE_MS = 366L * 24 * 60 * 60 * 1000
        /** At most one new id per peer a day. */
        const val REID_EVERY_MS = 24L * 60 * 60 * 1000

        const val MAX_KIND = 64
        const val MAX_ID = 512
        const val MAX_DEVICE = 64
        /** The longest value this device writes (a playlist's order, own synced lyrics): 1 MB, encoded. */
        const val MAX_VALUE = 1_000_000
        /** Changes from other devices may be bigger (a newer Prism's limits): kept and passed on up to these. */
        const val MAX_INCOMING_VALUE = 8_000_000
        const val MAX_INCOMING_KEY = 4_096

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** A change's size as it is sent and stored: its text fields as UTF-8 after JSON escaping, plus the rest. */
        fun sizeOf(c: Change): Long = jsonSize(c.kind) + jsonSize(c.id) + jsonSize(c.stamp.device) + (c.value?.let(::jsonSize) ?: 4) + 80L

        /** The bytes [s] takes as a JSON string's content in UTF-8 (escapes counted). */
        fun jsonSize(s: String): Int {
            var n = 0
            var i = 0
            while (i < s.length) {
                val ch = s[i]
                n += when {
                    ch == '"' || ch == '\\' -> 2
                    ch < ' ' -> 6
                    ch.code < 0x80 -> 1
                    ch.code < 0x800 -> 2
                    Character.isHighSurrogate(ch) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { i++; 4 }
                    else -> 3
                }
                i++
            }
            return n
        }

        /**
         * Opens the store kept in [storage]; a new one is made (with a device id from [newDeviceId]) when there's
         * none. A log cut short at its end is dropped from where it tore, and the store is compacted at once so new
         * frames never follow a torn one.
         *
         * @throws SyncStoreException when the snapshot can't be read or is from a newer Prism. Nothing is changed.
         */
        @OptIn(ExperimentalSerializationApi::class)
        fun open(
            storage: SyncStorage,
            newDeviceId: () -> String = { UUID.randomUUID().toString() },
            now: () -> Long = System::currentTimeMillis,
            maxDriftMs: Long = HybridClock.MAX_DRIFT_MS,
            floorMs: Long = HybridClock.FLOOR_MS,
            limits: SyncLimits = SyncLimits(),
        ): SyncStore {
            val snap = storage.openSnapshot()?.use { input ->
                runCatching { json.decodeFromStream(Snapshot.serializer(), input) }
                    .getOrElse { e -> throw SyncStoreException("the sync snapshot can't be read", e) }
            }
            if (snap != null && snap.format > FORMAT) throw SyncStoreException("the sync snapshot is from a newer Prism (format ${snap.format})")
            val device = snap?.device ?: newDeviceId()
            require(device.isNotBlank() && device.length <= MAX_DEVICE) { "bad device id" }
            val store = SyncStore(device, storage, now, maxDriftMs, floorMs, newDeviceId, limits)
            // The clock as last written (the snapshot's, then each frame's): restored exactly, so it never runs backward.
            var lastClock: Stamp? = snap?.clock
            if (snap != null) {
                snap.items.forEach { store.items[it.key] = it }
                store.seen.putAll(snap.seen)
                snap.pending.forEach { store.pending[it.key] = it.base }
                snap.held.forEach { store.heldSince[it.key] = it.at }
                store.peers.putAll(snap.peers)
                store.heard.putAll(snap.heard)
                store.heads.putAll(snap.heads)
                store.reidAt.putAll(snap.reidAt)
                // A marker for this very id, held before a restart: take a new id at the next exchange.
                if (store.items[ItemKey(RETIRED, device)]?.value != null) store.retiredMe = true
            }
            store.snapshotBytes = 0
            store.recount()
            store.snapshotBytes = store.totalBytes

            val log = Frames.read(storage.readLog())
            for (payload in log.payloads) {
                val frame = runCatching { json.decodeFromString(Frame.serializer(), payload.decodeToString()) }
                    .getOrElse { e -> throw SyncStoreException("a sync log frame can't be read", e) }
                frame.dropped.forEach(store::forget)
                frame.bases.forEach { store.pending[it.key] = it.base }
                frame.changes.forEach { store.hold(it, frame.at) }
                for ((d, n) in frame.seen) if (n > (store.seen[d] ?: 0L)) store.seen[d] = n
                store.retireFrom(frame.changes)
                frame.delivered.forEach { store.pending.remove(it) }
                if (frame.peer != null && frame.peerSeen != null) store.peers[frame.peer] = Peer(frame.peerSeen, frame.at)
                frame.clock?.let { c -> if (lastClock == null || c > lastClock!!) lastClock = c }
            }
            store.logBytes = log.goodBytes.toLong()
            lastClock?.let(store.clock::restore)
            if (snap == null || log.torn) store.compact()
            return store
        }
    }
}
