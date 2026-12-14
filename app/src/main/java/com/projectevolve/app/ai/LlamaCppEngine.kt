package com.projectevolve.app.ai

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.util.concurrent.Executors

/** llama.cpp-backed engine. All native calls run on one dedicated thread, never on the main thread. */
class LlamaCppEngine : InferenceEngine {
    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        // Daemon: an idle inference thread must never keep the process alive after the UI is gone.
        Thread(null, r, "llama-inference", 8L * 1024 * 1024).apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _state = MutableStateFlow<EngineState>(EngineState.Unloaded)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    @Volatile private var handle = 0L
    @Volatile private var cancelRequested = false

    override suspend fun load(path: String, displayName: String, contextLength: Int, threads: Int) {
        withContext(dispatcher) {
            freeHandle()
            _state.value = EngineState.Loading
            try {
                val h = LlamaNative.nativeLoad(path, contextLength, threads)
                if (h == 0L) throw InferenceException(LlamaNative.nativeLastError().ifBlank { "Model failed to load." })
                handle = h
                _state.value = EngineState.Loaded(displayName)
            } catch (e: InferenceException) {
                _state.value = EngineState.Failed(e.message ?: "Model failed to load.")
                throw e
            } catch (e: LinkageError) {
                fail("The native inference library could not be loaded on this device.")
            } catch (e: OutOfMemoryError) {
                fail("Out of memory while loading the model.")
            }
        }
    }

    private fun fail(msg: String): Nothing {
        _state.value = EngineState.Failed(msg)
        throw InferenceException(msg)
    }

    override fun generate(turns: List<ChatTurn>, params: GenerationParams): Flow<String> = channelFlow {
        withContext(dispatcher) {
            val scopeRef = this
            val h = handle
            if (h == 0L) throw InferenceException("No model is loaded.")
            cancelRequested = false
            val rc = try {
                LlamaNative.nativeGenerate(
                    h,
                    turns.map { it.role }.toTypedArray(),
                    turns.map { it.content.toByteArray(Charsets.UTF_8) }.toTypedArray(),
                    params.maxNewTokens, params.temperature, params.topK, params.topP,
                    TokenCallback { bytes ->
                        // An empty array is a heartbeat from native code (prompt processing, hidden reasoning): it carries
                        // no text, but answering it is how Stop and Unload get through while nothing visible is produced.
                        if (bytes.isNotEmpty()) trySend(String(bytes, Charsets.UTF_8))
                        !cancelRequested && scopeRef.isActive
                    }
                )
            } catch (e: OutOfMemoryError) {
                throw InferenceException("Out of memory during generation.")
            }
            when (rc) {
                0 -> Unit
                // Cancelled. If the collector itself was cancelled (user pressed Stop) it already knows. Otherwise the
                // engine was stopped from outside (unload / delete / replace): end the flow with an error, after every
                // token already sent, so the partial text can never be mistaken for a finished reply.
                3 -> {
                    if (scopeRef.isActive) this@channelFlow.close(GenerationInterruptedException())
                    Unit
                }
                2 -> throw PromptTooLongException()
                else -> throw InferenceException(LlamaNative.nativeLastError().ifBlank { "Generation failed." })
            }
        }
    }.buffer(Channel.UNLIMITED)

    override suspend fun unload() {
        cancelRequested = true
        withContext(dispatcher) {
            freeHandle()
            _state.value = EngineState.Unloaded
        }
    }

    override fun cancelGeneration() { cancelRequested = true }

    override fun shutdown() {
        cancelRequested = true
        scope.launch { freeHandle() }
    }

    private fun freeHandle() {
        val h = handle
        handle = 0L
        if (h != 0L) LlamaNative.nativeFree(h)
    }
}
