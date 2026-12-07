package desktop.signin

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * TEMPORARY: a minimal reader of a phone backup's settings, only for this branch's sign-in tests and page. The
 * orchestrator swaps in `desktop/data/backup/PhoneBackup.kt` (built in parallel) at merge.
 *
 * A phone backup (app data/Backup.kt) is a zip: `prism-backup.json` (the manifest, whose `parts` lists what it holds;
 * none before 1.7.8) and `settings.json` (every setting by name, tagged "s:…", "i:…" as BackupValue writes them). Only
 * those two entries are read, each with a size cap.
 */
internal object TemporaryBackupSettings {
    /** What a backup holds: its [parts] (null for one from before 1.7.8) and its settings, tagged. */
    data class Read(val parts: List<String>?, val tagged: Map<String, String>)

    fun read(file: File): Read? = runCatching { file.inputStream().buffered().use(::read) }.getOrNull()

    fun read(input: InputStream): Read? {
        var manifest: JsonObject? = null
        var settings: Map<String, String> = emptyMap()
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                when (e.name) {
                    MANIFEST -> manifest = runCatching { json.parseToJsonElement(capped(zip, MAX_MANIFEST).decodeToString()).jsonObject }.getOrNull()
                    SETTINGS -> settings = runCatching { json.decodeFromString(MAP, capped(zip, MAX_SETTINGS).decodeToString()) }.getOrDefault(emptyMap())
                }
            }
        }
        val m = manifest ?: return null
        val parts = runCatching { m["parts"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrNull()
        return Read(parts, settings)
    }

    /**
     * The sign-in in [file] for [SignInStore.signInFrom], plain; or why not: not a backup, or a backup without the
     * Accounts part (or without a cookie in it).
     */
    fun signInValues(file: File): Result<Map<String, String>> {
        val r = read(file) ?: return Result.failure(IllegalArgumentException(SignInStrings.NOT_A_BACKUP))
        if (r.parts != null && "ACCOUNTS" !in r.parts) return Result.failure(IllegalArgumentException(SignInStrings.NO_SIGN_IN))
        val values = SignIn.untag(r.tagged)
        if (values["cookie"].isNullOrBlank()) return Result.failure(IllegalArgumentException(SignInStrings.NO_SIGN_IN))
        return Result.success(values)
    }

    private fun capped(input: InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            require(out.size() <= max) { "entry too big" }
        }
        return out.toByteArray()
    }

    private const val MANIFEST = "prism-backup.json"
    private const val SETTINGS = "settings.json"
    /** The manifest lists downloaded songs; thousands still fit. */
    private const val MAX_MANIFEST = 32 * 1024 * 1024
    private const val MAX_SETTINGS = 8 * 1024 * 1024
    private val MAP = MapSerializer(String.serializer(), String.serializer())
    private val json = Json { ignoreUnknownKeys = true }
}
