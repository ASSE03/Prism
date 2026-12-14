package com.prism.music.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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

    private val phonePeer = SyncPeer("phone", "Phone")
    private val pcPeer = SyncPeer("pc", "PC")

    inner class Device(val me: SyncPeer, other: SyncPeer, paired: Boolean = true, debounce: Long = 100) {
        val settings = MapKind(SyncKinds.SETTING)
        val albums = MapKind(SyncKinds.ALBUM)
        val peers = MutableStateFlow(if (paired) listOf(other) else emptyList())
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
        val peers = MutableStateFlow(listOf(pcPeer))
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
        assertFalse(phone.runner.firstSync(pcPeer))
        val failed = phone.runner.status.value as SyncStatus.Failed
        assertEquals(SyncFailure.UNREACHABLE, failed.reason)
        assertTrue(failed.words.contains("same Wi-Fi"))
        // It comes back: the next exchange carries everything.
        phone.wire.down = false
        phone.albums.data["MPREb_one"] = "{}"
        assertTrue(phone.runner.firstSync(pcPeer))
        assertEquals(phone.albums.data, pc.albums.data)
    }

    @Test
    fun theFirstSyncOfTheDeviceBeingSetUpTakesTheOthersLookAndSettings() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.settings.data["accent"] = "s:BLUE"
        phone.albums.data["MPREb_phone"] = "{}"
        // The computer's settings were touched after the phone's (its stamps are later), and it has one the phone hasn't.
        Thread.sleep(5)
        pc.settings.data["accent"] = "s:RED"
        pc.settings.data["corners"] = "i:3"
        pc.albums.data["MPREb_pc"] = "{}"
        assertTrue(pc.runner.firstSync(phonePeer, takeTheirs = true))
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
        val peers = MutableStateFlow(listOf(pcPeer))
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
        val peers = MutableStateFlow(listOf(phonePeer))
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
}
