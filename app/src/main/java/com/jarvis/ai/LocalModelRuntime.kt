package com.jarvis.ai

import android.content.Context
import com.arm.aichat.AiChat
import com.arm.aichat.InferenceEngine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

/**
 * llama.cpp runtime for a user-selected, app-private GGUF model.
 * Model weights are not downloaded by this class.
 */
internal class LocalModelRuntime private constructor(
    private val engine: InferenceEngine
) {
    companion object {
        suspend fun create(context: Context): LocalModelRuntime {
            val engine = AiChat.getInferenceEngine(context.applicationContext)
            val state = withTimeout(60_000L) {
                engine.state.first {
                    it is InferenceEngine.State.Initialized || it is InferenceEngine.State.Error
                }
            }
            if (state is InferenceEngine.State.Error) {
                engine.destroy()
                throw IllegalStateException("Не удалось инициализировать llama.cpp", state.exception)
            }
            return LocalModelRuntime(engine)
        }
    }

    suspend fun loadModel(path: String) {
        engine.loadModel(path)
        engine.setSystemPrompt(
            "Ты — локальная языковая модель Джарвиса 2.0. Отвечай на русском языке. " +
                "Не выдумывай результаты проверок и сборок. Если данных недостаточно, прямо укажи это."
        )
    }

    suspend fun generate(prompt: String): String {
        val output = StringBuilder()
        engine.sendUserPrompt(prompt, InferenceEngine.DEFAULT_PREDICT_LENGTH).collect { token ->
            output.append(token)
        }
        return output.toString().ifBlank { "Локальная модель не вернула текст." }
    }

    fun close() {
        runCatching { engine.destroy() }
    }
}
