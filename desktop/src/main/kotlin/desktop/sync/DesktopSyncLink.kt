package desktop.sync

import com.prism.music.connect.ClosingServerSocket
import com.prism.music.connect.Lan
import com.prism.music.sync.link.SyncAddresses
import com.prism.music.sync.link.SyncDiscovery
import com.prism.music.sync.link.SyncFound
import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncLimits
import com.prism.music.sync.link.SyncNode
import desktop.connect.NetworkCard
import desktop.connect.ServiceFinder
import desktop.signin.connect.PairingStore
import kotlinx.coroutines.CoroutineScope
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicReference

/** The desktop's [SyncDiscovery]: its mDNS finder ([ServiceFinder], JmDNS on the home card) for `_prismsync._tcp`. */
class FinderSyncDiscovery(private val finder: ServiceFinder) : SyncDiscovery {
    override fun announce(name: String, port: Int, attrs: Map<String, String>): Closeable = finder.advertise(SyncIds.SERVICE, name, port, attrs)

    override fun browse(onFound: (SyncFound) -> Unit, onLost: (String) -> Unit): Closeable =
        finder.browse(SyncIds.SERVICE, { f -> onFound(SyncFound(f.name, f.hosts, f.port, f.attrs)) }, onLost)

    /** Lets go of this use of the finder (a shared one closes after its last use). */
    override fun close() { finder.close() }
}

/**
 * Home-network sync's transport on this computer (plan-sync.md Part 2): the shared [SyncNode], as a "computer", for the
 * phones paired for sync ([PairingStore.syncPairings]). It listens only on the home card (never on a VPN, WSL or Hyper-V
 * card) and only takes connections from the home card's own network; with no phone paired for sync nothing listens,
 * nothing is announced or looked for.
 */
object DesktopSyncLink {
    fun create(
        pairings: PairingStore,
        finder: () -> ServiceFinder?,
        scope: CoroutineScope,
        /** The home card now (tests pass 127.0.0.1's). */
        home: () -> NetworkCard.Home? = { NetworkCard.home() },
        limits: SyncLimits = SyncLimits(),
        port: Int = SyncIds.PORT,
        /** Connections from this computer itself: only tests take them. */
        allowLoopback: Boolean = false,
    ): SyncNode {
        // The card it listens on, as of when listening started: who may connect is judged against its network.
        val listeningOn = AtomicReference<NetworkCard.Home?>(null)
        return SyncNode(
            me = { pairings.device },
            kind = SyncIds.KIND_COMPUTER,
            pairings = pairings.syncPairings,
            discovery = { finder()?.let(::FinderSyncDiscovery) },
            scope = scope,
            limits = limits,
            port = port,
            admit = { a -> admits(a, listeningOn.get()?.networks.orEmpty(), allowLoopback) },
            reach = { a -> (allowLoopback && a.isLoopbackAddress) || SyncAddresses.isLocalPeer(a) },
            openServer = { p ->
                val h = home() ?: throw IOException("not on a network")
                listeningOn.set(h)
                ClosingServerSocket(p, 50, h.address)
            },
            // A computer looks for its phones all the while Prism runs (the plan: "whenever Prism is running").
            browseAlways = true,
        )
    }

    /** Who may connect: a local address on the home card's own network (and this computer itself only in tests). */
    internal fun admits(from: InetAddress?, nets: List<Pair<InetAddress, Int>>, allowLoopback: Boolean): Boolean {
        from ?: return false
        if (from.isLoopbackAddress) return allowLoopback
        return SyncAddresses.isLocalPeer(from) && Lan.sameNetwork(from, nets)
    }
}
