package com.prism.music.sync

import kotlinx.serialization.Serializable

/**
 * One change to one item, as every device keeps and sends it.
 *
 * - [kind]: what sort of item it is (a [DataKind]'s name, e.g. `playlist`, `play`; see [SyncKinds]).
 * - [id]: the item's id within its kind. Stable across devices (a playlist's id, a song's YouTube id, ...).
 * - [stamp]: when, by the [HybridClock] of the device that made it; [Stamp.device] is that device ([origin]).
 * - [seq]: the change's number in its origin device's own log (1, 2, 3, ...): what version vectors count.
 * - [value]: the item's whole new value, as text the kind's adapter writes and reads (usually JSON); null is a
 *   deletion marker (a tombstone).
 *
 * For each item the change with the highest stamp wins ([Merge.wins]).
 */
@Serializable
data class Change(
    val seq: Long,
    val kind: String,
    val id: String,
    val stamp: Stamp,
    val value: String? = null,
) {
    /** The device that made this change. */
    val origin: String get() = stamp.device

    /** A deletion marker. */
    val deleted: Boolean get() = value == null

    val key: ItemKey get() = ItemKey(kind, id)
}

/** An item's address: its kind and its id. Ordered by kind, then id (so one kind's items, or one list's, sit together). */
@Serializable
data class ItemKey(val kind: String, val id: String) : Comparable<ItemKey> {
    override fun compareTo(other: ItemKey): Int = kind.compareTo(other.kind).let { if (it != 0) it else id.compareTo(other.id) }
    override fun toString() = "$kind/$id"
}

/**
 * What a device has seen: for each origin device, the highest [Change.seq] it holds from it (or has something newer
 * for every item that change touched). Missing devices count as 0.
 */
typealias VersionVector = Map<String, Long>

/** The two vectors joined (the higher count for each device). */
fun VersionVector.join(other: VersionVector): VersionVector {
    if (other.isEmpty()) return this
    val out = HashMap(this)
    for ((d, n) in other) if (n > (out[d] ?: 0L)) out[d] = n
    return out
}

/** The merge rules every device runs the same way. */
object Merge {
    /** Whether [incoming] replaces [current] for its item: the higher stamp wins; a missing item takes anything. */
    fun wins(incoming: Change, current: Change?): Boolean = current == null || incoming.stamp > current.stamp
}

// ---------------------------------------------------------------- The exchange's two messages

/**
 * The first message of an exchange: who this is and what it has seen. The other side answers with a [SyncBatch] of
 * everything the sender of the hello is missing ([SyncStore.batchFor]).
 */
@Serializable
data class SyncHello(
    val device: String,
    val seen: Map<String, Long>,
    val protocol: Int = PROTOCOL,
) {
    companion object {
        /** The exchange's format. A side that gets a higher one than it knows sends nothing and applies nothing. */
        const val PROTOCOL = 1
    }
}

/**
 * The changes one device sends another: every change it holds that the other hasn't seen, oldest first by origin and
 * seq, and its own [seen] vector at the moment it made the batch. Applying it ([SyncStore.apply]) is all or nothing,
 * and applying it twice changes nothing the second time.
 */
@Serializable
data class SyncBatch(
    val device: String,
    val changes: List<Change>,
    val seen: Map<String, Long>,
    val protocol: Int = SyncHello.PROTOCOL,
)
