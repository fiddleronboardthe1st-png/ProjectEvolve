package com.projectevolve.app.ai

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Android-facing wrapper around [ModelStore]. All file, recovery and locking logic lives in [ModelStore]
 * (see its comments); this class only adds the Android pieces: the app's private folder, free-space lookup,
 * reading the picked document, and coroutine cancellation.
 */
class ModelManager(private val context: Context, fs: FileOps = RealFileOps) {
    private val store = ModelStore(
        root = File(context.filesDir, "models"),
        freeBytes = { StatFs(context.filesDir.absolutePath).availableBytes },
        fs = fs  // always the real file operations in the app; tests pass one that can fail
    )

    /**
     * Recovery runs right here, when the manager is created and before anything reads [current], so an interrupted
     * replacement is sorted out before a model is shown or loaded. Non-null when something noteworthy was found.
     */
    val startupNotice: String? = store.reconcile()

    /** A non-fatal remark from the last successful import (for example a leftover to be cleaned up later). */
    var lastNotice: String? = null
        private set

    val path: String get() = store.modelPath

    fun current(): ModelFile? = store.current()

    /** Throws [ModelImportException] if the model cannot be fully removed or an import is running. */
    fun delete() = store.delete()

    /**
     * Copies the document at [uri] into app-private storage and installs it as the model.
     * [beforeInstall] runs only after the copy has fully succeeded, just before the swap, so the caller can unload the
     * running model at the last moment. Cancelling or failing earlier never touches the installed model.
     */
    suspend fun import(
        uri: Uri,
        onProgress: (Long, Long) -> Unit,
        beforeInstall: suspend () -> Unit = {}
    ): ModelFile = withContext(Dispatchers.IO) {
        lastNotice = null
        var name = "model.gguf"
        var size = -1L  // stays -1 when the document does not report a size
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
            }
        }
        val job = coroutineContext
        store.beginImport().use { session ->
            val input = context.contentResolver.openInputStream(uri)
                ?: throw ModelImportException("Could not open the selected file.")
            input.use { session.copy(it, size, onProgress) { job.ensureActive() } }
            beforeInstall()
            val installed = session.commit(name)
            lastNotice = session.notice
            installed
        }
    }
}
