package com.prism.music.data.mirror

import com.prism.music.data.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/**
 * "Keep Prism's playlists in your YouTube account" (plan-sync.md 1b) on fakes: a made-up account in memory, never
 * YouTube. Every rule of [PlaylistMirror] has a test here.
 */
class PlaylistMirrorTest {
    @get:Rule val tmp = TemporaryFolder()

    // ------------------------------------------------------------------ Fakes

    /** An 11-character video id for song [n] ("vid0000001a"). */
    private fun vid(n: Int) = "vid" + n.toString().padStart(7, '0') + "a"
    private fun song(n: Int) = Song(vid(n), "Song $n")

    /** A made-up YouTube Music account: its playlists in memory, every call counted. */
    class FakeAccount : MirrorAccount {
        class Pl(var title: String, var description: String, val items: MutableList<Pair<String, String>> = ArrayList())
        val lists = LinkedHashMap<String, Pl>()
        val calls = ArrayList<String>()
        private var nextId = 1
        private var nextSlot = 1
        var failReads = false

        fun ids(id: String) = lists.getValue(id).items.map { it.first }
        fun count(kind: String) = calls.count { it.startsWith("$kind ") }
        fun mirrorsOf(prismId: String) = lists.filterValues { MirrorMarker.prismIdIn(it.description) == prismId }.keys

        /** A playlist the listener made on YouTube (no marker). */
        fun own(title: String, vararg songs: String, description: String = "My own list"): String {
            val id = "PLown${nextId++}"
            lists[id] = Pl(title, description, songs.map { it to "slot${nextSlot++}" }.toMutableList())
            return id
        }

        override suspend fun playlists(): Map<String, String> { calls += "playlists "; return lists.mapValues { it.value.title } }
        override suspend fun read(id: String): RemoteList? {
            calls += "read $id"
            if (failReads) throw java.io.IOException("offline")
            val p = lists[id] ?: return null
            return RemoteList(p.title, p.description, p.items.map { (v, s) -> RemoteItem(Song(v, "Remote $v"), s) })
        }
        override suspend fun create(title: String, description: String, videoIds: List<String>): String {
            calls += "create $title"
            val id = "PLmirror${nextId++}"
            lists[id] = Pl(title, description, videoIds.map { it to "slot${nextSlot++}" }.toMutableList())
            return id
        }
        override suspend fun add(id: String, videoIds: List<String>) {
            calls += "add $id ${videoIds.size}"
            val p = lists.getValue(id)
            videoIds.filter { v -> p.items.none { it.first == v } }.forEach { p.items += it to "slot${nextSlot++}" }
        }
        override suspend fun remove(id: String, items: List<Pair<String, String>>) {
            calls += "remove $id ${items.size}"
            val slots = items.map { it.second }.toSet()
            lists.getValue(id).items.removeAll { it.second in slots }
        }
        override suspend fun move(id: String, slot: String, before: String?) {
            calls += "move $id"
            val items = lists.getValue(id).items
            val item = items.first { it.second == slot }
            items.remove(item)
            val at = before?.let { b -> items.indexOfFirst { it.second == b } } ?: items.size
            items.add(at, item)
        }
        override suspend fun edit(id: String, title: String?, description: String?) {
            calls += "edit $id"
            val p = lists.getValue(id)
            title?.let { p.title = it }
            description?.let { p.description = it }
        }
        override suspend fun delete(id: String) { calls += "delete $id"; lists.remove(id) }
    }

    /** Prism's own playlists in memory. */
    class FakeOwn : OwnLists {
        val lists = LinkedHashMap<String, OwnList>()
        override fun all() = lists.values.toList()
        override fun replace(id: String, title: String, description: String, songs: List<Song>) {
            lists[id] = OwnList(id, title, description, songs)
        }
        fun ids(id: String) = lists.getValue(id).songs.map { it.id }
    }

    private val own = FakeOwn()
    private val accounts = mapOf("A" to FakeAccount(), "B" to FakeAccount())
    private var account: String? = "A"
    private var on = true
    private var clock = 1_000_000L
    private val yt get() = accounts.getValue(account ?: "A")

    /** Whichever account is signed in. */
    private val current = object : MirrorAccount {
        val a get() = yt
        override suspend fun playlists() = a.playlists()
        override suspend fun read(id: String) = a.read(id)
        override suspend fun create(title: String, description: String, videoIds: List<String>) = a.create(title, description, videoIds)
        override suspend fun add(id: String, videoIds: List<String>) = a.add(id, videoIds)
        override suspend fun remove(id: String, items: List<Pair<String, String>>) = a.remove(id, items)
        override suspend fun move(id: String, slot: String, before: String?) = a.move(id, slot, before)
        override suspend fun edit(id: String, title: String?, description: String?) = a.edit(id, title, description)
        override suspend fun delete(id: String) = a.delete(id)
    }

    private val storeFile by lazy { tmp.newFolder("library").resolve(MirrorStore.FILE) }
    private fun mirror(store: MirrorStore = MirrorStore(storeFile), lists: OwnLists = own) =
        PlaylistMirror(store, lists, current, { account }, { on }, { clock })

    private fun prism(id: String, title: String, vararg n: Int, description: String = "") {
        own.lists[id] = OwnList(id, title, description, n.map { song(it) })
    }

    private fun sync(m: PlaylistMirror, changedOnly: Boolean = false) = runBlocking { m.sync(changedOnly) }
    private fun mirrorOf(prismId: String): String = yt.mirrorsOf(prismId).single()

    // ------------------------------------------------------------------ Tests

    @Test fun eachPrismPlaylistGetsAPrivateMirrorWithTheMarkerAndItsSongsInOrder() {
        prism("prism:road", "Road trip", 3, 1, 2, description = "For the drive")
        val r = sync(mirror())
        assertEquals(1, r.created)
        val id = mirrorOf("prism:road")
        val p = yt.lists.getValue(id)
        assertEquals("Road trip", p.title)
        assertEquals("Made with Prism (prism:road)\n\nFor the drive", p.description)
        assertEquals(listOf(vid(3), vid(1), vid(2)), yt.ids(id))
        // Made once: the next sync only reads it.
        sync(mirror())
        assertEquals(1, yt.count("create"))
    }

    @Test fun offOrSignedOutNothingHappensAtAll() {
        prism("prism:a", "A list", 1)
        on = false
        assertTrue(sync(mirror()).skipped)
        on = true; account = null
        assertTrue(sync(mirror()).skipped)
        assertTrue(accounts.values.all { it.calls.isEmpty() })
    }

    @Test fun prismsAddsRemovesAndReorderingArePushedWithFewCalls() {
        prism("prism:a", "Mix", 1, 2, 3, 4, 5)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        yt.calls.clear()
        // Song 2 out, 6 and 7 in, 5 to the front.
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(5, 1, 3, 6, 4, 7).map { song(it) })
        val r = sync(m, changedOnly = true)
        assertEquals(1, r.pushed)
        assertEquals(listOf(5, 1, 3, 6, 4, 7).map { vid(it) }, yt.ids(id))
        assertEquals("one batch out", 1, yt.count("remove"))
        assertEquals("one batch in", 1, yt.count("add"))
        // 5 to the front and 6 before 4: two moves, not one per song.
        assertEquals(2, yt.count("move"))
        assertEquals(listOf(5, 1, 3, 6, 4, 7).map { vid(it) }, own.ids("prism:a"))
    }

    @Test fun anEditOnlyHereReadsOnlyThatPlaylist() {
        prism("prism:a", "One", 1); prism("prism:b", "Two", 2)
        val m = mirror()
        sync(m)
        yt.calls.clear()
        own.lists["prism:b"] = own.lists.getValue("prism:b").copy(songs = listOf(song(2), song(9)))
        sync(m, changedOnly = true)
        assertEquals(listOf("read ${mirrorOf("prism:b")}"), yt.calls.filter { it.startsWith("read") }.distinct())
        yt.calls.clear()
        sync(m, changedOnly = true)
        assertTrue("nothing changed here: no call", yt.calls.isEmpty())
    }

    @Test fun aMirrorChangedElsewhereUpdatesThePrismPlaylist() {
        prism("prism:a", "Gym", 1, 2, 3, description = "Loud")
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        // On another device: song 4 added, 1 taken out, 3 moved first, renamed, description changed (marker kept).
        runBlocking {
            yt.add(id, listOf(vid(4)))
            yt.remove(id, listOf(vid(1) to yt.lists.getValue(id).items.first { it.first == vid(1) }.second))
            val s3 = yt.lists.getValue(id).items.first { it.first == vid(3) }.second
            val s2 = yt.lists.getValue(id).items.first { it.first == vid(2) }.second
            yt.move(id, s3, s2)
            yt.edit(id, "Gym 2026", "Made with Prism (prism:a)\n\nVery loud")
        }
        yt.calls.clear()
        val r = sync(m)
        assertEquals(1, r.pulled)
        val now = own.lists.getValue("prism:a")
        assertEquals(listOf(3, 2, 4).map { vid(it) }, now.songs.map { it.id })
        assertEquals("Gym 2026", now.title)
        assertEquals("Very loud", now.description)
        assertEquals("nothing written back", 0, yt.calls.count { !it.startsWith("read") })
    }

    @Test fun aRenameHereIsPushedAndTheMarkerKept() {
        prism("prism:a", "Old name", 1, description = "Words")
        val m = mirror()
        sync(m)
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(title = "New name", description = "New words")
        sync(m, changedOnly = true)
        val p = yt.lists.getValue(mirrorOf("prism:a"))
        assertEquals("New name", p.title)
        assertEquals("Made with Prism (prism:a)\n\nNew words", p.description)
        assertEquals(1, yt.count("edit"))
    }

    @Test fun editsOnBothSidesAreMerged() {
        prism("prism:a", "Both", 1, 2, 3, 4)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        // Here: 2 out, 5 in. There: 4 out, 6 in.
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(1, 3, 4, 5).map { song(it) })
        runBlocking {
            yt.remove(id, listOf(vid(4) to yt.lists.getValue(id).items.first { it.first == vid(4) }.second))
            yt.add(id, listOf(vid(6)))
        }
        sync(m)
        val want = listOf(1, 3, 5, 6).map { vid(it) }
        assertEquals(want, own.ids("prism:a"))
        assertEquals(want, yt.ids(id))
    }

    @Test fun aDeletedPrismPlaylistDeletesItsOwnMirrorOnly() {
        prism("prism:a", "Going", 1); prism("prism:b", "Staying", 2)
        val mine = yt.own("Going", vid(1))
        val m = mirror()
        sync(m)
        val goingMirror = mirrorOf("prism:a")
        own.lists.remove("prism:a")
        m.deleted("prism:a")
        val r = sync(m, changedOnly = true)
        assertEquals(1, r.deleted)
        assertFalse(goingMirror in yt.lists)
        assertTrue("the listener's own playlist of the same name stays", mine in yt.lists)
        assertEquals(1, yt.mirrorsOf("prism:b").size)
        assertEquals(listOf("delete $goingMirror"), yt.calls.filter { it.startsWith("delete") })
    }

    @Test fun aPlaylistWithoutTheMarkerIsNeverEditedOrDeleted() {
        // The listener's own playlists, one with Prism's title, one with a marker-like line that isn't the marker.
        val same = yt.own("Chill", vid(1), vid(2))
        val near = yt.own("Chill", vid(3), description = "Made with Prism, sort of")
        prism("prism:c", "Chill", 1, 2, 5)
        val m = mirror()
        sync(m)
        val mirrorId = mirrorOf("prism:c")
        assertTrue(mirrorId != same && mirrorId != near)
        // The listener takes the marker out of the mirror: it's theirs now. Prism lets it go and never touches it.
        runBlocking { yt.edit(mirrorId, null, "All mine now") }
        own.lists["prism:c"] = own.lists.getValue("prism:c").copy(songs = listOf(song(9)))
        yt.calls.clear()
        val r = sync(m)
        assertEquals(1, r.released)
        own.lists.remove("prism:c"); m.deleted("prism:c")
        sync(m)
        val touched = yt.calls.filter { c -> listOf("add", "remove", "move", "edit", "delete").any { c.startsWith("$it ") } }
        assertTrue("no write to any unmarked playlist: $touched", touched.none { it.contains(same) || it.contains(near) || it.contains(mirrorId) })
        assertEquals(listOf(vid(1), vid(2)), yt.ids(same))
        assertEquals(listOf(vid(1), vid(2), vid(5)), yt.ids(mirrorId))
        assertEquals("All mine now", yt.lists.getValue(mirrorId).description)
    }

    @Test fun aMirrorDeletedOnYouTubeDropsTheLinkAndIsNotMadeAgain() {
        prism("prism:a", "Kept", 1, 2)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        runBlocking { yt.delete(id) }
        clock += PlaylistMirror.NEW_MS + 1
        val r = sync(m)
        assertEquals(1, r.released)
        assertEquals("the Prism playlist stays", listOf(vid(1), vid(2)), own.ids("prism:a"))
        repeat(3) { sync(m) }
        assertEquals("no loop of making it again", 1, yt.count("create"))
        assertTrue(yt.mirrorsOf("prism:a").isEmpty())
        assertTrue(m.mirrorIds().isEmpty())
    }

    @Test fun aNewMirrorYouTubeDoesntShowYetIsNotTakenForDeleted() {
        prism("prism:a", "Fresh", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        val p = yt.lists.remove(id)!!
        val r = sync(m)
        assertEquals(0, r.released)
        assertEquals(1, r.failed)
        yt.lists[id] = p
        assertEquals(setOf(id), m.mirrorIds())
    }

    @Test fun aReadThatFailsChangesNothing() {
        prism("prism:a", "Net", 1, 2)
        val m = mirror()
        sync(m)
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(2)))
        yt.failReads = true
        val r = sync(m)
        assertTrue(r.failed > 0)
        assertEquals(0, yt.calls.count { c -> listOf("add", "remove", "move", "edit", "delete").any { c.startsWith("$it ") } })
        yt.failReads = false
        sync(m, changedOnly = true)
        assertEquals(listOf(vid(2)), yt.ids(mirrorOf("prism:a")))
    }

    @Test fun linksArePerAccountAndSignOutStopsEverything() {
        prism("prism:a", "Shared", 1, 2)
        val m = mirror()
        sync(m)
        val inA = accounts.getValue("A").mirrorsOf("prism:a").single()
        // Signed out: an edit waits, nothing is called.
        account = null
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1), song(2), song(3)))
        assertTrue(sync(m).skipped)
        // Another account: its own mirror; the first account's is left alone.
        account = "B"
        sync(m)
        val inB = accounts.getValue("B").mirrorsOf("prism:a").single()
        assertEquals(listOf(1, 2, 3).map { vid(it) }, accounts.getValue("B").ids(inB))
        assertEquals(listOf(1, 2).map { vid(it) }, accounts.getValue("A").ids(inA))
        assertEquals(setOf(inB), m.mirrorIds())
        // Back to the first: its link is still there, nothing new is made, and the edit reaches it.
        account = "A"
        sync(m)
        assertEquals(1, accounts.getValue("A").count("create"))
        assertEquals(listOf(1, 2, 3).map { vid(it) }, accounts.getValue("A").ids(inA))
        // A delete reaches each account's mirror, at its next sync there.
        own.lists.remove("prism:a"); m.deleted("prism:a")
        sync(m)
        assertFalse(inA in accounts.getValue("A").lists)
        assertTrue(inB in accounts.getValue("B").lists)
        account = "B"; sync(m)
        assertFalse(inB in accounts.getValue("B").lists)
    }

    @Test fun anotherDeviceLinksToTheMirrorAlreadyMadeInsteadOfMakingASecond() {
        prism("prism:a", "Both devices", 1, 2)
        sync(mirror())
        // The desktop: the same Prism playlist (home-network sync brought it), its own links file, one more song.
        val desktop = FakeOwn().apply { lists["prism:a"] = OwnList("prism:a", "Both devices", "", listOf(song(1), song(2), song(3))) }
        val r = sync(mirror(MirrorStore(tmp.newFolder("desktop").resolve(MirrorStore.FILE)), desktop))
        assertEquals(1, r.linked)
        assertEquals(1, yt.count("create"))
        assertEquals(listOf(1, 2, 3).map { vid(it) }, yt.ids(mirrorOf("prism:a")))
    }

    @Test fun aLongPlaylistIsMadeThenFilledInBatches() {
        prism("prism:big", "Big", *(1..120).toList().toIntArray())
        sync(mirror())
        val id = mirrorOf("prism:big")
        assertEquals((1..120).map { vid(it) }, yt.ids(id))
        assertEquals(listOf("create Big", "add $id 70"), yt.calls.filter { it.startsWith("create") || it.startsWith("add") })
    }

    @Test fun filesOnTheDeviceStayInPrismWhereTheyWere() {
        val file = Song("local:42", "My recording")
        own.lists["prism:f"] = OwnList("prism:f", "Mixed", "", listOf(song(1), file, song(2)))
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:f")
        assertEquals(listOf(vid(1), vid(2)), yt.ids(id))
        runBlocking { yt.add(id, listOf(vid(3))) }
        sync(m)
        assertEquals(listOf(vid(1), "local:42", vid(2), vid(3)), own.ids("prism:f"))
    }

    @Test fun theMarkerIsALineOfItsOwn() {
        assertEquals("prism:abc", MirrorMarker.prismIdIn("Made with Prism (prism:abc)"))
        assertEquals("prism:abc", MirrorMarker.prismIdIn("Made with Prism (prism:abc)\n\nWords"))
        // Moved to the end by the listener: still Prism's.
        assertEquals("prism:abc", MirrorMarker.prismIdIn("Words\n\nMade with Prism (prism:abc)\n"))
        assertNull(MirrorMarker.prismIdIn("Made with Prism (prism:abc) and then more"))
        assertNull(MirrorMarker.prismIdIn("Words Made with Prism (prism:abc)"))
        assertNull(MirrorMarker.prismIdIn("Made with Prism, sort of"))
        assertNull(MirrorMarker.prismIdIn(null))
        assertEquals("Words", MirrorMarker.userPart("Made with Prism (prism:abc)\n\nWords"))
        assertEquals("Words", MirrorMarker.userPart("Words\n\nMade with Prism (prism:abc)"))
        assertEquals("", MirrorMarker.userPart(MirrorMarker.description("", "prism:x")))
        // A long description is cut, never the marker.
        val long = MirrorMarker.description("x".repeat(9_000), "prism:x")
        assertTrue(long.length <= 5_000)
        assertEquals("prism:x", MirrorMarker.prismIdIn(long.take(200)))
    }

    @Test fun mergeRules() {
        val b = listOf("a", "b", "c")
        assertEquals(listOf("a", "c", "d"), PlaylistMirror.mergeIds(b, listOf("a", "c", "d"), b))
        assertEquals(listOf("c", "a"), PlaylistMirror.mergeIds(b, b, listOf("c", "a")))
        assertEquals(listOf("a", "d", "e"), PlaylistMirror.mergeIds(b, listOf("a", "c", "d"), listOf("a", "b", "e")))
        assertEquals(listOf("x", "y"), PlaylistMirror.mergeIds(emptyList(), listOf("x"), listOf("y", "x"), baseKnown = false))
        assertEquals("there", PlaylistMirror.mergeText("base", "base", "there"))
        assertEquals("here", PlaylistMirror.mergeText("base", "here", "there"))
    }

    @Test fun movesPutAnyOrderRightWithTheFewestMoves() {
        val rnd = Random(7)
        repeat(300) {
            val target = (1..rnd.nextInt(0, 12)).map { "s$it" }
            val current = target.shuffled(rnd)
            val moves = PlaylistMirror.moves(current, target)
            val list = current.toMutableList()
            for ((s, before) in moves) { list.remove(s); list.add(before?.let { list.indexOf(it) } ?: list.size, s) }
            assertEquals(target, list)
            assertTrue(moves.size <= target.size)
        }
        assertEquals(1, PlaylistMirror.moves(listOf("b", "c", "d", "a"), listOf("a", "b", "c", "d")).size)
    }

    @Test fun theAccountKeyIsAHashAndTheSameOnEveryDevice() {
        val k = MirrorStore.accountKeyOf("made-up-channel-id||", "")
        assertNotNull(k)
        assertEquals(k, MirrorStore.accountKeyOf("made-up-channel-id||", "someone@example.com"))
        assertFalse(k!!.contains("made-up"))
        assertNull(MirrorStore.accountKeyOf("", " "))
        assertEquals(MirrorStore.accountKeyOf("", "Someone@Example.com"), MirrorStore.accountKeyOf("||", "someone@example.com"))
    }

    @Test fun linksSurviveARestart() {
        prism("prism:a", "Kept", 1)
        sync(mirror())
        val again = mirror(MirrorStore(storeFile))
        assertEquals(setOf(mirrorOf("prism:a")), again.mirrorIds())
        sync(again)
        assertEquals(1, yt.count("create"))
    }
}
