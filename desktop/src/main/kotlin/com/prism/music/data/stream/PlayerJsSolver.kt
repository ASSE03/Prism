package com.prism.music.data.stream

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Desktop version of Prism's PlayerJsSolver: the same yt-dlp EJS solver (assets/ejs) and the same glue, run on a JVM
 * JavaScript engine instead of Android's WebView sandbox. [engine] picks Rhino (MPL-2.0, already in NewPipe) or GraalJS
 * (UPL-1.0), both GPL-3.0-compatible. Same public API as the Android class, so StreamResolver compiles unchanged.
 */
class PlayerJsSolver(private val context: Context, private val http: OkHttpClient) {
    private class Player(val id: String, val code: String, val sts: Int, val variant: Int = 0)

    private val lock = Any()
    private val players = LinkedHashMap<String, Player>()
    private var latestId: String? = null
    private var checkedAt = 0L
    private var js: JsEngine? = null
    private var loadedId: String? = null

    /** Spike timing, ms: loading EJS, preparing the last player, the last solve. */
    var lastLoadEjsMs = 0L; var lastPrepareMs = 0L; var lastSolveMs = 0L

    fun currentPlayer(): Pair<String, Int> = synchronized(lock) { latest().let { it.id to it.sts } }

    fun solve(playerId: String, sig: String?, n: String?): Pair<String?, String?> = synchronized(lock) {
        val engine = engineFor(playerId)
        val args = buildJsonArray { add(sig); add(n) }.toString()
        val t0 = System.nanoTime()
        val out = Json.parseToJsonElement(engine.eval("prismSolve.apply(null, $args)")) as JsonObject
        lastSolveMs = (System.nanoTime() - t0) / 1_000_000
        out["error"]?.jsonPrimitive?.contentOrNull?.let { throw IOException("Player JS: $it") }
        out["sig"]?.jsonPrimitive?.contentOrNull to out["n"]?.jsonPrimitive?.contentOrNull
    }

    private fun latest(): Player {
        val now = System.currentTimeMillis()
        val known = latestId?.let { players[it] }
        if (known != null && now - checkedAt < RECHECK_MS) return known
        val id = try {
            PLAYER_ID.find(get("https://www.youtube.com/iframe_api"))?.groupValues?.get(1) ?: throw IOException("No player id in iframe_api")
        } catch (e: IOException) {
            return known ?: throw e
        }
        checkedAt = now
        latestId = id
        return player(id)
    }

    private fun player(id: String, from: Int = 0): Player {
        players[id]?.let { if (it.variant >= from) return it }
        var last: IOException? = null
        for (v in from until VARIANTS.size) {
            val p = try {
                val code = get(playerUrl(id, VARIANTS[v]))
                val sts = STS.find(code)?.groupValues?.get(1)?.toInt() ?: throw IOException("No signature timestamp in player $id")
                Player(id, code, sts, v)
            } catch (e: IOException) { last = e; continue }
            players[id] = p
            while (players.size > 2) players.remove(players.keys.first { it != id })
            return p
        }
        throw last ?: IOException("No player $id")
    }

    private fun get(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", DESKTOP_UA).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} for $url")
            return r.body.string()
        }
    }

    private fun engineFor(playerId: String): JsEngine {
        js?.let { if (loadedId == playerId) return it }
        var p = player(playerId)
        while (true) {
            val e = js ?: newEngine()
            val t0 = System.nanoTime()
            val result = e.eval("prismLoad(${JsonPrimitive(p.code)})")
            lastPrepareMs = (System.nanoTime() - t0) / 1_000_000
            if (result == "ok") { loadedId = playerId; return e }
            if (p.variant + 1 >= VARIANTS.size) throw IOException("Player JS $playerId: $result")
            System.err.println("PlayerJsSolver: player $playerId (${VARIANTS[p.variant]}) didn't load: ${result.take(200)}")
            p = player(playerId, p.variant + 1)
        }
    }

    private fun newEngine(): JsEngine {
        val e = JsEngine.create(System.getProperty("prism.js", "rhino"))
        js = e
        loadedId = null
        fun res(n: String) = PlayerJsSolver::class.java.getResourceAsStream("/ejs/$n")!!.readBytes().decodeToString()
        val t0 = System.nanoTime()
        e.eval("$LOCALE_GUARD\n${res("yt.solver.lib.min.js")}\nvar meriyah = lib.meriyah, astring = lib.astring;\n${res("yt.solver.core.min.js")}\n$GLUE")
        lastLoadEjsMs = (System.nanoTime() - t0) / 1_000_000
        return e
    }

    fun close() = synchronized(lock) { js?.close(); js = null; loadedId = null }

    companion object {
        private val PLAYER_ID = Regex("""player\\?/([0-9a-fA-F]{8})\\?/""")
        private val STS = Regex("""(?:signatureTimestamp|sts)\s*:\s*(\d{5})""")
        internal val VARIANTS = listOf("tv-player-ias.vflset/tv-player-ias.js", "player_ias.vflset/en_US/base.js")
        internal fun playerUrl(id: String, variant: String) = "https://www.youtube.com/s/player/$id/$variant"
        private const val RECHECK_MS = 60 * 60_000L

        // Copied from the Android class (spike); a shared :core would keep one copy.
        internal val LOCALE_GUARD = """
            (function () {
              function guard(proto, name, plain) {
                var real = proto && proto[name];
                if (typeof real !== "function") return;
                proto[name] = function () {
                  try { return real.apply(this, arguments); } catch (e) { return plain.apply(this, arguments); }
                };
              }
              guard(Number.prototype, "toLocaleString", function () { return String(Number(this)); });
              guard(Array.prototype, "toLocaleString", function () { return this.join(","); });
              guard(String.prototype, "localeCompare", function (other) {
                var a = String(this), b = String(other);
                return a < b ? -1 : a > b ? 1 : 0;
              });
            })();
        """.trimIndent()

        private val GLUE = """
            var prismSolvers = null;
            function prismLoad(code) {
              try {
                var out = jsc({ type: "player", player: code, requests: [], output_preprocessed: true });
                if (out.type !== "result") return String(out.error).slice(0, 2000);
                var r = { n: null, sig: null };
                Function("_result", out.preprocessed_player)(r);
                if (!r.sig) return "no signature function found";
                prismSolvers = r;
                return "ok";
              } catch (e) {
                return String((e && e.stack) || e).slice(0, 2000);
              }
            }
            function prismSolve(sig, n) {
              try {
                return JSON.stringify({
                  sig: sig == null ? null : prismSolvers.sig(sig),
                  n: n == null || !prismSolvers.n ? n : prismSolvers.n(n),
                });
              } catch (e) {
                return JSON.stringify({ error: String(e).slice(0, 2000) });
              }
            }
            "ready";
        """.trimIndent()
    }
}

/** One JavaScript engine, used from a single thread of its own (Rhino's contexts are bound to a thread). */
abstract class JsEngine {
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(null, r, "prism-js", 64L * 1024 * 1024).apply { isDaemon = true } }
    protected abstract fun evalOnThread(script: String): String
    protected open fun closeOnThread() {}
    fun eval(script: String, timeoutS: Long = 120): String = try {
        thread.submit<String> { evalOnThread(script) }.get(timeoutS, TimeUnit.SECONDS)
    } catch (e: java.util.concurrent.ExecutionException) {
        throw IOException("Player JS failed: ${e.cause}", e.cause)
    }
    fun close() { runCatching { thread.submit { closeOnThread() }.get(10, TimeUnit.SECONDS) }; thread.shutdownNow() }

    companion object {
        fun create(kind: String): JsEngine = when (kind) {
            "rhino" -> RhinoEngine()
            "graal" -> GraalEngine()
            "v8" -> JavetEngine()
            else -> throw IllegalArgumentException("Unknown JS engine $kind")
        }
    }
}

class RhinoEngine : JsEngine() {
    private var cx: org.mozilla.javascript.Context? = null
    private var scope: org.mozilla.javascript.Scriptable? = null
    override fun evalOnThread(script: String): String {
        val c = cx ?: org.mozilla.javascript.Context.enter().also {
            it.languageVersion = System.getProperty("prism.rhinoVersion")?.toInt() ?: org.mozilla.javascript.Context.VERSION_ECMASCRIPT
            it.setInterpretedMode(true)
            cx = it
            scope = it.initStandardObjects()
        }
        val r = c.evaluateString(scope, script, "prism", 1, null)
        return org.mozilla.javascript.Context.toString(r)
    }
    override fun closeOnThread() { if (cx != null) org.mozilla.javascript.Context.exit(); cx = null }
}

/** GraalJS (UPL-1.0), the polyglot JavaScript engine; on a stock JDK it runs interpreted unless the optimizing runtime is present. */
class GraalEngine : JsEngine() {
    private var ctx: org.graalvm.polyglot.Context? = null
    override fun evalOnThread(script: String): String {
        val c = ctx ?: org.graalvm.polyglot.Context.newBuilder("js")
            .option("engine.WarnInterpreterOnly", "false")
            .build().also { ctx = it }
        return c.eval("js", script).asString()
    }
    override fun closeOnThread() { ctx?.close(); ctx = null }
}

/** V8 through Javet (Apache-2.0; V8 is BSD-3): the engine Android's WebView sandbox runs, as a native library per OS. */
class JavetEngine : JsEngine() {
    private var rt: com.caoccao.javet.interop.V8Runtime? = null
    override fun evalOnThread(script: String): String {
        val r = rt ?: com.caoccao.javet.interop.V8Host.getV8Instance().createV8Runtime<com.caoccao.javet.interop.V8Runtime>().also { rt = it }
        return r.getExecutor(script).executeString()
    }
    override fun closeOnThread() { rt?.close(); rt = null }
}
