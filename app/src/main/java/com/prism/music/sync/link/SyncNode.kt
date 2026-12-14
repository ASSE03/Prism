package com.prism.music.sync.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket

/** A sync service seen on the home network: its instance [name], addresses, port and TXT record. */
data class SyncFound(val name: String, val hosts: List<InetAddress>, val port: Int, val attrs: Map<String, String>)

/**
 * Announcing and finding `_prismsync._tcp` on the home network: Android's NsdManager on the phone, the desktop's
 * ServiceFinder (JmDNS) there, an in-memory network in tests. Closing it lets go of what it opened.
 */
interface SyncDiscovery : Closeable {
    /** Announces this device's sync service; closing the result takes it back. */
    fun announce(name: String, port: Int, attrs: Map<String, String>): Closeable

    /** Reports sync services as they're found ([onFound], again when they change) and go ([onLost], by name). */
    fun browse(onFound: (SyncFound) -> Unit, onLost: (String) -> Unit): Closeable

    override fun close() = Unit
}

/**
 * This device's side of home-network sync's transport, the whole of it: while it has at least one sync pairing
 * ([pairings]: a phone's computers, a computer's phones) it listens ([SyncServer]) and announces itself (only its
 * [SyncIds.tag]); with none, nothing listens and nothing is announced. It looks for its partners while [peers] is
 * collected (a phone looks only while its sync wants to know), or all the while it's on with [browseAlways] (the
 * desktop). [exchange] and [session] talk to a peer ([SyncClient]); a peer's requests go to [handler].
 */
class SyncNode(
    private val me: () -> String,
    private val kind: String,
    private val pairings: StateFlow<List<SyncPairing>>,
    /** Opened when listening starts, closed when it stops (null: none on this device; it then only answers). */
    private val discovery: () -> SyncDiscovery?,
    private val scope: CoroutineScope,
    private val limits: SyncLimits = SyncLimits(),
    private val port: Int = SyncIds.PORT,
    /** Who may connect (local addresses only; the desktop narrows it to its home card's network). */
    admit: (InetAddress) -> Boolean = SyncAddresses::isLocalPeer,
    /** Which of a peer's addresses are called. */
    private val reach: (InetAddress) -> Boolean = SyncAddresses::isLocalPeer,
    /** The listening socket (the desktop binds it to its home card; throwing: not on a network now). */
    openServer: (Int) -> ServerSocket = { ServerSocket(it) },
    /** Look for partners all the while it's on, not only while [peers] is collected. */
    private val browseAlways: Boolean = false,
) : SyncTransport {
    /** What answers peers' requests (the sync engine); none yet: they're told "unavailable". */
    @Volatile var handler: SyncHandler? = null

    private fun pairingOf(device: String): SyncPairing? = pairings.value.firstOrNull { it.device == device }

    private val server = SyncServer(me, kind, ::pairingOf, { handler }, limits, admit, openServer)
    private val client = SyncClient(me, kind, ::pairingOf, limits, reach)

    private val found = MutableStateFlow<Map<String, SyncFound>>(emptyMap())
    /** It has a sync pairing and is set up (listening if it could, announced, its discovery open). */
    private val active = MutableStateFlow(false)
    private val _listening = MutableStateFlow(false)
    /** Whether it listens now (it has a sync pairing and could open its port). */
    val listening: StateFlow<Boolean> = _listening.asStateFlow()

    /** The port it listens on, or null. */
    val listeningPort: Int? get() = server.port

    /** Connections being served now. */
    val connections: Int get() = server.connections

    private val peerList = MutableStateFlow<List<SyncPeer>>(emptyList())

    /** Paired devices found now. Collecting it is what makes a phone look (see [browseAlways]). */
    override fun peers(): StateFlow<List<SyncPeer>> = peerList.asStateFlow()

    /** Whether it is looking for partners now. */
    val browsing: Boolean get() = browse != null

    override suspend fun <T> session(peer: SyncPeer, block: suspend (SyncConversation) -> T): T = client.session(peer, block)

    private var watch: Job? = null
    private var ad: Closeable? = null
    @Volatile private var browse: Closeable? = null
    private var finder: SyncDiscovery? = null

    /** Follows the pairings from now on: on while there is one, off when there's none ([close] ends it). */
    @Synchronized fun start(): Job = watch ?: scope.launch(Dispatchers.IO) {
        launch { combine(found, pairings) { f, p -> match(f.values, p, me(), reach) }.collect { peerList.value = it } }
        launch {
            combine(active, peerList.subscriptionCount) { on, lookers -> on && (browseAlways || lookers > 0) }
                .distinctUntilChanged().collect { look -> if (look) startBrowsing() else stopBrowsing() }
        }
        try {
            pairings.map { it.isNotEmpty() }.distinctUntilChanged().collect { any -> if (any) open() else shut() }
        } finally {
            withContext(NonCancellable) { shut() }
        }
    }.also { watch = it }

    /** Stops for good: nothing listens, is announced or looked for. */
    fun close() {
        synchronized(this) { watch?.cancel(); watch = null }
        shut()
    }

    @Synchronized private fun open() {
        if (active.value) return
        val p = server.start(port)
        val d = runCatching { discovery() }.getOrNull()
        finder = d
        if (p != null && d != null) {
            ad = runCatching { d.announce(SyncIds.instanceName(me()), p, mapOf(SyncIds.TXT_TAG to SyncIds.tag(me()))) }.getOrNull()
        }
        _listening.value = p != null
        active.value = true
    }

    @Synchronized private fun startBrowsing() {
        if (browse != null || !active.value) return
        val d = finder ?: return
        browse = runCatching { d.browse(onFound = { s -> found.update { m -> m + (s.name to s) } }, onLost = { n -> found.update { m -> m - n } }) }.getOrNull()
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
        _listening.value = false
    }

    companion object {
        /**
         * The paired devices among services [found]: a service whose tag is a sync pairing's device's (not this one's),
         * with an address [reach] allows. One per device; named by the pairing, never by the network.
         */
        fun match(found: Collection<SyncFound>, pairings: List<SyncPairing>, me: String, reach: (InetAddress) -> Boolean): List<SyncPeer> {
            val byTag = pairings.filter { it.device != me }.associateBy { SyncIds.tag(it.device) }
            val peers = LinkedHashMap<String, SyncPeer>()
            for (f in found) {
                val p = byTag[f.attrs[SyncIds.TXT_TAG]] ?: continue
                if (f.port !in 1..65_535) continue
                val hosts = f.hosts.filter(reach).distinct()
                if (hosts.isEmpty()) continue
                peers[p.device] = SyncPeer(p.device, p.name, hosts, f.port)
            }
            return peers.values.sortedBy { it.name.lowercase() }
        }
    }
}
