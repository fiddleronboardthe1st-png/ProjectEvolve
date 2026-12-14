package com.projectevolve.app.ai

import android.app.ActivityManager
import android.app.Application
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ties together the engine, the imported model file and the settings. UI talks to this, not to native code. */
class LocalAiController(
    private val app: Application,
    private val scope: CoroutineScope,
    // Both default to the real thing; they are parameters only so the recovery logic can be exercised with fakes.
    val engine: InferenceEngine = LlamaCppEngine(),
    private val manager: ModelManager = ModelManager(app)
) {
    private val store = SettingsStore(app)

    val engineState: StateFlow<EngineState> get() = engine.state
    val modelFile = MutableStateFlow(manager.current())
    val settings = MutableStateFlow(store.load())
    /** null when idle, otherwise 0..1 (or 0 when the size is unknown). */
    val importProgress = MutableStateFlow<Float?>(null)
    /** Starts with what recovery found at app start (for example a restored model), if anything. */
    val message = MutableStateFlow<String?>(manager.startupNotice)

    private var importJob: Job? = null

    /** The exact settings the engine was last loaded with. Only meaningful while the engine reports Loaded. */
    private class LoadSpec(val contextLength: Int, val threads: Int)
    private var loadedWith: LoadSpec? = null

    private companion object {
        /** Placeholder margin for the rough load-time memory guide in [load]. Not measured; see the comment there. */
        const val LOAD_MARGIN_BYTES = 300L * 1024 * 1024
    }

    fun clearMessage() { message.value = null }

    fun updateSettings(s: ModelSettings) {
        settings.value = s
        store.save(s)
    }

    fun importModel(uri: Uri) {
        if (importJob?.isActive == true) return
        importJob = scope.launch {
            // Remember what is loaded NOW, with the exact settings it was loaded with, so it can be put back if the
            // replacement fails or is cancelled after the engine had to unload it.
            val before = manager.current()
            val specBefore = if (engine.state.value is EngineState.Loaded) loadedWith else null
            val wasLoaded = engine.state.value is EngineState.Loaded
            var unloadStarted = false
            var succeeded = false
            var problem: String? = null
            try {
                importProgress.value = 0f
                // The running model is left alone while the new file is copied. It is only unloaded right before
                // the files on disk are swapped, so cancelling or failing during the copy never unloads it.
                modelFile.value = manager.import(
                    uri,
                    onProgress = { done, total ->
                        importProgress.value = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                    },
                    beforeInstall = {
                        unloadStarted = true
                        engine.unload()
                        loadedWith = null
                    }
                )
                succeeded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelImportException) {
                problem = e.message
            } catch (e: Exception) {
                problem = "Import failed: ${e.message}"
            } finally {
                // Runs even when the import was cancelled, so it must not itself be cancellable.
                withContext(NonCancellable) {
                    finishImport(before, specBefore, wasLoaded && unloadStarted, succeeded, problem)
                }
            }
        }
    }

    /**
     * Brings the UI and engine back to a truthful state after an import ended in any way. What is reported is based on
     * what is actually installed now (compared by model id), never on how the coroutine ended.
     */
    private suspend fun finishImport(
        before: ModelFile?,
        specBefore: LoadSpec?,
        engineWasUnloadedByImport: Boolean,
        succeeded: Boolean,
        problem: String?
    ) {
        importProgress.value = null
        val after = manager.current()
        modelFile.value = after
        val notes = ArrayList<String>()
        if (problem != null) notes += problem
        if (succeeded) {
            manager.lastNotice?.let { notes += it }
        } else if (before != null && after != null && after.id == before.id) {
            // The previous model is still installed. If the import had already unloaded it, put it back for real.
            if (engineWasUnloadedByImport && engine.state.value !is EngineState.Loaded) {
                notes += reloadPrevious(after, specBefore)
            }
        } else if (after != null) {
            // A new model got installed even though the import call did not return normally (for example it was
            // cancelled at the very last moment). The previous model is gone, so there is nothing to restore.
            notes += "The new model was installed. Tap Load to use it."
        }
        if (notes.isNotEmpty()) message.value = notes.joinToString(" ")
    }

    /** Reloads the previous model with the settings it had. Only claims success if the engine really is loaded. */
    private suspend fun reloadPrevious(model: ModelFile, spec: LoadSpec?): String {
        if (spec == null) return "Your previous model was unloaded for the replacement. Tap Load to load it again."
        return try {
            engine.load(manager.path, model.name, spec.contextLength, spec.threads)
            if (engine.state.value is EngineState.Loaded) {
                loadedWith = spec
                "Your previous model \"${model.name}\" was reloaded with the same settings."
            } else {
                "Your previous model is still stored but could not be reloaded. Tap Load to try again."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Your previous model is still stored but could not be reloaded (${e.message}). Tap Load to try again."
        }
    }

    fun cancelImport() { importJob?.cancel() }

    fun load() {
        val m = modelFile.value ?: return
        if (importJob?.isActive == true) {
            message.value = "Wait for the import to finish before loading a model."
            return
        }
        scope.launch {
            val mi = ActivityManager.MemoryInfo()
            app.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
            // Rough, conservative guidance only. It is NOT a measurement and NOT a guarantee either way:
            //  - availMem is a moving snapshot that includes memory Android can reclaim, so it can change right after this check;
            //  - LOAD_MARGIN_BYTES is a fixed placeholder, not measured for any particular model. The real working memory
            //    (context cache, compute buffers) depends on the model's architecture and the chosen context length;
            //  - model weights are memory-mapped from the file, so the real footprint differs from the file size.
            // So this can refuse a load that would have worked, and a load that passes can still be killed by Android
            // for low memory.
            val estimate = m.sizeBytes + LOAD_MARGIN_BYTES
            if (estimate > mi.availMem) {
                message.value = "Load stopped as a precaution. Android reports about ${formatBytes(mi.availMem)} of memory available, " +
                    "and this model file alone is ${formatBytes(m.sizeBytes)}. As a rough, conservative guide (not a measurement), " +
                    "loading may need around ${formatBytes(estimate)} once working memory is added, and that grows with the context length. " +
                    "This is only guidance: Android can still close the app for low memory even when this check passes. " +
                    "Try closing other apps, a smaller or lower-bit model, or a shorter context length."
                return@launch
            }
            try {
                val s = settings.value
                loadedWith = null
                engine.load(manager.path, m.name, s.contextLength, s.threads)
                loadedWith = LoadSpec(s.contextLength, s.threads)
            } catch (e: InferenceException) {
                loadedWith = null
                message.value = e.message
            }
        }
    }

    fun unload() { scope.launch { engine.unload(); loadedWith = null } }

    fun deleteModel() {
        if (importJob?.isActive == true) {
            message.value = "Wait for the import to finish before deleting the model."
            return
        }
        scope.launch {
            engine.unload()
            loadedWith = null
            try {
                manager.delete()
            } catch (e: ModelImportException) {
                message.value = e.message
            }
            modelFile.value = manager.current()
        }
    }

    fun shutdown() = engine.shutdown()
}
