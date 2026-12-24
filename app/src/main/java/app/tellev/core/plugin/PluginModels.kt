package app.tellev.core.plugin

import app.tellev.BuildConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Tellev 插件平台常量：标准服务名、标准事件名、标准 UI 插槽名与标准管线阶段。
 * 注意：这些常量仅作为公共约定，PluginHub 绝不限制第三方插件声明自定义服务、事件、插槽或管线阶段。
 */
object PluginPlatformConstants {
    // Plugin manifests use three components, even for a debug build or a four-part hotfix.
    @JvmField val HOST_VERSION = BuildConfig.VERSION_NAME.substringBefore('-').split('.').take(3).joinToString(".")
    const val PROTOCOL_VERSION = 1

    /** 标准核心服务名约定 */
    object Services {
        const val HOST_APP = "host.app"
        const val HOST_SETTINGS = "host.settings"
        const val HOST_CREATION = "host.creation"
        const val HOST_LIBRARY = "host.library"
        const val HOST_CONVERSATION = "host.conversation"
        const val HOST_WECHAT = "host.wechat"
        const val HOST_GALLERY = "host.gallery"
        const val HOST_PANEL = "host.panel"
        const val HOST_RESOURCES = "host.resources"
        const val HOST_NETWORK = "host.network"
        const val HOST_FILES = "host.files"
        const val HOST_CLIPBOARD = "host.clipboard"
        const val HOST_AUDIO = "host.audio"
        const val HOST_COMPAT = "host.compat"
        const val HOST_EXTENSIONS = "host.extensions"
        const val APP_TABS = "app.tabs"
        const val APP_STARTUP = "app.startup"
        const val APP_GUIDE_UI = "app.guide.ui"
        const val APP_UPDATE_CHECK = "app.update.check"
        const val CHARACTER_UI = "character.ui"
        const val WORLDBOOK_UI = "worldbook.ui"
        const val EXTENSIONS_UI = "extensions.ui"
        const val EXTENSIONS_MANAGE = "extensions.manage"
        const val CHAT_PICKER_UI = "chat.picker.ui"
        const val CHAT_TEXT = "chat.text.process"
        const val CHAT_GESTURE = "chat.gesture"
        const val CARD_LAYOUT = "chat.card.layout"
        const val MEDIA_LIBRARY_UI = "media.library.ui"
        const val LOG_UI = "settings.logs.ui"
        const val WECHAT_STORY = "social.wechat.story"
        const val WECHAT_CLOCK = "social.wechat.clock"
        const val WECHAT_AVATAR = "social.wechat.avatar"
        const val WECHAT_WALLET = "social.wechat.wallet"
        const val WECHAT_RELATIONSHIP = "social.wechat.relationship"
        const val WECHAT_CALL = "social.wechat.call"
        const val WECHAT_BANNER_UI = "social.wechat.banner.ui"
        const val WECHAT_INCOMING_UI = "social.wechat.incoming.ui"
        const val WECHAT_PROXY = "social.wechat.proxy"
        const val WECHAT_CHAT = "social.wechat.chat"
        const val MEDIA_LIBRARY = "media.library"
        const val AUDIO_TTS = "audio.tts"
        const val WECHAT_UI = "social.wechat.ui"
        const val SETTINGS_UI = "settings.ui"
        const val SETTINGS_READ = "settings.read"
        const val SETTINGS_WRITE = "settings.write"
        const val CREATION_UI = "creation.ui"
        const val CREATION_GENERATE = "creation.generate"
        const val COMPAT_ST = "compat.st"
        const val COMPAT_TAVERN_HELPER = "compat.tavern-helper"
        const val COMPAT_MVU = "compat.mvu"
        const val COMPAT_EJS = "compat.ejs"
        const val APP_HOME = "app.home"
        const val CHAT_UI = "chat.ui"
        const val CHAT_ENGINE = "chat.engine"
        const val CHAT_HISTORY = "chat.history"
        const val CHAT_SESSION_CURRENT = "chat.session.current"
        const val CHAT_SEND = "chat.send"
        const val CHARACTER_CURRENT = "character.current"
        const val CHARACTER_LIST = "character.list"
        const val PROMPT_BUILD = "prompt.build"
        const val LLM_GENERATE = "llm.generate"
        const val LLM_MODELS = "llm.models"
        const val IMAGE_GENERATE = "image.generate"
        const val MEDIA_GENERATE = "media.generate"
        const val MEDIA_CONNECT = "media.connect"
        const val MEMORY_EMBED = "memory.embed"
        const val MEMORY_RETRIEVE = "memory.retrieve"
        const val MEMORY_RECORD = "memory.record"
        const val MEMORY_STATUS = "memory.status"
        const val MEMORY_MANAGE = "memory.manage"
        const val QUICK_REPLY_LIST = "quickreply.list"
        const val QUICK_REPLY_SAVE = "quickreply.save"
        const val QUICK_REPLY_EXECUTE = "quickreply.execute"
        const val SOCIAL_WECHAT_STATUS = "social.wechat.status"
        const val SOCIAL_WECHAT_SYNC = "social.wechat.sync"
        const val WORLDBOOK_LIST = "worldbook.list"
        const val PRESET_LIST = "preset.list"
        const val THEME_CURRENT = "theme.current"
        const val VARIABLES_GET = "variables.get"
        const val VARIABLES_SET = "variables.set"
    }

    /** 标准事件名约定 */
    object Events {
        const val CHAT_MESSAGE_SAVED = "chat.message.saved"
        const val CHAT_MESSAGE_EDITED = "chat.message.edited"
        const val CHAT_MESSAGE_DELETED = "chat.message.deleted"
        const val CHAT_SESSION_CHANGED = "chat.session.changed"
        const val CHAT_SESSION_DELETED = "chat.session.deleted"
        const val CHARACTER_CHANGED = "character.changed"
        const val GENERATION_STARTED = "generation.started"
        const val GENERATION_DELTA = "generation.delta"
        const val GENERATION_ENDED = "generation.ended"
        const val PLUGIN_ENABLED = "plugin.enabled"
        const val PLUGIN_DISABLED = "plugin.disabled"
        const val PLUGIN_INSTALLED = "plugin.installed"
        const val PLUGIN_UNINSTALLED = "plugin.uninstalled"
        const val CONFIG_CHANGED = "config.changed"
        const val WECHAT_CHANGED = "social.wechat.changed"
        const val WECHAT_WALLET_CHANGED = "social.wechat.wallet.changed"
        const val WECHAT_RELATIONSHIP_CHANGED = "social.wechat.relationship.changed"
        const val WECHAT_CALL_CHANGED = "social.wechat.call.changed"
        const val MEDIA_LIBRARY_CHANGED = "media.library.changed"
        const val AUDIO_TTS_CHANGED = "audio.tts.changed"
        const val UI_NOTIFICATION = "ui.notification"

        internal val chat = setOf(
            CHAT_MESSAGE_SAVED, CHAT_MESSAGE_EDITED, CHAT_MESSAGE_DELETED, CHAT_SESSION_CHANGED, CHAT_SESSION_DELETED,
            GENERATION_STARTED, GENERATION_DELTA, GENERATION_ENDED,
        )
        internal val phone = setOf(WECHAT_CHANGED, WECHAT_WALLET_CHANGED, WECHAT_RELATIONSHIP_CHANGED, WECHAT_CALL_CHANGED)
        internal val hostOnly = chat + phone + setOf(MEDIA_LIBRARY_CHANGED, AUDIO_TTS_CHANGED, CHARACTER_CHANGED, PLUGIN_ENABLED, PLUGIN_DISABLED,
            PLUGIN_INSTALLED, PLUGIN_UNINSTALLED, UI_NOTIFICATION)
    }

    /** 标准 UI 插槽约定 */
    object Slots {
        const val APP_NAVIGATION = "app.navigation"
        const val APP_SETTINGS = "app.settings"
        const val APP_OVERLAY = "app.overlay"
        const val CHAT_HEADER = "chat.header"
        const val CHAT_MESSAGE_BEFORE = "chat.message.before"
        const val CHAT_MESSAGE_AFTER = "chat.message.after"
        const val CHAT_MESSAGE_MENU = "chat.message.menu"
        const val CHAT_INPUT_TOP = "chat.input.top"
        const val CHAT_INPUT_TOOLS = "chat.input.tools"
        const val CHAT_BACKGROUND = "chat.background"
        const val CHARACTER_DETAIL = "character.detail"

        internal val all = setOf(
            APP_NAVIGATION, APP_SETTINGS, APP_OVERLAY, CHAT_HEADER, CHAT_MESSAGE_BEFORE, CHAT_MESSAGE_AFTER,
            CHAT_MESSAGE_MENU, CHAT_INPUT_TOP, CHAT_INPUT_TOOLS, CHAT_BACKGROUND, CHARACTER_DETAIL,
        )
    }

    /** 标准处理管线阶段约定 */
    object PipelineStages {
        const val PROMPT_BEFORE_BUILD = "prompt.before_build"
        const val PROMPT_WORLDBOOK = "prompt.worldbook"
        const val PROMPT_MEMORY = "prompt.memory"
        const val PROMPT_AFTER_BUILD = "prompt.after_build"
        const val PROMPT_TAIL = "prompt.tail"
        const val MESSAGE_BEFORE_SEND = "message.before_send"
        const val MESSAGE_AFTER_RECEIVE = "message.after_receive"
        const val MESSAGE_RENDER = "message.render"
        const val REGEX_APPLY = "regex.apply"

        internal val all = setOf(
            PROMPT_BEFORE_BUILD, PROMPT_WORLDBOOK, PROMPT_MEMORY, PROMPT_AFTER_BUILD, PROMPT_TAIL,
            MESSAGE_BEFORE_SEND, MESSAGE_AFTER_RECEIVE, MESSAGE_RENDER, REGEX_APPLY,
        )
    }
}

/**
 * 插件生命周期状态枚举（对应架构需求 7.5）。
 */
@Serializable
enum class PluginState {
    INSTALLED,
    ENABLED,
    LOADED,
    RUNNING,
    UI_VISIBLE,
    PAUSED,
    DISABLED,
    FAILED,
}

/**
 * 插件来源类型。
 */
@Serializable
enum class PluginSourceType {
    BUILTIN_NATIVE,
    BUILTIN_JS,
    THIRD_PARTY_JS,
}

/**
 * 统一的插件运行时状态快照，供插件管理页、诊断视图与故障恢复页展示。
 */
@Serializable
data class PluginStatusSnapshot(
    val id: String,
    val manifest: PluginManifest,
    val sourceType: PluginSourceType,
    val state: PluginState,
    val enabled: Boolean,
    val missingRequiredServices: List<String> = emptyList(),
    val missingOptionalServices: List<String> = emptyList(),
    val activeProvidedServices: List<String> = emptyList(),
    val lastError: String? = null,
    val violationCount: Int = 0,
    val degraded: Boolean = false,
    val loadDurationMs: Long = 0L,
    val installDirPath: String? = null,
)

/**
 * 插件 RPC 请求上下文（携带真实调用方身份、会话标识与权限委托链）。
 */
data class PluginCallContext(
    val callerPluginId: String,
    val serviceName: String,
    val sessionId: String? = null,
    /** 服务跳点链 (`providerId:serviceName`)，用于检测跨插件循环调用。 */
    val callChain: List<String> = emptyList(),
    /** 上游调用方插件 ID 链，用于防止低权限插件通过代理绕过敏感权限校验。 */
    val callerChain: List<String> = emptyList(),
    val timeoutMs: Long = 30_000L,
    // Kept in process. Never serialize provider settings or opaque preset data to JS.
    internal val generationRequest: app.tellev.core.provider.GenerateRequest? = null,
    /** Valid only during the handling of this one routed phone command. */
    val callToken: String? = null,
    /** Bound to one invocation. No progress is broadcast to other plugins or sessions. */
    val reportProgress: ((String) -> Unit)? = null,
)

/**
 * 插件事件载荷。
 */
@Serializable
data class PluginEvent(
    val name: String,
    val sourcePluginId: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val sessionId: String? = null,
    val payload: JsonObject = JsonObject(emptyMap()),
)

/**
 * 插件流式传输帧（适用于 LLM 流式输出、生图进度、实时翻译、TTS 等）。
 */
@Serializable
data class PluginStreamChunk(
    val type: String, // "delta" | "reasoning" | "progress" | "meta" | "done" | "error"
    val text: String = "",
    val progress: Float? = null,
    val data: JsonObject = JsonObject(emptyMap()),
    val error: String? = null,
    val done: Boolean = false,
)

/**
 * 插件应用内通知模型（用于微信类插件后台收到消息后向用户展示全局通知横幅）。
 */
@Serializable
data class PluginNotification(
    val id: String,
    val pluginId: String,
    val title: String,
    val body: String,
    val actionPage: String? = null,
    val sessionId: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * 插件平台统一异常，保留错误码与结构化原因，绝不吞掉协程取消异常。
 */
open class PluginException(
    val code: String,
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class PluginPermissionDeniedException(
    val pluginId: String,
    val permission: PluginPermission,
    detail: String = "插件 $pluginId 未获得权限 ${permission.wireName}",
) : PluginException("PERMISSION_DENIED", detail)

class PluginServiceNotFoundException(
    val serviceName: String,
    val consumerPluginId: String,
) : PluginException("SERVICE_NOT_FOUND", "未找到服务 '$serviceName' 的可用提供者（调用方: $consumerPluginId）")

class PluginCircularDependencyException(
    val chain: List<String>,
) : PluginException("CIRCULAR_DEPENDENCY", "检测到循环依赖或循环服务调用: ${chain.joinToString(" -> ")}")

class PluginTimeoutException(
    val serviceName: String,
    val timeoutMs: Long,
) : PluginException("TIMEOUT", "调用服务 '$serviceName' 超时 (${timeoutMs}ms)")

/**
 * 插件向声明式插槽注册的运行时条目（归属于特定插件，卸载时自动清除）。
 */
@Serializable
data class RegisteredUiContribution(
    val pluginId: String,
    val pluginName: String,
    val contribution: UiSlotContribution,
)

/**
 * 文本内容归属区间匹配结果。
 */
data class ContentRegionMatch(
    val pluginId: String,
    val regionId: String,
    val tag: String,
    val exclusive: Boolean,
    val priority: Int,
    val range: IntRange,
)

/**
 * 服务提供者元信息（供服务连接管理界面枚举）。
 */
@Serializable
data class RegisteredServiceInfo(
    val serviceName: String,
    val pluginId: String,
    val pluginName: String,
    val official: Boolean,
    val streaming: Boolean,
    val eligible: Boolean = true,
    val description: String = "",
    @kotlinx.serialization.Transient val missingPermissions: List<PluginPermission> = emptyList(),
)

/**
 * 插件 UI 动作执行回调结果（由宿主 Compose 层或独立 WebView 处理）。
 */
@Serializable
data class PluginUiActionResult(
    val handled: Boolean = true,
    val insertText: String? = null,
    val toast: String? = null,
    val openPluginId: String? = null,
    val openPage: String? = null,
    val data: JsonElement? = null,
)
