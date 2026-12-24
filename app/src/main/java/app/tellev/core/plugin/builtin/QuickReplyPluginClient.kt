package app.tellev.core.plugin.builtin

import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants
import app.tellev.core.quickreply.QuickReplyConfig
import app.tellev.core.quickreply.QuickReplyInsert
import app.tellev.core.quickreply.QuickReplyNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class QuickReplyHubState(
    val available: Boolean,
    val providerId: String?,
    val editable: Boolean,
    val config: QuickReplyConfig,
)

data class QuickReplyExecutionOutcome(
    val insertText: String? = null,
    val sendText: String? = null,
    val toast: String? = null,
)

/**
 * 聊天界面与 `quickreply.*` 插件服务之间的统一客户端：
 * 所有快捷回复加载、保存与执行均经由 [PluginHub]，绝不绕过中枢直接读写 `QuickReplyStore`。
 */
object QuickReplyPluginClient {
    private const val CONSUMER_ID = "tellev.chat-ui"
    private val wireJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun load(hub: PluginHub, sessionId: String? = null): QuickReplyHubState {
        val providerId = hub.resolveProviderId(
            serviceName = PluginPlatformConstants.Services.QUICK_REPLY_LIST,
            consumerPluginId = CONSUMER_ID,
        ) ?: return QuickReplyHubState(
            available = false,
            providerId = null,
            editable = false,
            config = QuickReplyConfig(enabled = false, root = emptyList()),
        )

        val response = runCatching {
            hub.call(
                callerPluginId = CONSUMER_ID,
                serviceName = PluginPlatformConstants.Services.QUICK_REPLY_LIST,
                params = buildJsonObject {
                    if (!sessionId.isNullOrBlank()) put("sessionId", sessionId)
                },
                sessionId = sessionId,
                explicitProviderPluginId = providerId,
            ).jsonObject
        }.getOrNull() ?: return QuickReplyHubState(
            available = false,
            providerId = providerId,
            editable = false,
            config = QuickReplyConfig(enabled = false, root = emptyList()),
        )

        val enabled = response["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
        val editable = response["editable"]?.jsonPrimitive?.booleanOrNull
            ?: hub.hasService(PluginPlatformConstants.Services.QUICK_REPLY_SAVE)
        val nodes = parseNodes(response)
        return QuickReplyHubState(
            available = true,
            providerId = response["provider"]?.jsonPrimitive?.contentOrNull ?: providerId,
            editable = editable,
            config = QuickReplyConfig(enabled = enabled, root = nodes),
        )
    }

    suspend fun save(hub: PluginHub, config: QuickReplyConfig): Boolean {
        if (!hub.hasService(PluginPlatformConstants.Services.QUICK_REPLY_SAVE)) return false
        return runCatching {
            val res = hub.call(
                callerPluginId = CONSUMER_ID,
                serviceName = PluginPlatformConstants.Services.QUICK_REPLY_SAVE,
                params = buildJsonObject {
                    put("enabled", config.enabled)
                    put("root", wireJson.encodeToJsonElement(config.root))
                },
            ).jsonObject
            res["saved"]?.jsonPrimitive?.booleanOrNull ?: true
        }.getOrDefault(false)
    }

    suspend fun execute(
        hub: PluginHub,
        node: QuickReplyNode,
        userInput: String? = null,
        sessionId: String? = null,
    ): QuickReplyExecutionOutcome {
        val hasExec = hub.hasService(PluginPlatformConstants.Services.QUICK_REPLY_EXECUTE)
        if (!hasExec) {
            val fallback = if (node.promptInput && userInput != null) {
                QuickReplyInsert.buildPromptResult(node.fixedContent, userInput)
            } else {
                node.fixedContent
            }
            return QuickReplyExecutionOutcome(insertText = fallback.takeIf { it.isNotBlank() })
        }
        val response = runCatching {
            hub.call(
                callerPluginId = CONSUMER_ID,
                serviceName = PluginPlatformConstants.Services.QUICK_REPLY_EXECUTE,
                params = buildJsonObject {
                    put("nodeId", node.id)
                    put("id", node.id)
                    put("name", node.name)
                    put("fixedContent", node.fixedContent)
                    put("promptInput", node.promptInput)
                    if (userInput != null) put("userInput", userInput)
                    if (!sessionId.isNullOrBlank()) put("sessionId", sessionId)
                },
                sessionId = sessionId,
            ).jsonObject
        }.getOrNull() ?: return QuickReplyExecutionOutcome()

        return QuickReplyExecutionOutcome(
            insertText = response["insertText"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
            sendText = response["sendText"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
            toast = response["toast"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
        )
    }

    private fun parseNodes(response: JsonObject): List<QuickReplyNode> {
        val rootArr = response["root"] as? JsonArray
        if (rootArr != null) {
            return rootArr.mapIndexedNotNull { idx, elem -> decodeNode(elem as? JsonObject, idx) }
        }
        val itemsArr = response["items"] as? JsonArray ?: return emptyList()
        return itemsArr.mapIndexedNotNull { idx, elem -> decodeNode(elem as? JsonObject, idx) }
    }

    private fun decodeNode(obj: JsonObject?, fallbackIndex: Int): QuickReplyNode? {
        if (obj == null) return null
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "qr-$fallbackIndex"
        val name = obj["name"]?.jsonPrimitive?.contentOrNull
            ?: obj["label"]?.jsonPrimitive?.contentOrNull
            ?: return null
        val folder = obj["folder"]?.jsonPrimitive?.booleanOrNull ?: false
        val promptInput = obj["promptInput"]?.jsonPrimitive?.booleanOrNull ?: false
        val fixedContent = obj["fixedContent"]?.jsonPrimitive?.contentOrNull
            ?: obj["content"]?.jsonPrimitive?.contentOrNull
            ?: ""
        val children = (obj["children"] as? JsonArray).orEmpty()
            .mapIndexedNotNull { idx, child -> decodeNode(child as? JsonObject, idx) }
        return QuickReplyNode(
            id = id,
            name = name,
            folder = folder,
            children = children,
            promptInput = promptInput,
            fixedContent = fixedContent,
        )
    }
}
