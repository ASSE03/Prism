package com.prism.music.sync.link

import com.prism.music.connect.LinkKeys
import com.prism.music.sync.control.SyncPairings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * A sync service seen on the home network: its instance [name], addresses, port and TXT record. [heard]: when this node
 * heard it, in order (set by [SyncNode]; a later one is newer).
 */
data class SyncFound(val name: String, val hosts: List<InetAddress>, val port: Int, val attrs: Map<String, String>, val heard: Long = 0)

/**
 * Announcing and finding `_prismsync._tcp` on the home network: Android's NsdManager on the phone, JmDNS on the
 * desktop's home card, an in-memory network in tests. Opened for one home network; closing it lets go of what it opened.
 */
interface SyncDiscovery : Closeable {
    /** Announces this device's sync service; closing the result takes it back. */
    fun announce(name: String, port: Int, attrs: Map<String, String>): Closeable

    /** Reports sync services as they're found ([onFound], again when they change) and go ([onLost], by name). */
    fun browse(onFound: (SyncFound) -> Unit, onLost: (String) -> Unit): Closeable

    override fun close() = Unit
}

/**
 * This device's side of home-network sync's transport, the whole of it.
 * - Which devices: only sync pairings ([pairings]: the Connect pairings the setup marked for sync, with their keys).
 * - Where: only on the home network ([home]: the phone's Wi-Fi or Ethernet, the desktop's home card; never mobile data
 *   or a VPN). It listens on that address only, answers and calls only that subnet, and starts again on a new one
 *   when the network changes; with no home network nothing runs.
 * - While there's at least one sync pairing and a home network it listens ([SyncServer]) and announces itself: a
 *   fresh number and one keyed tag per pairing ([SyncIds.announcement]), a new number every time it announces and at
 *   least every [rotateMs]. With none, nothing listens and nothing is announced.
 * - It looks for its partners while [peers] is collected (a phone looks only while its sync wants to know), or all the
 *   while it's on with [browseAlways] (the desktop). [exchange] and [session] talk to a peer ([SyncClient]); a peer's
 *   requests go to [handler].
 */
class SyncNode(
    private val me: () -> String,
    private val kind: String,
    private val pairings: SyncPairings,
    private val home: StateFlow<SyncHome?>,
    /** Opened for a home network when listening starts there, closed when it stops (null: none; it then only answers). */
    private val discovery: (SyncHome) -> SyncDiscovery?,
    private val scope: CoroutineScope,
    private val limits: SyncLimits = SyncLimits(),
    private val port: Int = SyncIds.PORT,
    /** Calls and connections from this device itself: only tests. */
    private val allowLoopback: Boolean = false,
    /** The listening socket, on the home network's own address. */
    private val openServer: (Int, SyncHome) -> ServerSocket = { p, h -> ServerSocket(p, 50, h.address) },
    /** Look for partners all the while it's on, not only while [peers] is collected. */
    private val browseAlways: Boolean = false,
    /** A new announcement (a new number) at least this often. */
    private val rotateMs: Long = 6 * 60 * 60 * 1000L,
    /** What a device was when it paired with a code ("phone", "computer", "tv"; null or "": not kept). */
    private val kindOf: (String) -> String? = { null },
    /** Ties a calling socket to the home network before it connects (the phone: Network.bindSocket, past any VPN). */
    private val bind: (java.net.Socket) -> Unit = {},
) : SyncTransport {
    /** What answers peers' requests (the sync engine); none yet: they're told "unavailable". */
    @Volatile var handler: SyncHandler? = null

    /** The home network it runs on now (null: not running). */
    @Volatile private var running: SyncHome? = null

    private fun pairingOf(device: String): SyncPairing? {
        // Paired as something other than a partner (a TV, a phone for a phone): never a sync pairing, marked or not.
        val was = kindOf(device)
        if (!was.isNullOrEmpty() && was != SyncIds.partnerOf(kind)) return null
        val key = pairings.keyFor(device) ?: return null
        val name = pairings.peers.value.firstOrNull { it.id == device }?.name ?: device
        return SyncPairing(device, name, key)
    }

    private fun onHome(a: InetAddress) = SyncAddresses.onHome(a, running, allowLoopback)

    private val budget = SyncBudget(limits.inFlightBytes)
    private val server = SyncServer(me, kind, ::pairingOf, { handler }, limits, ::onHome, budget)
    private val client = SyncClient(me, kind, ::pairingOf, limits, ::onHome, budget, bind)

    private val found = MutableStateFlow<Map<String, SyncFound>>(emptyMap())
    private val active = MutableStateFlow(false)
    private val _listening = MutableStateFlow(false)
    /** Whether it listens now (a sync pairing, a home network, and its port open). */
    val listening: StateFlow<Boolean> = _listening.asStateFlow()

    /** The port it listens on, or null. */
    val listeningPort: Int? get() = server.port

    /** The address it listens on, or null. */
    val listeningAddress: InetAddress? get() = server.address

    /** Connections being served now. */
    val connections: Int get() = server.connections

    /** The home network it runs on now, or null. */
    val homeNetwork: SyncHome? get() = running

    /** Announcements kept now (only those carrying a sync pairing's tag, at most [MOST_FOUND]). */
    val foundCount: Int get() = found.value.size

    /** Bytes being received now, across every connection. */
    val inFlight: Long get() = budget.inUse

    private val peerList = MutableStateFlow<List<SyncPeer>>(emptyList())

    /** Paired devices found now. Collecting it is what makes a phone look (see [browseAlways]). */
    override fun peers(): StateFlow<List<SyncPeer>> = peerList.asStateFlow()

    /** Whether it is looking for partners now. */
    val browsing: Boolean get() = browse != null

    override suspend fun <T> session(peer: SyncPeer, block: suspend (SyncConversation) -> T): T = client.session(peer, block)

    private var watch: Job? = null
    @Volatile private var ad: Closeable? = null
    @Volatile private var browse: Closeable? = null
    private var finder: SyncDiscovery? = null

    /** What sets it running: its sync pairings (their ids) and the home network. */
    private data class Want(val ids: List<String>, val home: SyncHome?)

    /** Follows the pairings and the network from now on ([close] ends it). */
    @Synchronized fun start(): Job = watch ?: scope.launch(Dispatchers.IO) {
        launch {
            combine(found, pairings.peers) { f, _ -> match(f.values, pairings(), kind, ::onHome) }.collect { peerList.value = it }
        }
        launch {
            combine(active, peerList.subscriptionCount) { on, lookers -> on && (browseAlways || lookers > 0) }
                .distinctUntilChanged().collect { look -> if (look) startBrowsing() else stopBrowsing() }
        }
        launch {
            while (true) { delay(rotateMs); announce() }
        }
        try {
            combine(pairings.peers, home) { p, h -> Want(p.map { it.id }.sorted(), h) }.distinctUntilChanged().collect { w ->
                when {
                    w.ids.isEmpty() || w.home == null -> shut()
                    w.home != running -> { shut(); open(w.home) }
                    // Another set of pairings: the announcement's tags change with it.
                    else -> announce()
                }
            }
        } finally {
            withContext(NonCancellable) { shut() }
        }
    }.also { watch = it }

    /** Stops for good: nothing listens, is announced or looked for. */
    fun close() {
        synchronized(this) { watch?.cancel(); watch = null }
        shut()
    }

    /** The sync pairings with their keys now. */
    private fun pairings(): List<SyncPairing> = pairings.peers.value.mapNotNull { p -> pairingOf(p.id) }

    @Synchronized private fun open(h: SyncHome) {
        if (active.value) return
        running = h
        server.start(port) { p -> openServer(p, h) }
        finder = runCatching { discovery(h) }.getOrNull()
        _listening.value = server.port != null
        announce()
        active.value = true
    }

    /**
     * Announces again now, with this moment's pairings' keys (a pairing made again with a new key, which the pairings'
     * list alone may not show). Nothing while it isn't running.
     */
    @Synchronized fun announceAgain() {
        if (active.value) announce()
    }

    /** Announces (again) with a fresh number and this moment's pairings' tags. */
    @Synchronized private fun announce() {
        runCatching { ad?.close() }; ad = null
        val p = server.port ?: return
        val d = finder ?: return
        val keys = pairings().mapNotNull { LinkKeys.unhex(it.key) }
        if (keys.isEmpty()) return
        val attrs = SyncIds.announcement(keys, kind)
        ad = runCatching { d.announce(SyncIds.instanceName(attrs.getValue(SyncIds.TXT_NONCE)), p, attrs) }.getOrNull()
    }

    @Synchronized private fun startBrowsing() {
        if (browse != null || !active.value) return
        val d = finder ?: return
        browse = runCatching { d.browse(onFound = ::heard, onLost = { n -> found.update { m -> m - n } }) }.getOrNull()
    }

    private var heardCount = 0L

    /**
     * An announcement heard: kept only when it carries the tag of one of this moment's sync pairings, with at most
     * [MOST_HOSTS] of its home-network addresses. At most [MOST_FOUND] are kept: past it the oldest goes, but never one
     * at a peer's last address that worked. Copied announcements can't crowd out the real one or fill memory.
     */
    private fun heard(s: SyncFound) {
        val partner = SyncIds.partnerOf(kind) ?: return
        val keys = pairings().mapNotNull { LinkKeys.unhex(it.key) }
        val hosts = s.hosts.filter(::onHome).distinct().take(MOST_HOSTS)
        if (hosts.isEmpty() || keys.none { SyncIds.announces(s.attrs, it, partner) }) { found.update { it - s.name }; return }
        val entry = s.copy(hosts = hosts, heard = synchronized(this) { ++heardCount })
        found.update { m ->
            val next = LinkedHashMap(m)
            next.remove(s.name)
            next[s.name] = entry
            while (next.size > MOST_FOUND) {
                val good = client.lastGood
                val oldest = next.values.firstOrNull { f -> f.hosts.none { h -> InetSocketAddress(h, f.port) in good } } ?: next.values.first()
                next.remove(oldest.name)
            }
            next
        }
    }

    @Synchronized private fun stopBrowsing() {
        runCatching { browse?.close() }; browse = null
        found.value = emptyMap()
    }

    @Synchronized private fun shut() {
        active.value = false
        stopBrowsing()
        runCatching { ad?.close() }; ad = null
        runCatching { finder?.close() }; finder = null
        server.stop()
        running = null
        _listening.value = false
    }

    companion object {
        /** The most announcements kept at once. */
        const val MOST_FOUND = 32
        /** The most addresses taken from one announcement. */
        const val MOST_HOSTS = 2

        /**
         * The sync pairings among services [found] (in the order heard, oldest first): a service carries a tag only the
         * other end of a pairing can make ([SyncIds.announces], made by a [partner][SyncIds.partnerOf] of [kind]). Every
         * announcement that carries a pairing's tag adds its addresses ([MOST_HOSTS], those [reach] allows) to that
         * device's endpoints, newest announcement first: a copied old announcement can't push the real one out of the
         * addresses tried, and a refusal moves on to the next. Named by the pairing, never by the network.
         */
        fun match(found: Collection<SyncFound>, pairings: List<SyncPairing>, kind: String, reach: (InetAddress) -> Boolean): List<SyncPeer> {
            val partner = SyncIds.partnerOf(kind) ?: return emptyList()
            val keys = pairings.mapNotNull { p -> LinkKeys.unhex(p.key)?.let { p to it } }
            val endpoints = LinkedHashMap<String, LinkedHashSet<InetSocketAddress>>()
            val newest = HashMap<String, Long>()
            val newestFirst = found.withIndex().sortedWith(compareByDescending<IndexedValue<SyncFound>> { it.value.heard }.thenByDescending { it.index })
            for ((_, f) in newestFirst) {
                if (!SyncAddresses.portOk(f.port)) continue
                val hosts = f.hosts.filter(reach).distinct().take(MOST_HOSTS)
                if (hosts.isEmpty()) continue
                for ((p, key) in keys) {
                    if (!SyncIds.announces(f.attrs, key, partner)) continue
                    val set = endpoints.getOrPut(p.device) { LinkedHashSet() }
                    hosts.forEach { set += InetSocketAddress(it, f.port) }
                    newest.merge(p.device, f.heard, ::maxOf)
                }
            }
            return keys.map { it.first }.filter { it.device in endpoints }
                .map { SyncPeer(it.device, it.name, endpoints.getValue(it.device).toList(), newest[it.device] ?: 0) }
                .sortedBy { it.name.lowercase() }
        }
    }
}
