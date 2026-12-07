package desktop.data

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Puts [tmp] in [target]'s place with one rename (replacing it), as FilePrefs does: [target] is always the old file
 * or the new one, whole. Never delete-then-rename, which on Windows can leave neither.
 */
internal fun moveIntoPlace(tmp: File, target: File) {
    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}

/** Writes [text] to [target] through a temporary file of this writer's own beside it, then [moveIntoPlace]. */
internal fun writeWhole(target: File, text: String) {
    target.parentFile?.mkdirs()
    val tmp = File.createTempFile(target.name + ".", ".tmp", target.absoluteFile.parentFile)
    try {
        tmp.writeText(text)
        moveIntoPlace(tmp, target)
    } finally {
        tmp.delete()
    }
}
