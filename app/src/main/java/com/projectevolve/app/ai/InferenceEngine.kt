package com.projectevolve.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** One message sent to the model. role is "system", "user" or "assistant". */
data class ChatTurn(val role: String, val content: String)

data class GenerationParams(
    val maxNewTokens: Int = 256,
    val temperature: Float = 0.7f,
    val topK: Int = 40,
    val topP: Float = 0.95f
)

sealed interface EngineState {
    data object Unloaded : EngineState
    data object Loading : EngineState
    data class Loaded(val modelName: String) : EngineState
    data class Failed(val message: String) : EngineState
}

class InferenceException(message: String) : Exception(message)
class PromptTooLongException : Exception("The conversation is too long for the current context length.")

/**
 * Generation was stopped from outside (the model was unloaded, deleted or replaced) while the collector was still
 * listening. It is raised after every token produced so far has been delivered, so the chat layer can keep the partial
 * text but mark it as interrupted instead of storing it as a finished answer.
 */
class GenerationInterruptedException : Exception("The reply was interrupted because the model was unloaded or replaced.")

/** Backend-independent contract. The chat layer only talks to this interface. */
interface InferenceEngine {
    val state: StateFlow<EngineState>

    /** Loads one model, replacing any loaded model. Throws [InferenceException] on failure. */
    suspend fun load(path: String, displayName: String, contextLength: Int, threads: Int)

    /**
     * Streams generated text. Cancelling the collector stops generation. If generation is cut short by the engine
     * (unload / delete / replace) the flow ends with [GenerationInterruptedException], never with a normal completion.
     */
    fun generate(turns: List<ChatTurn>, params: GenerationParams): Flow<String>

    suspend fun unload()
    fun cancelGeneration()
    fun shutdown()
}
