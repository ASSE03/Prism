package com.prism.music.sync

/**
 * A sort of data that syncs, as an app registers it with [SyncEngine]: how its rows become changes, and how changes from
 * other devices go back into the app's own store. Two shapes: [RegisterKind] (each item one value) and [ListKind]
 * (ordered lists of members). The app's store stays the truth the app reads; the sync store only follows it.
 */
sealed interface DataKind {
    /** The kind's name: [Change.kind] of its items (see [SyncKinds]). At most 64 characters, no '#'. */
    val name: String
}

/** Items that each hold one value (a saved album, a lyric offset, a play). Last change wins per item. */
interface RegisterKind : DataKind {
    /**
     * The app's items now, id → value, for [SyncEngine.scan]: anything different from the sync store is written as this
     * device's change, and an item gone from here is written as a deletion. Null when the app writes every change
     * through [SyncStore.put] / [SyncStore.delete] itself (plays: too many to list each time) and scan skips the kind.
     */
    fun rows(): Map<String, String>?

    /** Items changed by other devices: write them into the app's store. A null value: the item was deleted. */
    fun applyIncoming(changed: Map<String, String?>)
}

/** Ordered lists of members (a playlist's songs), merged by the rule in [OrderedLists]. */
interface ListKind : DataKind {
    /**
     * The [RegisterKind] whose items own these lists (`playlist` for `playlist.song`), or null. A list is deleted by
     * deleting its owner; when an owner comes back (edited on another device after it was deleted here), its list is
     * delivered again whole.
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

/**
 * The sync engine of one device: its [store] and the [kinds] the app registered (owners before their lists).
 *
 * - [scan]: the app's rows → local changes (call it after a change, about 5 s later, and before every exchange).
 * - An exchange between devices A and B (the transport carries the messages, sealed):
 *   1. A sends `A.hello()`.
 *   2. B answers `B.answer(helloA)` (a [SyncBatch]) and sends `B.hello()` with it.
 *   3. A calls `A.receive(batchFromB)`, then answers `A.answer(helloB)`.
 *   4. B calls `B.receive(batchFromA)`.
 *   Any step may fail or be cut off: nothing is half-applied, and the next exchange picks up from what each side has.
 * - Changes that won are delivered to the kinds before they are written to the sync store; if a kind throws, the batch
 *   is dropped here and comes again next time.
 *
 * Changes of kinds this app doesn't know (from a newer Prism) are kept and passed on, never delivered.
 */
class SyncEngine(val store: SyncStore, kinds: List<DataKind>) {
    private val registers: Map<String, RegisterKind>
    private val lists: Map<String, ListKind>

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
        val out = ArrayList<Change>()
        for (k in registers.values) {
            if (only != null && k.name !in only) continue
            val rows = k.rows() ?: continue
            val have = store.live(k.name)
            val edits = ArrayList<Edit>()
            for ((id, v) in rows) if (have[id] != v) edits += Edit(k.name, id, v)
            for (id in have.keys) if (id !in rows) edits += Edit(k.name, id, null)
            out += store.write(edits)
        }
        for (k in lists.values) {
            if (only != null && k.name !in only) continue
            val all = k.lists() ?: continue
            for ((listId, members) in all) out += OrderedLists.set(store, k.name, listId, members)
        }
        return out
    }

    /** This device's first message of an exchange. */
    fun hello(): SyncHello = store.hello()

    /** The answer to another device's hello: what it hasn't seen. */
    fun answer(hello: SyncHello): SyncBatch = store.batchFor(hello)

    /** Applies the other device's batch (its answer to [hello]) and delivers what won to the kinds. The changes that won. */
    @Synchronized
    fun receive(batch: SyncBatch): List<Change> = store.apply(batch) { won -> deliver(won) }

    private fun deliver(won: List<Change>) {
        val byKind = won.groupBy { it.kind }
        for (k in registers.values) {
            val changed = byKind[k.name] ?: continue
            k.applyIncoming(changed.associate { it.id to it.value })
        }
        for (k in lists.values) {
            val touched = LinkedHashSet<String>()
            byKind[k.name]?.forEach { touched += OrderedLists.listOf(it.id) }
            byKind[OrderedLists.orderKind(k.name)]?.forEach { touched += it.id }
            k.parent?.let { p -> byKind[p]?.forEach { if (!it.deleted) touched += it.id } }
            if (touched.isEmpty()) continue
            k.applyIncoming(touched.associateWith { OrderedLists.members(store, k.name, it) })
        }
    }
}
