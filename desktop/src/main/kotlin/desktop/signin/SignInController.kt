package desktop.signin

import desktop.signin.connect.ConnectNote
import desktop.signin.connect.ConnectReceiver
import desktop.signin.connect.DesktopLan
import desktop.signin.connect.PairingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
 * while the page shows it: [openPhone] / [closePhone]) and the backup file. After a fresh sign-in, [fillIn] (the
 * phone's own follow-up, InnerTube.sessionInfo and YouTubeMusic.accountInfo) runs in the background.
 */
class SignInController(
    val store: SignInStore,
    pairings: PairingStore,
    private val fillIn: suspend (SignInStore) -> Unit = {},
    /** Tests listen on 127.0.0.1 (no firewall prompt); the app on every address, so the phone can reach it. */
    private val bind: InetAddress? = null,
    private val port: Int = com.prism.music.connect.Handoff.PORT,
    private val address: () -> String? = DesktopLan::ownAddress,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Asks for the backup file (Windows' own dialog); tests hand one in. */
    val pickBackup: () -> File? = ::pickBackupFile,
    /** The name phones show for this computer ("Prism on <computer name>"). */
    name: String = ConnectReceiver.defaultName(),
) {
    val receiver = ConnectReceiver(store, pairings, name = name, onSignedIn = { afterSignIn() })

    val account: StateFlow<Account?> = store.account
    val note: StateFlow<ConnectNote?> = receiver.note
    val code: StateFlow<String?> = receiver.pairingCode

    private val _problem = MutableStateFlow<String?>(null)
    /** Why the phone panel has no link (no network, couldn't listen). */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    /** Starts listening for the phone (the page's phone panel is showing). */
    fun openPhone() {
        val host = address()
        if (host == null) { _problem.value = SignInStrings.NO_NETWORK; return }
        if (receiver.start(bind, port) == null) { _problem.value = SignInStrings.PORT_BUSY; return }
        _problem.value = null
    }

    fun closePhone() = receiver.stop()

    /** The link for the QR code now (it changes with the code). */
    fun link(): String? = address()?.let(receiver::pairingLink)

    /** Signs in from a phone backup file: only its Accounts part is read. */
    fun signInFromBackup(file: File): SignInResult {
        val values = TemporaryBackupSettings.signInValues(file).getOrElse { return SignInResult.Refused(it.message ?: SignInStrings.NO_SIGN_IN) }
        return store.signInFrom(values).also { if (it is SignInResult.Done) afterSignIn() }
    }

    fun signOut(): Boolean = store.signOut()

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
