package com.taigashinohara.amateurmusic.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Crash-safe file writes for the library store.
 *
 * A write goes to `<name>.tmp`, is fsync'ed, and only then replaces the
 * target by rename — a power loss or process kill mid-write leaves either
 * the old file or the new one, never half of each. The rename result is
 * checked: a failed replace is reported to the caller instead of being
 * silently treated as saved.
 */
internal object AtomicFiles {

    /**
     * Writes [text] to [target]. When [keepBackup] is set, the previous
     * content of [target] first becomes `<name>.bak` (the "last known
     * good" copy the loader falls back to). Returns false on failure; the
     * target is untouched in that case.
     */
    fun write(target: File, text: String, keepBackup: Boolean): Boolean {
        return try {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (keepBackup && target.exists() && target.length() > 0L) {
                copyReplace(target, backupOf(target))
            }
            replace(tmp, target)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun backupOf(target: File): File = File(target.parentFile, target.name + ".bak")

    /** Moves a file we could not read aside so nothing ever overwrites it.
     *  Returns the quarantine file, or null when even that failed. */
    fun quarantine(file: File, nowMs: Long): File? {
        if (!file.exists()) return null
        val dest = File(file.parentFile, file.name + ".corrupt-" + nowMs)
        return try {
            replace(file, dest)
            dest
        } catch (_: Exception) {
            try {
                file.copyTo(dest, overwrite = true)
                dest
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun copyReplace(from: File, to: File) {
        val tmp = File(to.parentFile, to.name + ".tmp")
        from.copyTo(tmp, overwrite = true)
        replace(tmp, to)
    }

    /** Rename over [to]; throws when the rename did not happen. */
    private fun replace(from: File, to: File) {
        try {
            Files.move(
                from.toPath(), to.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            // Some file systems refuse ATOMIC_MOVE over an existing file.
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
