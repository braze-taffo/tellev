package app.tellev.core.wechat

import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.capabilities.syncStory
import app.tellev.core.plugin.builtin.PluginAwareLlmBridge
import app.tellev.core.plugin.builtin.buildForConsumer
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX
import app.tellev.core.media.DEFAULT_MEDIA_VIDEO_TAG_REGEX
import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.media.MediaPromptPipeline
import app.tellev.core.media.MediaTagScanner
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.provider.ModelListHttpFailure
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.provider.ProviderDefaults
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.ProviderStatus
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.text.SimpleDateFormat

/**
 * Phone-side communication engine: silent LLM requests (no chat floors) + media generation for
 * `[image]`/`[video]` tags, reusing the app's shared ComfyUI pipeline. The chat request assembles
 * jailbreak + chat rules + phone world books + personas + story background + window history in a
 * single system prompt and one user turn, mirroring how a person opens WeChat and reads the
 * conversation before replying.
 */

/** SecretStore id of the 独立 API key (not in the settings json, same discipline as the main keys). */
const val WX_CUSTOM_API_KEY_SECRET_ID = "wechat-custom-api-key"

class WechatComms(
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val secretStore: SecretStore,
    private val settingsStore: WechatSettingsStore,
    private val store: WechatStore,
    private val mediaRunner: MediaGenerationRunner,
    private val mediaSettingsStore: MediaGenSettingsStore,
    /**
     * 正文同款提示词引擎：预设模式（presetMode）的聊天回复走它渲染预设条目。可注入：
     * JVM 单测不接引擎链路时留空（预设模式请求会报「预设读不出」错误）。
     */
    private val promptEngine: PromptEngine? = null,
    /**
     * AI 头像出图后的裁剪落盘。可注入：JVM 单测跑不出图链路时换假的。
     */
    private val avatarCropper: AvatarImageCropper = AndroidAvatarImageCropper,
    /**
     * App 级「使用微信」开关的实时读数。false 时一切生成/写入停摆：入口直接返回
     * 「未启用」不发请求；已发出的请求在返回落盘前再查一次，关闭后结果丢弃
     * （关闭 = 微信数据冻结）。默认恒真，便于单测。
     */
    internal val pluginHub: PluginHub? = null,
    internal val actor: String = "tellev.wechat",
    internal val upstream: app.tellev.core.plugin.PluginCallContext? = null,
    private val enabled: () -> Boolean = { true },
) {

    private val storyInputs = app.tellev.core.plugin.builtin.StoryInputs(dataStore, pluginHub, actor, upstream)
    private val routedMedia by lazy {
        app.tellev.core.plugin.capabilities.RoutedMediaGenerator(pluginHub, actor, dataStore.layout, mediaRunner, upstream)
    }
    private fun can(permission: app.tellev.core.plugin.PluginPermission): Boolean {
        val hub = pluginHub ?: return true
        return (upstream?.callerChain.orEmpty() + actor).all { id ->
            hub.isPluginEnabled(id) && hub.permissionStore.isGranted(id, permission)
        }
    }
    private fun mediaAvailable(type: String, configured: Boolean): Boolean {
        if (pluginHub == null) return configured
        if (!can(app.tellev.core.plugin.PluginPermission.MEDIA)) return false
        val route = routedMedia.selection(type) ?: return false
        return !route.builtIn || configured
    }

    /** 微信被总开关关掉时的统一失败文案。 */
    private val disabledError: String
        get() = UiStrings.get(S.wx_error_wechat_disabled)

    private val json = Json { ignoreUnknownKeys = true }
    internal val credentials = WechatApiCredentials(secretStore)

    /** Outcome of an attempted generation; [error] is a user-presentable message. */
    data class SendResult(
        val ok: Boolean,
        val error: String? = null,
        /** 本轮回复里写了 [视频来电]：待处理来电已置（调用方据此跳过「新消息」播报）。 */
        val incomingCall: Boolean = false,
    ) {
        companion object {
            val Ok = SendResult(true)
            fun fail(message: String) = SendResult(false, message)
        }
    }

    /** Result of one 「AI 代发」 round: how many messages went out and which lines were dropped. */
    data class ComposeResult(
        val ok: Boolean,
        val error: String? = null,
        val sent: Int = 0,
        val dropped: List<WechatProxySendOps.Dropped> = emptyList(),
    ) {
        companion object {
            fun fail(message: String, dropped: List<WechatProxySendOps.Dropped> = emptyList()) =
                ComposeResult(false, message, 0, dropped)
        }
    }

    /** Outcome of one wallet-initialization round; [error] is a user-presentable message. */
    data class WalletResult(val ok: Boolean, val error: String? = null) {
        companion object {
            val Ok = WalletResult(true)
            fun fail(message: String) = WalletResult(false, message)
        }
    }

    /** Result of an AI contact generation round. */
    data class ContactsResult(val contacts: List<WxContact>, val error: String? = null)

    /** Result of a moments request (refresh or 生成互动). */
    data class MomentsResult(
        val ok: Boolean,
        val error: String? = null,
        val addedPosts: Int = 0,
        val addedComments: Int = 0,
        val addedLikes: Int = 0,
        /** Lines whose author or referenced post matched nothing on the phone. */
        val unrouted: Int = 0,
        /** What each skipped line was, for the notice. */
        val skipped: List<WechatMomentsOps.SkippedLine> = emptyList(),
    )

    // ----------------------------------------------------------------------
    // Provider resolution
    // ----------------------------------------------------------------------

    /** The provider config phone requests use: the main selection, or the phone's own custom fields. */
    private data class ModelSession(
        val id: String, val config: ProviderConfig, val route: PluginAwareLlmBridge.Route,
    ) {
        val providerType get() = config.providerType
    }

    private suspend fun modelSession(sessionId: String, settings: WechatSettings): ModelSession? {
        if (upstream?.sessionId != null && upstream.sessionId != sessionId) return null
        val binding = pluginHub?.binding(Services.LLM_GENERATE, actor)
        val config = resolveProviderConfig(settings) ?: return null
        val route = PluginAwareLlmBridge.route(pluginHub, config, actor)
        if (route.binding != binding) return null
        return ModelSession(sessionId, config, route)
    }

    suspend fun resolveProviderConfig(settings: WechatSettings): ProviderConfig? {
        if (!can(PluginPermission.LLM_INVOKE) || !can(PluginPermission.WORLDBOOK_READ)) return null
        if (pluginHub?.externalModel(actor) == true) {
            // An independent JS model can work without any native endpoint or credential.
            val profile = settings.customApiProfiles.firstOrNull { it.id == settings.customActiveProfileId }
                ?: settings.customApiProfiles.firstOrNull()
            return ProviderConfig(
                providerType = ProviderCatalog.OPENAI_COMPATIBLE, baseUrl = "",
                model = if (settings.apiMode == WX_API_CUSTOM) profile?.model ?: settings.customModel else null,
            )
        }
        if (!can(PluginPermission.NETWORK)) return null
        if (settings.apiMode == WX_API_CUSTOM) {
            // 独立 API：取当前激活的配置（id 失效回退第一份），密钥按配置存 SecretStore；
            // 配置列表为空时回退旧版单字段（升级前的存档兜底）。
            val active = settings.customApiProfiles.firstOrNull { it.id == settings.customActiveProfileId }
                ?: settings.customApiProfiles.firstOrNull()
            val baseUrl = (active?.baseUrl ?: settings.customBaseUrl).trim()
            val modelsPath = active?.modelsPath ?: settings.customModelsPath
            val chatPath = active?.chatPath ?: settings.customChatPath
            if (!WechatApiCredentials.validEndpoint(baseUrl, modelsPath, chatPath)) return null
            val key = try {
                credentials.load(active?.id ?: WX_API_LEGACY_PROFILE_ID, baseUrl)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return null
            }
            return customApiConfig(
                baseUrl = baseUrl,
                key = key,
                model = active?.model ?: settings.customModel,
                modelsPath = modelsPath,
                chatPath = chatPath,
                extraBodyJson = active?.extraBodyJson.orEmpty(),
            )
        }
        return try {
            val providerId = secretStore.readSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID)
                ?: ProviderCatalog.OPENAI_COMPATIBLE
            ProviderConfigPersistence.loadProviderConfig(secretStore, providerId)?.takeIf { it.baseUrl.isNotBlank() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 独立 API 的配置：openai-compatible 协议，模型列表/对话路径走 options
     * （适配器的 endpoint() 会处理 base 与 path 的 /v1 去重）。
     * supportsModelListing=false：关掉 checkStatus 的「模型列表通即算通」捷径，
     * 测试连接必须真打对话接口——中转站常见 /v1/models 通但对话路径另填，捷径会给出假阳性。
     * extraBodyJson 是附加请求体 JSON 文本，解析成对象放进 options["extraBody"]（适配器在
     * 构造 body 末尾合并，可覆盖 temperature 等同名参数）；空串或非法 JSON 忽略。
     */
    fun customApiConfig(
        baseUrl: String,
        key: String,
        model: String,
        modelsPath: String,
        chatPath: String,
        extraBodyJson: String = "",
    ): ProviderConfig =
        ProviderConfig(
            providerType = ProviderCatalog.OPENAI_COMPATIBLE,
            baseUrl = baseUrl.trim(),
            apiKey = key.trim().takeIf { it.isNotBlank() },
            model = model.trim().takeIf { it.isNotBlank() },
            options = buildJsonObject {
                put("modelsPath", kotlinx.serialization.json.JsonPrimitive(modelsPath.trim().ifBlank { "/v1/models" }))
                put("chatCompletionsPath", kotlinx.serialization.json.JsonPrimitive(chatPath.trim().ifBlank { "/v1/chat/completions" }))
                put("supportsModelListing", kotlinx.serialization.json.JsonPrimitive(false))
                parseExtraBody(extraBodyJson)?.let { put("extraBody", it) }
            },
        )

    /** 附加请求体文本 → JsonObject；空串/非法 JSON/非对象返回 null（坏配置不能让整次生成失败）。 */
    private fun parseExtraBody(text: String): JsonObject? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
    }

    /** Check unsaved edits as well as stored profiles before starting a request. */
    suspend fun testCustomApi(config: ProviderConfig): ProviderStatus = withContext(Dispatchers.IO) {
        if (!WechatApiCredentials.validEndpoint(config.baseUrl, config.path("chatCompletionsPath"), config.path("modelsPath"))) {
            return@withContext ProviderStatus(false, UiStrings.get(S.wx_api_invalid_endpoint))
        }
        try {
            app.tellev.core.plugin.builtin.ModelDirectory(
                pluginHub, actor, upstream?.callerChain.orEmpty(), upstream,
            ).status(providerRegistry, config)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ProviderStatus(false, UiStrings.get(S.wx_error_generation_failed))
        }
    }

    private fun ProviderConfig.path(key: String) = (options[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    /** Report HTTP failures without copying request URLs, response bodies or credentials into UI. */
    suspend fun fetchCustomModels(config: ProviderConfig): Result<List<String>> = withContext(Dispatchers.IO) {
        val path = config.path("modelsPath").ifBlank { "/v1/models" }
        if (!WechatApiCredentials.validEndpoint(config.baseUrl, path)) {
            return@withContext Result.failure(IllegalArgumentException(UiStrings.get(S.wx_api_invalid_endpoint)))
        }
        try {
            val exact = config.copy(options = JsonObject(config.options + ("requireModelsResponse" to JsonPrimitive(true))))
            val models = app.tellev.core.plugin.builtin.ModelDirectory(
                pluginHub, actor, upstream?.callerChain.orEmpty(), upstream,
            ).models(providerRegistry, exact)
            val ids = models.map { it.id }.filter {
                it.isNotBlank() && it.length <= 512 && (config.apiKey.isNullOrEmpty() || !it.contains(config.apiKey))
            }.take(1024)
            if (ids.isEmpty()) Result.failure(IllegalStateException(UiStrings.get(S.wx_api_models_unavailable)))
            else Result.success(ids)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val http = (failure as? ModelListHttpFailure) ?: (failure.cause as? ModelListHttpFailure)
            Result.failure(IllegalStateException(http?.message ?: UiStrings.get(S.wx_api_models_unavailable)))
        }
    }

    // ----------------------------------------------------------------------
    // Chat reply generation
    // ----------------------------------------------------------------------

    /**
     * Read one phone document as stored. The user info is the phone's own copy (跟随正文身份
     * copies it once, see [withPersonaCopied]) — prompts see exactly what the phone keeps.
     */
    private suspend fun readPhone(sessionId: String): WechatData =
        store.read(sessionId)

    /**
     * Generate one reply for [chatId] and append the parsed messages. Media tags in the reply
     * become media messages whose generation continues in the background. [windowOpen] is read
     * when the reply **lands** (generation takes seconds — the user may have left meanwhile):
     * false counts the fresh messages as unread (the reply arrived elsewhere, it owes a badge).
     */
    suspend fun replyToChat(
        sessionId: String,
        chatId: String,
        windowOpen: () -> Boolean = { true },
        /** Given, the reply's pictures / videos generate in this scope and this returns at once. */
        mediaScope: CoroutineScope? = null,
        onMediaSettled: suspend () -> Unit = {},
    ): SendResult {
        val result = runChatRound(sessionId, chatId, windowOpen, mediaScope, onMediaSettled, callRound = null)
        return if (result.ok) {
            SendResult(true, incomingCall = result.incomingCall)
        } else {
            SendResult.fail(result.error ?: UiStrings.get(S.wx_error_generation_failed))
        }
    }

    /**
     * 通话场景一轮回复的参数（§3.2 视频通话设计文档）。内存态通话会话由调用方（通话页 /
     * ViewModel）持有，不落盘——帧的提示词链只活在内存里，快照只需最后一张图。
     */
    data class VideoCallRound(
        val callId: String,
        /** 本轮请求时通话已进行的毫秒数（触发语境的 mm:ss）。 */
        val elapsedMillis: Long,
        /** 接通后对方先开口的第一轮。 */
        val opening: Boolean = false,
        /** 用户主叫的通话（决定首轮触发语境）。 */
        val outgoing: Boolean = false,
        /** 接通后由用户先开口（发起通话时填了第一句话，已落带 callId 的用户消息）。 */
        val userOpened: Boolean = false,
        /** 上一帧画面的提示词（语言随生图规则）；null = 本场还没有帧（首帧 AI 不声明就不出图）。 */
        val lastFramePrompt: String? = null,
        /** 上一帧的透视提示词（2026-12-21 通话三期）；兜底续帧沿用它再出一张透视图。 */
        val lastXrayPrompt: String? = null,
        /** 透视开关（输入框内，常开直到用户手动关掉）：开着时每轮强制画面行 + 透视提示词。 */
        val xrayOn: Boolean = false,
    )

    /** 一轮通话回复的结果：通话页据此推进帧链与挂断。 */
    data class CallRoundResult(
        val ok: Boolean,
        val error: String? = null,
        /** AI 回复里写了 [挂断]：调用方结束通话、落「通话时长」记录。 */
        val hangup: Boolean = false,
        /** 本轮帧的提示词（AI 声明的，或兜底续帧沿用的）：内存态帧链据此延续。 */
        val framePrompt: String? = null,
        /** 本轮帧的中文简述（AI 声明的帧才带）。 */
        val frameDeclare: String = "",
        /** 本轮帧是兜底续帧（AI 没声明 [图片]，沿用上一帧静默续帧，不落消息、不进上下文）。 */
        val frameFallback: Boolean = false,
        /** 本轮的透视提示词（AI 在画面行里写的 [image_xray]，或兜底续帧沿用的）；null = 本轮没有。 */
        val frameXrayPrompt: String? = null,
        /** 本轮回复里写了 [视频来电]：已置待处理来电（调用方的「新消息」提示据此跳过空轮）。 */
        val incomingCall: Boolean = false,
        /** 本轮解析出的话题卡（§8.6，`<topics>` 块；最多 3 条）。空 = 没带话题。 */
        val topicCards: List<String> = emptyList(),
        /**
         * 本轮 AI 用的道具（2026-12-21 修正轮）：（道具，次数）按出现顺序。调用方（VM）
         * 排队播特效——最小化时攒着，展开后按间隔逐个播。
         */
        val props: List<Pair<WxCallProp, Int>> = emptyList(),
    ) {
        companion object {
            fun fail(message: String) = CallRoundResult(ok = false, error = message)
        }
    }

    /**
     * 通话场景的一轮回复（[replyToChat] 的通话变体，§3.2）：同一条请求路径，仅 user turn
     * 尾部追加触发语境与通话规则（§4.1/§4.3，追加不替换）、预设模式尾注换成通话变体；
     * 落库时台词带 [VideoCallRound.callId]，显式声明的 `[图片]` 行改道成帧生成（§3.3，
     * 完成后落带 callId 的 image 消息；AI 未声明时兜底续帧只换画面不落消息）。
     * 帧生成在 [mediaScope] 里跑（通话被挂断时调用方取消 scope，在途帧随之丢弃）；
     * [onFrameSettled] 在每帧落定（成功或失败）后跑。
     */
    suspend fun replyToCall(
        sessionId: String,
        chatId: String,
        callRound: VideoCallRound,
        windowOpen: () -> Boolean = { true },
        mediaScope: CoroutineScope? = null,
        onFrameSettled: suspend () -> Unit = {},
        /** 透视图开始 / 结束生成（2026-12-21 修正轮）：顶部转圈在主帧落地后还要继续转。 */
        onXrayStarted: suspend () -> Unit = {},
        onXraySettled: suspend () -> Unit = {},
    ): CallRoundResult = runChatRound(sessionId, chatId, windowOpen, mediaScope, onFrameSettled, callRound, onXrayStarted, onXraySettled)

    private suspend fun runChatRound(
        sessionId: String,
        chatId: String,
        windowOpen: () -> Boolean,
        mediaScope: CoroutineScope?,
        onMediaSettled: suspend () -> Unit,
        callRound: VideoCallRound?,
        onXrayStarted: suspend () -> Unit = {},
        onXraySettled: suspend () -> Unit = {},
    ): CallRoundResult {
        if (!enabled()) return CallRoundResult.fail(disabledError)
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val config = modelSession(sessionId, settings)
            ?: return CallRoundResult.fail(UiStrings.get(S.wx_error_no_provider))
        val chat = data.chat(chatId) ?: return CallRoundResult.fail(UiStrings.get(S.wx_error_chat_missing))
        // Without a synced clock nothing on the phone may be dated: refuse rather than stamp
        // the real wall-clock time into a story that lives on its own timeline.
        if (!data.timeSynced) return CallRoundResult.fail(UiStrings.get(S.wx_error_time_not_synced))
        val latest = if (callRound == null) {
            WechatPromptKit.latestPrivateUserMessages(chat)
        } else {
            WechatPromptKit.latestUserMessages(chat)
        }
        // 通话首轮（接通后对方先开口）没有新的用户消息：触发语境由 callRound 携带（§4.3）。
        if (latest.isEmpty() && callRound?.opening != true) {
            return CallRoundResult.fail(UiStrings.get(S.wx_error_no_new_message))
        }
        // 通话互动增强（§8.6/§8.8）：话题卡开关决定是否追加规则与解析 <topics> 块；
        // 历史里有动作消息（act 非空）才追加「动作句不是台词」的说明。
        val topicCardsOn = settings.callTopicCards && callRound != null
        val hasActHistory = callRound != null && chat.messages.any { it.act != null }

        // Every time in the request is dated from the phone's shared clock, not the system one.
        val clock = data.nowMillis
        val peerGroupText = settings.peerGroupText(data, chat)
        val tier = settings.slotTier(chatPromptSlot(chat))

        // 通话回复整轮只有括号动作、没有说出口的台词时重试一次（接通首轮常见）：
        // 重试说明追加在通话规则之后（预设模式追加在优先级声明之前）。
        var retryNote = ""
        var attempt = 0
        var reply = ""
        while (true) {
            reply = if (settings.presetMode) {
                if (!can(PluginPermission.PRESET_READ) || !can(PluginPermission.PROMPT_MODIFY)) {
                    return CallRoundResult.fail(UiStrings.get(S.wx_error_preset_mode_unreadable))
                }
                // 预设模式：聊天回复走正文同款引擎管线，由导入的预设驱动（docs/WECHAT_PRESET_MODE_DESIGN.md）。
                // 预设读不出不静默回退旧路径——用户以为在用预设，回退会给出误导性的结果，直接报错。
                val engine = promptEngine
                    ?: return CallRoundResult.fail(UiStrings.get(S.wx_error_preset_mode_unreadable))
                val preset = WechatPromptKit.parseImportedPreset(settings.presetModePresetName, settings.presetModePresetJson, config.providerType)
                    ?: return CallRoundResult.fail(UiStrings.get(S.wx_error_preset_mode_unreadable))
                // 引擎的模板求值禁止主线程（正文在后台线程调 build），组装整段放 Default。
                val messages = withContext(Dispatchers.Default) {
                    buildPresetModeMessages(
                        sessionId, settings, data, chat, clock, config.providerType, preset, engine,
                        callRound, retryNote, topicCardsOn, hasActHistory,
                        xrayOn = callRound?.xrayOn == true && tierCallHasFrames(tier),
                    )
                }
                when (val generated = runGeneration(config, messages, settings, presetModeGenPreset(config, preset, settings))) {
                    is Generated.Text -> generated.value
                    Generated.Empty -> return CallRoundResult.fail(UiStrings.get(S.wx_error_empty_reply))
                    is Generated.Failed -> return CallRoundResult.fail(UiStrings.get(S.wx_error_generation_failed))
                }
            } else {
                val systemPrompt = buildChatPrompt(sessionId, settings, data, chat, clock, peerGroupText, callRound)
                // Same line format as the history block, then the format reminder (last thing read);
                // 通话场景再追加触发语境与通话规则（追加不替换，压轴顺序照旧）。
                val baseTurn = if (callRound == null) {
                    WechatPromptKit.chatUserTurn(data, chat, clock, tier, peerGroupText, mediaFullCount = settings.effectiveMediaPromptFullCount)
                } else {
                    WechatPromptKit.chatCallUserTurn(
                        data, chat, clock, tier, peerGroupText,
                        opening = callRound.opening,
                        outgoing = callRound.outgoing,
                        userOpened = callRound.userOpened,
                        elapsedMillis = callRound.elapsedMillis,
                        lastFramePrompt = callRound.lastFramePrompt,
                        settings = settings,
                        topicCards = topicCardsOn,
                        hasActHistory = hasActHistory,
                        xrayOn = callRound.xrayOn && tierCallHasFrames(tier),
                    )
                }
                val userTurn = if (retryNote.isBlank()) baseTurn else baseTurn + "\n\n" + retryNote
                when (val generated = runGeneration(config, systemPrompt, userTurn, settings)) {
                    is Generated.Text -> generated.value
                    // The call went through but carried no text: tell the user why instead of
                    // blaming the API configuration.
                    Generated.Empty -> return CallRoundResult.fail(UiStrings.get(S.wx_error_empty_reply))
                    is Generated.Failed -> return CallRoundResult.fail(UiStrings.get(S.wx_error_generation_failed))
                }
            }
            if (attempt == 0 && callRound != null &&
                WechatReplyParser.isCallReplyWithoutSpeech(WechatReplyParser.parseLines(reply))
            ) {
                attempt++
                retryNote = WechatPromptKit.CALL_SPEECH_RETRY_NOTE
                continue
            }
            break
        }

        // The read/unread call happens now, not when the request was made: between tap and
        // landing the user may have left the window.
        val added = appendReply(
            sessionId, chatId, data, reply, clock,
            markUnread = !windowOpen(), mediaScope, onMediaSettled,
            callId = callRound?.callId,
        )
        // 纯动作的回复（只写 [领取红包] / [挂断] 等，没有消息行）也是成功的一轮：状态已回写。
        val parsed = WechatReplyParser.parseLines(reply)
        val actedOnly = parsed.any { it.action.isNotEmpty() }
        if (added.isEmpty() && !actedOnly) {
            return CallRoundResult.fail(UiStrings.get(S.wx_error_parse_failed))
        }
        // 私聊回复里的 [视频来电]：置待处理来电（仅生图档单聊；群聊与通话轮次忽略）。
        // 只写这一行的回复算成功的一轮，交给 app 级来电覆盖层（§1.4/§4.2 视频通话设计文档）。
        var incomingCall = false
        if (callRound == null &&
            WechatReplyAssembler.acceptsIncomingCall(
                chat, settings.slotTier(WechatPromptSlot.SINGLE), parsed,
            )
        ) {
            incomingCall = true
            val pending = WxPendingCall(
                id = "call-in-${java.util.UUID.randomUUID()}",
                contactId = chat.contactId,
                createdAtMillis = clock,
            )
            runCatching {
                store.patch(sessionId) { current ->
                    WechatReplyAssembler.withIncomingCall(
                        current, pending, missedText = UiStrings.get(S.wx_call_missed),
                    )
                }
            }
        }
        // 通话场景的帧改道（§3.3）：显式声明的 [图片] 行是帧；AI 没声明时兜底续帧
        // （沿用上一帧提示词静默续帧，不落消息）；挂断的回复不再续帧。首帧未声明不出图。
        // 文字版通话不生图：这个块整段跳过，帧提示词保持空（[视频通话·画面] 行已被 appendReply 滤掉）。
        var framePrompt: String? = null
        var frameXrayPrompt: String? = null
        var frameDeclare = ""
        var frameFallback = false
        if (callRound != null && tierCallHasFrames(tier)) {
            // 声明帧的解析结果直接取自行上的透传字段（xrayPrompt）——不要再对重建过的
            // `[image]` 标签二次 parseMedia：重建标签里没有 xray 段，会把透视提示词丢掉。
            val declaredLine = parsed.firstOrNull { it.type == WX_MSG_IMAGE }
            val declared = declaredLine
                ?.let { WechatReplyParser.parseMedia(it.text, WX_MSG_IMAGE) }
                ?.takeIf { it.type == WX_MSG_IMAGE && it.prompt.isNotBlank() }
            val hangup = parsed.any { it.action == WX_ACTION_HANG_UP }
            // 透视（2026-12-21 修正轮）：透视开关开着就要求 [image_xray]；
            // 兜底续帧沿用上一帧的透视提示词（AI 没接住强制画面规则时不至于整个透视落空）。
            val xrayEnabled = callRound.xrayOn
            when {
                declared != null -> {
                    framePrompt = declared.prompt
                    frameXrayPrompt = declaredLine?.xrayPrompt
                    frameDeclare = declared.declare
                }
                !hangup && callRound.lastFramePrompt != null -> {
                    framePrompt = callRound.lastFramePrompt
                    frameXrayPrompt = callRound.lastXrayPrompt
                    frameFallback = true
                }
            }
            if (framePrompt != null) {
                val prompt = framePrompt ?: return CallRoundResult.fail(UiStrings.get(S.wx_error_generation_failed))
                // 透视兜底（2026-12-21）：本轮点亮透视但 AI 没写合法的 [image_xray]（或解析没接住）
                // 时，取本轮主帧提示词作为透视原文；定制前后缀包装统一在生成时套（[generateCallFrame]），
                // 这里保留未包装的原文，历史回灌给模型不会越套越长。
                val xrayPrompt = if (xrayEnabled && frameXrayPrompt.isNullOrBlank()) {
                    prompt
                } else {
                    frameXrayPrompt
                }
                frameXrayPrompt = xrayPrompt
                val job: suspend () -> Unit = {
                    generateCallFrame(
                        sessionId, chatId, callRound.callId, prompt, frameDeclare, frameFallback,
                        xrayPrompt = if (xrayEnabled) xrayPrompt else null,
                        onMediaSettled,
                        onXrayStarted = onXrayStarted,
                        onXraySettled = onXraySettled,
                    )
                }
                if (mediaScope != null) mediaScope.launch { job() } else job()
            }
        }
        // The shared clock moves to where the reply says this round ended — never behind its
        // last message, and never backwards. 纯动作轮没有新消息，时间只跟模型声明走。
        val stated = WechatReplyParser.extractCurrentTime(reply) ?: 0L
        val end = if (added.isEmpty()) stated else maxOf(stated, added.maxOf { it.createdAtMillis })
        if (end > data.nowMillis) {
            store.patch(sessionId) { if (end > it.nowMillis) it.copy(nowMillis = end) else it }
        }
        return CallRoundResult(
            ok = true,
            hangup = parsed.any { it.action == WX_ACTION_HANG_UP },
            framePrompt = framePrompt,
            frameXrayPrompt = frameXrayPrompt,
            frameDeclare = frameDeclare,
            frameFallback = frameFallback,
            incomingCall = incomingCall,
            topicCards = if (topicCardsOn) WechatReplyParser.extractTopicCards(reply) else emptyList(),
            // AI 用的道具（按出现顺序带次数）：调用方排队播特效。
            props = parsed.mapNotNull { line ->
                val (prop, count) = WxCallProps.parseAct(line.act)
                prop?.takeIf { line.sender != WX_ME }?.let { it to count }
            },
        )
    }

    /** The slot whose rules one window's request is built from (see [WechatPromptKit.buildChatSystemPrompt]). */
    private fun chatPromptSlot(chat: WxChat): WechatPromptSlot =
        if (chat.type == WX_CHAT_GROUP) WechatPromptSlot.GROUP else WechatPromptSlot.SINGLE

    /** 本窗口的聊天历史条数：私聊 / 群聊各用各的设置（此前共用一个值，本版拆开）。 */
    private fun WechatSettings.windowHistoryLimit(chat: WxChat): Int =
        if (chat.type == WX_CHAT_GROUP) groupHistoryMessageLimit else historyMessageLimit

    /**
     * The settings a request is built from: the phone-wide ones, with this conversation's own
     * world books and story filter in place of the legacy app-wide fields (see [WechatSettings]).
     */
    private fun WechatSettings.forSession(data: WechatData): WechatSettings {
        val own = data.sessionSettings ?: return this
        return copy(
            worldBookIds = own.worldBookIds,
            worldBookExcludedEntries = own.worldBookExcludedEntries,
            worldBookExtraEntries = own.worldBookExtraEntries,
            worldBookAlwaysInject = own.worldBookAlwaysInject,
            storyContextFloors = own.storyContextFloors,
            storyContextFilter = own.storyContextFilter,
            storyContextFilterTags = own.storyContextFilterTags,
        )
    }

    /**
     * The 「TA 参加的群聊记录」 block a private window's request carries
     * ([WechatPromptKit.peerGroupHistoryText]); blank for group windows and when the peer is
     * in no group. Media lines use the group slot's tier, like the analysis request does.
     */
    private fun WechatSettings.peerGroupText(data: WechatData, chat: WxChat): String =
        WechatPromptKit.peerGroupHistoryText(
            data, chat, peerGroupHistoryLimit, peerGroupHistoryMaxChats, peerGroupHistoryCharBudget,
            mediaTier = slotTier(WechatPromptSlot.GROUP),
            days = peerGroupHistoryDays,
            hours = peerGroupHistoryHours,
            mediaFullCount = effectiveMediaPromptFullCount,
        )

    /**
     * 群聊窗口的「群成员与用户的私聊记录」块（[WechatPromptKit.groupMemberPrivateHistoryText]）：
     * 群里大多是 NPC，成员们私下和用户聊过什么，群窗口没有这些就对不上话。媒体档位跟
     * 本窗口的槽位（私聊 / 群聊各用各的），时间窗与每私聊条数走微信设置。
     */
    private fun WechatSettings.memberPrivateText(data: WechatData, chat: WxChat): String =
        WechatPromptKit.groupMemberPrivateHistoryText(
            data, chat, groupMemberPrivateLimit,
            mediaTier = slotTier(chatPromptSlot(chat)),
            days = groupMemberPrivateDays,
            hours = groupMemberPrivateHours,
            mediaFullCount = effectiveMediaPromptFullCount,
        )

    /** Prompt assembly kept internal so tests can inspect it without calling the provider. */
    suspend fun buildChatPrompt(
        sessionId: String,
        settings: WechatSettings,
        data: WechatData,
        chat: WxChat,
        nowMillis: Long = data.nowMillis,
        peerGroupText: String = "",
        callRound: VideoCallRound? = null,
    ): String {
        val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
        val background = storyBackground(sessionId, data.userInfo.nickname)
        // History excludes the pending user turn (sent separately as the user message).
        // 普通私聊只剔除普通待回复消息（视频通话消息全不计）；通话轮次沿用原口径。
        val pending = if (callRound == null) {
            WechatPromptKit.latestPrivateUserMessages(chat)
        } else {
            WechatPromptKit.latestUserMessages(chat)
        }
        val pendingIds = pending.mapTo(HashSet()) { it.id }
        val historyText = WechatPromptKit.formatHistory(
            data,
            chat.copy(messages = chat.messages.filterNot { it.id in pendingIds }),
            settings.windowHistoryLimit(chat),
            settings.slotTier(chatPromptSlot(chat)),
            mediaFullCount = settings.effectiveMediaPromptFullCount,
        )
        val worldText = buildWorldText(sessionId, settings, background)
        return WechatPromptKit.buildChatSystemPrompt(
            settings = settings,
            data = data,
            chat = chat,
            worldText = worldText,
            storyContext = story,
            characterContext = background.characterContext,
            nowMillis = nowMillis,
            historyText = historyText,
            peerGroupText = peerGroupText,
            memberPrivateText = settings.memberPrivateText(data, chat),
            expandNames = background::expand,
        )
    }

    // ----------------------------------------------------------------------
    // 预设模式（presetMode）的聊天回复管线
    // ----------------------------------------------------------------------

    /**
     * 预设模式的采样参数：温度 / top_p / 惩罚取自导入的预设（与正文同源）；
     * max_tokens 用微信设置——多行回复被预设的小 max_tokens 截断就整轮废了。
     */
    private fun presetModeGenPreset(config: ModelSession, preset: GenerationPreset, settings: WechatSettings): GenerationPreset =
        preset.copy(
            id = "wechat-preset-mode",
            name = "WeChat preset mode",
            providerType = config.providerType,
            maxTokens = settings.maxTokens,
        )

    /** 联系人挂的角色卡名（预设模式合成卡的 {{char}} 优先取它，与正文同源）；没挂卡返回 null。 */
    private suspend fun contactCardName(data: WechatData, chat: WxChat): String? =
        WechatPromptKit.chatMembers(chat).firstNotNullOfOrNull { id ->
            data.contact(id)?.characterId?.takeIf { it.isNotBlank() }?.let { cid ->
                runCatching { dataStore.readCharacter(cid) }.getOrNull()?.name?.takeIf { it.isNotBlank() }
            }
        }

    /**
     * 预设模式聊天回复的消息列表（Exposed for tests）：微信材料合成进 PromptBuildRequest
     * （合成卡 / persona / 历史楼层 / 手机世界书），引擎渲染预设条目后，末尾追加微信格式
     * 尾注——预设带 assistant 预填时插在预填之前，保持预填压轴。
     */
    suspend fun buildPresetModeMessages(
        sessionId: String,
        settings: WechatSettings,
        data: WechatData,
        chat: WxChat,
        nowMillis: Long,
        providerType: String,
        preset: GenerationPreset,
        engine: PromptEngine,
        /** 通话场景（§3.2）：user 输入追加触发语境，尾注换成通话变体（优先级声明仍压轴）。 */
        callRound: WechatComms.VideoCallRound? = null,
        /** 通话回复重试时的纠正说明：追加在通话规则之后、优先级声明之前。 */
        retryNote: String = "",
        /** 话题卡开关（§8.6）：开着时通话尾注追加话题卡规则。 */
        topicCards: Boolean = false,
        /** 历史里有动作消息（§8.8）：开着时通话尾注追加动作说明。 */
        hasActHistory: Boolean = false,
        /** 透视开关（常开直到用户手动关掉）：开着时通话尾注追加透视规则。 */
        xrayOn: Boolean = false,
    ): List<PromptMessage> {
        val latest = if (callRound == null) {
            WechatPromptKit.latestPrivateUserMessages(chat)
        } else {
            WechatPromptKit.latestUserMessages(chat)
        }
        val latestIds = latest.mapTo(HashSet()) { it.id }
        val tier = settings.slotTier(chatPromptSlot(chat))
        val latestText = WechatPromptKit.formatHistory(data, chat.copy(messages = latest), Int.MAX_VALUE, tier, mediaFullCount = settings.effectiveMediaPromptFullCount)
        val worldText = buildWorldText(sessionId, settings, storyBackground(sessionId, data.userInfo.nickname))
        val tail = if (callRound == null) {
            WechatPromptKit.presetModeTail(
                settings, chat, WechatPromptKit.buildChatMacros(data, chat, nowMillis),
                WechatPromptKit.worldBookHasImageRules(worldText),
                // 支持通话档位的历史通话行兜底（通话轮次不加：通话规则要求写这些行）。
                callHistoryNote = WechatPromptKit.callHistoryGuard(data, chat, tier),
            )
        } else {
            WechatPromptKit.presetModeCallTail(
                settings, chat, WechatPromptKit.buildChatMacros(data, chat, nowMillis),
                WechatPromptKit.worldBookHasImageRules(worldText),
                retryNote = retryNote,
                topicCards = topicCards,
                hasActHistory = hasActHistory,
                xrayOn = xrayOn && tierCallHasFrames(tier),
            )
        }
        val out = engine.buildForConsumer(actor, upstream,
            presetModeRequest(
                sessionId, settings, data, chat, nowMillis, providerType, preset,
                // 回复：待回复消息剔除出历史、作为 user 输入另发（旧路径同口径）。
                historyMessages = chat.messages.filterNot { it.id in latestIds },
                // user 输入后面追加的尾注：「我」发了语音的提醒（旧路径 [WechatPromptKit.chatUserTurn]
                // 同款，通话轮次不加——通话里没有 [语音]）；通话场景再接触发语境。
                userInput = latestText + WechatPromptKit.expandMacros(
                    listOfNotNull(
                        if (callRound == null) WechatPromptKit.userVoiceReminder(chat).ifEmpty { null } else null,
                        callRound?.let {
                            WechatPromptKit.callTriggerContext(
                                it.opening, it.outgoing, it.elapsedMillis, it.lastFramePrompt, it.userOpened,
                            )
                        },
                    ).joinToString("\n\n").let { if (it.isEmpty()) "" else "\n\n$it" },
                    WechatPromptKit.buildChatMacros(data, chat, nowMillis),
                ),
                macroInput = latestText,
                macroInputId = "wxp-latest",
            ),
        ).messages
        return WechatPromptKit.withPresetModeTail(out, tail)
    }

    /**
     * 预设模式 AI 代发的消息列表：材料与回复同源（合成卡 / persona / 历史楼层 / 手机世界书 /
     * 「TA 参加的群聊记录」），差异有三——历史取全量（待回复的对方消息也在场，「我」要接的
     * 就是它们）；user 输入是【代发指令】；尾注换成代发规则 + 代发优先级声明（压住预设的
     * 回复格式条目），并去掉预设的 assistant 预填——那是对方回复的开场，垫在「我」要写的
     * 消息前面只会把人带偏。
     */
    suspend fun buildPresetModeComposeMessages(
        sessionId: String,
        settings: WechatSettings,
        data: WechatData,
        chat: WxChat,
        nowMillis: Long,
        providerType: String,
        preset: GenerationPreset,
        engine: PromptEngine,
        instruction: String,
    ): List<PromptMessage> {
        val input = UiStrings.get(S.wx_compose_user_turn) + "\n" + instruction
        val out = engine.buildForConsumer(actor, upstream,
            presetModeRequest(
                sessionId, settings, data, chat, nowMillis, providerType,
                // 代发不吃预填：raw 里摘掉 assistant_prefill（引擎只在它非空时追加）。
                preset.copy(raw = JsonObject(preset.raw.toMutableMap().apply { remove("assistant_prefill") })),
                // 代发：全量历史——对方最后几条没回的消息正是「我」要接的话。
                historyMessages = chat.messages,
                userInput = input,
                macroInput = input,
                macroInputId = "wxp-compose",
            ),
        ).messages
        val tail = WechatPromptKit.presetModeProxyTail(
            settings, chat, WechatPromptKit.buildChatMacros(data, chat, nowMillis),
            WechatWalletOps.balanceLabel(data),
        )
        return WechatPromptKit.withPresetModeTail(out, tail)
    }

    /**
     * 回复与代发共用的预设模式 [PromptBuildRequest]：合成卡 / persona / 历史楼层（头部
     * 说明 + 「TA 参加的群聊记录」垫在最前）、手机世界书、「历史保持连续」metadata、宏
     * 上下文（含本轮输入楼层）。回复剔除待回复消息后发 [historyMessages]；代发传全量。
     */
    private suspend fun presetModeRequest(
        sessionId: String,
        settings: WechatSettings,
        data: WechatData,
        chat: WxChat,
        nowMillis: Long,
        providerType: String,
        preset: GenerationPreset,
        historyMessages: List<WxMessage>,
        userInput: String,
        macroInput: String,
        macroInputId: String,
    ): PromptBuildRequest {
        val background = storyBackground(sessionId, data.userInfo.nickname)
        val tier = settings.slotTier(chatPromptSlot(chat))
        val worldBooks = settings.worldBookIds.mapNotNull { id -> runCatching { dataStore.readWorldBook(id) }.getOrNull() }
        val cardName = contactCardName(data, chat)
            ?: background.characterName.takeIf { it.isNotBlank() }
            ?: data.chatPromptName(chat).ifBlank { "Assistant" }
        val personaText = WechatPromptKit.chatMembers(chat).mapNotNull { data.contact(it) }
            .filter { !it.blocked }
            .joinToString("\n") { c ->
                buildString {
                    append("- ").append(contactPromptName(c))
                    if (c.gender != WX_GENDER_UNKNOWN) append("，性别：${if (c.gender == WX_GENDER_MALE) "男" else "女"}")
                    if (c.relation.isNotBlank()) append("，关系：${background.expand(c.relation)}")
                    if (c.persona.isNotBlank()) append("，人设：${background.expand(c.persona)}")
                }
            }
        val floors = WechatPromptKit.presetModeFloors(
            data,
            chat.copy(messages = historyMessages.takeLast(settings.windowHistoryLimit(chat))),
            settings.windowHistoryLimit(chat),
            tier,
            settings.effectiveMediaPromptFullCount,
        )
        // 历史头部：背景块（「TA 参加的群聊记录」/「群成员与用户的私聊记录」）与「历史从
        // 这开始」的说明行各占一个 system 楼层，垫在历史前面——system 楼层不计 depth，
        // 不影响注入落位；「历史保持连续」开着时它们紧跟在注入块之后、贴着历史第一条。
        val floorsWithHeader = if (floors.isEmpty()) floors else
            WechatPromptKit.presetModeHeaderFloors(
                data, chat, settings.peerGroupText(data, chat), settings.memberPrivateText(data, chat),
            ) + floors
        return PromptBuildRequest(
            character = WechatPromptKit.presetModeCharacter(cardName, personaText, background.characterContext),
            persona = WechatPromptKit.presetModePersona(data.userInfo.nickname, data.userInfo.description),
            messages = floorsWithHeader,
            worldBooks = worldBooks,
            preset = preset.copy(id = "wechat-preset-mode", providerType = providerType, maxTokens = settings.maxTokens),
            userInput = userInput,
            providerType = providerType,
            // 历史保持连续是预设模式的默认行为（曾有过开关，实测后转正移除）：世界书
            // @深度 / 预设层内注入统一挪到历史之前，聊天历史一整块
            // （PromptInjectionProcessor 的 continuousHistoryInChat 分支）。
            metadata = buildJsonObject {
                put("sessionId", JsonPrimitive(sessionId))
                put("continuousChatHistory", JsonPrimitive(true))
            },
            // {{lastUserMessage}} 等宏的取材要含本轮输入（正文同口径）：不然预设里的
            // {{lastMessage}} 系条目读到的是上一轮，差着一轮话。
            macroMessages = floorsWithHeader + ChatMessage(
                id = macroInputId,
                role = MessageRole.User,
                name = data.userInfo.nickname.ifBlank { "User" },
                content = macroInput,
                createdAtMillis = nowMillis,
            ),
        )
    }

    /**
     * Text of the attached world books for one request: every entry the phone checks (see
     * [WechatPromptKit.activeWorldEntries]), cut to the char limit. With the session's
     * 「条目全部注入」 switched off, the checked entries go through a keyed scan of the story
     * floors instead ([WechatPromptKit.keyedWorldEntries], scan depth from the story's world
     * info settings, per-entry overrides honored). The entries are story text, so their
     * `{{user}}`/`{{char}}` resolve like the card's ([StoryBackground.expand]).
     */
    private suspend fun buildWorldText(sessionId: String, settings: WechatSettings, background: StoryBackground): String {
        if (settings.worldBookIds.isEmpty()) return ""
        val keyed = !settings.worldBookAlwaysInject
        // 关键词模式的扫描材料：正文楼层全文（逐条留好，各条目的扫描深度从末尾往前取）。
        val storyMessages = if (keyed) readStoryMessages(sessionId) else emptyList()
        val scanDepth = if (keyed) {
            runCatching { dataStore.readWorldInfoSettings().scanDepth }.getOrDefault(12)
        } else 0
        val scanTextOf = WechatPromptKit.depthScanText(storyMessages, scanDepth)
        val chunks = mutableListOf<String>()
        for (id in settings.worldBookIds) {
            val book = runCatching { dataStore.readWorldBook(id) }.getOrNull() ?: continue
            val excluded = settings.worldBookExcludedEntries[id]?.toSet().orEmpty()
            val extra = settings.worldBookExtraEntries[id]?.toSet().orEmpty()
            val active = if (keyed) {
                WechatPromptKit.keyedWorldEntries(book.entries, excluded, extra, entrySearchText = scanTextOf)
            } else {
                WechatPromptKit.activeWorldEntries(book.entries, excluded, extra)
            }
            chunks += active.map { background.expand(it.content.trim()) }
        }
        return WechatPromptKit.fitCharBudget(chunks, settings.worldBookCharLimit).joinToString("\n\n")
    }

    /**
     * Recent story floors of the owning session, oldest first, each reduced to the part the
     * story filter keeps ([WechatPromptKit.filterStoryFloor]); not truncated by length.
     */
    private suspend fun buildStoryContext(sessionId: String, settings: WechatSettings): String =
        WechatPromptKit.storyLines(
            readStoryMessages(sessionId),
            settings.storyContextFloors,
            settings.storyContextFilter,
            WechatPromptKit.parseStoryFilterTags(settings.storyContextFilterTags),
        ).joinToString("\n")

    /** Messages of the owning session, empty when there is none (the phone works without). */
    internal suspend fun readStoryMessages(sessionId: String): List<ChatMessage> = storyInputs.messages(sessionId)

    /**
     * The owning session's character card as loose background (contacts carry their own
     * personas), with the names the story's `{{user}}`/`{{char}}` resolve to on this phone:
     * the card and the attached world books are written for the story.
     */
    private data class StoryBackground(
        val characterContext: String,
        private val userName: String,
        /** 正文角色卡的名字（没有卡为空串）：预设模式合成卡名的兜底来源。 */
        val characterName: String,
    ) {
        fun expand(text: String): String = WechatPromptKit.expandStoryNames(text, userName, characterName)
        fun withContext(text: String) = StoryBackground(text, userName, characterName)
    }

    private suspend fun storyBackground(sessionId: String, userName: String): StoryBackground {
        val card = storyInputs.character(sessionId)
        val names = StoryBackground("", userName.ifBlank { "User" }, card?.name.orEmpty())
        if (card == null) return names
        val parts = mutableListOf("主角设定角色：${card.name}")
        if (card.description.isNotBlank()) parts += names.expand(card.description).take(600)
        if (card.scenario.isNotBlank()) parts += "场景：" + names.expand(card.scenario).take(200)
        return names.withContext(parts.joinToString("\n"))
    }

    /** Outcome of one phone-side generation call. */
    private sealed interface Generated {
        data class Text(val value: String) : Generated

        /** Transport / HTTP / provider error. */
        data class Failed(val message: String) : Generated

        /**
         * The call went through but no text came back. A reasoning model can spend the whole
         * token budget on its hidden reasoning and return an empty `content`.
         */
        data object Empty : Generated
    }

    /** Shared request/collect loop (media-runner pattern: stream=false, Completed.text). */
    private suspend fun runGeneration(
        config: ModelSession,
        systemPrompt: String,
        userTurn: String,
        settings: WechatSettings,
    ): Generated =
        runGeneration(config, listOf(
            PromptMessage(role = MessageRole.System, content = systemPrompt),
            PromptMessage(role = MessageRole.User, content = userTurn),
        ), settings)

    /** 消息列表版：预设模式的多段消息从这里走；[overridePreset] 给定时采样参数取自它。 */
    private suspend fun runGeneration(
        config: ModelSession,
        messages: List<PromptMessage>,
        settings: WechatSettings,
        overridePreset: GenerationPreset? = null,
    ): Generated {
        val request = GenerateRequest(
            prompt = PromptBuildResult(
                messages = messages,
                stop = emptyList(),
                maxTokens = settings.maxTokens,
                providerType = config.providerType,
                diagnostics = PromptDiagnostics(activatedWorldEntryIds = emptyList()),
            ),
            preset = overridePreset ?: GenerationPreset(
                id = "wechat",
                name = "WeChat phone",
                providerType = config.providerType,
                temperature = settings.temperature,
                topP = settings.topP,
                maxTokens = settings.maxTokens,
            ),
            stream = false,
            metadata = buildJsonObject { },
        )
        var text: String? = null
        var chunkFailure: String? = null
        withContext(Dispatchers.IO) {
            val chunks = try {
                if (!enabled() || !can(PluginPermission.LLM_INVOKE) ||
                    (pluginHub?.externalModel(actor) != true && !can(PluginPermission.NETWORK))
                ) return@withContext
                PluginAwareLlmBridge.dispatch(pluginHub, config.config, request, config.id, config.route, upstream)
                    ?: providerRegistry.require(config.providerType).streamGenerate(config.config, request)
            } catch (_: PluginException) {
                chunkFailure = "service"
                return@withContext
            }
            chunks.collect { chunk ->
                when (chunk) {
                    is GenerateChunk.Delta -> Unit
                    is GenerateChunk.Completed -> text = chunk.text
                    is GenerateChunk.Failed -> chunkFailure = chunk.error.message
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val produced = text
        return when {
            chunkFailure != null -> Generated.Failed(chunkFailure)
            produced != null && produced.isNotBlank() -> Generated.Text(produced)
            else -> Generated.Empty
        }
    }

    /**
     * Parse [reply] into messages of their own types and append them to the window. Exposed for
     * tests.
     * @param clock the phone's "now", which the reply's times are resolved against
     * @param markUnread count the messages as unread (they arrived with the window closed)
     * @param mediaScope given, the pictures / videos generate in this scope and this returns as
     *   soon as the text is stored — the bubbles sit pending until each one settles
     * @param onMediaSettled runs after each picture / video finishes (success or failure)
     * @param callId 通话场景（§3.2 视频通话设计文档）：落库的台词全部带上它（通话消息在私聊
     *   列表里被过滤，只留记录行）；显式声明的 `[图片]` 行不在这里落消息——帧生成完成后由
     *   [generateCallFrame] 落带 callId 的 image 消息
     * @return the messages added; empty when nothing parsed, the window is gone or the document
     * could not be written.
     */
    suspend fun appendReply(
        sessionId: String,
        chatId: String,
        data: WechatData,
        reply: String,
        clock: Long = data.nowMillis,
        markUnread: Boolean = false,
        mediaScope: CoroutineScope? = null,
        onMediaSettled: suspend () -> Unit = {},
        callId: String? = null,
    ): List<WxMessage> {
        val chat = data.chat(chatId) ?: return emptyList()
        // The window's content tier decides what the reply's picture / video lines become.
        val tier = settingsStore.load().slotTier(chatPromptSlot(chat))
        val parsedLines = WechatReplyParser.parseLines(reply)
        // 通话回复里只有括号动作、没有台词的台词行并进相邻台词（整轮只剩动作时为空，按解析失败处理）。
        val lines = if (callId == null) parsedLines else WechatReplyParser.mergeActionOnlyCallLines(parsedLines)
        // 动作行（领取 / 收退转账 / 抢红包 / 挂断 / 视频来电）不产生消息，只由调用方处置。
        // 通话场景里显式声明的 [图片] 行改道成帧（§3.3），不在这里落消息。
        val bodyLines = if (callId == null) {
            lines.filter { it.action.isEmpty() }
        } else {
            lines.filter { it.action.isEmpty() && it.type != WX_MSG_IMAGE }
        }
        val freshRaw = WechatReplyAssembler.messagesFromLines(
            chat, data, bodyLines, clock,
            mediaTier = tier,
            aiReply = true,
        )
        val fresh = if (callId == null) freshRaw else freshRaw.map { it.copy(callId = callId) }
        // 解析动作行用带上这轮新消息的窗口：同一回复里「联系人发红包 → 成员抢」能命中。
        val actions = WechatReplyAssembler.actionsFromLines(chat.copy(messages = chat.messages + fresh), data, lines)
        if (fresh.isEmpty() && actions.isEmpty()) return emptyList()
        // 请求在途期间被总开关关掉：结果丢弃不落盘（关闭 = 数据冻结）。
        if (!enabled()) return emptyList()
        // 未读只数私聊列表里看得见的消息：通话内容消息（带 callId 且非 system）会被私聊列表
        // 过滤掉，计进 unread 会让未读红点虚高、进窗的逐条揭示把新落地的话通记录也一起压住。
        val visibleNew = fresh.count { it.callId == null || it.type == WX_MSG_SYSTEM }
        val written = runCatching {
            store.patch(sessionId) { current ->
                val updated = if (current.chat(chatId) == null) current else current.copy(
                    chats = current.chats.map {
                        if (it.id != chatId) it else it.copy(
                            messages = it.messages + fresh,
                            unread = if (markUnread) it.unread + visibleNew else 0,
                        )
                    },
                )
                WechatReplyAssembler.applyActions(updated, chatId, actions)
            }
        }.getOrNull() ?: return emptyList()
        if (written.chat(chatId) == null) return emptyList()
        // 文字先落地（气泡逐条揭示照常播），图在后台一张张填进来：生图不再扣住整轮回复。
        val media = fresh.filter { it.type == WX_MSG_IMAGE || it.type == WX_MSG_VIDEO }
        if (media.isNotEmpty()) {
            if (mediaScope != null) mediaScope.launch { startMedia(sessionId, chatId, media, onMediaSettled) }
            else startMedia(sessionId, chatId, media, onMediaSettled)
        }
        return fresh
    }

    /** Generate the pictures / videos among freshly added messages (status pending → done). */
    private suspend fun startMedia(
        sessionId: String,
        chatId: String,
        messages: List<WxMessage>,
        onMediaSettled: suspend () -> Unit = {},
    ) {
        for (msg in messages.filter { it.type == WX_MSG_IMAGE || it.type == WX_MSG_VIDEO }) {
            // 开跑时也刷一次状态：气泡从「排队中」换成品牌色转圈。
            generateMedia(sessionId, chatId, msg.id, onStarted = onMediaSettled)
            onMediaSettled()
        }
    }

    // ----------------------------------------------------------------------
    // AI 代发（「+」→ AI 代发）
    // ----------------------------------------------------------------------

    /**
     * 「AI 代发」：按 [instruction] 以「我」的身份写要发出的消息并直接入库（不标记未读、
     * 不推进手机时钟——代发不回答、只是发送）。材料同回复请求（聊天记录 / 对方人设 /
     * 剧情上下文 / 世界书，全部跟随会话设置），外加用户指令与钱包零钱。图片不看内容
     * 档位：指令要了图就生图。解析与校验在 [WechatProxySendOps.fromLines]：替对方写的
     * 行、金额无效与超出零钱的红包 / 转账会以 [ComposeResult.dropped] 带回。
     * 预设模式（[WechatSettings.presetMode]）开着时走导入预设的引擎管线
     * （[buildPresetModeComposeMessages]）：预设读不出直接报错，不静默回退。
     */
    suspend fun composeForMe(
        sessionId: String,
        chatId: String,
        instruction: String,
        mediaScope: CoroutineScope? = null,
        onMediaSettled: suspend () -> Unit = {},
    ): ComposeResult {
        if (!enabled()) return ComposeResult.fail(disabledError)
        val text = instruction.trim()
        if (text.isEmpty()) return ComposeResult.fail(UiStrings.get(S.wx_error_compose_empty))
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val config = modelSession(sessionId, settings)
            ?: return ComposeResult.fail(UiStrings.get(S.wx_error_no_provider))
        val chat = data.chat(chatId) ?: return ComposeResult.fail(UiStrings.get(S.wx_error_chat_missing))
        // 代发的消息也要盖手机时钟的时间戳，没同步一样拒绝。
        if (!data.timeSynced) return ComposeResult.fail(UiStrings.get(S.wx_error_time_not_synced))

        val clock = data.nowMillis
        val reply = if (settings.presetMode) {
            if (!can(PluginPermission.PRESET_READ) || !can(PluginPermission.PROMPT_MODIFY)) {
                return ComposeResult.fail(UiStrings.get(S.wx_error_preset_mode_unreadable))
            }
            val engine = promptEngine
                ?: return ComposeResult.fail(UiStrings.get(S.wx_error_preset_mode_unreadable))
            val preset = WechatPromptKit.parseImportedPreset(settings.presetModePresetName, settings.presetModePresetJson, config.providerType)
                ?: return ComposeResult.fail(UiStrings.get(S.wx_error_preset_mode_unreadable))
            // 引擎的模板求值禁止主线程（同回复分支），组装整段放 Default。
            val messages = withContext(Dispatchers.Default) {
                buildPresetModeComposeMessages(sessionId, settings, data, chat, clock, config.providerType, preset, engine, text)
            }
            when (val generated = runGeneration(config, messages, settings, presetModeGenPreset(config, preset, settings))) {
                is Generated.Text -> generated.value
                Generated.Empty -> return ComposeResult.fail(UiStrings.get(S.wx_error_empty_reply))
                is Generated.Failed -> return ComposeResult.fail(UiStrings.get(S.wx_error_generation_failed))
            }
        } else {
            val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
            val background = storyBackground(sessionId, data.userInfo.nickname)
            val worldText = buildWorldText(sessionId, settings, background)
            val historyText = WechatPromptKit.formatHistory(data, chat, settings.windowHistoryLimit(chat), mediaFullCount = settings.effectiveMediaPromptFullCount)
            val systemPrompt = WechatPromptKit.buildProxySendSystemPrompt(
                settings = settings,
                data = data,
                chat = chat,
                worldText = worldText,
                storyContext = story,
                characterContext = background.characterContext,
                nowMillis = clock,
                historyText = historyText,
                peerGroupText = settings.peerGroupText(data, chat),
                memberPrivateText = settings.memberPrivateText(data, chat),
                expandNames = background::expand,
            )
            when (val generated = runGeneration(config, systemPrompt, UiStrings.get(S.wx_compose_user_turn) + "\n" + text, settings)) {
                is Generated.Text -> generated.value
                Generated.Empty -> return ComposeResult.fail(UiStrings.get(S.wx_error_empty_reply))
                is Generated.Failed -> return ComposeResult.fail(UiStrings.get(S.wx_error_generation_failed))
            }
        }
        val outcome = WechatProxySendOps.fromLines(chat, data, WechatReplyParser.parseLines(reply), clock)
        if (outcome.messages.isEmpty()) {
            return ComposeResult(false, UiStrings.get(S.wx_compose_none), 0, outcome.dropped)
        }
        // 请求在途期间被总开关关掉：结果丢弃不落盘（关闭 = 数据冻结）。
        if (!enabled()) return ComposeResult.fail(disabledError, outcome.dropped)
        val fresh = outcome.messages
        val stored = runCatching {
            store.patch(sessionId) { current ->
                if (current.chat(chatId) == null) current else current.copy(
                    chats = current.chats.map {
                        if (it.id != chatId) it else it.copy(messages = it.messages + fresh)
                    },
                )
            }
        }.getOrNull()
        if (stored == null || stored.chat(chatId) == null) {
            return ComposeResult(false, UiStrings.get(S.wx_error_data_unreadable), 0, outcome.dropped)
        }
        // 文字先落地，图在后台一张张填进来（与回复同款）。
        val media = fresh.filter { it.type == WX_MSG_IMAGE || it.type == WX_MSG_VIDEO }
        if (media.isNotEmpty()) {
            if (mediaScope != null) mediaScope.launch { startMedia(sessionId, chatId, media, onMediaSettled) }
            else startMedia(sessionId, chatId, media, onMediaSettled)
        }
        return ComposeResult(true, null, fresh.size, outcome.dropped)
    }

    // ----------------------------------------------------------------------
    // 钱包初始化
    // ----------------------------------------------------------------------

    /**
     * 钱包初始化（或重新初始化）：基于「我」的身份、联系人、聊天里的收付款、剧情背景 /
     * 上下文（跟随「剧情上下文」设置）与世界书（跟随「世界书设置」），让模型给出零钱 /
     * 总资产 / 负债和故事之前的历史明细。整体替换旧钱包，记账起点推到此刻（起点之后的
     * 收发由推导叠加；起点之前的由模型在新零钱里兜住——材料里看得到它们）。
     * 规则与解析见 [WechatWalletOps]。
     */
    suspend fun initializeWallet(sessionId: String): WalletResult {
        if (!enabled()) return WalletResult.fail(disabledError)
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val config = modelSession(sessionId, settings)
            ?: return WalletResult.fail(UiStrings.get(S.wx_error_no_provider))
        if (!data.timeSynced) return WalletResult.fail(UiStrings.get(S.wx_error_time_not_synced))
        val clock = data.nowMillis
        val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
        val background = storyBackground(sessionId, data.userInfo.nickname)
        val worldText = buildWorldText(sessionId, settings, background)
        val systemPrompt = WechatWalletOps.buildSystemPrompt(
            me = data.userInfo,
            contactsText = WechatWalletOps.contactsText(data),
            moneyText = WechatWalletOps.moneyLines(data),
            characterContext = background.characterContext,
            storyText = story,
            worldText = worldText,
            nowMillis = clock,
        )
        val reply = when (val generated = runGeneration(config, systemPrompt, UiStrings.get(S.wx_wallet_user_turn), settings)) {
            is Generated.Text -> generated.value
            Generated.Empty -> return WalletResult.fail(UiStrings.get(S.wx_error_empty_reply))
            is Generated.Failed -> return WalletResult.fail(UiStrings.get(S.wx_error_generation_failed))
        }
        val parsed = WechatWalletOps.parse(reply)
            ?: return WalletResult.fail(UiStrings.get(S.wx_wallet_error_parse))
        // 关闭总开关的上升沿之间结果可能已回来：落盘前再查一次，关了就丢（数据冻结）。
        if (!enabled()) return WalletResult.fail(disabledError)
        val stored = runCatching {
            store.patch(sessionId) { current ->
                current.copy(
                    wallet = WxWallet(
                        openingCents = parsed.balanceCents,
                        totalAssetsCents = parsed.totalAssetsCents,
                        // 现金锚点 = 初始零钱：之后零钱的每笔增减都带动总资产（推导口径见
                        // WechatWalletOps.totalAssetsCents）。
                        cashAtInitCents = parsed.balanceCents,
                        debtCents = parsed.debtCents,
                        summary = parsed.summary,
                        sinceMillis = clock,
                        openingMessageIds = WechatWalletOps.openingMessageIds(data, clock),
                        initializedAtMillis = clock,
                        history = parsed.history,
                    ),
                )
            }
        }.isSuccess
        if (!stored) return WalletResult.fail(UiStrings.get(S.wx_error_data_unreadable))
        return WalletResult.Ok
    }

    /**
     * Bring the phone up to date with the story's floors [messages] ([mergeStory] under the
     * store's lock, on the document as it is then). What the merge added to the window the
     * user is looking at ([readChatId]) is stored as read. Null when the document could not be
     * written.
     *
     * The pictures the merge needs are not what this returns on: with [mediaScope] they run as
     * a job of their own, launched right after the write — the calling sync may be cancelled
     * (the phone came to the front again) without losing them — and [onMediaSettled] runs after
     * each one. Inline (no scope), the caller waits for ComfyUI first; the story's clock would
     * move only once the pictures are done. The phone-side flows ([replyToChat], the moments
     * requests) share the same two parameters.
     */
    suspend fun syncWithStory(
        sessionId: String,
        messages: List<ChatMessage>,
        readChatId: String? = null,
        mediaScope: CoroutineScope? = null,
        onMediaSettled: suspend () -> Unit = {},
    ): WechatReplyAssembler.StoryMerge? {
        if (!enabled()) return null
        val hub = pluginHub ?: return mergeStory(sessionId, messages, readChatId, mediaScope, onMediaSettled)
        return hub.syncStory(actor, upstream, sessionId, messages, readChatId, store) {
            mergeStory(sessionId, messages, readChatId, mediaScope, onMediaSettled)
        }
    }

    internal suspend fun mergeStory(
        sessionId: String,
        messages: List<ChatMessage>,
        readChatId: String? = null,
        mediaScope: CoroutineScope? = null,
        onMediaSettled: suspend () -> Unit = {},
    ): WechatReplyAssembler.StoryMerge? {
        if (!enabled()) return null
        val holder = arrayOfNulls<WechatReplyAssembler.StoryMerge>(1)
        val tier = settingsStore.load().slotTier(WechatPromptSlot.STORY)
        val ok = runCatching {
            store.patch(sessionId) { current ->
                // Routing names the user by the phone's own stored nickname.
                var merged = WechatReplyAssembler.mergeStory(current, messages, tier)
                if (readChatId != null && (merged.addedPerChat[readChatId] ?: 0) > 0) {
                    // Seen as it arrived: stored read, so a later re-read does not badge it.
                    merged = merged.copy(data = merged.data.copy(chats = merged.data.chats.map {
                        if (it.id == readChatId) it.copy(unread = 0) else it
                    }))
                }
                // 正文里 [视频来电] 行 → 待处理来电：新顶旧，被顶替的落「未接来电」记录
                // （§1.4/§5 视频通话设计文档；app 级来电覆盖层读 pendingVideoCall flow）。
                if (merged.pendingVideoCall != null) {
                    merged = merged.copy(
                        data = WechatReplyAssembler.withIncomingCall(
                            merged.data, merged.pendingVideoCall!!,
                            missedText = UiStrings.get(S.wx_call_missed),
                        ),
                    )
                }
                holder[0] = merged
                merged.data
            }
        }.isSuccess
        val merge = holder[0] ?: return null
        if (!ok) return null
        // 同步本身被开关挡住：什么都不读，也什么都不写。
        if (!enabled()) return null
        if (merge.media.isEmpty() && merge.momentMedia.isEmpty()) return merge
        if (mediaScope == null) {
            generateStoryMedia(sessionId, merge.media, merge.momentMedia, onMediaSettled)
        } else {
            mediaScope.launch { generateStoryMedia(sessionId, merge.media, merge.momentMedia, onMediaSettled) }
        }
        return merge
    }

    private suspend fun generateStoryMedia(
        sessionId: String,
        media: List<Pair<String, String>>,
        momentMedia: List<Pair<String, String>>,
        onMediaSettled: suspend () -> Unit,
    ) {
        for ((chatId, messageId) in media) {
            generateMedia(sessionId, chatId, messageId, onStarted = onMediaSettled)
            onMediaSettled()
        }
        for ((postId, imageId) in momentMedia) {
            generateMomentMedia(sessionId, postId, imageId, onStarted = onMediaSettled)
            onMediaSettled()
        }
    }

    // ----------------------------------------------------------------------
    // Story time inference (AI 生成时间)
    // ----------------------------------------------------------------------

    /** Outcome of [inferStoryTime]: a time, or why there is none ([reason] codes, VM-localized). */
    data class TimeInference(val millis: Long? = null, val reason: String? = null, val detail: String? = null) {
        val ok: Boolean get() = millis != null
    }

    /**
     * AI 推断正文当前时间（「AI生成时间」按钮）：从世界书、角色卡和正文楼层推一个
     * `<CurrentDateTime>`，给写回正文用。楼层材料由 [WechatPromptKit.storyLinesForTime]
     * 组装——剧情过滤器照用户设置执行，但各层自己的时间标签豁免（它们是推断的证据）。
     *
     * 校验（不过就不写回）：回复能解析成一个时间；不早于目标楼层之前的最近一个已知
     * 楼层时间（锚点），也不早于目标楼层块内最晚一条消息。返回的 [TimeInference.reason]
     * 是给调用方本地化的代码：no_provider / no_floor / request_failed / empty / unparseable /
     * implausible。
     */
    suspend fun inferStoryTime(sessionId: String, data: WechatData): TimeInference {
        val settings = settingsStore.load().forSession(data)
        val config = modelSession(sessionId, settings) ?: return TimeInference(reason = "no_provider")
        val messages = readStoryMessages(sessionId)
        val target = WechatReplyAssembler.timeTargetFloor(messages) ?: return TimeInference(reason = "no_floor")

        // 锚点 = 目标层之前（不含）最近一个带时间标签的 AI 楼层：目标层自己那枚不算——
        // 它可能是用户手动设错的旧值，正是这次要修的对象。
        val index = messages.indexOfFirst { it.id == target.id }
        val anchor = messages.take(maxOf(index, 0)).reversed()
            .firstOrNull { it.role == MessageRole.Character }
            ?.let { WechatReplyParser.extractCurrentTime(it.content) }
            ?: 0L
        // 目标楼层自己的块内最晚时间也是证据边界：一段正文结束时不会早于它写的消息。
        val blockLatest = WechatReplyParser.latestBlockTime(target.content) ?: 0L
        val floor = maxOf(anchor, blockLatest)

        val clock = data.nowMillis
        val background = storyBackground(sessionId, data.userInfo.nickname.ifBlank { "User" })
        val worldText = buildWorldText(sessionId, settings, background)
        val realNow = SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())
        val system = buildString {
            if (worldText.isNotBlank()) append("【世界设定】\n").append(worldText).append("\n\n")
            if (background.characterContext.isNotBlank()) append(background.characterContext).append("\n\n")
            append(WechatPromptKit.storyTimeInferenceInstruction(realNow))
        }
        val material = WechatPromptKit.storyLinesForTime(
            messages, settings.storyContextFloors, settings.storyContextFilter,
            WechatPromptKit.parseStoryFilterTags(settings.storyContextFilterTags),
        ).joinToString("\n\n")
        val userTurn = buildString {
            append(WechatPromptKit.storyTimeInferenceClues(
                anchor = if (floor > 0L) SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                    .format(java.util.Date(floor)) else null,
                clock = if (clock > 0L) SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                    .format(java.util.Date(clock)) else null,
            )).append("\n\n")
            if (material.isNotBlank()) append(material) else append("（正文还没有可读的楼层）")
        }
        return when (val generated = runGeneration(config, system, userTurn, settings)) {
            is Generated.Failed -> TimeInference(reason = "request_failed", detail = generated.message)
            is Generated.Empty -> TimeInference(reason = "empty")
            is Generated.Text -> {
                val parsed = WechatReplyParser.extractCurrentTime(generated.value)
                    ?: return TimeInference(reason = "unparseable")
                if (floor > 0L && parsed < floor) return TimeInference(reason = "implausible", detail = WechatReplyParser.timeTagText(parsed))
                TimeInference(millis = parsed)
            }
        }
    }

    // ----------------------------------------------------------------------
    // Moments requests
    // ----------------------------------------------------------------------

    /**
     * The 下拉刷新 entry: ask the model for new posts (and stray likes / comments), merge them
     * into the feed ([WechatMomentsOps.applyMomentsBlocks]) and move the refresh watermark and
     * the clock forward. [countUnread] counts the new posts as unseen (the moments page was
     * closed); the page's own pull-to-refresh passes false.
     */
    suspend fun refreshMoments(
        sessionId: String,
        countUnread: Boolean,
        mediaScope: CoroutineScope? = null,
        onMediaSettled: suspend () -> Unit = {},
    ): MomentsResult =
        runMomentsRequest(
            sessionId, WechatPromptKit.momentsRefreshUserTurn(), touchRefreshedAt = true, countUnread = countUnread,
            mediaScope, onMediaSettled,
        )

    /**
     * The 待互动 entry: list what the user published / commented and owes responses on
     * ([WechatMomentsOps.awaitingSummary]), and ask for the interactions. Producing none is
     * not an error — the markers stay and the button can be pressed again.
     */
    suspend fun generateMomentInteractions(
        sessionId: String,
        mediaScope: CoroutineScope? = null,
        onMediaSettled: suspend () -> Unit = {},
    ): MomentsResult {
        val data = readPhone(sessionId)
        return runMomentsRequest(
            sessionId,
            WechatPromptKit.momentsInteractionsUserTurn(WechatMomentsOps.awaitingSummary(data)),
            touchRefreshedAt = false,
            countUnread = false,
            mediaScope, onMediaSettled,
        )
    }

    /** Shared request/merge/persist path of both moments entries; see [refreshMoments]. */
    private suspend fun runMomentsRequest(
        sessionId: String,
        userTurn: String,
        touchRefreshedAt: Boolean,
        countUnread: Boolean,
        mediaScope: CoroutineScope? = null,
        onMediaSettled: suspend () -> Unit = {},
    ): MomentsResult {
        if (!enabled()) return MomentsResult(false, disabledError)
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val config = modelSession(sessionId, settings)
            ?: return MomentsResult(false, UiStrings.get(S.wx_error_no_provider))
        // Same clock rule as every phone-side request: nothing is dated without a synced clock.
        if (!data.timeSynced) return MomentsResult(false, UiStrings.get(S.wx_error_time_not_synced))

        val clock = data.nowMillis
        // New post times reach back to the refresh watermark (the first refresh reaches a day).
        val earliest = data.momentsRefreshedAt.takeIf { it > 0L } ?: clock - 24L * 60 * 60 * 1000
        val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
        val background = storyBackground(sessionId, data.userInfo.nickname)
        val worldText = buildWorldText(sessionId, settings, background)
        val systemPrompt = WechatPromptKit.buildMomentsSystemPrompt(
            settings = settings,
            data = data,
            worldText = worldText,
            storyContext = story,
            characterContext = background.characterContext,
            nowMillis = clock,
            lastRefreshMillis = data.momentsRefreshedAt,
            chatHistoryText = WechatPromptKit.momentsChatHistoryText(
                data, clock,
                settings.momentsHistoryDays, settings.momentsHistoryHours,
                settings.momentsHistoryMaxPerChat,
                settings.slotTier(WechatPromptSlot.MOMENTS),
                settings.effectiveMediaPromptFullCount,
            ),
            expandNames = background::expand,
        )
        // The mode's ask names the user the way the rules do.
        val reply = when (val generated = runGeneration(config, systemPrompt, background.expand(userTurn), settings)) {
            is Generated.Text -> generated.value
            Generated.Empty -> return MomentsResult(false, UiStrings.get(S.wx_error_empty_reply))
            is Generated.Failed -> return MomentsResult(false, UiStrings.get(S.wx_error_generation_failed))
        }
        val blocks = WechatReplyParser.extractMomentsBlocks(reply)
        // A reply without any <moments> block said nothing the feed can read. An empty block
        // (nobody had anything to post) is a fine outcome and still moves the watermark.
        if (blocks.isEmpty()) return MomentsResult(false, UiStrings.get(S.wx_error_parse_failed))
        // 在途期间被关掉：结果丢弃不落盘。
        if (!enabled()) return MomentsResult(false, disabledError)
        val apply = WechatMomentsOps.applyMomentsBlocks(
            data, blocks, clock, fromAi = true, earliest = earliest,
            mediaTier = settings.slotTier(WechatPromptSlot.MOMENTS),
        )

        // The clock moves to where the reply says this round ended — forward only, like a
        // chat reply's.
        val stated = WechatReplyParser.extractCurrentTime(reply) ?: 0L
        val end = maxOf(
            stated,
            apply.data.moments.maxOfOrNull { it.createdAtMillis } ?: 0L,
            apply.data.moments.maxOfOrNull { post -> post.comments.maxOfOrNull { it.createdAtMillis } ?: 0L } ?: 0L,
        )
        val written = runCatching {
            store.patch(sessionId) { current ->
                current.copy(
                    moments = apply.data.moments,
                    momentsRefreshedAt = if (touchRefreshedAt) maxOf(end, current.momentsRefreshedAt) else current.momentsRefreshedAt,
                    nowMillis = if (end > current.nowMillis) end else current.nowMillis,
                    momentsUnread = current.momentsUnread + if (countUnread) apply.addedPosts else 0,
                )
            }
        }.getOrNull() ?: return MomentsResult(false, UiStrings.get(S.wx_error_data_unreadable))
        // 动态先入库（卡片先以占位出现），配图在后台一张张填进来：刷新不等 ComfyUI。
        if (apply.media.isNotEmpty()) {
            if (mediaScope != null) {
                mediaScope.launch {
                    for ((postId, imageId) in apply.media) {
                        generateMomentMedia(sessionId, postId, imageId)
                        onMediaSettled()
                    }
                }
            } else {
                for ((postId, imageId) in apply.media) {
                    generateMomentMedia(sessionId, postId, imageId)
                    onMediaSettled()
                }
            }
        }
        return MomentsResult(
            ok = true,
            addedPosts = apply.addedPosts,
            addedComments = apply.addedComments,
            addedLikes = apply.addedLikes,
            unrouted = apply.unrouted,
            skipped = apply.skipped,
        )
    }

    /**
     * Generate one moments media slot: the stored English prompt through the shared runner
     * (active preset, styles), status persisted so the card shows pending → generating → done.
     * A video slot ([WxMomentImage.type]) gets a poster next to its file.
     */
    suspend fun generateMomentMedia(
        sessionId: String,
        postId: String,
        imageId: String,
        /** Runs once the status is written as generating (see [generateMedia]). */
        onStarted: suspend () -> Unit = {},
    ) {
        if (!enabled()) return
        val data = readPhone(sessionId)
        val post = data.momentPost(postId) ?: return
        val image = post.images.firstOrNull { it.id == imageId } ?: return
        if (image.prompt.isBlank()) return
        val isVideo = image.type == WX_MSG_VIDEO
        val mediaSettings = mediaSettingsStore.load()
        if (!mediaSettings.enabled || !mediaAvailable(if (isVideo) MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE, mediaSettings.comfyGenerationReady())) {
            patchMomentImage(sessionId, postId, imageId) {
                it.copy(status = WX_MEDIA_ERROR, error = UiStrings.get(S.wx_avatar_media_off))
            }
            return
        }
        val modified = MediaPromptPipeline.injectCharacterTags(image.prompt, mediaSettings.characterTags).modifiedPrompt

        patchMomentImage(sessionId, postId, imageId) { it.copy(status = WX_MEDIA_GENERATING, error = "") }
        onStarted()
        try {
            val output = routedMedia.generate(sessionId, modified, if (isVideo) MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE)
            patchMomentImage(sessionId, postId, imageId) {
                it.copy(status = WX_MEDIA_DONE, path = output.relativePath, format = output.format, posterPath = output.posterPath ?: "", error = "")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            patchMomentImage(sessionId, postId, imageId) {
                it.copy(status = WX_MEDIA_ERROR, error = e.message ?: "generation failed")
            }
        }
    }

    private suspend fun patchMomentImage(sessionId: String, postId: String, imageId: String, transform: (WxMomentImage) -> WxMomentImage) {
        store.patch(sessionId) { current ->
            current.copy(moments = current.moments.map { post ->
                if (post.id != postId) post else post.copy(images = post.images.map {
                    if (it.id == imageId) transform(it) else it
                })
            })
        }
    }

    // ----------------------------------------------------------------------
    // Media generation (shared ComfyUI pipeline)
    // ----------------------------------------------------------------------

    /**
     * Generate the media for one message: `[image]prompt[/image]`/`[video]…` text → shared
     * runner (active preset, styles, upscale). Status transitions are persisted so the bubble
     * can show pending → generating → done/error. [onStarted] runs right after the status is
     * written as generating — the caller refreshes its state there so a manual retry shows the
     * spinner at once instead of a tappable failed slot for the whole request.
     * @return the phone as stored once the picture settled (done or error); null when nothing
     *   was started (message gone, no tag, the feature switched off).
     */
    suspend fun generateMedia(
        sessionId: String,
        chatId: String,
        messageId: String,
        onStarted: suspend () -> Unit = {},
    ): WechatData? {
        if (!enabled()) return null
        val data = readPhone(sessionId)
        val chat = data.chat(chatId) ?: return null
        val msg = chat.messages.firstOrNull { it.id == messageId } ?: return null
        val tag = MediaTagScanner.scanMediaTagsMulti(
            msg.text,
            listOf(DEFAULT_MEDIA_TAG_REGEX, DEFAULT_MEDIA_VIDEO_TAG_REGEX),
        ).firstOrNull() ?: return null
        val isVideo = msg.type == WX_MSG_VIDEO || tag.originalTag.startsWith("[video]", ignoreCase = true)
        val mediaSettings = mediaSettingsStore.load()
        if (!mediaSettings.enabled || !mediaAvailable(if (isVideo) MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE, mediaSettings.comfyGenerationReady())) {
            patchMessage(sessionId, chatId, messageId) {
                it.copy(mediaStatus = WX_MEDIA_ERROR, mediaError = UiStrings.get(S.wx_avatar_media_off))
            }
            return readPhone(sessionId)
        }
        val modified = MediaPromptPipeline.injectCharacterTags(tag.rawPrompt, mediaSettings.characterTags).modifiedPrompt

        setMediaStatus(sessionId, chatId, messageId, WX_MEDIA_GENERATING)
        onStarted()
        try {
            val output = routedMedia.generate(sessionId, modified, if (isVideo) MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE)
            patchMessage(sessionId, chatId, messageId) {
                it.copy(
                    mediaStatus = WX_MEDIA_DONE,
                    mediaPath = output.relativePath,
                    mediaFormat = output.format,
                    posterPath = output.posterPath ?: "",
                    mediaError = "",
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            patchMessage(sessionId, chatId, messageId) {
                it.copy(mediaStatus = WX_MEDIA_ERROR, mediaError = e.message ?: "generation failed")
            }
        }
        return readPhone(sessionId)
    }

    private suspend fun setMediaStatus(sessionId: String, chatId: String, messageId: String, status: String) {
        patchMessage(sessionId, chatId, messageId) { it.copy(mediaStatus = status) }
    }

    /**
     * 通话帧生成（§3.3 视频通话设计文档）：复用共享 runner（[mediaRunner]），纯文生图，
     * 一致性靠提示词链（触发语境带上一帧提示词）。AI 显式声明的帧完成后落带 callId 的
     * image 消息（失败置 FAILED——通话页过滤失败帧，背景保留上一帧，聊天不中断）；
     * 兜底续帧（[fallback]）不落消息，只更新 [WxVideoCall.lastFramePath] 供 UI 与快照用。
     * 通话页取消 mediaScope 时在途帧随之丢弃，不落库。
     *
     * [xrayPrompt] 非空（透视画面开着且 AI 写了 [image_xray]）时，主帧落定后接着生成一张
     * 透视图：串行同一队列，失败只丢透视帧（主帧不受影响）；路径与主帧平行存进
     * [WxVideoCall.xrayFramePaths]（声明帧的消息同时记 [WxMessage.xrayPrompt] 供历史连贯）。
     */
    private suspend fun generateCallFrame(
        sessionId: String,
        chatId: String,
        callId: String,
        prompt: String,
        declare: String,
        fallback: Boolean,
        xrayPrompt: String? = null,
        onSettled: suspend () -> Unit = {},
        onXrayStarted: suspend () -> Unit = {},
        onXraySettled: suspend () -> Unit = {},
    ) {
        if (!enabled()) return
        val mediaSettings = mediaSettingsStore.load()
        if (!mediaSettings.enabled || !mediaAvailable(MEDIA_TYPE_IMAGE, mediaSettings.comfyGenerationReady())) {
            onSettled()
            return
        }
        val modified = MediaPromptPipeline.injectCharacterTags(prompt, mediaSettings.characterTags).modifiedPrompt
        var mainPath: String? = null
        try {
            val output = routedMedia.generate(sessionId, modified, MEDIA_TYPE_IMAGE)
            mainPath = output.relativePath
            // 关闭总开关的上升沿之间结果可能已回来：落盘前再查一次，关了就丢（数据冻结）。
            if (!enabled()) {
                onSettled()
                return
            }
            store.patch(sessionId) { current ->
                if (fallback) {
                    WechatReplyAssembler.withCallLastFrame(current, callId, output.relativePath)
                } else {
                    // 显式声明的帧除了落消息，也刷新 lastFramePath：它始终是「最新一张已完成
                    // 的帧」，快照/通话页背景按它优先取图，不会因兜底与声明帧交替而过时。
                    WechatReplyAssembler.withCallLastFrame(
                        WechatReplyAssembler.withCallFrame(
                            current, chatId, callId,
                            prompt = prompt,
                            declare = declare,
                            path = output.relativePath,
                            format = output.format,
                            error = "",
                            status = WX_MEDIA_DONE,
                            xrayPrompt = xrayPrompt,
                        ),
                        callId, output.relativePath,
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!fallback) {
                runCatching {
                    store.patch(sessionId) { current ->
                        WechatReplyAssembler.withCallFrame(
                            current, chatId, callId,
                            prompt = prompt,
                            declare = declare,
                            path = "",
                            format = "png",
                            error = e.message ?: "generation failed",
                            status = WX_MEDIA_ERROR,
                        )
                    }
                }
            }
        }
        // 透视图：主帧成功了才跟着出（主帧失败整帧丢弃，透视无从对齐）；主帧已先落库渲染，
        // 透视在后台异步补——失败只丢透视帧。
        val xray = xrayPrompt?.trim().orEmpty()
        if (mainPath != null && xray.isNotEmpty() && enabled()) {
            onXrayStarted()
            try {
                // AI 成功写出 [image_xray] 也照样套统一前后缀（2026-12-22）：AI 写的透视提示词
                // 有时漏掉服装替换或写得偏离，兜底保证生成的始终是性感内衣版透视画面。
                val guardedXray = WechatPromptKit.wrapXrayPrompt(xray)
                val xrayModified = MediaPromptPipeline.injectCharacterTags(guardedXray, mediaSettings.characterTags).modifiedPrompt
                val xrayOutput = routedMedia.generate(sessionId, xrayModified, MEDIA_TYPE_IMAGE)
                if (enabled()) {
                    store.patch(sessionId) { current ->
                        WechatReplyAssembler.withCallXrayFrame(current, callId, xrayOutput.relativePath)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // 透视失败不影响主帧：这一帧没有透视，放大镜对它置灰。
            } finally {
                onXraySettled()
            }
        }
        onSettled()
    }

    private suspend fun patchMessage(sessionId: String, chatId: String, messageId: String, transform: (WxMessage) -> WxMessage) {
        store.patch(sessionId) { current ->
            val updatedChats = current.chats.map { chat ->
                if (chat.id != chatId) chat else chat.copy(
                    messages = chat.messages.map { if (it.id == messageId) transform(it) else it }
                )
            }
            current.copy(chats = updatedChats)
        }
    }

    // ----------------------------------------------------------------------
    // AI contact generation
    // ----------------------------------------------------------------------

    /**
     * Ask the model for the phone's contacts (the AI-contact prompt decides who and how many):
     * the attached world books' text, the story background and the card context go with the
     * request. Returns parsed contacts, not yet persisted.
     */
    suspend fun generateContacts(sessionId: String): ContactsResult {
        if (!enabled()) return ContactsResult(emptyList(), disabledError)
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val config = modelSession(sessionId, settings)
            ?: return ContactsResult(emptyList(), UiStrings.get(S.wx_error_no_provider))
        val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
        val background = storyBackground(sessionId, data.userInfo.nickname)
        val worldText = buildWorldText(sessionId, settings, background)
        val systemPrompt = WechatPromptKit.buildContactSystemPrompt(
            settings = settings,
            userName = data.userInfo.nickname,
            worldText = worldText,
            storyContext = story,
            characterContext = background.characterContext,
            nowMillis = System.currentTimeMillis(),
            // 全量替换要清空重建，增量添加也不刷新同名联系人：都不再要求模型把旧联系人带回来。
            existingContacts = emptyList(),
        )
        val reply = when (val generated = runGeneration(config, systemPrompt, UiStrings.get(S.wx_contact_generate_user_turn), settings)) {
            is Generated.Text -> generated.value
            Generated.Empty -> return ContactsResult(emptyList(), UiStrings.get(S.wx_error_empty_reply))
            is Generated.Failed -> return ContactsResult(emptyList(), UiStrings.get(S.wx_error_generation_failed))
        }
        val parsed = WechatReplyParser.parseContacts(reply)
        if (parsed.isEmpty()) return ContactsResult(emptyList(), UiStrings.get(S.wx_error_contact_parse))
        return ContactsResult(parsed.map { p ->
            WxContact(
                // The name is the id: regenerating the same character keeps its chats and
                // group memberships instead of producing a second, orphaned contact.
                id = WechatContactMerge.aiContactId(p.nickname),
                nickname = p.nickname,
                remark = p.remark,
                gender = p.gender,
                relation = p.relation,
                persona = p.persona,
                source = "ai",
            )
        })
    }

    // ----------------------------------------------------------------------
    // 关系分析（攻略进度）
    // ----------------------------------------------------------------------

    /** Outcome of one relationship-analysis round; [error] is a user-presentable message. */
    data class RelationshipResult(val ok: Boolean, val error: String? = null) {
        companion object {
            val Ok = RelationshipResult(true)
            fun fail(message: String) = RelationshipResult(false, message)
        }
    }

    /**
     * Analyze the contact's one-sided state toward 「我」 and store the result in the phone
     * document (`relationships`). Material: the single chat, the groups the contact is in, the
     * contact's moments footprints, the story floors the story-context settings keep and the
     * attached world books. The result is display-only — no prompt pipeline reads it back.
     * Success and failure both write a [WxRelLog] ([trigger] says manual / auto).
     */
    suspend fun analyzeRelationship(
        sessionId: String,
        contactId: String,
        trigger: String = WX_REL_TRIGGER_MANUAL,
    ): RelationshipResult {
        val result = runRelationshipAnalysis(sessionId, contactId, trigger)
        if (!result.ok) {
            writeRelLog(sessionId, contactId, trigger, ok = false, message = result.error.orEmpty())
        }
        return result
    }

    /** 失败路径的日志：写不进（文档不可读）就放弃，分析结果本身已经失败。 */
    private suspend fun logAndFail(sessionId: String, contactId: String, trigger: String, message: String): RelationshipResult {
        writeRelLog(sessionId, contactId, trigger, ok = false, message = message)
        return RelationshipResult.fail(message)
    }

    private suspend fun writeRelLog(sessionId: String, contactId: String, trigger: String, ok: Boolean, message: String) {
        runCatching {
            store.patch(sessionId) { current ->
                WechatRelationshipOps.run { current.withRelLog(
                    WxRelLog(
                        contactId = contactId,
                        atMillis = current.nowMillis.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        trigger = trigger,
                        ok = ok,
                        message = message.take(WechatRelationshipOps.LOG_MESSAGE_CHARS),
                    ),
                ) }
            }
        }
    }

    /**
     * 关系分析的全部材料（预览与正式请求共用同一条拼装路径，保证「预览 = 实际」）：
     * 正文段按「我」页剧情上下文设置选取；世界书与联系人生成同口径；群聊整窗注入；
     * 增量模式附上【已知纪念日】。联系人不存在返回 null。
     */
    internal data class RelMaterial(
        val systemPrompt: String,
        /** 正文剧情段（storyExcerpts.text），预览用。 */
        val storyText: String,
        /** 世界书段（buildWorldText 结果），预览用。 */
        val worldText: String,
        /** 单聊 + 群聊 + 朋友圈足迹三段拼合，预览用。 */
        val wechatText: String,
        val storyFloorCount: Int,
        val matchedFloors: Int,
        val messageCount: Int,
    )

    private suspend fun relationshipMaterial(
        sessionId: String,
        data: WechatData,
        settings: WechatSettings,
        contactId: String,
    ): RelMaterial? {
        val contact = data.contact(contactId) ?: return null
        // 有联系人就能分析：资料里的关系 / 人设本身就是材料（还没见过面 = 初识、低分）。
        val chat = data.chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == contactId }
        val storyMessages = readStoryMessages(sessionId)
        val excerpt = WechatRelationshipOps.storyExcerpts(
            storyMessages,
            WechatRelationshipOps.contactAliases(contact),
            settings.storyContextFloors,
            settings.storyContextFilter,
            WechatPromptKit.parseStoryFilterTags(settings.storyContextFilterTags),
        )
        val chatText = chat?.let {
            WechatPromptKit.formatHistory(data, it, settings.relChatLimit, settings.slotTier(chatPromptSlot(it)), mediaFullCount = settings.effectiveMediaPromptFullCount)
        }.orEmpty()
        val groupText = WechatRelationshipOps.groupChatsText(
            data, contactId, settings.relGroupLimit, settings.slotTier(WechatPromptSlot.GROUP),
            settings.effectiveMediaPromptFullCount,
        )
        val momentsText = WechatRelationshipOps.momentsText(data, contactId, settings.relMomentsLimit)
        val background = storyBackground(sessionId, data.userInfo.nickname)
        val worldText = buildWorldText(sessionId, settings, background)
        val incremental = !settings.relMilestoneFullReplace
        val knownText = if (incremental) {
            WechatRelationshipOps.knownMilestonesText(data.relationships[contactId]?.milestones.orEmpty())
        } else {
            ""
        }
        val systemPrompt = WechatRelationshipOps.buildSystemPrompt(
            contact = contact,
            userInfo = data.userInfo,
            chatText = chatText,
            momentsText = momentsText,
            storyText = excerpt.text,
            groupText = groupText,
            worldText = worldText,
            knownMilestonesText = knownText,
            milestoneIncremental = incremental,
            expandNames = background::expand,
        )
        return RelMaterial(
            systemPrompt = systemPrompt,
            storyText = excerpt.text,
            worldText = worldText,
            wechatText = listOf(chatText, groupText, momentsText).filter { it.isNotBlank() }.joinToString("\n\n"),
            storyFloorCount = WechatRelationshipOps.floorCount(storyMessages),
            matchedFloors = excerpt.matchedFloors,
            messageCount = chat?.messages?.size ?: 0,
        )
    }

    private suspend fun runRelationshipAnalysis(
        sessionId: String,
        contactId: String,
        trigger: String,
    ): RelationshipResult {
        if (!enabled()) return RelationshipResult.fail(disabledError)
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val config = modelSession(sessionId, settings)
            ?: return RelationshipResult.fail(UiStrings.get(S.wx_error_no_provider))
        val material = relationshipMaterial(sessionId, data, settings, contactId)
            ?: return RelationshipResult.fail(UiStrings.get(S.wx_rel_error_no_chat))
        // 分析温度用设置里的专用值，不钳聊天温度。
        val genSettings = settings.copy(temperature = settings.relTemperature)
        val reply = when (val generated = runGeneration(config, material.systemPrompt, UiStrings.get(S.wx_rel_user_turn), genSettings)) {
            is Generated.Text -> generated.value
            Generated.Empty -> return logAndFail(sessionId, contactId, trigger, UiStrings.get(S.wx_error_empty_reply))
            is Generated.Failed -> return logAndFail(sessionId, contactId, trigger, UiStrings.get(S.wx_error_generation_failed))
        }
        val rel = WechatRelationshipOps.parse(reply, contactId)
            ?: return logAndFail(sessionId, contactId, trigger, UiStrings.get(S.wx_rel_error_parse))
        // 关闭总开关的上升沿之间结果可能已回来：落盘前再查一次，关了就丢（数据冻结）。
        if (!enabled()) return logAndFail(sessionId, contactId, trigger, disabledError)
        val fullReplace = settings.relMilestoneFullReplace
        val stored = runCatching {
            store.patch(sessionId) { current ->
                val old = current.relationships[contactId]
                WechatRelationshipOps.run {
                    current.copy(
                        relationships = current.relationships + (contactId to rel.copy(
                            milestones = mergeMilestones(old?.milestones.orEmpty(), rel.milestones, fullReplace),
                            analyzedAtMillis = current.nowMillis,
                            messageCount = material.messageCount,
                            storyFloorCount = material.storyFloorCount,
                            storyMentionCount = material.matchedFloors,
                        )),
                    ).withRelLog(
                        WxRelLog(
                            contactId = contactId,
                            atMillis = current.nowMillis.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            trigger = trigger,
                            ok = true,
                            message = rel.stage.take(LOG_MESSAGE_CHARS),
                        ),
                    )
                }
            }
        }.isSuccess
        if (!stored) return RelationshipResult.fail(UiStrings.get(S.wx_error_data_unreadable))
        return RelationshipResult.Ok
    }

    /** 上下文预览（联系人页 ⋯ 菜单）：与正式请求同一条拼装路径的结果，不发请求。 */
    data class RelationshipPreview(val story: String, val world: String, val wechat: String)

    /** 联系人不存在时返回 null（文档读不出会抛，调用方自行接住），页面显示提示即可。 */
    suspend fun relationshipPreview(sessionId: String, contactId: String): RelationshipPreview? {
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val material = relationshipMaterial(sessionId, data, settings, contactId) ?: return null
        return RelationshipPreview(material.storyText, material.worldText, material.wechatText)
    }

    /** Outcome of one batch relationship-analysis round; [error] is set when nothing landed. */
    data class BatchRelationshipResult(
        val ok: Boolean,
        val succeeded: Int = 0,
        val failed: Int = 0,
        val error: String? = null,
    ) {
        companion object {
            fun fail(message: String) = BatchRelationshipResult(false, 0, 0, message)
        }
    }

    /** 批量分析里一个人的记账（落盘时回填进各自的关系记录）：消息数与正文命中层数。 */
    private data class BatchBookkeeping(
        val material: WechatRelationshipOps.BatchContactMaterial,
        val messageCount: Int,
        val matchedFloors: Int,
    )

    /**
     * 批量关系分析（总览页勾选联系人，一次请求至多 [WechatRelationshipOps.BATCH_MAX_CONTACTS]
     * 人）：共享材料（正文剧情 / 世界书 / 我 / 规则）只发一次，单聊 / 群聊 / 朋友圈按人注入
     * （条数比单人模式收紧，见 [WechatRelationshipOps.BATCH_CHAT_LIMIT] 等常量）。输出按人
     * 解析、按 name 匹配回联系人：解析出来的逐人落盘（纪念日的全量替换 / 增量合并语义与
     * 单人完全一致），没解析出来的逐人记失败日志——一次请求坏一个人不拖累其他人。
     */
    suspend fun analyzeRelationshipsBatch(
        sessionId: String,
        contactIds: List<String>,
    ): BatchRelationshipResult {
        if (!enabled()) return BatchRelationshipResult.fail(disabledError)
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val config = modelSession(sessionId, settings)
            ?: return BatchRelationshipResult.fail(UiStrings.get(S.wx_error_no_provider))
        val contacts = contactIds.mapNotNull { data.contact(it) }
        if (contacts.isEmpty()) return BatchRelationshipResult.fail(UiStrings.get(S.wx_rel_error_no_chat))

        // 共享材料：正文一次、世界书一次、角色背景一次。
        val storyMessages = readStoryMessages(sessionId)
        val storyLines = WechatRelationshipOps.storyFloorLines(
            storyMessages,
            settings.storyContextFloors,
            settings.storyContextFilter,
            WechatPromptKit.parseStoryFilterTags(settings.storyContextFilterTags),
        )
        val storyText = WechatRelationshipOps.run { fitStoryLines(storyLines) }.joinToString("\n")
        val background = storyBackground(sessionId, data.userInfo.nickname)
        val worldText = buildWorldText(sessionId, settings, background)
        val incremental = !settings.relMilestoneFullReplace

        val books = contacts.map { contact ->
            val chat = data.chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == contact.id }
            BatchBookkeeping(
                material = WechatRelationshipOps.BatchContactMaterial(
                    contact = contact,
                    chatText = chat?.let {
                        WechatPromptKit.formatHistory(data, it, WechatRelationshipOps.BATCH_CHAT_LIMIT, settings.slotTier(chatPromptSlot(it)), mediaFullCount = settings.effectiveMediaPromptFullCount)
                    }.orEmpty(),
                    groupText = WechatRelationshipOps.groupChatsText(
                        data, contact.id, WechatRelationshipOps.BATCH_GROUP_LIMIT, settings.slotTier(WechatPromptSlot.GROUP),
                        settings.effectiveMediaPromptFullCount,
                    ),
                    momentsText = WechatRelationshipOps.momentsText(data, contact.id, settings.relMomentsLimit),
                    knownMilestonesText = if (incremental) {
                        WechatRelationshipOps.knownMilestonesText(data.relationships[contact.id]?.milestones.orEmpty())
                    } else {
                        ""
                    },
                ),
                messageCount = chat?.messages?.size ?: 0,
                matchedFloors = WechatRelationshipOps.matchedFloorCount(storyLines, WechatRelationshipOps.contactAliases(contact)),
            )
        }
        val systemPrompt = WechatRelationshipOps.buildBatchSystemPrompt(
            contacts = books.map { it.material },
            userInfo = data.userInfo,
            storyText = storyText,
            worldText = worldText,
            milestoneIncremental = incremental,
            expandNames = background::expand,
        )
        // 分析温度用专用值；输出是 N 份 JSON，maxTokens 按人数抬高，防止截断坏掉后面的人。
        val genSettings = settings.copy(
            temperature = settings.relTemperature,
            maxTokens = maxOf(settings.maxTokens, contacts.size * 4000),
        )
        val reply = when (val generated = runGeneration(config, systemPrompt, UiStrings.get(S.wx_rel_user_turn), genSettings)) {
            is Generated.Text -> generated.value
            Generated.Empty -> return failBatchAll(sessionId, contacts, UiStrings.get(S.wx_error_empty_reply))
            is Generated.Failed -> return failBatchAll(sessionId, contacts, UiStrings.get(S.wx_error_generation_failed))
        }
        val parsed = WechatRelationshipOps.parseBatch(reply, contacts)
        if (parsed.isEmpty()) {
            return failBatchAll(sessionId, contacts, UiStrings.get(S.wx_rel_error_parse))
        }
        // 关闭总开关的上升沿之间结果可能已回来：落盘前再查一次，关了就丢（数据冻结）。
        if (!enabled()) return failBatchAll(sessionId, contacts, disabledError)
        val fullReplace = settings.relMilestoneFullReplace
        val floorCount = WechatRelationshipOps.floorCount(storyMessages)
        val now = data.nowMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
        val stored = runCatching {
            store.patch(sessionId) { current ->
                val stamp = current.nowMillis.takeIf { it > 0L } ?: now
                WechatRelationshipOps.run {
                    var updated = current
                    for (book in books) {
                        val rel = parsed[book.material.contact.id]
                        if (rel == null) {
                            // 这个人没解析出来：只记失败日志，别人的结果照常落盘。
                            updated = updated.withRelLog(WxRelLog(
                                contactId = book.material.contact.id,
                                atMillis = stamp,
                                trigger = WX_REL_TRIGGER_MANUAL,
                                ok = false,
                                message = UiStrings.get(S.wx_rel_batch_missing).take(LOG_MESSAGE_CHARS),
                            ))
                            continue
                        }
                        val old = updated.relationships[book.material.contact.id]
                        updated = updated.copy(
                            relationships = updated.relationships + (book.material.contact.id to rel.copy(
                                milestones = mergeMilestones(old?.milestones.orEmpty(), rel.milestones, fullReplace),
                                analyzedAtMillis = stamp,
                                messageCount = book.messageCount,
                                storyFloorCount = floorCount,
                                storyMentionCount = book.matchedFloors,
                            )),
                        ).withRelLog(WxRelLog(
                            contactId = book.material.contact.id,
                            atMillis = stamp,
                            trigger = WX_REL_TRIGGER_MANUAL,
                            ok = true,
                            message = rel.stage.take(LOG_MESSAGE_CHARS),
                        ))
                    }
                    updated
                }
            }
        }.isSuccess
        if (!stored) return BatchRelationshipResult.fail(UiStrings.get(S.wx_error_data_unreadable))
        val failed = contacts.count { it.id !in parsed }
        return BatchRelationshipResult(ok = true, succeeded = parsed.size, failed = failed)
    }

    /** 整轮失败（请求失败 / 全体解析失败 / 被开关拦下）：逐人记失败日志，一次都不落盘。 */
    private suspend fun failBatchAll(
        sessionId: String,
        contacts: List<WxContact>,
        message: String,
    ): BatchRelationshipResult {
        for (contact in contacts) {
            writeRelLog(sessionId, contact.id, WX_REL_TRIGGER_MANUAL, ok = false, message = message)
        }
        return BatchRelationshipResult.fail(message)
    }

    // ----------------------------------------------------------------------
    // AI contact avatars
    // ----------------------------------------------------------------------

    /** Result of one avatar-prompt round: contact id → prompt; unmatched names stay out. */
    data class AvatarPromptsResult(val prompts: Map<String, String>, val error: String? = null)

    /** One contact's generated avatar: the kept original plus the 256×256 crop, data-root relative. */
    data class AvatarImageResult(val originalPath: String, val avatarPath: String)

    /** 生图链路是否可用：微信头像共用媒体生成预设，没启用或没配工作流就不该发。 */
    suspend fun imageGenerationReady(): Boolean =
        mediaSettingsStore.load().let { it.enabled && mediaAvailable(MEDIA_TYPE_IMAGE, it.comfyGenerationReady()) }

    /**
     * Ask the model for avatar prompts of [contacts] in one request (the world text rides along
     * once): the avatar slot's rules + the wording rule, one block per contact (a linked card's
     * description included), the same background blocks the contact requests carry. Returns
     * contact id → prompt; names the model produced but the phone cannot match stay out (the
     * caller counts them as failed).
     */
    suspend fun generateAvatarPrompts(
        sessionId: String,
        contacts: List<WxContact>,
        poses: Map<String, String> = emptyMap(),
    ): AvatarPromptsResult {
        if (!enabled()) return AvatarPromptsResult(emptyMap(), disabledError)
        if (contacts.isEmpty()) return AvatarPromptsResult(emptyMap())
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val config = modelSession(sessionId, settings)
            ?: return AvatarPromptsResult(emptyMap(), UiStrings.get(S.wx_error_no_provider))
        val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
        val background = storyBackground(sessionId, data.userInfo.nickname)
        val worldText = buildWorldText(sessionId, settings, background)
        val cards = contacts.filter { it.characterId.isNotBlank() }.associate { contact ->
            contact.id to runCatching { dataStore.readCharacter(contact.characterId).description }
                .getOrNull().orEmpty()
        }.filterValues { it.isNotBlank() }
        val systemPrompt = WechatPromptKit.buildAvatarPromptSystemPrompt(
            settings = settings,
            userName = data.userInfo.nickname,
            contacts = contacts,
            cardDescriptions = cards,
            worldText = worldText,
            storyContext = story,
            characterContext = background.characterContext,
            poses = poses,
        )
        val reply = when (val generated = runGeneration(config, systemPrompt, UiStrings.get(S.wx_avatar_write_user_turn), settings)) {
            is Generated.Text -> generated.value
            Generated.Empty -> return AvatarPromptsResult(emptyMap(), UiStrings.get(S.wx_error_empty_reply))
            is Generated.Failed -> return AvatarPromptsResult(emptyMap(), UiStrings.get(S.wx_error_generation_failed))
        }
        val prompts = mutableMapOf<String, String>()
        for (parsed in WechatReplyParser.parseAvatarPrompts(reply)) {
            val contact = contacts.firstOrNull {
                it.nickname.trim() == parsed.nickname || it.displayName().trim() == parsed.nickname
            } ?: continue
            prompts.putIfAbsent(contact.id, parsed.prompt)
        }
        return AvatarPromptsResult(prompts)
    }

    /**
     * Generate one contact's avatar image from [prompt] through the shared runner: the active
     * preset, the beauty pack and the style the cursor stands on — without advancing the style
     * cycle. The file lands in `user/avatars/`: the untouched original (kept for re-cropping)
     * plus the automatic 5%-from-top square crop at 256×256. Throws with a localized message
     * on failure; nothing is persisted here (the caller owns the contact document).
     */
    suspend fun generateContactAvatar(sessionId: String, contactId: String, prompt: String): AvatarImageResult {
        if (!enabled()) error(disabledError)
        if (prompt.isBlank()) error(UiStrings.get(S.wx_avatar_prompt_missing))
        val mediaSettings = mediaSettingsStore.load()
        check(mediaSettings.enabled && mediaAvailable(MEDIA_TYPE_IMAGE, mediaSettings.comfyGenerationReady())) { UiStrings.get(S.wx_avatar_media_off) }
        val modified = MediaPromptPipeline.injectCharacterTags(prompt, mediaSettings.characterTags).modifiedPrompt
        val output = routedMedia.generate(sessionId, modified, MEDIA_TYPE_IMAGE, consumeStyle = false)
        // 生成的图先落在 user/images/（runner 的固定去处）；头像不是聊天媒体，挪进 user/avatars/。
        val root = dataStore.layout.root.toFile()
        val source = File(root, output.relativePath)
        val stamp = System.currentTimeMillis()
        val tag = contactId.hashCode().toUInt().toString(16).take(8).padStart(8, '0')
        val originalRel = "user/avatars/avai-$tag-$stamp.png"
        val original = File(root, originalRel)
        val moved = withContext(Dispatchers.IO) {
            runCatching {
                original.parentFile?.mkdirs()
                if (!source.renameTo(original)) {
                    source.copyTo(original, overwrite = true)
                    source.delete()
                }
                original.isFile
            }.getOrDefault(false)
        }
        if (!moved) error(UiStrings.get(S.wx_error_generation_failed))
        currentCoroutineContext().ensureActive()
        val avatarRel = "user/avatars/av-$tag-$stamp.png"
        val cropped = withContext(Dispatchers.IO) { avatarCropper.crop(original, File(root, avatarRel)) }
        if (!cropped) error(UiStrings.get(S.wx_avatar_crop_failed))
        return AvatarImageResult(originalPath = originalRel, avatarPath = avatarRel)
    }

}
