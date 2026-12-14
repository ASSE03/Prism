package com.prism.music.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** A member of an ordered list: its id (a song id) and its value (the song, as the app writes it). */
data class Member(val id: String, val value: String)

/**
 * Ordered lists (a playlist's songs) kept so that concurrent edits on two devices merge well. The rule, kept simple:
 *
 * - **Membership:** each member is its own item, of the list's entry kind, id `<listId>/<memberId>`. Adding writes it,
 *   removing writes its deletion marker; last change wins per member. So songs added on two devices at the same time
 *   both stay, and a removal on one device isn't undone by the other (which never touched that member).
 * - **Order:** one more item per list, of kind `<entry kind>#order`, id `<listId>`: the member ids in order, written only
 *   when the order isn't what the rule below already gives (a reorder, or an add in the middle). Last change wins.
 * - **The list:** members placed by the order item come first, in its order: those it names that are still in the list
 *   and were added before it was written. Then every other member, in the order they were added (by stamp, then id).
 *   So a plain add lands at the end, and a song added on one device while the other reordered lands at the end too.
 *
 * A member's value can change (a fresh cover) without moving it: its entry keeps the stamp it was added at.
 * A list's [listId] must not contain '/'.
 */
object OrderedLists {
    /** The kind of a list kind's order items. */
    fun orderKind(entryKind: String) = "$entryKind#order"

    fun entryId(listId: String, memberId: String): String {
        require('/' !in listId) { "a list id can't hold '/': $listId" }
        return "$listId/$memberId"
    }

    /** The list an entry id belongs to. */
    fun listOf(entryId: String): String = entryId.substringBefore('/')

    /** The member an entry id names. */
    fun memberOf(entryId: String): String = entryId.substringAfter('/')

    /** The list's members, in order, as [store] has them now. */
    fun members(store: SyncStore, entryKind: String, listId: String): List<Member> =
        resolve(store.scan(entryKind, "$listId/"), store.get(orderKind(entryKind), listId))

    /**
     * Writes what it takes for [store]'s copy of the list to be exactly [members] (as the app has it): new members,
     * changed values, removed members, and the order item when the rule wouldn't give this order by itself.
     * Returns the changes written (none when the list is already so).
     */
    fun set(store: SyncStore, entryKind: String, listId: String, members: List<Member>): List<Change> = synchronized(store) {
        val wanted = members.distinctBy { it.id }
        val entries = store.scan(entryKind, "$listId/").associateBy { memberOf(it.id) }
        val order = store.get(orderKind(entryKind), listId)
        val edits = ArrayList<Edit>()
        val ids = HashSet<String>()
        for (m in wanted) {
            ids += m.id
            val cur = entries[m.id]
            val curEntry = cur?.value?.let(::entry)
            if (curEntry == null) {
                // A new member (or one back after a removal): added now, after the order item, so it lands at the end.
                edits += Edit(entryKind, entryId(listId, m.id), encode(Entry(m.value)), after = order?.stamp)
            } else if (curEntry.value != m.value) {
                edits += Edit(entryKind, entryId(listId, m.id), encode(Entry(m.value, curEntry.added ?: cur.stamp)))
            }
        }
        for ((id, c) in entries) if (c.value != null && id !in ids) edits += Edit(entryKind, entryId(listId, id), null)
        val out = ArrayList(store.write(edits))
        val now = members(store, entryKind, listId).map { it.id }
        val target = wanted.map { it.id }
        if (now != target) {
            val latest = (store.scan(entryKind, "$listId/").map { it.stamp } + listOfNotNull(store.get(orderKind(entryKind), listId)?.stamp)).maxOrNull()
            out += store.put(orderKind(entryKind), listId, ids(target), after = latest)
        }
        out
    }

    /** The list from its entries and order item (see the rule above). */
    fun resolve(entries: List<Change>, order: Change?): List<Member> {
        class Live(val id: String, val value: String, val added: Stamp)
        val live = LinkedHashMap<String, Live>()
        for (c in entries) {
            val e = c.value?.let(::entry) ?: continue
            val id = memberOf(c.id)
            live[id] = Live(id, e.value, e.added ?: c.stamp)
        }
        val out = ArrayList<Member>(live.size)
        val placed = HashSet<String>()
        val orderStamp = order?.stamp
        if (orderStamp != null) {
            for (id in order.value?.let(::ids).orEmpty()) {
                val m = live[id] ?: continue
                if (m.added < orderStamp && placed.add(id)) out += Member(id, m.value)
            }
        }
        live.values.filter { it.id !in placed }.sortedWith(compareBy<Live>({ it.added }, { it.id })).forEach { out += Member(it.id, it.value) }
        return out
    }

    /** An entry's value: the member's value, and when it was added (null: the entry's own stamp). */
    @Serializable
    internal data class Entry(val value: String, val added: Stamp? = null)

    private val json = Json { ignoreUnknownKeys = true }
    private val idList = ListSerializer(String.serializer())

    internal fun encode(e: Entry): String = json.encodeToString(Entry.serializer(), e)
    internal fun entry(text: String): Entry? = runCatching { json.decodeFromString(Entry.serializer(), text) }.getOrNull()
    private fun ids(list: List<String>): String = json.encodeToString(idList, list)
    private fun ids(text: String): List<String> = runCatching { json.decodeFromString(idList, text) }.getOrDefault(emptyList())
}
