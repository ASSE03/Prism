package com.prism.music.data.mirror

import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * "Keep Prism's playlists in your YouTube account" (plan-sync.md 1b, owner 14 Dec 2026): each of Prism's own playlists
 * gets a private YouTube Music playlist that mirrors it (title, description, songs in order), so it shows on every device
 * signed in to the account, on any network. The phone and the desktop run this same code.
 *
 * The rules, as built:
 * - Edits follow both ways. What changed since the last sync ([MirrorLink], the base) is worked out on each side: only
 *   Prism's edits are pushed to the mirror, only the mirror's are pulled into Prism, and edits on both are merged (songs
 *   taken out on either side go, songs added on either side stay; Prism's order and words win where both changed).
 * - Prism's marker ([MirrorMarker]) in the description says Prism made the playlist, and for which Prism playlist. A
 *   playlist is edited or deleted only after a read in the same sync found that marker naming the playlist it mirrors:
 *   a YouTube playlist without it is never touched. One whose marker was taken out is let go.
 * - A deleted Prism playlist deletes its own mirror, and only it ([deleted]).
 * - A mirror deleted on YouTube: the Prism playlist stays, the link goes, and that playlist isn't mirrored again (no
 *   loop of making it again).
 * - Signed out ([accountKey] null) or switched off ([on] false): nothing happens. Links are kept per account.
 * - Covers, folders and Prism's own extras aren't mirrored (home-network sync carries them). Smart playlists and songs
 *   that aren't on YouTube (files on the device) stay out of the mirror ([OwnLists]); the files keep their place in Prism.
 * - Calls are few: a sync that follows an edit here reads only the playlists changed here; adds go 50 to a request,
 *   removals too, and the songs are moved only when their order differs.
 */
class PlaylistMirror(
    private val store: MirrorStore,
    private val own: OwnLists,
    private val remote: MirrorAccount,
    /** The signed-in account's key ([MirrorStore.accountKeyOf]), or null when signed out. */
    private val accountKey: () -> String?,
    /** The switch. */
    private val on: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    /** What a sync did, for the diagnostics and the tests. */
    data class Report(
        val created: Int = 0,
        val linked: Int = 0,
        val pushed: Int = 0,
        val pulled: Int = 0,
        val deleted: Int = 0,
        val released: Int = 0,
        val failed: Int = 0,
        val skipped: Boolean = false,
    )

    /** The mirrors of the signed-in account (YouTube ids, without "VL"), so lists of the account's playlists can leave them out. */
    fun mirrorIds(): Set<String> = accountKey()?.let { k -> store.get(k).links.mapTo(HashSet()) { it.mirrorId } } ?: emptySet()

    /** A Prism playlist was deleted on this device: its mirror, in every account that has one, is deleted at the next sync. */
    fun deleted(prismId: String) {
        store.updateAll { a ->
            val link = a.links.firstOrNull { it.prismId == prismId } ?: return@updateAll a
            a.copy(links = a.links - link, deleting = a.deleting + (link.mirrorId to prismId))
        }
    }

    /**
     * Brings the mirrors and Prism's playlists in line. [changedOnly]: right after an edit here, only the playlists that
     * changed here are read (and new ones made); a full sync (after the account was read) reads every mirror.
     */
    suspend fun sync(changedOnly: Boolean = false): Report = mutex.withLock {
        val key = accountKey()
        if (key == null || !on()) return@withLock Report(skipped = true)
        Run(key).go(changedOnly)
    }

    /** One sync for one account. Every store write first checks the account is still the same one. */
    private inner class Run(val key: String) {
        var r = Report()
        /** The account's playlists (id -> title), read once and only when needed; null when they couldn't be read. */
        private var listing: Map<String, String>? = null
        private var listed = false

        private suspend fun listing(): Map<String, String>? {
            if (!listed) {
                listed = true
                listing = try { remote.playlists() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            }
            return listing
        }

        private fun same() = accountKey() == key && on()

        private fun save(f: (AccountMirrors) -> AccountMirrors): Boolean {
            if (!same()) return false
            store.update(key, f)
            return true
        }

        /** A playlist YouTube says isn't there: gone only when the account's own list (read whole) doesn't have it either. */
        private suspend fun gone(mirrorId: String): Boolean = listing()?.let { mirrorId !in it } ?: false

        suspend fun go(changedOnly: Boolean): Report {
            deletePending()
            val state = store.get(key)
            val lists = own.all()
            val byId = lists.associateBy { it.id }
            for (link in state.links) {
                if (!same()) return r
                val list = byId[link.prismId] ?: continue
                follow(link, list, changedOnly)
            }
            val after = store.get(key)
            val linked = after.links.mapTo(HashSet()) { it.prismId }
            for (list in lists) {
                if (!same()) return r
                if (list.id in linked || list.id in after.released) continue
                make(list)
            }
            return r
        }

        /** Mirrors whose Prism playlist was deleted: each is deleted once a read shows it is still that playlist's mirror. */
        private suspend fun deletePending() {
            for ((mirrorId, prismId) in store.get(key).deleting) {
                if (!same()) return
                val read = try { remote.read(mirrorId) } catch (e: CancellationException) { throw e } catch (e: Exception) { r = r.copy(failed = r.failed + 1); continue }
                when {
                    read == null && !gone(mirrorId) -> { r = r.copy(failed = r.failed + 1); continue }
                    read != null && MirrorMarker.prismIdIn(read.description) == prismId -> {
                        try { remote.delete(mirrorId) } catch (e: CancellationException) { throw e } catch (e: Exception) { r = r.copy(failed = r.failed + 1); continue }
                        r = r.copy(deleted = r.deleted + 1)
                    }
                    // Gone already, or no longer Prism's (its marker taken out): nothing to delete.
                    else -> Unit
                }
                save { it.copy(deleting = it.deleting - mirrorId) }
            }
        }

        /** One linked playlist: read its mirror, merge both sides' edits, write back what changed. */
        private suspend fun follow(link: MirrorLink, list: OwnList, changedOnly: Boolean) {
            val localIds = mirrorable(list.songs)
            if (changedOnly && list.title == link.title && list.description == link.description && localIds == link.songs) return
            val read = try { remote.read(link.mirrorId) } catch (e: CancellationException) { throw e } catch (e: Exception) { r = r.copy(failed = r.failed + 1); return }
            if (read == null) {
                // Just made: YouTube can take a while to show it. Otherwise it was deleted on YouTube (or can't be read).
                if (now() - link.linkedAt < NEW_MS || !gone(link.mirrorId)) { r = r.copy(failed = r.failed + 1); return }
                release(link)
                return
            }
            // Its marker was taken out (or names another playlist): it's the listener's own now, never touched again.
            if (MirrorMarker.prismIdIn(read.description) != link.prismId) { release(link); return }
            merge(link, list, read)
        }

        private fun release(link: MirrorLink) {
            if (save { a -> a.copy(links = a.links.filterNot { it.prismId == link.prismId }, released = a.released + link.prismId) }) {
                r = r.copy(released = r.released + 1)
            }
        }

        private suspend fun merge(link: MirrorLink, list: OwnList, read: RemoteList) {
            val localIds = mirrorable(list.songs)
            val remoteIds = read.items.map { it.song.id }.distinct()
            val target = mergeIds(link.songs, localIds, remoteIds, baseKnown = link.baseKnown)
            val remoteDesc = MirrorMarker.userPart(read.description)
            val title = mergeText(link.title, list.title, read.title.ifBlank { list.title }, link.baseKnown)
            val description = mergeText(link.description, list.description, remoteDesc, link.baseKnown)
            try {
                if (target != remoteIds) pushSongs(link.mirrorId, read, target)
                val newTitle = title.takeIf { it != read.title }
                val newDesc = description.takeIf { it != remoteDesc || MirrorMarker.prismIdIn(read.description) == null }
                if (newTitle != null || newDesc != null) {
                    remote.edit(link.mirrorId, newTitle?.take(TITLE_MAX), newDesc?.let { MirrorMarker.description(it, list.id) })
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { r = r.copy(failed = r.failed + 1); return }
            if (target != remoteIds || title != read.title || description != remoteDesc) r = r.copy(pushed = r.pushed + 1)
            if (target != localIds || title != list.title || description != list.description) {
                if (!same()) return
                val songs = (list.songs + read.items.map { it.song }).associateBy { it.id }
                own.replace(list.id, title, description, withOwn(list.songs, target.mapNotNull { songs[it] }))
                r = r.copy(pulled = r.pulled + 1)
            }
            save { a -> a.copy(links = a.links.map { if (it.prismId == link.prismId) it.copy(title = title, description = description, songs = target, baseKnown = true) else it }) }
        }

        /** Makes the remote list [target]: removals and adds in batches, then moves only for songs out of order. */
        private suspend fun pushSongs(mirrorId: String, read: RemoteList, target: List<String>) {
            val want = target.toHashSet()
            val seen = HashSet<String>()
            val drop = read.items.filter { !(it.song.id in want && seen.add(it.song.id)) }.mapNotNull { i -> i.slot?.let { i.song.id to it } }
            if (drop.isNotEmpty()) remote.remove(mirrorId, drop)
            val add = target.filter { it !in seen }
            if (add.isNotEmpty()) remote.add(mirrorId, add)
            if (read.items.map { it.song.id }.filter { it in want }.distinct() + add == target) return
            // Out of order: the slots of the songs just added are needed, so it's read once more.
            val now = remote.read(mirrorId) ?: return
            val slots = LinkedHashMap<String, String>()
            now.items.forEach { i -> if (i.song.id in want) i.slot?.let { slots.putIfAbsent(i.song.id, it) } }
            val order = slots.keys.toList()
            for ((song, before) in moves(order, target.filter { it in slots })) {
                remote.move(mirrorId, slots.getValue(song), before?.let { slots.getValue(it) })
            }
        }

        /** A Prism playlist without a mirror: linked to one another device made, or a new private one made. */
        private suspend fun make(list: OwnList) {
            val ids = mirrorable(list.songs)
            // Another device signed in to the account may have made its mirror already (the same playlist, brought over by
            // home-network sync): the account's playlists of the same name are read for this one's marker.
            val found = listing()?.filterValues { it == list.title.take(TITLE_MAX) }?.keys?.firstNotNullOfOrNull { id ->
                val read = try { remote.read(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                read?.takeIf { MirrorMarker.prismIdIn(it.description) == list.id }?.let { id to it }
            }
            if (found != null) {
                val (id, read) = found
                val link = MirrorLink(list.id, id, list.title, list.description, emptyList(), now(), baseKnown = false)
                if (!save { a -> a.copy(links = a.links + link) }) return
                r = r.copy(linked = r.linked + 1)
                merge(link, list, read)
                return
            }
            val id = try {
                remote.create(list.title.take(TITLE_MAX), MirrorMarker.description(list.description, list.id), ids.take(FIRST))
                    ?.also { if (ids.size > FIRST) remote.add(it, ids.drop(FIRST)) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (id == null) { r = r.copy(failed = r.failed + 1); return }
            val link = MirrorLink(list.id, id.removePrefix("VL"), list.title, list.description, ids, now())
            // Signed out or switched while it was made: the mirror stays the last account's, unlinked here.
            if (save { a -> a.copy(links = a.links + link) }) r = r.copy(created = r.created + 1)
        }
    }

    companion object {
        /** YouTube's longest playlist title. */
        const val TITLE_MAX = 150
        /** Songs a new mirror is made with; the rest follow in batches (one huge request can be refused). */
        const val FIRST = 50
        /** How long a new mirror that YouTube doesn't find yet still counts as there. */
        const val NEW_MS = 10 * 60_000L

        /** The songs of [songs] a YouTube playlist can hold (video ids, once each, in order). */
        fun mirrorable(songs: List<Song>): List<String> = YouTubeMusic.videoIdsFor(songs.map { it.id })

        /**
         * The songs both sides should have: [base] is what they had at the last sync. Only one side changed: that side's
         * list. Both: the songs either side took out go, the ones either side added stay, in Prism's order with the
         * mirror's new songs after. With no base yet ([baseKnown] false, a mirror another device made), nothing goes.
         */
        fun mergeIds(base: List<String>, local: List<String>, remote: List<String>, baseKnown: Boolean = true): List<String> {
            if (!baseKnown) return (local + remote).distinct()
            if (remote == base) return local
            if (local == base) return remote
            val b = base.toHashSet()
            val gone = b.filterTo(HashSet()) { it !in local || it !in remote }
            val l = local.filter { it !in gone }
            val have = l.toHashSet()
            return l + remote.filter { it !in b && have.add(it) }
        }

        /** A title or description: the side that changed it since the last sync; Prism's when both did (or no base yet). */
        fun mergeText(base: String, local: String, remote: String, baseKnown: Boolean = true): String =
            if (baseKnown && local == base && remote != base) remote else local

        /**
         * The moves that put [current] in [target]'s order (both the same songs): the longest run already in order stays,
         * every other song goes just before the song after it in [target] (null: to the end), from the last one back.
         */
        fun moves(current: List<String>, target: List<String>): List<Pair<String, String?>> {
            if (current == target) return emptyList()
            val pos = target.withIndex().associate { it.value to it.index }
            val seq = current.map { pos.getValue(it) }
            val keep = longestRising(seq).mapTo(HashSet()) { target[it] }
            val out = ArrayList<Pair<String, String?>>()
            for (i in target.indices.reversed()) if (target[i] !in keep) out += target[i] to target.getOrNull(i + 1)
            return out
        }

        private fun longestRising(seq: List<Int>): List<Int> {
            if (seq.isEmpty()) return emptyList()
            val tails = ArrayList<Int>() // index into seq of the smallest tail of a run of each length
            val prev = IntArray(seq.size) { -1 }
            for (i in seq.indices) {
                var lo = 0; var hi = tails.size
                while (lo < hi) { val m = (lo + hi) / 2; if (seq[tails[m]] < seq[i]) lo = m + 1 else hi = m }
                if (lo > 0) prev[i] = tails[lo - 1]
                if (lo == tails.size) tails += i else tails[lo] = i
            }
            val out = ArrayList<Int>()
            var k = tails.last()
            while (k >= 0) { out += seq[k]; k = prev[k] }
            return out.asReversed()
        }

        /**
         * [merged] (the mirrorable songs, in order) with Prism's songs that can't be mirrored put back where they were:
         * each after the song it followed, or first; ones whose song went, at the end.
         */
        fun withOwn(local: List<Song>, merged: List<Song>): List<Song> {
            val ownOnly = local.filter { YouTubeMusic.videoIdsFor(listOf(it.id)).isEmpty() }
            if (ownOnly.isEmpty()) return merged
            val after = LinkedHashMap<String?, MutableList<Song>>()
            var prev: String? = null
            for (s in local) {
                if (YouTubeMusic.videoIdsFor(listOf(s.id)).isEmpty()) after.getOrPut(prev) { ArrayList() } += s else prev = s.id
            }
            val out = ArrayList<Song>()
            after.remove(null)?.let { out += it }
            for (s in merged) { out += s; after.remove(s.id)?.let { out += it } }
            after.values.forEach { out += it }
            return out.distinctBy { it.id }
        }
    }
}

/** One of Prism's own playlists, as the mirror sees it. */
data class OwnList(val id: String, val title: String, val description: String, val songs: List<Song>)

/** Prism's side: its playlists that can be mirrored (not smart ones), and a pull from a mirror. */
interface OwnLists {
    fun all(): List<OwnList>
    /** The playlist made [title], [description] and [songs] from its mirror (one change). */
    fun replace(id: String, title: String, description: String, songs: List<Song>)
}

/** One song in a mirror, with its slot (YouTube's setVideoId, needed to take it out or move it). */
data class RemoteItem(val song: Song, val slot: String?)

/** A mirror as read from the account. */
data class RemoteList(val title: String, val description: String, val items: List<RemoteItem>)

/** The account's side: the playlist calls both apps already make. */
interface MirrorAccount {
    /** The account's own playlists, id (without "VL") -> title. Throws when they couldn't be read whole. */
    suspend fun playlists(): Map<String, String>
    /** A playlist the account owns, read whole; null when YouTube shows no such playlist of the account's. Throws otherwise. */
    suspend fun read(id: String): RemoteList?
    /** A new private playlist; its id, or null when YouTube didn't make it. */
    suspend fun create(title: String, description: String, videoIds: List<String>): String?
    suspend fun add(id: String, videoIds: List<String>)
    suspend fun remove(id: String, items: List<Pair<String, String>>)
    /** The song in slot [slot] goes just before the one in [before] (null: to the end). */
    suspend fun move(id: String, slot: String, before: String?)
    suspend fun edit(id: String, title: String?, description: String?)
    suspend fun delete(id: String)
}

/**
 * Prism's marker in a mirror's description: says Prism made it, and for which Prism playlist. It is the first line, so a
 * long description YouTube shortens never loses it; it counts only as a line of its own, exactly as Prism writes it.
 */
object MirrorMarker {
    private val RX = Regex("""^[ \t]*Made with Prism \((prism:[A-Za-z0-9_-]{1,64})\)[ \t]*$""", RegexOption.MULTILINE)

    fun of(prismId: String) = "Made with Prism ($prismId)"

    /** The Prism playlist [description]'s marker names, or null when it has none. */
    fun prismIdIn(description: String?): String? = description?.let { RX.find(it)?.groupValues?.get(1) }

    /** What the listener wrote, without the marker's line. */
    fun userPart(description: String): String = RX.find(description)?.let { description.removeRange(it.range) }?.trim() ?: description.trim()

    /** A mirror's description: the marker, then the Prism playlist's own words. */
    fun description(user: String, prismId: String): String {
        val words = user.trim().take(DESCRIPTION_MAX)
        return of(prismId) + (if (words.isEmpty()) "" else "\n\n$words")
    }

    /** YouTube takes 5,000 characters; the marker needs the rest. */
    private const val DESCRIPTION_MAX = 4_800
}

/** The live [MirrorAccount]: Prism's YouTube Music client. */
class YouTubeMirrorAccount(private val ytm: YouTubeMusic) : MirrorAccount {
    override suspend fun playlists(): Map<String, String> =
        ytm.libraryPlaylists().filterIsInstance<com.prism.music.data.model.PlaylistItem>().associate { it.id.removePrefix("VL") to it.title }

    override suspend fun read(id: String): RemoteList? {
        val first = try {
            ytm.playlist(id)
        } catch (e: com.prism.music.data.innertube.InnerTubeException) {
            if (e.code in 400..404) return null else throw e
        }
        if (!first.owned) return null
        val songs = first.songs.toMutableList()
        val slots = HashMap(first.setVideoIds)
        var token = first.continuation
        val seen = HashSet<String>()
        while (token != null && seen.add(token) && songs.size < 10_000) {
            // A page that fails throws: a mirror is only ever compared whole.
            val page = ytm.playlistPage(token)
            if (page.songs.isEmpty()) break
            songs += page.songs
            slots.putAll(page.setVideoIds)
            token = page.next
        }
        return RemoteList(first.title, first.description.orEmpty(), songs.map { RemoteItem(it, slots[it.id]) })
    }

    override suspend fun create(title: String, description: String, videoIds: List<String>): String? =
        ytm.createPlaylist(title, videoIds, description, "PRIVATE")?.removePrefix("VL")

    override suspend fun add(id: String, videoIds: List<String>) { ytm.addAllToPlaylist(id, videoIds) }
    override suspend fun remove(id: String, items: List<Pair<String, String>>) = ytm.removeAllFromPlaylist(id, items)
    override suspend fun move(id: String, slot: String, before: String?) = ytm.movePlaylistItem(id, slot, before)
    override suspend fun edit(id: String, title: String?, description: String?) = ytm.editPlaylist(id, title = title, description = description)
    override suspend fun delete(id: String) = ytm.deletePlaylist(id)
}
