package desktop.sync

import com.prism.music.connect.HLink
import com.prism.music.connect.HandoffLocal
import com.prism.music.connect.HandoffPeer
import com.prism.music.connect.HandoffRequest
import com.prism.music.connect.HandoffResult
import com.prism.music.connect.HandoffSnapshot
import com.prism.music.sync.link.SyncHandler
import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncLimits
import com.prism.music.sync.link.SyncNode
import com.prism.music.sync.link.SyncPairing
import desktop.connect.DesktopHandoff
import desktop.connect.NetworkCard
import desktop.player.PlayerState
import desktop.signin.SignInStore
import desktop.signin.connect.ConnectReceiver
import desktop.signin.connect.PairingStore
import desktop.test.TestSettings
import desktop.ui.debug.FakePlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * Section Q's path: the phone pairs with the computer through Prism Connect (the sign-in page's QR code or its code), and
 * from that one pairing both know the other is a sync partner (the phone: a computer; the computer: a phone), so the
 * transport starts by itself and they exchange with the pairing's key. No second pairing.
 */
class SyncAfterPairingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val limits = SyncLimits(handshakeMs = 3_000, exchangeMs = 4_000, idleMs = 3_000, handlerMs = 2_500, connectMs = 1_000)
    private lateinit var dir: File
    private lateinit var pairings: PairingStore
    private lateinit var receiver: ConnectReceiver
    private var connectPort = 0

    /** The phone's Connect side as the phone keeps it: keys, and kinds as devices prove themselves. */
    private class Phone : HandoffLocal {
        val keys = ConcurrentHashMap<String, String>()
        val names = ConcurrentHashMap<String, String>()
        val kinds = ConcurrentHashMap<String, String>()
        val sync = MutableStateFlow<List<SyncPairing>>(emptyList())
        override val name = "Test Pixel"
        override val device = "test-phone-2222"
        override fun secretFor(device: String): String? = keys[device]
        override fun savePairing(device: String, name: String, secret: String) { keys[device] = secret; names[device] = name; refresh() }
        override fun forget(device: String) { keys.remove(device); kinds.remove(device); refresh() }
        override fun proved(device: String, kind: String) { kinds[device] = kind; refresh() }
        override fun showCode(code: String?, from: String) = Unit
        override fun snapshot(): HandoffSnapshot? = null
        override fun takeOver(s: HandoffSnapshot, from: String): String? = "no"
        override fun stepAside() = Unit
        // As connect/Handoff.kt's syncPairings: computers only.
        private fun refresh() {
            sync.value = keys.filterKeys { kinds[it] == SyncIds.KIND_COMPUTER }.map { (id, k) -> SyncPairing(id, names[id] ?: "", k) }
        }
    }

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        dir = tmp.newFolder("data")
        pairings = PairingStore(dir)
        receiver = ConnectReceiver(SignInStore(TestSettings.fresh(), dir), pairings, name = "Prism on TEST-PC", handshakeMs = 10_000, pairWaitMs = 10_000, allowLoopback = true)
        connectPort = receiver.start(InetAddress.getLoopbackAddress(), 0)!!
    }

    @After fun tearDown() {
        if (::receiver.isInitialized) receiver.stop()
        scope.cancel()
    }

    @Test fun oneConnectPairingMakesBothSyncPartners() = runBlocking {
        val phone = Phone()
        val code = receiver.pairingCode.value
        val paired = Socket(InetAddress.getLoopbackAddress(), connectPort).use { s -> HandoffPeer(phone).request(HLink(s), HandoffRequest.Pair) { code } }
        assertTrue(paired is HandoffResult.Done)
        // Each side noted what the other proved to be.
        assertEquals(SyncIds.KIND_COMPUTER, phone.kinds[pairings.device])
        assertEquals(SyncIds.KIND_PHONE, pairings.kindOf(phone.device))
        assertEquals(listOf(phone.device), pairings.syncPairings.value.map { it.device })
        assertEquals(listOf(pairings.device), phone.sync.value.map { it.device })
        // Kept across starts (sealed in the pairings file).
        assertEquals(SyncIds.KIND_PHONE, PairingStore(dir).kindOf(phone.device))

        val net = FakeSyncNetwork()
        val desktop = DesktopSyncLink.create(
            pairings, { net.finder() }, scope,
            home = { NetworkCard.Home(InetAddress.getByName("127.0.0.1") as Inet4Address, 8) },
            limits = limits, port = 0, allowLoopback = true,
        ).apply { handler = SyncHandler { _, r -> "pc:".toByteArray() + r } }
        val phoneNode = SyncNode(
            { phone.device }, SyncIds.KIND_PHONE, phone.sync, { net.discovery() }, scope, limits, port = 0,
            admit = { it.isLoopbackAddress }, reach = { it.isLoopbackAddress },
            openServer = { ServerSocket(it, 50, InetAddress.getLoopbackAddress()) }, browseAlways = true,
        )
        try {
            desktop.start(); phoneNode.start()
            assertTrue(until { phoneNode.peers().value.size == 1 })
            val pc = phoneNode.peers().value.single()
            assertEquals("Prism on TEST-PC", pc.name)
            assertArrayEquals("pc:first sync".toByteArray(), phoneNode.exchange(pc, "first sync".toByteArray()))
            // At the default limits, a page carrying one 8 MB value (about 10 MB) goes both ways.
            val page = ByteArray(10 * 1024 * 1024) { (it % 251).toByte() }
            assertArrayEquals("pc:".toByteArray() + page, phoneNode.exchange(pc, page))
            // Forgotten on the computer: no more sync for that phone, and the computer stops listening.
            pairings.forget(phone.device)
            assertTrue(until { !desktop.listening.value })
        } finally {
            desktop.close(); phoneNode.close()
        }
    }

    @Test fun aComputerMovingMusicNotesKindsToo() {
        // DesktopHandoff (the computer moving music to and from other Prisms) notes kinds the same way.
        val handoff = DesktopHandoff(FakePlayer(PlayerState()), pairings, "Prism on TEST-PC")
        pairings.save("tv-1", "Living room TV", "00".repeat(32))
        handoff.proved("tv-1", "tv")
        pairings.save("phone-9", "Other Pixel", "11".repeat(32))
        handoff.proved("phone-9", "phone")
        assertEquals("tv", pairings.kindOf("tv-1"))
        assertEquals(listOf("phone-9"), pairings.syncPairings.value.map { it.device })
        // A device not paired here is ignored; a kind never becomes empty again.
        handoff.proved("nobody", "phone")
        handoff.proved("phone-9", "")
        assertEquals("", pairings.kindOf("nobody"))
        assertEquals("phone", pairings.kindOf("phone-9"))
        // Pairing again keeps what it is; forgetting it takes it out.
        pairings.save("phone-9", "Other Pixel", "22".repeat(32))
        assertEquals(listOf("22".repeat(32)), pairings.syncPairings.value.map { it.key })
        pairings.forget("phone-9")
        assertTrue(pairings.syncPairings.value.isEmpty())
        // Its key never shows in a log line.
        pairings.save("phone-8", "P", "33".repeat(32)); pairings.noteKind("phone-8", "phone")
        assertTrue(!pairings.syncPairings.value.toString().contains("33".repeat(32)))
    }
}
