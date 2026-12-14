package desktop.signin.connect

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
    @Serializable
    private data class Paired(val name: String, val key: String)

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

    /** This computer's id on the link ([com.prism.music.connect.HMsg.Challenge.device]). */
    val device: String get() = data.me

    @Synchronized fun secretFor(device: String): String? = data.pairs[device]?.key

    /** Paired phones: id → name. */
    @Synchronized fun paired(): Map<String, String> = data.pairs.mapValues { it.value.name }

    @Synchronized fun save(device: String, name: String, secret: String) {
        // The most a list keeps (oldest first out): a computer pairs with a few phones, not hundreds.
        val pairs = (data.pairs - device).entries.toList().takeLast(MAX_PAIRS - 1).associate { it.key to it.value } + (device to Paired(name, secret))
        data = data.copy(pairs = pairs)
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
        sealed.write(json.encodeToString(Data.serializer(), data).toByteArray())
    }

    companion object {
        const val FILE = "connect-pairings.bin"
        private const val MAGIC = "PRCP"
        private const val MAX_PAIRS = 16
        private val json = Json { ignoreUnknownKeys = true }
    }
}
