package app.tellev.core.plugin

import app.tellev.core.plugin.PluginPlatformConstants.PipelineStages
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun isMessagePipeline(stage: String): Boolean = when (stage) {
    PipelineStages.MESSAGE_BEFORE_SEND, PipelineStages.MESSAGE_AFTER_RECEIVE,
    PipelineStages.MESSAGE_RENDER, PipelineStages.REGEX_APPLY -> true
    else -> false
}

/** Each handler can replace only text. Routing, placement and message identity are host facts. */
internal fun messagePipelineResult(original: JsonObject, result: JsonObject): JsonObject {
    val value = result["text"] as? JsonPrimitive ?: return original
    if (!value.isString || value.content.isBlank() || value == original["text"]) return original
    return JsonObject(original + ("text" to value))
}

/** Preserve earlier changes when a prompt callback returns malformed JSON or only a partial payload. */
internal fun pipelineResult(stage: String, original: JsonObject, result: JsonObject): JsonObject {
    if (isMessagePipeline(stage)) return messagePipelineResult(original, result)
    val key = when (stage) {
        PipelineStages.PROMPT_BEFORE_BUILD -> "userInput"
        PipelineStages.PROMPT_TAIL -> "tailPrompt"
        PipelineStages.PROMPT_WORLDBOOK, PipelineStages.PROMPT_MEMORY -> "injections"
        PipelineStages.PROMPT_AFTER_BUILD -> "messages"
        else -> return result
    }
    val value = result[key] ?: return original
    if (value == original[key]) return original
    if (key == "messages" || key == "injections") {
        if (value !is JsonArray || (key == "messages" && value.isEmpty())) return original
        for (row in value) {
            val message = row as? JsonObject ?: return original
            if ((message["content"] as? JsonPrimitive)?.isString != true) return original
            for (field in listOf("role", "name", "channel", "_tellevIndex", "chatMessageId")) {
                if (field in message && message[field] !is JsonPrimitive) return original
            }
            if ("attachments" in message) {
                val attachments = message["attachments"] as? JsonArray ?: return original
                for (attachment in attachments) {
                    if (attachment !is JsonObject) return original
                    for (field in listOf("id", "name", "mimeType", "relativePath", "source")) {
                        if (field in attachment && attachment[field] !is JsonPrimitive) return original
                    }
                }
            }
        }
    } else if (value !is JsonPrimitive || !value.isString) return original
    return JsonObject(original + (key to value))
}

internal suspend fun PluginHub?.processMessageText(
    stage: String,
    text: String,
    sessionId: String,
    messageId: String,
    role: String,
    isRegeneration: Boolean = false,
    isEdit: Boolean = false,
): String {
    if (this == null || !hasPipelineHandlers(stage)) return text
    val input = buildJsonObject {
        put("sessionId", sessionId)
        put("messageId", messageId)
        put("role", role)
        put("text", text)
        put("isRegeneration", isRegeneration)
        put("isEdit", isEdit)
        if (stage == PipelineStages.REGEX_APPLY) put("placement", role)
    }
    return (runPipeline(stage, input)["text"] as? JsonPrimitive)?.content ?: text
}
