package desktop.offline

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * "Am I online" on a computer (B24), in place of the phone's NetworkState (Android's validated network): a network card
 * is up with an address, and YouTube Music answers a connection ([reachable]), checked every half minute while online
 * and every ten seconds while not, and again at once when something failed for want of a network ([recheck]).
 * `-Dprism.offline=true` keeps it offline (checks, and trying Prism without a network on a connected PC).
 */
class DesktopNetwork(
    private val scope: CoroutineScope,
    private val probe: () -> Boolean = ::defaultProbe,
    private val onlineEveryMs: Long = 30_000,
    private val offlineEveryMs: Long = 10_000,
) : AutoCloseable {
    private val forced = System.getProperty("prism.offline") == "true"
    private val _online = MutableStateFlow(!forced)
    /** True while this computer reaches YouTube Music. Starts true, so a first start isn't shown offline by mistake. */
    val online: StateFlow<Boolean> = _online
    private var job: Job? = null
    private val wake = MutableStateFlow(0)

    fun isOnline() = _online.value

    fun start() {
        if (job != null) return
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                _online.value = !forced && runCatching(probe).getOrDefault(false)
                val seen = wake.value
                val wait = if (_online.value) onlineEveryMs else offlineEveryMs
                val end = System.currentTimeMillis() + wait
                while (isActive && System.currentTimeMillis() < end && wake.value == seen) delay(250)
            }
        }
    }

    /** Something failed as if offline: look again now rather than at the next check. */
    fun recheck() { wake.value++ }

    override fun close() { job?.cancel() }

    companion object {
        fun defaultProbe(): Boolean = cardsUp() && reachable("music.youtube.com", 443, 3_000)

        /** A network card (not the loopback) that is up and has an address. */
        fun cardsUp(): Boolean = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().any { n ->
                n.isUp && !n.isLoopback && n.inetAddresses.toList().isNotEmpty()
            }
        }.getOrDefault(true)

        /**
         * The same check through Prism's own HTTP client, so a computer that reaches YouTube only through a proxy still
         * counts as online: a quick HEAD to YouTube Music, any answer at all.
         */
        fun throughClient(http: okhttp3.OkHttpClient): Boolean = runCatching {
            val quick = http.newBuilder().callTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
            quick.newCall(okhttp3.Request.Builder().url("https://music.youtube.com/").head().build()).execute().use { true }
        }.getOrDefault(false)

        /** A TCP connection to [host] opens within [timeoutMs] (its name resolving included). */
        fun reachable(host: String, port: Int, timeoutMs: Int): Boolean = runCatching {
            Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
            true
        }.getOrDefault(false)
    }
}
