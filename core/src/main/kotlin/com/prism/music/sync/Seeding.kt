package com.prism.music.sync

/**
 * A kind's rule for the first exchange with a new peer ([Seeding]): where both devices hold an item with different values,
 * true keeps this device's, false takes the other's, null leaves it to the later change. It must answer the same from
 * both sides (`keepOurs(a, b) == !keepOurs(b, a)` whenever it isn't null), or the two would each keep their own.
 */
interface SeedRule {
    fun keepOurs(id: String, ours: String, theirs: String): Boolean?
}

/** Whose Looks and settings win where both devices have one, in a first exchange ([SyncRunner.firstSync]'s takeTheirs). */
enum class LookSide { BY_STAMP, OURS, THEIRS }

/**
 * The first exchange between two devices that never synced (owner's decision, 14 Dec): they may already share data
 * (Bring, a backup), and that exchange only adds, as Bring does. Before a new peer's batch is applied:
 *
 * - An item the other device deleted that this one holds: kept. It's written again here, above the deletion, so it goes
 *   back to the other device too.
 * - An item this one deleted that the other holds: taken, above this device's deletion, into the app as well.
 * - An item both hold with different values: by the kind's [SeedRule] (playlists: the copy changed last), Looks and
 *   settings by [LookSide], everything else by the later change (the engine's own rule, nothing to do here).
 *
 * Plays and a playlist's songs are a union already (one item each). So nothing is deleted on either side by a first
 * exchange; deletions made after it sync as usual.
 */
object Seeding {
    /** What [prepare] did: this device's items written again (they go back to the other), and the other's taken, by kind. */
    data class Result(val keptBack: Int, val taken: Map<String, Int>) {
        companion object { val NONE = Result(0, emptyMap()) }
    }

    /** Prepares [store] (and the app, for what it takes) for [batch] from a new peer. */
    fun prepare(store: SyncStore, kinds: List<DataKind>, batch: SyncBatch, look: LookSide = LookSide.BY_STAMP): Result {
        val registers = kinds.filterIsInstance<RegisterKind>().associateBy { it.name }
        val lists = kinds.filterIsInstance<ListKind>().associateBy { it.name }
        val incoming = HashMap<ItemKey, Change>()
        for (c in batch.changes) if (Merge.wins(c, incoming[c.key])) incoming[c.key] = c

        val keep = ArrayList<Edit>()
        val adopt = ArrayList<Edit>()
        for ((key, c) in incoming) {
            val ours = store.get(key.kind, key.id) ?: continue
            if (ours.value == c.value) continue
            val oursValue = ours.value
            val theirsValue = c.value
            when {
                theirsValue == null -> if (c.stamp > ours.stamp) keep += Edit(key.kind, key.id, oursValue, after = c.stamp)
                oursValue == null -> if (ours.stamp > c.stamp) adopt += Edit(key.kind, key.id, theirsValue, after = ours.stamp)
                else -> {
                    val oursWins = rule(key, oursValue, theirsValue, registers, look) ?: continue
                    if (oursWins && c.stamp > ours.stamp) keep += Edit(key.kind, key.id, oursValue, after = c.stamp)
                    else if (!oursWins && ours.stamp > c.stamp) adopt += Edit(key.kind, key.id, theirsValue, after = ours.stamp)
                }
            }
        }
        if (keep.isEmpty() && adopt.isEmpty()) return Result.NONE

        // What's taken goes into the app first (a kind that fails leaves this device's own: nothing lost), then the store.
        val adoptedRegisters = adopt.filter { it.kind in registers }
        adoptedRegisters.groupBy { it.kind }.forEach { (kind, edits) -> registers.getValue(kind).applyIncoming(edits.associate { it.id to it.value }) }
        store.write(keep + adopt)
        val touched = LinkedHashMap<String, MutableSet<String>>()
        for (e in adopt) {
            val entryKind = e.kind.substringBefore('#')
            val k = lists[entryKind] ?: continue
            touched.getOrPut(k.name) { LinkedHashSet() } += if (e.kind == entryKind) OrderedLists.listOf(e.id) else e.id
        }
        for ((kind, ids) in touched) lists.getValue(kind).applyIncoming(ids.associateWith { OrderedLists.members(store, kind, it) })
        return Result(keep.size, adopt.groupingBy { it.kind.substringBefore('#') }.eachCount())
    }

    private fun rule(key: ItemKey, ours: String, theirs: String, registers: Map<String, RegisterKind>, look: LookSide): Boolean? {
        if (key.kind == SyncKinds.SETTING || key.kind == SyncKinds.LOOK) {
            when (look) {
                LookSide.OURS -> return true
                LookSide.THEIRS -> return false
                LookSide.BY_STAMP -> {}
            }
        }
        return (registers[key.kind] as? SeedRule)?.keepOurs(key.id, ours, theirs)
    }
}
