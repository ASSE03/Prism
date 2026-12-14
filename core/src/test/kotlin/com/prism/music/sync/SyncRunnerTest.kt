package com.prism.music.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncPeer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The runner: the exchange over a transport, when it runs, the first sync's progress. Two devices in memory. */
class SyncRunnerTest {
    /** A device's own data: one map per kind name. */
    class MapKind(override val name: String, val data: MutableMap<String, String> = LinkedHashMap()) : RegisterKind {
        val scans = AtomicInteger()
        override fun rows(): Map<String, String> { scans.incrementAndGet(); synchronized(data) { return HashMap(data) } }
        override fun applyIncoming(changed: Map<String, String?>) = synchronized(data) {
            for ((k, v) in changed) if (v == null) data.remove(k) else data[k] = v
        }
    }

    /** Hands each request straight to the other runner's serve, as the real transport does after unsealing. */
    class Wire(private val from: SyncPeer, private val to: () -> SyncRunner) : SyncTransport {
        val requests = AtomicInteger()
        @Volatile var down = false
        override suspend fun exchange(peer: SyncPeer, bytes: ByteArray): ByteArray {
            if (down) throw java.io.IOException("no route")
            requests.incrementAndGet()
            return to().serve(from, bytes)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun end() = scope.cancel()

    /** Sync pairings with [peers] marked, as the setup leaves them after a QR pairing. */
    private fun pairs(vararg peers: SyncPeer) = MemorySyncPairings().apply { peers.forEach { pair(it.id, "made-up-key"); mark(it) } }

    private val phonePeer = SyncPeer("phone", "Phone")
    private val pcPeer = SyncPeer("pc", "PC")

    inner class Device(val me: SyncPeer, other: SyncPeer, paired: Boolean = true, debounce: Long = 100) {
        val settings = MapKind(SyncKinds.SETTING)
        val albums = MapKind(SyncKinds.ALBUM)
        val peers = if (paired) pairs(other) else pairs()
        lateinit var wire: Wire
        val runner = SyncRunner(MemorySyncStorage(), listOf(albums, settings), peers, scope, debounceMs = debounce)
    }

    private fun pair(a: Device, b: Device) {
        a.wire = Wire(a.me) { b.runner }.also { a.runner.transport = it }
        b.wire = Wire(b.me) { a.runner }.also { b.runner.transport = it }
    }

    @Test
    fun anExchangeBringsBothSidesTogether() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.albums.data["MPREb_one"] = "{\"title\":\"One\"}"
        pc.albums.data["MPREb_two"] = "{\"title\":\"Two\"}"
        assertEquals(1, phone.runner.syncAll())
        assertEquals(phone.albums.data, pc.albums.data)
        assertEquals(setOf("MPREb_one", "MPREb_two"), phone.albums.data.keys)
        val done = phone.runner.status.value as SyncStatus.Done
        assertEquals(1, done.received[SyncKinds.ALBUM])
        assertEquals(1, done.sent)
        // A delete on one side goes to the other.
        pc.albums.data.remove("MPREb_one")
        pc.runner.syncAll()
        assertEquals(setOf("MPREb_two"), phone.albums.data.keys)
    }

    @Test
    fun nothingRunsWhileNoDeviceIsPaired() = runBlocking {
        val phone = Device(phonePeer, pcPeer, paired = false)
        val pc = Device(pcPeer, phonePeer, paired = false)
        pair(phone, pc)
        phone.albums.data["MPREb_one"] = "{}"
        assertEquals(0, phone.runner.syncAll())
        phone.runner.changed()
        Thread.sleep(400)
        assertEquals(0, phone.albums.scans.get())
        assertEquals(0, phone.wire.requests.get())
        assertTrue(pc.albums.data.isEmpty())
    }

    @Test
    fun anUnpairedDeviceGetsNothing() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer, paired = false)
        pair(phone, pc)
        pc.albums.data["MPREb_secret"] = "{}"
        assertEquals(0, phone.runner.syncAll())
        assertTrue(phone.albums.data.isEmpty())
        assertEquals(SyncFailure.NOT_PAIRED, (phone.runner.status.value as SyncStatus.Failed).reason)
    }

    @Test
    fun changesInARowWaitForTheLastAndScanOnce() = runBlocking {
        val phone = Device(phonePeer, pcPeer, debounce = 300)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        repeat(5) { i ->
            phone.albums.data["MPREb_$i"] = "{}"
            phone.runner.changed()
            Thread.sleep(30)
        }
        assertEquals("nothing before the wait", 0, phone.albums.scans.get())
        Thread.sleep(900)
        assertEquals(1, phone.albums.scans.get())
        assertEquals(5, pc.albums.data.size)
        // Nothing new: a scan, but no exchange.
        val before = phone.wire.requests.get()
        phone.runner.changed()
        Thread.sleep(700)
        assertEquals(before, phone.wire.requests.get())
    }

    @Test
    fun noExchangeOffWifiButTheScanStampsTheChange() = runBlocking {
        val peers = pairs(pcPeer)
        val kind = MapKind(SyncKinds.ALBUM)
        var wifi = false
        val wire = Wire(phonePeer) { error("never called") }
        val runner = SyncRunner(MemorySyncStorage(), listOf(kind), peers, scope, transport = wire, mayExchange = { wifi })
        kind.data["MPREb_one"] = "{}"
        assertEquals(0, runner.syncAll())
        assertEquals(1, kind.scans.get())
        assertEquals(0, wire.requests.get())
        assertEquals("{}", runner.engine()!!.store.value(SyncKinds.ALBUM, "MPREb_one"))
    }

    @Test
    fun anUnreachablePeerIsReportedInPlainWords() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.wire.down = true
        assertFalse(phone.runner.runFirstSync(pcPeer))
        val failed = phone.runner.status.value as SyncStatus.Failed
        assertEquals(SyncFailure.UNREACHABLE, failed.reason)
        assertTrue(failed.words.contains("same Wi-Fi"))
        // It comes back: the next exchange carries everything.
        phone.wire.down = false
        phone.albums.data["MPREb_one"] = "{}"
        assertTrue(phone.runner.runFirstSync(pcPeer))
        assertEquals(phone.albums.data, pc.albums.data)
    }

    @Test
    fun theFirstSyncOfTheDeviceBeingSetUpTakesTheOthersLookAndSettings() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.settings.data["accent"] = "s:BLUE"
        phone.albums.data["MPREb_phone"] = "{}"
        phone.runner.engine()!!.scan()
        // The computer's settings were touched after the phone's (its stamps are later), and it has one the phone hasn't.
        Thread.sleep(5)
        pc.settings.data["accent"] = "s:RED"
        pc.settings.data["corners"] = "i:3"
        pc.albums.data["MPREb_pc"] = "{}"
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        assertEquals("s:BLUE", pc.settings.data["accent"])
        assertEquals("s:BLUE", phone.settings.data["accent"])
        assertEquals("i:3", phone.settings.data["corners"])
        assertEquals(setOf("MPREb_phone", "MPREb_pc"), phone.albums.data.keys)
        assertEquals(phone.albums.data.keys, pc.albums.data.keys)
        val done = pc.runner.status.value as SyncStatus.Done
        assertEquals(1, done.received[SyncKinds.SETTING])
        assertEquals(1, done.received[SyncKinds.ALBUM])
    }

    @Test
    fun aNewerPrismOnTheOtherSideIsSaidSo() = runBlocking {
        val peers = pairs(pcPeer)
        val newer = SyncTransport { _, _ -> SyncRunner.encode(SyncReply(error = SyncRunner.ERR_NEWER)) }
        val runner = SyncRunner(MemorySyncStorage(), listOf(MapKind(SyncKinds.ALBUM)), peers, scope, transport = newer)
        assertFalse(runner.exchangeWith(pcPeer))
        assertEquals(SyncFailure.NEWER_PRISM, (runner.status.value as SyncStatus.Failed).reason)
    }

    @Test
    fun aKindThatFailsToApplyLosesNothing() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val failing = object : RegisterKind {
            override val name = SyncKinds.ALBUM
            val data = HashMap<String, String>()
            var broken = true
            override fun rows(): Map<String, String> = HashMap(data)
            override fun applyIncoming(changed: Map<String, String?>) {
                if (broken) throw IllegalStateException("disk full")
                for ((k, v) in changed) if (v == null) data.remove(k) else data[k] = v
            }
        }
        val peers = pairs(phonePeer)
        val pc = SyncRunner(MemorySyncStorage(), listOf(failing), peers, scope)
        phone.wire = Wire(phonePeer) { pc }.also { phone.runner.transport = it }
        pc.transport = Wire(pcPeer) { phone.runner }
        phone.albums.data["MPREb_one"] = "{}"
        // The computer pulls: its store refuses the batch while the app's store fails.
        assertFalse(pc.exchangeWith(phonePeer))
        assertTrue(failing.data.isEmpty())
        failing.broken = false
        assertTrue(pc.exchangeWith(phonePeer))
        assertEquals(setOf("MPREb_one"), failing.data.keys)
    }

    @Test
    fun aKindThatSuddenlyReadsEmptyDeletesNothingElsewhere() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        repeat(12) { phone.albums.data["MPREb_$it"] = "{}" }
        phone.runner.syncAll()
        assertEquals(12, pc.albums.data.size)
        // The phone's file didn't read this time: its rows are empty.
        phone.albums.data.clear()
        phone.runner.syncAll()
        assertEquals(12, pc.albums.data.size)
        // A few taken off by hand still go across.
        repeat(12) { phone.albums.data["MPREb_$it"] = "{}" }
        phone.albums.data.remove("MPREb_0")
        phone.runner.syncAll()
        assertEquals(11, pc.albums.data.size)
    }

    /** A playlist's songs as an ordered list kind, for the first-exchange tests. */
    class ListOf(override val name: String, override val parent: String?) : ListKind {
        val data = LinkedHashMap<String, List<String>>()
        override fun lists(): Map<String, List<Member>> = synchronized(data) { data.mapValues { (_, ids) -> ids.map { Member(it, "{\"id\":\"$it\"}") } } }
        override fun applyIncoming(changed: Map<String, List<Member>>) = synchronized(data) { for ((k, v) in changed) data[k] = v.map { it.id } }
    }

    @Test
    fun aFirstExchangeOnlyAdds() = runBlocking {
        val peers = pairs(pcPeer)
        val phonePeers = pairs(phonePeer)
        val phoneAlbums = MapKind(SyncKinds.PLAYLIST)
        val phoneSongs = ListOf(SyncKinds.PLAYLIST_SONG, SyncKinds.PLAYLIST)
        val pcAlbums = MapKind(SyncKinds.PLAYLIST)
        val pcSongs = ListOf(SyncKinds.PLAYLIST_SONG, SyncKinds.PLAYLIST)
        val phone = SyncRunner(MemorySyncStorage(), listOf(phoneAlbums, phoneSongs), peers, scope, debounceMs = 50)
        val pc = SyncRunner(MemorySyncStorage(), listOf(pcAlbums, pcSongs), phonePeers, scope, debounceMs = 50)
        phone.transport = Wire(phonePeer) { pc }
        pc.transport = Wire(pcPeer) { phone }
        // Both had the same library from Bring. The computer then took a song and a playlist out, before they ever synced.
        phoneAlbums.data["prism:mix"] = "{}"; phoneAlbums.data["prism:old"] = "{}"
        phoneSongs.data["prism:mix"] = listOf("songAAAAAAA", "songBBBBBBB", "songCCCCCCC")
        phone.engine()!!.scan()
        Thread.sleep(5)
        pcAlbums.data["prism:mix"] = "{}"; pcAlbums.data["prism:old"] = "{}"
        pcSongs.data["prism:mix"] = listOf("songAAAAAAA", "songBBBBBBB", "songCCCCCCC")
        pc.engine()!!.scan()
        pcAlbums.data.remove("prism:old")
        pcSongs.data["prism:mix"] = listOf("songAAAAAAA", "songBBBBBBB")
        pc.engine()!!.scan()
        // The first exchange: nothing goes on either side.
        assertTrue(pc.exchangeWith(phonePeer))
        Thread.sleep(400)
        assertEquals(setOf("prism:mix", "prism:old"), phoneAlbums.data.keys)
        assertEquals(listOf("songAAAAAAA", "songBBBBBBB", "songCCCCCCC"), phoneSongs.data["prism:mix"])
        assertEquals(setOf("prism:mix", "prism:old"), pcAlbums.data.keys)
        assertEquals(listOf("songAAAAAAA", "songBBBBBBB", "songCCCCCCC"), pcSongs.data["prism:mix"])
        // From then on, a deletion syncs as usual.
        pcSongs.data["prism:mix"] = listOf("songAAAAAAA")
        pc.syncAll()
        assertEquals(listOf("songAAAAAAA"), phoneSongs.data["prism:mix"])
    }

    @Test
    fun aFirstExchangeSettlesBothCopiesByTheKindsRule() = runBlocking {
        // A rule like the playlists': the copy changed last ("t" in the value) wins, whatever was scanned last.
        class Timed(name: String) : RegisterKind, SeedRule {
            val inner = MapKind(name)
            override val name = name
            override fun rows() = inner.rows()
            override fun applyIncoming(changed: Map<String, String?>) = inner.applyIncoming(changed)
            override fun keepOurs(id: String, ours: String, theirs: String): Boolean? =
                ours.substringAfter("t=").toLong().compareTo(theirs.substringAfter("t=").toLong()).takeIf { it != 0 }?.let { it > 0 }
        }
        val phoneKind = Timed(SyncKinds.PLAYLIST)
        val pcKind = Timed(SyncKinds.PLAYLIST)
        val phone = SyncRunner(MemorySyncStorage(), listOf(phoneKind), pairs(pcPeer), scope)
        val pc = SyncRunner(MemorySyncStorage(), listOf(pcKind), pairs(phonePeer), scope)
        phone.transport = Wire(phonePeer) { pc }
        pc.transport = Wire(pcPeer) { phone }
        phoneKind.inner.data["prism:a"] = "Road trip t=200"
        pcKind.inner.data["prism:a"] = "Roadtrip t=100"
        phone.engine()!!.scan()
        Thread.sleep(5)
        pc.engine()!!.scan()
        assertTrue(pc.exchangeWith(phonePeer))
        assertEquals("Road trip t=200", pcKind.inner.data["prism:a"])
        assertEquals("Road trip t=200", phoneKind.inner.data["prism:a"])
        // The same the other way round (the phone starting it).
        phoneKind.inner.data["prism:b"] = "B t=1"
        pcKind.inner.data["prism:b"] = "B, newer t=2"
        val phone2 = SyncRunner(MemorySyncStorage(), listOf(phoneKind), pairs(pcPeer), scope)
        val pc2 = SyncRunner(MemorySyncStorage(), listOf(pcKind), pairs(phonePeer), scope)
        phone2.transport = Wire(phonePeer) { pc2 }
        pc2.engine()!!.scan()
        Thread.sleep(5)
        assertTrue(phone2.exchangeWith(pcPeer))
        assertEquals("B, newer t=2", phoneKind.inner.data["prism:b"])
        assertEquals("B, newer t=2", pcKind.inner.data["prism:b"])
    }
}
