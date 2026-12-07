package desktop.data.backup

import desktop.data.DesktopDatabase
import desktop.data.DesktopPaths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Where bringing a phone's library over is. */
sealed interface BringState {
    data object Idle : BringState
    data object Working : BringState

    /** This computer has plays or likes of its own: bringing the phone's library replaces them (a copy is kept). */
    data class AskReplace(val file: File) : BringState

    data class Done(val songs: Int, val plays: Int, val keptCopy: File) : BringState

    /** The backup was made without "Listening history & Replay", so it has no library in it. */
    data object NoLibrary : BringState

    data class Failed(val reason: String) : BringState
}

/**
 * Brings the library (plays, likes, Prism's own playlists and the rest of the phone's database) from a phone backup
 * into [database] with [importLibrary], off the UI thread, one at a time. When this computer already has a library of
 * its own it asks first ([BringState.AskReplace]); the replaced file is kept in [keepIn].
 */
class LibraryImporter(
    private val database: DesktopDatabase,
    private val scope: CoroutineScope,
    private val workRoot: File = DesktopPaths.workDir,
    private val keepIn: File = DesktopPaths.keptDir,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow<BringState>(BringState.Idle)
    val state: StateFlow<BringState> = _state.asStateFlow()
    private var job: Job? = null

    /** Brings [file]'s library over; ignored while one is already on its way. */
    fun start(file: File, replace: Boolean = false) {
        if (job?.isActive == true) return
        _state.value = BringState.Working
        job = scope.launch {
            _state.value = try {
                withContext(io) {
                    PhoneBackup.read(file, workRoot).use { backup -> importLibrary(backup, database, replace, keepIn) }
                }.let { r ->
                    when (r) {
                        is LibraryImport.Imported -> BringState.Done(r.songs, r.plays, r.keptCopy)
                        LibraryImport.DesktopHasLibrary -> BringState.AskReplace(file)
                        LibraryImport.NoLibraryInBackup -> BringState.NoLibrary
                    }
                }
            } catch (e: PhoneBackupException) {
                BringState.Failed(e.message ?: BringLibraryStrings.FAILED)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                System.err.println("bringing the library failed: $e")
                BringState.Failed(BringLibraryStrings.FAILED)
            }
        }
    }

    /** The answer to [BringState.AskReplace]: yes replaces this computer's library, no leaves it as it is. */
    fun answerReplace(yes: Boolean) {
        val ask = _state.value as? BringState.AskReplace ?: return
        if (yes) start(ask.file, replace = true) else _state.value = BringState.Idle
    }

    /** Back to the start once a result has been read. */
    fun dismiss() {
        if (_state.value != BringState.Working) _state.value = BringState.Idle
    }
}

/** The words for bringing a library over (English for now; they join the translated strings with the settings). */
object BringLibraryStrings {
    const val TITLE = "Bring your library from your phone"
    const val HOW = "Your plays, likes and Prism's own playlists from a phone backup. On your phone: Settings › Backup & about, " +
        "with \"Listening history & Replay\" ticked. Your YouTube Music account isn't changed."
    const val CHOOSE = "Choose a backup file"
    const val WORKING = "Bringing your library over…"
    const val DONE = "Done: %1\$d songs and %2\$d plays are here now."
    const val KEPT = "This computer's earlier library was kept in %1\$s."
    const val ASK_TITLE = "Replace this computer's library?"
    const val ASK_TEXT = "This computer already has plays or likes of its own. The phone's library takes their place; " +
        "a copy of this computer's is kept, so nothing is lost."
    const val REPLACE = "Replace"
    const val CANCEL = "Cancel"
    const val NO_LIBRARY = "That backup has no library in it. Make it again with \"Listening history & Replay\" ticked."
    const val FAILED = "Couldn't bring the library over. Nothing was changed."
    const val OK = "OK"
    const val NO_DATABASE = "Prism can't keep a library right now, so there's nowhere to bring it."

    /** Shown at the top when the library on this computer is from a newer Prism. */
    const val TOO_NEW = "Your library on this computer is from a newer Prism. Update Prism to open it. Until then, " +
        "Prism plays as usual but keeps nothing new; your library is left exactly as it is."
    const val UNREADABLE = "Prism couldn't open your library on this computer, so it keeps nothing new for now. " +
        "Your file is left as it is."
    const val DISMISS = "Dismiss"
}
