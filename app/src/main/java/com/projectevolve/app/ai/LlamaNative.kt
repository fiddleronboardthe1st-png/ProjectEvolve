package com.projectevolve.app.ai

fun interface TokenCallback {
    /** Called with complete UTF-8 text. Return false to stop generating. */
    fun onToken(bytes: ByteArray): Boolean
}

/** Raw JNI surface of libevolve_llama.so. Use through [LlamaCppEngine] only. */
internal object LlamaNative {
    init { System.loadLibrary("evolve_llama") }

    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): Long
    external fun nativeFree(handle: Long)
    external fun nativeLastError(): String

    /** Returns 0 = finished, 1 = error (see nativeLastError), 2 = prompt too long, 3 = cancelled. */
    external fun nativeGenerate(
        handle: Long, roles: Array<String>, contents: Array<ByteArray>,
        maxTokens: Int, temperature: Float, topK: Int, topP: Float, callback: TokenCallback
    ): Int
}
