package desktop.signin

import com.prism.music.connect.Handoff
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** The YouTube Music account this computer is signed in to: what the UI shows (never the cookie). */
data class Account(val name: String, val email: String, val avatar: String)

/**
 * The phone's sign-in keys (the backup's "Accounts" part, [Handoff.SIGN_IN_KEYS]), as plain values. [authUser] is the
 * Google account's place in the session (0 = the first). The cookie is never logged: [toString] leaves it out.
 */
@Serializable
data class SignIn(
    val cookie: String,
    val visitorData: String = "",
    val dataSyncId: String = "",
    val authUser: Int = 0,
    val accountName: String = "",
    val accountEmail: String = "",
    val accountAvatar: String = "",
) {
    val account: Account get() = Account(accountName, accountEmail, accountAvatar)

    override fun toString(): String = "SignIn(account=$accountName, cookie=<${cookie.length} chars>)"

    companion object {
        const val MAX_COOKIE = 16 * 1024
        const val MAX_TEXT = 4 * 1024

        /**
         * A sign-in from the phone's keys ([values]: plain values by the phone's setting names), checked the way the
         * phone's TV side does (Handoff.signIn): only the sign-in keys are read, the cookie is required. On top of that
         * the cookie must hold a YouTube session (SAPISID, as the phone's own sign-in looks for) and can't carry a line
         * break; everything is cut to a sensible length. Null when it isn't a sign-in.
         */
        fun from(values: Map<String, String>): SignIn? {
            val v = values.filterKeys { it in Handoff.SIGN_IN_KEYS }
            val cookie = v["cookie"]?.trim().orEmpty()
            if (cookie.isEmpty() || cookie.length > MAX_COOKIE || !cookie.contains("SAPISID")) return null
            if (cookie.any { it == '\r' || it == '\n' || it == '\u0000' }) return null
            fun text(key: String) = v[key].orEmpty().filterNot { it.isISOControl() }.trim().take(MAX_TEXT)
            return SignIn(
                cookie = cookie,
                visitorData = text("visitor_data"),
                dataSyncId = text("data_sync_id"),
                authUser = v["auth_user"]?.trim()?.toIntOrNull()?.takeIf { it in 0..99 } ?: 0,
                accountName = text("account_name").take(200),
                accountEmail = text("account_email").take(320),
                accountAvatar = text("account_avatar").takeIf { it.startsWith("https://") }.orEmpty(),
            )
        }

        /**
         * The phone's values as it sends and backs them up: each with its kind in front ("s:…" text, "i:3" a number;
         * BackupValue on the phone). Returns plain values for [from]; a value of another kind, or with none, is left out.
         */
        fun untag(tagged: Map<String, String>): Map<String, String> = tagged.mapNotNull { (k, t) ->
            val kind = t.substringBefore(':', "")
            val text = t.substringAfter(':', "")
            when (kind) {
                "s" -> k to text
                "i", "l" -> text.toLongOrNull()?.let { k to it.toString() }
                else -> null
            }
        }.toMap()
    }
}

/** How a sign-in went: [Done] with the account, or [Refused] with why, in words for the listener. */
sealed interface SignInResult {
    data class Done(val account: Account) : SignInResult
    data class Refused(val reason: String) : SignInResult
}

/**
 * The computer's YouTube Music sign-in: kept sealed with Windows' per-user protection ([Protector], DPAPI) in
 * `sign-in.bin` in the data folder, and put into [settings] so the shared InnerTube code makes signed-in requests.
 * [account] is what the UI shows. Sign out wipes the file and the values.
 */
class SignInStore(
    private val settings: SettingsRepository,
    dataDir: File = SignInPaths.dataDir(),
    protector: Protector = Dpapi("sign-in"),
) {
    private val sealed = SealedFile(File(dataDir, FILE), MAGIC, protector)
    private val _account = MutableStateFlow<Account?>(null)
    /** The account signed in here, or null. */
    val account: StateFlow<Account?> = _account.asStateFlow()

    val signedIn: Boolean get() = _account.value != null

    val file: File get() = sealed.file

    /** At start: the kept sign-in, if there's one this user can open, into [settings]. Whether there was. */
    @Synchronized fun load(): Boolean {
        val s = sealed.read()?.let { runCatching { json.decodeFromString(SignIn.serializer(), it.decodeToString()) }.getOrNull() }
            ?.let { kept -> SignIn.from(kept.asValues()) }
        if (s == null) { apply(null); return false }
        apply(s)
        return true
    }

    /** Signs this computer in with the phone's keys ([values], plain: see [SignIn.from]); kept sealed on disk. */
    @Synchronized fun signInFrom(values: Map<String, String>): SignInResult {
        val s = SignIn.from(values) ?: return SignInResult.Refused(SignInStrings.NO_SIGN_IN)
        return runCatching {
            sealed.write(json.encodeToString(SignIn.serializer(), s).toByteArray())
            apply(s)
            SignInResult.Done(s.account)
        }.getOrElse { SignInResult.Refused(SignInStrings.COULD_NOT_SAVE) }
    }

    /** The same from values as the phone sends and backs them up ("s:…", "i:…"). */
    fun signInFromTagged(tagged: Map<String, String>): SignInResult = signInFrom(SignIn.untag(tagged))

    /**
     * What the phone does after a fresh sign-in: the visitor id and data sync id from YouTube's page for this cookie
     * ([sessionInfo], InnerTube.sessionInfo) when the phone didn't send them, and the account's name, email and picture
     * ([accountInfo], YouTubeMusic.accountInfo) when they're missing. Saved when anything changed. Network; call it
     * off the UI thread. A failure leaves the sign-in as it is.
     */
    suspend fun fillIn(
        sessionInfo: suspend (cookie: String) -> Pair<String?, String?>,
        accountInfo: suspend () -> Account?,
    ) {
        val start = current() ?: return
        var s = start
        if (s.visitorData.isBlank() || s.dataSyncId.isBlank()) {
            val (visitor, dataSync) = runCatching { sessionInfo(s.cookie) }.getOrDefault(null to null)
            s = s.copy(
                visitorData = s.visitorData.ifBlank { visitor.orEmpty() },
                dataSyncId = s.dataSyncId.ifBlank { dataSync.orEmpty() },
            )
        }
        if (s.accountName.isBlank()) {
            runCatching { accountInfo() }.getOrNull()?.let { a ->
                s = s.copy(accountName = a.name, accountEmail = s.accountEmail.ifBlank { a.email }, accountAvatar = s.accountAvatar.ifBlank { a.avatar })
            }
        }
        if (s == start) return
        synchronized(this) {
            // Signed out, or signed in again, meanwhile: leave it.
            if (current()?.cookie != start.cookie) return
            signInFrom(s.asValues())
        }
    }

    /** Signs out: the file is wiped and the values leave [settings]. True when nothing is left behind. */
    @Synchronized fun signOut(): Boolean {
        apply(null)
        return sealed.delete()
    }

    @Volatile private var kept: SignIn? = null

    private fun current(): SignIn? = kept

    private fun apply(s: SignIn?) {
        kept = s
        settings.current = settings.current.copy(
            cookie = s?.cookie.orEmpty(),
            visitorData = s?.visitorData.orEmpty(),
            dataSyncId = s?.dataSyncId.orEmpty(),
            authUser = s?.authUser ?: 0,
        )
        _account.value = s?.account
    }

    private fun SignIn.asValues(): Map<String, String> = mapOf(
        "cookie" to cookie, "visitor_data" to visitorData, "data_sync_id" to dataSyncId, "auth_user" to authUser.toString(),
        "account_name" to accountName, "account_email" to accountEmail, "account_avatar" to accountAvatar,
    )

    companion object {
        const val FILE = "sign-in.bin"
        private const val MAGIC = "PRSI"
        private val json = Json { ignoreUnknownKeys = true }
    }
}
