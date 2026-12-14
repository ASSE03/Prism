package desktop.sync

import com.prism.music.connect.LinkKeys
import com.prism.music.sync.link.SyncAddresses
import com.prism.music.sync.link.SyncException
import com.prism.music.sync.link.SyncHandler
import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncLimits
import com.prism.music.sync.link.SyncNode
import com.prism.music.sync.link.SyncPairing
import com.prism.music.sync.link.SyncPeer
import com.prism.music.sync.link.SyncWire
import desktop.connect.NetworkCard
import desktop.signin.connect.PairingStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Home-network sync's transport (plan-sync.md Part 2), end to end on this computer's loopback: a "phone" end (the shared
 * [SyncNode] as the phone runs it) and a "desktop" end (this app's own wiring, [DesktopSyncLink], on a [PairingStore]),
 * finding each other on an in-memory network. And what the transport has to refuse: an unpaired device, another device
 * answering, replayed, reordered or altered frames, frames too long, connections cut short.
 */
class SyncLinkTest {
    @get:Rule val tmp = TemporaryFolder()

    private val limits = SyncLimits(maxMessage = 64 * 1024, handshakeMs = 3_000, exchangeMs = 4_000, idleMs = 3_000, handlerMs = 2_500, connectMs = 1_000)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val net = FakeSyncNetwork()
    private val key = LinkKeys.nonce() + LinkKeys.nonce()
    private val keyHex = LinkKeys.hex(key)
    private lateinit var store: PairingStore
    private lateinit var desktop: SyncNode
    private lateinit var phone: SyncNode
    private val phonePairings = MutableStateFlow<List<SyncPairing>>(emptyList())
    private val desktopAsked = AtomicInteger()
    private val phoneAsked = AtomicInteger()

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        store = PairingStore(tmp.newFolder("data"))
        desktop = DesktopSyncLink.create(
            store, { net.finder() }, scope,
            home = { NetworkCard.Home(InetAddress.getByName("127.0.0.1") as Inet4Address, 8) },
            limits = limits, port = 0, allowLoopback = true,
        ).apply { handler = SyncHandler { _, r -> desktopAsked.incrementAndGet(); "pc:".toByteArray() + r } }
        phone = SyncNode(
            me = { PHONE }, kind = SyncIds.KIND_PHONE, pairings = phonePairings, discovery = { net.discovery() }, scope = scope,
            limits = limits, port = 0, admit = { it.isLoopbackAddress }, reach = { it.isLoopbackAddress },
            openServer = { ServerSocket(it, 50, InetAddress.getLoopbackAddress()) }, browseAlways = true,
        ).apply { handler = SyncHandler { _, r -> phoneAsked.incrementAndGet(); "phone:".toByteArray() + r } }
    }

    @After fun tearDown() {
        if (::desktop.isInitialized) desktop.close()
        if (::phone.isInitialized) phone.close()
        scope.cancel()
    }

    /** The two paired for sync, as a QR scan leaves them: the same key on both, the desktop knowing it's a phone. */
    private fun pairBoth() {
        store.save(PHONE, "Test Pixel", keyHex)
        store.noteKind(PHONE, SyncIds.KIND_PHONE)
        phonePairings.value = listOf(SyncPairing(store.device, "Test PC", keyHex))
    }

    private fun startBoth(): Pair<SyncPeer, SyncPeer> {
        pairBoth()
        desktop.start(); phone.start()
        assertTrue(until { desktop.listening.value && phone.listening.value })
        assertTrue("they find each other", until { phone.peers().value.size == 1 && desktop.peers().value.size == 1 })
        return phone.peers().value.single() to desktop.peers().value.single()
    }

    private fun desktopPort() = desktop.listeningPort!!

    // ------------------------------------------------------------ Working

    @Test fun pairedPhoneAndDesktopFindEachOtherAndExchangeBothWays() = runBlocking {
        val (pc, ph) = startBoth()
        assertEquals(SyncPeer(store.device, "Test PC", listOf(InetAddress.getLoopbackAddress()), desktopPort()), pc)
        assertEquals("Test Pixel", ph.name)
        assertArrayEquals("pc:hello".toByteArray(), phone.exchange(pc, "hello".toByteArray()))
        assertArrayEquals("phone:back".toByteArray(), desktop.exchange(ph, "back".toByteArray()))
        // Several requests over one session (one handshake), binary and empty ones too.
        val bytes = ByteArray(40_000) { it.toByte() }
        val answers = phone.session(pc) { c -> listOf(c.exchange(bytes), c.exchange(ByteArray(0)), c.exchange("x".toByteArray())) }
        assertArrayEquals("pc:".toByteArray() + bytes, answers[0])
        assertArrayEquals("pc:".toByteArray(), answers[1])
        assertArrayEquals("pc:x".toByteArray(), answers[2])
        assertEquals(4, desktopAsked.get())
        assertTrue("sessions end when done", until { desktop.connections == 0 && phone.connections == 0 })
    }

    @Test fun theNetworkHearsOnlyAHashOfTheDeviceId() {
        startBoth()
        val ads = net.announced
        assertEquals(2, ads.size)
        for (ad in ads) {
            assertEquals(setOf(SyncIds.TXT_TAG), ad.attrs.keys)
            assertEquals(32, ad.attrs.getValue(SyncIds.TXT_TAG).length)
            for (secret in listOf(PHONE, store.device, "Test Pixel", "Test PC", keyHex)) {
                assertFalse(ad.name.contains(secret) || ad.attrs.values.any { it.contains(secret) })
            }
        }
        assertEquals(setOf(SyncIds.tag(PHONE), SyncIds.tag(store.device)), ads.map { it.attrs[SyncIds.TXT_TAG] }.toSet())
    }

    @Test fun listensOnlyWhileThereIsASyncPairing() {
        desktop.start(); phone.start()
        // Nothing paired: nothing listens, is announced or looked for.
        Thread.sleep(200)
        assertFalse(desktop.listening.value || phone.listening.value)
        assertNull(desktop.listeningPort)
        assertEquals(0, net.browsing)
        assertTrue(net.everAnnounced.isEmpty())
        // A TV paired with the computer isn't a sync pairing.
        store.save("tv-device", "Living room TV", keyHex)
        store.noteKind("tv-device", "tv")
        Thread.sleep(200)
        assertFalse(desktop.listening.value)
        // A phone is.
        pairBoth()
        assertTrue(until { desktop.listening.value && phone.listening.value })
        assertEquals(2, net.browsing)
        // Forgotten on both sides: listening, announcing and looking stop.
        store.forget(PHONE)
        phonePairings.value = emptyList()
        assertTrue(until { !desktop.listening.value && !phone.listening.value })
        assertNull(desktop.listeningPort)
        assertTrue(net.announced.isEmpty())
        assertEquals(0, net.browsing)
        assertEquals(0, net.discoveriesOpen)
    }

    @Test fun aPhoneLooksOnlyWhileItsSyncWantsToKnow() = runBlocking {
        pairBoth()
        desktop.start()
        val lazy = SyncNode(
            me = { PHONE }, kind = SyncIds.KIND_PHONE, pairings = phonePairings, discovery = { net.discovery() }, scope = scope,
            limits = limits, port = 0, admit = { it.isLoopbackAddress }, reach = { it.isLoopbackAddress },
            openServer = { ServerSocket(it, 50, InetAddress.getLoopbackAddress()) },
        )
        try {
            lazy.start()
            assertTrue(until { lazy.listening.value })
            // Listening and announced, so the computer finds it, but not looking itself.
            assertTrue(until { desktop.peers().value.size == 1 })
            assertFalse(lazy.browsing)
            assertTrue(lazy.peers().value.isEmpty())
            // The sync engine wants to know: it looks, and finds the computer.
            val watching = scope.launch { lazy.peers().collect { } }
            assertTrue(until { lazy.browsing && lazy.peers().value.size == 1 })
            watching.cancel()
            assertTrue(until { !lazy.browsing })
        } finally {
            lazy.close()
        }
    }

    @Test fun anotherDevicesAnnouncementIsNotAPeer() {
        startBoth()
        net.announce("prism-stranger", 4242, mapOf(SyncIds.TXT_TAG to SyncIds.tag("someone-else")))
        net.announce("prism-junk", 4243, mapOf("id" to PHONE))
        Thread.sleep(200)
        assertEquals(listOf(store.device), phone.peers().value.map { it.device })
        assertEquals(listOf(PHONE), desktop.peers().value.map { it.device })
    }

    @Test fun handlerErrorsComeBackAsCodesAndTheSessionGoesOn() = runBlocking {
        val (pc, _) = startBoth()
        desktop.handler = SyncHandler { _, r -> if (r.decodeToString() == "boom") error("secret detail") else r }
        phone.session(pc) { c ->
            val e = runCatching { c.exchange("boom".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.REMOTE, e.reason)
            assertEquals("failed", e.message)
            assertArrayEquals("ok".toByteArray(), c.exchange("ok".toByteArray()))
        }
        desktop.handler = null
        val e = runCatching { phone.exchange(pc, "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.REMOTE, e.reason)
        assertEquals("unavailable", e.message)
    }

    // ------------------------------------------------------------ Who gets answered

    @Test fun anUnpairedDeviceGetsNothing() {
        startBoth()
        // A device the computer doesn't know: its hello is met with a closed connection, not a byte.
        RawCaller(desktopPort(), "stranger-device").use { c ->
            assertNull(c.hello())
            assertTrue(c.closedOnUs())
        }
        // A phone paired for Connect but not as a phone for sync (a TV, say) gets nothing either.
        store.save("tv-device", "Living room TV", keyHex)
        store.noteKind("tv-device", "tv")
        RawCaller(desktopPort(), "tv-device").use { c -> assertNull(c.hello()) }
        // The real client, unpaired on the other side, is refused.
        val stranger = SyncNode({ "stranger-device" }, SyncIds.KIND_PHONE, MutableStateFlow(listOf(SyncPairing(store.device, "PC", keyHex))), { null }, scope, limits, reach = { it.isLoopbackAddress })
        val e = runCatching { runBlocking { stranger.exchange(desktop.peersFor(store.device), "x".toByteArray()) } }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.REFUSED, e.reason)
        assertEquals(0, desktopAsked.get())
    }

    @Test fun aWrongKeyIsRefusedAndNothingIsSealed() {
        startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            assertNotNull("a paired device id gets the hello back", c.hello())
            assertFalse("but without the key it never gets a proof", c.handshake(LinkKeys.nonce() + LinkKeys.nonce()))
            assertNull("nothing at all comes back after a wrong proof", c.proofBack)
            assertTrue(c.closedOnUs())
        }
        assertEquals(0, desktopAsked.get())
    }

    @Test fun anotherDeviceAnsweringIsRefused() = runBlocking {
        pairBoth()
        // Something else at the address it was found on: another id, or the right id without the key.
        for ((id, k) in listOf("someone-else" to key, store.device to null)) {
            RawAnswerer(id, k).use { fake ->
                val peer = SyncPeer(store.device, "Test PC", listOf(InetAddress.getLoopbackAddress()), fake.port)
                val e = runCatching { phone.exchange(peer, "secret".toByteArray()) }.exceptionOrNull() as SyncException
                assertEquals(SyncException.Reason.REFUSED, e.reason)
            }
        }
    }

    @Test fun onlyLocalAddressesAreCalledOrAnswered() = runBlocking {
        for (a in listOf("192.168.1.20", "10.0.0.7", "172.16.4.2", "169.254.1.1", "fe80::1", "fd12:3456::1")) {
            assertTrue(a, SyncAddresses.isLocalPeer(InetAddress.getByName(a)))
        }
        for (a in listOf("8.8.8.8", "100.93.1.1", "2001:4860::8888", "127.0.0.1", "::1", "224.0.0.251", "0.0.0.0")) {
            assertFalse(a, SyncAddresses.isLocalPeer(InetAddress.getByName(a)))
        }
        // The desktop answers its home card's network only.
        val home = listOf(InetAddress.getByName("192.168.1.10") to 24)
        assertTrue(DesktopSyncLink.admits(InetAddress.getByName("192.168.1.77"), home, allowLoopback = false))
        assertFalse(DesktopSyncLink.admits(InetAddress.getByName("192.168.2.77"), home, allowLoopback = false))
        assertFalse(DesktopSyncLink.admits(InetAddress.getByName("8.8.8.8"), listOf(InetAddress.getByName("8.8.8.1") to 24), allowLoopback = false))
        assertFalse(DesktopSyncLink.admits(InetAddress.getLoopbackAddress(), home, allowLoopback = false))
        // A peer said to be somewhere public is never called.
        pairBoth()
        val real = SyncNode({ PHONE }, SyncIds.KIND_PHONE, phonePairings, { null }, scope, limits)
        val e = runCatching { real.exchange(SyncPeer(store.device, "PC", listOf(InetAddress.getByName("8.8.8.8")), 47323), "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.UNREACHABLE, e.reason)
    }

    @Test fun aPairingForgottenMidSessionGetsNoMoreAnswers() = runBlocking {
        val (pc, _) = startBoth()
        phone.session(pc) { c ->
            assertArrayEquals("pc:1".toByteArray(), c.exchange("1".toByteArray()))
            store.forget(PHONE)
            val e = runCatching { c.exchange("2".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.BROKEN, e.reason)
        }
        assertEquals(1, desktopAsked.get())
    }

    // ------------------------------------------------------------ Frames

    @Test fun aReplayedRequestIsRefused() {
        startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            val one = c.seal("one".toByteArray())
            c.send(one)
            assertArrayEquals("pc:one".toByteArray(), c.read()!!.second)
            c.send(one)
            assertNull(c.read())
            assertTrue(c.closedOnUs())
        }
        assertEquals(1, desktopAsked.get())
        // Nor does a frame from one session open in another.
        val captured = RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            c.seal("captured".toByteArray()).also { c.send(it); assertNotNull(c.read()) }
        }
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            c.send(captured)
            assertNull(c.read())
        }
        assertEquals(2, desktopAsked.get())
    }

    @Test fun reorderedRequestsAreRefused() {
        startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            val first = c.seal("first".toByteArray())
            val second = c.seal("second".toByteArray())
            c.send(second)
            c.send(first)
            assertNull(c.read())
            assertTrue(c.closedOnUs())
        }
        assertEquals(0, desktopAsked.get())
    }

    @Test fun anAlteredRequestIsRefused() {
        startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            val f = c.seal("pay me".toByteArray())
            f[f.size / 2] = (f[f.size / 2].toInt() xor 0x01).toByte()
            c.send(f)
            assertNull(c.read())
            assertTrue(c.closedOnUs())
        }
        // A frame sealed as something other than a request isn't one either.
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            c.send(c.seal("x".toByteArray(), type = SyncWire.ANSWER))
            assertNull(c.read())
        }
        assertEquals(0, desktopAsked.get())
    }

    @Test fun replayedOrAlteredAnswersAreRefusedByTheCaller() = runBlocking {
        pairBoth()
        // An answer played twice: the second turns up as the next exchange's answer and doesn't open.
        RawAnswerer(store.device, key) { _, input, out, ch ->
            RawAnswerer.request(input, ch!!)
            val answer = ch.seal(byteArrayOf(SyncWire.ANSWER) + "a".toByteArray())
            SyncWire.writeFrame(out, answer)
            SyncWire.writeFrame(out, answer)
            RawAnswerer.request(input, ch)
            Thread.sleep(500)
        }.use { fake ->
            val peer = SyncPeer(store.device, "Test PC", listOf(InetAddress.getLoopbackAddress()), fake.port)
            phone.session(peer) { c ->
                assertArrayEquals("a".toByteArray(), c.exchange("1".toByteArray()))
                val e = runCatching { c.exchange("2".toByteArray()) }.exceptionOrNull() as SyncException
                assertEquals(SyncException.Reason.BROKEN, e.reason)
            }
        }
        // An altered answer.
        RawAnswerer(store.device, key) { _, input, out, ch ->
            RawAnswerer.request(input, ch!!)
            val answer = ch.seal(byteArrayOf(SyncWire.ANSWER) + "a".toByteArray())
            answer[answer.size - 1] = (answer[answer.size - 1].toInt() xor 0x40).toByte()
            SyncWire.writeFrame(out, answer)
            Thread.sleep(500)
        }.use { fake ->
            val peer = SyncPeer(store.device, "Test PC", listOf(InetAddress.getLoopbackAddress()), fake.port)
            val e = runCatching { phone.exchange(peer, "1".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.BROKEN, e.reason)
        }
    }

    @Test fun oversizedFramesAreRefused() = runBlocking {
        val (pc, _) = startBoth()
        // Before the handshake: anything over 512 bytes ends the connection, unread, with nothing said.
        RawCaller(desktopPort(), PHONE).use { c ->
            c.output.write(byteArrayOf(0, 0, 2, 1)); c.output.write(ByteArray(513)); c.output.flush()
            assertTrue(c.closedOnUs())
        }
        // After it: a frame announced over the message limit is refused before a byte of it is read.
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            val n = limits.maxMessage + SyncWire.SEAL_OVERHEAD + 1
            c.output.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
            c.output.flush()
            assertTrue(c.closedOnUs())
        }
        // A frame length of 2 GB never makes it allocate.
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            c.output.write(byteArrayOf(0x7f, -1, -1, -1)); c.output.flush()
            assertTrue(c.closedOnUs())
        }
        assertEquals(0, desktopAsked.get())
        // The caller's own: a request over the limit isn't sent, and the session goes on.
        phone.session(pc) { c ->
            val e = runCatching { c.exchange(ByteArray(limits.maxMessage + 1)) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.TOO_BIG, e.reason)
            assertArrayEquals("pc:ok".toByteArray(), c.exchange("ok".toByteArray()))
        }
        // An answer over the limit is an error code, not a huge frame.
        desktop.handler = SyncHandler { _, _ -> ByteArray(limits.maxMessage + 1) }
        val big = runCatching { phone.exchange(pc, "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.REMOTE, big.reason)
        assertEquals("too-big", big.message)
        // And a frame announced over the limit from the other side is refused by the caller.
        RawAnswerer(store.device, key) { _, input, out, ch ->
            RawAnswerer.request(input, ch!!)
            out.write(byteArrayOf(0x7f, -1, -1, -1)); out.flush()
            Thread.sleep(500)
        }.use { fake ->
            val peer = SyncPeer(store.device, "Test PC", listOf(InetAddress.getLoopbackAddress()), fake.port)
            val e = runCatching { phone.exchange(peer, "1".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.BROKEN, e.reason)
        }
    }

    // ------------------------------------------------------------ Cut short

    @Test fun aRequestCutShortNeverReachesTheEngine() {
        startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            val f = c.seal("half of this".toByteArray())
            c.output.write(byteArrayOf(0, 0, 0, f.size.toByte()))
            c.output.write(f, 0, f.size / 2)
            c.output.flush()
        }
        // Gone mid-handshake too.
        RawCaller(desktopPort(), PHONE).use { c -> assertNotNull(c.hello()) }
        assertTrue("the connections end", until { desktop.connections == 0 })
        assertEquals(0, desktopAsked.get())
        // And the next phone gets on as if nothing happened.
        val pc = phone.peersAfterStart()
        runBlocking { assertArrayEquals("pc:after".toByteArray(), phone.exchange(pc, "after".toByteArray())) }
    }

    @Test fun anAnswerCutShortFailsTheExchangeAndLeavesNothingBehind() = runBlocking {
        pairBoth()
        RawAnswerer(store.device, key) { s, input, out, ch ->
            RawAnswerer.request(input, ch!!)
            val answer = ch.seal(byteArrayOf(SyncWire.ANSWER) + "a whole answer".toByteArray())
            out.write(byteArrayOf(0, 0, 0, answer.size.toByte())); out.write(answer, 0, 5); out.flush()
            s.close()
        }.use { fake ->
            val peer = SyncPeer(store.device, "Test PC", listOf(InetAddress.getLoopbackAddress()), fake.port)
            val e = runCatching { phone.exchange(peer, "1".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.BROKEN, e.reason)
        }
        // The next exchange, with the real desktop, starts clean.
        desktop.start(); phone.start()
        val pc = phone.peersAfterStart()
        assertArrayEquals("pc:next".toByteArray(), phone.exchange(pc, "next".toByteArray()))
    }

    @Test fun aCallerGoneWhileTheEngineAnswersLeavesNoConnection() = runBlocking {
        val (pc, _) = startBoth()
        val asked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        desktop.handler = SyncHandler { _, r -> asked.complete(Unit); release.await(); r }
        val call = scope.async { phone.exchange(pc, "slow".toByteArray()) }
        withTimeout(3_000) { asked.await() }
        // The phone gives up (its coroutine cancelled): its connection is closed at once.
        call.cancel()
        release.complete(Unit)
        assertTrue(until { desktop.connections == 0 && phone.connections == 0 })
        // A handler that never answers in time: an error code, and the connection still ends cleanly.
        desktop.handler = SyncHandler { _, r -> delay(10_000); r }
        val e = runCatching { phone.exchange(pc, "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.REMOTE, e.reason)
        assertTrue(until { desktop.connections == 0 })
    }

    @Test fun nothingAnswersAfterStop() = runBlocking {
        val (pc, _) = startBoth()
        val port = desktopPort()
        desktop.close()
        val e = runCatching { phone.exchange(pc.copy(port = port), "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertTrue(e.reason == SyncException.Reason.UNREACHABLE || e.reason == SyncException.Reason.REFUSED)
    }

    private fun SyncNode.peersAfterStart(): SyncPeer {
        assertTrue(until { peers().value.isNotEmpty() })
        return peers().value.single()
    }

    private fun SyncNode.peersFor(device: String): SyncPeer = SyncPeer(device, "PC", listOf(InetAddress.getLoopbackAddress()), listeningPort!!)

    private companion object {
        const val PHONE = "test-phone-0000-1111"
    }
}
