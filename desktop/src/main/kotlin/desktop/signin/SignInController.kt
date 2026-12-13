package desktop.signin

import desktop.signin.connect.ConnectNote
import desktop.signin.connect.ConnectReceiver
import desktop.signin.connect.DesktopLan
import desktop.signin.connect.PairingStore
import desktop.signin.connect.PendingSwitch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.InetAddress

/** The phone panel's state: the pairing link (for the QR), its code, or why there is none. */
data class PhoneLink(val link: String?, val code: String?, val problem: String?)

/**
 * What the sign-in page works with: the [store] (the sign-in itself), the phone link ([receiver], listening only
 * while the page shows it: [openPhone] / [closePhone]), the paired phones ([phones], [forget]) and the backup file.
 * After a fresh sign-in, [fillIn] (the phone's own follow-up, InnerTube.sessionInfo and YouTubeMusic.accountInfo)
 * runs in the background. [close] at exit.
 */
class SignInController(
    val store: SignInStore,
    /** This computer's Connect pairings, shared with desktop.connect (moves, a TV's remote): one store, one id. */
    val pairings: PairingStore,
    private val fillIn: suspend (SignInStore) -> Unit = {},
    /**
     * Where to listen: null (the app) is this computer's address on the home network ([address]), so nothing on
     * another network (a VPN, WSL, Docker) reaches it; tests pass 127.0.0.1 (no firewall prompt).
     */
    private val bind: InetAddress? = null,
    private val port: Int = com.prism.music.connect.Handoff.PORT,
    private val address: () -> String? = DesktopLan::ownAddress,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Asks for the backup file (Windows' own dialog); tests hand one in. */
    val pickBackup: () -> File? = ::pickBackupFile,
    /** The name phones show for this computer ("Prism on <computer name>"). */
    name: String = ConnectReceiver.defaultName(),
    /** Connections from this computer itself: only tests take them. */
    allowLoopback: Boolean = false,
) {
    private val _problem = MutableStateFlow<String?>(null)
    /** Why the phone panel has no link (no network, couldn't listen, stopped listening). */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    val receiver = ConnectReceiver(
        store, pairings, name = name, allowLoopback = allowLoopback,
        onSignedIn = { afterSignIn() },
        onFailed = { _problem.value = it },
    )

    val account: StateFlow<Account?> = store.account

    /**
     * Each change of the sign-in, in order, as it happens ([SignInStore.onChange]); [AccountChange] says what kind. The
     * likes follow it ([followLikes]).
     */
    fun onAccountChange(listener: (previous: SignIn?, now: SignIn?) -> Unit) = store.onChange(listener)
    val note: StateFlow<ConnectNote?> = receiver.note
    val code: StateFlow<String?> = receiver.pairingCode
    /** A paired phone's sign-in to another account, waiting for an answer ([answerSwitch]). */
    val switch: StateFlow<PendingSwitch?> = receiver.switch
    /** Phones paired with this computer: id → name. */
    val phones: StateFlow<Map<String, String>> = pairings.phones

    private val _signOutProblem = MutableStateFlow<String?>(null)
    /** Why the last sign-out left something behind, or null. */
    val signOutProblem: StateFlow<String?> = _signOutProblem.asStateFlow()

    /** Starts listening for the phone (the page's phone panel is showing). */
    fun openPhone() {
        val host = address()
        if (host == null) { _problem.value = SignInStrings.NO_NETWORK; return }
        val at = bind ?: runCatching { InetAddress.getByName(host) }.getOrNull()
        if (at == null || receiver.start(at, port) == null) { _problem.value = SignInStrings.PORT_BUSY; return }
        _problem.value = null
    }

    fun closePhone() = receiver.stop()

    /** The link for the QR code now (it changes with the code). */
    fun link(): String? = address()?.let(receiver::pairingLink)

    /** Signs in from a phone backup file: only its Accounts part is read. */
    fun signInFromBackup(file: File): SignInResult {
        val values = BackupSignIn.signInValues(file).getOrElse { return SignInResult.Refused(it.message ?: SignInStrings.NO_SIGN_IN) }
        return store.signInFrom(values).also { if (it is SignInResult.Done) { _signOutProblem.value = null; afterSignIn() } }
    }

    /** The page's answer to [switch]. */
    fun answerSwitch(yes: Boolean) = receiver.answerSwitch(yes)

    /** Forgets a paired phone. Whether it's gone from the file too. */
    fun forget(device: String): Boolean = runCatching { pairings.forget(device) }.isSuccess

    /**
     * Signs out ([forgetPhones]: every paired phone is forgotten too). False when the sign-in file couldn't be
     * deleted: [signOutProblem] then says so.
     */
    fun signOut(forgetPhones: Boolean = false): Boolean {
        if (forgetPhones) runCatching { pairings.forgetAll() }
        val ok = store.signOut()
        _signOutProblem.value = if (ok) null else SignInStrings.SIGN_OUT_FAILED
        return ok
    }

    /** At exit: stops listening (every connection with it) and the background work. */
    fun close() {
        receiver.stop()
        scope.cancel()
    }

    private fun afterSignIn() {
        scope.launch { runCatching { fillIn(store) } }
    }
}

/** Windows' own file dialog for a phone backup (a .zip). Null when the listener cancels. */
fun pickBackupFile(): File? = runCatching {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, SignInStrings.PICK_TITLE, java.awt.FileDialog.LOAD)
    dialog.file = "*.zip"
    dialog.isVisible = true
    val name = dialog.file ?: return null
    File(dialog.directory, name)
}.getOrNull()
