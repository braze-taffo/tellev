package app.tellev.core.plugin.builtin

import app.tellev.core.extension.LocalVariableBackend
import app.tellev.core.model.Attachment
import app.tellev.core.model.AttachmentSource
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants
import app.tellev.core.prompt.MacroContext
import app.tellev.core.prompt.ProcessedChatText
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.prompt.PromptTemplateVariableSnapshot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 接入插件中枢的 PromptEngine 装饰器。
 *
 * 行为契约：
 * 1. 默认指向官方 `tellev.prompt-engine` 时，100% 沿用 [delegate]（DefaultPromptEngine）的宏/世界书/EJS/正则/Token 预算组装逻辑；
 *    无插件注册对应管线阶段时零额外序列化开销，完整保留所有历史图片附件（attachments）、channel、wireFields 与 chatMessageId。
 * 2. 当插件注册 `prompt.worldbook`、`prompt.memory`、`prompt.after_build`、`prompt.tail` 管线时，
 *    携带准确的 `sessionId` 上下文按优先级依次执行，并完整保真保留消息扩展字段。
 * 3. 当用户将 `prompt.build` 服务连接切换为第三方 JS 提示词引擎插件时，
 *    真实将标准公共 `Prompt` JSON 交给该插件构建提示词消息序列，并再执行 `prompt.after_build` 与 `prompt.tail` 管线。
 */
class PluginAwarePromptEngine(
    val delegate: PromptEngine,
    private val sessionIdProvider: () -> String? = { null },
    private val hubProvider: () -> PluginHub?,
) : PromptEngine {

    internal fun compatibilityHub(): PluginHub? = hubProvider()

    override fun build(request: PromptBuildRequest): PromptBuildResult = delegate.build(request)

    override fun processChatText(
        text: String,
        role: MessageRole,
        character: CharacterCard?,
        preset: GenerationPreset?,
        context: MacroContext,
        expandMacros: Boolean,
        depth: Int,
        isEdit: Boolean,
        includeNormal: Boolean,
    ): ProcessedChatText = delegate.processChatText(
        text, role, character, preset, context, expandMacros, depth, isEdit, includeNormal,
    )

    override fun buildWithLocalVariableBackend(
        request: PromptBuildRequest,
        backend: LocalVariableBackend,
    ): PromptBuildResult = delegate.buildWithLocalVariableBackend(request, backend)

    override suspend fun buildWithLocalVariableBackendAsync(
        request: PromptBuildRequest,
        backend: LocalVariableBackend,
    ): PromptBuildResult {
        val hub = hubProvider() ?: return delegate.buildWithLocalVariableBackendAsync(request, backend)
        val sessionId = extractSessionId(request)

        // 1. 允许插件在构建前检查/调整参数（prompt.before_build）
        val effectiveRequest = if (hub.hasPipelineHandlers(PluginPlatformConstants.PipelineStages.PROMPT_BEFORE_BUILD)) {
            val beforePayload = hub.runPipeline(
                PluginPlatformConstants.PipelineStages.PROMPT_BEFORE_BUILD,
                buildJsonObject {
                    if (!sessionId.isNullOrBlank()) put("sessionId", sessionId)
                    put("characterId", request.character.id)
                    put("characterName", request.character.name)
                    put("userInput", request.userInput)
                    put("providerType", request.providerType)
                },
            )
            val adjustedUserInput = beforePayload["userInput"]?.jsonPrimitive?.contentOrNull ?: request.userInput
            if (adjustedUserInput != request.userInput) {
                request.copy(userInput = adjustedUserInput)
            } else {
                request
            }
        } else {
            request
        }

        // 2. 检查 prompt.build 当前连接提供者：官方原生 or 第三方插件替换
        val resolvedProvider = hub.resolveProviderId(
            serviceName = PluginPlatformConstants.Services.PROMPT_BUILD,
            consumerPluginId = OFFICIAL_CHAT_ENGINE_ID,
        )

        var result = if (resolvedProvider != null && resolvedProvider != OFFICIAL_PROMPT_ENGINE_ID) {
            buildViaThirdPartyPlugin(hub, resolvedProvider, effectiveRequest, sessionId)
        } else {
            hub.checkNativePrompt(OFFICIAL_CHAT_ENGINE_ID, OFFICIAL_PROMPT_ENGINE_ID)
            delegate.buildWithLocalVariableBackendAsync(effectiveRequest, backend)
        }

        // 3. 依次执行管线：prompt.worldbook -> prompt.memory -> prompt.after_build -> prompt.tail
        result = applyPipelineStages(hub, effectiveRequest, sessionId, result)
        return result
    }

    override fun snapshotPromptTemplateVariables(): PromptTemplateVariableSnapshot =
        delegate.snapshotPromptTemplateVariables()

    override fun persistGlobalPromptTemplateVariables(variables: JsonObject) {
        delegate.persistGlobalPromptTemplateVariables(variables)
    }

    private fun extractSessionId(request: PromptBuildRequest): String? {
        val fromMeta = (request.metadata["sessionId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: (request.metadata["chatId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return fromMeta ?: sessionIdProvider()?.takeIf { it.isNotBlank() }
    }

    private suspend fun buildViaThirdPartyPlugin(
        hub: PluginHub,
        providerPluginId: String,
        request: PromptBuildRequest,
        sessionId: String?,
    ): PromptBuildResult {
        val params = buildJsonObject {
            if (!sessionId.isNullOrBlank()) put("sessionId", sessionId)
            put(
                "character",
                buildJsonObject {
                    put("id", request.character.id)
                    put("name", request.character.name)
                    put("description", request.character.description)
                    put("personality", request.character.personality)
                    put("scenario", request.character.scenario)
                    put("systemPrompt", request.character.systemPrompt)
                },
            )
            request.persona?.let { p ->
                put(
                    "persona",
                    buildJsonObject {
                        put("id", p.id)
                        put("name", p.name)
                        put("description", p.description)
                    },
                )
            }
            put(
                "messages",
                buildJsonArray {
                    for (m in request.messages) {
                        add(
                            buildJsonObject {
                                put("id", m.id)
                                put("role", roleToWire(m.role))
                                put("name", m.name)
                                put("content", m.content)
                                if (m.attachments.isNotEmpty()) {
                                    put("attachments", serializeAttachments(m.attachments))
                                }
                            },
                        )
                    }
                },
            )
            put("userInput", request.userInput)
            if (request.attachments.isNotEmpty()) {
                put("attachments", serializeAttachments(request.attachments))
            }
            put("providerType", request.providerType)
            put("worldBookCount", request.worldBooks.size)
            put(
                "preset",
                buildJsonObject {
                    put("name", request.preset.name)
                    put("temperature", request.preset.temperature)
                    request.preset.maxTokens?.let { put("maxTokens", it) }
                    request.preset.maxContextTokens?.let { put("maxContextTokens", it) }
                },
            )
        }

        val response = hub.call(
            callerPluginId = OFFICIAL_CHAT_ENGINE_ID,
            serviceName = PluginPlatformConstants.Services.PROMPT_BUILD,
            params = params,
            sessionId = sessionId,
            explicitProviderPluginId = providerPluginId,
        ).jsonObject

        val parsedMessages = parsePromptMessages(response["messages"] as? JsonArray)
        val stop = (response["stop"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?: request.preset.stop
        val tailPrompt = response["tailPrompt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

        return PromptBuildResult(
            messages = parsedMessages.ifEmpty {
                listOf(
                    PromptMessage(role = MessageRole.System, content = request.character.description),
                    PromptMessage(role = MessageRole.User, content = request.userInput, attachments = request.attachments),
                )
            },
            stop = stop,
            maxTokens = request.preset.maxCompletionTokens ?: request.preset.maxTokens,
            providerType = request.providerType,
            diagnostics = PromptDiagnostics(
                activatedWorldEntryIds = emptyList(),
                estimatedTokenCount = parsedMessages.sumOf { (it.content.length / 3).coerceAtLeast(1) },
                warnings = listOf("由插件 $providerPluginId 构建提示词"),
            ),
            tailPrompt = tailPrompt,
        )
    }

    private suspend fun applyPipelineStages(
        hub: PluginHub,
        request: PromptBuildRequest,
        sessionId: String?,
        initial: PromptBuildResult,
    ): PromptBuildResult {
        var messages = initial.messages.toMutableList()
        var tailPrompt = initial.tailPrompt

        // prompt.worldbook 与 prompt.memory：允许第三方插件追加系统/上下文注入消息（携带完整 sessionId）
        for (stage in listOf(
            PluginPlatformConstants.PipelineStages.PROMPT_WORLDBOOK,
            PluginPlatformConstants.PipelineStages.PROMPT_MEMORY,
        )) {
            if (!hub.hasPipelineHandlers(stage)) continue
            val out = hub.runPipeline(
                stage,
                buildJsonObject {
                    if (!sessionId.isNullOrBlank()) put("sessionId", sessionId)
                    put("characterId", request.character.id)
                    put("characterName", request.character.name)
                    put("userInput", request.userInput)
                    put("injections", JsonArray(emptyList()))
                },
            )
            val injections = out["injections"] as? JsonArray
            if (injections != null && injections.isNotEmpty()) {
                val insertAt = messages.indexOfLast { it.role == MessageRole.System }.let { idx ->
                    if (idx >= 0) idx + 1 else 0
                }
                val added = injections.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    val content = obj["content"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val role = wireToRole(obj["role"]?.jsonPrimitive?.contentOrNull ?: "system")
                    PromptMessage(role = role, content = content)
                }
                if (added.isNotEmpty()) {
                    messages.addAll(insertAt, added)
                }
            }
        }

        // prompt.after_build：仅在存在活跃管线处理器时才序列化，完整保真保留 attachments / channel / wireFields / chatMessageId
        if (hub.hasPipelineHandlers(PluginPlatformConstants.PipelineStages.PROMPT_AFTER_BUILD)) {
            val originalSnapshot = messages.toList()
            val afterOut = hub.runPipeline(
                PluginPlatformConstants.PipelineStages.PROMPT_AFTER_BUILD,
                buildJsonObject {
                    if (!sessionId.isNullOrBlank()) put("sessionId", sessionId)
                    put("characterId", request.character.id)
                    put("characterName", request.character.name)
                    put("messages", serializePromptMessages(originalSnapshot, includeIndex = true))
                },
            )
            val rewritten = afterOut["messages"] as? JsonArray
            if (rewritten != null && rewritten.isNotEmpty()) {
                val parsed = parsePromptMessages(rewritten, originalMessages = originalSnapshot)
                if (parsed.isNotEmpty()) {
                    messages = parsed.toMutableList()
                }
            }
        }

        // prompt.tail：允许插件附加请求末尾提醒（如时间标签/格式协议）
        if (hub.hasPipelineHandlers(PluginPlatformConstants.PipelineStages.PROMPT_TAIL)) {
            val tailOut = hub.runPipeline(
                PluginPlatformConstants.PipelineStages.PROMPT_TAIL,
                buildJsonObject {
                    if (!sessionId.isNullOrBlank()) put("sessionId", sessionId)
                    put("characterId", request.character.id)
                    put("tailPrompt", tailPrompt.orEmpty())
                },
            )
            val mergedTail = tailOut["tailPrompt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            if (mergedTail != null) {
                tailPrompt = mergedTail
            }
        }

        return initial.copy(
            messages = messages,
            tailPrompt = tailPrompt,
        )
    }

    companion object {
        const val OFFICIAL_PROMPT_ENGINE_ID = "tellev.prompt-engine"
        const val OFFICIAL_CHAT_ENGINE_ID = "tellev.chat-engine"

        fun serializeAttachments(attachments: List<Attachment>): JsonArray = buildJsonArray {
            for (att in attachments) {
                add(
                    buildJsonObject {
                        put("id", att.id)
                        put("name", att.name)
                        put("mimeType", att.mimeType)
                        put("relativePath", att.relativePath)
                        put("source", att.source.name)
                        if (att.metadata.isNotEmpty()) put("metadata", att.metadata)
                    },
                )
            }
        }

        fun parseAttachments(array: JsonArray?): List<Attachment> {
            if (array == null) return emptyList()
            return array.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val mimeType = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val relativePath = obj["relativePath"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sourceRaw = obj["source"]?.jsonPrimitive?.contentOrNull
                val source = AttachmentSource.entries.firstOrNull { it.name.equals(sourceRaw, ignoreCase = true) }
                    ?: AttachmentSource.Chat
                val metadata = (obj["metadata"] as? JsonObject) ?: JsonObject(emptyMap())
                Attachment(
                    id = id,
                    name = name,
                    mimeType = mimeType,
                    relativePath = relativePath,
                    source = source,
                    metadata = metadata,
                )
            }
        }

        fun serializePromptMessages(
            messages: List<PromptMessage>,
            includeIndex: Boolean = false,
        ): JsonArray = buildJsonArray {
            messages.forEachIndexed { idx, m ->
                add(
                    buildJsonObject {
                        if (includeIndex) put("_tellevIndex", idx)
                        put("role", roleToWire(m.role))
                        if (!m.name.isNullOrBlank()) put("name", m.name)
                        put("content", m.content)
                        m.channel?.let { put("channel", it) }
                        m.wireFields?.let { put("wireFields", it) }
                        m.chatMessageId?.let { put("chatMessageId", it) }
                        if (m.attachments.isNotEmpty()) {
                            put("attachments", serializeAttachments(m.attachments))
                        }
                    },
                )
            }
        }

        fun parsePromptMessages(
            array: JsonArray?,
            originalMessages: List<PromptMessage>? = null,
        ): List<PromptMessage> {
            if (array == null) return emptyList()
            return array.mapIndexedNotNull { idx, elem ->
                val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
                val content = obj["content"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                val wireRole = obj["role"]?.jsonPrimitive?.contentOrNull
                val name = obj["name"]?.jsonPrimitive?.contentOrNull
                val origIndex = obj["_tellevIndex"]?.jsonPrimitive?.intOrNull
                val orig = when {
                    origIndex != null -> originalMessages?.getOrNull(origIndex)
                    originalMessages != null && originalMessages.size == array.size -> originalMessages.getOrNull(idx)
                    else -> null
                }
                val role = when {
                    wireRole == null -> orig?.role ?: MessageRole.User
                    orig != null && wireRole == roleToWire(orig.role) -> orig.role
                    else -> wireToRole(wireRole)
                }
                val channel = if ("channel" in obj) {
                    obj["channel"]?.jsonPrimitive?.contentOrNull
                } else {
                    orig?.channel
                }
                val wireFields = if ("wireFields" in obj) {
                    obj["wireFields"] as? JsonObject
                } else {
                    orig?.wireFields
                }
                val chatMessageId = if ("chatMessageId" in obj) {
                    obj["chatMessageId"]?.jsonPrimitive?.intOrNull
                } else {
                    orig?.chatMessageId
                }
                val attachments = if ("attachments" in obj) {
                    parseAttachments(obj["attachments"] as? JsonArray)
                } else {
                    orig?.attachments.orEmpty()
                }
                PromptMessage(
                    role = role,
                    name = name ?: orig?.name,
                    content = content,
                    channel = channel,
                    wireFields = wireFields,
                    chatMessageId = chatMessageId,
                    attachments = attachments,
                )
            }
        }

        fun roleToWire(role: MessageRole): String = when (role) {
            MessageRole.System -> "system"
            MessageRole.User -> "user"
            MessageRole.Assistant, MessageRole.Character -> "assistant"
            MessageRole.Tool -> "tool"
        }

        fun wireToRole(raw: String): MessageRole = when (raw.lowercase()) {
            "system" -> MessageRole.System
            "assistant" -> MessageRole.Assistant
            "character" -> MessageRole.Character
            "tool" -> MessageRole.Tool
            else -> MessageRole.User
        }
    }
}
