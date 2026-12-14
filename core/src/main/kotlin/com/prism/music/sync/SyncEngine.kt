package com.prism.music.sync

/**
 * A sort of data that syncs, as an app registers it with [SyncEngine]: how its rows become changes, and how changes from
 * other devices go back into the app's own store. Two shapes: [RegisterKind] (each item one value) and [ListKind]
 * (ordered lists of members). The app's store stays the truth the app reads; the sync store only follows it.
 */
sealed interface DataKind {
    /** The kind's name: [Change.kind] of its items (see [SyncKinds]). At most 58 characters, no '#'. */
    val name: String

    /**
     * Whether two values mean the same: [SyncEngine.scan] writes a change only when the app's value and the store's
     * differ by this. By default JSON is compared with keys sorted and null members left out ([Canonical]). Override it
     * when the phone and the desktop spell the same thing differently in other ways (a default left out on one side).
     */
    fun same(a: String, b: String): Boolean = Canonical.same(a, b)
}

/** Items that each hold one value (a saved album, a lyric offset, a play). Last change wins per item. */
interface RegisterKind : DataKind {
    /**
     * The app's items now, id → value, for [SyncEngine.scan]. Anything different from the sync store is written as this
     * device's change, and an item gone from here is written as a deletion. Null when the app writes every change
     * through [SyncStore.put] / [SyncStore.delete] itself (plays: too many to list each time); scan then skips the kind.
     */
    fun rows(): Map<String, String>?

    /** Items changed by other devices: write them into the app's store. A null value: the item was deleted. */
    fun applyIncoming(changed: Map<String, String?>)
}

/** Ordered lists of members (a playlist's songs), merged by the rule in [OrderedLists]. */
interface ListKind : DataKind {
    /**
     * The [RegisterKind] whose items own these lists (`playlist` for `playlist.song`), or null. A list is deleted by
     * deleting its owner. A list whose owner is deleted (or not known yet) is not delivered. When the owner comes back
     * (edited on another device after it was deleted here), its list is delivered again whole.
     */
    val parent: String?

    /**
     * The app's lists now, list id → members in order, for [SyncEngine.scan]. Only the lists given are compared: a list
     * missing here is left as it is (delete a list through its [parent]). Null: scan skips the kind.
     */
    fun lists(): Map<String, List<Member>>?

    /** Lists changed by other devices, each whole and in order: make the app's copy exactly this. */
    fun applyIncoming(changed: Map<String, List<Member>>)
}

/** A kind whose deliveries keep failing: it is retried on every receive and scan, and not scanned until it succeeds. */
data class Quarantined(val kind: String, val failures: Int, val error: String, val waiting: Int)

/**
 * The sync engine of one device: its [store] and the [kinds] the app registered (owners before their lists).
 *
 * - [scan]: the app's rows → local changes. Call it about 5 s after a change, and before every exchange. It first
 *   delivers anything still [SyncStore.pending], and skips kinds that still have changes waiting to reach the app, so it
 *   never writes back an old value over one that came in.
 * - An exchange between devices A and B (the transport carries the messages, sealed):
 *   1. A sends `A.hello()`.
 *   2. B answers `B.answer(helloA)`, one page (a [SyncBatch]), and sends `B.hello()` with it.
 *   3. A calls `A.receive(page)`. While `page.more`, A sends a new `A.hello()` and B answers it with the next page.
 *   4. The same the other way round: A answers B's hello, B receives, page by page.
 *   Any step may fail or be cut off: each page lands whole or not at all, and the next exchange picks up from there.
 * - [receive] writes the page to the sync store first, then hands what won to the kinds. If a kind throws, its changes
 *   stay pending: the rest of the page lands anyway, and that kind is retried later ([quarantined] says which and why).
 *
 * Changes of kinds this app doesn't know (from a newer Prism) are kept, passed on, and delivered once a build that
 * knows the kind registers it.
 */
class SyncEngine(val store: SyncStore, kinds: List<DataKind>) {
    private val registers: Map<String, RegisterKind>
    private val lists: Map<String, ListKind>
    private val failures = LinkedHashMap<String, Quarantined>()

    init {
        val names = kinds.map { it.name }
        require(names.size == names.toSet().size) { "a kind is registered twice" }
        require(names.all { it.isNotEmpty() && it.length <= SyncStore.MAX_KIND - 6 && '#' !in it }) { "bad kind name" }
        registers = kinds.filterIsInstance<RegisterKind>().associateBy { it.name }
        lists = kinds.filterIsInstance<ListKind>().associateBy { it.name }
        store.listParents = lists.values.mapNotNull { k -> k.parent?.let { k.name to it } }.toMap()
    }

    /** The app's rows of every kind (or of [only]) written as this device's changes; the changes written. */
    @Synchronized
    fun scan(only: Collection<String>? = null): List<Change> {
        deliverPending()
        val waiting = waitingKinds()
        val out = ArrayList<Change>()
        for (k in registers.values) {
            if ((only != null && k.name !in only) || k.name in waiting) continue
            val rows = k.rows() ?: continue
            val have = store.live(k.name)
            val edits = ArrayList<Edit>()
            for ((id, v) in rows) { val h = have[id]; if (h == null || !k.same(h, v)) edits += Edit(k.name, id, v) }
            for (id in have.keys) if (id !in rows) edits += Edit(k.name, id, null)
            for (chunk in chunks(edits)) out += store.write(chunk)
        }
        for (k in lists.values) {
            if ((only != null && k.name !in only) || k.name in waiting) continue
            val all = k.lists() ?: continue
            for ((listId, members) in all) out += OrderedLists.set(store, k.name, listId, members, k::same)
        }
        return out
    }

    /** This device's first message of an exchange (and of each further page). */
    fun hello(): SyncHello = store.hello()

    /** One page of the answer to another device's hello: what it hasn't seen. */
    fun answer(hello: SyncHello, maxChanges: Int = SyncStore.PAGE_CHANGES, maxBytes: Int = SyncStore.PAGE_BYTES): SyncBatch =
        store.batchFor(hello, maxChanges, maxBytes)

    /**
     * Applies a page from the other device (its answer to this device's [hello]) and delivers what won to the kinds.
     * Returns the changes that won. When [SyncBatch.more] is set, ask again with a new [hello].
     *
     * @throws SyncRefusedException when the page isn't an answer to this device's hello, or is malformed (nothing applied).
     */
    @Synchronized
    fun receive(batch: SyncBatch): List<Change> {
        val won = store.apply(batch)
        deliverPending()
        return won
    }

    /** Kinds whose deliveries keep failing, for the UI ("Playlists couldn't be updated: ..."). Empty when all is well. */
    @Synchronized fun quarantined(): List<Quarantined> = failures.values.toList()

    /**
     * Hands every pending change to its kind. Each kind is tried on its own: one that throws keeps its changes pending
     * (and goes to [quarantined]); the others go on. Returns true when nothing is left waiting for a registered kind.
     */
    @Synchronized
    fun deliverPending(): Boolean {
        val keys = store.pending()
        if (keys.isEmpty()) return true
        val byKind = keys.groupBy { it.kind }
        val ok = HashSet<String>()
        for (k in registers.values) {
            val ids = byKind[k.name] ?: continue
            attempt(k.name, ids.size) { k.applyIncoming(ids.associate { it.id to store.value(k.name, it.id) }) }?.let { ok += k.name }
        }
        val listOk = HashSet<String>()
        for (k in lists.values) {
            val touched = LinkedHashSet<String>()
            byKind[k.name]?.forEach { touched += OrderedLists.listOf(it.id) }
            byKind[OrderedLists.valueKind(k.name)]?.forEach { touched += OrderedLists.listOf(it.id) }
            byKind[OrderedLists.orderKind(k.name)]?.forEach { touched += it.id }
            val parent = k.parent
            if (parent != null) byKind[parent]?.forEach { if (store.value(parent, it.id) != null) touched += it.id }
            // A list whose owner is deleted (or not here yet) has nowhere to go: it comes whole when the owner does.
            val deliverable = touched.filter { parent == null || store.value(parent, it) != null }
            if (deliverable.isEmpty()) { listOk += k.name; continue }
            attempt(k.name, deliverable.size) { k.applyIncoming(deliverable.associateWith { OrderedLists.members(store, k.name, it) }) }
                ?.let { listOk += k.name }
        }
        val done = keys.filter { key ->
            val list = listOwning(key.kind)
            when {
                list != null -> list.name in listOk
                key.kind in registers -> key.kind in ok && lists.values.filter { it.parent == key.kind }.all { it.name in listOk }
                else -> false // a kind this build doesn't know: kept for a build that does
            }
        }
        if (done.isNotEmpty()) store.delivered(done)
        return store.pending().none { it.kind in registers || listOwning(it.kind) != null }
    }

    private inline fun attempt(kind: String, n: Int, block: () -> Unit): Unit? = try {
        block()
        failures.remove(kind)
        Unit
    } catch (e: Exception) {
        val before = failures[kind]?.failures ?: 0
        failures[kind] = Quarantined(kind, before + 1, e.message ?: e.javaClass.simpleName, n)
        null
    }

    /** The kinds that still have changes waiting to reach the app (a list kind also while its owner's are waiting). */
    private fun waitingKinds(): Set<String> {
        val out = HashSet<String>()
        for (key in store.pending()) {
            listOwning(key.kind)?.let { out += it.name }
            if (key.kind in registers) {
                out += key.kind
                lists.values.filter { it.parent == key.kind }.forEach { out += it.name }
            }
        }
        return out
    }

    private fun listOwning(kind: String): ListKind? =
        lists[kind] ?: lists[kind.removeSuffix("#value")]?.takeIf { kind.endsWith("#value") }
            ?: lists[kind.removeSuffix("#order")]?.takeIf { kind.endsWith("#order") }

    /** Edits in frames of at most about [SyncStore.PAGE_BYTES] (each frame lands whole). */
    private fun chunks(edits: List<Edit>): List<List<Edit>> {
        val out = ArrayList<List<Edit>>()
        var cur = ArrayList<Edit>()
        var bytes = 0
        for (e in edits) {
            val size = e.kind.length + e.id.length + (e.value?.length ?: 0) + 80
            if (cur.isNotEmpty() && bytes + size > SyncStore.PAGE_BYTES) { out += cur; cur = ArrayList(); bytes = 0 }
            cur += e
            bytes += size
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }
}
