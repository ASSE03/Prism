package desktop.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/*
 * The embedded browser for web sign-ins (milestone 7, F4). What was tried, 13 Dec 2026, on Windows 11 with Edge and
 * the WebView2 runtime 158:
 * - Windows' WebView2 runtime: its documented entry point (CreateCoreWebView2EnvironmentWithOptions) lives only in
 *   WebView2Loader.dll, which comes with Microsoft's SDK (its own license) and not with Windows; the runtime itself
 *   exports only the undocumented CreateWebViewEnvironmentWithOptionsInternal. Driving it from the JVM would mean
 *   mapping about 25 COM interfaces by hand over JNA, with a message pump of its own. Not taken.
 * - Windows' own Edge (on every Windows 11, the same Chromium engine as WebView2), started with a profile folder of
 *   Prism's own and spoken to over the Chrome DevTools Protocol: every cookie can be read and set (the session's are
 *   HttpOnly, which a page script couldn't see), and every request can be held, answered or refused before it leaves
 *   (the Fetch domain), which is what the phone's WebView gives the Spotify sign-in. Headless, it answered on its
 *   DevTools port 2.2 s after starting on this PC; no download, no new library (OkHttp's WebSocket, kotlinx JSON).
 *   Taken. Google Chrome is used the same way where Edge was removed (allowed in the EEA).
 * - KCEF/JCEF (about 100 MB on first use): not needed while Edge or Chrome is there; not built.
 */

/** A browser Prism can start for a web sign-in, or for a page it never shows. */
interface WebBrowser {
    /** True when a browser is on this computer. */
    val available: Boolean

    /**
     * Starts one with an empty profile of its own ([visible]: a small window of its own; else headless, never shown),
     * on `about:blank`. Null when there is no browser, or it didn't answer.
     */
    suspend fun open(visible: Boolean): BrowserWindow?
}

/** A browser Prism started. [close] ends it and deletes its profile, cookies and all. */
interface BrowserWindow : AutoCloseable {
    val cdp: Cdp

    /** False once the browser has gone (the listener closed its window). */
    val alive: Boolean

    /** The browser's own user agent ("HeadlessChrome" put back as "Chrome", so a page sees an ordinary browser). */
    suspend fun userAgent(): String = cdp.call("Browser.getVersion")["userAgent"].str().orEmpty().replace("HeadlessChrome", "Chrome")

    /** Attaches to the first page (made if there is none); its session id, for page commands. */
    suspend fun page(): String {
        val targets = (cdp.call("Target.getTargets")["targetInfos"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val id = targets.firstOrNull { it["type"].str() == "page" }?.get("targetId").str()
            ?: cdp.call("Target.createTarget", obj("url" to "about:blank"))["targetId"].str()
            ?: throw java.io.IOException("no page")
        return cdp.call("Target.attachToTarget", obj("targetId" to id, "flatten" to true))["sessionId"].str() ?: throw java.io.IOException("no page")
    }
}

internal fun kotlinx.serialization.json.JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * Edge (or Chrome) started by Prism with a profile folder under [profilesDir] that is deleted when it closes; stale
 * ones (a crash) are deleted at the next start. The profile shares nothing with the listener's own browser: no
 * cookies, no history, no sign-ins. Sound is muted, sync, extensions and background updates are off.
 */
class EdgeBrowser(
    private val profilesDir: File,
    private val find: () -> File? = ::installedBrowser,
    private val startMs: Long = 20_000,
) : WebBrowser {
    override val available: Boolean get() = find() != null

    /** Deletes the profiles left from an earlier run (none is in use: every window is closed with its run). */
    fun clean() { profilesDir.listFiles()?.forEach { it.deleteRecursively() } }

    override suspend fun open(visible: Boolean): BrowserWindow? = withContext(Dispatchers.IO) {
        val exe = find() ?: return@withContext null
        val dir = File(profilesDir, "p" + UUID.randomUUID().toString().take(8)).apply { mkdirs() }
        val p = runCatching { ProcessBuilder(arguments(exe, dir, visible)).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start() }
            .getOrElse { dir.deleteRecursively(); return@withContext null }
        val port = withTimeoutOrNull(startMs) {
            val f = File(dir, "DevToolsActivePort")
            while (p.isAlive) {
                val lines = runCatching { f.readLines() }.getOrNull()
                if (lines != null && lines.size >= 2 && lines[0].toIntOrNull() != null) return@withTimeoutOrNull lines[0].trim() to lines[1].trim()
                delay(50)
            }
            null
        }
        if (port == null) { end(p, dir); return@withContext null }
        val cdp = runCatching { WebSocketCdp.connect("ws://127.0.0.1:${port.first}${port.second}") }.getOrElse { end(p, dir); return@withContext null }
        EdgeWindow(p, dir, cdp)
    }

    private class EdgeWindow(private val process: Process, private val dir: File, override val cdp: Cdp) : BrowserWindow {
        override val alive: Boolean get() = process.isAlive
        override fun close() {
            runCatching { kotlinx.coroutines.runBlocking { withTimeoutOrNull(2_000) { cdp.call("Browser.close") } } }
            cdp.close()
            end(process, dir)
        }
    }

    companion object {
        fun arguments(exe: File, profile: File, visible: Boolean): List<String> = listOf(
            exe.path,
            "--user-data-dir=${profile.path}",
            "--remote-debugging-port=0",
            "--no-first-run", "--no-default-browser-check", "--disable-sync", "--disable-extensions",
            "--disable-background-networking", "--disable-component-update", "--mute-audio",
        ) + if (visible) listOf("--app=about:blank", "--window-size=500,780") else listOf("--headless=new", "about:blank")

        /** Ends the browser (its child processes too) and deletes its profile once nothing holds its files. */
        private fun end(p: Process, dir: File) {
            // Its children are named while it still runs: once it has gone they are no one's.
            val kids = runCatching { p.descendants().toList() }.getOrDefault(emptyList())
            if (!p.waitFor(2, TimeUnit.SECONDS)) {
                kids.forEach { it.destroyForcibly() }
                p.destroyForcibly()
                p.waitFor(3, TimeUnit.SECONDS)
            }
            kids.filter { it.isAlive }.forEach { it.destroyForcibly() }
            repeat(20) { if (!dir.exists() || dir.deleteRecursively()) return; Thread.sleep(100) }
        }

        /** Edge where Windows put it, else Chrome; null when neither is on this computer. */
        fun installedBrowser(): File? {
            val roots = listOfNotNull(System.getenv("ProgramFiles(x86)"), System.getenv("ProgramFiles"), System.getenv("LOCALAPPDATA"))
            val paths = roots.map { "$it\\Microsoft\\Edge\\Application\\msedge.exe" } + roots.map { "$it\\Google\\Chrome\\Application\\chrome.exe" }
            return paths.map(::File).firstOrNull { it.isFile }
        }
    }
}
