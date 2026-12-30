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
import app.tellev.core.model.WorldBook
import app.tellev.core.model.WorldBookEntry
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
import app.tellev.core.storage.repository.PersonaRepository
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

/**
 * 【同城动态】整墙文本（JVM 可测）：先剔除 [excludePostIds] 再按 [cfg] 的 feedLimit 截断，
 * 被剔除的互动帖不占墙的名额。活动群同时注入互动段时用，避免同一帖出现两次。
 */
internal fun wechatAmbientFeedText(
    data: WechatData,
    cfg: WxModuleContextSettings,
    excludePostIds: Set<String> = emptySet(),
): String {
    val posts = data.localFeed?.posts.orEmpty()
        .filter { it.id !in excludePostIds }
        .take(cfg.feedLimit.coerceAtLeast(1))
    if (posts.isEmpty()) return ""
    return posts.joinToString("\n") { post ->
        val author = when (post.authorKind) {
            WX_ME, WechatLocalFeedOps.KIND_ME -> data.userInfo.nickname
            WechatLocalFeedOps.KIND_CONTACT -> data.contact(post.authorId)?.displayName() ?: post.authorId
            else -> data.nearbyPeople.firstOrNull { it.id == post.authorId }?.name ?: post.authorId
        }
        val loc = post.placeName.takeIf { it.isNotBlank() }?.let { "（在$it）" }.orEmpty()
        "- $author：${post.text.take(120)}$loc"
    }
}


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
        /** 本轮解析出的话题卡（聊天窗口话题卡开关开着时才有）。 */
        val topicCards: List<String> = emptyList(),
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
        val result = runRound(sessionId, ContactRoundStrategy(sessionId, chatId, null, mediaScope, onMediaSettled), windowOpen)
        return if (result.ok) {
            SendResult(true, incomingCall = result.incomingCall, topicCards = result.topicCards)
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
        /** 聊天回复也带话题卡：窗口据此在输入框上方展示可点的下一句话。 */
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
    ): CallRoundResult = runRound(
        sessionId,
        ContactRoundStrategy(sessionId, chatId, callRound, mediaScope, onFrameSettled, onXrayStarted, onXraySettled),
        windowOpen,
    )

    /**
     * 一轮回复的共享骨架（§17.3 编排统一）：provider / 时间门禁、待回复判定、生成、落库校验、
     * 话题卡与时钟推进都在这里，会话差异收在 [ChatRoundStrategy]（正式聊天 / 通话 =
     * [ContactRoundStrategy]，陌生人临时会话 = NearbyRoundStrategy）。
     */
    private suspend fun runRound(
        sessionId: String,
        strategy: ChatRoundStrategy,
        windowOpen: () -> Boolean,
    ): CallRoundResult {
        if (!enabled()) return CallRoundResult.fail(disabledError)
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        // 插件路由下的会话级模型校验（绑定失效 / 会话不匹配 / 权限不齐 → 拒绝本轮请求）。
        val config = modelSession(sessionId, settings)?.config
            ?: return CallRoundResult.fail(UiStrings.get(S.wx_error_no_provider))
        val chat = strategy.resolveChat(data) ?: return CallRoundResult.fail(UiStrings.get(S.wx_error_chat_missing))
        // Without a synced clock nothing on the phone may be dated: refuse rather than stamp
        // the real wall-clock time into a story that lives on its own timeline.
        if (!data.timeSynced) return CallRoundResult.fail(UiStrings.get(S.wx_error_time_not_synced))
        val latest = strategy.latestMessages(chat)
        // 通话首轮（接通后对方先开口）没有新的用户消息：触发语境由 callRound 携带（§4.3）。
        if (latest.isEmpty() && !strategy.allowEmptyLatest) {
            return CallRoundResult.fail(UiStrings.get(S.wx_error_no_new_message))
        }
        // Every time in the request is dated from the phone's shared clock, not the system one.
        val clock = data.nowMillis
        val topicCardsOn = strategy.topicCardsOn(settings, chat)
        val reply = when (val generated = strategy.generate(data, settings, chat, clock, config, topicCardsOn)) {
            is RoundGeneration.Reply -> generated.text
            is RoundGeneration.Failed -> return CallRoundResult.fail(generated.error)
        }
        val parsed = WechatReplyParser.parseLines(reply)
        val outcome = strategy.apply(data, settings, chat, clock, reply, parsed, windowOpen)
        // 纯动作的回复（只写 [领取红包] / [挂断] 等，没有消息行）也是成功的一轮：状态已回写。
        if (outcome.added.isEmpty() && !outcome.actedOnly) {
            return CallRoundResult.fail(UiStrings.get(S.wx_error_parse_failed))
        }
        // The shared clock moves to where the reply says this round ended — never behind its
        // last message, and never backwards. 纯动作轮没有新消息，时间只跟模型声明走；
        // 临时会话不推进（advanceClock=false，保持现状）。
        if (strategy.advanceClock) {
            val stated = WechatReplyParser.extractCurrentTime(reply) ?: WX_TIME_UNSYNCED
            val end = if (outcome.added.isEmpty()) stated else maxOf(stated, outcome.added.maxOf { it.createdAtMillis })
            if (end > data.nowMillis) {
                store.update(sessionId) { if (end > it.nowMillis) it.copy(nowMillis = end) else it }
                // M2（2026-12-25）：微信时钟往前推 → 回写正文最近 AI 楼层的时间标签。
                clockWriteBack?.invoke(sessionId, end)
            }
        }
        return CallRoundResult(
            ok = true,
            hangup = outcome.hangup,
            framePrompt = outcome.framePrompt,
            frameXrayPrompt = outcome.frameXrayPrompt,
            frameDeclare = outcome.frameDeclare,
            frameFallback = outcome.frameFallback,
            incomingCall = outcome.incomingCall,
            topicCards = if (topicCardsOn) WechatReplyParser.extractTopicCards(reply) else emptyList(),
            // AI 用的道具（按出现顺序带次数）：调用方排队播特效。
            props = parsed.mapNotNull { line ->
                val (prop, count) = WxCallProps.parseAct(line.act)
                prop?.takeIf { line.sender != WX_ME }?.let { it to count }
            },
        )
    }

    /**
     * 正式聊天 / 视频通话的策略（§17.3 B1）：普通分支、预设分支与通话分支（触发语境、
     * 整轮无台词重试）收在 [generate]；落库、[视频来电]、帧改道与兜底续帧收在 [apply]。
     */
    private inner class ContactRoundStrategy(
        private val sessionId: String,
        override val chatId: String,
        /** null = 普通聊天轮；非 null = 通话轮（§3.2 视频通话设计文档）。 */
        private val callRound: VideoCallRound?,
        private val mediaScope: CoroutineScope?,
        private val onMediaSettled: suspend () -> Unit,
        private val onXrayStarted: suspend () -> Unit = {},
        private val onXraySettled: suspend () -> Unit = {},
    ) : ChatRoundStrategy {

        override val allowEmptyLatest: Boolean get() = callRound?.opening == true

        // 私聊普通轮只剔除普通待回复消息（视频通话消息全不计）；通话轮次沿用原口径。
        override fun latestMessages(chat: WxChat): List<WxMessage> =
            if (callRound == null) {
                WechatPromptKit.latestPrivateUserMessages(chat)
            } else {
                WechatPromptKit.latestUserMessages(chat)
            }

        // 通话互动增强（§8.6/§8.8）：通话与聊天窗口各一个话题卡开关。
        override fun topicCardsOn(settings: WechatSettings, chat: WxChat): Boolean =
            if (callRound == null) chat.topicCards ?: settings.chatTopicCards else settings.callTopicCards

        override suspend fun generate(
            data: WechatData,
            settings: WechatSettings,
            chat: WxChat,
            clock: Long,
            config: ProviderConfig,
            topicCardsOn: Boolean,
        ): RoundGeneration {
            val peerGroupText = settings.peerGroupText(data, chat)
            val tier = settings.slotTier(chatPromptSlot(chat))
            // 历史里有动作消息（act 非空）才追加「动作句不是台词」的说明（§8.8）。
            val hasActHistory = callRound != null && chat.messages.any { it.act != null }
            // 通话回复整轮只有括号动作、没有说出口的台词时重试一次（接通首轮常见）：
            // 重试说明追加在通话规则之后（预设模式追加在优先级声明之前）。
            var retryNote = ""
            var attempt = 0
            while (true) {
                val reply = if (settings.presetMode) {
                    // 预设模式：聊天回复走正文同款引擎管线，由导入的预设驱动（docs/WECHAT_PRESET_MODE_DESIGN.md）。
                    // 预设读不出不静默回退旧路径——用户以为在用预设，回退会给出误导性的结果，直接报错。
                    val engine = promptEngine
                        ?: return RoundGeneration.Failed(UiStrings.get(S.wx_error_preset_mode_unreadable))
                    val preset = WechatPromptKit.parseImportedPreset(settings.presetModePresetName, settings.presetModePresetJson, config.providerType)
                        ?: return RoundGeneration.Failed(UiStrings.get(S.wx_error_preset_mode_unreadable))
                    // 引擎的模板求值禁止主线程（正文在后台线程调 build），组装整段放 Default。
                    val messages = withContext(Dispatchers.Default) {
                        buildPresetModeMessages(
                            sessionId, settings, data, chat, clock, config.providerType, preset, engine,
                            callRound, retryNote, topicCardsOn, hasActHistory,
                            xrayOn = callRound?.xrayOn == true && tierCallHasFrames(tier),
                        )
                    }
                    when (val generated = runGeneration(config, messages, settings, presetModeGenPreset(config, preset, settings), sessionId = sessionId)) {
                        is Generated.Text -> generated.value
                        Generated.Empty -> return RoundGeneration.Failed(UiStrings.get(S.wx_error_empty_reply))
                        is Generated.Failed -> return RoundGeneration.Failed(UiStrings.get(S.wx_error_generation_failed))
                    }
                } else {
                    val systemPrompt = buildChatPrompt(sessionId, settings, data, chat, clock, peerGroupText, callRound)
                    // Same line format as the history block, then the format reminder (last thing read);
                    // 通话场景再追加触发语境与通话规则（追加不替换，压轴顺序照旧）。
                    val baseTurn = if (callRound == null) {
                        WechatPromptKit.chatUserTurn(
                            data, chat, clock, tier, peerGroupText,
                            mediaFullCount = settings.effectiveMediaPromptFullCount,
                            topicCards = topicCardsOn,
                        )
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
                    when (val generated = runGeneration(config, systemPrompt, userTurn, settings, sessionId = sessionId)) {
                        is Generated.Text -> generated.value
                        // The call went through but carried no text: tell the user why instead of
                        // blaming the API configuration.
                        Generated.Empty -> return RoundGeneration.Failed(UiStrings.get(S.wx_error_empty_reply))
                        is Generated.Failed -> return RoundGeneration.Failed(UiStrings.get(S.wx_error_generation_failed))
                    }
                }
                if (attempt == 0 && callRound != null &&
                    WechatReplyParser.isCallReplyWithoutSpeech(WechatReplyParser.parseLines(reply))
                ) {
                    attempt++
                    retryNote = WechatPromptKit.CALL_SPEECH_RETRY_NOTE
                    continue
                }
                return RoundGeneration.Reply(reply)
            }
        }

        override suspend fun apply(
            data: WechatData,
            settings: WechatSettings,
            chat: WxChat,
            clock: Long,
            reply: String,
            parsed: List<WechatReplyParser.ParsedLine>,
            windowOpen: () -> Boolean,
        ): RoundApply {
            val tier = settings.slotTier(chatPromptSlot(chat))
            // The read/unread call happens now, not when the request was made: between tap and
            // landing the user may have left the window.
            val added = appendReply(
                sessionId, chatId, data, reply, clock,
                markUnread = !windowOpen(), mediaScope, onMediaSettled,
                callId = callRound?.callId,
            )
            val actedOnly = parsed.any { it.action.isNotEmpty() }
            val hangup = parsed.any { it.action == WX_ACTION_HANG_UP }
            // 私聊回复里的 [视频来电]：置待处理来电（仅生图档单聊；群聊与通话轮次忽略）。
            // 只写这一行的回复算成功的一轮，交给 app 级来电覆盖层（§1.4/§4.2 视频通话设计文档）。
            var incomingCall = false
            if (callRound == null &&
                WechatReplyAssembler.acceptsIncomingCall(chat, settings.slotTier(WechatPromptSlot.SINGLE), parsed)
            ) {
                incomingCall = true
                val pending = WxPendingCall(
                    id = "call-in-${java.util.UUID.randomUUID()}",
                    contactId = chat.contactId,
                    createdAtMillis = clock,
                )
                runCatching {
                    store.update(sessionId) { current ->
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
                    val prompt = framePrompt ?: return RoundApply(added, actedOnly, hangup = hangup)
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
            return RoundApply(
                added = added,
                actedOnly = actedOnly,
                hangup = hangup,
                incomingCall = incomingCall,
                framePrompt = framePrompt,
                frameXrayPrompt = frameXrayPrompt,
                frameDeclare = frameDeclare,
                frameFallback = frameFallback,
            )
        }
    }

    /**
     * 陌生人临时会话的策略（§17.3 B2）：普通 / 预设两条请求组装与临时会话落库都在这里。
     * 历史行统一走 [WechatGreetingOps.nearbyHistoryText]（短时间戳，条数与正式聊天同源）。
     */
    private inner class NearbyRoundStrategy(
        private val sessionId: String,
        override val chatId: String,
        private val userTurnText: String,
        private val mediaScope: CoroutineScope?,
        /** 每张配图落地（成功 / 失败）后的回调（2026-12-25 五期：临时会话也要回刷页面数据）。 */
        private val onMediaSettled: suspend () -> Unit = {},
    ) : ChatRoundStrategy {

        // 「生成回复」按钮的一轮没有新的待回复消息（触发语境由 userTurnText 携带）；
        // 会话还没落档时允许原地建（首轮回复落库时 applyGreetingTurn 建）。
        override val allowEmptyLatest: Boolean = true

        // 临时会话不推进共享时钟、不按窗口记未读（保持并入前的现状）。
        override val advanceClock: Boolean = false

        override fun resolveChat(data: WechatData): WxChat? =
            NearbyChatStore.chat(data, chatId)
                ?: WxChat(id = chatId, type = WX_CHAT_SINGLE, contactId = chatId, nearbyPersonId = chatId)

        override fun latestMessages(chat: WxChat): List<WxMessage> = WechatPromptKit.latestUserMessages(chat)

        override fun topicCardsOn(settings: WechatSettings, chat: WxChat): Boolean =
            chat.topicCards ?: settings.chatTopicCards

        override suspend fun generate(
            data: WechatData,
            settings: WechatSettings,
            chat: WxChat,
            clock: Long,
            config: ProviderConfig,
            topicCardsOn: Boolean,
        ): RoundGeneration {
            val person = data.nearbyPeople.firstOrNull { it.id == chatId }
                ?: return RoundGeneration.Failed(UiStrings.get(S.wx_error_chat_missing))
            val mediaTier = settings.slotTier(WechatPromptSlot.SINGLE)
            val profileText = nearbyProfileText(data, person)
            val history = WechatGreetingOps.nearbyHistoryText(
                data, chat, person.name, settings.historyMessageLimit, mediaTier, settings.effectiveMediaPromptFullCount,
            )
            val userTurn = WechatGreetingOps.greetingUserTurn(
                userTurnText, data.userInfo.nickname.ifBlank { "User" }, person.name,
            )
            val knockReason = NearbyChatStore.view(data, chatId)?.knockReason.orEmpty()
            // 预设模式（V2 §2.2 打招呼会话走聊天预设路径）：尾注 = SINGLE 槽文本 + 陌生人框架；
            // 普通模式走 buildGreetingPrompt 拼接（与旧路径一致：普通路径不垫破限槽）。
            return if (settings.presetMode) {
                val engine = promptEngine
                    ?: return RoundGeneration.Failed(UiStrings.get(S.wx_error_preset_mode_unreadable))
                val preset = WechatPromptKit.parseImportedPreset(settings.presetModePresetName, settings.presetModePresetJson, config.providerType)
                    ?: return RoundGeneration.Failed(UiStrings.get(S.wx_error_preset_mode_unreadable))
                val tail = WechatGreetingOps.greetingFrameText(
                    settingsNearbyText = settings.promptText(WechatPromptSlot.NEARBY),
                    person = person,
                    // 与普通路径同用 :739 已算好的 nearbyProfileText（材料 fix 2026-12-27）：
                    // 世界书角色拿条目原文，不用结构化档案。
                    profileText = profileText,
                    placeName = person.placeName,
                    data = data,
                    nowMillis = clock,
                    knockReason = knockReason,
                    mediaTier = mediaTier,
                ).let { frame ->
                    val slot = WechatPromptKit.expandMacros(
                        settings.promptText(WechatPromptSlot.SINGLE),
                        mapOf(
                            "user" to data.userInfo.nickname.ifBlank { "User" },
                            "chatName" to person.name,
                            "chatType" to "私聊",
                        ),
                    )
                    val topicRule = if (topicCardsOn) {
                        WechatPromptKit.expandMacros(
                            WechatPromptKit.TOPIC_CARDS_RULE,
                            WechatPromptKit.buildChatMacros(data, chat, clock),
                        )
                    } else ""
                    // 位置声明（2026-12-25）：临时会话与私聊一样每轮必带 <location>。
                    listOf(
                        WechatPromptKit.WECHAT_WORLD_LINE, slot, frame, topicRule,
                        WechatGreetingOps.greetingLocationSection(person, data),
                        WechatPromptKit.MOOD_REPORT_RULE,
                    ).filter { it.isNotBlank() }.joinToString("\n\n")
                }
                val messages = withContext(Dispatchers.Default) {
                    buildPresetModeGreetingMessages(
                        sessionId, settings, data, person, clock, config.providerType,
                        preset, engine, profileText, history, userTurn, tail,
                    )
                }
                when (val generated = runGeneration(config, messages, settings, presetModeGenPreset(config, preset, settings), sessionId = sessionId)) {
                    is Generated.Text -> RoundGeneration.Reply(generated.value)
                    Generated.Empty -> RoundGeneration.Failed(UiStrings.get(S.wx_error_empty_reply))
                    is Generated.Failed -> RoundGeneration.Failed(UiStrings.get(S.wx_error_generation_failed))
                }
            } else {
                val prompt = WechatGreetingOps.buildGreetingPrompt(
                    settingsSingleText = settings.promptText(WechatPromptSlot.SINGLE),
                    settingsNearbyText = settings.promptText(WechatPromptSlot.NEARBY),
                    person = person,
                    profileText = profileText,
                    placeName = person.placeName,
                    data = data,
                    nowMillis = clock,
                    historyText = history,
                    knockReason = knockReason,
                    mediaTier = mediaTier,
                    topicCards = topicCardsOn,
                    locationSection = WechatGreetingOps.greetingLocationSection(person, data),
                )
                val generated = runModuleGeneration(prompt, userTurn)
                if (generated.ok) {
                    RoundGeneration.Reply(generated.text)
                } else {
                    RoundGeneration.Failed(generated.error ?: UiStrings.get(S.wx_error_generation_failed))
                }
            }
        }

        override suspend fun apply(
            data: WechatData,
            settings: WechatSettings,
            chat: WxChat,
            clock: Long,
            reply: String,
            parsed: List<WechatReplyParser.ParsedLine>,
            windowOpen: () -> Boolean,
        ): RoundApply {
            val segmentKey = WechatTimeFormat.nearbySegmentKey(clock)
            val tier = settings.slotTier(WechatPromptSlot.SINGLE)
            val turn = WechatGreetingOps.parseGreetingTurn(
                reply,
                chat = chat,
                data = data,
                personId = chatId,
                nowMillis = clock,
                mediaTier = tier,
            )
            // 与正式聊天对齐（2026-12-25，ContactRoundStrategy.apply 同款）：动作行（领取红包 / 收退转账）
            // 走同一条 actionsFromLines——陌生人按 peerName 解析；[视频来电] 置待处理来电。
            val person = data.nearbyPeople.firstOrNull { it.id == chatId }
            val storeChat = NearbyChatStore.chat(data, chatId) ?: chat
            val storeChatId = storeChat.id
            val actions = WechatReplyAssembler.actionsFromLines(
                storeChat.copy(messages = storeChat.messages + turn.messages), data, turn.actionLines, peerName = person?.name,
            )
            var incomingCall = WechatReplyAssembler.acceptsIncomingCall(storeChat, tier, turn.actionLines)
            if (turn.messages.isEmpty() && actions.isEmpty() && !incomingCall) return RoundApply(emptyList(), actedOnly = false)
            // 请求在途期间被总开关关掉：结果丢弃不落盘（关闭 = 数据冻结）。
            if (!enabled()) return RoundApply(emptyList(), actedOnly = false)
            var changes: List<WechatLocationOps.FloorLocationChange> = emptyList()
            var addedPlaces: List<String> = emptyList()
            // 即时心情回报（2026-12-27）：临时会话也从拆壳后的原文解析，与位置同一落盘事务写回。
            val moods = WechatMoodOps.parseMoodEntries(WechatReplyParser.unwrapJsonShell(reply))
            val written = runCatching {
                store.update(sessionId) { current ->
                    val afterTurn = WechatGreetingOps.applyGreetingTurn(current, chatId, turn, segmentKey)
                    val currentChat = NearbyChatStore.chat(current, chatId) ?: return@update current
                    // <location> 块与 [定位] 行都更新陌生人的位置（与正式聊天同一事务口径）。
                    val chatLoc = WechatLocationOps.applyChatReplyLocationsTracked(
                        WechatReplyAssembler.applyActions(afterTurn, currentChat.id, actions),
                        reply,
                    )
                    val replyLoc = WechatLocationOps.applyReplyLocationsTracked(
                        chatLoc.data, currentChat.id, turn.lines,
                    )
                    addedPlaces = (chatLoc.addedPlaces + replyLoc.addedPlaces).filter { it.isNotBlank() }.distinct()
                    // 即时心情（2026-12-27）：陌生人 / 群成员的心情也即时写回。
                    val withMood = WechatMoodOps.apply(replyLoc.data, currentChat.id, moods)
                    // M1（2026-12-25）：陌生人自己不回写，但若声明了某个联系人的位置走同一 diff。
                    changes = WechatLocationOps.floorLocationChanges(current, withMood)
                    withMood
                }
            }.getOrNull()
            if (incomingCall) {
                val pending = WxPendingCall(
                    id = "call-in-${java.util.UUID.randomUUID()}",
                    contactId = chatId,
                    createdAtMillis = clock,
                )
                runCatching {
                    store.update(sessionId) { current ->
                        WechatReplyAssembler.withIncomingCall(current, pending, missedText = UiStrings.get(S.wx_call_missed))
                    }
                }.onFailure { incomingCall = false }
            }
            if (written == null) {
                // 会话落盘失败：只剩来电（独立事务）时算成功的一轮，否则按失败处理。
                return RoundApply(emptyList(), actedOnly = incomingCall, incomingCall = incomingCall)
            }
            if (changes.isNotEmpty()) locationWriteBack?.invoke(sessionId, changes)
            if (addedPlaces.isNotEmpty()) newPlacesNotice?.invoke(addedPlaces)
            // 档位允许的图片 / 视频：落地后在后台按同一条媒体管线生成（文字先落地、图后填，
            // 与正式聊天同一口径；生图不扣住这一轮的忙态 / 计时）。
            val media = turn.messages.filter { it.type == WX_MSG_IMAGE || it.type == WX_MSG_VIDEO }
            if (media.isNotEmpty()) {
                val job: suspend () -> Unit = { startMedia(sessionId, storeChatId, media, onMediaSettled) }
                if (mediaScope != null) mediaScope.launch { job() } else job()
            }
            return RoundApply(
                added = turn.messages,
                actedOnly = turn.messages.isEmpty(),
                incomingCall = incomingCall,
            )
        }
    }

    /**
     * 临时会话的主动敲门原因（材料 fix 2026-12-27）：按对方 personId（[WxChat.nearbyPersonId]）
     * 查 [NearbyChatStore]——建会话时 chat.id 撞车会改成 wxc-*，按 chat.id 查会落空。
     * 非临时会话返回空。
     */
    private fun nearbyKnockReason(data: WechatData, chat: WxChat): String =
        chat.nearbyPersonId.takeIf { it.isNotBlank() }
            ?.let { NearbyChatStore.view(data, it)?.knockReason.orEmpty() }
            .orEmpty()

    /** 陌生人档案文本：世界书角色实时读条目内容，其余用生成时落好的结构化档案（模块同款）。 */
    private suspend fun nearbyProfileText(data: WechatData, person: WxNearbyPerson): String {
        val ref = person.worldBookRef
        if (person.source == "worldbook" && ref != null) {
            val book = runCatching { dataStore.readWorldBook(ref.bookId) }.getOrNull()
            val entry = book?.entries?.firstOrNull { it.id == ref.entryId }
            if (entry != null && entry.content.isNotBlank()) {
                return entry.content
            }
        }
        return WechatGreetingOps.profileText(person)
    }

    /** The slot whose rules one window's request is built from (see [WechatPromptKit.buildChatSystemPrompt]). */
    private fun chatPromptSlot(chat: WxChat): WechatPromptSlot =
        if (chat.type == WX_CHAT_GROUP) WechatPromptSlot.GROUP else WechatPromptSlot.SINGLE

    /**
     * 窗口的位置声明段：单聊走 [WechatLocationPrompt.singleChatTailSection]（对端是正式联系人
     * 或临时会话的附近陌生人），群聊走 [WechatLocationPrompt.groupChatTailSection]（2026-12-25 M3）。
     * 没地图 / 没词典 → 空串。
     */
    private fun chatLocationSection(data: WechatData, chat: WxChat): String {
        if (chat.type == WX_CHAT_GROUP) {
            return WechatLocationPrompt.groupChatTailSection(data, chat, data.map).orEmpty()
        }
        if (chat.type != WX_CHAT_SINGLE || chat.contactId.isEmpty()) return ""
        val contact = data.contact(chat.contactId)
        val nearby = if (contact == null) data.nearbyPeople.firstOrNull { it.id == chat.contactId } else null
        val peerName = contact?.displayName()?.ifBlank { null } ?: nearby?.name ?: return ""
        return WechatLocationPrompt.singleChatTailSection(
            peerName, data.map,
            peerPlace = contact?.placeName.orEmpty().ifBlank { nearby?.placeName.orEmpty() },
            myPlace = data.map?.myPlace.orEmpty(),
        ).orEmpty()
    }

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
        // 世界书文字（剥脚本份）；关键词扫描并入最近聊天记录（设计 §8，与请求里发的是同一份）。
        // 普通路径无引擎（材料 fix 2026-12-27）：「去脚本」关时这里原文照发，不因开关关而整段消失。
        val worldText = buildWorldText(sessionId, settings, background, extraScanText = historyText)
        // 陌生人的视频通话（临时会话 + 通话轮）：简版 persona 换成完整陌生人框架（场景行 +
        // 「陌生人提示词」槽位 + 档案 / 心情 / 隐藏层），与文字聊天同一份做人规则；文字聊天轮
        // 不走这里（NearbyRoundStrategy），AI 代发等无通话场景不受影响。
        val nearbyCallText = callRound?.let {
            data.temporaryPeer(chat)?.let { person ->
                WechatGreetingOps.greetingFrameText(
                    settingsNearbyText = settings.promptText(WechatPromptSlot.NEARBY),
                    person = person,
                    // 陌生人通话档案与文字附近聊天同一份（材料 fix 2026-12-27）：世界书来源
                    // 的角色拿条目原文，不用生成时落好的结构化档案。
                    profileText = nearbyProfileText(data, person),
                    placeName = person.placeName,
                    data = data,
                    nowMillis = nowMillis,
                    // 主动敲门的原因随档案进请求（此前丢了）。
                    knockReason = nearbyKnockReason(data, chat),
                    callScene = true,
                )
            }
        }.orEmpty()
        // 活动群（拍板 #10）：chat.id 是某活动的 groupId 时按 activityGroupContext 裁
        // 背景段（普通与预设同一份开关），并拼【活动信息】（恒注）+ 动态 / 我节。
        // 活动群只可能是群聊；单聊 id 与活动 groupId 即便碰撞也不该套活动配置。
        val activity = if (chat.type == WX_CHAT_GROUP) {
            data.activities.firstOrNull { it.groupId == chat.id }
        } else null
        val actCfg = activity?.let { settings.activityGroupContext }
        // 用户和聊天对象（群聊 = 群成员）在动态 / 朋友圈里真实互动过的事实（2026-12-26）。
        val interactionBlock = WechatInteractionOps.interactedText(
            data = data,
            peerIds = WechatPromptKit.chatMembers(chat),
            header = if (chat.type == WX_CHAT_GROUP) "群成员和用户互动过" else "用户和 TA 在微信里的互动",
        )
        // 活动群整墙与新互动段并存时，已列进互动段的帖子从整墙剔除（用户拍板：不重复）。
        val interactionFeedIds = if (actCfg?.feed == true) {
            WechatInteractionOps.interactedFeedPostIds(data, WechatPromptKit.chatMembers(chat))
        } else emptySet()
        return WechatPromptKit.buildChatSystemPrompt(
            settings = settings,
            data = data,
            chat = chat,
            worldText = if (actCfg?.worldBook == false) "" else worldText,
            storyContext = if (actCfg?.story == false) "" else story,
            characterContext = if (actCfg?.character == false) "" else background.characterContext,
            nowMillis = nowMillis,
            historyText = historyText,
            peerGroupText = peerGroupText,
            // 聊天记录 = 群成员与用户的私聊（含临时会话），活动群按开关裁（默认开）。
            memberPrivateText = if (actCfg?.chats == false) "" else settings.memberPrivateText(data, chat),
            nearbyCallText = nearbyCallText,
            activityInfoText = activity?.let {
                buildString {
                    append(WechatActivityOps.activityInfoText(data, chat.id, nowMillis))
                    if (actCfg?.feed == true) {
                        val feed = moduleFeedText(data, actCfg, interactionFeedIds)
                        if (feed.isNotBlank()) append("\n\n【同城动态】\n" + feed)
                    }
                    if (actCfg?.me == true) {
                        val me = moduleMeText(data, background)
                        if (me.isNotBlank()) append("\n\n【我是谁】\n" + me)
                    }
                }
            }.orEmpty(),
            interactionBlock = interactionBlock,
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
    private fun presetModeGenPreset(config: ProviderConfig, preset: GenerationPreset, settings: WechatSettings): GenerationPreset =
        preset.copy(
            id = "wechat-preset-mode",
            name = "WeChat preset mode",
            providerType = config.providerType,
            maxTokens = settings.maxTokens,
        )

    /** 联系人挂的角色卡名（预设模式合成卡的 {{char}} 优先取它，与正文同源）；没挂卡返回 null。 */
    private suspend fun contactCardName(data: WechatData, chat: WxChat): String? =
        WechatPromptKit.chatMembers(chat).firstNotNullOfOrNull { id ->
            data.groupMember(id)?.characterId?.takeIf { it.isNotBlank() }?.let { cid ->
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
        // 活动群【活动信息】段（拍板 #10）：文字回复与通话回复两分支共用（材料 fix
        // 2026-12-27 补通话侧），和普通模式保持同一份 activityInfoText。
        val activitySection = WechatActivityOps.activityInfoSection(data, chat, nowMillis)
        val tail = if (callRound == null) {
            WechatPromptKit.presetModeTail(
                settings, chat, WechatPromptKit.buildChatMacros(data, chat, nowMillis),
                WechatPromptKit.worldBookHasImageRules(worldText),
                // 支持通话档位的历史通话行兜底（通话轮次不加：通话规则要求写这些行）。
                callHistoryNote = WechatPromptKit.callHistoryGuard(data, chat, tier),
                // 单聊 / 群聊（含临时会话）的位置声明段（2026-12-25：预设模式此前漏了；群聊 M3 补上）。
                locationSection = chatLocationSection(data, chat),
                activitySection = activitySection,
                // 聊天即时心情（2026-12-27）：预设模式也与普通模式同口径。
                moodText = WechatPromptKit.chatMoodBlock(data, chat),
            )
        } else {
            WechatPromptKit.presetModeCallTail(
                settings, chat, WechatPromptKit.buildChatMacros(data, chat, nowMillis),
                WechatPromptKit.worldBookHasImageRules(worldText),
                retryNote = retryNote,
                topicCards = topicCards,
                hasActHistory = hasActHistory,
                xrayOn = xrayOn && tierCallHasFrames(tier),
                headNote = data.temporaryPeer(chat)?.let { person ->
                    WechatGreetingOps.greetingFrameText(
                        settingsNearbyText = settings.promptText(WechatPromptSlot.NEARBY),
                        person = person,
                        // 陌生人通话档案与文字附近聊天同一份 + 敲门原因（材料 fix 2026-12-27）。
                        profileText = nearbyProfileText(data, person),
                        placeName = person.placeName,
                        data = data,
                        nowMillis = nowMillis,
                        knockReason = nearbyKnockReason(data, chat),
                        callScene = true,
                    )
                }.orEmpty(),
                // 通话尾注同样补位置声明与活动信息（材料 fix 2026-12-27）。
                locationSection = chatLocationSection(data, chat),
                activitySection = activitySection,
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
                        if (callRound == null && topicCards) {
                            WechatPromptKit.expandMacros(
                                WechatPromptKit.TOPIC_CARDS_RULE,
                                WechatPromptKit.buildChatMacros(data, chat, nowMillis),
                            )
                        } else null,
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
     * 打招呼临时会话的预设模式消息列表（V2 §2.2 打招呼会话特殊：它本来就是对对话，走聊天
     * 预设路径同款构造）——character = 陌生人档案（明面 + 隐藏 + 说话习惯），persona = 我，
     * 楼层 = 打招呼记录（一个楼层装整段行文本，预设的 @深度注入照常可挂），user = 这句话，
     * 尾注 = SINGLE 槽文本 + 陌生人临时会话框架（[tailText]，压轴）。回复解析仍走
     * [WechatReplyParser]（模块侧不变）。assistant 预填保留——它是对方回复的开场，与聊天回复同款。
     */
    suspend fun buildPresetModeGreetingMessages(
        sessionId: String,
        settings: WechatSettings,
        data: WechatData,
        person: WxNearbyPerson,
        nowMillis: Long,
        providerType: String,
        preset: GenerationPreset,
        engine: PromptEngine,
        /** 陌生人档案文本（明面 + 隐藏 + 说话习惯；[WechatGreetingOps.profileText] 出）。 */
        characterText: String,
        /** 打招呼记录（[WechatGreetingOps.nearbyHistoryText] 出的行文本；空 = 还没聊过）。 */
        historyText: String,
        /** 这轮的 user 输入（新消息 + 提醒只扮演对方）。 */
        userTurn: String,
        /** 尾注：SINGLE 槽文本（宏已展开）+ [WechatGreetingOps.greetingFrameText] 的陌生人框架。 */
        tailText: String,
    ): List<PromptMessage> {
        val background = storyBackground(sessionId, data.userInfo.nickname)
        // 世界书带法统一 resolver（材料 fix 2026-12-27）：打招呼临时会话没有活动群
        // （activityWorldBook = null），TEXT = 剥好的文字垫成「世界设定」楼层（在打招呼记录
        // 之前，关键词扫描并入这份记录）；ENGINE = 整本书副本交给引擎按预设位置注入。
        val worldRoute = chatWorldBookRoute(settings, activityWorldBook = null)
        val worldText = if (worldRoute == WxWorldBookRoute.TEXT) {
            buildWorldText(sessionId, settings, background, extraScanText = historyText)
        } else ""
        val worldBooks = if (worldRoute == WxWorldBookRoute.ENGINE) worldBooksForEngine(sessionId, settings) else emptyList()
        val worldFloors = if (worldText.isNotBlank()) listOf(WechatPromptKit.presetModeWorldFloor(worldText)) else emptyList()
        // 用户和这个陌生人真实互动过的动态 / 朋友圈（2026-12-26），垫在打招呼记录之前。
        val interactionBlock = WechatInteractionOps.interactedText(
            data, listOf(person.id), header = "用户和这个陌生人互动过",
        )
        val interactionFloors = if (interactionBlock.isBlank()) emptyList() else listOf(
            ChatMessage(
                id = "wxg-interactions",
                role = MessageRole.System,
                name = "",
                content = interactionBlock,
                createdAtMillis = 0L,
            ),
        )
        val floors = worldFloors + interactionFloors + (if (historyText.isBlank()) emptyList() else listOf(
            ChatMessage(
                id = "wxg-history",
                role = MessageRole.Assistant,
                name = person.name,
                content = historyText,
                createdAtMillis = 0L,
            ),
        ))
        val macroFloors = floors + ChatMessage(
            id = "wxg-input",
            role = MessageRole.User,
            name = data.userInfo.nickname.ifBlank { "User" },
            content = userTurn,
            createdAtMillis = nowMillis,
        )
        val out = engine.build(
            PromptBuildRequest(
                character = WechatPromptKit.presetModeCharacter(person.name, characterText, ""),
                persona = WechatPromptKit.presetModePersona(
                    data.userInfo.nickname,
                    background.expand(data.userInfo.description),
                ),
                messages = floors,
                worldBooks = worldBooks,
                preset = preset.copy(id = "wechat-preset-mode", providerType = providerType, maxTokens = settings.maxTokens),
                userInput = userTurn,
                providerType = providerType,
                metadata = buildJsonObject { put("continuousChatHistory", JsonPrimitive(true)) },
                macroMessages = macroFloors,
            ),
        ).messages
        return WechatPromptKit.withPresetModeTail(out, tailText)
    }

    /**
     * 陌生人临时会话的一轮回复（§17.3 B2 编排统一）：与正式聊天同一条 [runRound] 骨架，
     * 请求组装（普通 = [WechatGreetingOps.buildGreetingPrompt]；预设 =
     * [buildPresetModeGreetingMessages]）与落库（parseGreetingTurn → applyGreetingTurn）收在
     * [NearbyRoundStrategy]。不推进共享时钟、不按窗口记未读（临时会话的已读由 markKnockSeen
     * 管理）；媒体走现有 [startMedia]，[mediaScope] 给定时后台生成不扣忙态。
     */
    suspend fun replyToNearbyChat(
        sessionId: String,
        personId: String,
        /** 这轮的触发语境（新消息文本，或「我发了一个红包」式的动作提醒）。 */
        userTurnText: String,
        mediaScope: CoroutineScope? = null,
        /** 每张配图落地后的回调（与正式聊天 onMediaSettled 等价；调用方回刷页面数据）。 */
        onMediaSettled: suspend () -> Unit = {},
    ): CallRoundResult = runRound(
        sessionId,
        NearbyRoundStrategy(sessionId, personId, userTurnText, mediaScope, onMediaSettled),
    ) { true }

    /**
     * 回复与代发共用的预设模式 [PromptBuildRequest]：合成卡 / persona / 历史楼层（世界书
     * 楼层 + 头部说明 + 「TA 参加的群聊记录」垫在最前）、手机世界书、「历史保持连续」
     * metadata、宏上下文（含本轮输入楼层）。回复剔除待回复消息后发 [historyMessages]；
     * 代发传全量。世界书带法走 [chatWorldBookRoute]（材料 fix 2026-12-27）：活动群的世界书
     * 开关关 = NONE（文字楼层和引擎整本都不带）；TEXT（「去脚本」开）= 剥好脚本的文字一份
     * 垫成「世界设定」楼层，引擎不拿整本书；ENGINE（「去脚本」关）= 整本书（副本）交给
     * 引擎按预设位置注入，不垫楼层。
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
        val cardName = contactCardName(data, chat)
            ?: background.characterName.takeIf { it.isNotBlank() }
            ?: data.chatPromptName(chat).ifBlank { "Assistant" }
        val personaText = WechatPromptKit.chatMembers(chat).mapNotNull { data.groupMember(it) }
            .filter { !it.blocked }
            .joinToString("\n") { c ->
                val line = WechatGreetingOps.contactPromptLine(data, c)
                val stage = WechatGreetingOps.relationshipStageSuffix(data.relationships[c.id])
                if (line != null) {
                    "- " + contactPromptName(c) + background.expand(line) + stage
                } else {
                    buildString {
                        append("- ").append(contactPromptName(c))
                        if (c.gender != WX_GENDER_UNKNOWN) append("，性别：${if (c.gender == WX_GENDER_MALE) "男" else "女"}")
                        val relation = WechatGreetingOps.contactRelationText(data, c)
                        if (relation.isNotBlank()) append("，关系：${background.expand(relation)}")
                        val persona = WechatGreetingOps.contactPersonaText(data, c)
                        if (persona.isNotBlank()) append("，人设：${background.expand(persona)}")
                        append(stage)
                    }
                }
            }
        val floors = WechatPromptKit.presetModeFloors(
            data,
            chat.copy(messages = historyMessages.takeLast(settings.windowHistoryLimit(chat))),
            settings.windowHistoryLimit(chat),
            tier,
            settings.effectiveMediaPromptFullCount,
        )
        // 活动群（拍板 #10）：普通与预设两种模式按同一份 activityGroupContext 裁——
        // 上下文设置不因开破限就少管几样。
        val actCfg = if (chat.type == WX_CHAT_GROUP) {
            data.activities.firstOrNull { it.groupId == chat.id }?.let { settings.activityGroupContext }
        } else null
        // 用户和聊天对象（群聊 = 群成员）在动态 / 朋友圈里真实互动过的事实（2026-12-26）：
        // 预设模式没有可拼的 system，垫一个独立 system 楼层，普通模式同一份文本。
        val interactionBlock = WechatInteractionOps.interactedText(
            data = data,
            peerIds = WechatPromptKit.chatMembers(chat),
            header = if (chat.type == WX_CHAT_GROUP) "群成员和用户互动过" else "用户和 TA 在微信里的互动",
        )
        // 活动群整墙与新互动段并存时，已列进互动段的帖子从整墙剔除（用户拍板：不重复）。
        val interactionFeedIds = if (actCfg?.feed == true) {
            WechatInteractionOps.interactedFeedPostIds(data, WechatPromptKit.chatMembers(chat))
        } else emptySet()
        val actCharacter = actCfg?.character != false
        // 世界书带法统一 resolver（材料 fix 2026-12-27）：活动群的世界书开关关 = 文字楼层和
        // 引擎整本都不带（此前 actWorld=false 走 else 把整本交引擎，与设计相反）。
        // 开 = 「去脚本」开时剥脚本文字一份（关键词扫描并入聊天记录，§8）、关时整本书副本进引擎。
        val worldRoute = chatWorldBookRoute(settings, actCfg?.worldBook)
        val worldText = if (worldRoute == WxWorldBookRoute.TEXT) {
            buildWorldText(sessionId, settings, background, extraScanText = floors.joinToString("\n") { it.content })
        } else ""
        val worldBooks = if (worldRoute == WxWorldBookRoute.ENGINE) worldBooksForEngine(sessionId, settings) else emptyList()
        // 历史头部：剧情 / 世界书 / 背景块（「TA 参加的群聊记录」/「群成员与用户的私聊记录」）
        // 与「历史从这开始」的说明行各占一个 system 楼层，垫在历史前面——system 楼层不计
        // depth，不影响注入落位；「历史保持连续」开着时它们紧跟在注入块之后、贴着历史第一条。
        // 活动群的成员私聊按聊天记录开关裁（默认开）。
        val memberPrivate = if (actCfg?.chats == false) "" else settings.memberPrivateText(data, chat)
        // 【最近剧情】（材料 fix 2026-12-27 拍板）：预设模式此前完全不带正文；与普通模式
        // 同一份 buildStoryContext，同受「携带剧情上下文」总开关、层数 / 过滤、活动群
        // story 开关约束。
        val storyText = if (settings.includeStoryContext && actCfg?.story != false) buildStoryContext(sessionId, settings) else ""
        // 历史为空时「历史从这开始」说明行不插，但正文 / 世界书 / 背景块仍要垫——群背景
        // 取决于别的会话，不依赖本窗口有没有历史（普通模式就是有背景就带）。
        val baseFloors = WechatPromptKit.presetModeHeaderFloors(
            data, chat, settings.peerGroupText(data, chat), memberPrivate,
            worldText = worldText,
            storyText = storyText,
            withHistoryHead = floors.isNotEmpty(),
        )
        // 活动群的动态 / 我节按开关垫进背景楼层（wxp-bg 一族）。
        val actFloors = if (actCfg == null) emptyList() else buildList {
            if (actCfg.feed) {
                val feed = moduleFeedText(data, actCfg, interactionFeedIds)
                if (feed.isNotBlank()) add(ChatMessage(id = "wxp-feed", role = MessageRole.System, name = "", content = "【同城动态】\n\n$feed", createdAtMillis = 0L))
            }
            if (actCfg.me) {
                val me = moduleMeText(data, background)
                if (me.isNotBlank()) add(ChatMessage(id = "wxp-me", role = MessageRole.System, name = "", content = "【我是谁】\n$me", createdAtMillis = 0L))
            }
        }
        val interactionFloors = if (interactionBlock.isBlank()) emptyList() else listOf(
            ChatMessage(
                id = "wxp-interactions",
                role = MessageRole.System,
                name = "",
                content = interactionBlock,
                createdAtMillis = 0L,
            ),
        )
        // 活动/互动楼层垫在「历史从这开始」说明行之前：有共同群聊背景块时插在背景块后，
        // 否则插在 wxp-head 之前（不能落到说明行与第一条历史之间，破坏历史边界）。
        val bgInsertAt = WechatPromptKit.presetBackgroundInsertAt(baseFloors)
        val floorsWithHeader = baseFloors.subList(0, bgInsertAt) + actFloors + interactionFloors +
            baseFloors.subList(bgInsertAt, baseFloors.size) + floors
        return PromptBuildRequest(
            character = WechatPromptKit.presetModeCharacter(cardName, personaText, if (actCharacter) background.characterContext else ""),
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
     * 「去除条目内的脚本」开关开着时（[WechatSettings.worldBookStripScripts]），条目先剥脚本
     * （[WechatPromptKit.stripWorldScripts]）、剥空的丢弃不占预算，再宏展开、再进预算；
     * 关着时脚本原文照发（原行为）。[extraScanText] 是关键词扫描的追加材料（设计 §8，
     * 聊天类请求传最近聊天记录），拼在每个深度的扫描文本后面。
     */
    private suspend fun buildWorldText(
        sessionId: String,
        settings: WechatSettings,
        background: StoryBackground,
        extraScanText: String = "",
    ): String {
        if (settings.worldBookIds.isEmpty()) return ""
        val strip = settings.worldBookStripScripts
        val chunks = worldBookView(sessionId, settings, extraScanText).values.flatMap { active ->
            active.mapNotNull { entry ->
                val raw = entry.content.trim()
                val text = if (strip) WechatPromptKit.stripWorldScripts(raw) else raw
                if (text.isBlank()) null else background.expand(text)
            }
        }
        return WechatPromptKit.fitCharBudget(chunks, settings.worldBookCharLimit).joinToString("\n\n")
    }

    /**
     * 当前请求视野内的世界书条目（V3 §3.1 / §3.2）：全量注入 = 全部非空条目；关键词模式 =
     * 与聊天请求 [buildWorldText] 同一套判定（[WechatPromptKit.keyedWorldEntries]、同一份正文
     * 楼层、同一个 `worldInfoSettings.scanDepth`），微信侧手动勾选/排除条目一并计入。
     * 世界书扫描与指纹比对都读这一份，保证「看到的」与「聊天注入的」一致。
     * [extraScanText]：关键词扫描的追加材料（聊天类请求传最近聊天记录，设计 §8），
     * 不传时只扫正文（「世界书设置」页的统计口径）。
     */
    suspend fun worldBookView(
        sessionId: String,
        data: WechatData,
        extraScanText: String = "",
    ): Map<String, List<WorldBookEntry>> =
        worldBookView(sessionId, settingsStore.load().forSession(data), extraScanText)

    private suspend fun worldBookView(
        sessionId: String,
        settings: WechatSettings,
        extraScanText: String = "",
    ): Map<String, List<WorldBookEntry>> {
        if (settings.worldBookIds.isEmpty()) return emptyMap()
        val keyed = !settings.worldBookAlwaysInject
        // 关键词模式的扫描材料：正文楼层全文（逐条留好，各条目的扫描深度从末尾往前取）。
        val storyMessages = if (keyed) readStoryMessages(sessionId) else emptyList()
        val scanDepth = if (keyed) {
            runCatching { dataStore.readWorldInfoSettings().scanDepth }.getOrDefault(12)
        } else 0
        val baseScanTextOf = WechatPromptKit.depthScanText(storyMessages, scanDepth)
        // 追加扫描材料（聊天记录）拼在每个深度的扫描文本后面（§8）。
        val scanTextOf: (WorldBookEntry) -> String =
            if (extraScanText.isBlank()) baseScanTextOf else { entry -> baseScanTextOf(entry) + "\n" + extraScanText }
        // 转正的附近的人（第 2 类世界书角色 / 1、3 类档案）要强制注入的条目 id（WechatModuleHooks）。
        val hookPhone = readPhone(sessionId)
        val views = LinkedHashMap<String, List<WorldBookEntry>>()
        for (id in settings.worldBookIds) {
            val book = runCatching { dataStore.readWorldBook(id) }.getOrNull() ?: continue
            val excluded = settings.worldBookExcludedEntries[id]?.toSet().orEmpty()
            val extra = settings.worldBookExtraEntries[id]?.toSet().orEmpty() +
                WechatModuleHooks.forcedWorldEntries(sessionId, id, hookPhone)
            views[id] = if (keyed) {
                WechatPromptKit.keyedWorldEntries(book.entries, excluded, extra, entrySearchText = scanTextOf)
            } else {
                WechatPromptKit.activeWorldEntries(book.entries, excluded, extra)
            }
        }
        return views
    }

    /**
     * 「去除条目内的脚本」开关关着时给预设引擎的世界书副本（设计 §5.3）：[worldBookView]
     * 选出条目，按 insertionOrder（view 已排好）按原文长度先过一遍字数预算（超限的条目算
     * 未选中），再返回每本书的副本——选中的条目改成常驻（`constant = true`、`keys = emptyList()`、
     * `enabled = true`），未选中的置 `enabled = false`（条目不删除，引擎的 `getwi` 目录要整本书）。
     * 改常驻的原因：引擎会拿本轮聊天内容再扫一遍关键词，模块任务的聊天内容只有一句触发语，
     * 不改常驻的话这里选好的关键词条目会被引擎再筛掉一次。
     */
    private suspend fun worldBooksForEngine(sessionId: String, settings: WechatSettings): List<WorldBook> {
        if (settings.worldBookIds.isEmpty()) return emptyList()
        val views = worldBookView(sessionId, settings)
        return settings.worldBookIds.mapNotNull { id ->
            val book = runCatching { dataStore.readWorldBook(id) }.getOrNull() ?: return@mapNotNull null
            WechatPromptKit.worldBookForEngine(book, views[id].orEmpty(), settings.worldBookCharLimit)
        }
    }

    /**
     * Shared context for the WeChat feature modules (地图 / 附近的人 / 同城动态): the very same
     * card, world-book and story-floor blocks chat requests get — session settings applied
     * ([forSession]), entries selected and budgeted like chat ([buildWorldText]), macros expanded
     * ([StoryBackground.expand]) and the conversation's story filter honored ([buildStoryContext]).
     * Modules append their own task rules around this instead of collecting their own, truncated
     * copies of the world book / story.
     */
    suspend fun sharedContext(sessionId: String, data: WechatData): WxSharedContext {
        val settings = settingsStore.load().forSession(data)
        val background = storyBackground(sessionId, data.userInfo.nickname)
        val worldText = buildWorldText(sessionId, settings, background)
        val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
        return WxSharedContext(
            characterContext = background.characterContext,
            worldText = worldText,
            storyContext = story,
            userName = data.userInfo.nickname.ifBlank { "User" },
            characterName = background.characterName,
        )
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
        config: ProviderConfig,
        systemPrompt: String,
        userTurn: String,
        settings: WechatSettings,
        sessionId: String? = null,
        keepPartialText: Boolean = true,
    ): Generated =
        runGeneration(config, listOf(
            PromptMessage(role = MessageRole.System, content = systemPrompt),
            PromptMessage(role = MessageRole.User, content = userTurn),
        ), settings, sessionId = sessionId, keepPartialText = keepPartialText)

    /**
     * 消息列表版：预设模式的多段消息从这里走；[overridePreset] 给定时采样参数取自它。
     * [sessionId] 是本次生成所属的聊天会话 id：插件路由（llm.generate）时原样带给插件
     * 作为 call.sessionId（独立调用也带聊天会话，不是调用方的 upstream 会话）。
     * [keepPartialText] 为 true 时模型流在 Completed 之后又报 Failed 仍保留已产出的文本
     * （聊天回复合理：被截断的半句话仍可读）；给 false 则严格按失败处理——钱包这类
     * 「文本会被当完整结果落库」的场景必须传 false，半截 JSON 不能写进数据。
     */
    private suspend fun runGeneration(
        config: ProviderConfig,
        messages: List<PromptMessage>,
        settings: WechatSettings,
        overridePreset: GenerationPreset? = null,
        sessionId: String? = null,
        keepPartialText: Boolean = true,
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
                PluginAwareLlmBridge.dispatch(pluginHub, config, request, sessionId ?: upstream?.sessionId,
                    PluginAwareLlmBridge.route(pluginHub, config, actor), upstream)
                    ?: providerRegistry.require(config.providerType).streamGenerate(config, request)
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
        // A failure that still produced text (e.g. a cut-off stream) keeps the text — unless the
        // caller需要严格结果（钱包），此时半截文本不能当作完整结果。
        val produced = text
        return when {
            produced != null && produced.isNotBlank() && (keepPartialText || chunkFailure == null) ->
                Generated.Text(produced)
            chunkFailure != null -> Generated.Failed(chunkFailure)
            else -> Generated.Empty
        }
    }

    /**
     * 扩展模块（地图 / 附近的人 / 打招呼 / 同城动态）的统一 AI 出口（设计纪要 §18.5）：
     * 解析 provider 配置 + 一次非预设生成（stream=false）。模块侧一律走这里，不自己碰
     * 请求路径；提示词与回复解析都留在各模块自己的文件里（可 JVM 单测）。
     */
    suspend fun runModuleGeneration(systemPrompt: String, userTurn: String): WxModuleGeneration {
        if (!enabled()) return WxModuleGeneration(false, error = disabledError)
        val settings = settingsStore.load()
        val config = resolveProviderConfig(settings)
            ?: return WxModuleGeneration(false, error = UiStrings.get(S.wx_error_no_provider))
        return when (val generated = runGeneration(config, systemPrompt, userTurn, settings)) {
            is Generated.Text -> WxModuleGeneration(true, text = generated.value)
            Generated.Empty -> WxModuleGeneration(false, error = UiStrings.get(S.wx_error_empty_reply))
            is Generated.Failed -> WxModuleGeneration(false, error = generated.message)
        }
    }

    // ----------------------------------------------------------------------
    // 模块任务统一出口（V2 §2.2：跟随强力破限 + 预设路径 + 回退提示）
    // ----------------------------------------------------------------------

    /**
     * 模块任务的统一 AI 出口（V2）：按 [WechatSettings.presetMode] 分两条路径——
     *  - **普通路径**：与旧 [runModuleGeneration] 同构（system = 三段拼接，user = userTurn），
     *    唯一差别是设置改读 [forSession]（会话级世界书勾选生效）；开关关着且产出为空时
     *    报错文案带「可开启强力破限模式后重试」。
     *  - **预设路径**：复用聊天预设路径的构造骨架（合成任务卡 / persona / 正文楼层 +
     *    微信聊天记录垫前 / 手机世界书 / 连续历史 metadata），尾注是模块任务声明；产出为空
     *    或 [WxModuleTask.validate] 判无效时**回退普通路径重试一次并给一条轻提示**（不静默）。
     */
    suspend fun runModuleTask(sessionId: String, data: WechatData, task: WxModuleTask): WxModuleGeneration {
        if (!enabled()) return WxModuleGeneration(false, error = disabledError)
        val settings = settingsStore.load().forSession(data)
        // 插件路由下的会话级模型校验（与聊天回复同口径，绑定失效 / 会话不匹配 → 拒绝）。
        val config = modelSession(sessionId, settings)?.config
            ?: return WxModuleGeneration(false, error = UiStrings.get(S.wx_error_no_provider))
        if (!settings.presetMode) return runModuleTaskNormal(sessionId, config, settings, task)
        val engine = promptEngine ?: return WxModuleGeneration(false, error = UiStrings.get(S.wx_error_preset_mode_unreadable))
        val preset = WechatPromptKit.parseImportedPreset(settings.presetModePresetName, settings.presetModePresetJson, config.providerType)
            ?: return WxModuleGeneration(false, error = UiStrings.get(S.wx_error_preset_mode_unreadable))
        // 引擎的模板求值禁止主线程（同聊天回复分支）。
        val messages = withContext(Dispatchers.Default) {
            buildPresetModeModuleMessages(sessionId, settings, data, data.nowMillis, config.providerType, preset, engine, task)
        }
        val generated = runGeneration(config, messages, settings, presetModeGenPreset(config, preset, settings), sessionId = sessionId)
        val text = (generated as? Generated.Text)?.value
        val valid = text != null && text.isNotBlank() && (task.validate?.invoke(text) ?: true)
        if (valid) return WxModuleGeneration(true, text = text!!)
        // 回退（必须提示，不静默）：轻提示照 reportError / notice 条走。
        reportModuleFallbackNotice()
        return runModuleTaskNormal(sessionId, config, settings, task)
    }

    /** 模块任务的普通路径：产出为空且开关关着 → 报错文案带「可开启强力破限模式后重试」。 */
    private suspend fun runModuleTaskNormal(sessionId: String, config: ProviderConfig, settings: WechatSettings, task: WxModuleTask): WxModuleGeneration {
        // 三段拼一个 system（设计 §6.3）：【任务】从最前挪到末尾、开头换成一句定位。
        return when (val generated = runGeneration(config, task.prompt.joined(), task.userTurn, settings, sessionId = sessionId)) {
            is Generated.Text -> WxModuleGeneration(true, text = generated.value)
            Generated.Empty -> WxModuleGeneration(
                false,
                error = UiStrings.get(S.wx_error_empty_reply) + UiStrings.get(S.wx_module_empty_hint),
            )
            is Generated.Failed -> WxModuleGeneration(false, error = generated.message)
        }
    }

    /** 回退轻提示（调用方注入）：模块侧宿主把 [WxModuleCommsNotice] 接到 snackbar 通道。 */
    private fun reportModuleFallbackNotice() {
        fallbackNotice?.invoke(UiStrings.get(S.wx_module_fallback_notice))
    }

    /** 模块回退轻提示的出口（WechatViewModel 注入；null = 没人接，静默但不影响回退本身）。 */
    internal var fallbackNotice: ((String) -> Unit)? = null

    /**
     * 位置回写钩子（M1 2026-12-25）：微信回复落盘成功后算出位置变更集就调。
     * ViewModel 赋值（合并去抖 Job）；null = 不回写（单测 / 未接线）。
     */
    internal var locationWriteBack: (suspend (sessionId: String, changes: List<WechatLocationOps.FloorLocationChange>) -> Unit)? = null

    /**
     * 新地点提醒钩子（2026-12-29）：微信回复落盘成功且本次追加了待规划生地名就调
     * （`<location>` 块 + `[定位]` 行两路合并去重）。ViewModel 赋值 → 「规划新地点」横幅
     * （与正文 / 分支同款）；null = 不提醒（单测 / 未接线）。
     */
    internal var newPlacesNotice: ((names: List<String>) -> Unit)? = null

    /**
     * 时钟回写钩子（M2 2026-12-25）：微信时钟往前推之后调（M2 只跟前进）。
     * ViewModel 赋值（合并去抖 Job）；null = 不回写。
     */
    internal var clockWriteBack: (suspend (sessionId: String, millis: Long) -> Unit)? = null

    /**
     * 模块预设路径的消息列表（Exposed for tests），三段式落位（设计 §6.4）：
     * 第 0 条 system = head（[WechatPromptKit.withPresetModeHead]）→ 预设自己的条目
     * （开场 / persona / 世界信息位；开关关时引擎在这附近注入世界书条目）→ 「参考材料」
     * 一个楼层（材料按会话采集，开关开时含剥好脚本的世界书文字）→ user 触发语 →
     * 预设历史后的条目 → 末条 system = 【任务要求】+ task + 压制声明
     * （[wxModuleTaskTail]，沿 [WechatPromptKit.withPresetModeTail] 的落位：预设带
     * assistant 预填时插在预填之前）。合成卡 description 只放一句任务定位，不再放整块
     * 提示词。代发同款：摘掉预设的 assistant 预填——那是对方台词的开场，垫在后台任务
     * 前面只会把人带偏。
     */
    suspend fun buildPresetModeModuleMessages(
        sessionId: String,
        settings: WechatSettings,
        data: WechatData,
        nowMillis: Long,
        providerType: String,
        preset: GenerationPreset,
        engine: PromptEngine,
        task: WxModuleTask,
    ): List<PromptMessage> {
        val userInput = task.userTurn
        val macroFloors = listOf(
            ChatMessage(
                id = "wxm-input",
                role = MessageRole.User,
                name = data.userInfo.nickname.ifBlank { "User" },
                content = userInput,
                createdAtMillis = nowMillis,
            ),
        )
        // 材料楼层：一个 system 楼层装整段（materials 段已带【参考材料】行）。
        val materialFloors = if (task.prompt.materials.isBlank()) emptyList() else listOf(
            ChatMessage(
                id = "wxm-materials",
                role = MessageRole.System,
                name = "",
                content = task.prompt.materials,
                createdAtMillis = 0L,
            ),
        )
        // 世界书带法统一 resolver（材料 fix 2026-12-27）：材料表不含世界书（VERDICT /
        // BOOK_SCAN / STORY_BRANCH_SUMMARY）或模块上下文页开关关的 kind，整本书不再进引擎。
        val worldBooks = if (moduleWorldBookRoute(task.kind, settings, moduleContextSettings(task.kind, settings)) ==
            WxWorldBookRoute.ENGINE
        ) {
            worldBooksForEngine(sessionId, settings)
        } else emptyList()
        val out = engine.build(
            PromptBuildRequest(
                character = WechatPromptKit.presetModeCharacter(
                    "微信后台任务",
                    wxModuleTaskPositioning(task.kind),
                    scenario = "",
                ),
                persona = WechatPromptKit.presetModePersona(data.userInfo.nickname, description = ""),
                messages = materialFloors + macroFloors,
                worldBooks = worldBooks,
                preset = preset.copy(id = "wechat-preset-mode", providerType = providerType, maxTokens = settings.maxTokens),
                userInput = userInput,
                providerType = providerType,
                metadata = buildJsonObject { put("continuousChatHistory", JsonPrimitive(true)) },
                macroMessages = macroFloors,
            ),
        ).messages
        return WechatPromptKit.withPresetModeHead(
            WechatPromptKit.withPresetModeTail(
                out,
                // 开场类不是 JSON 输出（2026-12-25 拍板 #4），收口句按 kind 选变体。
                wxModuleTaskTail(
                    task.prompt.task,
                    jsonOnly = task.kind != WxModuleTaskKinds.ACTIVITY_GROUP_OPENING &&
                        task.kind != WxModuleTaskKinds.ACTIVITY_ENCOUNTER,
                ),
            ),
            task.prompt.head,
        )
    }

    // ----------------------------------------------------------------------
    // 模块材料采集（V2 §2.4 / §2.5）
    // ----------------------------------------------------------------------

    /**
     * 按 [kinds]（[moduleTaskMaterials] 的产出）采集模块材料；总开关是
     * [WxModuleContextSettings]（按 [kind] 取 [moduleContextSettings]：地图类读 mapContext、
     * 附近人类读 nearbyContext），两边取交集——配置关掉的材料即使调用要也不采。
     * 全部与聊天请求同源（会话设置 [forSession]、宏展开、世界书预算）。
     * [prioritizePeerIds]：这些「对话对方 id」（联系人 id / 附近人 id，同一 id 空间）对应的
     * 会话在聊天记录材料里排前面——心情刷新要保证刷新名单里每个人的聊天都进请求。
     */
    suspend fun collectModuleContext(
        sessionId: String,
        data: WechatData,
        kinds: Set<String>,
        kind: String = "",
        prioritizePeerIds: Set<String> = emptySet(),
    ): WxModuleContext {
        val settings = settingsStore.load().forSession(data)
        // 世界书扫描不走任何上下文开关（2026-12-25 定稿写死）：条目列表来自世界书设置渠道
        // 的视野，这里的角色卡 / 正文 / 我恒注——它是任务的输入而不是可选背景。
        val cfg = if (kind == WxModuleTaskKinds.BOOK_SCAN) WxModuleContextSettings() else moduleContextSettings(kind, settings)
        val background = storyBackground(sessionId, data.userInfo.nickname)
        fun want(key: String) = key in kinds
        // 世界书带法统一 resolver（材料 fix 2026-12-27）：普通路径没有引擎，「去脚本」关时
        // 也原文照发（buildWorldText 内部已按开关决定剥不剥）；预设路径 ENGINE 不进 materials
        // （由 buildPresetModeModuleMessages 交引擎），避免双注。已接受残留：预设解析失败
        // 回退普通路径（runModuleTask）时 materials 是按预设口径采的，ENGINE 下没有世界书
        // 文字——异常回退路径已有轻提示，这里不补采。
        val worldRoute = moduleWorldBookRoute(kind, settings, cfg)
        // 正文闸门：全局「携带正文上下文」关时不进；唯独世界书扫描例外——它的正文是任务输入
        // （转档要贴剧情、relationToMe 与排除用户条目都靠它），恒注承诺不被这个开关牵连。
        val storyAllowed = settings.includeStoryContext || kind == WxModuleTaskKinds.BOOK_SCAN
        return WxModuleContext(
            character = if (want(WxModuleMaterials.CHARACTER) && cfg.character) background.characterContext else "",
            worldBook = if (want(WxModuleMaterials.WORLD_BOOK) &&
                (worldRoute == WxWorldBookRoute.TEXT || (!settings.presetMode && worldRoute == WxWorldBookRoute.ENGINE))
            ) {
                buildWorldText(sessionId, settings, background)
            } else "",
            story = if (want(WxModuleMaterials.STORY) && cfg.story && storyAllowed) {
                // 正文层数统一跟剧情上下文设置走（storyContextFloors）；不再有独立的模块层数。
                WechatPromptKit.storyLines(
                    readStoryMessages(sessionId), settings.storyContextFloors, settings.storyContextFilter,
                    WechatPromptKit.parseStoryFilterTags(settings.storyContextFilterTags),
                ).joinToString("\n")
            } else "",
            chats = if (want(WxModuleMaterials.CHATS) && cfg.chats) {
                moduleChatsText(data, settings, cfg, prioritizePeerIds)
            } else {
                ""
            },
            contacts = if (want(WxModuleMaterials.CONTACTS) && cfg.contacts) moduleContactsText(data, background, cfg.injectChars) else "",
            nearby = if (want(WxModuleMaterials.NEARBY) && cfg.nearby) moduleNearbyText(data, cfg.injectChars) else "",
            feed = if (want(WxModuleMaterials.FEED) && cfg.feed) moduleFeedText(data, cfg) else "",
            me = if (want(WxModuleMaterials.ME) && cfg.me) moduleMeText(data, background) else "",
        )
    }

    /**
     * 【我的身份】材料（地图 / 附近的人生成用）：优先取正文跟随过的 persona（personaSourceId
     * 指向资料库里的当前版本），没有则回落微信「我」的昵称 + 描述。占位的「默认用户人设。」视为
     * 没有身份，只留昵称——地图初始化 prompt 会明确要求 AI 按正文 / 世界书推断我的住处与常在地点。
     */
    private suspend fun moduleMeText(data: WechatData, background: StoryBackground): String {
        val persona = data.personaSourceId?.takeIf { it.isNotBlank() }?.let { id ->
            runCatching { dataStore.listPersonas().firstOrNull { it.id == id } }.getOrNull()
        }
        val name = (persona?.name?.takeIf { it.isNotBlank() } ?: data.userInfo.nickname).trim()
        val rawDesc = (persona?.description?.takeIf { it.isNotBlank() } ?: data.userInfo.description).trim()
        val desc = rawDesc.takeUnless { it == PersonaRepository.DEFAULT_DESCRIPTION }.orEmpty()
        return buildString {
            if (name.isNotBlank()) append(name)
            if (desc.isNotBlank()) {
                append("：").append(background.expand(desc).take(200))
            } else if (name.isNotBlank()) {
                append("（没有身份描述，按正文与世界观推断）")
            }
        }
    }

    /**
     * 微信聊天记录（节选）：每个会话取最近 [WxModuleContextSettings.chatLimit] 条、只取
     * [WxModuleContextSettings.chatDays] 天内（微信时间；-1 = 不限），最多 12 个会话。
     * [prioritizePeerIds] 非空时（心情刷新传刷新名单的对话对方 id），这些人的会话排最前，
     * 且名额上限放宽到「优先数与 12 的较大者」——刷新名单常超过 12 人，硬顶 12 会把
     * 置顶承诺架空；其余调用没有优先集，仍是 12。
     */
    private fun moduleChatsText(
        data: WechatData,
        settings: WechatSettings,
        cfg: WxModuleContextSettings,
        prioritizePeerIds: Set<String> = emptySet(),
    ): String {
        // 陌生人的临时会话不进别的模块的上下文（与统一前一致）；转正后的会话在 mainChats 里
        // （contactId = 联系人 id，转正不改人 id 空间），所以已转正的刷新对象能被覆盖到。
        if (data.mainChats.isEmpty()) return ""
        val floor = if (cfg.chatDays < 0 || !wxTimeKnown(data.nowMillis)) Long.MIN_VALUE
            else data.nowMillis - cfg.chatDays * 24L * 60 * 60 * 1000
        val cap = maxOf(12, prioritizePeerIds.size)
        val blocks = data.mainChats.mapNotNull { chat ->
            val recent = chat.messages.filter { it.createdAtMillis >= floor }.takeLast(cfg.chatLimit.coerceAtLeast(1))
            if (recent.isEmpty()) return@mapNotNull null
            val name = data.chatDisplayName(chat)
            val body = WechatPromptKit.formatHistory(
                data,
                chat.copy(messages = recent),
                recent.size,
                mediaTier = settings.slotTier(WechatPromptSlot.SINGLE),
                // 2026-12-26：模块任务也吃「微信上下文 → 图片/视频提示词」的开关与条数，
                // 不再固定按 HISTORY_FULL_MEDIA_COUNT=3 带全文。
                mediaFullCount = settings.effectiveMediaPromptFullCount,
            )
            (chat.contactId in prioritizePeerIds) to "与「$name」的聊天记录：\n$body"
        }
        // 优先的排前面，同优先级保持原顺序（stable sort）。
        return blocks.sortedByDescending { it.first }.map { it.second }.take(cap).joinToString("\n\n")
    }

    /**
     * 联系人档案（统一档案**瘦身行** + 住处段，2026-12-24 复核）。行走 [WechatGreetingOps.contactPromptLine]
     * 的 slim 模式——地图只要「谁、身份、关系、来意、作息、住哪」，外貌 / 说话方式 / 性格 /
     * 秘密是正文塑造字段。住处来自地图的 contactDefaults（家 / 工作 / 常去）：地图全量重生成
     * 要靠它重排保底作息——剧情里搬家了 AI 会跟着改，但得先知道现在住哪（统一档案后联系人段
     * 是转正者位置线索的唯一来源）。[maxChars] 截行总长（0 = 不截；
     * [WxModuleContextSettings.injectChars]，与附近段共用）。
     */
    private fun moduleContactsText(data: WechatData, background: StoryBackground, maxChars: Int): String =
        data.contacts.take(20).joinToString("\n") { c ->
            buildString {
                append("- ").append(contactPromptName(c))
                val line = WechatGreetingOps.contactPromptLine(data, c, slim = true)
                if (line != null) {
                    append(background.expand(line).let { if (maxChars > 0) it.take(maxChars) else it })
                } else {
                    val relation = WechatGreetingOps.contactRelationText(data, c)
                    if (relation.isNotBlank()) append("，关系：").append(background.expand(relation).take(80))
                    val persona = WechatGreetingOps.contactPersonaText(data, c)
                    if (persona.isNotBlank()) append("，人设：").append(background.expand(persona).take(maxChars.takeIf { it > 0 } ?: 160))
                }
                // 住处（2026-12-28 单源）：有附近档案的人读档案 routine；否则读 contactDefaults
                // （转正 / 心情刷新会把 routine 镜像过去，这里只是给老档兜底）。
                val linkedRoutine = WechatGreetingOps.linkedNearbyPerson(data, c)?.routine
                val places = if (linkedRoutine != null) {
                    buildList {
                        linkedRoutine.home.takeIf { it.isNotBlank() }?.let { add("家：$it") }
                        linkedRoutine.work.takeIf { it.isNotBlank() }?.let { add("工作：$it") }
                        linkedRoutine.hangouts.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }
                            ?.let { add("常去：${it.joinToString("、")}") }
                    }
                } else {
                    data.map?.contactDefaults?.get(c.id)?.let { defaults ->
                        buildList {
                            defaults.home?.takeIf { it.isNotBlank() }?.let { add("家：$it") }
                            defaults.work?.takeIf { it.isNotBlank() }?.let { add("工作：$it") }
                            defaults.hangouts.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }
                                ?.let { add("常去：${it.joinToString("、")}") }
                        }
                    }.orEmpty()
                }
                if (places.isNotEmpty()) append("，").append(places.joinToString("；"))
            }
        }

    /**
     * 已互动的附近的人档案（名字｜身份｜常在地点；§10.2 行格式）。已转正的不进这段——
     * 他们的档案（含住处）走联系人段（moduleContactsText），避免同一人注入两遍。
     */
    private fun moduleNearbyText(data: WechatData, maxChars: Int): String {
        val people = data.nearbyPeople.filter { it.interacted && it.promotedContactId == null }
        if (people.isEmpty()) return ""
        return people.joinToString("\n") { p ->
            buildString {
                append("- ").append(p.name)
                if (p.gender.isNotBlank()) append("，").append(p.gender)
                p.profile.identity.takeIf { it.isNotBlank() }?.let { append("｜身份：").append(it) }
                p.placeName.takeIf { it.isNotBlank() }?.let { append("｜常在地点：").append(it) }
                p.profile.hidden.intent.takeIf { it.isNotBlank() && it != WX_INTENT_CHAT }?.let { append("｜来意：").append(it) }
                p.mood?.mood?.takeIf { it.isNotBlank() }?.let { append("｜心情：").append(it) }
                p.statusText.takeIf { it.isNotBlank() }?.let { append("｜").append(it.take(60)) }
            }.let { if (maxChars > 0) it.take(maxChars) else it }
        }
    }

    /** 同城动态（最近 [WxModuleContextSettings.feedLimit] 条；活动群可剔除互动段已列的帖）。 */
    private fun moduleFeedText(
        data: WechatData,
        cfg: WxModuleContextSettings,
        excludePostIds: Set<String> = emptySet(),
    ): String = wechatAmbientFeedText(data, cfg, excludePostIds)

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
        // <location> 块是给 app 读的（2026-12-24）：先从回复里剥掉再解析消息行，
        // 原文另交 applyChatReplyLocations 落位置与词典（同一落盘事务）。
        // `[好友申请]` / `[印象]` 等结构化标记行同样不是气泡（2026-12-25，转正后的模型会带进来）。
        val unwrapped = WechatReplyParser.unwrapJsonShell(reply)
        val bodyText = WechatGreetingOps.stripStructuralMarkerLines(
            WechatMoodOps.stripMoodBlocks(WechatLocationOps.stripLocationBlocks(unwrapped)),
        )
        // 即时心情回报（2026-12-27）：从拆壳后的原文解析（JSON 壳里的 \n 是字面量，
        // 直接按真实换行切行会解析失败），下面与位置同一落盘事务写回。
        val moods = WechatMoodOps.parseMoodEntries(unwrapped)
        val parsedLines = WechatReplyParser.parseLines(bodyText)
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
        var changes: List<WechatLocationOps.FloorLocationChange> = emptyList()
        var addedPlaces: List<String> = emptyList()
        val written = runCatching {
            store.update(sessionId) { current ->
                val updated = if (current.chat(chatId) == null) current else current.copy(
                    chats = current.chats.map {
                        if (it.id != chatId) it else it.copy(
                            messages = it.messages + fresh,
                            unread = if (markUnread) it.unread + visibleNew else 0,
                        )
                    },
                )
                // 回复里的 [定位] 行与 <location> 块都更新位置（设计纪要 §2；同一落盘事务）。
                val chatLoc = WechatLocationOps.applyChatReplyLocationsTracked(
                    WechatReplyAssembler.applyActions(updated, chatId, actions),
                    reply,
                )
                val replyLoc = WechatLocationOps.applyReplyLocationsTracked(chatLoc.data, chatId, lines)
                addedPlaces = (chatLoc.addedPlaces + replyLoc.addedPlaces).filter { it.isNotBlank() }.distinct()
                // 即时心情（2026-12-27）：<moods> 块写回对端 / 群成员，与位置同一事务。
                val withMood = WechatMoodOps.apply(replyLoc.data, chatId, moods)
                // M1（2026-12-25）：落地前 / 落地后的位置差异（正式联系人 + 「我」；陌生人 / blocked 跳过）。
                changes = WechatLocationOps.floorLocationChanges(current, withMood)
                withMood
            }
        }.getOrNull() ?: return emptyList()
        if (written.chat(chatId) == null) return emptyList()
        if (changes.isNotEmpty()) locationWriteBack?.invoke(sessionId, changes)
        if (addedPlaces.isNotEmpty()) newPlacesNotice?.invoke(addedPlaces)
        // 文字先落地（气泡逐条揭示照常播），图在后台一张张填进来：生图不再扣住整轮回复。
        val media = fresh.filter { it.type == WX_MSG_IMAGE || it.type == WX_MSG_VIDEO }
        if (media.isNotEmpty()) {
            if (mediaScope != null) mediaScope.launch { startMedia(sessionId, chatId, media, onMediaSettled) }
            else startMedia(sessionId, chatId, media, onMediaSettled)
        }
        return fresh
    }

    /** Generate the pictures / videos among freshly added messages (status pending → done). */
    /** 给刚落地的图片 / 视频消息触发生成（正式聊天与陌生人临时会话共用）。 */
    suspend fun startMedia(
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
        // 插件路由下的会话级模型校验（绑定失效 / 会话不匹配 / 权限不齐 → 拒绝本轮请求）。
        val config = modelSession(sessionId, settings)?.config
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
            when (val generated = runGeneration(config, messages, settings, presetModeGenPreset(config, preset, settings), sessionId = sessionId)) {
                is Generated.Text -> generated.value
                Generated.Empty -> return ComposeResult.fail(UiStrings.get(S.wx_error_empty_reply))
                is Generated.Failed -> return ComposeResult.fail(UiStrings.get(S.wx_error_generation_failed))
            }
        } else {
            val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
            val background = storyBackground(sessionId, data.userInfo.nickname)
            val worldText = buildWorldText(sessionId, settings, background)
            val historyText = WechatPromptKit.formatHistory(data, chat, settings.windowHistoryLimit(chat), mediaFullCount = settings.effectiveMediaPromptFullCount)
            val interactionBlock = WechatInteractionOps.interactedText(
                data = data,
                peerIds = WechatPromptKit.chatMembers(chat),
                header = if (chat.type == WX_CHAT_GROUP) "群成员和用户互动过" else "用户和 TA 在微信里的互动",
            )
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
                interactionBlock = interactionBlock,
                expandNames = background::expand,
            )
            when (val generated = runGeneration(config, systemPrompt, UiStrings.get(S.wx_compose_user_turn) + "\n" + text, settings, sessionId = sessionId)) {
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
            store.update(sessionId) { current ->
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
        // 插件路由下的会话级模型校验（绑定失效 / 会话不匹配 / 权限不齐 → 拒绝本轮请求）。
        val config = modelSession(sessionId, settings)?.config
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
        val reply = when (val generated = runGeneration(config, systemPrompt, UiStrings.get(S.wx_wallet_user_turn), settings, sessionId = sessionId, keepPartialText = false)) {
            is Generated.Text -> generated.value
            Generated.Empty -> return WalletResult.fail(UiStrings.get(S.wx_error_empty_reply))
            is Generated.Failed -> return WalletResult.fail(UiStrings.get(S.wx_error_generation_failed))
        }
        val parsed = WechatWalletOps.parse(reply)
            ?: return WalletResult.fail(UiStrings.get(S.wx_wallet_error_parse))
        // 关闭总开关的上升沿之间结果可能已回来：落盘前再查一次，关了就丢（数据冻结）。
        if (!enabled()) return WalletResult.fail(disabledError)
        val stored = runCatching {
            store.update(sessionId) { current ->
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
            store.update(sessionId) { current ->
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
                // 正文位置标签 <location>角色=地点</location>：同一落盘事务里更新位置与地点词典
                // （设计纪要 §2；烂格式丢弃不污染词典）。带账版本额外回传本次新增的生地名与
                // 没认出的角色名，供页面上「待规划 / 未识别」提示（2026-12-28）。
                val located = WechatLocationOps.applyStoryLocationsTracked(merged.data, messages)
                merged = merged.copy(
                    data = located.data,
                    locationAddedPlaces = located.addedPlaces,
                    locationUnresolved = located.unresolvedNames,
                )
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

    /**
     * 剧情分支窗口的楼层变化 → 本会话手机的地图位置（2026-12-28）。分支是剧情另一条时间线：
     * 这里**只**落楼层里的 `<location>` 声明（档案 / 联系人 / 「我」/ 地名词典），不导入
     * `<wechat>` 块、不推进时钟、不产生微信消息。2026-12-28 二期改走白名单版
     * [WechatLocationOps.applyBranchLocationsTracked]：只认主角 / 群成员 + 我（调用方按分支
     * 元数据推导名单），名单外的人不落、不提示。返回落地结果（含新增生地名 / 没认出的角色名）；
     * 总开关关着或存档读不出时返回 null。
     */
    internal suspend fun applyBranchStoryLocations(
        sessionId: String,
        messages: List<ChatMessage>,
        allowedContactIds: Set<String>,
        allowedNearbyIds: Set<String>,
    ): WechatLocationOps.StoryLocationResult? {
        if (!enabled()) return null
        var result: WechatLocationOps.StoryLocationResult? = null
        val ok = runCatching {
            store.update(sessionId) { current ->
                val applied = WechatLocationOps.applyBranchLocationsTracked(
                    current, messages, allowedContactIds, allowedNearbyIds,
                )
                result = applied
                applied.data
            }
        }.isSuccess
        return if (ok) result else null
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
        val config = modelSession(sessionId, settings)?.config ?: return TimeInference(reason = "no_provider")
        val messages = readStoryMessages(sessionId)
        val target = WechatReplyAssembler.timeTargetFloor(messages) ?: return TimeInference(reason = "no_floor")

        // 锚点 = 目标层之前（不含）最近一个带时间标签的 AI 楼层：目标层自己那枚不算——
        // 它可能是用户手动设错的旧值，正是这次要修的对象。
        val index = messages.indexOfFirst { it.id == target.id }
        val anchor = messages.take(maxOf(index, 0)).reversed()
            .firstOrNull { it.role == MessageRole.Character }
            ?.let { WechatReplyParser.extractCurrentTime(it.content) }
            ?: WX_TIME_UNSYNCED
        // 目标楼层自己的块内最晚时间也是证据边界：一段正文结束时不会早于它写的消息。
        val blockLatest = WechatReplyParser.latestBlockTime(target.content) ?: WX_TIME_UNSYNCED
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
                anchor = if (wxTimeKnown(floor)) WechatTimeFormat.stamp(floor) else null,
                clock = if (wxTimeKnown(clock)) WechatTimeFormat.stamp(clock) else null,
            )).append("\n\n")
            if (material.isNotBlank()) append(material) else append("（正文还没有可读的楼层）")
        }
        return when (val generated = runGeneration(config, system, userTurn, settings, sessionId = sessionId)) {
            is Generated.Failed -> TimeInference(reason = "request_failed", detail = generated.message)
            is Generated.Empty -> TimeInference(reason = "empty")
            is Generated.Text -> {
                val parsed = WechatReplyParser.extractCurrentTime(generated.value)
                    ?: return TimeInference(reason = "unparseable")
                if (wxTimeKnown(floor) && parsed < floor) return TimeInference(reason = "implausible", detail = WechatReplyParser.timeTagText(parsed))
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
            // 互动之后的私聊（2026-12-28）：只有 待互动 入口这一轮允许刚互动过的人顺势来私聊；
            // 下拉刷新不启用。
            allowChatBlocks = true,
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
        /** The reply may also carry one `<wechat>` follow-up block (the 待互动 entry). */
        allowChatBlocks: Boolean = false,
    ): MomentsResult {
        if (!enabled()) return MomentsResult(false, disabledError)
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        // 插件路由下的会话级模型校验（绑定失效 / 会话不匹配 / 权限不齐 → 拒绝本轮请求）。
        val config = modelSession(sessionId, settings)?.config
            ?: return MomentsResult(false, UiStrings.get(S.wx_error_no_provider))
        // Same clock rule as every phone-side request: nothing is dated without a synced clock.
        if (!data.timeSynced) return MomentsResult(false, UiStrings.get(S.wx_error_time_not_synced))

        val clock = data.nowMillis
        // New post times reach back to the refresh watermark (the first refresh reaches a day).
        val earliest = data.momentsRefreshedAt.takeIf { it != 0L } ?: clock - 24L * 60 * 60 * 1000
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
            allowChatBlocks = allowChatBlocks,
            expandNames = background::expand,
        )
        // The mode's ask names the user the way the rules do.
        val reply = when (val generated = runGeneration(config, systemPrompt, background.expand(userTurn), settings, sessionId = sessionId)) {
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

        // 互动之后的私聊（2026-12-28）：同一轮回复里紧跟 </moments> 的 <wechat> 块。「谁刚互动过」
        // 以这一轮真正落进朋友圈的点赞 / 评论为准——来不来、谁来由模型按人设和关系自行决定，
        // app 不掷骰，只做因果校验：这一轮没有人互动就没有人来私聊，来的人必须真互动过。
        val chatApply = WechatMomentsOps.applyMomentsChatBlocks(
            apply.data,
            if (allowChatBlocks) WechatReplyParser.extractReplyBlocks(reply) else emptyList(),
            interactedContactIds = (apply.createdLikes.map { it.second } +
                apply.createdComments.map { it.second.authorId }).filter { it.isNotBlank() }.toSet(),
            clock = clock,
            mediaTier = settings.slotTier(WechatPromptSlot.SINGLE),
        )

        // The clock moves to where the reply says this round ended — forward only, like a
        // chat reply's.
        val stated = WechatReplyParser.extractCurrentTime(reply) ?: WX_TIME_UNSYNCED
        val end = maxOf(
            stated,
            apply.data.moments.maxOfOrNull { it.createdAtMillis } ?: WX_TIME_UNSYNCED,
            apply.data.moments.maxOfOrNull { post -> post.comments.maxOfOrNull { it.createdAtMillis } ?: WX_TIME_UNSYNCED }
                ?: WX_TIME_UNSYNCED,
            chatApply.added.maxOfOrNull { it.createdAtMillis } ?: WX_TIME_UNSYNCED,
        )
        val written = runCatching {
            store.update(sessionId) { current ->
                // 私聊消息按增量落进当前存档（不用读取时的快照覆盖 chats：并发落档的窗口消息
                // 不能丢）。新建的窗口带的就是这一轮的消息，整窗加入即可；读取时窗口还在、
                // 落档时没了 = 用户并发删除了这个会话，消息不跟着复活。
                val chats = if (chatApply.added.isEmpty()) current.chats
                else current.chat(chatApply.chatId)?.let { existing ->
                    current.chats.map {
                        if (it.id != existing.id) it
                        else it.copy(
                            messages = it.messages + chatApply.added,
                            unread = it.unread + chatApply.added.size,
                        )
                    }
                } ?: if (data.chat(chatApply.chatId) != null) current.chats
                else chatApply.data.chat(chatApply.chatId)?.let { current.chats + it } ?: current.chats
                current.copy(
                    chats = chats,
                    moments = apply.data.moments,
                    momentsRefreshedAt = if (touchRefreshedAt) maxOf(end, current.momentsRefreshedAt) else current.momentsRefreshedAt,
                    nowMillis = if (end > current.nowMillis) end else current.nowMillis,
                    momentsUnread = current.momentsUnread + if (countUnread) apply.addedPosts else 0,
                )
            }
        }.getOrNull() ?: return MomentsResult(false, UiStrings.get(S.wx_error_data_unreadable))
        // M2（2026-12-25）：朋友圈刷新推进了微信时钟 → 回写正文最近 AI 楼层的时间标签。
        if (end > data.nowMillis) clockWriteBack?.invoke(sessionId, end)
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
        // 私聊消息里若带了图片 / 视频，和聊天回复同一套后台上图（模型一般不配图，防御性处理）。
        val chatMedia = chatApply.added.filter { it.type == WX_MSG_IMAGE || it.type == WX_MSG_VIDEO }
        if (chatMedia.isNotEmpty()) {
            if (mediaScope != null) {
                mediaScope.launch { startMedia(sessionId, chatApply.chatId, chatMedia, onMediaSettled) }
            } else {
                startMedia(sessionId, chatApply.chatId, chatMedia, onMediaSettled)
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
        val post = data.momentPost(postId) ?: data.nearbyMomentPost(postId) ?: return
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

    /** 陌生人的朋友圈帖（V2 §7：存 [WxNearbyPerson.moments]，不进主流）。查不到返回 null。 */
    private fun WechatData.nearbyMomentPost(postId: String): WxMomentPost? =
        nearbyPeople.firstOrNull { person -> person.moments.any { it.id == postId } }
            ?.moments?.firstOrNull { it.id == postId }

    private suspend fun patchMomentImage(sessionId: String, postId: String, imageId: String, transform: (WxMomentImage) -> WxMomentImage) {
        store.update(sessionId) { current ->
            val inFeed = current.moments.any { it.id == postId }
            if (inFeed) {
                current.copy(moments = current.moments.map { post ->
                    if (post.id != postId) post else post.copy(images = post.images.map {
                        if (it.id == imageId) transform(it) else it
                    })
                })
            } else {
                // 陌生人的朋友圈帖（V2 §7）：存 WxNearbyPerson.moments，同一配图管线落到这里。
                current.copy(nearbyPeople = current.nearbyPeople.map { person ->
                    if (person.moments.none { it.id == postId }) person
                    else person.copy(moments = person.moments.map { post ->
                        if (post.id != postId) post else post.copy(images = post.images.map {
                            if (it.id == imageId) transform(it) else it
                        })
                    })
                })
            }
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
            store.update(sessionId) { current ->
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
                    store.update(sessionId) { current ->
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
                    store.update(sessionId) { current ->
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
        store.update(sessionId) { current ->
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
        // 插件路由下的会话级模型校验（绑定失效 / 会话不匹配 / 权限不齐 → 拒绝本轮请求）。
        val config = modelSession(sessionId, settings)?.config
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
        val reply = when (val generated = runGeneration(config, systemPrompt, UiStrings.get(S.wx_contact_generate_user_turn), settings, sessionId = sessionId)) {
            is Generated.Text -> generated.value
            Generated.Empty -> return ContactsResult(emptyList(), UiStrings.get(S.wx_error_empty_reply))
            is Generated.Failed -> return ContactsResult(emptyList(), UiStrings.get(S.wx_error_generation_failed))
        }
        val parsed = WechatReplyParser.parseContacts(reply)
        if (parsed.isEmpty()) return ContactsResult(emptyList(), UiStrings.get(S.wx_error_contact_parse))
        return ContactsResult(parsed.map { p ->
            // 统一档案：JSON 协议带完整 WxNearbyProfile；旧 5 列文本行回落把关系/人设拼进档案，
            // 让所有 AI 联系人都有结构化档案可挂（relation / persona 字段同时写，兼容直读方）。
            val profile = p.profile ?: WxNearbyProfile(relationToMe = p.relation, bio = p.persona)
            WxContact(
                // The name is the id: regenerating the same character keeps its chats and
                // group memberships instead of producing a second, orphaned contact.
                id = WechatContactMerge.aiContactId(p.nickname),
                nickname = p.nickname,
                remark = p.remark,
                gender = p.gender,
                relation = p.relation,
                persona = p.persona,
                profile = profile,
                avatarPrompt = p.avatarPrompt,
                shade = p.shade,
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
            store.update(sessionId) { current ->
                WechatRelationshipOps.run { current.withRelLog(
                    WxRelLog(
                        contactId = contactId,
                        atMillis = current.nowMillis.takeIf { wxTimeKnown(it) } ?: System.currentTimeMillis(),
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
            contact = WechatGreetingOps.resolvedContact(data, contact),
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
        // 插件路由下的会话级模型校验（绑定失效 / 会话不匹配 / 权限不齐 → 拒绝本轮请求）。
        val config = modelSession(sessionId, settings)?.config
            ?: return RelationshipResult.fail(UiStrings.get(S.wx_error_no_provider))
        val material = relationshipMaterial(sessionId, data, settings, contactId)
            ?: return RelationshipResult.fail(UiStrings.get(S.wx_rel_error_no_chat))
        // 分析温度用设置里的专用值，不钳聊天温度。
        val genSettings = settings.copy(temperature = settings.relTemperature)
        val reply = when (val generated = runGeneration(config, material.systemPrompt, UiStrings.get(S.wx_rel_user_turn), genSettings, sessionId = sessionId)) {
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
            store.update(sessionId) { current ->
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
                            atMillis = current.nowMillis.takeIf { wxTimeKnown(it) } ?: System.currentTimeMillis(),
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
        // 插件路由下的会话级模型校验（绑定失效 / 会话不匹配 / 权限不齐 → 拒绝本轮请求）。
        val config = modelSession(sessionId, settings)?.config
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
                    contact = WechatGreetingOps.resolvedContact(data, contact),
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
        val reply = when (val generated = runGeneration(config, systemPrompt, UiStrings.get(S.wx_rel_user_turn), genSettings, sessionId = sessionId)) {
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
        val now = data.nowMillis.takeIf { wxTimeKnown(it) } ?: System.currentTimeMillis()
        val stored = runCatching {
            store.update(sessionId) { current ->
                val stamp = current.nowMillis.takeIf { wxTimeKnown(it) } ?: now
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
        // 插件路由下的会话级模型校验（绑定失效 / 会话不匹配 / 权限不齐 → 拒绝本轮请求）。
        val config = modelSession(sessionId, settings)?.config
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
            contacts = contacts.map { WechatGreetingOps.resolvedContact(data, it) },
            cardDescriptions = cards,
            worldText = worldText,
            storyContext = story,
            characterContext = background.characterContext,
            poses = poses,
        )
        val reply = when (val generated = runGeneration(config, systemPrompt, UiStrings.get(S.wx_avatar_write_user_turn), settings, sessionId = sessionId)) {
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
    suspend fun generateContactAvatar(sessionId: String, contactId: String, prompt: String): AvatarImageResult =
        generateAvatarImage(sessionId, contactId, prompt)

    /**
     * 头像出图 + 落盘的共享实现（设计纪要 §18.5）：[key] 是防撞文件名来源（联系人 id 或
     * 附近的人 id）；提示词注入、生图引擎、落盘目录与 [generateContactAvatar] 完全一致。
     * 模块（附近的人批量头像）从这里走，不再各写一套。
     */
    suspend fun generateAvatarImage(sessionId: String, key: String, prompt: String): AvatarImageResult {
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
        val tag = key.hashCode().toUInt().toString(16).take(8).padStart(8, '0')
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

    /** 一条动态视频的生成结果：相对数据根的视频路径、容器格式、封面首帧。 */
    data class FeedVideoResult(val relativePath: String, val format: String, val posterPath: String)

    /**
     * 附近动态的视频配图（内容版本 = 视频版）：共享媒体管线出视频与封面，文件留在 runner 的
     * 固定目录（`user/images/`），模块只把路径写进帖子。失败抛带本地化消息的异常。
     */
    suspend fun generateFeedVideo(prompt: String): FeedVideoResult {
        if (!enabled()) error(disabledError)
        if (prompt.isBlank()) error(UiStrings.get(S.wx_avatar_prompt_missing))
        val mediaSettings = mediaSettingsStore.load()
        check(mediaSettings.enabled && mediaAvailable(MEDIA_TYPE_VIDEO, mediaSettings.comfyGenerationReady())) { UiStrings.get(S.wx_avatar_media_off) }
        val modified = MediaPromptPipeline.injectCharacterTags(prompt, mediaSettings.characterTags).modifiedPrompt
        val output = mediaRunner.generate(modified, MEDIA_TYPE_VIDEO, consumeStyle = false)
        return FeedVideoResult(
            relativePath = output.relativePath,
            format = output.format,
            posterPath = output.posterPath.orEmpty(),
        )
    }

}
