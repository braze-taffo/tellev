package app.tellev.core.provider

import app.tellev.core.model.Attachment
import app.tellev.core.model.MessageRole
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import java.util.Base64

internal fun GenerateRequest.legacyUserAttachmentIndex(): Int {
    if (attachments.isEmpty() || prompt.messages.any { it.attachments.isNotEmpty() }) return -1
    return prompt.messages.indexOfLast { it.role == MessageRole.User }
}

internal fun Attachment.visionBase64(resolveBytes: ((Attachment) -> ByteArray?)?): String? {
    if (!mimeType.startsWith("image/")) return null
    val inline = (metadata["base64"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    if (inline != null) return inline
    if (relativePath.isBlank()) return null
    val bytes = resolveBytes?.invoke(this)?.takeIf { it.isNotEmpty() } ?: return null
    return Base64.getEncoder().encodeToString(bytes)
}

internal fun openAiVisionContent(
    content: String,
    attachments: List<Attachment>,
    resolveBytes: ((Attachment) -> ByteArray?)?,
): JsonElement {
    val images = attachments.mapNotNull { attachment ->
        val data = attachment.visionBase64(resolveBytes) ?: return@mapNotNull null
        buildJsonObject {
            put("type", JsonPrimitive("image_url"))
            put("image_url", buildJsonObject {
                put("url", JsonPrimitive("data:${attachment.mimeType};base64,$data"))
                attachment.metadata["detail"]?.let { put("detail", it) }
            })
        }
    }
    if (images.isEmpty()) return JsonPrimitive(content)
    return buildJsonArray {
        add(buildJsonObject {
            put("type", JsonPrimitive("text"))
            put("text", JsonPrimitive(content))
        })
        images.forEach { add(it) }
    }
}
