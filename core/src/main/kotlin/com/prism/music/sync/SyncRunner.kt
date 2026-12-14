package com.prism.music.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.prism.music.sync.control.SyncControl
import com.prism.music.sync.control.SyncCounts
import com.prism.music.sync.control.SyncPairings
import com.prism.music.sync.control.SyncPeer
import com.prism.music.sync.control.SyncState

/**
 * How the runner reaches another device: one request out, one answer back, sealed with the pairing's key on the way
 * (branch sync/transport builds it). The other side's transport hands the request to its own runner's [SyncRunner.serve]
 * and sends back what that returns.
 */
fun interface SyncTransport {
    /** Sends [bytes] to [peer] and returns its answer. Throws when the peer can't be reached or refuses. */
    suspend fun exchange(peer: SyncPeer, bytes: ByteArray): ByteArray
}

/**
 * The devices this one has finished an exchange with: a device not among them is a new peer, and the first exchange with
 * it only adds ([Seeding]). Each is kept with the pairing it came through and when it last finished (Settings → Sync's
 * "Last synced"). Kept beside the sync store ([file], `<sync device>\t<pairing id>\t<ms>` a line), so a restore (which
 * empties the sync folder) meets everyone afresh; forgetting a pairing forgets its devices too.
 */
class MetPeers(private val file: java.io.File? = null) {
    private class Met(val peer: String, val at: Long)

    private val met = LinkedHashMap<String, Met>().apply {
        runCatching { file?.takeIf { it.isFile }?.readLines().orEmpty() }.getOrDefault(emptyList()).forEach { line ->
            val parts = line.split('\t')
            val device = parts[0].trim()
            if (device.isNotEmpty()) put(device, Met(parts.getOrNull(1).orEmpty(), parts.getOrNull(2)?.toLongOrNull() ?: 0L))
        }
    }

    operator fun contains(device: String) = synchronized(met) { device in met }

    /** A finished exchange with [device] (its sync id), reached through the pairing [peer], at [at]. */
    fun add(device: String, peer: String = "", at: Long = 0L) {
        if (device.isBlank() || device.length > SyncStore.MAX_DEVICE) return
        synchronized(met) { met[device] = Met(peer.take(SyncStore.MAX_DEVICE).filter { it != '\t' && it != '\n' }, at) }
        save()
    }

    /** When an exchange through the pairing [peer] last finished, or null for never. */
    fun lastSynced(peer: String): Long? = synchronized(met) { met.values.filter { it.peer == peer && it.at > 0 }.maxOfOrNull { it.at } }

    /** Forgets every device met through the pairing [peer]: pairing again later starts with a first exchange again. */
    fun forget(peer: String) {
        if (peer.isEmpty()) return
        val gone = synchronized(met) { met.entries.removeIf { it.value.peer == peer } }
        if (gone) save()
    }

    private fun save() {
        val f = file ?: return
        val text = synchronized(met) { met.entries.joinToString("\n") { (d, m) -> "$d\t${m.peer}\t${m.at}" } }
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = java.io.File(f.path + ".tmp")
            tmp.writeText(text)
            java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
    }
}

/** Why a sync didn't finish (the screen words it from this; [SyncStatus.Failed.words] is the plain English for logs). */
enum class SyncFailure {
    /** The other device didn't answer (not on the same network, asleep, Prism closed). */
    UNREACHABLE,
    /** The other device doesn't take this one as paired. */
    NOT_PAIRED,
    /** The other device runs a newer Prism whose sync this one can't read. */
    NEWER_PRISM,
    /** This device's sync data can't be read (from a newer Prism, or damaged). */
    DATA,
    /** Anything else (an answer that didn't read, a store that refused a change). */
    OTHER,
    /**
     * The exchange finished, but some of what came in can't be saved in the app yet (a kind keeps failing: the engine's
     * quarantine). It stays waiting and is tried again; [SyncStatus.Failed.kinds] says which.
     */
    STUCK,
}

/** What the runner is doing, for the first-sync screen and Settings → Sync. */
sealed interface SyncStatus {
    data object Idle : SyncStatus

    data class Syncing(val peer: SyncPeer) : SyncStatus

    /**
     * Finished with [peer]: [received] counts the other device's changes that won here, by kind ([SyncKinds] names, e.g.
     * `playlist`, `play`); [sent] how many changes went to it.
     */
    data class Done(val peer: SyncPeer, val received: Map<String, Int>, val sent: Int, val at: Long) : SyncStatus {
        val receivedTotal: Int get() = received.values.sum()
    }

    /** [kinds]: for [SyncFailure.STUCK], the kinds whose changes wait ([SyncKinds] names). */
    data class Failed(val peer: SyncPeer?, val reason: SyncFailure, val words: String, val kinds: List<String> = emptyList()) : SyncStatus
}

/**
 * One request of the exchange: round 1 carries [hello], round 2 carries [batch]. [yields]: the sender is the device
 * being set up, so in a first exchange the answerer's Looks and settings win ([LookSide]). [page]: 0 for an exchange's
 * first hello (the answerer scans first), then 1, 2, … for the hellos asking for further pages.
 */
@Serializable
data class SyncRequest(val device: String, val hello: SyncHello? = null, val batch: SyncBatch? = null, val yields: Boolean = false, val page: Int = 0)

/** The answer: to round 1 the answerer's [batch] and its own [hello]; to round 2 nothing. [error] when it refused. */
@Serializable
data class SyncReply(val batch: SyncBatch? = null, val hello: SyncHello? = null, val error: String? = null)

/**
 * One device's sync: it opens the sync store, holds the [SyncEngine] with the app's [kinds], and decides when to sync.
 * It is the platforms' [SyncControl] (Settings → Sync and the setup after a pairing use it): its peers are the sync
 * pairings it's given ([pairings]); [state] is the plain summary of [status].
 *
 * **The exchange** (api.md's four steps, over two request/answer rounds of [transport]):
 * 1. This device scans, then sends its hello. The other scans and answers with what this one is missing, plus its own hello.
 * 2. This device applies that, then sends what the other is missing. The other applies it and answers with nothing.
 *
 * **When** (the platform calls these):
 * - [changed] after a local edit: a scan and, if it found something, an exchange with each peer, [debounceMs] later
 *   (about 5 s; edits in a row wait for the last one).
 * - [syncAll] on the platform's moments: the phone on opening or coming back on Wi-Fi and every hour in the background;
 *   the desktop on start and every few minutes while it runs.
 * - [firstSync] right after the QR pairing: one exchange with that peer at once, its progress in [status] and [state].
 * - [syncNow] from Settings → Sync: [syncAll] at once, Wi-Fi or not.
 * - [serve] when another device's request comes in (the transport calls it).
 *
 * Nothing runs while [pairedPeers] is empty (no scan, no exchange), and an exchange only when [mayExchange] says so (the
 * phone: on Wi-Fi). Only one exchange this device starts runs at a time; answering another device's request doesn't wait
 * for it (both devices may start one at the same moment), and the engine keeps both apart.
 */
class SyncRunner(
    private val storage: SyncStorage,
    private val kinds: List<DataKind>,
    /** The devices paired for sync (the setup marks them; the transport finds their keys here too). */
    private val pairings: SyncPairings,
    private val scope: CoroutineScope,
    /** Null until a transport is plugged in: then the runner scans but sends nothing. */
    @Volatile var transport: SyncTransport? = null,
    /** Whether an exchange may start now (the phone: on Wi-Fi). [firstSync] doesn't ask. */
    private val mayExchange: () -> Boolean = { true },
    private val debounceMs: Long = DEBOUNCE_MS,
    /** Run once, after the store first opens on this run (seeding plays the store doesn't hold yet). */
    private val prepare: (SyncEngine) -> Unit = {},
    /** The devices met before ([MetPeers]; the platforms keep it in the sync folder). */
    private val met: MetPeers = MetPeers(),
    /**
     * This device is the one being set up when it pairs (the desktop: its first sign-in comes from the phone), so in
     * the first exchange of [firstSync] the other device's Looks and settings win where both have one.
     */
    private val firstSyncYields: Boolean = false,
    /** The listener's words for a failure, in the app's language ([SyncState.Failed.reason]); English by default. */
    private val reasonWords: (SyncStatus.Failed) -> String = { it.words },
    private val now: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    /** Changes a page carries at most (tests make it small to see the paging). */
    private val pageChanges: Int = SyncStore.PAGE_CHANGES,
    /**
     * The sync store's limits ([SyncLimits]): the platforms set its size cap ([SyncLimits.maxStoreBytes]: the phone
     * [PHONE_STORE_BYTES], the desktop [DESKTOP_STORE_BYTES]); everything else as the core sets it.
     */
    private val limits: SyncLimits = SyncLimits(),
) : SyncControl {
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    /** What the runner is doing, in detail (counts by kind, the failure's kind). */
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    override val state: StateFlow<SyncState> = _state.asStateFlow()

    override val pairedPeers: StateFlow<List<SyncPeer>> get() = pairings.peers

    /** Whether the exchange running now is a first sync ([SyncState]'s `first`). */
    @Volatile private var firstNow = false

    private fun show(s: SyncStatus) {
        _status.value = s
        _state.value = when (s) {
            SyncStatus.Idle -> SyncState.Idle
            is SyncStatus.Syncing -> SyncState.Syncing(s.peer, firstNow)
            is SyncStatus.Done -> SyncState.Done(s.peer, countsOf(s.received), firstNow, s.at)
            is SyncStatus.Failed -> SyncState.Failed(s.peer, runCatching { reasonWords(s) }.getOrElse { s.words }, firstNow)
        }
    }

    private val outgoing = Mutex()
    private var pending: Job? = null
    private var opened: SyncEngine? = null
    private var openFailed: Throwable? = null

    /** The engine, opened on first use; null when the store can't be read (then nothing syncs this run). */
    fun engine(): SyncEngine? = synchronized(this) {
        opened?.let { return it }
        if (openFailed != null) return null
        return runCatching { SyncStore.open(storage, limits = limits).let { store -> SyncEngine(store, kinds.map { k -> if (k is RegisterKind) Guarded(k, store, log) else k }) } }
            .onSuccess { e ->
                opened = e
                runCatching { prepare(e) }.onFailure { log("sync: preparing failed: $it") }
            }
            .onFailure { e -> openFailed = e; log("sync: the store can't be opened: $e"); show(SyncStatus.Failed(null, SyncFailure.DATA, words(SyncFailure.DATA))) }
            .getOrNull()
    }

    /** This device's id in the sync (made when the store is first opened). */
    val deviceId: String? get() = engine()?.store?.device

    /** Something changed here: a scan, and an exchange if it found anything, [debounceMs] after the last call. */
    fun changed() {
        if (pairedPeers.value.isEmpty()) return
        synchronized(this) {
            pending?.cancel()
            pending = scope.launch {
                delay(debounceMs)
                syncAll(onlyIfChanged = true)
            }
        }
    }

    /**
     * Scans, then exchanges with every paired peer (each in turn). With [onlyIfChanged], the exchange happens only when
     * the scan found a local change. Nothing when no peer is paired, or [mayExchange] says no (the scan still runs then,
     * so the change is stamped when it was made). Returns how many peers were synced.
     */
    suspend fun syncAll(onlyIfChanged: Boolean = false, force: Boolean = false): Int {
        val peers = pairedPeers.value
        if (peers.isEmpty()) return 0
        val engine = engine() ?: return 0
        val found = withContext(Dispatchers.IO) { runCatching { engine.scan() }.onFailure { log("sync: scan failed: $it") }.getOrDefault(emptyList()) }
        if (onlyIfChanged && found.isEmpty()) return 0
        if (transport == null || (!force && !mayExchange())) return 0
        var done = 0
        for (p in peers) if (exchangeWith(p, scanFirst = false)) done++
        return done
    }

    /**
     * The first sync with [peer], right after the QR pairing: an exchange at once (Wi-Fi or not), its progress in [status].
     * Like every first exchange with a new peer it only adds ([Seeding]). With [takeTheirs] (the device being set up: the
     * computer whose first sign-in the phone scanned), the other device's Looks and settings win where both have one.
     * True when it finished.
     */
    suspend fun runFirstSync(peer: SyncPeer, takeTheirs: Boolean = firstSyncYields): Boolean =
        exchangeWith(peer, scanFirst = true, yields = takeTheirs, first = true)

    /** [SyncControl.firstSync]: [runFirstSync] in the background; [state] follows it. */
    override fun firstSync(peer: SyncPeer) {
        scope.launch { runFirstSync(peer) }
    }

    /** [SyncControl.syncNow]: a scan and an exchange with every paired device, at once and Wi-Fi or not. */
    override fun syncNow() {
        scope.launch { syncAll(force = true) }
    }

    /** [SyncControl.forget]: the pairing goes; a later pairing with the same device starts with a first exchange again. */
    override fun forget(peer: SyncPeer) {
        met.forget(peer.id)
        pairings.forget(peer.id)
    }

    override fun lastSynced(peer: SyncPeer): Long? = met.lastSynced(peer.id)

    /** An exchange with [peer] (a scan first if [scanFirst]); true when it finished. Its progress goes to [status]. */
    suspend fun exchangeWith(peer: SyncPeer, scanFirst: Boolean = true, yields: Boolean = false, first: Boolean = false): Boolean {
        val engine = engine() ?: return false
        if (scanFirst) withContext(Dispatchers.IO) { runCatching { engine.scan() }.onFailure { log("sync: scan failed: $it") } }
        val counts = HashMap<String, Int>()
        return outgoing.withLock {
            firstNow = first
            val sent = exchange(peer, counts, yields) ?: return@withLock false
            val stuck = engine.quarantined()
            if (stuck.isEmpty()) show(SyncStatus.Done(peer, counts, sent, now()))
            else {
                stuck.forEach { log("sync: ${it.kind} waits (${it.waiting} changes, ${it.failures} tries): ${it.error}") }
                val names = stuck.map { it.kind }
                show(SyncStatus.Failed(peer, SyncFailure.STUCK, words(SyncFailure.STUCK, names), names))
            }
            true
        }
    }

    /**
     * The two rounds with [peer], page by page ([SyncBatch.more]); how many changes were sent, or null when it failed
     * ([status] says why). A first exchange with a new device is seeded page by page ([Seeding.prepare]) and its lists
     * settled once every page is in.
     */
    private suspend fun exchange(peer: SyncPeer, counts: MutableMap<String, Int>, yields: Boolean = false): Int? {
        val engine = engine() ?: return null
        val t = transport ?: return fail(peer, SyncFailure.UNREACHABLE, null)
        show(SyncStatus.Syncing(peer))
        return try {
            withTimeout(EXCHANGE_TIMEOUT_MS) {
                suspend fun ask(r: SyncRequest): SyncReply = decodeReply(t.exchange(peer, encode(r)))
                // Round 1: the other device's pages, each answering a fresh hello of this one.
                var reply = ask(SyncRequest(engine.store.device, hello = engine.hello()))
                reply.error?.let { return@withTimeout fail(peer, failureOf(it), null) }
                var theirHello = reply.hello ?: return@withTimeout fail(peer, SyncFailure.OTHER, null)
                if (theirHello.protocol > SyncHello.PROTOCOL) return@withTimeout fail(peer, SyncFailure.NEWER_PRISM, null)
                val seeding = isNew(engine, theirHello.device)
                val settles = ArrayList<Seeding.Settle>()
                val theirs = ArrayList<Change>()
                var pages = 0
                while (true) {
                    val page = reply.batch ?: return@withTimeout fail(peer, SyncFailure.OTHER, null)
                    if (page.protocol > SyncHello.PROTOCOL) return@withTimeout fail(peer, SyncFailure.NEWER_PRISM, null)
                    if (++pages > MAX_PAGES) return@withTimeout fail(peer, SyncFailure.OTHER, null)
                    val won = withContext(Dispatchers.IO) {
                        if (seeding) {
                            val seeded = Seeding.prepare(engine.store, kinds, page, if (yields) LookSide.THEIRS else LookSide.BY_STAMP)
                            seeded.taken.forEach { (k, n) -> counts[k] = (counts[k] ?: 0) + n }
                            settles += seeded.settle
                            theirs += page.changes.filter { isListChange(it.kind) }
                        }
                        receivePage(engine, page, peer.id)
                    }
                    won.groupingBy { kindOf(it.kind) }.eachCount().forEach { (k, n) -> counts[k] = (counts[k] ?: 0) + n }
                    if (!page.more) break
                    reply = ask(SyncRequest(engine.store.device, hello = engine.hello(), page = pages))
                    reply.error?.let { return@withTimeout fail(peer, failureOf(it), null) }
                    reply.hello?.let { theirHello = it }
                }
                if (settles.isNotEmpty()) withContext(Dispatchers.IO) { Seeding.settle(engine.store, kinds, settles, theirs) }
                // Round 2: this device's pages, each answering the other's latest hello.
                var sent = 0
                pages = 0
                var answering = theirHello
                while (true) {
                    val mine = withContext(Dispatchers.IO) { engine.answer(answering, maxChanges = pageChanges) }
                    val r = ask(SyncRequest(engine.store.device, batch = mine, yields = yields))
                    r.error?.let { return@withTimeout fail(peer, failureOf(it), null) }
                    sent += mine.changes.size
                    if (!mine.more) break
                    if (++pages > MAX_PAGES) return@withTimeout fail(peer, SyncFailure.OTHER, null)
                    answering = r.hello ?: return@withTimeout fail(peer, SyncFailure.OTHER, null)
                }
                met.add(theirHello.device, peer.id, now())
                sent
            }
        } catch (e: CancellationException) {
            if (e is kotlinx.coroutines.TimeoutCancellationException) fail(peer, SyncFailure.UNREACHABLE, e) else throw e
        } catch (e: java.io.IOException) {
            fail(peer, SyncFailure.UNREACHABLE, e)
        } catch (e: SyncRefusedException) {
            fail(peer, SyncFailure.OTHER, e)
        } catch (e: Exception) {
            fail(peer, SyncFailure.OTHER, e)
        }
    }

    /** A first exchange being answered here, page by page: what settles once its last page is in. */
    private class Serving(val settles: MutableList<Seeding.Settle> = ArrayList(), val theirs: MutableList<Change> = ArrayList(), var kept: Int = 0)
    private val serving = HashMap<String, Serving>()

    /**
     * Another device's request (the transport hands it in after checking the seal): a hello gets this device's next page
     * and its own hello (after a scan, so the answer holds the newest edits); a page is applied, and answered with a
     * fresh hello while more pages follow. [from] must be paired.
     */
    suspend fun serve(from: SyncPeer, request: ByteArray): ByteArray {
        if (pairedPeers.value.none { it.id == from.id }) return encode(SyncReply(error = ERR_NOT_PAIRED))
        val engine = engine() ?: return encode(SyncReply(error = ERR_DATA))
        val req = runCatching { json.decodeFromString(SyncRequest.serializer(), request.decodeToString()) }.getOrNull()
            ?: return encode(SyncReply(error = ERR_BAD))
        return withContext(Dispatchers.IO) {
            try {
                when {
                    req.hello != null -> {
                        if (req.hello.protocol > SyncHello.PROTOCOL) return@withContext encode(SyncReply(error = ERR_NEWER))
                        // A scan for the exchange's first page only; its further pages follow at once.
                        if (req.page == 0) runCatching { engine.scan() }.onFailure { log("sync: scan failed: $it") }
                        encode(SyncReply(batch = engine.answer(req.hello, maxChanges = pageChanges), hello = engine.hello()))
                    }
                    req.batch != null -> {
                        if (req.batch.protocol > SyncHello.PROTOCOL) return@withContext encode(SyncReply(error = ERR_NEWER))
                        // A first exchange only adds: what was kept here goes back to the other device in a moment.
                        val first = isNew(engine, req.device)
                        val sv = if (!first) null else synchronized(serving) { serving.getOrPut(from.id) { Serving() } }
                        if (sv != null) {
                            val seeded = Seeding.prepare(engine.store, kinds, req.batch, if (req.yields) LookSide.OURS else LookSide.BY_STAMP)
                            sv.kept += seeded.keptBack
                            sv.settles += seeded.settle
                            sv.theirs += req.batch.changes.filter { isListChange(it.kind) }
                        }
                        receivePage(engine, req.batch, from.id)
                        if (req.batch.more) return@withContext encode(SyncReply(hello = engine.hello()))
                        synchronized(serving) { serving.remove(from.id) }
                        val settled = if (sv == null) 0 else Seeding.settle(engine.store, kinds, sv.settles, sv.theirs)
                        met.add(req.device, from.id, now())
                        if ((sv?.kept ?: 0) + settled > 0) scope.launch { delay(debounceMs); syncAll() }
                        encode(SyncReply())
                    }
                    else -> encode(SyncReply(error = ERR_BAD))
                }
            } catch (e: Exception) {
                log("sync: a request from ${from.id} failed: $e")
                synchronized(serving) { serving.remove(from.id) }
                encode(SyncReply(error = if (e is SyncRefusedException) ERR_REFUSED else ERR_OTHER))
            }
        }
    }

    private val listKinds: Set<String> = kinds.filterIsInstance<ListKind>().map { it.name }.toSet()

    /** A list's entry, value or order change (kept through a first exchange to settle its order). */
    private fun isListChange(kind: String) = kind.substringBefore('#') in listKinds

    /**
     * Every page this device takes in goes through here, with the pairing it came through. [peerKey] is that pairing's
     * stable key ([SyncPairings.keyFor]), never the other device's sync id (which can change after a clone is found):
     * core round 3 adds it to [SyncEngine.receive], and this is the one call to pass it in.
     */
    private fun receivePage(engine: SyncEngine, batch: SyncBatch, pairing: String): List<Change> {
        @Suppress("UNUSED_VARIABLE") val peerKey: String? = pairings.keyFor(pairing)
        return engine.receive(batch)
    }

    /** Whether [device] is a new peer: this device has never finished an exchange with it ([MetPeers]). */
    private fun isNew(engine: SyncEngine, device: String) = device != engine.store.device && device !in met

    private fun fail(peer: SyncPeer?, reason: SyncFailure, e: Throwable?): Int? {
        e?.let { log("sync: with ${peer?.id}: $reason: $it") }
        show(SyncStatus.Failed(peer, reason, words(reason)))
        return null
    }

    /**
     * A kind whose rows come back empty while the sync store holds [MASS_EMPTY] or more of its items is skipped by that
     * scan: far more likely a file that didn't read than a listener who emptied it all at once, and a scan would turn it
     * into deletions on every other device. Emptying it by hand then syncs once some of it is back, or on the other side.
     */
    private class Guarded(private val inner: RegisterKind, private val store: SyncStore, private val log: (String) -> Unit) : RegisterKind by inner {
        override fun rows(): Map<String, String>? {
            val rows = inner.rows() ?: return null
            if (rows.isEmpty()) {
                val held = store.live(name).size
                if (held >= MASS_EMPTY) { log("sync: ${inner.name} read as empty while $held are held: not scanned"); return null }
            }
            return rows
        }
    }

    companion object {
        /** How many items a kind may hold before an empty read of it is taken as a failed read ([Guarded]). */
        const val MASS_EMPTY = 10

        /** About 5 s after an edit (plan-sync.md, "When it syncs"). */
        const val DEBOUNCE_MS = 5_000L
        /** The longest one exchange may take (a first sync carries the whole library and every play). */
        const val EXCHANGE_TIMEOUT_MS = 180_000L

        const val ERR_NOT_PAIRED = "not-paired"
        const val ERR_NEWER = "newer"
        const val ERR_DATA = "data"
        const val ERR_BAD = "bad-request"
        const val ERR_OTHER = "other"
        /** The page didn't answer a hello of the receiver's (it synced with someone else meanwhile): the next try works. */
        const val ERR_REFUSED = "refused"
        /** Pages either way in one exchange, at most (about 2 MB each). */
        const val MAX_PAGES = SyncStore.MAX_PAGES
        /** The phone's sync store holds at most this (plan: 32 MB). */
        const val PHONE_STORE_BYTES = 32L * 1024 * 1024
        /** The desktop's sync store holds at most this (the core's default, 128 MB). */
        const val DESKTOP_STORE_BYTES = 128L * 1024 * 1024

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun encode(r: SyncRequest): ByteArray = json.encodeToString(SyncRequest.serializer(), r).encodeToByteArray()
        fun encode(r: SyncReply): ByteArray = json.encodeToString(SyncReply.serializer(), r).encodeToByteArray()
        fun decodeReply(bytes: ByteArray): SyncReply = json.decodeFromString(SyncReply.serializer(), bytes.decodeToString())

        private fun failureOf(error: String) = when (error) {
            ERR_NOT_PAIRED -> SyncFailure.NOT_PAIRED
            ERR_NEWER -> SyncFailure.NEWER_PRISM
            ERR_DATA -> SyncFailure.OTHER
            else -> SyncFailure.OTHER
        }

        /** [SyncState.Done]'s counts: playlists, Looks and plays that came in. */
        fun countsOf(received: Map<String, Int>) = SyncCounts(
            playlists = received[SyncKinds.PLAYLIST] ?: 0,
            looks = received[SyncKinds.LOOK] ?: 0,
            plays = received[SyncKinds.PLAY] ?: 0,
        )

        /** A list's entry and order kinds count as their list kind (`playlist.song#order` → `playlist.song`). */
        private fun kindOf(kind: String) = kind.substringBefore('#')

        /** The plain words for [reason] (logs, and the screen's fallback; screens word it in the listener's language). */
        fun words(reason: SyncFailure, kinds: List<String> = emptyList()): String = when (reason) {
            SyncFailure.UNREACHABLE -> "The other device didn't answer. Check that both are on the same Wi-Fi with Prism open."
            SyncFailure.NOT_PAIRED -> "The other device doesn't know this one. Pair them again with the QR code."
            SyncFailure.NEWER_PRISM -> "The other device has a newer Prism. Update Prism here to keep them in sync."
            SyncFailure.DATA -> "Prism couldn't read its sync data on this device."
            SyncFailure.OTHER -> "Something went wrong while syncing. Prism will try again."
            SyncFailure.STUCK -> "Some changes couldn't be saved on this device yet" +
                (kinds.map(::kindWords).distinct().takeIf { it.isNotEmpty() }?.joinToString(", ", " (", ")") ?: "") + ". Prism will try again."
        }

        /** A kind's name in plain words (logs and the English fallback). */
        fun kindWords(kind: String): String = when (kind.substringBefore('#')) {
            SyncKinds.PLAYLIST, SyncKinds.PLAYLIST_SONG, SyncKinds.SAVED_PLAYLIST, SyncKinds.KEPT_PLAYLIST -> "playlists"
            SyncKinds.FOLDER, SyncKinds.FOLDER_OF -> "folders"
            SyncKinds.ALBUM -> "albums"
            SyncKinds.PLAY -> "Replay"
            SyncKinds.LOOK -> "Looks"
            SyncKinds.SETTING -> "settings"
            SyncKinds.TAG -> "tags"
            SyncKinds.USER_LYRICS, SyncKinds.LYRIC_OFFSET -> "lyrics"
            SyncKinds.COVER -> "covers"
            else -> "song choices"
        }
    }
}
