package app.tellev.core.plugin.builtin

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.extension.VariableStore
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.memory.MemoryMode
import app.tellev.core.memory.MemoryRecord
import app.tellev.core.memory.MemoryService
import app.tellev.core.model.Attachment
import app.tellev.core.model.CharacterCard
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.capabilities.WECHAT_ID
import app.tellev.core.plugin.capabilities.withIncomingImages
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.model.Persona
import app.tellev.core.plugin.BuiltinNativePlugin
import app.tellev.core.plugin.ContentRegionDeclaration
import app.tellev.core.plugin.PersistedProfileState
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginLifecyclePolicy
import app.tellev.core.plugin.PluginManifest
import app.tellev.core.plugin.PluginManager
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.PluginProfile
import app.tellev.core.plugin.PluginStreamChunk
import app.tellev.core.plugin.PluginUiActionResult
import app.tellev.core.plugin.ServiceDeclaration
import app.tellev.core.plugin.UiSlotContribution
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.ProviderAdapter
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.supportsChatGeneration
import app.tellev.core.quickreply.QuickReplyConfig
import app.tellev.core.quickreply.QuickReplyInsert
import app.tellev.core.quickreply.QuickReplyNode
import app.tellev.core.quickreply.QuickReplyStore
import app.tellev.core.quickreply.QuickReplyTree
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.StDataStore
import app.tellev.core.wechat.WechatComms
import app.tellev.core.plugin.registerModule
import app.tellev.core.plugin.capabilities.syncService
import app.tellev.core.plugin.capabilities.registerPhoneActions
import app.tellev.core.wechat.WechatStore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicReference

/**
 * 宿主向基础业务插件暴露的实时聊天会话快照与受控操作桥。
 * 由 TellevRoot / ChatViewModel 在会话与角色切换时同步更新，即使原生 ChatScreen 被第三方 chat.ui 替换时也持续有效。
 */
class LiveChatStateBridge {
    data class Snapshot(
        val character: CharacterCard? = null,
        val session: ChatSession? = null,
        val isGenerating: Boolean = false,
        val streamingText: String = "",
        val streamingReasoning: String = "",
        val sendMessageHandler: (suspend (text: String) -> Boolean)? = null,
        val stopGenerationHandler: (() -> Unit)? = null,
        val regenerateHandler: ((messageId: String) -> Boolean)? = null,
        val selectCharacterHandler: ((characterId: String) -> Unit)? = null,
        val switchSessionHandler: ((sessionId: String) -> Unit)? = null,
        val createSessionHandler: (() -> Unit)? = null,
        val openQuickReplyHandler: (() -> Unit)? = null,
        val insertDraftHandler: ((text: String) -> Unit)? = null,
        val engineHandler: (suspend (ChatEngineCommand) -> Boolean)? = null,
    )

    internal suspend fun Snapshot.execute(command: ChatEngineCommand): Boolean {
        engineHandler?.let { return it(command) }
        // Legacy embedders expose individual callbacks instead of a command handler.
        return when (command) {
            is ChatEngineCommand.Send -> {
                if (command.attachments.isNotEmpty() || command.role != MessageRole.User || command.editMessageId != null) return false
                sendMessageHandler?.invoke(command.text) == true
            }
            ChatEngineCommand.Stop -> stopGenerationHandler?.invoke() != null
            is ChatEngineCommand.Regenerate -> regenerateHandler?.invoke(command.messageId) == true
            is ChatEngineCommand.SelectCharacter -> selectCharacterHandler?.invoke(command.characterId) != null
            is ChatEngineCommand.SwitchSession -> switchSessionHandler?.invoke(command.sessionId) != null
            ChatEngineCommand.CreateSession -> createSessionHandler?.invoke() != null
            else -> false // Legacy embedders do not implement shared-state commands.
        }
    }

    private val ref = AtomicReference(Snapshot())

    fun current(): Snapshot = ref.get()

    fun update(transform: (Snapshot) -> Snapshot) {
        while (true) {
            val prev = ref.get()
            val next = transform(prev)
            if (ref.compareAndSet(prev, next)) return
        }
    }
}

/**
 * 官方内置插件统一注册入口（过渡期原生适配层）。
 *
 * 硬性约束：
 * - 所有官方插件使用与第三方 JS 插件完全一致的 [PluginManifest]、[PluginHub]、权限、生命周期与替换机制。
 * - 用户可以禁用任何官方功能插件（如快捷回复、记忆、微信）或通过服务连接替换为第三方 JS 插件。
 */
object OfficialBuiltinPlugins {

    private val wireJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun registerAll(
        manager: PluginManager,
        dataStore: StDataStore,
        secretStore: SecretStore,
        providerRegistry: ProviderRegistry,
        rawPromptEngine: PromptEngine,
        extensionSettingsStore: ExtensionSettingsStore,
        variableStore: VariableStore,
        liveChatState: LiveChatStateBridge,
        sharedMediaRunner: MediaGenerationRunner,
        sharedMediaSettingsStore: MediaGenSettingsStore,
        memoryService: MemoryService,
        wechatStore: WechatStore,
        phoneClient: (PluginCallContext) -> WechatComms,
        onWechatPluginActiveChanged: (Boolean) -> Unit = {},
        themeStateProvider: () -> Pair<String, String> = { "SYSTEM" to "DEFAULT" },
        phoneEnabled: () -> Boolean = { true },
    ) {
        // A disabled or recovery-mode plugin will never receive activate/deactivate.
        onWechatPluginActiveChanged(false)
        manager.registerModule(
            PluginPlatformConstants.Services.SOCIAL_WECHAT_SYNC, UiStrings.get(S.plugins_phone_sync),
            setOf(PluginPermission.WECHAT_READ, PluginPermission.WECHAT_WRITE, PluginPermission.CHAT_READ),
        ) { ctx, params ->
            syncService(ctx, params, liveChatState.current().session?.id) { id ->
                val session = dataStore.readChatSession(id)
                phoneClient(ctx).mergeStory(id, session.messages)
            }
        }
        registerChatText(manager)
        registerPhoneActions(manager, wechatStore, liveChatState, phoneEnabled, phoneClient)
        app.tellev.core.memory.registerEmbeddingService(manager, memoryService)
        app.tellev.core.plugin.capabilities.registerPhoneStatus(
            manager, dataStore, wechatStore, liveChatState, phoneEnabled,
        )
        // 1. 系统壳层与界面插件（支持被第三方主界面 / 聊天界面替换）
        manager.registerBuiltinNative(
            simpleServicePlugin(
                id = "tellev.shell",
                name = "官方主界面",
                category = "system",
                description = "Tellev 原生 Jetpack Compose 主壳层与底部导航栏",
                services = listOf(
                    ServiceDeclaration(PluginPlatformConstants.Services.APP_HOME, description = "应用主界面容器"),
                ),
                permissions = listOf(PluginPermission.UI_REGISTER, PluginPermission.EVENTS, PluginPermission.SERVICE_CALL),
            ) { hub ->
                hub.provideService("tellev.shell", PluginPlatformConstants.Services.APP_HOME, "Tellev 原生主界面") { _, _ ->
                    buildJsonObject {
                        put("pluginId", "tellev.shell")
                        put("mode", "compose")
                    }
                }
            },
        )

        manager.registerBuiltinNative(
            simpleServicePlugin(
                id = "tellev.chat-ui",
                name = "官方聊天界面",
                category = "chat",
                description = "Tellev 原生聊天窗口、消息气泡与输入栏",
                services = listOf(
                    ServiceDeclaration(PluginPlatformConstants.Services.CHAT_UI, description = "主聊天用户界面"),
                ),
                requires = listOf(PluginPlatformConstants.Services.CHAT_ENGINE),
                optional = listOf(
                    Services.LLM_GENERATE, Services.IMAGE_GENERATE, Services.MEDIA_GENERATE,
                    Services.QUICK_REPLY_LIST, Services.QUICK_REPLY_SAVE, Services.QUICK_REPLY_EXECUTE,
                    Services.MEMORY_MANAGE, Services.MEMORY_STATUS,
                    Services.CHAT_GESTURE, Services.CARD_LAYOUT, Services.PRESET_LIST, Services.CHAT_SEND,
                ),
                permissions = listOf(PluginPermission.UI_REGISTER, PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE,
                    PluginPermission.STORAGE, PluginPermission.EVENTS, PluginPermission.SERVICE_CALL, PluginPermission.MEDIA,
                    PluginPermission.LLM_INVOKE, PluginPermission.NETWORK, PluginPermission.CHARACTER_READ,
                    PluginPermission.PRESET_READ, PluginPermission.PRESET_WRITE, PluginPermission.PERSONA_MANAGE),
            ) { hub ->
                hub.provideService("tellev.chat-ui", PluginPlatformConstants.Services.CHAT_UI, "Tellev 原生聊天界面") { _, _ ->
                    buildJsonObject {
                        put("pluginId", "tellev.chat-ui")
                        put("mode", "compose")
                    }
                }
            },
        )

        manager.registerBuiltinNative(
            simpleServicePlugin(
                id = "tellev.chat-engine",
                name = "官方聊天引擎",
                category = "chat",
                description = "协调消息发送、流式生成、重生成与事件派发的核心聊天引擎",
                services = listOf(
                    ServiceDeclaration(PluginPlatformConstants.Services.CHAT_ENGINE, description = "聊天生成协调引擎"),
                ),
                requires = listOf(PluginPlatformConstants.Services.PROMPT_BUILD, PluginPlatformConstants.Services.LLM_GENERATE),
                optional = listOf(
                    Services.CHAT_TEXT,
                    Services.MEMORY_MANAGE, Services.MEMORY_STATUS, Services.MEMORY_RETRIEVE, Services.MEMORY_RECORD,
                ),
                permissions = listOf(
                    PluginPermission.CHAT_READ,
                    PluginPermission.CHAT_WRITE,
                    PluginPermission.LLM_INVOKE,
                    PluginPermission.NETWORK, PluginPermission.SETTINGS_READ,
                    PluginPermission.MEDIA, PluginPermission.PRESET_READ, PluginPermission.PRESET_WRITE,
                    PluginPermission.PERSONA_MANAGE,
                    PluginPermission.WORLDBOOK_READ, PluginPermission.CHARACTER_READ,
                    PluginPermission.PROMPT_MODIFY,
                    PluginPermission.EVENTS,
                    PluginPermission.SERVICE_CALL,
                ),
            ) { hub ->
                hub.provideService("tellev.chat-engine", PluginPlatformConstants.Services.CHAT_ENGINE, "官方聊天引擎（状态查询、发送、停止、重生成与会话切换）") { ctx, params ->
                    val snap = liveChatState.current()
                    if ("action" in params && !(params["action"] as? JsonPrimitive)?.content.equals("status", ignoreCase = true)) {
                        ChatEngineCommand.execute(hub, liveChatState, ctx, params)
                    } else buildJsonObject {
                        put("engine", "tellev.chat-engine")
                        put("active", snap.session != null)
                        put("sessionId", snap.session?.id.orEmpty())
                        put("characterId", snap.character?.id.orEmpty())
                        put("characterName", snap.character?.name.orEmpty())
                        put("messageCount", snap.session?.messages?.size ?: 0)
                        put("isGenerating", snap.isGenerating)
                        put("streamingText", snap.streamingText)
                        put("streamingReasoning", snap.streamingReasoning)
                    }
                }
            },
        )

        manager.registerBuiltinNative(
            simpleServicePlugin(
                id = "tellev.prompt-engine",
                name = "官方酒馆提示词引擎",
                category = "chat",
                description = "完整 SillyTavern 宏、世界书、预设顺序、EJS 模板、正则与 Token 预算提示词引擎",
                services = listOf(
                    ServiceDeclaration(PluginPlatformConstants.Services.PROMPT_BUILD, description = "完整酒馆提示词组装服务"),
                ),
                permissions = listOf(
                    PluginPermission.PROMPT_MODIFY, PluginPermission.CHARACTER_READ, PluginPermission.CHAT_READ,
                    PluginPermission.WORLDBOOK_READ, PluginPermission.PRESET_READ, PluginPermission.PERSONA_MANAGE,
                    PluginPermission.MEDIA, PluginPermission.SETTINGS_READ, PluginPermission.SERVICE_CALL,
                ),
            ) { hub ->
                hub.provideService("tellev.prompt-engine", PluginPlatformConstants.Services.PROMPT_BUILD, "官方酒馆提示词引擎") { callCtx, params ->
                    // This native builder may resolve a persona, card, world book and session from disk.
                    for (permission in listOf(PluginPermission.CHARACTER_READ, PluginPermission.CHAT_READ)) {
                        hub.permissionStore.requireCallChainPermission(callCtx.callerPluginId, callCtx.callerChain, permission)
                        hub.permissionStore.requirePermission("tellev.prompt-engine", permission)
                    }
                    fun permitted(permission: PluginPermission) =
                        hub.permissionStore.isGranted("tellev.prompt-engine", permission) &&
                            (callCtx.callerChain + callCtx.callerPluginId).all { hub.permissionStore.isGranted(it, permission) }
                    val booksAllowed = permitted(PluginPermission.WORLDBOOK_READ)
                    val supplied = PromptInputs.character(params, booksAllowed)
                    val characterId = params["characterId"]?.jsonPrimitive?.contentOrNull
                    val charObj = params["character"] as? JsonObject
                    val selectedCharacter: CharacterCard = when {
                        supplied != null -> supplied
                        !characterId.isNullOrBlank() -> runCatching { dataStore.readCharacter(characterId) }.getOrNull()
                        charObj != null -> CharacterCard(
                            id = charObj["id"]?.jsonPrimitive?.contentOrNull ?: "rpc-char",
                            name = charObj["name"]?.jsonPrimitive?.contentOrNull ?: "Character",
                            description = charObj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            personality = charObj["personality"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            scenario = charObj["scenario"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            systemPrompt = charObj["systemPrompt"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        )
                        else -> liveChatState.current().character
                    } ?: CharacterCard(id = "default", name = "Character")

                    val character = if (booksAllowed) selectedCharacter else selectedCharacter.copy(characterBook = null)
                    val personaObj = params["persona"] as? JsonObject
                    val persona = if (personaObj != null) {
                        Persona(
                            id = personaObj["id"]?.jsonPrimitive?.contentOrNull ?: "rpc-persona",
                            name = personaObj["name"]?.jsonPrimitive?.contentOrNull ?: "User",
                            description = personaObj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        )
                    } else if (permitted(PluginPermission.PERSONA_MANAGE)) {
                        runCatching { dataStore.listPersonas().firstOrNull() }.getOrNull()
                    } else null

                    hub.withIncomingImages(callCtx.callerPluginId, params) { images ->
                        val sessionId = callCtx.sessionId ?: params["sessionId"]?.jsonPrimitive?.contentOrNull
                        val rawMsgs = params["messages"] as? JsonArray
                        fun messages(array: JsonArray): List<ChatMessage> =
                            array.mapIndexedNotNull { idx, elem ->
                                val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
                                val content = obj["content"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                                val role = PluginAwarePromptEngine.wireToRole(obj["role"]?.jsonPrimitive?.contentOrNull ?: "user")
                                ChatMessage(
                                    id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "rpc-msg-$idx",
                                    role = role,
                                    name = obj["name"]?.jsonPrimitive?.contentOrNull ?: if (role == MessageRole.User) (persona?.name ?: "User") else character.name,
                                    content = content,
                                    createdAtMillis = (obj["createdAtMillis"] as? JsonPrimitive)?.longOrNull ?: idx.toLong(),
                                    isHidden = (obj["isHidden"] as? JsonPrimitive)?.booleanOrNull == true,
                                    swipeIndex = (obj["swipeIndex"] as? JsonPrimitive)?.intOrNull ?: 0,
                                    attachments = PluginAwarePromptEngine.parseAttachments(obj["attachments"] as? JsonArray, images),
                                )
                            }
                        val historyMessages = if (rawMsgs != null) {
                            messages(rawMsgs)
                        } else if (!sessionId.isNullOrBlank()) {
                            runCatching { dataStore.readChatSession(sessionId)?.messages }.getOrNull().orEmpty()
                        } else {
                            emptyList()
                        }

                        val requestedBookIds = (params["worldBookIds"] as? JsonArray)
                            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                            ?.toSet()
                        val includeWorldBooks = params["includeWorldBooks"]?.jsonPrimitive?.booleanOrNull ?: true
                        val snapshotBooks = PromptInputs.books(params)
                        val worldBooks = if (!includeWorldBooks || !booksAllowed) {
                            emptyList()
                        } else if (snapshotBooks != null) {
                            snapshotBooks
                        } else {
                            val allBooks = runCatching { dataStore.listWorldBooks() }.getOrDefault(emptyList())
                            val matched = if (!requestedBookIds.isNullOrEmpty()) {
                                allBooks.filter { it.id in requestedBookIds }
                            } else {
                                allBooks.filter { book -> book.id == StDataStore.embeddedCharacterBookId(character.id) }
                            }
                            (matched + listOfNotNull(character.characterBook)).distinctBy { it.id }
                        }

                        val providerType = params["providerType"]?.jsonPrimitive?.contentOrNull ?: "openai-compatible"
                        val presetId = params["presetId"]?.jsonPrimitive?.contentOrNull
                        val presetObj = params["preset"] as? JsonObject
                        val basePreset = when {
                            !permitted(PluginPermission.PRESET_READ) -> null
                            "presetData" in params -> PromptInputs.preset(params)
                            !presetId.isNullOrBlank() -> runCatching {
                                dataStore.listPresets().firstOrNull { it.id == presetId }
                            }.getOrNull()
                            else -> runCatching { dataStore.listPresets().firstOrNull() }.getOrNull()
                        } ?: GenerationPreset(id = "rpc-default", name = "Default", providerType = providerType)
                        val effectivePreset = if (presetObj != null) {
                            basePreset.copy(
                                name = presetObj["name"]?.jsonPrimitive?.contentOrNull ?: basePreset.name,
                                temperature = presetObj["temperature"]?.jsonPrimitive?.doubleOrNull ?: basePreset.temperature,
                                maxTokens = presetObj["maxTokens"]?.jsonPrimitive?.intOrNull ?: basePreset.maxTokens,
                                maxContextTokens = presetObj["maxContextTokens"]?.jsonPrimitive?.intOrNull ?: basePreset.maxContextTokens,
                            )
                        } else {
                            basePreset
                        }

                        val userInput = params["userInput"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val metadataObj = buildJsonObject {
                            (params["metadata"] as? JsonObject)?.forEach { (k, v) -> put(k, v) }
                            params["continuousChatHistory"]?.let { put("continuousChatHistory", it) }
                            if (!sessionId.isNullOrBlank()) {
                                put("sessionId", sessionId)
                                put("chatId", sessionId)
                            }
                        }
                        val buildReq = PromptBuildRequest(
                            character = character,
                            persona = persona,
                            messages = historyMessages,
                            worldBooks = worldBooks,
                            preset = effectivePreset,
                            userInput = userInput,
                            providerType = providerType,
                            metadata = metadataObj,
                            quietPrompt = (params["quietPrompt"] as? JsonPrimitive)?.contentOrNull,
                            supportingCharacters = PromptInputs.supporting(params, booksAllowed),
                            macroMessages = (params["macroMessages"] as? JsonArray)?.let(::messages),
                            inputAlreadyInHistory = (params["inputAlreadyInHistory"] as? JsonPrimitive)?.booleanOrNull == true,
                            globalRegexScripts = params["globalRegexScripts"] as? JsonArray ?: JsonArray(emptyList()),
                            attachments = PluginAwarePromptEngine.parseAttachments(params["attachments"] as? JsonArray, images),
                        )
                        val built = withContext(Dispatchers.Default) { rawPromptEngine.build(buildReq) }
                        buildJsonObject {
                            put("provider", "tellev.prompt-engine")
                            put("messages", PluginAwarePromptEngine.serializePromptMessages(
                                built.messages, handles = images.entries.associate { (handle, file) -> file.id to handle },
                            ))
                            put("stop", buildJsonArray { built.stop.forEach { add(JsonPrimitive(it)) } })
                            built.maxTokens?.let { put("maxTokens", it) }
                            built.tailPrompt?.let { put("tailPrompt", it) }
                            put(
                                "diagnostics",
                                buildJsonObject {
                                    put(
                                        "activatedWorldEntryIds",
                                        buildJsonArray {
                                            built.diagnostics.activatedWorldEntryIds.forEach { add(JsonPrimitive(it)) }
                                        },
                                    )
                                    built.diagnostics.estimatedTokenCount?.let { put("estimatedTokenCount", it) }
                                    put(
                                        "warnings",
                                        buildJsonArray {
                                            built.diagnostics.warnings.forEach { add(JsonPrimitive(it)) }
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            },
        )

        // 2. 基础业务服务插件（供任意授权的第三方插件读取角色、会话、历史、世界书与变量）
        manager.registerBuiltinNative(
            simpleServicePlugin(
                id = "tellev.character",
                name = "角色卡服务",
                category = "core",
                description = "管理 SillyTavern 角色卡元数据与当前活跃角色查询",
                services = listOf(
                    ServiceDeclaration(PluginPlatformConstants.Services.CHARACTER_CURRENT, description = "查询当前选中角色"),
                    ServiceDeclaration(PluginPlatformConstants.Services.CHARACTER_LIST, description = "列出全部角色卡"),
                ),
                permissions = listOf(PluginPermission.CHARACTER_READ, PluginPermission.STORAGE, PluginPermission.SERVICE_CALL),
            ) { hub ->
                hub.provideService("tellev.character", PluginPlatformConstants.Services.CHARACTER_CURRENT, "读取当前活跃角色") { ctx, _ ->
                    val snapshot = liveChatState.current()
                    val card = snapshot.character?.takeIf { ctx.sessionId == null || snapshot.session?.id == ctx.sessionId }
                    if (card == null) {
                        buildJsonObject { put("active", false) }
                    } else {
                        buildJsonObject {
                            put("active", true)
                            put("id", card.id)
                            put("name", card.name)
                            put("description", card.description)
                            put("personality", card.personality)
                            put("scenario", card.scenario)
                            put("firstMessage", card.firstMessage)
                        }
                    }
                }
                hub.provideService("tellev.character", PluginPlatformConstants.Services.CHARACTER_LIST, "列出已导入角色卡") { _, _ ->
                    val cards = dataStore.listCharacters()
                    buildJsonObject {
                        put(
                            "characters",
                            buildJsonArray {
                                for (c in cards) {
                                    add(
                                        buildJsonObject {
                                            put("id", c.id)
                                            put("name", c.name)
                                            put("tags", c.tags.joinToString(","))
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
            },
        )

        manager.registerBuiltinNative(
            simpleServicePlugin(
                id = "tellev.session",
                name = "会话与聊天记录服务",
                category = "core",
                description = "提供当前会话查询、分页聊天记录读取与受控消息发送接口",
                services = listOf(
                    ServiceDeclaration(PluginPlatformConstants.Services.CHAT_SESSION_CURRENT, description = "查询当前聊天会话"),
                    ServiceDeclaration(PluginPlatformConstants.Services.CHAT_HISTORY, description = "按页读取聊天历史"),
                    ServiceDeclaration(PluginPlatformConstants.Services.CHAT_SEND, description = "向当前会话发送消息"),
                ),
                optional = listOf(Services.CHAT_ENGINE),
                permissions = listOf(PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE, PluginPermission.EVENTS, PluginPermission.SERVICE_CALL),
            ) { hub ->
                hub.provideService("tellev.session", PluginPlatformConstants.Services.CHAT_SESSION_CURRENT, "获取当前会话信息") { ctx, _ ->
                    val snap = liveChatState.current()
                    val session = snap.session?.takeIf { ctx.sessionId == null || it.id == ctx.sessionId }
                    if (session == null) {
                        buildJsonObject {
                            put("active", false)
                            put("isGenerating", ctx.sessionId == null && snap.isGenerating)
                        }
                    } else {
                        buildJsonObject {
                            put("active", true)
                            put("id", session.id)
                            put("characterId", session.characterId)
                            put("characterName", snap.character?.name.orEmpty())
                            put("title", session.title)
                            put("messageCount", session.messages.size)
                            put("isGenerating", snap.isGenerating)
                            put("streamingText", snap.streamingText)
                            put("streamingReasoning", snap.streamingReasoning)
                        }
                    }
                }
                hub.provideService("tellev.session", PluginPlatformConstants.Services.CHAT_HISTORY, "分页读取聊天消息") { ctx, params ->
                    val limit = (params["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 200)
                    val offset = (params["offset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
                    val requestedSessionId = ctx.sessionId ?: params["sessionId"]?.jsonPrimitive?.contentOrNull
                    val session = if (!requestedSessionId.isNullOrBlank()) {
                        try {
                            dataStore.readChatSession(requestedSessionId)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: IllegalStateException) {
                            null
                        }
                    } else {
                        liveChatState.current().session
                    }
                    val all = session?.messages.orEmpty()
                    val end = (all.size - offset).coerceAtLeast(0)
                    val start = (end - limit).coerceAtLeast(0)
                    val slice = if (start < end) all.subList(start, end) else emptyList()
                    buildJsonObject {
                        put("sessionId", session?.id.orEmpty())
                        put("total", all.size)
                        put("hasMore", start > 0)
                        put(
                            "messages",
                            buildJsonArray {
                                for (m in slice) {
                                    add(
                                        buildJsonObject {
                                            put("id", m.id)
                                            put("role", PluginAwarePromptEngine.roleToWire(m.role))
                                            put("name", m.name)
                                            put("content", m.content)
                                            put("createdAtMillis", m.createdAtMillis)
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
                hub.provideService("tellev.session", PluginPlatformConstants.Services.CHAT_SEND, "在当前会话中发送用户消息") { ctx, params ->
                    ChatEngineCommand.relaySend(hub, ctx, params, liveChatState.current().session?.id, "tellev.session")
                }
            },
        )

        manager.registerBuiltinNative(
            simpleServicePlugin(
                id = "tellev.worldbook",
                name = "世界书服务",
                category = "core",
                description = "管理世界书与条目的查询和激活",
                services = listOf(ServiceDeclaration(PluginPlatformConstants.Services.WORLDBOOK_LIST, description = "列出世界书")),
                permissions = listOf(PluginPermission.WORLDBOOK_READ, PluginPermission.STORAGE, PluginPermission.SERVICE_CALL),
            ) { hub ->
                hub.provideService("tellev.worldbook", PluginPlatformConstants.Services.WORLDBOOK_LIST, "列出世界书") { _, _ ->
                    val books = dataStore.listWorldBooks()
                    buildJsonObject {
                        put(
                            "worldBooks",
                            buildJsonArray {
                                for (b in books) {
                                    add(buildJsonObject {
                                        put("id", b.id)
                                        put("name", b.name)
                                        put("entryCount", b.entries.size)
                                    })
                                }
                            },
                        )
                    }
                }
            },
        )

        manager.registerBuiltinNative(
            simpleServicePlugin(
                id = "tellev.variables",
                name = "变量服务",
                category = "core",
                description = "共享全局与局部酒馆变量读写",
                services = listOf(
                    ServiceDeclaration(PluginPlatformConstants.Services.VARIABLES_GET, description = "读取全局变量"),
                    ServiceDeclaration(PluginPlatformConstants.Services.VARIABLES_SET, description = "写入全局变量"),
                ),
                permissions = listOf(PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE, PluginPermission.STORAGE, PluginPermission.SERVICE_CALL),
            ) { hub ->
                for (service in listOf(Services.VARIABLES_GET, Services.VARIABLES_SET)) {
                    val title = if (service == Services.VARIABLES_GET) "读取全局变量" else "写入全局变量"
                    hub.provideService("tellev.variables", service, title) { _, params ->
                        app.tellev.core.extension.variableResult(variableStore, service, params)
                    }
                }
            },
        )

        // 3. 完整业务插件化迁移的官方功能：快捷回复 (tellev.quick-reply)
        val quickReplyStore = QuickReplyStore(extensionSettingsStore)
        manager.registerBuiltinNative(
            object : BuiltinNativePlugin {
                override val manifest = PluginManifest(
                    id = "tellev.quick-reply",
                    name = "快捷回复",
                    version = "1.0.0",
                    author = "Tellev Team",
                    description = "聊天输入栏快捷回复菜单与短语模板（完整经由 PluginHub 提供 list/save/execute 服务，可禁用或被第三方 JS 插件替换）",
                    official = true,
                    category = "feature",
                    provides = listOf(
                        PluginPlatformConstants.Services.QUICK_REPLY_LIST,
                        PluginPlatformConstants.Services.QUICK_REPLY_SAVE,
                        PluginPlatformConstants.Services.QUICK_REPLY_EXECUTE,
                    ),
                    uiContributions = listOf(
                        UiSlotContribution(
                            id = "quick-reply.open",
                            slot = PluginPlatformConstants.Slots.CHAT_INPUT_TOOLS,
                            type = "button",
                            label = "快捷回复",
                            icon = "bolt",
                            order = 10,
                            action = "invoke_action",
                            target = "quick-reply.open",
                            description = "打开官方快捷回复面板",
                        ),
                    ),
                    permissions = listOf(PluginPermission.STORAGE, PluginPermission.CHAT_WRITE, PluginPermission.UI_REGISTER, PluginPermission.EVENTS, PluginPermission.SERVICE_CALL),
                )

                override suspend fun activate(hub: PluginHub) {
                    hub.provideService(manifest.id, PluginPlatformConstants.Services.QUICK_REPLY_LIST, "列出快捷回复配置与菜单树") { _, _ ->
                        val cfg = quickReplyStore.load()
                        buildJsonObject {
                            put("provider", manifest.id)
                            put("enabled", cfg.enabled)
                            put("editable", true)
                            put("count", cfg.root.size)
                            put("root", wireJson.encodeToJsonElement(cfg.root))
                            put(
                                "items",
                                buildJsonArray {
                                    for (node in cfg.root) {
                                        add(
                                            buildJsonObject {
                                                put("id", node.id)
                                                put("name", node.name)
                                                put("label", node.name)
                                                put("content", node.fixedContent)
                                                put("fixedContent", node.fixedContent)
                                                put("folder", node.folder)
                                                put("promptInput", node.promptInput)
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    }
                    hub.provideService(manifest.id, PluginPlatformConstants.Services.QUICK_REPLY_SAVE, "保存快捷回复配置树") { _, params ->
                        val current = quickReplyStore.load()
                        val enabled = params["enabled"]?.jsonPrimitive?.booleanOrNull ?: current.enabled
                        val rootArr = params["root"] as? JsonArray
                        val rootNodes = if (rootArr != null) {
                            rootArr.mapNotNull { elem ->
                                runCatching { wireJson.decodeFromJsonElement(QuickReplyNode.serializer(), elem) }.getOrNull()
                            }
                        } else {
                            current.root
                        }
                        val next = QuickReplyConfig(enabled = enabled, root = rootNodes)
                        quickReplyStore.save(next)
                        hub.emit(
                            sourcePluginId = manifest.id,
                            eventName = PluginPlatformConstants.Events.CONFIG_CHANGED,
                            payload = buildJsonObject {
                                put("pluginId", manifest.id)
                                put("key", "quickreply")
                                put("domain", "quickreply")
                            },
                        )
                        buildJsonObject {
                            put("saved", true)
                            put("count", next.root.size)
                        }
                    }
                    hub.provideService(manifest.id, PluginPlatformConstants.Services.QUICK_REPLY_EXECUTE, "执行快捷回复并生成待插入文本") { _, params ->
                        val nodeId = params["nodeId"]?.jsonPrimitive?.contentOrNull
                            ?: params["id"]?.jsonPrimitive?.contentOrNull
                        val userInput = params["userInput"]?.jsonPrimitive?.contentOrNull
                        val applyToDraft = params["applyToDraft"] == JsonPrimitive(true)
                        val resolvedNode = if (!nodeId.isNullOrBlank()) {
                            QuickReplyTree.find(quickReplyStore.load().root, nodeId)
                        } else {
                            null
                        }
                        val fixed = params["text"]?.jsonPrimitive?.contentOrNull
                            ?: params["fixedContent"]?.jsonPrimitive?.contentOrNull
                            ?: resolvedNode?.fixedContent.orEmpty()
                        val isPrompt = params["promptInput"]?.jsonPrimitive?.booleanOrNull
                            ?: resolvedNode?.promptInput == true
                        val outputText = if (isPrompt && userInput != null) {
                            QuickReplyInsert.buildPromptResult(fixed, userInput)
                        } else {
                            fixed
                        }
                        if (applyToDraft && outputText.isNotBlank()) {
                            liveChatState.current().insertDraftHandler?.invoke(outputText)
                        }
                        buildJsonObject {
                            put("handled", outputText.isNotBlank())
                            put("inserted", outputText.isNotBlank())
                            put("insertText", outputText)
                        }
                    }
                    hub.registerUiActionHandler(manifest.id) { actionId, _ ->
                        if (actionId == "quick-reply.open") {
                            liveChatState.current().openQuickReplyHandler?.invoke()
                            PluginUiActionResult(handled = true)
                        } else {
                            PluginUiActionResult(handled = false)
                        }
                    }
                }
            },
        )

        // 4. 长期记忆插件 (tellev.memory) —— 完整业务经由 PluginHub，后台整理任务归属自身 PluginScope，禁用即停！
        manager.registerBuiltinNative(
            object : BuiltinNativePlugin {
                private val idleFlush = MemoryFlush()

                override val manifest = PluginManifest(
                    id = "tellev.memory",
                    name = "长期记忆",
                    version = "1.0.0",
                    author = "Tellev Team",
                    description = "会话级长期记忆摘要提取、检索与正文上下文注入（完全经由中枢调用，禁用后后台任务立即取消，可被第三方记忆插件替换）",
                    official = true,
                    category = "feature",
                    provides = listOf(
                        PluginPlatformConstants.Services.MEMORY_RETRIEVE,
                        PluginPlatformConstants.Services.MEMORY_RECORD,
                        PluginPlatformConstants.Services.MEMORY_STATUS,
                        PluginPlatformConstants.Services.MEMORY_MANAGE,
                    ),
                    optional = listOf(Services.LLM_GENERATE, Services.MEMORY_EMBED),
                    listens = listOf(PluginPlatformConstants.Events.CHAT_SESSION_DELETED),
                    permissions = listOf(
                        PluginPermission.CHAT_READ,
                        PluginPermission.CHAT_WRITE,
                        PluginPermission.PROMPT_MODIFY,
                        PluginPermission.LLM_INVOKE,
                        PluginPermission.NETWORK,
                        PluginPermission.STORAGE,
                        PluginPermission.EVENTS,
                        PluginPermission.SERVICE_CALL,
                    ),
                )

                private fun serializeMemoryRecord(record: MemoryRecord): JsonObject = buildJsonObject {
                    put("id", record.id)
                    put("kind", record.kind)
                    put("text", record.text)
                    put("subject", record.subject)
                    put("tags", buildJsonArray { record.tags.forEach { add(JsonPrimitive(it)) } })
                    put("sourceIds", buildJsonArray { record.sourceIds.forEach { add(JsonPrimitive(it)) } })
                    put("importance", record.importance)
                    put("active", record.active)
                    put("manual", record.manual)
                    put("createdAtMillis", record.createdAtMillis)
                }

                private suspend fun buildStatusJson(sessionId: String): JsonObject {
                    val document = if (sessionId.isNotBlank()) runCatching { memoryService.snapshot(sessionId) }.getOrNull() else null
                    val settings = runCatching { memoryService.settings.read() }.getOrNull()
                    return buildJsonObject {
                        put("provider", manifest.id)
                        put("sessionId", sessionId)
                        put("enabled", settings?.enabled == true)
                        put("vectorEnabled", settings?.vectorEnabled == true)
                        put("needsRebuild", document?.needsRebuild == true)
                        val status = document?.error ?: document?.stage
                        if (!status.isNullOrBlank()) put("status", status)
                        put(
                            "records",
                            buildJsonArray {
                                document?.records.orEmpty().forEach { add(serializeMemoryRecord(it)) }
                            },
                        )
                    }
                }

                override suspend fun activate(hub: PluginHub) {
                    val pluginScope = hub.scopeFor(manifest.id).coroutineScope

                    hub.provideService(manifest.id, PluginPlatformConstants.Services.MEMORY_RETRIEVE, "检索会话相关长期记忆") { ctx, params ->
                        val sessionId = ctx.sessionId ?: params["sessionId"]?.jsonPrimitive?.contentOrNull
                            ?: liveChatState.current().session?.id.orEmpty()
                        val query = params["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val recentIds = (params["recentMessageIds"] as? JsonArray)
                            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                            ?.toSet()
                        val session = if (sessionId.isNotBlank()) runCatching { dataStore.readChatSession(sessionId) }.getOrNull() else null
                        val contextText = if (session != null) {
                            val ids = recentIds ?: session.messages.takeLast(8).map { it.id }.toSet()
                            memoryService.context(session, query, ids)
                        } else {
                            ""
                        }
                        buildJsonObject {
                            put("provider", manifest.id)
                            put("sessionId", sessionId)
                            put("context", contextText)
                        }
                    }

                    hub.provideService(manifest.id, PluginPlatformConstants.Services.MEMORY_RECORD, "整理并记录会话长期记忆") { ctx, params ->
                        val sessionId = ctx.sessionId ?: params["sessionId"]?.jsonPrimitive?.contentOrNull
                            ?: liveChatState.current().session?.id.orEmpty()
                        if (sessionId.isBlank()) {
                            return@provideService buildJsonObject { put("processed", false) }
                        }
                        val flushIdle = params["flushIdle"]?.jsonPrimitive?.booleanOrNull == true
                        val rebuild = params["rebuild"]?.jsonPrimitive?.booleanOrNull == true
                        val force = params["force"]?.jsonPrimitive?.booleanOrNull == true
                        val scheduleIdleFlush = params["scheduleIdleFlush"]?.jsonPrimitive?.booleanOrNull == true

                        var lastStage: String? = null
                        memoryService.processPending(
                            sessionId = sessionId,
                            flushIdle = flushIdle,
                            rebuild = rebuild,
                            force = force,
                        ) { stage ->
                            lastStage = stage
                            ctx.reportProgress?.invoke(stage)
                        }

                        if (scheduleIdleFlush) idleFlush.schedule(pluginScope, hub, manifest.id, ctx, sessionId)

                        val status = buildStatusJson(sessionId)
                        buildJsonObject {
                            put("provider", manifest.id)
                            put("processed", true)
                            put("sessionId", sessionId)
                            (lastStage ?: status["status"]?.jsonPrimitive?.contentOrNull)?.let { put("status", it) }
                            put("needsRebuild", status["needsRebuild"]?.jsonPrimitive?.booleanOrNull == true)
                            status["records"]?.let { put("records", it) }
                        }
                    }

                    hub.provideService(manifest.id, PluginPlatformConstants.Services.MEMORY_STATUS, "读取会话长期记忆状态与记录") { ctx, params ->
                        val sessionId = ctx.sessionId ?: params["sessionId"]?.jsonPrimitive?.contentOrNull
                            ?: liveChatState.current().session?.id.orEmpty()
                        buildStatusJson(sessionId)
                    }

                    hub.provideService(manifest.id, PluginPlatformConstants.Services.MEMORY_MANAGE, "管理会话长期记忆（初始化/重建/重试/纠错/向量）") { ctx, params ->
                        val action = params["action"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                        val sessionId = ctx.sessionId ?: params["sessionId"]?.jsonPrimitive?.contentOrNull
                            ?: liveChatState.current().session?.id.orEmpty()
                        if (sessionId.isBlank()) throw PluginException("INVALID_PARAMS", "sessionId 不能为空")
                        var lastStage: String? = null
                        val progress: (String) -> Unit = { stage ->
                            lastStage = stage
                            ctx.reportProgress?.invoke(stage)
                        }
                        when (action) {
                            "initialize" -> {
                                val modeName = params["mode"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                val mode = runCatching { MemoryMode.valueOf(modeName) }.getOrNull()
                                    ?: throw PluginException("INVALID_PARAMS", "无效记忆模式: $modeName")
                                val session = dataStore.readChatSession(sessionId)
                                    ?: throw PluginException("SESSION_NOT_FOUND", "会话不存在: $sessionId")
                                if (MemoryMode.of(session) != mode) throw PluginException("CONFLICT", "mode")
                                if (mode != MemoryMode.NONE) memoryService.initialize(session, mode)
                            }
                            "rebuild" -> memoryService.processPending(sessionId, flushIdle = true, rebuild = true, progress = progress)
                            "retry" -> memoryService.processPending(sessionId, force = true, progress = progress)
                            "resume" -> memoryService.processPending(sessionId, flushIdle = true, progress = progress)
                            "correct" -> {
                                val recordId = params["recordId"]?.jsonPrimitive?.contentOrNull
                                    ?: throw PluginException("INVALID_PARAMS", "recordId 不能为空")
                                val text = params["text"]?.jsonPrimitive?.contentOrNull
                                memoryService.correct(sessionId, recordId, text)
                            }
                            "add" -> {
                                val text = (params["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                                    ?.trim()?.takeIf { it.isNotEmpty() } ?: throw PluginException("INVALID_PARAMS", "text")
                                val subject = (params["subject"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                                memoryService.manualChange(sessionId, text, subject)
                            }
                            "clear" -> {
                                if (params["confirm"] != JsonPrimitive(true)) throw PluginException("CONFIRMATION_REQUIRED", "confirm")
                                memoryService.manualChange(sessionId, null)
                            }
                            "rebuild_vectors" -> memoryService.rebuildVectors(sessionId, progress)
                            else -> throw PluginException("INVALID_ACTION", "不支持的记忆管理动作: $action")
                        }
                        val status = buildStatusJson(sessionId)
                        buildJsonObject {
                            put("ok", true)
                            put("provider", manifest.id)
                            put("sessionId", sessionId)
                            (lastStage ?: status["status"]?.jsonPrimitive?.contentOrNull)?.let { put("status", it) }
                            put("enabled", status["enabled"]?.jsonPrimitive?.booleanOrNull == true)
                            put("vectorEnabled", status["vectorEnabled"]?.jsonPrimitive?.booleanOrNull == true)
                            put("needsRebuild", status["needsRebuild"]?.jsonPrimitive?.booleanOrNull == true)
                            status["records"]?.let { put("records", it) }
                        }
                    }

                    hub.on(manifest.id, PluginPlatformConstants.Events.CHAT_SESSION_DELETED, "tellev.memory:session-del") { ev ->
                        val deletedId = ev.payload["sessionId"]?.jsonPrimitive?.contentOrNull
                        if (!deletedId.isNullOrBlank()) {
                            idleFlush.cancel(deletedId)
                        }
                    }
                }

                override suspend fun deactivate(hub: PluginHub) {
                    idleFlush.close()
                }
            },
        )

        // 5. 共享媒体生成插件 (tellev.media)
        manager.registerBuiltinNative(
            object : BuiltinNativePlugin {
                override val manifest = PluginManifest(
                    id = "tellev.media",
                    name = "媒体生成引擎",
                    version = "1.0.0",
                    author = "Tellev Team",
                    description = "统一媒体生成服务（ComfyUI / NovelAI 图片与视频），供正文与微信及第三方插件共享调用",
                    official = true,
                    category = "feature",
                    provides = listOf(
                        PluginPlatformConstants.Services.IMAGE_GENERATE,
                        PluginPlatformConstants.Services.MEDIA_GENERATE,
                    ),
                    contentRegions = listOf(
                        ContentRegionDeclaration(
                            id = "media.image-tag",
                            tag = "image",
                            openPattern = "\\[image\\]",
                            closePattern = "\\[/image\\]",
                            exclusive = false,
                            priority = 50,
                            description = "正文生图标签",
                        ),
                    ),
                    permissions = listOf(PluginPermission.MEDIA, PluginPermission.NETWORK, PluginPermission.STORAGE, PluginPermission.SERVICE_CALL),
                )

                override suspend fun activate(hub: PluginHub) {
                    hub.provideService(manifest.id, PluginPlatformConstants.Services.IMAGE_GENERATE, "生成图片并返回授权资源句柄") { ctx, params ->
                        val prompt = params["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (prompt.isBlank()) throw PluginException("INVALID_PARAMS", "prompt 不能为空")
                        val settings = sharedMediaSettingsStore.load()
                        if (!settings.enabled) {
                            throw PluginException("MEDIA_DISABLED", "媒体生成总开关未开启")
                        }
                        val mediaType = params["mediaType"]?.jsonPrimitive?.contentOrNull?.ifBlank { null } ?: settings.mediaType
                        val generated = sharedMediaRunner.generate(
                            modifiedPrompt = prompt,
                            mediaType = mediaType,
                        )
                        val rel = generated.relativePath
                        val full = dataStore.layout.root.resolve(rel)
                        val handle = if (java.nio.file.Files.isRegularFile(full)) {
                            hub.resourceRegistry.registerExistingFile(
                                ownerPluginId = manifest.id,
                                file = full,
                                mimeType = if (generated.format.equals("mp4", true)) "video/mp4" else "image/png",
                                allowedReaders = setOf(manifest.id, ctx.callerPluginId),
                            ).handle
                        } else {
                            ""
                        }
                        buildJsonObject {
                            put("relativePath", rel)
                            put("resourceHandle", handle)
                            put("format", generated.format)
                        }
                    }
                    hub.provideService(manifest.id, PluginPlatformConstants.Services.MEDIA_GENERATE, "通用媒体生成") { ctx, params ->
                        hub.call(ctx.callerPluginId, PluginPlatformConstants.Services.IMAGE_GENERATE, params, ctx.sessionId, ctx.callChain, ctx.callerChain)
                    }
                }
            },
        )

        // 6. 微信模拟插件 (tellev.wechat) —— 保留全部原有微信能力，同时通过通用内容归属与事件总线解耦
        manager.registerBuiltinNative(
            object : BuiltinNativePlugin {
                override val manifest = PluginManifest(
                    id = WECHAT_ID,
                    name = "模拟微信",
                    version = "1.0.0",
                    author = "Tellev Team",
                    description = "原生微信手机模块（单聊、群聊、朋友圈、共享时钟、正文双向同步），通过通用内容归属声明占有 <wechat> 与 <moments> 区域",
                    official = true,
                    category = "feature",
                    provides = listOf(
                        PluginPlatformConstants.Services.WECHAT_UI,
                    ),
                    requires = listOf(
                        PluginPlatformConstants.Services.CHAT_SESSION_CURRENT,
                        PluginPlatformConstants.Services.CHAT_HISTORY,
                        PluginPlatformConstants.Services.CHARACTER_CURRENT,
                        PluginPlatformConstants.Services.LLM_GENERATE,
                    ),
                    optional = listOf(
                        PluginPlatformConstants.Services.IMAGE_GENERATE, PluginPlatformConstants.Services.MEDIA_GENERATE,
                        Services.PROMPT_BUILD, Services.LLM_MODELS, Services.SOCIAL_WECHAT_STATUS,
                        Services.WORLDBOOK_LIST, Services.PRESET_LIST,
                        Services.WECHAT_CLOCK, Services.WECHAT_AVATAR, Services.CHAT_ENGINE,
                        PluginPlatformConstants.Services.SOCIAL_WECHAT_SYNC, PluginPlatformConstants.Services.WECHAT_STORY,
                        PluginPlatformConstants.Services.WECHAT_CALL, PluginPlatformConstants.Services.WECHAT_WALLET,
                        PluginPlatformConstants.Services.WECHAT_RELATIONSHIP, PluginPlatformConstants.Services.WECHAT_PROXY,
                        PluginPlatformConstants.Services.WECHAT_CHAT, PluginPlatformConstants.Services.MEDIA_LIBRARY_UI,
                        PluginPlatformConstants.Services.AUDIO_TTS,
                    ),
                    contentRegions = listOf(
                        ContentRegionDeclaration(
                            id = "wechat.block",
                            tag = "wechat",
                            exclusive = true,
                            priority = 200,
                            description = "微信聊天块，独占归属微信模拟插件，正文自动生图将自动跳过该区域",
                        ),
                        ContentRegionDeclaration(
                            id = "wechat.moments",
                            tag = "moments",
                            exclusive = true,
                            priority = 200,
                            description = "微信朋友圈块，独占归属微信模拟插件",
                        ),
                    ),
                    permissions = listOf(
                        PluginPermission.WECHAT_READ, PluginPermission.WECHAT_WRITE,
                        PluginPermission.CHAT_WRITE, PluginPermission.PRESET_READ, PluginPermission.PRESET_WRITE,
                        PluginPermission.NETWORK, PluginPermission.PROVIDER_MANAGE,
                        PluginPermission.SETTINGS_MANAGE, PluginPermission.SECRETS_MANAGE,
                        PluginPermission.WORLDBOOK_READ,
                        PluginPermission.CHARACTER_READ,
                        PluginPermission.CHAT_READ,
                        PluginPermission.PROMPT_MODIFY,
                        PluginPermission.LLM_INVOKE,
                        PluginPermission.MEDIA,
                        PluginPermission.STORAGE,
                        PluginPermission.EVENTS,
                        PluginPermission.UI_REGISTER,
                        PluginPermission.SERVICE_CALL,
                    ),
                    lifecycle = PluginLifecyclePolicy.BACKGROUND_EVENTS,
                )

                override suspend fun activate(hub: PluginHub) {
                    // 仅更新插件层运行时启用态，绝不覆盖用户在设置中原本关闭的 appPreferences.wechatEnabled 偏好！
                    onWechatPluginActiveChanged(true)
                    hub.provideService(manifest.id, PluginPlatformConstants.Services.WECHAT_UI, "模拟微信界面") { _, _ ->
                        buildJsonObject { put("pluginId", manifest.id); put("mode", "compose") }
                    }
                }

                override suspend fun deactivate(hub: PluginHub) {
                    onWechatPluginActiveChanged(false)
                }
            },
        )

        // 7. 官方模型供应商插件 (tellev.provider.*) —— 全部通过受控 SecretStore 凭据向插件中枢暴露 llm.generate (RPC + Stream)
        for (adapter in providerRegistry.all().filter { it.supportsChatGeneration }) {
            manager.registerBuiltinNative(
                ProviderBuiltinPlugin(
                    adapter = adapter,
                    secretStore = secretStore,
                    dataStore = dataStore,
                ),
            )
        }

        // 8. 预设与主题的只读业务服务插件
        manager.registerBuiltinNative(
            simpleServicePlugin(
                id = "tellev.preset",
                name = "预设管理",
                category = "core",
                description = "提供当前已导入生成预设列表查询服务（UI 仍由原生设置页承载）",
                services = listOf(ServiceDeclaration(PluginPlatformConstants.Services.PRESET_LIST, description = "列出生成预设")),
                permissions = listOf(PluginPermission.PRESET_READ, PluginPermission.STORAGE, PluginPermission.SERVICE_CALL),
            ) { hub ->
                hub.provideService("tellev.preset", PluginPlatformConstants.Services.PRESET_LIST, "列出生成预设") { _, _ ->
                    val presets = runCatching { dataStore.listPresets() }.getOrDefault(emptyList())
                    buildJsonObject {
                        put(
                            "presets",
                            buildJsonArray {
                                presets.forEach { p ->
                                    add(
                                        buildJsonObject {
                                            put("id", p.id)
                                            put("name", p.name)
                                            put("providerType", p.providerType)
                                        put("category", p.category.name)
                                            put("temperature", p.temperature)
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
            },
        )

        manager.registerBuiltinNative(
            simpleServicePlugin(
                id = "tellev.theme",
                name = "主题与外观",
                category = "system",
                description = "提供当前主题模式与配色查询服务（供第三方 WebView 插件自适应外观）",
                services = listOf(ServiceDeclaration(PluginPlatformConstants.Services.THEME_CURRENT, description = "读取当前主题与配色")),
                permissions = listOf(PluginPermission.SETTINGS_READ, PluginPermission.STORAGE, PluginPermission.SERVICE_CALL),
            ) { hub ->
                hub.provideService("tellev.theme", PluginPlatformConstants.Services.THEME_CURRENT, "读取当前主题与配色") { _, _ ->
                    val (mode, accent) = themeStateProvider()
                    buildJsonObject {
                        put("mode", mode)
                        put("accent", accent)
                    }
                }
            },
        )

        manager.registerBuiltinNative(CreationPlugin(secretStore, providerRegistry))
        // Android-dependent modules register with the graph before bootstrap. The recovery
        // and plugin-management surfaces belong to the host and cannot disable themselves.
    }

    /**
     * 官方默认插件配置方案（标准酒馆）。
     */
    fun officialDefaultProfile(manager: PluginManager): PluginProfile {
        val officialIds = manager.officialPluginIds()
        return PluginProfile(
            id = PersistedProfileState.DEFAULT_PROFILE_ID,
            name = "标准酒馆",
            description = "Tellev 官方默认插件组合，保留全部原生酒馆与微信体验",
            builtIn = true,
            enabledPlugins = officialIds,
            globalConnections = mapOf(
                PluginPlatformConstants.Services.APP_HOME to "tellev.shell",
                PluginPlatformConstants.Services.CHAT_UI to "tellev.chat-ui",
                PluginPlatformConstants.Services.CHAT_ENGINE to "tellev.chat-engine",
                PluginPlatformConstants.Services.PROMPT_BUILD to "tellev.prompt-engine",
                PluginPlatformConstants.Services.IMAGE_GENERATE to "tellev.media",
                PluginPlatformConstants.Services.QUICK_REPLY_LIST to "tellev.quick-reply",
                PluginPlatformConstants.Services.QUICK_REPLY_SAVE to "tellev.quick-reply",
                PluginPlatformConstants.Services.QUICK_REPLY_EXECUTE to "tellev.quick-reply",
                PluginPlatformConstants.Services.MEMORY_RETRIEVE to "tellev.memory",
                PluginPlatformConstants.Services.MEMORY_RECORD to "tellev.memory",
                PluginPlatformConstants.Services.MEMORY_STATUS to "tellev.memory",
                PluginPlatformConstants.Services.MEMORY_MANAGE to "tellev.memory",
                PluginPlatformConstants.Services.WECHAT_UI to WECHAT_ID,
                PluginPlatformConstants.Services.SETTINGS_UI to "tellev.settings",
                PluginPlatformConstants.Services.SETTINGS_READ to "tellev.settings",
                PluginPlatformConstants.Services.SETTINGS_WRITE to "tellev.settings",
                PluginPlatformConstants.Services.CREATION_UI to "tellev.creation",
                PluginPlatformConstants.Services.CREATION_GENERATE to "tellev.creation",
                PluginPlatformConstants.Services.COMPAT_ST to "tellev.compat.st",
                PluginPlatformConstants.Services.COMPAT_TAVERN_HELPER to "tellev.compat.tavern-helper",
                PluginPlatformConstants.Services.COMPAT_MVU to "tellev.compat.mvu",
                PluginPlatformConstants.Services.COMPAT_EJS to "tellev.compat.ejs",
            ).filterValues { it in officialIds },
        )
    }

    private fun simpleServicePlugin(
        id: String,
        name: String,
        category: String,
        description: String,
        services: List<ServiceDeclaration>,
        requires: List<String> = emptyList(),
        optional: List<String> = emptyList(),
        permissions: List<PluginPermission> = emptyList(),
        onActivate: suspend (PluginHub) -> Unit,
    ): BuiltinNativePlugin = object : BuiltinNativePlugin {
        override val manifest = PluginManifest(
            id = id,
            name = name,
            version = "1.0.0",
            author = "Tellev Team",
            description = description,
            official = true,
            category = category,
            provides = services.map { it.name },
            serviceSpecs = services,
            requires = requires,
            optional = optional,
            permissions = permissions,
        )

        override suspend fun activate(hub: PluginHub) {
            onActivate(hub)
        }
    }
}

private class ProviderBuiltinPlugin(
    private val adapter: ProviderAdapter,
    private val secretStore: SecretStore,
    private val dataStore: StDataStore,
) : BuiltinNativePlugin {
    override val manifest = PluginManifest(
        id = "tellev.provider.${adapter.id}",
        name = "模型供应商：${adapter.displayName}",
        version = "1.0.0",
        author = "Tellev Team",
        description = "官方 ${adapter.displayName} 模型适配器（凭据由宿主 SecretStore 隔离托管）",
        official = true,
        category = "provider",
        provides = listOf(
            PluginPlatformConstants.Services.LLM_GENERATE,
            PluginPlatformConstants.Services.LLM_MODELS,
        ),
        serviceSpecs = listOf(
            ServiceDeclaration(PluginPlatformConstants.Services.LLM_GENERATE, streaming = true, description = "流式与非流式文本生成"),
            ServiceDeclaration(PluginPlatformConstants.Services.LLM_MODELS, streaming = false, description = "查询可用模型列表"),
        ),
        permissions = listOf(PluginPermission.NETWORK, PluginPermission.LLM_INVOKE, PluginPermission.MEDIA, PluginPermission.SERVICE_CALL),
    )

    override suspend fun activate(hub: PluginHub) {
        hub.provideStreamService(manifest.id, PluginPlatformConstants.Services.LLM_GENERATE, "${adapter.displayName} 流式生成") { ctx, params ->
            flow {
                val config = loadProviderConfig()
                    ?: throw PluginException("PROVIDER_NOT_CONFIGURED", "尚未配置模型供应商 ${adapter.displayName}")
                withRequest(hub, ctx, params, config) { req ->
                    adapter.streamGenerate(config, req).collect { chunk ->
                        when (chunk) {
                            is GenerateChunk.Delta -> {
                                if (chunk.reasoning.isNotEmpty()) {
                                    emit(PluginStreamChunk(type = "reasoning", text = chunk.reasoning))
                                }
                                if (chunk.text.isNotEmpty()) {
                                    emit(PluginStreamChunk(type = "delta", text = chunk.text))
                                }
                            }

                            is GenerateChunk.Completed -> {
                                val details = buildJsonObject {
                                    chunk.finishReason?.let { put("finishReason", it) }
                                    chunk.usage?.let { put("usage", it) }
                                    chunk.toolCalls?.let { put("toolCalls", it) }
                                    if (chunk.reasoning.isNotEmpty()) put("reasoning", chunk.reasoning)
                                }
                                emit(PluginStreamChunk(type = "done", text = chunk.text, done = true, data = details))
                            }

                            is GenerateChunk.Failed -> {
                                emit(PluginStreamChunk(type = "error", error = chunk.error.message, done = true))
                            }
                        }
                    }
                }
            }
        }

        hub.provideService(manifest.id, PluginPlatformConstants.Services.LLM_GENERATE, "${adapter.displayName} 文本生成") { ctx, params ->
            val config = loadProviderConfig()
                ?: throw PluginException("PROVIDER_NOT_CONFIGURED", "尚未配置模型供应商 ${adapter.displayName}")
            withRequest(hub, ctx, params, config) { req ->
                val sb = StringBuilder()
                var finalText = ""
                adapter.streamGenerate(config, req).collect { chunk ->
                    when (chunk) {
                        is GenerateChunk.Delta -> sb.append(chunk.text)
                        is GenerateChunk.Completed -> finalText = chunk.text.ifBlank { sb.toString() }
                        is GenerateChunk.Failed -> throw PluginException("PROVIDER_ERROR", chunk.error.message)
                    }
                }
                buildJsonObject {
                    put("providerId", manifest.id)
                    put("model", config.model ?: "")
                    put("text", finalText.ifBlank { sb.toString() })
                }
            }
        }

        hub.provideService(manifest.id, PluginPlatformConstants.Services.LLM_MODELS, "查询 ${adapter.displayName} 模型列表") { ctx, params ->
            modelDirectoryResult(adapter, hub, ctx, params, ::loadProviderConfig)
        }
    }

    private suspend fun loadProviderConfig(): ProviderConfig? {
        val loaded = runCatching { ProviderConfigPersistence.loadProviderConfig(secretStore, adapter.id) }.getOrNull()
        return loaded?.takeIf { !it.apiKey.isNullOrBlank() || it.baseUrl.isNotBlank() }
    }

    private suspend fun <T> withRequest(
        hub: PluginHub, ctx: PluginCallContext, params: JsonObject, config: ProviderConfig,
        consume: suspend (GenerateRequest) -> T,
    ): T {
        ctx.generationRequest?.let { request ->
            return consume(request.copy(prompt = request.prompt.copy(providerType = config.providerType)))
        }
        return hub.withIncomingImages(ctx.callerPluginId, params, materialize = true) { images ->
            consume(buildGenerateRequest(params, config, images))
        }
    }

    private suspend fun buildGenerateRequest(
        params: JsonObject, config: ProviderConfig, images: Map<String, Attachment>,
    ): GenerateRequest {
        val rawMessages = params["messages"] as? JsonArray
        val messages = if (rawMessages != null && rawMessages.isNotEmpty()) {
            PluginAwarePromptEngine.parsePromptMessages(rawMessages, available = images)
        } else {
            val prompt = params["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val system = params["system"]?.jsonPrimitive?.contentOrNull.orEmpty()
            buildList {
                if (system.isNotBlank()) add(PromptMessage(MessageRole.System, content = system))
                if (prompt.isNotBlank()) add(PromptMessage(MessageRole.User, content = prompt))
            }
        }
        val maxTokens = params["maxTokens"]?.jsonPrimitive?.intOrNull ?: 2048
        val tailPrompt = params["tailPrompt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val attachments = PluginAwarePromptEngine.parseAttachments(params["attachments"] as? JsonArray, images)
        val supplied = params["preset"] as? JsonObject
        val preset = GenerationPreset(
            id = supplied?.get("id")?.jsonPrimitive?.contentOrNull ?: "plugin-default",
            name = supplied?.get("name")?.jsonPrimitive?.contentOrNull ?: "PluginDefault",
            providerType = config.providerType,
            temperature = (params["temperature"] ?: supplied?.get("temperature"))?.jsonPrimitive?.doubleOrNull,
            topP = (params["topP"] ?: supplied?.get("topP"))?.jsonPrimitive?.doubleOrNull,
            topK = (params["topK"] ?: supplied?.get("topK"))?.jsonPrimitive?.intOrNull,
            maxTokens = maxTokens,
        )
        return GenerateRequest(
            prompt = PromptBuildResult(
                messages = messages,
                stop = (params["stop"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty(),
                maxTokens = maxTokens,
                providerType = config.providerType,
                diagnostics = PromptDiagnostics(
                    activatedWorldEntryIds = emptyList(),
                    estimatedTokenCount = messages.sumOf { it.content.length / 3 },
                ),
                tailPrompt = tailPrompt,
            ),
            preset = preset,
            attachments = attachments,
            stream = params["stream"]?.jsonPrimitive?.booleanOrNull ?: true,
        )
    }
}
