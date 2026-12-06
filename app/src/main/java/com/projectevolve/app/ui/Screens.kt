package com.projectevolve.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectevolve.app.EvolveViewModel
import com.projectevolve.app.data.Note
import kotlinx.coroutines.launch

@Composable
private fun Header(title: String, sub: String? = null, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(20.dp, 20.dp, 12.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f))
        }
        action()
    }
}

@Composable
private fun Empty(text: String) =
    Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f))
    }

@Composable
private fun TwoFieldDialog(
    title: String, label1: String, label2: String, init1: String = "", init2: String = "",
    mono: Boolean = false, firstEditable: Boolean = true,
    onDismiss: () -> Unit, onSave: (String, String) -> Unit
) {
    var a by remember { mutableStateOf(init1) }
    var b by remember { mutableStateOf(init2) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(a, { a = it }, label = { Text(label1) }, singleLine = true, enabled = firstEditable, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    b, { b = it }, label = { Text(label2) },
                    textStyle = if (mono) MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 320.dp)
                )
            }
        },
        confirmButton = { TextButton(onClick = { if (a.isNotBlank()) onSave(a.trim(), b) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

// ---------- Home ----------
@Composable
fun HomeScreen(vm: EvolveViewModel, go: (String) -> Unit) {
    val notes by vm.notes.collectAsStateWithLifecycle()
    val msgs by vm.messages.collectAsStateWithLifecycle()
    val props by vm.proposals.collectAsStateWithLifecycle()
    val files by vm.files.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    Column(Modifier.fillMaxSize()) {
        Header("Project Evolve", "v$version · foundation build")
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("AI status", style = MaterialTheme.typography.labelLarge, color = Accent)
                    Text("No model connected", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("Local GGUF inference (llama.cpp) is planned for v0.3.0. Chat messages are saved, but nothing answers yet.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .7f))
                }
            }
            val pending = props.count { it.status == "PENDING" }
            listOf(
                Triple("chat", "Chat", "${msgs.size} saved messages"),
                Triple("memory", "Memory", "${notes.size} notes"),
                Triple("workspace", "Workspace", "${files.size} files"),
                Triple("evolution", "Evolution", "$pending pending proposals")
            ).forEach { (route, name, info) ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth().clickable { go(route) }
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleMedium)
                            Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f))
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = Accent)
                    }
                }
            }
        }
    }
}

// ---------- Chat ----------
@Composable
fun ChatScreen(vm: EvolveViewModel) {
    val msgs by vm.messages.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) list.animateScrollToItem(msgs.lastIndex) }
    Column(Modifier.fillMaxSize().imePadding()) {
        Header("Chat", "No model connected") {
            IconButton(onClick = { vm.clearChat() }) { Icon(Icons.Default.Delete, "Clear chat") }
        }
        Box(Modifier.weight(1f)) {
            if (msgs.isEmpty()) Empty("No messages yet.")
            LazyColumn(state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(msgs, key = { it.id }) { m ->
                    val mine = m.role == "user"
                    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
                        Text(
                            m.text,
                            color = if (mine) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface.copy(alpha = .75f),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.widthIn(max = 300.dp)
                                .background(if (mine) Accent else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
                                .padding(12.dp, 8.dp)
                        )
                    }
                }
            }
        }
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it }, placeholder = { Text("Message") }, maxLines = 4,
                shape = RoundedCornerShape(24.dp), modifier = Modifier.weight(1f))
            IconButton(onClick = { if (input.isNotBlank()) { vm.send(input.trim()); input = "" } }) {
                Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = Accent)
            }
        }
    }
}

// ---------- Memory ----------
@Composable
fun MemoryScreen(vm: EvolveViewModel) {
    val notes by vm.notes.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Note?>(null) }
    var creating by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Column {
            Header("Memory", "Notes stored only on this device")
            if (notes.isEmpty()) Empty("No notes yet. Tap + to add one.")
            LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(notes, key = { it.id }) { n ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth().clickable { editing = n }) {
                        Row(Modifier.padding(16.dp, 8.dp, 4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(n.title, style = MaterialTheme.typography.titleMedium)
                                Text(n.body, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .7f))
                            }
                            IconButton(onClick = { vm.deleteNote(n) }) { Icon(Icons.Default.Delete, "Delete note") }
                        }
                    }
                }
            }
        }
        FloatingActionButton(onClick = { creating = true }, containerColor = Accent,
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp)) { Icon(Icons.Default.Add, "Add note") }
    }
    if (creating) TwoFieldDialog("New note", "Title", "Note", onDismiss = { creating = false }) { t, b ->
        vm.saveNote(Note(title = t, body = b)); creating = false
    }
    editing?.let { n ->
        TwoFieldDialog("Edit note", "Title", "Note", n.title, n.body, onDismiss = { editing = null }) { t, b ->
            vm.saveNote(n.copy(title = t, body = b)); editing = null
        }
    }
}

// ---------- Workspace ----------
@Composable
fun WorkspaceScreen(vm: EvolveViewModel) {
    val files by vm.files.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<Pair<String, String>?>(null) }
    var tooLarge by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val error by vm.error.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        Column {
            Header("Workspace", "Private app folder · no access to other files")
            if (files.isEmpty()) Empty("Workspace is empty. Tap + to create a file.")
            LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(files, key = { it }) { f ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth().clickable {
                            scope.launch {
                                val text = vm.readFile(f)
                                if (text == null) tooLarge = true else open = f to text
                            }
                        }) {
                        Row(Modifier.padding(16.dp, 8.dp, 4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(f, Modifier.weight(1f), fontFamily = FontFamily.Monospace)
                            IconButton(onClick = { vm.deleteFile(f) }) { Icon(Icons.Default.Delete, "Delete file") }
                        }
                    }
                }
            }
        }
        FloatingActionButton(onClick = { creating = true }, containerColor = Accent,
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp)) { Icon(Icons.Default.Add, "New file") }
    }
    if (creating) TwoFieldDialog("New file", "File name", "Contents", mono = true, onDismiss = { creating = false }) { n, c ->
        vm.writeFile(n, c); creating = false
    }
    open?.let { (n, text) ->
        TwoFieldDialog("Edit file", "File name", "Contents", n, text, mono = true, firstEditable = false,
            onDismiss = { open = null }) { name, c -> vm.writeFile(name, c); open = null }
    }
    error?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.clearError() },
            title = { Text("Workspace error") },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { vm.clearError() }) { Text("OK") } }
        )
    }
    if (tooLarge) AlertDialog(
        onDismissRequest = { tooLarge = false },
        title = { Text("Can't open file") },
        text = { Text("The file is missing, unreadable, or larger than 256 KB.") },
        confirmButton = { TextButton(onClick = { tooLarge = false }) { Text("OK") } }
    )
}

// ---------- Evolution ----------
@Composable
fun EvolutionScreen(vm: EvolveViewModel) {
    val props by vm.proposals.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Column {
            Header("Evolution", "Approval log only. Nothing is applied automatically.")
            if (props.isEmpty()) Empty("No proposals yet. Tap + to log one. The AI cannot generate proposals until a model is connected.")
            LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(props, key = { it.id }) { p ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(p.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                Text(p.status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(50))
                                        .padding(10.dp, 4.dp))
                            }
                            Text(p.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .7f))
                            if (p.status == "PENDING") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { vm.setStatus(p.id, "APPROVED") }) { Text("Approve") }
                                OutlinedButton(onClick = { vm.setStatus(p.id, "REJECTED") }) { Text("Reject") }
                            }
                        }
                    }
                }
            }
        }
        FloatingActionButton(onClick = { creating = true }, containerColor = Accent,
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp)) { Icon(Icons.Default.Add, "Add proposal") }
    }
    if (creating) TwoFieldDialog("New proposal", "Title", "Description", onDismiss = { creating = false }) { t, d ->
        vm.addProposal(t, d); creating = false
    }
}
