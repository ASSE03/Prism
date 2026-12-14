package desktop.signin.connect

import com.prism.music.sync.control.SyncAccount
import com.prism.music.sync.control.SyncPairings
import com.prism.music.sync.control.SyncPeer
import desktop.signin.Dpapi
import desktop.signin.Protector
import desktop.signin.SealedFile
import desktop.signin.SignInPaths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * This computer's side of Prism Connect pairings: its own device id and, per paired phone, the pairing's key (as the
 * phone keeps them in its "connect_handoff" prefs). Kept sealed for this Windows user ([Protector], DPAPI) in
 * `connect-pairings.bin`; a file that doesn't open starts afresh (a new id, so phones simply pair again).
 */
class PairingStore(
    dataDir: File = SignInPaths.dataDir(),
    protector: Protector = Dpapi("connect-pairings"),
) {
    /**
     * [sync]: a sync pairing too (plan-sync.md section Q): set after the phone's sign-in, or a pairing from Settings →
     * Sync. [suspended]: found synced with another YouTube account (SyncAccountCheck); a new sync pairing lifts it.
     */
    @Serializable
    private data class Paired(val name: String, val key: String, val sync: Boolean = false, val suspended: Boolean = false)

    @Serializable
    private data class Data(
        val me: String, val pairs: Map<String, Paired> = emptyMap(),
        /** The account (SyncAccount.stored) the sync marks were made under; a sign-in to another drops them. */
        val syncAccount: String? = null,
    )

    private val sealed = SealedFile(File(dataDir, FILE), MAGIC, protector)
    private var data: Data = sealed.read()
        ?.let { runCatching { json.decodeFromString(Data.serializer(), it.decodeToString()) }.getOrNull() }
        ?.takeIf { it.me.isNotBlank() }
        ?: Data(UUID.randomUUID().toString()).also { fresh -> runCatching { sealed.write(json.encodeToString(Data.serializer(), fresh).toByteArray()) } }

    private val _phones = MutableStateFlow(data.pairs.mapValues { it.value.name })
    /** Paired phones (id → name) as they change, for the sign-in page's list. */
    val phones: StateFlow<Map<String, String>> = _phones.asStateFlow()

    private val _sync = MutableStateFlow(listSync())
    /** Sync pairings (by name), as they change: Settings → Sync's list. */
    val syncPeers: StateFlow<List<SyncPeer>> = _sync.asStateFlow()

    private val _suspended = MutableStateFlow(listSuspended())
    /** Sync pairings suspended (another YouTube account), as they change. */
    val suspendedPeers: StateFlow<Set<String>> = _suspended.asStateFlow()

    /** This computer's id on the link ([com.prism.music.connect.HMsg.Challenge.device]). */
    val device: String get() = data.me

    @Synchronized fun secretFor(device: String): String? = data.pairs[device]?.key

    /** Paired phones: id → name. */
    @Synchronized fun paired(): Map<String, String> = data.pairs.mapValues { it.value.name }

    @Synchronized fun save(device: String, name: String, secret: String) {
        // The most a list keeps (oldest first out): a computer pairs with a few phones, not hundreds.
        // A pairing again keeps its sync mark (the same phone, new keys).
        val was = data.pairs[device]
        val pairs = (data.pairs - device).entries.toList().takeLast(MAX_PAIRS - 1).associate { it.key to it.value } +
            (device to Paired(name, secret, was?.sync == true, was?.suspended == true))
        data = data.copy(pairs = pairs)
        write()
    }

    /** Marks a paired phone as a sync pairing, made under [account] (null: signed out); nothing when it isn't paired. */
    @Synchronized fun markSync(device: String, account: String? = null) {
        val p = data.pairs[device] ?: return
        data = data.copy(pairs = data.pairs + (device to p.copy(sync = true, suspended = false)), syncAccount = account?.let(SyncAccount::stored) ?: data.syncAccount)
        write()
    }

    /**
     * This computer's sign-in changed to [now] (SyncAccount.key): a sign-in to another account than the marks were made
     * under drops every sync mark (the phones keep their Connect pairing but have to scan again for sync). Signing out
     * ([now] null) keeps them. True when marks were dropped.
     */
    @Synchronized fun accountChanged(now: String?): Boolean {
        now ?: return false
        val was = data.syncAccount
        if (was == null) {
            if (data.pairs.values.any { it.sync }) { data = data.copy(syncAccount = SyncAccount.stored(now)); write() }
            return false
        }
        if (was == SyncAccount.stored(now)) return false
        data = data.copy(pairs = data.pairs.mapValues { it.value.copy(sync = false, suspended = false) }, syncAccount = null)
        write()
        return true
    }

    @Synchronized fun isSync(device: String): Boolean = data.pairs[device]?.sync == true

    @Synchronized fun isSuspended(device: String): Boolean = data.pairs[device]?.let { it.sync && it.suspended } == true

    /** Suspends a sync pairing (SyncAccountCheck found another YouTube account); nothing when it isn't one. */
    @Synchronized fun suspendSync(device: String) {
        val p = data.pairs[device]?.takeIf { it.sync } ?: return
        data = data.copy(pairs = data.pairs + (device to p.copy(suspended = true)))
        write()
    }

    /** Forgets one phone: it has to pair again (with a code shown here) before it can send a sign-in. */
    @Synchronized fun forget(device: String) {
        data = data.copy(pairs = data.pairs - device)
        write()
    }

    /** Forgets every phone. */
    @Synchronized fun forgetAll() {
        data = data.copy(pairs = emptyMap())
        write()
    }

    /** Kept sealed; the list shown follows what's in force even when the file couldn't be written. */
    private fun write() {
        _phones.value = data.pairs.mapValues { it.value.name }
        _sync.value = listSync()
        _suspended.value = listSuspended()
        sealed.write(json.encodeToString(Data.serializer(), data).toByteArray())
    }

    private fun listSuspended(): Set<String> = data.pairs.filterValues { it.sync && it.suspended }.keys

    private fun listSync(): List<SyncPeer> =
        data.pairs.filterValues { it.sync }.map { SyncPeer(it.key, it.value.name) }.sortedBy { it.name.lowercase() }

    /**
     * This store as sync's [SyncPairings] (one store, so forgetting here forgets the sign-in page's pairing too); marks
     * are made under [account] (SyncAccount.key now).
     */
    fun asSyncPairings(account: () -> String? = { null }): SyncPairings =
        object : SyncPairings {
            override val peers: StateFlow<List<SyncPeer>> get() = syncPeers
            override fun mark(peer: SyncPeer) = markSync(peer.id, account())
            override fun forget(id: String) = this@PairingStore.forget(id)
            override fun keyFor(id: String): String? = if (isSync(id) && !isSuspended(id)) secretFor(id) else null
            override val suspended: StateFlow<Set<String>> get() = suspendedPeers
            override fun suspend(id: String) = suspendSync(id)
        }

    companion object {
        const val FILE = "connect-pairings.bin"
        private const val MAGIC = "PRCP"
        private const val MAX_PAIRS = 16
        private val json = Json { ignoreUnknownKeys = true }
    }
}
