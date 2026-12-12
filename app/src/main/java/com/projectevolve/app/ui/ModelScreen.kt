package com.projectevolve.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectevolve.app.EvolveViewModel
import com.projectevolve.app.ai.EngineState
import com.projectevolve.app.ai.formatBytes
import kotlin.math.roundToInt

@Composable
fun ModelScreen(vm: EvolveViewModel) {
    val ai = vm.ai
    val state by ai.engineState.collectAsStateWithLifecycle()
    val model by ai.modelFile.collectAsStateWithLifecycle()
    val progress by ai.importProgress.collectAsStateWithLifecycle()
    val s by ai.settings.collectAsStateWithLifecycle()
    val message by ai.message.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) ai.importModel(uri)
    }
    val importing = progress != null
    val loading = state is EngineState.Loading
    val card = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Local model", "Runs on this device. No internet needed.")
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(colors = card, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(engineTitle(state, model != null), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(engineDetail(state, model), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .7f))
                    model?.let {
                        Text("File: ${it.name}", style = MaterialTheme.typography.bodyMedium)
                        Text("Size: ${formatBytes(it.sizeBytes)}", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (importing) {
                        val p = progress ?: 0f
                        if (p > 0f) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        TextButton(onClick = { ai.cancelImport() }) { Text("Cancel import") }
                    }
                    if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !importing && !loading) {
                            Text(if (model == null) "Import GGUF" else "Replace")
                        }
                        if (state is EngineState.Loaded) {
                            OutlinedButton(onClick = { ai.unload() }) { Text("Unload") }
                        } else {
                            Button(onClick = { ai.load() }, enabled = model != null && !importing && !loading) { Text("Load") }
                        }
                    }
                    if (model != null) {
                        TextButton(onClick = { ai.deleteModel() }, enabled = !importing && !loading) { Text("Delete imported copy") }
                    }
                }
            }

            Card(colors = card, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Settings", style = MaterialTheme.typography.titleMedium)
                    Text("Context length and threads apply the next time you load the model.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f))
                    Text("Context length: ${s.contextLength} tokens")
                    Slider(s.contextLength.toFloat(), { ai.updateSettings(s.copy(contextLength = (it / 512).roundToInt() * 512)) },
                        valueRange = 1024f..4096f, steps = 5)
                    Text("Max reply length: ${s.maxNewTokens} tokens")
                    Slider(s.maxNewTokens.toFloat(), { ai.updateSettings(s.copy(maxNewTokens = (it / 64).roundToInt() * 64)) },
                        valueRange = 64f..1024f, steps = 14)
                    Text("Temperature: ${"%.1f".format(s.temperature)}")
                    Slider(s.temperature, { ai.updateSettings(s.copy(temperature = (it * 10).roundToInt() / 10f)) },
                        valueRange = 0f..1.5f, steps = 14)
                    Text("CPU threads: ${s.threads}")
                    Slider(s.threads.toFloat(), { ai.updateSettings(s.copy(threads = it.roundToInt())) },
                        valueRange = 1f..8f, steps = 6)
                }
            }

            Text(
                "Pick a small quantized GGUF (about 1B to 3B parameters, Q4 recommended). The file is copied into this app's " +
                    "private storage; keep the original if you want it elsewhere. Larger models need more RAM and run slower.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f)
            )
        }
    }

    message?.let { msg ->
        AlertDialog(
            onDismissRequest = { ai.clearMessage() },
            title = { Text("Local model") },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { ai.clearMessage() }) { Text("OK") } }
        )
    }
}
