package com.prism.music.sync.link

import com.prism.music.connect.Lan
import com.prism.music.connect.LinkGate
import com.prism.music.connect.LinkKeys
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * A device this one keeps in sync with: paired through Prism Connect (a phone with a computer), found on the home
 * network now. [name] is the pairing's, kept here (never read off the network). [hosts] and [port]: where it answers.
 */
data class SyncPeer(val device: String, val name: String, val hosts: List<InetAddress> = emptyList(), val port: Int = 0)

/**
 * A Prism Connect pairing that syncs: the other device's id, its name, and the pairing's key (hex). Its [toString] leaves
 * the key out, so it never lands in a log.
 */
data class SyncPairing(val device: String, val name: String, val key: String) {
    override fun toString(): String = "SyncPairing(device=$device, name=$name)"
}

/** One open session with a peer: requests and their answers, in turn, over one connection. */
fun interface SyncConversation {
    suspend fun exchange(request: ByteArray): ByteArray
}

/**
 * What answers a peer's requests: the sync engine. Called only for a peer that proved its pairing, with a request
 * that arrived whole and opened. Its answer goes back sealed; a throw goes back as an error code (never the message).
 * An answer may be lost after this returns (the connection dropped): a request can come again, so answering it twice
 * must do no harm.
 */
fun interface SyncHandler {
    suspend fun onRequest(peer: SyncPeer, request: ByteArray): ByteArray
}

/**
 * Home-network sync's transport, as the sync engine uses it: opaque bytes to and from paired devices on the home
 * network. Independent of what the bytes mean.
 */
interface SyncTransport {
    /** Paired devices found on the home network now, as they come and go. */
    fun peers(): StateFlow<List<SyncPeer>>

    /** One request to [peer] and its answer, on a connection of its own. Throws [SyncException]. */
    suspend fun exchange(peer: SyncPeer, request: ByteArray): ByteArray = session(peer) { it.exchange(request) }

    /**
     * A session with [peer]: [block] exchanges as many requests as it needs over one connection (one handshake), which
     * closes when it returns. Throws [SyncException]; after one, the session is over (nothing is retried by itself).
     */
    suspend fun <T> session(peer: SyncPeer, block: suspend (SyncConversation) -> T): T
}

/** Names on the network: the service, and the device's tag (all its TXT record carries). */
object SyncIds {
    const val SERVICE = "_prismsync._tcp"
    /** The TXT record's one entry: the announcing device's [tag]. */
    const val TXT_TAG = "h"
    const val KIND_PHONE = "phone"
    const val KIND_COMPUTER = "computer"
    /** The port tried first (Prism Connect is 47321; 47322, 47324 and 47325 are Connect's others). */
    const val PORT = 47323

    /** A device id's tag: a hash of it, so neither the id, nor a name, nor anything of the account is announced. */
    fun tag(device: String): String =
        LinkKeys.hex(MessageDigest.getInstance("SHA-256").digest("prism-sync-id|$device".toByteArray())).take(32)

    /** The service's instance name: "prism-" and the start of the tag. */
    fun instanceName(device: String): String = "prism-" + tag(device).take(12)

    /** The kind of device a [kind] keeps in sync with: a phone with computers, a computer with phones. */
    fun partnerOf(kind: String): String? = when (kind) {
        KIND_PHONE -> KIND_COMPUTER
        KIND_COMPUTER -> KIND_PHONE
        else -> null
    }
}

/** Which addresses sync talks to: local ones only (private, link-local, unique local), never loopback or multicast. */
object SyncAddresses {
    fun isLocalPeer(a: InetAddress): Boolean =
        !a.isLoopbackAddress && !a.isAnyLocalAddress && !a.isMulticastAddress && Lan.isLocal(a)
}

/** Blocking socket work off the caller's thread; cancelling the caller closes what it works on ([onCancel]). */
internal object SyncIo {
    private val threads = Executors.newCachedThreadPool { r -> Thread(r, "prism-sync-io").apply { isDaemon = true } }

    suspend fun <T> run(onCancel: () -> Unit, block: () -> T): T = suspendCancellableCoroutine { cont ->
        val task = threads.submit(Runnable { cont.resumeWith(runCatching(block)) })
        cont.invokeOnCancellation { runCatching(onCancel); task.cancel(true) }
    }
}

/**
 * The calling side: opens a session with a peer ([session]): connects to its addresses in turn (only those [reach]
 * allows), proves the pairing [pairingOf] gives for it, and expects that very device to prove it back.
 */
class SyncClient(
    private val me: () -> String,
    private val kind: String,
    private val pairingOf: (String) -> SyncPairing?,
    private val limits: SyncLimits = SyncLimits(),
    private val reach: (InetAddress) -> Boolean = SyncAddresses::isLocalPeer,
) {
    suspend fun <T> session(peer: SyncPeer, block: suspend (SyncConversation) -> T): T {
        val pairing = pairingOf(peer.device) ?: throw SyncException(SyncException.Reason.REFUSED, "not paired for sync")
        val key = LinkKeys.unhex(pairing.key)?.takeIf { it.size == 32 } ?: throw SyncException(SyncException.Reason.REFUSED, "no usable key")
        val opening = AtomicReference<Socket?>()
        val session = SyncIo.run({ opening.get()?.close() }) { open(peer, key, opening) }
        return session.use { s -> block(Conversation(s)) }
    }

    private fun open(peer: SyncPeer, key: ByteArray, opening: AtomicReference<Socket?>): SyncSession {
        val hosts = peer.hosts.filter(reach).take(MOST_ADDRESSES)
        if (hosts.isEmpty() || peer.port !in 1..65_535) throw SyncException(SyncException.Reason.UNREACHABLE, "no local address")
        for (h in hosts) {
            val s = Socket()
            opening.set(s)
            try {
                s.connect(InetSocketAddress(h, peer.port), limits.connectMs)
            } catch (e: IOException) {
                runCatching { s.close() }
                continue
            }
            // It answered: a refusal here is that device's (or someone in its place), not a reason to try elsewhere.
            return SyncHandshake.call(s, me(), kind, peer.device, key, limits)
        }
        throw SyncException(SyncException.Reason.UNREACHABLE, "no answer on ${hosts.size} address(es)")
    }

    private inner class Conversation(private val s: SyncSession) : SyncConversation {
        override suspend fun exchange(request: ByteArray): ByteArray {
            if (s.closed) throw SyncException(SyncException.Reason.BROKEN, "the session is over")
            if (request.size > limits.maxMessage) throw SyncException(SyncException.Reason.TOO_BIG, "${request.size} bytes (limit ${limits.maxMessage})")
            return SyncIo.run(s::close) {
                val deadline = SyncDeadlines.after(limits.exchangeMs) { s.close() }
                try {
                    s.send(SyncWire.REQUEST, request)
                    val (type, body) = s.receive(limits.exchangeMs)
                    when (type) {
                        SyncWire.ANSWER -> body
                        SyncWire.ERROR -> throw SyncException(SyncException.Reason.REMOTE, body.decodeToString().take(40))
                        else -> { s.close(); throw SyncException(SyncException.Reason.BROKEN, "an unexpected message") }
                    }
                } catch (e: SyncException) {
                    // An error answer leaves the session usable; anything else has closed it. The exchange's deadline
                    // closing the connection under a read is a time-out, not a break.
                    throw if (e.reason == SyncException.Reason.BROKEN && deadline.isDone && !deadline.isCancelled) {
                        SyncException(SyncException.Reason.TIMEOUT, "no answer in time")
                    } else e
                } finally {
                    deadline.cancel(false)
                }
            }
        }
    }

    private companion object { const val MOST_ADDRESSES = 4 }
}

/**
 * The answering side: listens ([start]) and serves each connection on a thread of its own ([LinkGate]: a few at a time,
 * fewer from one address). Takes connections only from addresses [admit] allows, answers only callers that are a sync
 * pairing now ([pairingOf], asked again before every request, so a pairing forgotten mid-session gets no more answers),
 * and hands each request to [handler].
 */
class SyncServer(
    private val me: () -> String,
    private val kind: String,
    private val pairingOf: (String) -> SyncPairing?,
    private val handler: () -> SyncHandler?,
    private val limits: SyncLimits = SyncLimits(),
    private val admit: (InetAddress) -> Boolean = SyncAddresses::isLocalPeer,
    private val openServer: (Int) -> ServerSocket = { ServerSocket(it) },
) {
    @Volatile private var server: ServerSocket? = null
    private val live = ConcurrentHashMap.newKeySet<Socket>()
    private val gate = LinkGate(MAX_LINKS, MAX_LINKS_PER_ADDRESS) { s -> serve(s) }

    /** The port it listens on, or null. */
    val port: Int? get() = server?.localPort

    /** Connections being served now (handshakes included). */
    val connections: Int get() = live.size

    /** Starts listening on [port] (any free one when that's taken); the port, or null when it couldn't listen. */
    @Synchronized fun start(port: Int = SyncIds.PORT): Int? {
        server?.let { return it.localPort }
        val ss = runCatching { openServer(port) }.getOrNull() ?: runCatching { openServer(0) }.getOrNull() ?: return null
        server = ss
        Thread({ acceptLoop(ss) }, "prism-sync-accept").apply { isDaemon = true }.start()
        return ss.localPort
    }

    /** Stops listening and ends every connection it is serving. */
    @Synchronized fun stop() {
        runCatching { server?.close() }
        server = null
        live.toList().forEach { runCatching { it.close() } }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = runCatching { ss.accept() }.getOrNull() ?: break
            if (!admit(s.inetAddress)) { runCatching { s.close() }; continue }
            gate.take(s)
        }
    }

    private fun serve(s: Socket) {
        live += s
        try {
            if (server == null) return
            val answered = SyncHandshake.answer(s, me(), kind, { device ->
                pairingOf(device)?.let { p -> LinkKeys.unhex(p.key)?.takeIf { it.size == 32 }?.let { p to it } }
            }, limits) ?: return
            val peer = answered.pairing.let { SyncPeer(it.device, it.name, listOfNotNull(s.inetAddress), 0) }
            answered.session.use { session ->
                while (!session.closed) {
                    val (type, body) = runCatching { session.receive(limits.idleMs) }.getOrNull() ?: return
                    if (type != SyncWire.REQUEST) return
                    // Forgotten since (on either side's word): nothing more for it.
                    if (pairingOf(peer.device) == null) return
                    val (answerType, answer) = answerOf(peer, body)
                    runCatching { session.send(answerType, answer) }.getOrNull() ?: return
                }
            }
        } catch (_: Throwable) {
            // A dropped or junk connection: nothing to do.
        } finally {
            live -= s
            runCatching { s.close() }
        }
    }

    private fun answerOf(peer: SyncPeer, request: ByteArray): Pair<Byte, ByteArray> {
        val h = handler() ?: return SyncWire.ERROR to "unavailable".toByteArray()
        val out = runCatching { runBlocking { withTimeout(limits.handlerMs) { h.onRequest(peer, request) } } }.getOrNull()
            ?: return SyncWire.ERROR to "failed".toByteArray()
        if (out.size > limits.maxMessage) return SyncWire.ERROR to "too-big".toByteArray()
        return SyncWire.ANSWER to out
    }

    private companion object {
        const val MAX_LINKS = 6
        const val MAX_LINKS_PER_ADDRESS = 3
    }
}
