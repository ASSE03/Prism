package com.prism.music.sync.control

import com.prism.music.core.KeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The phone's sync pairings, kept beside its Prism Connect pairings in the "connect_handoff" prefs (seen here through
 * [KeyValueStore]): the pairing's key is `k:<id>`, its name `n:<id>`, and the sync mark `y:<id>` = "1". Plain Kotlin so
 * the desktop's tests can run the phone's side too. [forgetPairing] is Handoff.forget (it removes `k:`, `n:` and `y:`
 * and then calls [refresh]); Handoff calls [refresh] after every pairing saved too.
 */
class PhoneSyncPairings(
    private val store: KeyValueStore,
    private val forgetPairing: (String) -> Unit = { id -> store.remove("k:$id"); store.remove("n:$id"); store.remove(markKey(id)) },
    /** This phone's YouTube account now ([SyncAccount.key]), or null when signed out. */
    private val account: () -> String? = { null },
) : SyncPairings {
    private val _peers = MutableStateFlow(read())
    override val peers: StateFlow<List<SyncPeer>> = _peers.asStateFlow()

    override fun mark(peer: SyncPeer) {
        if (store.getString("k:${peer.id}") == null) return
        store.putString(markKey(peer.id), "1")
        // The account the marks were made under: a sign-in to another one drops them ([accountChanged]).
        account()?.let { store.putString(ACCOUNT, SyncAccount.stored(it)) }
        refresh()
    }

    /**
     * The phone's sign-in changed to [now]: a sign-in to another account than the marks were made under drops every
     * sync mark (the computers have to scan again). Signing out ([now] null) keeps them: Prism's own data isn't the
     * account's. True when marks were dropped.
     */
    fun accountChanged(now: String?): Boolean {
        now ?: return false
        val was = store.getString(ACCOUNT) ?: run { if (read().isNotEmpty()) store.putString(ACCOUNT, SyncAccount.stored(now)); return false }
        if (was == SyncAccount.stored(now)) return false
        store.all().keys.filter { it.startsWith(MARK) }.forEach(store::remove)
        store.remove(ACCOUNT)
        refresh()
        return true
    }

    override fun forget(id: String) {
        forgetPairing(id)
        store.remove(markKey(id))
        refresh()
    }

    override fun keyFor(id: String): String? = if (isSync(id)) store.getString("k:$id") else null

    fun isSync(id: String): Boolean = store.getString(markKey(id)) == "1" && store.getString("k:$id") != null

    /** Reads the marks again (after a pairing was saved or forgotten elsewhere). */
    fun refresh() { _peers.value = read() }

    private fun read(): List<SyncPeer> {
        val all = store.all()
        return all.keys.filter { it.startsWith(MARK) && all[it] == "1" }.map { it.removePrefix(MARK) }
            .filter { all["k:$it"] != null }
            .map { SyncPeer(it, all["n:$it"] ?: it) }
            .sortedBy { it.name.lowercase() }
    }

    companion object {
        private const val MARK = "y:"
        /** The account (hashed) the marks were made under. */
        const val ACCOUNT = "sync_account"
        fun markKey(id: String) = MARK + id

        /** Kept in the same prefs: the playlists offer (D2) has been asked once on this phone. */
        const val OFFER_ASKED = "sync_offer_asked"

        /**
         * After a pairing from a QR link: a sync pairing when the other side is a computer and the link asked for sync
         * (Settings → Sync's QR, `y=1`). The sign-in page's QR (`s=1`) becomes one only once the sign-in is taken
         * ([afterSignIn]).
         */
        fun afterLinkPair(computer: Boolean, syncAsked: Boolean): Boolean = computer && syncAsked

        /**
         * After the phone's sign-in was taken: a computer whose QR asked for sync (`y=1` beside `s=1`) is a sync
         * pairing from then on; a TV never, nor a computer whose link didn't ask (a Prism for Windows from before sync).
         */
        fun afterSignIn(computer: Boolean, syncAsked: Boolean): Boolean = computer && syncAsked

        /**
         * After a pairing from Settings → Sync's QR (`y=1` alone, the computer signed in already): refused when both
         * sides are signed in to different YouTube accounts ([sameAccount] false); null (either side signed out, or a
         * side that doesn't say) is fine, since Prism's own data isn't the account's.
         */
        fun accountsAllow(sameAccount: Boolean?): Boolean = sameAccount != false

        /** The playlists offer's "asked once" flag in [store]. */
        fun offerOnce(store: KeyValueStore): OnceFlag = OnceFlag {
            synchronized(store) {
                if (store.getString(OFFER_ASKED) == "1") false else { store.putString(OFFER_ASKED, "1"); true }
            }
        }
    }
}

/** What a listener types on the phone when the camera can't read the computer's QR (Settings → Sync on both). */
object SyncTyping {
    /** Prism Connect's port (Handoff.PORT); a computer shows ":port" only when it listens on another. */
    const val DEFAULT_PORT = 47321

    /** "192.168.1.5" or "192.168.1.5:47322" → host and port; null when it isn't an address. */
    fun hostAndPort(typed: String): Pair<String, Int>? {
        val t = typed.trim()
        if (t.isEmpty() || t.length > 60 || t.any { it.isWhitespace() || it == '/' || it == '@' }) return null
        val colon = t.lastIndexOf(':')
        // One colon: host and port. More (IPv6): the whole is the host.
        if (colon > 0 && t.indexOf(':') == colon) {
            val port = t.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
            return t.substring(0, colon) to port
        }
        return t to DEFAULT_PORT
    }
}

/**
 * Which YouTube account a device is signed in to, as sync compares them (plan-sync.md, the owner's decision on
 * accounts, 15 Dec): never sent as it is. On the link each side sends [proof], a hash of its account's key salted with
 * its own fresh nonce, so the other can tell "same account or not" ([same]) and nothing more, and no two connections
 * look alike.
 */
object SyncAccount {
    /** The account's key: its data sync id's account part, else its email (lower-case); null when signed out. */
    fun key(dataSyncId: String?, email: String?): String? =
        dataSyncId?.substringBefore("||")?.trim()?.takeIf { it.isNotEmpty() }
            ?: email?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    /** What a hello or challenge carries for [key] with the sender's own [nonce]: "" when signed out. */
    fun proof(key: String?, nonce: String): String = if (key == null) "" else sha256("prism-sync-account|$key|$nonce")

    /** Whether the other side ([theirProof], made with [theirNonce]) is on [myKey]'s account; null when either says none. */
    fun same(theirProof: String, theirNonce: String, myKey: String?): Boolean? =
        if (theirProof.isEmpty() || myKey == null) null else proof(myKey, theirNonce) == theirProof

    /** How a device keeps the account its marks were made under (a hash, not the account itself). */
    fun stored(key: String): String = sha256("prism-sync-marks|$key")

    private fun sha256(s: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
