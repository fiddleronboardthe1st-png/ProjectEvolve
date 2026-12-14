package com.projectevolve.app.ai

import android.content.Context

data class ModelSettings(
    val contextLength: Int = 2048,
    val maxNewTokens: Int = 256,
    val temperature: Float = 0.7f,
    val threads: Int = defaultThreads()
) {
    companion object {
        fun defaultThreads() = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("model_settings", Context.MODE_PRIVATE)
    private val d = ModelSettings()

    fun load() = ModelSettings(
        contextLength = prefs.getInt("ctx", d.contextLength).coerceIn(512, 4096),
        maxNewTokens = prefs.getInt("max", d.maxNewTokens).coerceIn(16, 1024),
        temperature = prefs.getFloat("temp", d.temperature).coerceIn(0f, 2f),
        threads = prefs.getInt("threads", d.threads).coerceIn(1, 8)
    )

    fun save(s: ModelSettings) {
        prefs.edit().putInt("ctx", s.contextLength).putInt("max", s.maxNewTokens)
            .putFloat("temp", s.temperature).putInt("threads", s.threads).apply()
    }
}
