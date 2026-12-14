package com.prism.music.sync.link

import com.prism.music.connect.LinkKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Home-network sync's transport as the phone app builds it (the shared code, compiled in :app): two ends on loopback
 * find each other and exchange both ways; an unpaired caller gets nothing; peers are matched by tag only. The full
 * set of refusals (replay, reorder, alteration, frame sizes, connections cut short) runs on the desktop, where both
 * ends run on the same code: desktop/src/test/kotlin/desktop/sync/SyncLinkTest.kt.
 */
class SyncLinkPhoneTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val limits = SyncLimits(handshakeMs = 3_000, exchangeMs = 4_000, idleMs = 3_000, handlerMs = 2_500, connectMs = 1_000)
    private val loopback = InetAddress.getLoopbackAddress()
    private val nodes = ArrayList<SyncNode>()

    /** Announcements reach every browser, at 127.0.0.1. */
    private class Net {
        val ads = CopyOnWriteArrayList<SyncFound>()
        val browsers = CopyOnWriteArrayList<(SyncFound) -> Unit>()
        fun discovery() = object : SyncDiscovery {
            override fun announce(name: String, port: Int, attrs: Map<String, String>): Closeable {
                val f = SyncFound(name, listOf(InetAddress.getLoopbackAddress()), port, attrs)
                ads += f; browsers.forEach { it(f) }
                return Closeable { ads.remove(f) }
            }
            override fun browse(onFound: (SyncFound) -> Unit, onLost: (String) -> Unit): Closeable {
                browsers += onFound; ads.forEach(onFound)
                return Closeable { browsers.remove(onFound) }
            }
        }
    }

    private fun node(me: String, kind: String, pairings: MutableStateFlow<List<SyncPairing>>, net: Net, answer: String) = SyncNode(
        { me }, kind, pairings, { net.discovery() }, scope, limits, port = 0,
        admit = { it.isLoopbackAddress }, reach = { it.isLoopbackAddress },
        openServer = { ServerSocket(it, 50, loopback) }, browseAlways = true,
    ).apply { handler = SyncHandler { _, r -> answer.toByteArray() + r } }.also { nodes += it }

    @After fun tearDown() {
        nodes.forEach { it.close() }
        scope.cancel()
    }

    private fun until(cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 4_000
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(15) }
        return cond()
    }

    @Test fun phoneAndComputerExchangeBothWays() = runBlocking {
        val key = LinkKeys.hex(LinkKeys.nonce() + LinkKeys.nonce())
        val net = Net()
        val phone = node("phone-1", SyncIds.KIND_PHONE, MutableStateFlow(listOf(SyncPairing("pc-1", "My PC", key))), net, "phone:")
        val pc = node("pc-1", SyncIds.KIND_COMPUTER, MutableStateFlow(listOf(SyncPairing("phone-1", "Pixel", key))), net, "pc:")
        phone.start(); pc.start()
        assertTrue(until { phone.peers().value.size == 1 && pc.peers().value.size == 1 })
        assertEquals("My PC", phone.peers().value.single().name)
        assertArrayEquals("pc:hi".toByteArray(), phone.exchange(phone.peers().value.single(), "hi".toByteArray()))
        assertArrayEquals("phone:yo".toByteArray(), pc.exchange(pc.peers().value.single(), "yo".toByteArray()))
        // The network heard tags only.
        assertEquals(setOf(SyncIds.tag("phone-1"), SyncIds.tag("pc-1")), net.ads.map { it.attrs.getValue(SyncIds.TXT_TAG) }.toSet())
        assertTrue(net.ads.all { it.attrs.keys == setOf(SyncIds.TXT_TAG) })
    }

    @Test fun anUnpairedCallerGetsNothing() {
        val pc = node("pc-1", SyncIds.KIND_COMPUTER, MutableStateFlow(listOf(SyncPairing("phone-1", "Pixel", "ab".repeat(32)))), Net(), "pc:")
        pc.start()
        assertTrue(until { pc.listening.value })
        Socket(loopback, pc.listeningPort!!).use { s ->
            s.soTimeout = 3_000
            val hello = SyncWire.Hello("stranger-1", SyncIds.KIND_PHONE, ByteArray(32) { 9 }, LinkKeys.nonce())
            SyncWire.writeFrame(s.getOutputStream(), hello.encode())
            assertEquals("closed without a byte", -1, s.getInputStream().read())
        }
    }

    @Test fun peersAreMatchedByTagAndNamedByThePairing() {
        val pairings = listOf(SyncPairing("pc-1", "My PC", "k"), SyncPairing("pc-2", "Laptop", "k"))
        val a = InetAddress.getByName("192.168.1.20")
        val found = listOf(
            SyncFound("prism-x", listOf(a), 47323, mapOf(SyncIds.TXT_TAG to SyncIds.tag("pc-1"))),
            // Another device, a junk record, a record naming the device outright, one with only a public address.
            SyncFound("prism-y", listOf(a), 47323, mapOf(SyncIds.TXT_TAG to SyncIds.tag("someone"))),
            SyncFound("prism-z", listOf(a), 0, mapOf(SyncIds.TXT_TAG to SyncIds.tag("pc-2"))),
            SyncFound("prism-w", listOf(a), 47323, mapOf("id" to "pc-2")),
            SyncFound("prism-v", listOf(InetAddress.getByName("8.8.8.8")), 47323, mapOf(SyncIds.TXT_TAG to SyncIds.tag("pc-2"))),
        )
        assertEquals(listOf(SyncPeer("pc-1", "My PC", listOf(a), 47323)), SyncNode.match(found, pairings, "phone-1", SyncAddresses::isLocalPeer))
        // A tag is fixed, short, and not the id.
        assertEquals(SyncIds.tag("pc-1"), SyncIds.tag("pc-1"))
        assertEquals(32, SyncIds.tag("pc-1").length)
        assertFalse(SyncIds.tag("pc-1").contains("pc-1"))
        assertFalse(SyncPairing("d", "n", "secretkey").toString().contains("secretkey"))
    }
}
