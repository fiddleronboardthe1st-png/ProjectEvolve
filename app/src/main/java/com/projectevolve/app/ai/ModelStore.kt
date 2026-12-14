package com.projectevolve.app.ai

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.util.Properties
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A model import / recovery problem the user should be told about. [message] is written for the user. */
open class ModelImportException(message: String) : Exception(message)

/**
 * The swap failed AND the previous model could not be put back right now. Nothing was deleted:
 * the previous model is kept aside and is restored automatically the next time the app starts.
 */
class ModelRollbackFailedException(message: String) : ModelImportException(message)

/** [id] changes every time a model is installed, so callers can tell "the same model" from "a new one". */
data class ModelFile(val name: String, val sizeBytes: Long, val id: String = "")

/** File operations whose result matters. A seam so tests can make a rename or delete fail. */
interface FileOps {
    fun rename(from: File, to: File): Boolean
    fun deleteTree(target: File): Boolean
}

object RealFileOps : FileOps {
    override fun rename(from: File, to: File): Boolean = from.renameTo(to)
    override fun deleteTree(target: File): Boolean = target.deleteRecursively()
}

internal const val MB = 1024L * 1024

/** Free space that must remain after a copy whose size is known (checked before copying starts). */
internal const val STORAGE_MARGIN_BYTES = 200 * MB

/** While copying, stop if free space drops below this. This is the only protection when the size is unknown. */
internal const val MIN_FREE_WHILE_COPYING_BYTES = 100 * MB

/** After a failed write, free space below this is taken to mean the storage ran out. */
internal const val OUT_OF_SPACE_BYTES = 32 * MB

private const val MODEL_FILE = "model.gguf"
private const val META_FILE = "meta.properties"
private const val FALLBACK_NAME = "model.gguf"
private const val MAX_NAME_LENGTH = 255
private const val BUSY_MESSAGE = "Another model import or delete is already running. Wait for it to finish and try again."

/**
 * Owns the single imported GGUF model in app-private storage. Pure JVM (no Android classes) so it can be unit tested.
 *
 * On-disk layout under [root]. The model file and its saved details (display name, id, size) always live in the SAME
 * directory, and directories are swapped with one rename each, so the file and its name can never disagree:
 *
 *   current/   model.gguf + meta.properties   the installed model
 *   staging/   model.gguf + meta.properties   an import being copied; never trusted, always discarded on recovery
 *   previous/  model.gguf + meta.properties   the old model, set aside only for the instant of a swap
 *
 * Swap = rename current -> previous, rename staging -> current, delete previous. Every step's result is checked and a
 * failed step is rolled back. If the process dies at any point, [reconcile] puts things back in a consistent state:
 *   - staging is deleted (an incomplete or abandoned copy);
 *   - current missing + previous present: previous is restored (a swap died half way);
 *   - current usable + previous present: previous is deleted (the swap had finished).
 * A model is only ever deleted when a usable replacement is in place, or when the user asks for it to be deleted.
 *
 * Only one import / delete / recovery runs at a time per storage folder, across ALL ModelStore instances in the
 * process. Starting a second one is refused (import, delete) or skipped (recovery) instead of waiting, so the main
 * thread is never blocked behind a long copy.
 */
class ModelStore(
    private val root: File,
    private val freeBytes: () -> Long,
    private val fs: FileOps = RealFileOps,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val checkFreeEveryBytes: Long = 16L * 1024 * 1024
) {
    private val currentDir = File(root, "current")
    private val previousDir = File(root, "previous")
    private val stagingDir = File(root, "staging")
    private val busyKey: String = run { root.mkdirs(); root.canonicalPath }

    private companion object {
        val busyRoots: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }

    private fun tryAcquire(): Boolean = busyRoots.add(busyKey)
    private fun release() { busyRoots.remove(busyKey) }

    /** Where the engine loads the model from. */
    val modelPath: String get() = File(currentDir, MODEL_FILE).absolutePath

    /** The installed model, or null when there is none or the file is missing/damaged. Never changes anything on disk. */
    fun current(): ModelFile? {
        val gguf = File(currentDir, MODEL_FILE)
        if (!looksLikeGguf(gguf)) return null
        val meta = readMeta(currentDir)
        return ModelFile(meta?.name ?: FALLBACK_NAME, gguf.length(), meta?.id ?: "")
    }

    /**
     * Brings the folder back to a consistent state after an interrupted import. Call once at start, before reading
     * [current]. Returns a user-facing notice when something noteworthy happened, otherwise null. Skipped (null) when
     * an import or delete is running right now, because that operation owns the files.
     */
    fun reconcile(): String? {
        if (!tryAcquire()) return null
        try {
            return reconcileLocked()
        } finally {
            release()
        }
    }

    /** Deletes the stored model on the user's request. Throws [ModelImportException] if it cannot be fully removed. */
    fun delete() {
        if (!tryAcquire()) throw ModelImportException(BUSY_MESSAGE)
        try {
            // "previous" goes first: if it cannot be removed we stop with the current model untouched, so nothing
            // is half deleted and nothing comes back from "previous" on the next start.
            if (previousDir.exists() && !fs.deleteTree(previousDir)) {
                throw ModelImportException("Could not delete the model: an old copy could not be removed. The current model was kept.")
            }
            if (currentDir.exists() && !fs.deleteTree(currentDir)) {
                throw ModelImportException("Could not fully delete the model file. Try again, or restart the app and try again.")
            }
            // A leftover partial import is only wasted space; if it cannot be removed now it is retried at next start.
            if (stagingDir.exists()) fs.deleteTree(stagingDir)
        } finally {
            release()
        }
    }

    /**
     * Starts an import: claims the "one operation at a time" guard, recovers leftovers and creates an empty staging
     * folder. The caller MUST [ImportSession.close] the session (use `use { }`), which also discards an uncommitted copy.
     */
    fun beginImport(): ImportSession {
        if (!tryAcquire()) throw ModelImportException(BUSY_MESSAGE)
        try {
            reconcileLocked()
            if (!currentDir.exists() && previousDir.exists()) {
                throw ModelImportException(
                    "An earlier model could not be restored automatically and is kept aside, so a new import was not started. " +
                        "Restart the app to retry, or delete the stored model to clear it."
                )
            }
            if (previousDir.exists()) {
                throw ModelImportException(
                    "An old leftover model copy could not be cleared, so a new import was not started. " +
                        "Restart the app to retry, or delete the stored model to clear it."
                )
            }
            if (stagingDir.exists()) {
                throw ModelImportException("A leftover partial import could not be cleared, so a new import was not started. Restart the app to retry.")
            }
            if (!stagingDir.mkdirs()) throw ModelImportException("Could not create a working folder for the import in app storage.")
            return ImportSession()
        } catch (e: Throwable) {
            release()
            throw e
        }
    }

    // ---------------------------------------------------------------------------------------------------------

    private fun keptNote(): String = if (currentDir.exists()) " Your current model was not changed." else ""

    private class Meta(val name: String, val id: String, val size: Long)

    private fun cleanName(raw: String): String {
        val n = raw.filter { !it.isISOControl() }.trim().take(MAX_NAME_LENGTH)
        return n.ifEmpty { FALLBACK_NAME }
    }

    private fun looksLikeGguf(f: File): Boolean {
        if (!f.isFile || f.length() < 4) return false
        return try {
            f.inputStream().use { ins ->
                val head = ByteArray(4)
                var r = 0
                while (r < 4) {
                    val n = ins.read(head, r, 4 - r)
                    if (n < 0) break
                    r += n
                }
                r == 4 && String(head, Charsets.US_ASCII) == "GGUF"
            }
        } catch (e: IOException) {
            false
        }
    }

    private fun readMeta(dir: File): Meta? {
        return try {
            val f = File(dir, META_FILE)
            if (!f.isFile) return null
            val p = Properties()
            f.inputStream().reader(Charsets.UTF_8).use { p.load(it) }
            val name = p.getProperty("name")
            val id = p.getProperty("id")
            val size = p.getProperty("size")?.toLongOrNull()
            if (name.isNullOrBlank() || id.isNullOrBlank() || size == null) null else Meta(name, id, size)
        } catch (e: Exception) {
            null  // unreadable or malformed details are treated as missing
        }
    }

    /** Writes the details file atomically (temp file, flush to disk, rename). */
    private fun writeMeta(dir: File, meta: Meta) {
        val tmp = File(dir, "$META_FILE.tmp")
        val p = Properties()
        p.setProperty("name", meta.name)
        p.setProperty("id", meta.id)
        p.setProperty("size", meta.size.toString())
        FileOutputStream(tmp).use { out ->
            val w = OutputStreamWriter(out, Charsets.UTF_8)
            p.store(w, null)
            w.flush()
            out.fd.sync()
        }
        if (!fs.rename(tmp, File(dir, META_FILE))) {
            tmp.delete()
            throw IOException("could not save the details file")
        }
    }

    private fun reconcileLocked(): String? {
        val notes = ArrayList<String>()

        // 1. A staging folder is never trusted: it is an incomplete copy or one that was never installed.
        if (stagingDir.exists() && !fs.deleteTree(stagingDir)) {
            notes += "A leftover partial import could not be removed now. It will be retried next time the app starts."
        }

        // 2. An interrupted swap.
        if (!currentDir.exists() && previousDir.exists()) {
            if (fs.rename(previousDir, currentDir)) {
                notes += "A model replacement was interrupted. Your previous model was restored."
            } else {
                notes += "A model replacement was interrupted and your previous model could not be restored automatically. " +
                    "It was not deleted and is kept safely. Restart the app to try again, or free some storage first."
                return notes.joinToString(" ")
            }
        } else if (currentDir.exists() && previousDir.exists()) {
            if (looksLikeGguf(File(currentDir, MODEL_FILE))) {
                if (fs.deleteTree(previousDir)) {
                    notes += "A model replacement was interrupted after the new model was installed. The installed model is intact."
                } else {
                    notes += "An old leftover model copy could not be removed now. It will be retried next time the app starts."
                }
            } else {
                notes += "The stored model looks damaged and an older copy exists. Both were kept. Delete the model to clear them."
            }
        }

        // 3. The installed model and its saved details must agree.
        if (currentDir.exists()) repairMeta(notes)

        return if (notes.isEmpty()) null else notes.joinToString(" ")
    }

    private fun repairMeta(notes: MutableList<String>) {
        val gguf = File(currentDir, MODEL_FILE)
        if (!looksLikeGguf(gguf)) {
            notes += "The stored model file is missing or damaged. Nothing was deleted; delete the model or import it again."
            return
        }
        val len = gguf.length()
        val meta = readMeta(currentDir)
        if (meta != null && meta.size == len) return
        // Missing, unreadable or stale details: the old name cannot be trusted to belong to this file, so fall back.
        val fixed = Meta(FALLBACK_NAME, newId(), len)
        try {
            writeMeta(currentDir, fixed)
            notes += "The model's saved name was missing or did not match its file, so it is shown as $FALLBACK_NAME."
        } catch (e: IOException) {
            notes += "The model's saved details were out of date and could not be repaired right now."
        }
    }

    // ---------------------------------------------------------------------------------------------------------

    inner class ImportSession internal constructor() : Closeable {
        private val stagedModel = File(stagingDir, MODEL_FILE)
        private var copied = -1L
        private var committed = false
        private var closed = false

        /** A non-fatal remark (for example a leftover that will be cleaned up at next start), or null. */
        var notice: String? = null
            private set

        /**
         * Copies [input] into the staging folder. [declaredSize] is the size the document reported, or <= 0 when
         * unknown. [checkCancelled] is called before every chunk and may throw to stop the copy. Throws
         * [ModelImportException] for anything the user should hear about. Never touches the installed model.
         */
        fun copy(input: InputStream, declaredSize: Long, onProgress: (Long, Long) -> Unit, checkCancelled: () -> Unit) {
            check(!closed) { "Import session is closed." }
            if (declaredSize > 0) {
                val free = freeBytes()
                if (free < declaredSize + STORAGE_MARGIN_BYTES) {
                    throw ModelImportException(
                        "Not enough free storage: need about ${formatBytes(declaredSize + STORAGE_MARGIN_BYTES)}, have ${formatBytes(free)}." +
                            (if (currentDir.exists()) " Your current model is kept until the new copy finishes, so both must fit." else "")
                    )
                }
            }
            var total: Long
            try {
                val head = ByteArray(4)
                var r = 0
                while (r < 4) {
                    val n = input.read(head, r, 4 - r)
                    if (n < 0) break
                    r += n
                }
                if (r < 4 || String(head, Charsets.US_ASCII) != "GGUF") {
                    throw ModelImportException("This is not a GGUF model file.${keptNote()}")
                }
                FileOutputStream(stagedModel).use { out ->
                    out.write(head)
                    total = 4L
                    val buf = ByteArray(1 shl 20)
                    var lastCheck = 0L
                    while (true) {
                        checkCancelled()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        if (total - lastCheck >= checkFreeEveryBytes) {
                            // Catches running out of space early, including when the document gave no size.
                            val free = freeBytes()
                            if (free < MIN_FREE_WHILE_COPYING_BYTES) {
                                throw ModelImportException(
                                    "Ran out of storage while copying (only ${formatBytes(free)} left). " +
                                        "The import was stopped and the partial copy removed.${keptNote()}"
                                )
                            }
                            onProgress(total, declaredSize)
                            lastCheck = total
                        }
                    }
                    out.flush()
                    out.fd.sync()  // data must be on disk before it can be installed
                }
            } catch (e: IOException) {
                // Checked here, before the partial copy is deleted, so a full disk still looks full.
                if (freeBytes() < OUT_OF_SPACE_BYTES) {
                    throw ModelImportException("Ran out of storage while copying. The import was stopped and the partial copy removed.${keptNote()}")
                }
                throw ModelImportException("Could not copy the file: ${e.message ?: "read or write error"}.${keptNote()}")
            }
            if (declaredSize > 0 && total < declaredSize) {
                throw ModelImportException("The copy is incomplete ($total of $declaredSize bytes), so it was discarded.${keptNote()}")
            }
            onProgress(total, total)
            copied = total
        }

        /**
         * Installs the finished copy. The details (name, id, size) are written INTO the staging folder first, so the
         * single directory rename that installs it moves the model and its name together. If anything fails the
         * previous model is put back; if even that fails nothing is deleted ([ModelRollbackFailedException]).
         */
        fun commit(displayName: String): ModelFile {
            check(!closed) { "Import session is closed." }
            check(copied > 0) { "Nothing has been copied yet." }
            val meta = Meta(cleanName(displayName), newId(), stagedModel.length())
            try {
                writeMeta(stagingDir, meta)
            } catch (e: IOException) {
                throw ModelImportException("Could not save the model's details: ${e.message ?: "write error"}.${keptNote()}")
            }
            val hadCurrent = currentDir.exists()
            if (hadCurrent) {
                if (previousDir.exists()) {
                    throw ModelImportException("Could not replace the current model because an old copy is in the way. Your current model was not changed.")
                }
                if (!fs.rename(currentDir, previousDir)) {
                    throw ModelImportException("Could not replace the current model. It was not changed.")
                }
            }
            if (!fs.rename(stagingDir, currentDir)) {
                if (!hadCurrent) throw ModelImportException("Could not store the imported model.")
                if (fs.rename(previousDir, currentDir)) {
                    throw ModelImportException("Could not install the new model. Your previous model was kept.")
                }
                throw ModelRollbackFailedException(
                    "Could not install the new model, and your previous model could not be put back right now. " +
                        "It was not deleted: it is stored aside and will be restored automatically the next time the app starts."
                )
            }
            committed = true
            if (hadCurrent && !fs.deleteTree(previousDir)) {
                notice = "The old model copy could not be deleted yet. It will be removed automatically next time the app starts."
            }
            return ModelFile(meta.name, meta.size, meta.id)
        }

        /** Discards an uncommitted copy and releases the "one operation at a time" guard. Safe to call twice. */
        override fun close() {
            if (closed) return
            closed = true
            try {
                if (!committed && stagingDir.exists() && !fs.deleteTree(stagingDir)) {
                    notice = "A leftover partial import could not be removed now. It will be cleaned up next time the app starts."
                }
            } finally {
                release()
            }
        }
    }
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.2f GB".format(b / (1024.0 * 1024 * 1024))
    b >= 1L shl 20 -> "%.0f MB".format(b / (1024.0 * 1024))
    else -> "$b B"
}
