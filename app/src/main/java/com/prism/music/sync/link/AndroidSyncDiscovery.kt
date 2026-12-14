package com.prism.music.sync.link

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import kotlin.coroutines.resume

/**
 * The phone's [SyncDiscovery]: Android's NsdManager, as Prism Connect's handoff uses it (connect/Handoff.kt), for
 * `_prismsync._tcp`. One lookup at a time (older Androids refuse a second while one runs).
 */
class AndroidSyncDiscovery(private val nsd: NsdManager?, private val scope: CoroutineScope) : SyncDiscovery {
    private val resolveLock = Mutex()

    override fun announce(name: String, port: Int, attrs: Map<String, String>): Closeable {
        val manager = nsd ?: return Closeable {}
        val info = NsdServiceInfo().apply {
            serviceName = name
            serviceType = SyncIds.SERVICE
            setPort(port)
            attrs.forEach { (k, v) -> setAttribute(k, v) }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) { Log.w(TAG, "announcing failed: $error") }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        }
        if (runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }.isFailure) return Closeable {}
        return Closeable { runCatching { manager.unregisterService(listener) } }
    }

    override fun browse(onFound: (SyncFound) -> Unit, onLost: (String) -> Unit): Closeable {
        val manager = nsd ?: return Closeable {}
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                if (!info.serviceType.contains(LABEL)) return
                scope.launch { resolve(manager, info)?.let(onFound) }
            }
            override fun onServiceLost(info: NsdServiceInfo) { onLost(info.serviceName) }
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) { Log.w(TAG, "looking failed: $error") }
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        if (runCatching { manager.discoverServices(SyncIds.SERVICE, NsdManager.PROTOCOL_DNS_SD, listener) }.isFailure) return Closeable {}
        return Closeable { runCatching { manager.stopServiceDiscovery(listener) } }
    }

    private suspend fun resolve(manager: NsdManager, info: NsdServiceInfo): SyncFound? = resolveLock.withLock {
        val r = withTimeoutOrNull(RESOLVE_MS) {
            suspendCancellableCoroutine<NsdServiceInfo?> { cont ->
                runCatching {
                    @Suppress("DEPRECATION")
                    manager.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(i: NsdServiceInfo, error: Int) { if (cont.isActive) cont.resume(null) }
                        override fun onServiceResolved(i: NsdServiceInfo) { if (cont.isActive) cont.resume(i) }
                    })
                }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        } ?: return@withLock null
        @Suppress("DEPRECATION")
        val hosts = if (Build.VERSION.SDK_INT >= 34) r.hostAddresses else listOfNotNull(r.host)
        // Only the tag is read; anything else in the record is ignored.
        val attrs = r.attributes.filterKeys { it == SyncIds.TXT_TAG }
            .mapValues { (_, v) -> v?.toString(Charsets.UTF_8)?.take(64).orEmpty() }
        // IPv4 first: an IPv6 link-local address without its scope can't be connected to.
        SyncFound(r.serviceName, hosts.sortedBy { if (it is java.net.Inet4Address) 0 else 1 }, r.port, attrs)
    }

    private companion object {
        const val TAG = "PrismSyncLink"
        const val LABEL = "_prismsync"
        const val RESOLVE_MS = 6_000L
    }
}
