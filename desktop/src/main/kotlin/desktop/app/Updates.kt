package desktop.app

import com.prism.music.R
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.arr
import com.prism.music.data.innertube.str
import com.prism.music.tr
import desktop.data.DesktopPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Properties

/**
 * A newer Prism for Windows: its installer and that file's SHA-256 (from GitHub's own record of the file), or only its
 * release page when the release has no installer with a known checksum.
 */
data class DesktopUpdate(val version: String, val page: String, val installer: String? = null, val sha256: String? = null) {
    val canInstall: Boolean get() = installer != null && sha256 != null
}

sealed interface DesktopUpdateProgress {
    data object Idle : DesktopUpdateProgress
    data class Downloading(val fraction: Float?) : DesktopUpdateProgress
    /** Handed to Windows Installer, which upgrades Prism in place; Prism quits so its files can be replaced. */
    data object Installing : DesktopUpdateProgress
    data class Failed(val message: String) : DesktopUpdateProgress
}

/**
 * Asks GitHub for Prism's latest release at start and then once a day while Prism is open (plan-desktop.md §6, the
 * phone's rule: no code updates between releases, pre-releases never offered). Only the public release record and
 * file are fetched; nothing about the listener is sent. "Update" downloads the installer, checks its SHA-256 against
 * GitHub's record, then opens it; a release without that falls back to opening its page.
 */
class DesktopUpdates(
    private val net: Net,
    private val scope: CoroutineScope,
    private val dir: File = File(DesktopPaths.dataDir, "updates"),
    private val current: String = BuildInfo.VERSION,
    private val launcher: Launcher = Launcher.Windows,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** How Prism reaches GitHub; a fake in tests. */
    interface Net {
        /** The latest release's JSON, or null when GitHub answered "not modified" for [etag]. Throws when unreachable. */
        fun latest(etag: String?): Pair<String, String?>?
        fun download(url: String): Pair<InputStream, Long?>
    }

    /** Opens an installer or a page; a fake in tests (nothing is ever run from a test). */
    interface Launcher {
        fun install(msi: File)
        fun open(url: String)

        object Windows : Launcher {
            override fun install(msi: File) {
                ProcessBuilder("msiexec", "/i", msi.absolutePath).start()
            }
            override fun open(url: String) {
                java.awt.Desktop.getDesktop().browse(java.net.URI(url))
            }
        }
    }

    private val stateFile = File(dir, "updates.properties")
    private val props = Properties().apply { runCatching { stateFile.inputStream().use { load(it) } } }
    private val _available = MutableStateFlow(saved())
    /** The update to offer, or null when Prism is current, the check is off, or this version was put off. */
    val available: StateFlow<DesktopUpdate?> = _available.asStateFlow()
    private val _progress = MutableStateFlow<DesktopUpdateProgress>(DesktopUpdateProgress.Idle)
    val progress: StateFlow<DesktopUpdateProgress> = _progress.asStateFlow()
    private var job: Job? = null

    /** On unless turned off (as on the phone). */
    var checkEnabled: Boolean
        get() = props.getProperty("check", "true").toBoolean()
        set(value) {
            props.setProperty("check", value.toString()); save()
            _available.value = saved()
        }

    init {
        // An installer left from an update that has happened (this Prism is that version or newer) is no use now.
        dir.listFiles()?.filter { it.name.startsWith("Prism-") }?.forEach { f ->
            val v = f.name.removePrefix("Prism-").substringBefore(".msi")
            if (!isNewer(v, current)) f.delete()
        }
    }

    private fun saved(): DesktopUpdate? {
        if (!checkEnabled) return null
        val v = props.getProperty("latest_version") ?: return null
        val page = props.getProperty("latest_page") ?: return null
        return DesktopUpdate(v, page, props.getProperty("latest_installer"), props.getProperty("latest_sha256"))
            .takeIf { isNewer(v, current) && v != props.getProperty("dismissed") }
    }

    private fun save() {
        dir.mkdirs()
        val tmp = File(dir, "updates.properties.tmp")
        tmp.outputStream().use { props.store(it, null) }
        if (!tmp.renameTo(stateFile)) { stateFile.delete(); tmp.renameTo(stateFile) }
    }

    /** Checks now if a day has passed since the last check, then once a day while Prism is open. */
    fun start(): Job = scope.launch(Dispatchers.IO) {
        while (isActive) {
            if (checkEnabled && dueToCheck(now(), props.getProperty("checked_at")?.toLongOrNull() ?: 0L)) {
                runCatching { fetch() }.onFailure { System.err.println("update check: $it") }
            }
            delay(CHECK_EVERY_MS / 4)
        }
    }

    /** Asks GitHub right away (About's "Check for updates"): a version put off is offered again. */
    suspend fun checkNow(): DesktopUpdate? = withContext(Dispatchers.IO) {
        props.remove("dismissed")
        fetch()
        _available.value
    }

    internal fun fetch() {
        val etag = props.getProperty("etag")?.takeIf { props.containsKey("latest_version") }
        val answer = net.latest(etag)
        if (answer != null) {
            val (body, newEtag) = answer
            parse(body)?.let { u ->
                props.setProperty("latest_version", u.version)
                props.setProperty("latest_page", u.page)
                // Both or neither: an installer is only offered with the checksum it is checked against.
                if (u.canInstall) {
                    props.setProperty("latest_installer", u.installer)
                    props.setProperty("latest_sha256", u.sha256)
                } else {
                    props.remove("latest_installer")
                    props.remove("latest_sha256")
                }
            }
            newEtag?.let { props.setProperty("etag", it) }
        }
        props.setProperty("checked_at", now().toString())
        save()
        _available.value = saved()
    }

    /** "Not now": hides it until a newer version than this one comes out. */
    fun dismiss() {
        _available.value?.let { props.setProperty("dismissed", it.version); save() }
        _available.value = null
        _progress.value = DesktopUpdateProgress.Idle
    }

    /** The release page ("What's new"). */
    fun openPage(update: DesktopUpdate) = runCatching { launcher.open(update.page) }

    /**
     * Downloads the installer, checks it, and opens it. One at a time: a second press while it downloads does nothing.
     * A release Prism can't check opens its page instead. [onHandedOver] runs once Windows Installer has it (Prism
     * quits then, so the installer can replace its files).
     */
    fun install(update: DesktopUpdate, onHandedOver: () -> Unit = {}) {
        if (job?.isActive == true) return
        if (!update.canInstall) { openPage(update); return }
        _progress.value = DesktopUpdateProgress.Downloading(null)
        job = scope.launch(Dispatchers.IO) {
            val result = runCatching {
                val msi = download(update)
                _progress.value = DesktopUpdateProgress.Installing
                launcher.install(msi)
            }
            if (result.isSuccess) onHandedOver()
            else if (isActive) _progress.value = DesktopUpdateProgress.Failed(tr(R.string.the_update_didn_t_download))
        }
    }

    private fun download(update: DesktopUpdate): File {
        dir.mkdirs()
        val file = File(dir, "Prism-${update.version}.msi")
        // One already here is used only if it is still the file GitHub lists.
        if (file.isFile && sha256(file) == update.sha256) return file
        val part = File(dir, file.name + ".part")
        part.delete()
        try {
            val (input, length) = net.download(update.installer!!)
            val digest = MessageDigest.getInstance("SHA-256")
            input.use { ins ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (done > MAX_INSTALLER_BYTES) throw java.io.IOException("the installer is larger than any Prism installer")
                        _progress.value = DesktopUpdateProgress.Downloading(length?.takeIf { it > 0 }?.let { (done.toFloat() / it).coerceIn(0f, 1f) })
                    }
                }
            }
            val got = digest.digest().joinToString("") { "%02x".format(it) }
            if (!got.equals(update.sha256, ignoreCase = true)) throw java.io.IOException("the installer isn't the file GitHub lists (SHA-256 $got)")
            file.delete()
            if (!part.renameTo(file)) throw java.io.IOException("couldn't keep the installer")
            return file
        } finally {
            part.delete()
        }
    }

    companion object {
        const val REPO = "Yigder/Prism"
        const val CHECK_EVERY_MS = 24 * 3_600_000L
        /** Far over Prism's (about 90 MB): a file this size isn't Prism's installer. */
        const val MAX_INSTALLER_BYTES = 600L * 1024 * 1024

        fun dueToCheck(now: Long, checkedAt: Long): Boolean = now - checkedAt !in 0 until CHECK_EVERY_MS

        /**
         * The release in GitHub's answer: its version, page, and the Windows installer (an .msi) with GitHub's SHA-256
         * of it. Null for an answer without a version. A pre-release or draft is never offered.
         */
        fun parse(body: String): DesktopUpdate? = runCatching {
            val json = InnerTube.json.parseToJsonElement(body)
            val o = json as? kotlinx.serialization.json.JsonObject ?: return null
            if (o["prerelease"]?.toString() == "true" || o["draft"]?.toString() == "true") return null
            val version = json.str("tag_name")?.removePrefix("v")?.trim()?.takeIf { it.isNotEmpty() && it.first().isDigit() } ?: return null
            val page = json.str("html_url")?.takeIf { it.startsWith("https://github.com/$REPO/") } ?: "https://github.com/$REPO/releases/latest"
            val msi = json.arr("assets")?.firstOrNull { it.str("name")?.endsWith(".msi", ignoreCase = true) == true }
            val url = msi?.str("browser_download_url")?.takeIf { it.startsWith("https://github.com/$REPO/releases/download/") }
            val sha = msi?.str("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.takeIf { it.length == 64 && it.all { c -> c.isLetterOrDigit() } }
            DesktopUpdate(version, page, url, sha)
        }.getOrNull()

        fun isNewer(candidate: String, current: String): Boolean {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
            val a = parts(candidate); val b = parts(current)
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }

        private fun sha256(f: File): String {
            val d = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { ins -> val b = ByteArray(64 * 1024); while (true) { val n = ins.read(b); if (n < 0) break; d.update(b, 0, n) } }
            return d.digest().joinToString("") { "%02x".format(it) }
        }
    }

    /** GitHub over OkHttp. */
    class GitHub(private val http: OkHttpClient) : Net {
        private val agent = "Prism-Desktop/${BuildInfo.VERSION}"

        override fun latest(etag: String?): Pair<String, String?>? {
            val req = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
                .header("Accept", "application/vnd.github+json").header("User-Agent", agent)
                .apply { etag?.let { header("If-None-Match", it) } }.build()
            http.newCall(req).execute().use { r ->
                if (r.code == 304) return null
                if (!r.isSuccessful) throw java.io.IOException("GitHub answered ${r.code}")
                return r.body.string() to r.header("ETag")
            }
        }

        override fun download(url: String): Pair<InputStream, Long?> {
            val r = http.newCall(Request.Builder().url(url).header("User-Agent", agent).build()).execute()
            if (!r.isSuccessful) { r.close(); throw java.io.IOException("GitHub answered ${r.code}") }
            return r.body.byteStream() to r.body.contentLength().takeIf { it >= 0 }
        }
    }
}
