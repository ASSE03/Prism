package com.prism.music.sync.link

import com.prism.music.sync.SyncBatch
import com.prism.music.sync.SyncEngine
import com.prism.music.sync.SyncHello
import com.prism.music.sync.SyncRefusedException
import com.prism.music.sync.SyncStore
import com.prism.music.sync.control.SyncAccountCheck
import com.prism.music.sync.control.SyncIdentity
import com.prism.music.sync.control.SyncPairings
import kotlin.coroutines.coroutineContext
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
 *
 * Every session starts with the account check ([SyncAccountGate], api.md "Account check"), on both sides, before its
 * first data frame: the caller's first message is its proof, the answer the other's. Data goes only after GO on both
 * sides; the answering side refuses every data request of a session whose check didn't end in GO.
 */
object SyncRounds {
    @Serializable
    data class Request(val op: String, val hello: SyncHello? = null, val batch: SyncBatch? = null, val proof: String? = null)

    @Serializable
    data class Answer(
        val batch: SyncBatch? = null, val hello: SyncHello? = null, val refused: Boolean = false, val proof: String? = null,
        /** Why a pushed page was refused ([SyncRefusedException.Reason]'s name). */
        val reason: String? = null,
    )

    const val ACCOUNT = "account"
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
    suspend fun exchange(engine: SyncEngine, peerKey: String, c: SyncConversation, gate: SyncAccountGate) {
        // The account check first: no data frame before both sides said GO.
        val outcome = gate.call(peerKey, c)
        if (outcome != SyncAccountCheck.Outcome.GO) throw SyncAccountException(outcome)
        // This device takes what the other has (the engine refuses past its page limit).
        do {
            val page = call(c, Request(PULL, hello = engine.hello(peerKey))).batch ?: throw broken()
            receive(engine, page, peerKey)
        } while (page.more)
        // The other takes what this device has.
        var pages = 0
        do {
            val theirs = call(c, Request(HELLO)).hello ?: throw broken()
            val page = engine.answer(theirs, peerKey = peerKey)
            val back = call(c, Request(PUSH, batch = page))
            if (back.refused) {
                val why = SyncRefusedException.Reason.entries.firstOrNull { it.name == back.reason } ?: SyncRefusedException.Reason.OTHER
                throw SyncRefusedException("the other device refused a page", why)
            }
            if (++pages > SyncStore.MAX_PAGES) throw SyncRefusedException("too many pages")
        } while (page.more)
    }

    /**
     * The answering side: what a [SyncNode]'s handler does with each request, on [engine]. The peer is the pairing the
     * handshake proved ([SyncPeer.device]), passed on as the engine's peer key.
     */
    fun handler(engine: SyncEngine, gate: SyncAccountGate) = SyncHandler { peer, bytes ->
        val r = json.decodeFromString(Request.serializer(), bytes.decodeToString())
        val session = coroutineContext[SyncSessionContext] ?: error("no session")
        if (r.op == ACCOUNT) {
            if (session.state != null) error("checked already")
            val (proof, outcome) = gate.answer(peer.device, session.sessionKey, r.proof)
            session.state = outcome
            return@SyncHandler json.encodeToString(Answer.serializer(), Answer(proof = proof)).toByteArray()
        }
        // No data unless this session's account check said GO.
        if (session.state != SyncAccountCheck.Outcome.GO) error("no account check")
        val a = when (r.op) {
            PULL -> Answer(batch = engine.answer(r.hello ?: error("no hello"), peerKey = peer.device))
            HELLO -> Answer(hello = engine.hello(peer.device))
            PUSH -> try {
                receive(engine, r.batch ?: error("no batch"), peer.device); Answer()
            } catch (e: SyncRefusedException) {
                Answer(refused = true, reason = e.reason.name)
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

    internal suspend fun call(c: SyncConversation, r: Request): Answer {
        val back = c.exchange(json.encodeToString(Request.serializer(), r).toByteArray())
        return runCatching { json.decodeFromString(Answer.serializer(), back.decodeToString()) }.getOrElse { throw broken() }
    }

    internal fun broken() = SyncException(SyncException.Reason.BROKEN, "bad answer")
}

/** The account check ended a session before any data: [outcome] is HOLD or SUSPENDED. */
class SyncAccountException(val outcome: SyncAccountCheck.Outcome) : Exception("account check: $outcome")

/**
 * The account check (api.md "Account check", [SyncAccountCheck]) as a sync session runs it, on either side:
 * 1. ensure the id ([me]: the phone's Handoff.ensureSyncAccount(), the desktop's SyncAccount.identity(...)),
 * 2. prove it, sealed, with the session's key, 3. verify the other side's proof, 4. settle: GO, HOLD or SUSPENDED (OTHER
 * suspends the pair in [pairings] on this side; the other side does the same on its own).
 */
class SyncAccountGate(
    private val me: suspend () -> SyncIdentity,
    private val pairings: SyncPairings,
) {
    /** The caller's side: sends its proof as the session's first message, checks the answer's. */
    suspend fun call(peerKey: String, c: SyncConversation): SyncAccountCheck.Outcome {
        val key = c.sessionKey ?: throw SyncRounds.broken()
        val mine = me()
        val back = SyncRounds.call(c, SyncRounds.Request(SyncRounds.ACCOUNT, proof = SyncAccountCheck.prove(key, mine, caller = true)))
        val verdict = SyncAccountCheck.verify(key, mine, back.proof.orEmpty(), theyAreCaller = false)
        return SyncAccountCheck.settle(verdict, peerOf(peerKey), pairings)
    }

    /** The answering side: checks the caller's [proof]; this side's proof to send back, and the session's outcome. */
    suspend fun answer(peerKey: String, sessionKey: ByteArray, proof: String?): Pair<String, SyncAccountCheck.Outcome> {
        val mine = me()
        val verdict = SyncAccountCheck.verify(sessionKey, mine, proof.orEmpty(), theyAreCaller = true)
        return SyncAccountCheck.prove(sessionKey, mine, caller = false) to SyncAccountCheck.settle(verdict, peerOf(peerKey), pairings)
    }

    private fun peerOf(id: String) = com.prism.music.sync.control.SyncPeer(id, pairings.peers.value.firstOrNull { it.id == id }?.name ?: id)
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
 * the engine: `SyncRunner(node) { peer, c -> SyncRounds.exchange(engine, peer.device, c, gate) }`. A peer that isn't a
 * sync pairing now (keyFor null: unpaired or suspended) is never called: the transport refuses before connecting.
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
        /**
         * A page was refused, on either side, for [reason] (NEWER_PROTOCOL: "Update Prism on the other device"; STORE_FULL:
         * "Sync storage is full"); the next try waits [waitMs], whatever changes meanwhile.
         */
        data class Refused(val waitMs: Long, val reason: SyncRefusedException.Reason = SyncRefusedException.Reason.OTHER) : Outcome
        /** The account check held (an account id not known yet): no data; the next try waits [waitMs], or less once the peer or the network changes. */
        data class Held(val waitMs: Long) : Outcome
        /** The account check found another YouTube account: no data, and the pair is suspended until a new sync pairing. */
        data object Suspended : Outcome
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
        } catch (e: SyncAccountException) {
            if (e.outcome == SyncAccountCheck.Outcome.SUSPENDED) Outcome.Suspended.also { backoff.failed(id) } else Outcome.Held(backoff.failed(id, place))
        } catch (e: SyncRefusedException) {
            Outcome.Refused(backoff.failed(id), e.reason)
        } catch (e: SyncException) {
            Outcome.Failed(e.reason, backoff.failed(id, place))
        } catch (_: Exception) {
            Outcome.Failed(null, backoff.failed(id, place))
        } finally {
            synchronized(running) { running.remove(id) }
        }
    }
}
