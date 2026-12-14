package com.prism.music.sync.link

import com.prism.music.sync.SyncBatch
import com.prism.music.sync.SyncEngine
import com.prism.music.sync.SyncHello
import com.prism.music.sync.SyncRefusedException
import com.prism.music.sync.SyncStore
import com.prism.music.sync.control.SyncPairings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.WeakHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * One exchange between two devices' sync engines over a transport session (plan-sync.md Part 2): the caller pulls page
 * by page what the other has, then the other takes, page by page, what the caller has. Messages are JSON, sealed by
 * the transport.
 *
 * A refused page ([SyncRefusedException], on either side: not an answer to a hello, too many devices, past 200 pages,
 * the store full) ends the exchange as refused; a page that landed with some changes skipped ([SyncStore.skipped]) is
 * a page that landed. Neither touches the pairing: [SyncRunner] waits before the next try.
 */
object SyncRounds {
    @Serializable
    data class Request(val op: String, val hello: SyncHello? = null, val batch: SyncBatch? = null)

    @Serializable
    data class Answer(val batch: SyncBatch? = null, val hello: SyncHello? = null, val refused: Boolean = false)

    const val PULL = "pull"
    const val HELLO = "hello"
    const val PUSH = "push"

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The caller's side of one exchange with [peerKey], on [c]. Throws [SyncRefusedException] or [SyncException].
     *
     * [peerKey] is the pairing the session's handshake proved ([SyncPeer.device]: whose key it was), never a device a
     * message names: what the engine's receive keys per peer.
     */
    suspend fun exchange(engine: SyncEngine, peerKey: String, c: SyncConversation) {
        // This device takes what the other has (the engine refuses past its page limit).
        do {
            val page = call(c, Request(PULL, hello = engine.hello())).batch ?: throw broken()
            receive(engine, page, peerKey)
        } while (page.more)
        // The other takes what this device has.
        var pages = 0
        do {
            val theirs = call(c, Request(HELLO)).hello ?: throw broken()
            val page = engine.answer(theirs, peerKey = peerKey)
            if (call(c, Request(PUSH, batch = page)).refused) throw SyncRefusedException("the other device refused a page")
            if (++pages > SyncStore.MAX_PAGES) throw SyncRefusedException("too many pages")
        } while (page.more)
    }

    /**
     * The answering side: what a [SyncNode]'s handler does with each request, on [engine]. The peer is the pairing the
     * handshake proved ([SyncPeer.device]), passed on as the engine's peer key.
     */
    fun handler(engine: SyncEngine) = SyncHandler { peer, bytes ->
        val r = json.decodeFromString(Request.serializer(), bytes.decodeToString())
        val a = when (r.op) {
            PULL -> Answer(batch = engine.answer(r.hello ?: error("no hello"), peerKey = peer.device))
            HELLO -> Answer(hello = engine.hello())
            PUSH -> try {
                receive(engine, r.batch ?: error("no batch"), peer.device); Answer()
            } catch (_: SyncRefusedException) {
                Answer(refused = true)
            }
            else -> error("unknown op")
        }
        json.encodeToString(Answer.serializer(), a).toByteArray()
    }

    /** Which pairing ([peerKey]) each engine device id has come from, per engine (this run only). */
    private val speakers = WeakHashMap<SyncEngine, LinkedHashMap<String, String>>()

    /**
     * A page into [engine] from the pairing [peerKey]: the engine keeps its per-peer records under that key, never under
     * the device id the page names. A page naming an engine id another pairing has used, or this device's own, is
     * refused: a paired device can't send under another device's name.
     */
    internal fun receive(engine: SyncEngine, page: SyncBatch, peerKey: String) {
        synchronized(speakers) {
            val known = speakers.getOrPut(engine) { LinkedHashMap() }
            val owner = known[page.device]
            if (page.device == engine.store.device || (owner != null && owner != peerKey)) {
                throw SyncRefusedException("a page under another device's id")
            }
        }
        engine.receive(page, peerKey = peerKey)
        synchronized(speakers) {
            val known = speakers.getOrPut(engine) { LinkedHashMap() }
            known.remove(page.device)
            known[page.device] = peerKey
            while (known.size > MOST_SPEAKERS) known.remove(known.keys.first())
        }
    }

    private const val MOST_SPEAKERS = 256

    /**
     * Keeps [engine]'s per-peer records to this moment's sync pairings: a pairing unpaired or forgotten (Settings →
     * Sync, the sign-in page, an account change) is forgotten in the engine too ([SyncStore.forgetPeer]). At start, the
     * ones the store still keeps for pairings gone meanwhile are forgotten.
     */
    fun forgetUnpaired(engine: SyncEngine, pairings: SyncPairings, scope: CoroutineScope): Job = scope.launch {
        var before: Set<String>? = null
        pairings.peers.collect { list ->
            val now = list.mapTo(HashSet()) { it.id }
            ((before ?: engine.store.peers()) - now).forEach { forget(engine, it) }
            before = now
        }
    }

    /** Forgets the pairing [peerKey] in [engine]: what it had seen, its clash and re-id records, the ids it used. */
    fun forget(engine: SyncEngine, peerKey: String) {
        engine.store.forgetPeer(peerKey)
        synchronized(speakers) { speakers[engine]?.values?.removeAll { it == peerKey } }
    }

    private suspend fun call(c: SyncConversation, r: Request): Answer {
        val back = c.exchange(json.encodeToString(Request.serializer(), r).toByteArray())
        return runCatching { json.decodeFromString(Answer.serializer(), back.decodeToString()) }.getOrElse { throw broken() }
    }

    private fun broken() = SyncException(SyncException.Reason.BROKEN, "bad answer")
}

/**
 * How long to wait before trying a peer again after a failed or refused exchange: [first], doubling up to [most]; an
 * exchange that works starts over. Never forgets a pairing.
 */
class SyncBackoff(
    private val first: Long = 30_000L,
    private val most: Long = 30 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Wait(val until: Long, val next: Long, val where: Any?)
    private val waits = HashMap<String, Wait>()

    /**
     * How long until [peer] may be tried again (0: now). A wait after a failure to reach it ([failed] with a place) ends
     * as soon as [where] it is now differs: it came back with a new announcement, or this device is on another network.
     */
    @Synchronized fun waitMs(peer: String, where: Any? = null): Long {
        val w = waits[peer] ?: return 0L
        if (w.where != null && where != null && w.where != where) { waits.remove(peer); return 0L }
        return (w.until - clock()).coerceAtLeast(0L)
    }

    /**
     * An exchange with [peer] failed: how long it now waits. [where]: where it was tried, for a failure to reach it
     * (a refusal passes none: it waits wherever the peer is).
     */
    @Synchronized fun failed(peer: String, where: Any? = null): Long {
        val wait = waits[peer]?.next ?: first
        waits[peer] = Wait(clock() + wait, minOf(wait * 2, most), where)
        return wait
    }

    @Synchronized fun succeeded(peer: String) { waits.remove(peer) }
}

/**
 * Runs [exchange] with a peer over [transport], one at a time per peer, waiting as [backoff] says after a failure. For
 * the engine: `SyncRunner(node) { peer, c -> SyncRounds.exchange(engine, peer.device, c) }`.
 */
class SyncRunner(
    private val transport: SyncTransport,
    private val backoff: SyncBackoff = SyncBackoff(),
    /** The home network now (a change ends a wait after a failure to reach a peer). */
    private val home: () -> Any? = { (transport as? SyncNode)?.homeNetwork },
    private val exchange: suspend (SyncPeer, SyncConversation) -> Unit,
) {
    /** Where a peer was tried: its addresses, its newest announcement, and this device's home network. */
    private data class Place(val endpoints: Set<java.net.InetSocketAddress>, val heard: Long, val home: Any?)

    sealed interface Outcome {
        data object Done : Outcome
        /** Not tried: [ms] left of a wait, or another exchange with that peer is running (0). */
        data class Waiting(val ms: Long) : Outcome
        /** A page was refused; the next try waits [waitMs]. */
        data class Refused(val waitMs: Long) : Outcome
        /**
         * The connection or the other side failed ([reason]; null: something else, the engine or its storage); the next
         * try waits [waitMs], or less once the peer or the network changes.
         */
        data class Failed(val reason: SyncException.Reason?, val waitMs: Long) : Outcome
    }

    private val running = HashSet<String>()

    suspend fun syncWith(peer: SyncPeer): Outcome {
        val id = peer.device
        val place = Place(peer.endpoints.toSet(), peer.heard, home())
        backoff.waitMs(id, place).let { if (it > 0) return Outcome.Waiting(it) }
        if (!synchronized(running) { running.add(id) }) return Outcome.Waiting(0)
        return try {
            transport.session(peer) { exchange(peer, it) }
            backoff.succeeded(id)
            Outcome.Done
        } catch (e: CancellationException) {
            throw e
        } catch (_: SyncRefusedException) {
            Outcome.Refused(backoff.failed(id))
        } catch (e: SyncException) {
            Outcome.Failed(e.reason, backoff.failed(id, place))
        } catch (_: Exception) {
            Outcome.Failed(null, backoff.failed(id, place))
        } finally {
            synchronized(running) { running.remove(id) }
        }
    }
}
