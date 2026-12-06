package com.projectevolve.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.projectevolve.app.data.*
import kotlinx.coroutines.Dispatchers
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

    // Chat: no model is connected, so the reply is an honest status message.
    fun send(text: String) = viewModelScope.launch {
        dao.insertMessage(ChatMessage(role = "user", text = text))
        dao.insertMessage(
            ChatMessage(role = "system", text = "No AI model is connected yet. Local model support is planned for v0.3.0. Your message was saved.")
        )
    }
    fun clearChat() = viewModelScope.launch { dao.clearChat() }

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
}
