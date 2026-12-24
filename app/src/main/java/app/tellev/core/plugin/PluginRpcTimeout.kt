package app.tellev.core.plugin

import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object PluginRpcTimeout {
    const val DEFAULT_MS = 30_000L
    // One summary or vector request may itself take longer than a normal RPC.
    const val MEMORY_IDLE_MS = 5 * 60_000L

    /** Background JS and WebView calls should have the same time to finish work. */
    fun deadline(service: String, params: JsonObject): Long {
        val action = (params["action"] as? JsonPrimitive)?.content
        return when (service) {
            Services.IMAGE_GENERATE, Services.MEDIA_GENERATE -> 300_000L
            Services.WECHAT_AVATAR -> if (action == "generate") 300_000L else 180_000L
            Services.AUDIO_TTS, Services.HOST_AUDIO, Services.WECHAT_CHAT, Services.WECHAT_PROXY,
            Services.HOST_WECHAT, Services.SOCIAL_WECHAT_SYNC -> 180_000L
            Services.WECHAT_CLOCK -> if (action == "infer") 180_000L else DEFAULT_MS
            Services.WECHAT_WALLET -> if (action == "initialize") 180_000L else DEFAULT_MS
            Services.WECHAT_RELATIONSHIP -> if (action == "batch") 300_000L else 180_000L
            // A forwarded plain-text send can be waiting on a streaming engine.
            Services.CHAT_SEND -> 125_000L
            Services.CHAT_ENGINE -> if (action == "send" || action == "regenerate") 120_000L else DEFAULT_MS
            Services.MEDIA_CONNECT -> 120_000L
            Services.HOST_SETTINGS -> if (action == "media.profile.connect") 120_000L else DEFAULT_MS
            Services.HOST_CLIPBOARD, Services.HOST_FILES, Services.HOST_NETWORK, Services.LLM_GENERATE, Services.MEMORY_EMBED -> 120_000L
            else -> if (isMemoryBatch(service, params)) MEMORY_IDLE_MS else DEFAULT_MS
        }
    }

    fun isMemoryBatch(service: String, params: JsonObject) = when (service) {
        Services.MEMORY_RECORD -> true
        Services.MEMORY_MANAGE -> when ((params["action"] as? JsonPrimitive)?.content?.lowercase()) {
            "rebuild", "retry", "resume", "rebuild_vectors" -> true
            else -> false
        }
        else -> false
    }

    /** Only a stalled batch times out. The worker remains a child of the original call. */
    suspend fun <T : Any> watchProgress(
        timeoutMs: Long,
        onProgress: ((String) -> Unit)?,
        onTimeout: () -> Nothing,
        work: suspend ((String) -> Unit) -> T,
    ): T = coroutineScope {
        val stages = Channel<String>(Channel.CONFLATED)
        try {
            val worker = async { work { stage -> if (stage.isNotBlank()) stages.trySend(stage) } }
            do {
                val done = withTimeoutOrNull<Boolean>(timeoutMs) {
                    select<Boolean> {
                        stages.onReceive { stage ->
                            onProgress?.invoke(stage)
                            false
                        }
                        worker.onJoin { true }
                    }
                } ?: onTimeout()
            } while (!done)
            worker.await()
        } finally {
            stages.cancel()
        }
    }
}
