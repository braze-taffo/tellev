package app.tellev.feature.wechat

import app.tellev.core.extension.CharacterTavernHelperScripts
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageReasoning
import app.tellev.core.model.MessageRole
import app.tellev.core.model.Persona
import app.tellev.core.model.TELLEV_BRANCH_META_KEY
import app.tellev.core.model.WorldBook
import app.tellev.core.model.reasoningParts
import app.tellev.core.model.withGenerationReasoning
import app.tellev.core.prompt.ChatTextProcessing
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.GenerationRuntimeResolver
import app.tellev.core.provider.GenerationRuntimeSnapshot
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.resolveCharacterCast
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.StDataStore
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatLocationPrompt
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WechatPromptSlot
import app.tellev.core.wechat.WechatSettings
import app.tellev.core.wechat.WX_BRANCH_PROTAGONIST_CONTACT
import app.tellev.core.wechat.WX_BRANCH_PROTAGONIST_GROUP
import app.tellev.core.wechat.WX_BRANCH_PROTAGONIST_NEARBY
import app.tellev.core.wechat.WX_CHAT_GROUP
import app.tellev.core.wechat.WechatStoryBranchSummary
import app.tellev.core.wechat.branchFloorsAfterAnchor
import app.tellev.core.wechat.WxBranchMeta
import app.tellev.core.wechat.WxModuleGeneration
import app.tellev.core.wechat.WxModuleTask
import app.tellev.core.wechat.WxModuleTaskKinds
import app.tellev.core.wechat.branchTempWorldEntries
import app.tellev.core.wechat.promptText
import app.tellev.core.wechat.encodeBranchMeta
import app.tellev.core.wechat.isWechatBranch
import app.tellev.core.wechat.wechatBranchMeta
import app.tellev.feature.chat.ChatCompletionEvents
import app.tellev.feature.chat.ChatPromptBuilder
import app.tellev.feature.chat.ChatSessionInit
import app.tellev.feature.chat.StreamingTextPublisher
import app.tellev.feature.chat.canRegenerateResponse
import app.tellev.feature.chat.decodeEmbeddedJsonValues
import app.tellev.feature.chat.withPromptTemplateVariables
import app.tellev.core.model.withRegeneratedSwipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** 流式媒体触发的节流间隔（与正文 ChatGenerationCoordinator 同值）。 */
private const val STREAM_TRIGGER_INTERVAL_MILLIS = 500L

/** 融入正文的总结稿（确认页可编辑 recap）。 */
data class BranchMergeDraft(
    val fromFloor: Int = 0,
    val toFloor: Int = 0,
    val points: List<String> = emptyList(),
    val recap: String = "",
    /** 预设「小总结」包裹标签（2026-12-29）；null = 没扫到，按普通旁白格式落主线。 */
    val summaryTag: String? = null,
)

data class StoryBranchUiState(
    val branchId: String = "",
    val loading: Boolean = true,
    val session: ChatSession? = null,
    val meta: WxBranchMeta? = null,
    val messages: List<ChatMessage> = emptyList(),
    val character: CharacterCard? = null,
    val personaName: String = "User",
    val preset: GenerationPreset? = null,
    val providerConfig: ProviderConfig? = null,
    val worldBooks: List<WorldBook> = emptyList(),
    val isGenerating: Boolean = false,
    val streamingText: String = "",
    val streamingReasoning: String = "",
    val error: String? = null,
    val mergeSummarizing: Boolean = false,
    val mergeDraft: BranchMergeDraft? = null,
    val mergeWriting: Boolean = false,
    val mergeError: String? = null,
    val mergeNotice: String? = null,
    /**
     * 分支窗口不在前台时（用户退回发现页/其它页）生成完成或失败留下的未读标记：
     * 发现页分支入口据此亮红点、分支列表据此显示状态，进入该分支窗口即清除。
     */
    val unread: Boolean = false,
)

/** 分支在后台/列表里的活动状态（列表行状态文案 + 发现页红点）。 */
enum class BranchActivityKind { THINKING, STREAMING, READY, FAILED }

fun StoryBranchUiState.activityKind(): BranchActivityKind? = when {
    isGenerating && streamingText.isNotBlank() -> BranchActivityKind.STREAMING
    isGenerating -> BranchActivityKind.THINKING
    unread && !error.isNullOrBlank() -> BranchActivityKind.FAILED
    unread -> BranchActivityKind.READY
    else -> null
}

/**
 * 微信剧情分支窗口的独立控制器（按 branchId 加载分支会话，不占正文 ChatViewModel 的当前会话）。
 * 生成走正文同款管线：`GenerationRuntimeResolver`（预设/世界书）+ `ChatPromptBuilder` /
 * `DefaultPromptEngine` + `streamGenerate` 流式/取消；character 继承主线角色卡，persona 取微信
 * 「我」，世界书 = 正文激活逻辑 + 分支临时条目（恒激活、不吃预算）。
 *
 * 分支窗口不接正文记忆自动摘要（`MemoryService.processPending`），避免额外调用与 sidecar 混淆。
 */
class StoryBranchController(
    private val branchId: String,
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val promptEngine: PromptEngine,
    private val extensionHost: ExtensionHost,
    secretStore: SecretStore,
    private val wechatData: () -> WechatData,
    private val wechatSettings: () -> WechatSettings,
    private val runWechatTask: suspend (WechatData, WxModuleTask) -> WxModuleGeneration,
    private val appendMainFloor: suspend (sessionId: String, message: ChatMessage) -> ChatSession?,
    private val removeMainFloor: suspend (sessionId: String, messageId: String) -> ChatSession?,
    /** 分支会话落盘（新楼 / 合并 / 撤销 / 编辑删除）后通知宿主刷新分支状态（正文横幅）。 */
    private val onBranchChanged: () -> Unit = {},
    /**
     * 分支楼层落盘（生成 / 编辑 / 删除 / 合并 / 打开）后，把分支自生楼层（锚点之后）的
     * `<location>` 声明交给宿主落到地图（2026-12-28：分支在窗口里写的「某某=某地」以前
     * 从不上地图；2026-12-28 二期：只传自生楼层 + 白名单——前缀快照里的旧声明不再被重扫，
     * 名单外的人（非主角 / 非群成员）的行宿主侧直接丢弃）。
     */
    private val onStoryFloors: suspend (
        baseSessionId: String,
        messages: List<ChatMessage>,
        allowedContactIds: Set<String>,
        allowedNearbyIds: Set<String>,
    ) -> Unit = { _, _, _, _ -> },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val runtimeResolver = GenerationRuntimeResolver(dataStore, providerRegistry, secretStore)
    // 分支自己的媒体生图管线（与正文 ChatViewModel 同款）：AI 楼层里的 [image]…[/image]
    // 扫描 → 排队生图 → 气泡图卡 / 媒体预览。正文那套挂在 ChatViewModel 的生成钩子上，
    // 分支控制器独立生成，必须自己挂一份（2026-12-27 分支不生图 bug）。
    private val mediaCoordinator = app.tellev.feature.chat.MediaGenerationCoordinator(
        dataStore = dataStore,
        providerRegistry = providerRegistry,
        secretStore = secretStore,
        mediaStore = app.tellev.core.media.MediaGenerationStore(dataStore.layout),
        settingsStore = app.tellev.core.media.MediaGenSettingsStore(
            app.tellev.core.extension.ExtensionSettingsStore(dataStore.layout.extensions),
        ),
        scope = scope,
    )
    private val _state = MutableStateFlow(StoryBranchUiState(branchId = branchId))
    val state: StateFlow<StoryBranchUiState> = _state

    /** 分支媒体生图的对外只读面（气泡图卡 + 媒体预览），口径与正文 ChatViewModel 一致。 */
    val mediaRecords: StateFlow<List<app.tellev.core.media.MediaRecord>> = mediaCoordinator.mediaRecords
    val streamingMediaRecords: StateFlow<List<app.tellev.core.media.MediaRecord>> = mediaCoordinator.streamingRecords
    val mediaTagRegexes: StateFlow<List<String>> = mediaCoordinator.tagRegexes
    val mediaDeclareTagNames: StateFlow<List<String>> = mediaCoordinator.declareTagNames
    val mediaRegeneratingIds: StateFlow<Set<String>> = mediaCoordinator.regeneratingIds
    val mediaVideoDefaultSound: StateFlow<Boolean> = mediaCoordinator.videoDefaultSound
    val mediaFloorRegenBusy: StateFlow<Set<String>> = mediaCoordinator.floorRegenBusy
    internal val mediaRegenEvents: Flow<app.tellev.feature.chat.MediaGenerationCoordinator.RegenEvent> = mediaCoordinator.regenEvents
    internal val mediaFloorRegenEvents: Flow<app.tellev.feature.chat.MediaGenerationCoordinator.FloorRegenEvent> =
        mediaCoordinator.floorRegenEvents

    private var loaded = false
    private var generationJob: Job? = null
    private var streamingPublisher: StreamingTextPublisher? = null
    private var activeRegenerationId: String? = null
    /** 分支窗口当前是否在前台（决定后台完成时要不要亮未读红点）。 */
    @Volatile
    private var windowVisible = false

    private fun wechatPersona(): Persona {
        val data = wechatData()
        val nickname = data.userInfo.nickname.ifBlank { "User" }
        return WechatPromptKit.presetModePersona(nickname, data.userInfo.description)
    }

    fun load(force: Boolean = false) {
        if (loaded && !force) return
        loaded = true
        mediaCoordinator.loadSession(branchId)
        scope.launch {
            try {
                val session = dataStore.readChatSession(branchId)
                val meta = session.wechatBranchMeta()
                if (!session.isWechatBranch() || meta == null) {
                    loaded = false
                    _state.update {
                        it.copy(loading = false, error = UiStrings.get(S.wx_branch_loading_failed, "not a branch"))
                    }
                    return@launch
                }
                val character = session.characterId?.let { id ->
                    runCatching { dataStore.readCharacter(id) }.getOrNull()
                }
                val runtime = runCatching { runtimeResolver.resolve(null) }.getOrNull()
                val persona = wechatPersona()
                _state.update {
                    it.copy(
                        loading = false,
                        session = session,
                        meta = meta,
                        messages = session.messages,
                        character = character,
                        personaName = persona.name,
                        preset = runtime?.preset,
                        providerConfig = runtime?.providerConfig,
                        worldBooks = runtime?.worldBooks.orEmpty(),
                    )
                }
                // 打开分支窗口：分支里已有的 <location> 也同步落一次，地图与所看的正文一致。
                applyStoryFloorsToMap(session)
            } catch (e: Exception) {
                loaded = false
                _state.update {
                    it.copy(loading = false, error = UiStrings.get(S.wx_branch_loading_failed, e.message.orEmpty()))
                }
            }
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }
    fun clearMergeError() = _state.update { it.copy(mergeError = null) }
    fun clearMergeNotice() = _state.update { it.copy(mergeNotice = null) }
    fun discardMergeDraft() = _state.update { it.copy(mergeDraft = null, mergeError = null) }

    /** 分支已被结束（只读）：不能聊天、生成、总结、撤销、编辑删除。 */
    private fun StoryBranchUiState.branchEnded(): Boolean = meta?.let { it.endedAtMillis > 0 } == true

    /** 分支窗口进入/离开前台：离开时后台生成的完成/失败会点亮未读，进入即清除。 */
    fun setWindowVisible(visible: Boolean) {
        windowVisible = visible
        if (visible) _state.update { if (it.unread) it.copy(unread = false) else it }
    }

    fun markViewed() = _state.update { if (it.unread) it.copy(unread = false) else it }

    // ------------------------------------------------------------------
    // 分支窗口内 HTML 前端面板的运行时数据（正文 ChatBubble 的前端卡片运行在 WebView 里，
    // 需要非空 RuntimeToken + 变量/上下文 JSON；分支窗口不接完整扩展宿主，只提供只读快照）。
    // ------------------------------------------------------------------

    fun messageVariablesJson(): String {
        val state = _state.value
        val session = state.session
        val snapshot = promptEngine.snapshotPromptTemplateVariables()
        val local = (session?.metadata?.get("variables") as? JsonObject) ?: snapshot.local
        val merged = buildJsonObject {
            snapshot.global.forEach { (key, value) -> put(key, value) }
            local.forEach { (key, value) -> put(key, value) }
            session?.messages?.forEach { message ->
                (message.variables.getOrNull(message.swipeIndex) as? JsonObject)?.forEach { (key, value) ->
                    put(key, value)
                }
            }
        }
        return decodeEmbeddedJsonValues(merged).toString()
    }

    fun messageContextJson(fields: Set<String>? = null): String {
        val state = _state.value
        val session = state.session
        val character = state.character
        val snapshot = promptEngine.snapshotPromptTemplateVariables()
        val full = buildJsonObject {
            put("name1", state.personaName)
            put("name2", character?.name ?: "Character")
            put("chatId", session?.id ?: branchId)
            put("characterId", character?.id ?: "")
            put("this_chid", if (character != null) 0 else -1)
            put("groupId", session?.groupId ?: "")
            put("lastMessageId", state.messages.lastIndex)
            put("chatMetadata", session?.metadata ?: buildJsonObject { })
            put("chat_metadata", session?.metadata ?: buildJsonObject { })
            if (fields == null || "chat" in fields) {
                putJsonArray("chat") {
                    state.messages.forEachIndexed { index, message ->
                        add(app.tellev.feature.chat.ChatTavernAdapter.run { message.toTavernJson(index) })
                    }
                }
            }
            if (fields == null || "variableScopes" in fields) {
                putJsonObject("variableScopes") {
                    put("global", snapshot.global)
                    put("chat", session?.metadata?.get("variables") ?: snapshot.local)
                    put(
                        "character",
                        character?.let { CharacterTavernHelperScripts.extractCharacterVariables(it) }
                            ?: buildJsonObject { },
                    )
                    put(
                        "preset",
                        state.preset?.extensions?.get("tavern_helper")?.jsonObject?.get("variables")
                            ?: buildJsonObject { },
                    )
                }
            }
        }
        if (fields == null) return full.toString()
        return JsonObject(full.filterKeys { it in fields }).toString()
    }

    private suspend fun persist(base: ChatSession, desired: ChatSession): ChatSession {
        val committed = dataStore.commitChatMutation(base, desired)
        _state.update {
            it.copy(session = committed, messages = committed.messages, meta = committed.wechatBranchMeta())
        }
        runCatching { onBranchChanged() }
        applyStoryFloorsToMap(committed)
        return committed
    }

    /**
     * 分支楼层 → 地图（2026-12-28）：宿主只落 `<location>`，不导入微信块 / 不动时钟。
     * 2026-12-28 二期：只扫自生楼层（`branchFloorsAfterAnchor()`）——刚建的分支没有自生
     * 声明时地图不动，不再被前缀快照里的旧声明拽回锚点那一刻；白名单按 [WxBranchMeta]
     * 推导（个人分支 = 主角，已转正的附近主角连联系人 id 一起放行；群聊分支 = 群成员里的
     * 联系人与附近人），名单外的人不落。
     */
    private suspend fun applyStoryFloorsToMap(session: ChatSession) {
        val meta = session.wechatBranchMeta() ?: return
        val base = meta.baseSessionId
        if (base.isBlank()) return
        val data = wechatData()
        val allowedContacts = HashSet<String>()
        val allowedNearby = HashSet<String>()
        when (meta.protagonistKind) {
            WX_BRANCH_PROTAGONIST_CONTACT -> allowedContacts += meta.protagonistId
            WX_BRANCH_PROTAGONIST_NEARBY -> {
                allowedNearby += meta.protagonistId
                // 已转正：AI 写的是联系人名（resolveWho 联系人优先），连联系人 id 一起放行；
                // 落档端对有关联档案的联系人写档案、不写联系人 place 字段。
                data.nearbyPeople.firstOrNull { it.id == meta.protagonistId }?.promotedContactId
                    ?.takeIf { it.isNotBlank() }
                    ?.let { allowedContacts += it }
            }
            WX_BRANCH_PROTAGONIST_GROUP -> {
                val chat = data.chat(meta.protagonistId)?.takeIf { it.type == WX_CHAT_GROUP }
                for (id in chat?.memberIds.orEmpty()) {
                    if (data.contact(id) != null) allowedContacts += id
                    else if (data.nearbyPeople.any { it.id == id }) allowedNearby += id
                }
            }
        }
        runCatching { onStoryFloors(base, session.branchFloorsAfterAnchor(), allowedContacts, allowedNearby) }
    }

    fun sendMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val st = _state.value
        if (st.isGenerating || st.session == null) return
        if (st.branchEnded()) return
        _state.update { it.copy(isGenerating = true, streamingText = "", streamingReasoning = "", error = null) }
        scope.launch {
            try {
                val snapshot = _state.value
                val session = snapshot.session ?: return@launch
                val character = snapshot.character ?: run {
                    _state.update {
                        it.copy(isGenerating = false, error = UiStrings.get(S.chatgenco_select_character_first))
                    }
                    return@launch
                }
                val runtime = runtimeResolver.resolve(null)
                val preset = runtime.preset
                val config = runtime.providerConfig
                val persona = wechatPersona()
                val globalRegex = dataStore.readGlobalRegexScripts()
                val activeBooks = app.tellev.feature.chat.ChatTavernStorage.activeWorldBooks(
                    runtime.activeWorldBooks, runtime.worldBooks, character, session,
                )
                val processedInput = withContext(Dispatchers.Default) {
                    promptEngine.processChatText(
                        trimmed, MessageRole.User, character, preset,
                        ChatTextProcessing.context(character, session, persona.name, persona, globalRegex, worldBooks = activeBooks),
                    )
                }
                val inputMessage = CharacterRegexApplier.markNormalProcessed(
                    ChatMessage(
                        id = ChatSessionInit.generateMessageId(),
                        role = MessageRole.User,
                        name = persona.name,
                        content = processedInput.text,
                        createdAtMillis = System.currentTimeMillis(),
                    ),
                )
                val sessionWithInput = session.copy(
                    messages = session.messages + inputMessage,
                    metadata = JsonObject(session.metadata + ("variables" to processedInput.localVariables)),
                )
                val committed = persist(session, sessionWithInput)
                launchGeneration(
                    session = committed,
                    character = character,
                    persona = persona,
                    runtime = runtime,
                    globalRegex = globalRegex,
                    userInputMessage = inputMessage,
                    requestMessages = committed.messages.dropLast(1),
                    macroMessages = committed.messages,
                    regenerationTargetId = null,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isGenerating = false,
                        streamingText = "",
                        streamingReasoning = "",
                        error = UiStrings.get(S.chatgenco_error_generic, e.message),
                        unread = !windowVisible,
                    )
                }
            }
        }
    }

    fun regenerateResponse(messageId: String) {
        val st = _state.value
        if (st.isGenerating) return
        if (st.branchEnded()) return
        val session = st.session ?: return
        val meta = st.meta ?: return
        val targetIndex = session.messages.indexOfFirst { it.id == messageId }
        if (targetIndex <= meta.anchorIndex || !canRegenerateResponse(session.messages, targetIndex)) {
            _state.update { it.copy(error = UiStrings.get(S.chatgenco_regen_last_only)) }
            return
        }
        val inputIndex = session.messages.take(targetIndex).indexOfLast { it.role == MessageRole.User }
        if (inputIndex < 0) {
            _state.update { it.copy(error = UiStrings.get(S.chatgenco_regen_input_missing)) }
            return
        }
        val inputMessage = session.messages[inputIndex]
        _state.update { it.copy(isGenerating = true, streamingText = "", streamingReasoning = "", error = null) }
        scope.launch {
            try {
                val snapshot = _state.value
                val character = snapshot.character ?: run {
                    _state.update {
                        it.copy(isGenerating = false, error = UiStrings.get(S.chatgenco_select_character_first))
                    }
                    return@launch
                }
                val runtime = runtimeResolver.resolve(null)
                val persona = wechatPersona()
                val globalRegex = dataStore.readGlobalRegexScripts()
                launchGeneration(
                    session = session,
                    character = character,
                    persona = persona,
                    runtime = runtime,
                    globalRegex = globalRegex,
                    userInputMessage = inputMessage,
                    requestMessages = session.messages.take(inputIndex),
                    macroMessages = session.messages.take(inputIndex + 1),
                    regenerationTargetId = messageId,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isGenerating = false,
                        streamingText = "",
                        streamingReasoning = "",
                        error = UiStrings.get(S.chatgenco_error_generic, e.message),
                        unread = !windowVisible,
                    )
                }
            }
        }
    }

    /** 长按发送键：重新生成最近一次回复（与正文 ChatGenerationCoordinator.regenerateLatestReply 同口径）。 */
    fun regenerateLatestReply() {
        val st = _state.value
        if (st.isGenerating) return
        if (st.branchEnded()) return
        val messages = st.messages
        val meta = st.meta
        val last = messages.lastOrNull()
        if (meta == null || last == null) return
        when {
            messages.lastIndex > meta.anchorIndex && canRegenerateResponse(messages, messages.lastIndex) ->
                regenerateResponse(last.id)
            messages.lastIndex > meta.anchorIndex && last.role == MessageRole.User && !last.isHidden ->
                regenerateForExistingInput(last.id)
            else -> _state.update { it.copy(error = UiStrings.get(S.chatgenco_regen_last_only)) }
        }
    }

    /** 最新楼层是 user（回复生成后被删过）：不落新输入、直接为它再生成一条回复。 */
    private fun regenerateForExistingInput(userMessageId: String) {
        val st = _state.value
        val session = st.session ?: return
        val meta = st.meta ?: return
        val inputIndex = session.messages.indexOfFirst { it.id == userMessageId }
        if (inputIndex < 0 || inputIndex <= meta.anchorIndex) return
        val inputMessage = session.messages[inputIndex]
        if (inputMessage.role != MessageRole.User || inputMessage.isHidden) return
        _state.update { it.copy(isGenerating = true, streamingText = "", streamingReasoning = "", error = null) }
        scope.launch {
            try {
                val snapshot = _state.value
                val character = snapshot.character ?: run {
                    _state.update {
                        it.copy(isGenerating = false, error = UiStrings.get(S.chatgenco_select_character_first))
                    }
                    return@launch
                }
                val runtime = runtimeResolver.resolve(null)
                val persona = wechatPersona()
                val globalRegex = dataStore.readGlobalRegexScripts()
                launchGeneration(
                    session = session,
                    character = character,
                    persona = persona,
                    runtime = runtime,
                    globalRegex = globalRegex,
                    userInputMessage = inputMessage,
                    requestMessages = session.messages.take(inputIndex),
                    macroMessages = session.messages.take(inputIndex + 1),
                    regenerationTargetId = null,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isGenerating = false,
                        streamingText = "",
                        streamingReasoning = "",
                        error = UiStrings.get(S.chatgenco_error_generic, e.message),
                        unread = !windowVisible,
                    )
                }
            }
        }
    }

    fun stopGeneration() {
        val job = generationJob ?: return
        val partialText = _state.value.streamingText
        val partialReasoning = _state.value.streamingReasoning
        val regenId = activeRegenerationId
        streamingPublisher?.flush()
        streamingPublisher?.close()
        streamingPublisher = null
        generationJob = null
        activeRegenerationId = null
        job.cancel()
        _state.update { it.copy(streamingText = "", streamingReasoning = "") }
        if (partialText.isEmpty() && partialReasoning.isEmpty()) {
            _state.update { it.copy(isGenerating = false) }
            return
        }
        scope.launch {
            try {
                val st = _state.value
                val session = st.session ?: run {
                    _state.update { it.copy(isGenerating = false) }
                    return@launch
                }
                val character = st.character
                val parts = MessageReasoning.fromResponse(partialText, partialReasoning)
                val processedPartial = withContext(Dispatchers.Default) {
                    CharacterRegexApplier.applyNormal(
                        globalScripts = dataStore.readGlobalRegexScripts(),
                        text = parts.body,
                        role = MessageRole.Character,
                        character = character,
                        preset = st.preset,
                        userName = st.personaName,
                        depth = 0,
                    )
                }
                val messages = session.messages
                val newMessages = if (regenId != null) {
                    val idx = messages.indexOfFirst { it.id == regenId }
                    if (idx >= 0) {
                        messages.toMutableList().also { list ->
                            list[idx] = CharacterRegexApplier.markNormalProcessed(
                                list[idx].withRegeneratedSwipe(processedPartial).withGenerationReasoning(
                                    parts, partialText, partialReasoning, "interrupted", true,
                                ),
                            )
                        }
                    } else {
                        messages
                    }
                } else {
                    messages + CharacterRegexApplier.markNormalProcessed(
                        ChatMessage(
                            id = ChatSessionInit.generateMessageId(),
                            role = MessageRole.Character,
                            name = character?.name ?: "助手",
                            content = processedPartial,
                            createdAtMillis = System.currentTimeMillis(),
                            swipes = listOf(processedPartial),
                            swipeIndex = 0,
                            metadata = buildJsonObject { put("interrupted", true) },
                        ).withGenerationReasoning(parts, partialText, partialReasoning, "interrupted", false),
                    )
                }
                persist(session, session.copy(messages = newMessages))
                // 停止生成的半截楼层也算定稿：标签齐了照样出图卡。
                (regenId ?: newMessages.lastOrNull()?.id)?.let { finalizedId ->
                    runCatching {
                        mediaCoordinator.onMessageFinalized(
                            session.copy(messages = newMessages), finalizedId,
                        )
                    }
                }
                _state.update { it.copy(isGenerating = false, streamingText = "", streamingReasoning = "") }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isGenerating = false,
                        streamingText = "",
                        streamingReasoning = "",
                        error = e.message,
                        unread = !windowVisible,
                    )
                }
            }
        }
    }

    private fun launchGeneration(
        session: ChatSession,
        character: CharacterCard,
        persona: Persona,
        runtime: GenerationRuntimeSnapshot,
        globalRegex: kotlinx.serialization.json.JsonArray,
        userInputMessage: ChatMessage,
        requestMessages: List<ChatMessage>,
        macroMessages: List<ChatMessage>,
        regenerationTargetId: String?,
    ) {
        activeRegenerationId = regenerationTargetId
        generationJob = scope.launch {
            var publisher: StreamingTextPublisher? = null
            // 流式媒体扫描的累积缓冲与节流（与正文 ChatGenerationCoordinator 同口径）。
            var lastStreamTriggerAt = 0L
            val streamScanText = StringBuilder()
            try {
                val meta = session.wechatBranchMeta() ?: return@launch
                val activeBooks = app.tellev.feature.chat.ChatTavernStorage.activeWorldBooks(
                    runtime.activeWorldBooks, runtime.worldBooks, character, session,
                )
                val initialized = ChatSessionInit.run { session.withTavernInitVariables(character, activeBooks) }
                val promptSession = if (initialized != session) persist(session, initialized) else session
                val promptMeta = promptSession.wechatBranchMeta() ?: meta
                val activeBooksNow = app.tellev.feature.chat.ChatTavernStorage.activeWorldBooks(
                    runtime.activeWorldBooks, runtime.worldBooks, character, promptSession,
                )
                val supportingCast = resolveCharacterCast(character, dataStore)
                val supportingBooks = supportingCast.flatMap { member ->
                    app.tellev.feature.chat.ChatTavernStorage.activeWorldBooks(
                        emptyList(), runtime.worldBooks, member, null,
                    )
                }
                val tempEntries = branchTempWorldEntries(promptSession.id, promptMeta)
                val branchBook = tempEntries.takeIf { it.isNotEmpty() }?.let { entries ->
                    WorldBook(id = "wx-branch-${promptSession.id}", name = "剧情分支材料", entries = entries)
                }
                val worldBooks = (activeBooksNow + supportingBooks + listOfNotNull(branchBook)).distinctBy { it.id }
                val preset = runtime.preset
                val config = runtime.providerConfig
                val runtimeState = app.tellev.feature.chat.ChatUiState(
                    globalRegexScripts = globalRegex,
                    characters = runCatching { dataStore.listCharacters() }.getOrDefault(emptyList()),
                    selectedCharacter = character,
                    currentSession = promptSession,
                    messages = promptSession.messages,
                    selectedProvider = runtime.selectedProviderId,
                    providerConfig = config,
                    personas = runtime.personas,
                    selectedPersona = persona,
                    worldBooks = runtime.worldBooks,
                    disabledWorldIds = runtime.disabledWorldIds,
                    presets = runtime.presets,
                    selectedPreset = preset,
                )
                val promptRequest = PromptBuildRequest(
                    character = character,
                    globalRegexScripts = globalRegex,
                    supportingCharacters = supportingCast,
                    persona = persona,
                    messages = requestMessages,
                    worldBooks = worldBooks,
                    preset = preset,
                    userInput = userInputMessage.reasoningParts().body,
                    macroMessages = macroMessages,
                    inputAlreadyInHistory = false,
                    attachments = if (regenerationTargetId == null) userInputMessage.attachments else emptyList(),
                    providerType = config.providerType,
                    metadata = JsonObject(
                        ChatPromptBuilder.buildPromptMetadata(
                            state = runtimeState,
                            config = config,
                            preset = preset,
                            session = promptSession,
                            extensionHost = extensionHost,
                            dataStore = dataStore,
                            promptEngine = promptEngine,
                        ) + ("userInputNormalProcessed" to JsonPrimitive(
                            CharacterRegexApplier.isNormalProcessed(userInputMessage),
                        )),
                    ),
                )
                // 分支位置声明尾部（2026-12-28 二期）：微信书不在分支请求里（隔离不变），
                // 分支此前从未被教过 <location> 与 <CurrentDateTime>——这里按分支元数据现算
                // 一段尾部（位置规则 + 时间标签），替换掉取不到微信书 tailPrompt 的兜底结果。
                val branchTail = WechatLocationPrompt.branchTailSection(
                    data = wechatData(),
                    meta = promptMeta,
                    timeTag = wechatSettings().promptText(WechatPromptSlot.TIME_TAG),
                )
                val promptResult = ChatPromptBuilder.buildPromptWithSessionScope(promptRequest, promptSession, promptEngine)
                    .let { result ->
                        val books = runtime.activeWorldBooks
                        result.copy(
                            tailPrompt = branchTail ?: result.tailPrompt,
                            tailContextPrompt = books.firstNotNullOfOrNull { it.tailContextPrompt },
                        )
                    }
                persistTemplateVars(promptResult.promptTemplateVariableUpdates, promptSession.id)
                ChatPromptBuilder.emitPromptDiagnostics(promptResult, extensionHost)

                val adapter = providerRegistry.require(config.providerType)
                val prepared = ChatCompletionEvents.prepare(
                    extensionHost, config,
                    GenerateRequest(
                        prompt = promptResult,
                        preset = preset,
                        attachments = if (regenerationTargetId == null) userInputMessage.attachments else emptyList(),
                        stream = true,
                    ),
                    adapter,
                )
                persistTemplateVars(prepared.request.prompt.promptTemplateVariableUpdates, promptSession.id)
                val flow = adapter.streamGenerate(prepared.config, prepared.request)
                val pub = StreamingTextPublisher(CoroutineScope(coroutineContext)) { body, reasoning ->
                    _state.update {
                        if (it.isGenerating) it.copy(streamingText = body, streamingReasoning = reasoning) else it
                    }
                }
                publisher = pub
                streamingPublisher = pub

                flow.collect { chunk ->
                    when (chunk) {
                        is GenerateChunk.Delta -> {
                            pub.append(chunk.text, chunk.reasoning)
                            // 流式媒体触发（正文同款节流）：生成中就把 [image] 标签送去排队，
                            // 楼层落地后由 onMessageFinalized 把结果挂进图卡。
                            val now = System.currentTimeMillis()
                            if (now - lastStreamTriggerAt >= STREAM_TRIGGER_INTERVAL_MILLIS) {
                                lastStreamTriggerAt = now
                                val snapshot = streamScanText.toString()
                                val isRegen = regenerationTargetId != null
                                scope.launch {
                                    runCatching { mediaCoordinator.onStreamingText(session.id, snapshot, isRegen) }
                                }
                            }
                        }
                        is GenerateChunk.Completed -> {
                            pub.flush()
                            pub.close()
                            val rawFinalText = chunk.text
                            val parts = MessageReasoning.fromResponse(rawFinalText, chunk.reasoning)
                            val latest = _state.value.session ?: promptSession
                            val processedFinal = withContext(Dispatchers.Default) {
                                promptEngine.processChatText(
                                    parts.body, MessageRole.Character, character, preset,
                                    ChatTextProcessing.context(
                                        character, latest, persona.name, persona, globalRegex,
                                        worldBooks = activeBooksNow,
                                    ),
                                    expandMacros = false,
                                )
                            }
                            val finalText = processedFinal.text
                            if (finalText.isBlank()) {
                                _state.update {
                                    it.copy(
                                        isGenerating = false,
                                        streamingText = "",
                                        streamingReasoning = "",
                                        error = UiStrings.get(S.chatgenco_empty_reply),
                                    )
                                }
                                return@collect
                            }
                            val baseSession = _state.value.session ?: latest
                            val baseMessages = baseSession.messages
                            val finalMessages = if (regenerationTargetId != null) {
                                val idx = baseMessages.indexOfFirst { it.id == regenerationTargetId }
                                if (idx >= 0) {
                                    baseMessages.toMutableList().also { list ->
                                        list[idx] = CharacterRegexApplier.markNormalProcessed(
                                            list[idx].withRegeneratedSwipe(finalText).withGenerationReasoning(
                                                parts, rawFinalText, chunk.reasoning, chunk.finishReason, true,
                                            ),
                                        )
                                    }
                                } else {
                                    baseMessages
                                }
                            } else {
                                baseMessages + CharacterRegexApplier.markNormalProcessed(
                                    ChatMessage(
                                        id = ChatSessionInit.generateMessageId(),
                                        role = MessageRole.Character,
                                        name = character.name,
                                        content = finalText,
                                        createdAtMillis = System.currentTimeMillis(),
                                        swipes = listOf(finalText),
                                        swipeIndex = 0,
                                        variables = listOfNotNull(
                                            ChatPromptBuilder.templateMessageVariables(promptResult, prepared.request.prompt),
                                        ),
                                    ).withGenerationReasoning(parts, rawFinalText, chunk.reasoning, chunk.finishReason, false),
                                )
                            }
                            val finalSession = baseSession.copy(
                                messages = finalMessages,
                                metadata = JsonObject(baseSession.metadata + ("variables" to processedFinal.localVariables)),
                            )
                            persist(baseSession, finalSession)
                            // 楼层定稿 → 媒体扫描落卡（流式没排上的这里补扫）。
                            (regenerationTargetId ?: finalMessages.lastOrNull()?.id)?.let { finalizedId ->
                                runCatching { mediaCoordinator.onMessageFinalized(finalSession, finalizedId) }
                            }
                            activeRegenerationId = null
                            _state.update {
                                it.copy(
                                    isGenerating = false,
                                    streamingText = "",
                                    streamingReasoning = "",
                                    unread = !windowVisible,
                                )
                            }
                        }
                        is GenerateChunk.Failed -> {
                            pub.close()
                            activeRegenerationId = null
                            _state.update {
                                it.copy(
                                    isGenerating = false,
                                    streamingText = "",
                                    streamingReasoning = "",
                                    error = UiStrings.get(S.chatgenco_generate_failed, chunk.error.message),
                                    unread = !windowVisible,
                                )
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                // stopGeneration 负责落半截内容。
            } catch (e: Exception) {
                activeRegenerationId = null
                _state.update {
                    it.copy(
                        isGenerating = false,
                        streamingText = "",
                        streamingReasoning = "",
                        error = UiStrings.get(S.chatgenco_error_generic, e.message),
                        unread = !windowVisible,
                    )
                }
            } finally {
                publisher?.close()
                if (streamingPublisher === publisher) streamingPublisher = null
                if (generationJob === kotlinx.coroutines.currentCoroutineContext()[Job]) {
                    generationJob = null
                    activeRegenerationId = null
                    _state.update {
                        if (it.isGenerating) it.copy(isGenerating = false, streamingText = "", streamingReasoning = "") else it
                    }
                }
            }
        }
    }

    private suspend fun persistTemplateVars(
        updates: app.tellev.core.prompt.PromptTemplateVariableUpdates,
        sessionId: String,
    ) {
        updates.local?.let { local ->
            val cur = _state.value.session?.takeIf { it.id == sessionId }
            if (cur != null) {
                persist(cur, cur.withPromptTemplateVariables(local))
            }
        }
        updates.global?.let { promptEngine.persistGlobalPromptTemplateVariables(it) }
    }

    // ------------------------------------------------------------------
    // 楼层操作（前缀只读：index <= meta.anchorIndex 一律拒绝）
    // ------------------------------------------------------------------

    fun swipeMessage(index: Int, direction: Int) {
        val st = _state.value
        val meta = st.meta ?: return
        if (st.branchEnded() || st.isGenerating || index <= meta.anchorIndex) return
        scope.launch {
            val session = _state.value.session ?: return@launch
            val msg = session.messages.getOrNull(index) ?: return@launch
            val swipes = msg.swipes
            if (swipes.size <= 1) return@launch
            val target = (msg.swipeIndex + direction).coerceIn(0, swipes.lastIndex)
            if (target == msg.swipeIndex) return@launch
            val updated = session.messages.toMutableList().also {
                it[index] = msg.copy(swipeIndex = target, content = swipes[target])
            }
            persist(session, session.copy(messages = updated))
        }
    }

    fun editMessage(index: Int, content: String) {
        val st = _state.value
        val meta = st.meta ?: return
        if (st.branchEnded() || st.isGenerating || index <= meta.anchorIndex) return
        scope.launch {
            val session = _state.value.session ?: return@launch
            val msg = session.messages.getOrNull(index) ?: return@launch
            val swipes = msg.swipes.ifEmpty { listOf(msg.content) }.toMutableList()
            val slot = msg.swipeIndex.coerceIn(0, swipes.lastIndex)
            swipes[slot] = content
            val edited = CharacterRegexApplier.markNormalProcessed(
                msg.copy(content = content, swipes = swipes.toList(), swipeIndex = slot),
            )
            val updated = session.messages.toMutableList().also { it[index] = edited }
            val committed = persist(session, session.copy(messages = updated))
            // 编辑后重扫该楼（正文同口径）：删了标签要撤卡，补了标签要出图。
            runCatching { mediaCoordinator.onMessageFinalized(committed, edited.id) }
        }
    }

    fun deleteMessage(index: Int) {
        val st = _state.value
        val meta = st.meta ?: return
        if (st.branchEnded() || st.isGenerating || index <= meta.anchorIndex) return
        scope.launch {
            val session = _state.value.session ?: return@launch
            val removed = session.messages.getOrNull(index) ?: return@launch
            val updated = session.messages.filterIndexed { i, _ -> i != index }
            persist(session, session.copy(messages = updated))
            runCatching { mediaCoordinator.removeForMessages(session.id, setOf(removed.id)) }
        }
    }

    // ------------------------------------------------------------------
    // 结算式融入
    // ------------------------------------------------------------------

    /**
     * 结束分支（2026-12-29）：落 `endedAtMillis` 后分支只读——不能聊天、生成、总结、撤销、
     * 编辑删除；主角的微信聊天对主线恢复可见（WechatStoryBridge 不再给已结束分支下发静音）。
     * 生成中的流先停（半截楼层按「停止生成」口径落盘），再落结束标记。
     */
    fun endBranch() {
        val st = _state.value
        val session = st.session ?: return
        val meta = st.meta ?: return
        if (meta.endedAtMillis > 0) return
        if (st.isGenerating) stopGeneration()
        scope.launch {
            try {
                val endedMeta = meta.copy(endedAtMillis = wechatData().nowMillis)
                persist(session, session.copy(
                    metadata = JsonObject(session.metadata + (TELLEV_BRANCH_META_KEY to encodeBranchMeta(endedMeta))),
                ))
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message) }
            }
        }
    }

    fun requestSummary(fromFloor: Int, toFloor: Int) {
        val st = _state.value
        if (st.mergeSummarizing || st.mergeWriting || st.isGenerating) return
        if (st.branchEnded()) return
        val session = st.session ?: return
        val meta = st.meta ?: return
        val firstAllowed = (meta.anchorIndex + 1).coerceAtLeast(0)
        val lastIndex = session.messages.lastIndex
        if (lastIndex < firstAllowed) {
            _state.update { it.copy(mergeError = UiStrings.get(S.wx_branch_merge_no_floors)) }
            return
        }
        val from = fromFloor.coerceIn(firstAllowed, lastIndex)
        val to = toFloor.coerceIn(from, lastIndex)
        _state.update { it.copy(mergeSummarizing = true, mergeError = null, mergeNotice = null) }
        scope.launch {
            try {
                val settings = wechatSettings()
                val slotText = settings.promptText(WechatPromptSlot.STORY_BRANCH_SUMMARY)
                val prompt = WechatStoryBranchSummary.buildSummaryPrompt(session, meta, from, to, slotText)
                val task = WxModuleTask(
                    kind = WxModuleTaskKinds.STORY_BRANCH_SUMMARY,
                    prompt = prompt,
                    userTurn = WechatStoryBranchSummary.USER_TURN,
                    validate = { WechatStoryBranchSummary.hasSummaryPayload(it) },
                )
                val reply = runWechatTask(wechatData(), task)
                if (!reply.ok) {
                    _state.update {
                        it.copy(
                            mergeSummarizing = false,
                            mergeError = UiStrings.get(S.wx_branch_merge_failed, reply.error.orEmpty()),
                        )
                    }
                    return@launch
                }
                val parsed = WechatStoryBranchSummary.parseBranchSummary(reply.text)
                if (parsed == null) {
                    _state.update {
                        it.copy(
                            mergeSummarizing = false,
                            mergeError = UiStrings.get(S.wx_branch_merge_failed, "unparseable"),
                        )
                    }
                    return@launch
                }
                _state.update {
                    it.copy(
                        mergeSummarizing = false,
                        mergeDraft = BranchMergeDraft(
                            fromFloor = from,
                            toFloor = to,
                            points = parsed.points,
                            recap = parsed.recap,
                            // 预设模式的「小总结」包裹标签：落主线时包在回顾正文外（确认页会显示）。
                            summaryTag = if (settings.presetMode) {
                                WechatStoryBranchSummary.detectSummaryTag(settings.presetModePresetJson)
                            } else {
                                null
                            },
                        ),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        mergeSummarizing = false,
                        mergeError = UiStrings.get(S.wx_branch_merge_failed, e.message.orEmpty()),
                    )
                }
            }
        }
    }

    fun writeMerge(recap: String) {
        val st = _state.value
        val draft = st.mergeDraft ?: return
        val clean = recap.trim()
        if (clean.isEmpty()) {
            _state.update { it.copy(mergeError = UiStrings.get(S.wx_branch_merge_recap_empty)) }
            return
        }
        if (st.mergeWriting) return
        if (st.branchEnded()) return
        val session = st.session ?: return
        val meta = st.meta ?: return
        _state.update { it.copy(mergeWriting = true, mergeError = null) }
        scope.launch {
            try {
                val mainBefore = runCatching { dataStore.readChatSession(meta.baseSessionId) }.getOrNull()
                val createdAt = mainBefore?.messages?.lastOrNull()?.createdAtMillis
                    ?: session.messages.getOrNull(draft.toFloor)?.createdAtMillis
                    ?: 0L
                val message = WechatStoryBranchSummary.buildNarratorMessage(
                    branchId = session.id,
                    protagonistName = meta.protagonistName,
                    fromFloor = draft.fromFloor,
                    toFloor = draft.toFloor,
                    recap = clean,
                    messageId = ChatSessionInit.generateMessageId(),
                    createdAtMillis = createdAt,
                    summaryTag = draft.summaryTag,
                )
                val main = appendMainFloor(meta.baseSessionId, message)
                if (main == null) {
                    _state.update {
                        it.copy(
                            mergeWriting = false,
                            mergeError = UiStrings.get(
                                S.wx_branch_merge_write_failed,
                                UiStrings.get(S.wx_branch_merge_main_busy),
                            ),
                        )
                    }
                    return@launch
                }
                val mainFloorNumber = main.messages.indexOfFirst { it.id == message.id }
                    .takeIf { it >= 0 }?.plus(1)
                val updatedMeta = WechatStoryBranchSummary.afterMerge(
                    meta = meta,
                    fromFloor = draft.fromFloor,
                    toFloor = draft.toFloor,
                    mainFloorId = message.id,
                    summaryText = clean,
                    atMillis = wechatData().nowMillis,
                )
                val updatedSession = session.copy(
                    metadata = JsonObject(session.metadata + (TELLEV_BRANCH_META_KEY to encodeBranchMeta(updatedMeta))),
                )
                persist(session, updatedSession)
                _state.update {
                    it.copy(
                        mergeWriting = false,
                        mergeDraft = null,
                        mergeError = null,
                        mergeNotice = mainFloorNumber
                            ?.let { n -> UiStrings.get(S.wx_branch_merge_done, n) }
                            ?: UiStrings.get(S.wx_branch_merge_done_generic),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        mergeWriting = false,
                        mergeError = UiStrings.get(S.wx_branch_merge_write_failed, e.message.orEmpty()),
                    )
                }
            }
        }
    }

    fun undoLatestMerge() {
        val st = _state.value
        if (st.mergeWriting) return
        if (st.branchEnded()) return
        val session = st.session ?: return
        val meta = st.meta ?: return
        val last = meta.mergeHistory.lastOrNull() ?: return
        _state.update { it.copy(mergeWriting = true, mergeError = null, mergeNotice = null) }
        scope.launch {
            try {
                val main = removeMainFloor(meta.baseSessionId, last.mainFloorId)
                if (main == null) {
                    _state.update {
                        it.copy(
                            mergeWriting = false,
                            mergeError = UiStrings.get(
                                S.wx_branch_undo_failed,
                                UiStrings.get(S.wx_branch_merge_main_busy),
                            ),
                        )
                    }
                    return@launch
                }
                val updatedMeta = WechatStoryBranchSummary.afterUndoLatestMerge(meta)
                val updatedSession = session.copy(
                    metadata = JsonObject(session.metadata + (TELLEV_BRANCH_META_KEY to encodeBranchMeta(updatedMeta))),
                )
                persist(session, updatedSession)
                _state.update {
                    it.copy(
                        mergeWriting = false,
                        mergeError = null,
                        mergeNotice = UiStrings.get(S.wx_branch_undo_done),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        mergeWriting = false,
                        mergeError = UiStrings.get(S.wx_branch_undo_failed, e.message.orEmpty()),
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 媒体生图（预览面板 / 图卡重生成），口径与正文 ChatViewModel 的包装一致
    // ------------------------------------------------------------------

    fun regenerateMedia(recordId: String) = mediaCoordinator.regenerate(recordId)

    fun buildMediaPreview(
        messages: List<ChatMessage>,
        streamActive: Boolean,
        onReady: (app.tellev.feature.chat.MediaPreviewModel) -> Unit,
    ) = mediaCoordinator.buildPreviewModel(messages, streamActive, onReady)

    /** 重试「未生成/失败」条目；生成中的目标楼层标签还不稳定，拒绝并让调用方提示。 */
    fun retryMediaPending(
        messages: List<ChatMessage>,
        isGenerating: Boolean,
        item: app.tellev.feature.chat.MediaPreviewItem.Pending,
    ): Boolean {
        if (isGenerating && messages.lastOrNull()?.id == item.messageId) return false
        mediaCoordinator.retryUnfulfilled(item)
        return true
    }

    fun regenerateMediaFloor(floorIndex: Int, messageId: String) =
        mediaCoordinator.regenerateFloor(floorIndex, messageId)

    fun mediaFloorTagsText(session: ChatSession, messageId: String, onReady: (String) -> Unit) =
        mediaCoordinator.floorTagsText(session, messageId, onReady)

    fun dispose() {
        streamingPublisher?.close()
        streamingPublisher = null
        generationJob?.cancel()
        generationJob = null
        mediaCoordinator.clearSession()
        scope.cancel()
    }
}