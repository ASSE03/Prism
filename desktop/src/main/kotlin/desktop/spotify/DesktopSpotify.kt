package desktop.spotify

import com.prism.music.R
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.imports.MatchResult
import com.prism.music.data.imports.TrackMatcher
import com.prism.music.data.imports.TrackToMatch
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.spotify.ApiLibrary
import com.prism.music.data.spotify.Pkce
import com.prism.music.data.spotify.SpotifyApi
import com.prism.music.data.spotify.SpotifyError
import com.prism.music.data.spotify.SpotifyFeature
import com.prism.music.data.spotify.SpotifyGuard
import com.prism.music.data.spotify.SpotifyOAuth
import com.prism.music.data.spotify.SpotifyPlaylists
import com.prism.music.data.spotify.SpotifyStore
import com.prism.music.data.spotify.TokenBox
import com.prism.music.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

/**
 * Spotify on the desktop (milestone 4, B6): the phone's connection through the listener's own developer app (Spotify's
 * official Web API, Authorization Code with PKCE), with the phone's own client, store, guard and playlists' mirror
 * (shared as they are). What differs:
 * - The sign-in comes back to the same loopback address the phone registers (`http://127.0.0.1:43827/callback`), so one
 *   developer app serves both; [SignInListener] listens there only while a sign-in waits, and its page tells the listener
 *   to close the tab (a computer doesn't open the phone's `prism://`).
 * - The tokens are in [store]'s auth prefs, a file sealed for this Windows user (desktop.services.SealedPrefs, DPAPI),
 *   so the box itself is plain ([PlainBox]); never in the settings file, a backup or a log.
 * - The mirrored playlists live on [SpotifyShelf] (the desktop has no Prism playlists yet) and show in Library.
 * - Only "Your playlists" (and Keep in step) are offered. Recent plays and Top songs need the desktop's Replay sources and
 *   mixes to take them; Liked Songs both ways needs likes kept in Prism only (the phone's default for imported likes),
 *   which the desktop doesn't have: they wait. The web-player sign-in (B7) waits for an embedded browser.
 * The playlists are read again on the phone's schedule ([runScheduled], every few hours from Prism's background jobs:
 * all of them once a day, songs matched since put in their places at every run), and when one is opened (Keep in step).
 */
class DesktopSpotify(
    val store: SpotifyStore,
    http: OkHttpClient,
    /** The mirror's files (`<data>\spotify`): playlists.json, followed.json and the shelf. */
    private val dir: File,
    /** The database now (null when there is none this run). */
    private val database: () -> PrismDatabase?,
    /** Bring your history's importer on that database: Spotify's songs are matched with every import's. */
    private val importer: HistoryImporter,
    /** YouTube Music's song search, for the matcher. */
    search: suspend (String) -> List<Song>,
    private val scope: CoroutineScope,
    /** Opens a page in the listener's browser; false when it couldn't. */
    private val openBrowser: (String) -> Boolean,
    /** Starts Bring your history's background matching (the songs a run lined up). */
    private val startMatching: () -> Unit = {},
    /** The loopback port the sign-in listens on (the one registered; 0 in tests: any free port). */
    private val port: Int = SpotifyOAuth.PORT,
    private val waitMs: Long = WAIT_MS,
    private val now: () -> Long = System::currentTimeMillis,
    /** Spaces Spotify's requests (a test passes a no-op). */
    apiPause: suspend (Long) -> Unit = { delay(it) },
    /** Spaces the matching of a playlist's first songs when it's opened (a test passes a no-op). */
    private val matchPause: suspend (Long) -> Unit = { delay(it) },
    /** Matching for a test: a song for each track (null: none), in place of YouTube Music's search. */
    matchForTest: (suspend (TrackToMatch) -> Song?)? = null,
) {
    val api = SpotifyApi(http, store, now, apiPause)
    val shelf = SpotifyShelf(File(dir, "shelf.json"))
    val guard = SpotifyGuard(store.prefs, SpotifyFeature.PLAYLISTS, now)

    private val matcher = TrackMatcher(search)
    private val match: suspend (TrackToMatch) -> MatchResult = matchForTest?.let { f ->
        { t: TrackToMatch ->
            f(t)?.let { MatchResult(com.prism.music.data.imports.MatchStatus.SURE, it, listOf(it)) }
                ?: MatchResult(com.prism.music.data.imports.MatchStatus.NONE, null, emptyList())
        }
    } ?: { t -> matcher.match(t) }

    /** The phone's mirror, on the database now (made again if the database was swapped by a restore). */
    private var mirrorOn: Pair<PrismDatabase, SpotifyPlaylists>? = null

    @Synchronized
    private fun playlists(): SpotifyPlaylists? {
        val db = database() ?: return null
        mirrorOn?.let { (d, p) -> if (d === db) return p }
        return SpotifyPlaylists(api, db, importer, dir, shelf, match, matchPause, ApiLibrary(api).let { own -> { own } }).also { mirrorOn = db to it }
    }

    // ---- The connection

    sealed interface Connection {
        data object None : Connection
        /** The browser is open on Spotify's page; Prism waits for its answer. */
        data object Waiting : Connection
        data class Connected(val name: String) : Connection
        /** Spotify took the access back: Reconnect. */
        data object Revoked : Connection
        /** The last try didn't work ([message] says why, in the listener's words). */
        data class Failed(val message: String) : Connection
    }

    private fun connectionNow(): Connection = when {
        store.revoked -> Connection.Revoked
        store.connected -> Connection.Connected(store.userName ?: store.userId.orEmpty())
        else -> Connection.None
    }

    private val _connection = MutableStateFlow(connectionNow())
    val connection: StateFlow<Connection> = _connection.asStateFlow()

    val connected: Boolean get() = store.connected

    private var waiting: Job? = null
    private var listener: SignInListener? = null

    /**
     * Opens Spotify's authorize page in the browser for [clientId] and waits (up to [waitMs]) on the loopback address for
     * its answer. False when the Client ID can't be one.
     */
    @Synchronized
    fun connect(clientId: String): Boolean {
        val id = clientId.trim()
        if (!SpotifyOAuth.validClientId(id)) return false
        store.clientId = id
        cancelConnect()
        val verifier = Pkce.verifier()
        val state = Pkce.state()
        val l = runCatching { SignInListener(tr(R.string.d_spot_browser_done), port) }.getOrElse {
            _connection.value = Connection.Failed(tr(R.string.spot_failed_receiver)); return true
        }
        listener = l
        val redirect = SpotifyOAuth.redirectUri(l.port)
        val url = SpotifyOAuth.authorizeUrl(id, redirect, state, Pkce.challenge(verifier))
        if (!openBrowser(url)) {
            l.close()
            if (listener === l) listener = null
            _connection.value = Connection.Failed(tr(R.string.d_spot_no_browser))
            return true
        }
        _connection.value = Connection.Waiting
        waiting = scope.launch(Dispatchers.IO) {
            try {
                val end = now() + waitMs
                while (true) {
                    val left = end - now()
                    val query = if (left > 0) l.await(left) else null
                    if (!isActive || synchronized(this@DesktopSpotify) { listener !== l }) return@launch
                    // Timed out (the tab was left): back to as it was.
                    if (query == null) { _connection.value = connectionNow(); return@launch }
                    when (val cb = SpotifyOAuth.parseCallback(query, state)) {
                        is SpotifyOAuth.Callback.WrongState, SpotifyOAuth.Callback.Invalid -> continue
                        is SpotifyOAuth.Callback.Refused -> {
                            log("sign-in refused: ${cb.error}")
                            _connection.value = Connection.Failed(
                                if (cb.error == "access_denied") tr(R.string.spot_failed_denied) else tr(R.string.spot_failed_refused, cb.error),
                            )
                            return@launch
                        }
                        is SpotifyOAuth.Callback.Code -> { finish(id, cb.code, redirect, verifier); return@launch }
                    }
                }
            } finally {
                l.close()
                synchronized(this@DesktopSpotify) { if (listener === l) listener = null }
            }
        }
        return true
    }

    private suspend fun finish(clientId: String, code: String, redirect: String, verifier: String) {
        try {
            val p = api.exchange(clientId, code, redirect, verifier)
            log("connected")
            _connection.value = Connection.Connected(p.name)
            if (options.value.playlists) scope.launch { run() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("sign-in didn't finish: ${e.javaClass.simpleName}")
            store.clearTokens()
            _connection.value = Connection.Failed(
                when (e) {
                    is SpotifyError.Forbidden -> tr(R.string.spot_failed_forbidden)
                    is SpotifyError.Revoked -> tr(R.string.spot_failed_client)
                    else -> tr(R.string.spot_failed_network)
                },
            )
        }
    }

    /** Stops waiting for Spotify's page (the listener closes at once). */
    @Synchronized
    fun cancelConnect() {
        waiting?.cancel(); waiting = null
        listener?.close(); listener = null
        if (_connection.value == Connection.Waiting) _connection.value = connectionNow()
    }

    /**
     * Forgets the connection: the tokens, what was read, the playlists in Library; the Client ID too when [clientIdToo].
     * Not cancellable once begun (a half-done disconnect would keep the playlists and their files).
     */
    suspend fun disconnect(clientIdToo: Boolean) = withContext(Dispatchers.IO + NonCancellable) {
        cancelConnect()
        // The tokens first, so a run going on now stops at its next request; then it is waited for.
        store.wipe(clientIdToo)
        running.withLock {
            playlists()?.let { runCatching { it.forget(keep = false) } }
            // Whatever the mirror didn't name (a shelf without a database this run) goes too.
            shelf.lists.value.forEach { shelf.delete(it.id) }
        }
        dir.listFiles()?.forEach { it.deleteRecursively() }
        guard.reset()
        _options.value = optionsNow()
        changed()
        _connection.value = Connection.None
        log("disconnected")
    }

    // ---- The switches (in the "spotify" prefs, as on the phone: on_playlists, keep_in_step)

    data class Options(val playlists: Boolean = false, val keepInStep: Boolean = true)

    private fun optionsNow() = Options(store.prefs.getBoolean("on_playlists", false), store.prefs.getBoolean("keep_in_step", true))
    private val _options = MutableStateFlow(optionsNow())
    val options: StateFlow<Options> = _options.asStateFlow()

    /** "Your playlists": on, they are read at once; off, they leave Library. */
    fun setPlaylists(on: Boolean): Job {
        store.prefs.edit().putBoolean("on_playlists", on).apply()
        _options.value = optionsNow()
        guard.reset()
        return scope.launch {
            if (on) run()
            else running.withLock {
                if (!_options.value.playlists) {
                    playlists()?.let { runCatching { it.forget(keep = false) } }
                    changed()
                }
            }
        }
    }

    fun setKeepInStep(on: Boolean) {
        store.prefs.edit().putBoolean("keep_in_step", on).apply()
        _options.value = optionsNow()
    }

    // ---- Running

    private val running = Mutex()

    private val _refreshing = MutableStateFlow(false)
    /** A read of the playlists is going on ("Refresh now" says so). */
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /** "Refresh now": the playlists read again at once, whatever the day's run did. */
    fun refreshNow(): Job = scope.launch { run() }

    /** The background job (every few hours): all the playlists once a day, songs matched since put in their places. */
    suspend fun runScheduled() = run(scheduled = true)

    /** Reads the playlists (or, [scheduled] within a day of the last read, only places songs matched since). */
    suspend fun run(scheduled: Boolean = false) = running.withLock {
        if (!store.connected || store.sessionOn || !_options.value.playlists) return@withLock
        if (!guard.mayRun()) return@withLock
        val p = playlists() ?: return@withLock
        _refreshing.value = true
        try {
            val t = now()
            if (!scheduled || t - p.mirror().listedAt >= DAILY_MS) p.refreshAll(store.userId.orEmpty(), t) else p.reapply()
            guard.succeeded()
            startMatching()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SpotifyError.Revoked) {
            log("playlists: access taken back")
            _connection.value = Connection.Revoked
        } catch (e: SpotifyError.NotConnected) {
            _connection.value = connectionNow()
        } catch (e: Exception) {
            guard.failed(e)
        } finally {
            _refreshing.value = false
            changed()
        }
    }

    /** Bring your history's matching found some songs: they go into their playlists now (nothing is asked of Spotify). */
    suspend fun placeMatched() {
        if (!store.connected || !_options.value.playlists) return
        running.withLock { playlists()?.let { runCatching { it.reapply() } }; changed() }
    }

    /** Places matched songs a moment after Bring your history's matching changes anything ([changes]: its counts). */
    @OptIn(FlowPreview::class)
    fun watchMatches(changes: Flow<*>): Job = scope.launch { changes.drop(1).debounce(PLACE_AFTER_MS).collect { placeMatched() } }

    /** A Spotify playlist's page opened ([id], its shelf id): Keep in step reads it again if Spotify says it changed. */
    fun opened(id: String): Job? {
        if (!store.connected || !_options.value.playlists || !SpotifyShelf.isShelf(id) || !guard.mayRun()) return null
        return scope.launch {
            running.withLock {
                val p = playlists() ?: return@withLock
                try {
                    p.refreshOne(id, readAgain = _options.value.keepInStep)
                    guard.succeeded()
                } catch (e: CancellationException) { throw e } catch (e: SpotifyError.Revoked) {
                    _connection.value = Connection.Revoked
                } catch (e: Exception) { guard.failed(e) } finally { changed() }
            }
        }
    }

    // ---- What Library shows

    /** Playlists listed in Library, made from the shelf and the mirror (its Spotify picture, owner and filling). */
    data class Shown(val item: PlaylistItem, val songs: Int)

    private val _shown = MutableStateFlow<List<Shown>>(emptyList())

    /** The Spotify playlists Library lists while "Your playlists" is on and connected, in Spotify's order. */
    val shown: StateFlow<List<Shown>> = _shown.asStateFlow()

    /** How many playlists the listener follows that Spotify doesn't let a developer app read (the page says so). */
    val notYours: Int get() = playlists()?.mirror()?.notYours ?: 0

    /** Brings [shown] up to date with the shelf and the mirror. */
    fun changed() {
        val on = store.connected && _options.value.playlists
        val p = if (on) playlists() else null
        if (p == null) { _shown.value = emptyList(); return }
        val filling = p.filling.value
        val byId = shelf.lists.value.associateBy { it.id }
        _shown.value = p.mirror().lists.mapNotNull { m ->
            val id = m.prismId?.takeIf { !m.removed } ?: return@mapNotNull null
            val list = byId[id] ?: return@mapNotNull null
            val fill = filling[id]
            val subtitle = if (fill != null) tr(R.string.spot_playlist_syncing, fill.done, fill.total)
            else tr(R.string.spot_playlist_subtitle, m.playlist.ownerName.ifBlank { m.playlist.ownerId })
            Shown(PlaylistItem(id, list.title, subtitle, m.playlist.image ?: list.songs.firstOrNull()?.thumbnail), list.songs.size)
        }
    }

    /** A shelf playlist as its page shows it, or null when there is none of that id. */
    fun page(id: String): CollectionPage? {
        val list = shelf.get(id) ?: return null
        val shown = _shown.value.firstOrNull { it.item.id == id }?.item
        return CollectionPage(
            id = id, kind = CollectionKind.PLAYLIST, title = list.title, subtitle = shown?.subtitle ?: tr(R.string.spotify),
            description = list.description.takeIf { it.isNotBlank() }, thumbnail = shown?.thumbnail, songs = list.songs,
        )
    }

    private fun log(s: String) = System.err.println("spotify: $s")

    init { changed() }

    /** The tokens as they are: the file holding them is sealed whole for this Windows user (desktop.services.SealedPrefs). */
    object PlainBox : TokenBox {
        override fun seal(plain: String) = plain
        override fun open(sealed: String) = sealed
    }

    companion object {
        private const val WAIT_MS = 10 * 60_000L
        /** A little under a day, so a job that runs every few hours reads them once a day (the phone's DAILY_MS). */
        const val DAILY_MS = 20 * 3_600_000L
        /** How often the background job comes (the phone's SpotifyWorker: every 3 hours). */
        const val JOB_EVERY_MS = 3 * 3_600_000L
        const val JOB_NAME = "spotify_sync"
        private const val PLACE_AFTER_MS = 3_000L
    }
}
