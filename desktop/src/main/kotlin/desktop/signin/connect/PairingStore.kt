package desktop.signin.connect

import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncPairing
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
    /** [kind]: what the device said it is when it last proved its pairing ("phone", "tv"; empty: not known yet). */
    @Serializable
    private data class Paired(val name: String, val key: String, val kind: String = "")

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

    private val _sync = MutableStateFlow(syncOf(data))
    /** The pairings home-network sync keeps in step with: phones, as each proved itself ([noteKind]). Never a TV. */
    val syncPairings: StateFlow<List<SyncPairing>> = _sync.asStateFlow()

    /** This computer's id on the link ([com.prism.music.connect.HMsg.Challenge.device]). */
    val device: String get() = data.me

    @Synchronized fun secretFor(device: String): String? = data.pairs[device]?.key

    /** Paired phones: id → name. */
    @Synchronized fun paired(): Map<String, String> = data.pairs.mapValues { it.value.name }

    @Synchronized fun save(device: String, name: String, secret: String) {
        // The most a list keeps (oldest first out): a computer pairs with a few phones, not hundreds.
        val kind = data.pairs[device]?.kind.orEmpty()
        val pairs = (data.pairs - device).entries.toList().takeLast(MAX_PAIRS - 1).associate { it.key to it.value } + (device to Paired(name, secret, kind))
        data = data.copy(pairs = pairs)
        write()
    }

    /** [device] proved its pairing and said it is a [kind] (kept; a device not paired here is ignored). */
    @Synchronized fun noteKind(device: String, kind: String) {
        val k = kind.filter { it in 'a'..'z' }.take(16)
        val p = data.pairs[device] ?: return
        if (k.isEmpty() || p.kind == k) return
        data = data.copy(pairs = data.pairs + (device to p.copy(kind = k)))
        write()
    }

    /** What [device] said it is ("" when not known). */
    @Synchronized fun kindOf(device: String): String = data.pairs[device]?.kind.orEmpty()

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
        _sync.value = syncOf(data)
        sealed.write(json.encodeToString(Data.serializer(), data).toByteArray())
    }

    companion object {
        const val FILE = "connect-pairings.bin"
        private const val MAGIC = "PRCP"
        private const val MAX_PAIRS = 16
        private val json = Json { ignoreUnknownKeys = true }

        private fun syncOf(d: Data): List<SyncPairing> = d.pairs.filterValues { it.kind == SyncIds.KIND_PHONE }
            .map { (id, p) -> SyncPairing(id, p.name, p.key) }.sortedBy { it.name.lowercase() }
    }
}
