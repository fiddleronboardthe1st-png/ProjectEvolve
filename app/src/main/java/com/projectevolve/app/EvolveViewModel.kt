package com.projectevolve.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.projectevolve.app.ai.*
import com.projectevolve.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class EvolveViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = EvolveDb.get(app).dao()
    private fun <T> Flow<List<T>>.state() =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val messages = dao.messages().state()
    val notes = dao.notes().state()
    val proposals = dao.proposals().state()

    // ---------- Local AI ----------
    val ai = LocalAiController(app, viewModelScope)

    /** null = idle; otherwise the reply text streamed so far ("" = started). */
    private val _streaming = MutableStateFlow<String?>(null)
    val streaming: StateFlow<String?> = _streaming
    private var genJob: Job? = null

    fun send(text: String) {
        if (_streaming.value != null) return
        _streaming.value = ""
        genJob = viewModelScope.launch {
            dao.insertMessage(ChatMessage(role = "user", text = text))
            if (ai.engineState.value !is EngineState.Loaded) {
                dao.insertMessage(
                    ChatMessage(role = "system", text = "No model is loaded, so no reply was generated. Open Local model from Home to import and load a GGUF file.")
                )
                _streaming.value = null
            } else {
                generateReply()
            }
        }
    }

    fun stopGeneration() {
        ai.engine.cancelGeneration()
        genJob?.cancel()
    }

    private suspend fun generateReply() {
        val s = ai.settings.value
        val params = GenerationParams(maxNewTokens = s.maxNewTokens, temperature = s.temperature)
        val history = dao.recentChat(HISTORY_LIMIT).reversed()
        var turns = HistoryBuilder.build(SYSTEM_PROMPT, history.map { it.role to it.text })
        val out = StreamCoalescer(STREAM_PUBLISH_MS)
        var failure: String? = null
        var interruptedNote: String? = null
        var completed = false
        try {
            while (true) {
                try {
                    ai.engine.generate(turns, params).collect { chunk ->
                        // At most one UI update per STREAM_PUBLISH_MS; the full text is kept regardless.
                        out.append(chunk)?.let { snapshot -> _streaming.value = snapshot }
                    }
                    completed = true
                    break
                } catch (e: PromptTooLongException) {
                    // Drop the oldest exchange and retry; give up if only the latest message is left.
                    val shorter = HistoryBuilder.dropOldestExchange(turns)
                    if (shorter == null) {
                        failure = "That message is too long for the current context length. Raise it in Local model settings or shorten it."
                        break
                    }
                    turns = shorter
                }
            }
        } catch (e: CancellationException) {
            throw e  // user pressed Stop; any partial text is saved in finally, marked as interrupted
        } catch (e: GenerationInterruptedException) {
            interruptedNote = e.message  // unload / delete / replace cut the reply short
        } catch (e: Exception) {
            failure = e.message ?: "Generation failed."
        } finally {
            withContext(NonCancellable) {
                // A reply that did not finish is never stored as if it were complete.
                val replyText = out.text()
                ReplyMarker.forStorage(replyText, completed)?.let { dao.insertMessage(ChatMessage(role = "assistant", text = it)) }
                if (completed && failure == null && replyText.isBlank()) {
                    // Finished normally but nothing is visible: usually the whole reply length went on hidden reasoning.
                    // Say so plainly instead of leaving a silent gap or inventing an answer.
                    dao.insertMessage(ChatMessage(role = "system", text = NO_VISIBLE_ANSWER_NOTICE))
                }
                interruptedNote?.let { dao.insertMessage(ChatMessage(role = "system", text = it)) }
                failure?.let { dao.insertMessage(ChatMessage(role = "system", text = "Generation failed: $it")) }
                _streaming.value = null
            }
        }
    }

    fun clearChat() = viewModelScope.launch { dao.clearChat() }

    override fun onCleared() {
        ai.shutdown()
        super.onCleared()
    }

    // Memory
    fun saveNote(n: Note) = viewModelScope.launch { dao.upsertNote(n.copy(updated = System.currentTimeMillis())) }
    fun deleteNote(n: Note) = viewModelScope.launch { dao.deleteNote(n) }

    // Evolution: records decisions only. Nothing is ever applied.
    fun addProposal(title: String, desc: String) = viewModelScope.launch { dao.insertProposal(Proposal(title = title, description = desc)) }
    fun setStatus(id: Long, status: String) = viewModelScope.launch { dao.setStatus(id, status) }

    // Workspace: flat folder inside the app's private storage only.
    private val root = File(app.filesDir, "workspace").apply { mkdirs() }
    private val _files = MutableStateFlow<List<String>>(emptyList())
    val files: StateFlow<List<String>> = _files

    init { refreshFiles() }

    // Strips path characters and leading dots so "." / ".." / hidden names can never escape or hit the folder itself.
    private fun safe(name: String) =
        name.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').take(80)

    private val maxEditableBytes = 256 * 1024

    fun refreshFiles() {
        _files.value = root.listFiles()?.filter { it.isFile }?.map { it.name }?.sorted() ?: emptyList()
    }
    /** Returns null if the file is missing, unreadable, or too large to edit comfortably. */
    suspend fun readFile(name: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val f = File(root, safe(name))
            if (f.isFile && f.length() <= maxEditableBytes) f.readText() else null
        }.getOrNull()
    }
    private val _error = MutableStateFlow<String?>(null)
    /** Last workspace error to show the user, or null. */
    val error: StateFlow<String?> = _error
    fun clearError() { _error.value = null }

    fun writeFile(name: String, content: String) = viewModelScope.launch(Dispatchers.IO) {
        val n = safe(name)
        when {
            n.isBlank() -> _error.value = "Invalid file name."
            content.toByteArray(Charsets.UTF_8).size > maxEditableBytes ->
                _error.value = "File is larger than 256 KB and was not saved."
            else -> runCatching { File(root, n).writeText(content) }
                .onFailure { _error.value = "Could not save \"$n\": ${it.message}" }
        }
        refreshFiles()
    }
    fun deleteFile(name: String) = viewModelScope.launch(Dispatchers.IO) {
        val n = safe(name)
        if (n.isBlank() || !File(root, n).delete()) _error.value = "Could not delete \"$name\"."
        refreshFiles()
    }

    private companion object {
        const val HISTORY_LIMIT = 20
        const val STREAM_PUBLISH_MS = 50L
        const val NO_VISIBLE_ANSWER_NOTICE =
            "The model finished without a visible answer. It may have used its whole reply length on hidden reasoning. " +
            "Try a higher Max reply length in Local model settings, or a model without a reasoning mode."
        const val SYSTEM_PROMPT = "You are a helpful assistant running locally on the user's phone. Keep answers concise."
    }
}
