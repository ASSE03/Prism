package com.prism.music.sync.control

import com.prism.music.core.KeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The phone's sync pairings, kept beside its Prism Connect pairings in the "connect_handoff" prefs (seen here through
 * [KeyValueStore]): the pairing's key is `k:<id>`, its name `n:<id>`, the sync mark `y:<id>` = "1", and `ys:<id>`
 * when the pair is suspended (another YouTube account, [SyncAccountCheck]). Plain Kotlin so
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
    private val _suspended = MutableStateFlow(readSuspended())
    override val suspended: StateFlow<Set<String>> = _suspended.asStateFlow()

    override fun mark(peer: SyncPeer) {
        if (store.getString("k:${peer.id}") == null) return
        store.putString(markKey(peer.id), "1")
        store.remove(SUSPENDED + peer.id)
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
        store.all().keys.filter { it.startsWith(MARK) || it.startsWith(SUSPENDED) }.forEach(store::remove)
        store.remove(ACCOUNT)
        refresh()
        return true
    }

    override fun forget(id: String) {
        forgetPairing(id)
        store.remove(markKey(id))
        store.remove(SUSPENDED + id)
        refresh()
    }

    override fun suspend(id: String) {
        if (!isSync(id)) return
        store.putString(SUSPENDED + id, "1")
        refresh()
    }

    override fun keyFor(id: String): String? = if (isSync(id) && store.getString(SUSPENDED + id) == null) store.getString("k:$id") else null

    fun isSync(id: String): Boolean = store.getString(markKey(id)) == "1" && store.getString("k:$id") != null

    /** Reads the marks again (after a pairing was saved or forgotten elsewhere). */
    fun refresh() { _peers.value = read(); _suspended.value = readSuspended() }

    private fun readSuspended(): Set<String> =
        store.all().keys.filter { it.startsWith(SUSPENDED) }.map { it.removePrefix(SUSPENDED) }.filter(::isSync).toSet()

    private fun read(): List<SyncPeer> {
        val all = store.all()
        return all.keys.filter { it.startsWith(MARK) && all[it] == "1" }.map { it.removePrefix(MARK) }
            .filter { all["k:$it"] != null }
            .map { SyncPeer(it, all["n:$it"] ?: it) }
            .sortedBy { it.name.lowercase() }
    }

    companion object {
        private const val MARK = "y:"
        /** A sync pairing suspended: synced with another YouTube account ([SyncAccountCheck]); a new sync pairing lifts it. */
        private const val SUSPENDED = "ys:"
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
         * sides are signed in to different YouTube accounts ([SyncAccountCheck.Verdict.OTHER]); PENDING (either side signed
         * out, or its data sync id not known yet) is fine, since Prism's own data isn't the account's.
         */
        fun accountsAllow(verdict: SyncAccountCheck.Verdict): Boolean = verdict != SyncAccountCheck.Verdict.OTHER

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
 * Which YouTube account a device is signed in to, as sync compares them (plan-sync.md, the owner's decisions of 15 Dec):
 * only the data sync id, never the email (which can change, and which one side may not know). Never sent as it is:
 * a device keeps [stored] (a hash) and proves it on a link with [SyncAccountCheck].
 */
object SyncAccount {
    /**
     * The account's key: the data sync id (its parts without the empty ones, so "abc||" and "abc" are one account);
     * null when signed out or not known yet (the check is then "pending": nothing is suspended or dropped).
     */
    fun key(dataSyncId: String?): String? =
        dataSyncId?.split("||")?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }?.joinToString("||")

    /** How a device keeps the account its marks were made under (a hash, not the account itself). */
    fun stored(key: String): String = hex(java.security.MessageDigest.getInstance("SHA-256").digest("prism-sync-marks|$key".toByteArray()))

    internal fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
}

/**
 * Sync's account check (plan-sync.md, decisions of 15 Dec), made inside a sealed Prism Connect session: at the pairing
 * (HMsg.SyncMark) and again at the start of EVERY sync session, so a sign-in to another account on either side, seen
 * or not by the other, is caught the next time they talk.
 *
 * Each side sends [prove] for its own account and checks the other's with [verify]. The proof is an HMAC keyed by the
 * session's key, so it says nothing to anyone outside the session, can't be replayed into another session, and can't
 * be blanked by anyone in between (the channel is sealed). [caller] keeps the two directions apart, so a side can't
 * hand back the other's own proof.
 *
 * - [Verdict.SAME]: both signed in to one account.
 * - [Verdict.OTHER]: both signed in, to different accounts: the pair is suspended on both sides ([settle]).
 * - [Verdict.PENDING]: either side signed out or its data sync id not known yet: allowed (Prism's own data isn't the
 *   account's), nothing suspended.
 */
object SyncAccountCheck {
    enum class Verdict { SAME, OTHER, PENDING }

    /** What this side sends for [accountKey] ([SyncAccount.key]); "" when it has none. [sessionKey]: a key both sides of this session hold. */
    fun prove(sessionKey: ByteArray, accountKey: String?, caller: Boolean): String =
        if (accountKey == null) "" else SyncAccount.hex(mac(sessionKey, "${if (caller) "c" else "s"}|$accountKey"))

    /** Checks [theirProof] (sent by the caller when [theyAreCaller]) against this side's [myAccountKey], in constant time. */
    fun verify(sessionKey: ByteArray, myAccountKey: String?, theirProof: String, theyAreCaller: Boolean): Verdict {
        if (theirProof.isEmpty() || myAccountKey == null) return Verdict.PENDING
        val want = prove(sessionKey, myAccountKey, theyAreCaller).toByteArray()
        return if (java.security.MessageDigest.isEqual(want, theirProof.toByteArray())) Verdict.SAME else Verdict.OTHER
    }

    /**
     * What a sync session does with the [verdict] for [peer]: OTHER suspends the pair here (the other side sees the same
     * verdict and suspends its own) and the session stops (false); otherwise it goes on (true).
     */
    fun settle(verdict: Verdict, peer: SyncPeer, pairings: SyncPairings): Boolean {
        if (verdict != Verdict.OTHER) return true
        pairings.suspend(peer.id)
        return false
    }

    private fun mac(sessionKey: ByteArray, text: String): ByteArray {
        // A key of its own for this use, from the session's key.
        val k = hmac(sessionKey, "prism-sync-account-check".toByteArray())
        return hmac(k, text.toByteArray())
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
}
