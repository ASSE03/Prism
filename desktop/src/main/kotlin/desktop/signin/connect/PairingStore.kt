package desktop.signin.connect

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
     * Sync. [kind]: what the device said it was when it paired with its code ("phone", "tv"; "" before 1.9.0).
     */
    @Serializable
    private data class Paired(val name: String, val key: String, val sync: Boolean = false, val kind: String = "")

    @Serializable
    private data class Data(val me: String, val pairs: Map<String, Paired> = emptyMap())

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

    /** This computer's id on the link ([com.prism.music.connect.HMsg.Challenge.device]). */
    val device: String get() = data.me

    @Synchronized fun secretFor(device: String): String? = data.pairs[device]?.key

    /** Paired phones: id → name. */
    @Synchronized fun paired(): Map<String, String> = data.pairs.mapValues { it.value.name }

    @Synchronized fun save(device: String, name: String, secret: String, kind: String = "") {
        // The most a list keeps (oldest first out): a computer pairs with a few phones, not hundreds.
        // A pairing (again) under this id starts without a sync mark or a kind: the id is only what the device says,
        // so whatever paired before under it doesn't hand its mark on. The setup marks it again when it asked for sync.
        val pairs = (data.pairs - device).entries.toList().takeLast(MAX_PAIRS - 1).associate { it.key to it.value } + (device to Paired(name, secret, kind = kind))
        data = data.copy(pairs = pairs)
        write()
    }

    /** Marks a paired phone as a sync pairing; nothing when it isn't paired. */
    @Synchronized fun markSync(device: String) {
        val p = data.pairs[device] ?: return
        if (p.sync) return
        data = data.copy(pairs = data.pairs + (device to p.copy(sync = true)))
        write()
    }

    @Synchronized fun isSync(device: String): Boolean = data.pairs[device]?.sync == true

    /** What [device] was when it paired with its code; null when nothing was kept. */
    @Synchronized fun kindOf(device: String): String? = data.pairs[device]?.kind?.takeIf { it.isNotEmpty() }

    /** Right after a code-confirmed pairing only: what [device] said it is (kept only when nothing is kept yet). */
    @Synchronized fun pairedKind(device: String, kind: String) {
        val p = data.pairs[device] ?: return
        if (p.kind.isNotEmpty() || kind.isEmpty()) return
        data = data.copy(pairs = data.pairs + (device to p.copy(kind = kind)))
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
        sealed.write(json.encodeToString(Data.serializer(), data).toByteArray())
    }

    private fun listSync(): List<SyncPeer> =
        data.pairs.filterValues { it.sync }.map { SyncPeer(it.key, it.value.name) }.sortedBy { it.name.lowercase() }

    /** This store as sync's [SyncPairings] (one store, so forgetting here forgets the sign-in page's pairing too). */
    val asSyncPairings: SyncPairings by lazy {
        object : SyncPairings {
            override val peers: StateFlow<List<SyncPeer>> get() = syncPeers
            override fun mark(peer: SyncPeer) = markSync(peer.id)
            override fun forget(id: String) = this@PairingStore.forget(id)
            override fun keyFor(id: String): String? = if (isSync(id)) secretFor(id) else null
        }
    }

    companion object {
        const val FILE = "connect-pairings.bin"
        private const val MAGIC = "PRCP"
        private const val MAX_PAIRS = 16
        private val json = Json { ignoreUnknownKeys = true }
    }
}
