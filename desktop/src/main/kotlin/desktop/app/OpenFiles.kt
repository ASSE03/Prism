package desktop.app

import com.prism.music.R
import com.prism.music.tr
import java.nio.file.Path

/**
 * Receiver for user-facing notices from [openFiles] while local-file playback is still being built in parallel.
 * Wired by the shell so the notice appears in the window's status toast.
 */
@Volatile
internal var openFilesNoticeSink: ((String) -> Unit)? = null

/**
 * Opens local audio files passed on the command line, dropped onto the window, or handed off from
 * a second Prism instance (B49).
 *
 * Local-file playback is being built on a parallel branch; until that branch replaces this function,
 * it shows a plain "can't open files yet" notice.
 */
fun openFiles(paths: List<Path>) {
    if (paths.isEmpty()) return
    openFilesNoticeSink?.invoke(tr(R.string.d_open_files_not_ready))
}
