package app.tellev.core.wechat

import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.builtin.PluginAwareLlmBridge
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
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.provider.ProviderDefaults
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.ProviderStatus
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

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
     * AI 头像出图后的裁剪落盘。可注入：JVM 单测跑不出图链路时换假的。
     */
    private val avatarCropper: AvatarImageCropper = AndroidAvatarImageCropper,
    /**
     * App 级「使用微信」开关的实时读数。false 时一切生成/写入停摆：入口直接返回
     * 「未启用」不发请求；已发出的请求在返回落盘前再查一次，关闭后结果丢弃
     * （关闭 = 微信数据冻结）。默认恒真，便于单测。
     */
    private val pluginHub: PluginHub? = null,
    private val actor: String = "tellev.wechat",
    private val upstream: app.tellev.core.plugin.PluginCallContext? = null,
    private val enabled: () -> Boolean = { true },
) {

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

    /**
     * 拉模型列表专用的 HTTP client：同主设置的 5 分钟超时，不挂 ProviderCallLog
     * （配置页的取列表请求不该刷满运行日志）。
     */
    private val listClient: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** Outcome of an attempted generation; [error] is a user-presentable message. */
    data class SendResult(val ok: Boolean, val error: String? = null) {
        companion object {
            val Ok = SendResult(true)
            fun fail(message: String) = SendResult(false, message)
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
    suspend fun resolveProviderConfig(settings: WechatSettings): ProviderConfig? {
        if (!can(app.tellev.core.plugin.PluginPermission.LLM_INVOKE) ||
            !can(app.tellev.core.plugin.PluginPermission.NETWORK) ||
            !can(app.tellev.core.plugin.PluginPermission.WORLDBOOK_READ)) return null
        if (settings.apiMode == WX_API_CUSTOM) {
            // 独立 API：URL/模型来自微信设置，密钥单独存 SecretStore（同主设置的密钥纪律）。
            val baseUrl = settings.customBaseUrl.trim()
            if (baseUrl.isBlank()) return null
            val key = runCatching { secretStore.readSecret(WX_CUSTOM_API_KEY_SECRET_ID) }.getOrNull()
            return customApiConfig(
                baseUrl = baseUrl,
                key = key.orEmpty(),
                model = settings.customModel,
                modelsPath = settings.customModelsPath,
                chatPath = settings.customChatPath,
            )
        }
        val providerId = secretStore.readSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID)
            ?: ProviderCatalog.OPENAI_COMPATIBLE
        return runCatching {
            ProviderConfigPersistence.loadProviderConfig(secretStore, providerId)
        }.getOrNull()?.takeIf { it.baseUrl.isNotBlank() }
    }

    /**
     * 独立 API 的配置：openai-compatible 协议，模型列表/对话路径走 options
     * （适配器的 endpoint() 会处理 base 与 path 的 /v1 去重）。
     * supportsModelListing=false：关掉 checkStatus 的「模型列表通即算通」捷径，
     * 测试连接必须真打对话接口——中转站常见 /v1/models 通但对话路径另填，捷径会给出假阳性。
     */
    fun customApiConfig(baseUrl: String, key: String, model: String, modelsPath: String, chatPath: String): ProviderConfig =
        ProviderConfig(
            providerType = ProviderCatalog.OPENAI_COMPATIBLE,
            baseUrl = baseUrl.trim(),
            apiKey = key.trim().takeIf { it.isNotBlank() },
            model = model.trim().takeIf { it.isNotBlank() },
            options = buildJsonObject {
                put("modelsPath", kotlinx.serialization.json.JsonPrimitive(modelsPath.trim().ifBlank { "/v1/models" }))
                put("chatCompletionsPath", kotlinx.serialization.json.JsonPrimitive(chatPath.trim().ifBlank { "/v1/chat/completions" }))
                put("supportsModelListing", kotlinx.serialization.json.JsonPrimitive(false))
            },
        )

    /** 独立 API 连接测试：和主设置的「测试连接」一样走适配器的 checkStatus（须在 IO 线程）。 */
    suspend fun testCustomApi(config: ProviderConfig): ProviderStatus =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                providerRegistry.require(ProviderCatalog.OPENAI_COMPATIBLE).checkStatus(config)
            }.getOrElse {
                ProviderStatus(available = false, message = it.message ?: "failed")
            }
        }

    /**
     * 独立 API 拉取模型列表。不走适配器的 listModels——它把非 200/解析失败全部吞成
     * 空列表，路径填错时用户只会看到"没反应"；这里自己发请求，把状态码和响应体带回来。
     */
    suspend fun fetchCustomModels(config: ProviderConfig): Result<List<String>> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val path = (config.options["modelsPath"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.contentOrNull?.takeIf { it.isNotBlank() } ?: "/v1/models"
                val url = joinEndpoint(config.baseUrl, path)
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer " + config.apiKey.orEmpty())
                    .get()
                    .build()
                listClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        error("HTTP ${response.code} $url：${body.take(160)}")
                    }
                    val data = json.parseToJsonElement(body).jsonObject["data"]?.jsonArray
                        ?: error("响应不是模型列表格式（缺 data 数组）：${body.take(160)}")
                    val ids = data.mapNotNull { item ->
                        ((item as? kotlinx.serialization.json.JsonObject)?.get("id"))
                            ?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    }.filter { it.isNotBlank() }
                    if (ids.isEmpty()) error("接口返回 200 但模型列表为空，请核对模型列表路径（当前 $path）")
                    ids
                }
            }
        }

    /** Base URL 与路径的 /v1 去重拼接（与 OpenAiCompatibleAdapter.endpoint 同规则）。 */
    private fun joinEndpoint(baseUrl: String, path: String): String {
        val base = baseUrl.trim().trimEnd('/')
        var suffix = if (path.startsWith('/')) path else "/$path"
        if (base.endsWith("/v1", ignoreCase = true) && suffix.startsWith("/v1/", ignoreCase = true)) {
            suffix = suffix.removePrefix("/v1")
        }
        return base + suffix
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
        if (!enabled()) return SendResult.fail(disabledError)
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val config = resolveProviderConfig(settings)
            ?: return SendResult.fail(UiStrings.get(S.wx_error_no_provider))
        val chat = data.chat(chatId) ?: return SendResult.fail(UiStrings.get(S.wx_error_chat_missing))
        // Without a synced clock nothing on the phone may be dated: refuse rather than stamp
        // the real wall-clock time into a story that lives on its own timeline.
        if (!data.timeSynced) return SendResult.fail(UiStrings.get(S.wx_error_time_not_synced))
        val latest = WechatPromptKit.latestUserMessages(chat)
        if (latest.isEmpty()) return SendResult.fail(UiStrings.get(S.wx_error_no_new_message))

        // Every time in the request is dated from the phone's shared clock, not the system one.
        val clock = data.nowMillis
        val systemPrompt = buildChatPrompt(sessionId, settings, data, chat, clock)
        // Same line format as the history block, then the format reminder (last thing read).
        val userTurn = WechatPromptKit.chatUserTurn(data, chat, clock, settings.slotTier(chatPromptSlot(chat)))

        val reply = when (val generated = runGeneration(config, systemPrompt, userTurn, settings)) {
            is Generated.Text -> generated.value
            // The call went through but carried no text: tell the user why instead of
            // blaming the API configuration.
            Generated.Empty -> return SendResult.fail(UiStrings.get(S.wx_error_empty_reply))
            is Generated.Failed -> return SendResult.fail(UiStrings.get(S.wx_error_generation_failed))
        }

        // The read/unread call happens now, not when the request was made: between tap and
        // landing the user may have left the window.
        val added = appendReply(sessionId, chatId, data, reply, clock, markUnread = !windowOpen(), mediaScope, onMediaSettled)
        if (added.isEmpty()) {
            return SendResult.fail(UiStrings.get(S.wx_error_parse_failed))
        }
        // The shared clock moves to where the reply says this round ended — never behind its
        // last message, and never backwards.
        val stated = WechatReplyParser.extractCurrentTime(reply) ?: 0L
        val end = maxOf(stated, added.maxOf { it.createdAtMillis })
        if (end > data.nowMillis) {
            store.patch(sessionId) { if (end > it.nowMillis) it.copy(nowMillis = end) else it }
        }
        return SendResult.Ok
    }

    /** The slot whose rules one window's request is built from (see [WechatPromptKit.buildChatSystemPrompt]). */
    private fun chatPromptSlot(chat: WxChat): WechatPromptSlot =
        if (chat.type == WX_CHAT_GROUP) WechatPromptSlot.GROUP else WechatPromptSlot.SINGLE

    /**
     * The settings a request is built from: the phone-wide ones, with this conversation's own
     * world books and story filter in place of the legacy app-wide fields (see [WechatSettings]).
     */
    private fun WechatSettings.forSession(data: WechatData): WechatSettings {
        val own = data.sessionSettings ?: return this
        return copy(
            worldBookIds = own.worldBookIds,
            worldBookExcludedEntries = own.worldBookExcludedEntries,
            storyContextFloors = own.storyContextFloors,
            storyContextFilter = own.storyContextFilter,
            storyContextFilterTags = own.storyContextFilterTags,
        )
    }

    /** Prompt assembly kept internal so tests can inspect it without calling the provider. */
    suspend fun buildChatPrompt(
        sessionId: String,
        settings: WechatSettings,
        data: WechatData,
        chat: WxChat,
        nowMillis: Long = data.nowMillis,
    ): String {
        val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
        val background = storyBackground(sessionId, data.userInfo.nickname)
        // History excludes the pending user turn (sent separately as the user message).
        val latestCount = WechatPromptKit.latestUserMessages(chat).size
        val historyText = WechatPromptKit.formatHistory(
            data,
            chat.copy(messages = chat.messages.dropLast(latestCount)),
            settings.historyMessageLimit,
            settings.slotTier(chatPromptSlot(chat)),
        )
        // Keyed world entries fire on anything said in this window (pending turn included).
        val scanText = chat.messages.joinToString("\n") { it.text }
        val worldText = buildWorldText(
            settings.worldBookIds, scanText, settings.worldBookCharLimit, background, settings.worldBookExcludedEntries,
        )
        return WechatPromptKit.buildChatSystemPrompt(
            settings = settings,
            data = data,
            chat = chat,
            worldText = worldText,
            storyContext = story,
            characterContext = background.characterContext,
            nowMillis = nowMillis,
            historyText = historyText,
        )
    }

    /**
     * Text of the attached world books for one request: constant entries plus the keyed entries
     * hit by [scanText] (see [WechatPromptKit.activeWorldEntries]), cut to [charLimit]. The
     * entries are story text, so their `{{user}}`/`{{char}}` resolve like the card's
     * ([StoryBackground.expand]).
     */
    private suspend fun buildWorldText(
        bookIds: List<String>,
        scanText: String,
        charLimit: Int,
        background: StoryBackground,
        excluded: Map<String, List<String>> = emptyMap(),
    ): String {
        if (bookIds.isEmpty()) return ""
        val chunks = mutableListOf<String>()
        for (id in bookIds) {
            val book = runCatching { dataStore.readWorldBook(id) }.getOrNull() ?: continue
            val active = WechatPromptKit.activeWorldEntries(book.entries, scanText, excluded[id]?.toSet().orEmpty())
            chunks += active.map { background.expand(it.content.trim()) }
        }
        return WechatPromptKit.fitCharBudget(chunks, charLimit).joinToString("\n\n")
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
    private suspend fun readStoryMessages(sessionId: String): List<ChatMessage> =
        runCatching { dataStore.readChatSession(sessionId).messages }.getOrDefault(emptyList())

    /**
     * The owning session's character card as loose background (contacts carry their own
     * personas), with the names the story's `{{user}}`/`{{char}}` resolve to on this phone:
     * the card and the attached world books are written for the story.
     */
    private data class StoryBackground(
        val characterContext: String,
        private val userName: String,
        private val characterName: String,
    ) {
        fun expand(text: String): String = WechatPromptKit.expandStoryNames(text, userName, characterName)
        fun withContext(text: String) = StoryBackground(text, userName, characterName)
    }

    private suspend fun storyBackground(sessionId: String, userName: String): StoryBackground {
        val session = runCatching { dataStore.readChatSession(sessionId) }.getOrNull()
        val card = session?.characterId?.let { id -> runCatching { dataStore.readCharacter(id) }.getOrNull() }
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
    ): Generated {
        val request = GenerateRequest(
            prompt = PromptBuildResult(
                messages = listOf(
                    PromptMessage(role = MessageRole.System, content = systemPrompt),
                    PromptMessage(role = MessageRole.User, content = userTurn),
                ),
                stop = emptyList(),
                maxTokens = settings.maxTokens,
                providerType = config.providerType,
                diagnostics = PromptDiagnostics(activatedWorldEntryIds = emptyList()),
            ),
            preset = GenerationPreset(
                id = "wechat",
                name = "WeChat phone",
                providerType = config.providerType,
                temperature = settings.temperature,
                maxTokens = settings.maxTokens,
            ),
            stream = false,
            metadata = buildJsonObject { },
        )
        var text: String? = null
        var chunkFailure: String? = null
        withContext(Dispatchers.IO) {
            val chunks = PluginAwareLlmBridge.dispatch(pluginHub, config, request, upstream?.sessionId,
                PluginAwareLlmBridge.route(pluginHub, config, actor), upstream)
                ?: providerRegistry.require(config.providerType).streamGenerate(config, request)
            chunks.collect { chunk ->
                when (chunk) {
                    is GenerateChunk.Delta -> Unit
                    is GenerateChunk.Completed -> text = chunk.text
                    is GenerateChunk.Failed -> chunkFailure = chunk.error.message
                }
            }
        }
        // A failure that still produced text (e.g. a cut-off stream) keeps the text.
        val produced = text
        return when {
            produced != null && produced.isNotBlank() -> Generated.Text(produced)
            chunkFailure != null -> Generated.Failed(chunkFailure)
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
    ): List<WxMessage> {
        val chat = data.chat(chatId) ?: return emptyList()
        // The window's content tier decides what the reply's picture / video lines become.
        val tier = settingsStore.load().slotTier(chatPromptSlot(chat))
        val fresh = WechatReplyAssembler.messagesFromLines(
            chat, data, WechatReplyParser.parseLines(reply), clock,
            mediaTier = tier,
        )
        if (fresh.isEmpty()) return emptyList()
        // 请求在途期间被总开关关掉：结果丢弃不落盘（关闭 = 数据冻结）。
        if (!enabled()) return emptyList()
        val written = runCatching {
            store.patch(sessionId) { current ->
                if (current.chat(chatId) == null) current else current.copy(
                    chats = current.chats.map {
                        if (it.id != chatId) it else it.copy(
                            messages = it.messages + fresh,
                            unread = if (markUnread) it.unread + fresh.size else 0,
                        )
                    },
                )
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
            generateMedia(sessionId, chatId, msg.id)
            onMediaSettled()
        }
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
            generateMedia(sessionId, chatId, messageId)
            onMediaSettled()
        }
        for ((postId, imageId) in momentMedia) {
            generateMomentMedia(sessionId, postId, imageId)
            onMediaSettled()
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
        val config = resolveProviderConfig(settings)
            ?: return MomentsResult(false, UiStrings.get(S.wx_error_no_provider))
        // Same clock rule as every phone-side request: nothing is dated without a synced clock.
        if (!data.timeSynced) return MomentsResult(false, UiStrings.get(S.wx_error_time_not_synced))

        val clock = data.nowMillis
        // New post times reach back to the refresh watermark (the first refresh reaches a day).
        val earliest = data.momentsRefreshedAt.takeIf { it > 0L } ?: clock - 24L * 60 * 60 * 1000
        val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
        val background = storyBackground(sessionId, data.userInfo.nickname)
        val worldText = buildWorldText(
            settings.worldBookIds,
            story + "\n" + background.characterContext,
            settings.worldBookCharLimit,
            background,
            settings.worldBookExcludedEntries,
        )
        val systemPrompt = WechatPromptKit.buildMomentsSystemPrompt(
            settings = settings,
            data = data,
            worldText = worldText,
            storyContext = story,
            characterContext = background.characterContext,
            nowMillis = clock,
            lastRefreshMillis = data.momentsRefreshedAt,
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
    suspend fun generateMomentMedia(sessionId: String, postId: String, imageId: String) {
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
     * can show pending → generating → done/error.
     */
    suspend fun generateMedia(sessionId: String, chatId: String, messageId: String) {
        if (!enabled()) return
        val data = readPhone(sessionId)
        val chat = data.chat(chatId) ?: return
        val msg = chat.messages.firstOrNull { it.id == messageId } ?: return
        val tag = MediaTagScanner.scanMediaTagsMulti(
            msg.text,
            listOf(DEFAULT_MEDIA_TAG_REGEX, DEFAULT_MEDIA_VIDEO_TAG_REGEX),
        ).firstOrNull() ?: return
        val isVideo = msg.type == WX_MSG_VIDEO || tag.originalTag.startsWith("[video]", ignoreCase = true)
        val mediaSettings = mediaSettingsStore.load()
        if (!mediaSettings.enabled || !mediaAvailable(if (isVideo) MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE, mediaSettings.comfyGenerationReady())) {
            patchMessage(sessionId, chatId, messageId) {
                it.copy(mediaStatus = WX_MEDIA_ERROR, mediaError = UiStrings.get(S.wx_avatar_media_off))
            }
            return
        }
        val modified = MediaPromptPipeline.injectCharacterTags(tag.rawPrompt, mediaSettings.characterTags).modifiedPrompt

        setMediaStatus(sessionId, chatId, messageId, WX_MEDIA_GENERATING)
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
    }

    private suspend fun setMediaStatus(sessionId: String, chatId: String, messageId: String, status: String) {
        patchMessage(sessionId, chatId, messageId) { it.copy(mediaStatus = status) }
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
        val config = resolveProviderConfig(settings)
            ?: return ContactsResult(emptyList(), UiStrings.get(S.wx_error_no_provider))
        val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
        val background = storyBackground(sessionId, data.userInfo.nickname)
        // No window to scan here: keyed entries fire on the story and card background.
        val worldText = buildWorldText(
            settings.worldBookIds,
            story + "\n" + background.characterContext,
            settings.worldBookCharLimit,
            background,
            settings.worldBookExcludedEntries,
        )
        val systemPrompt = WechatPromptKit.buildContactSystemPrompt(
            settings = settings,
            userName = data.userInfo.nickname,
            worldText = worldText,
            storyContext = story,
            characterContext = background.characterContext,
            nowMillis = System.currentTimeMillis(),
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
    suspend fun generateAvatarPrompts(sessionId: String, contacts: List<WxContact>): AvatarPromptsResult {
        if (!enabled()) return AvatarPromptsResult(emptyMap(), disabledError)
        if (contacts.isEmpty()) return AvatarPromptsResult(emptyMap())
        val data = readPhone(sessionId)
        val settings = settingsStore.load().forSession(data)
        val config = resolveProviderConfig(settings)
            ?: return AvatarPromptsResult(emptyMap(), UiStrings.get(S.wx_error_no_provider))
        val story = if (settings.includeStoryContext) buildStoryContext(sessionId, settings) else ""
        val background = storyBackground(sessionId, data.userInfo.nickname)
        val worldText = buildWorldText(
            settings.worldBookIds,
            story + "\n" + background.characterContext,
            settings.worldBookCharLimit,
            background,
            settings.worldBookExcludedEntries,
        )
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
