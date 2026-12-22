package app.tellev.core.wechat

import app.tellev.core.extension.ExtensionSettingsStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** API source for phone-side generation. */
const val WX_API_MAIN = "main"
const val WX_API_CUSTOM = "custom"

/** WeChat page theme: [WX_WX_THEME_FOLLOW_APP] skins the page with the app's accent color. */
const val WX_WX_THEME_FOLLOW_APP = "follow_app"
/** WeChat page theme: the stock light WeChat look (official green), regardless of app theme. */
const val WX_WX_THEME_CLASSIC = "classic"
/** WeChat page theme: the stock dark WeChat look (official green on near-black). */
const val WX_WX_THEME_NIGHT = "night"

/** 联系人头像提示词的写法：自然语言中文描述。 */
const val WX_AVATAR_FORMAT_ZH = "zh"
/** 联系人头像提示词的写法：自然语言英文描述。 */
const val WX_AVATAR_FORMAT_EN = "en"
/** 联系人头像提示词的写法：danbooru 风格英文标签（生图端最稳的写法，默认）。 */
const val WX_AVATAR_FORMAT_TAGS = "tags"

/** 全部头像提示词写法，按选择菜单里的顺序。 */
val WX_AVATAR_FORMATS: List<String> = listOf(WX_AVATAR_FORMAT_ZH, WX_AVATAR_FORMAT_EN, WX_AVATAR_FORMAT_TAGS)

/** [format] when it is one of [WX_AVATAR_FORMATS]; anything else（旧/损坏的设置）is the tags format. */
fun normalizeAvatarFormat(format: String?): String =
    if (format in WX_AVATAR_FORMATS) format!! else WX_AVATAR_FORMAT_TAGS

/**
 * Global WeChat module settings (app-wide, not per session), persisted in the extension settings
 * JSON under the `wechat` extension id. The prompt slots keep only the user's own prompts
 * ([promptPresets]), which one each slot has picked ([promptSelection]) and which content tier
 * its built-in text is read in ([promptTiers]): the built-in texts live in [WechatPromptKit],
 * so an update reaches every phone and never touches what the user wrote ([WechatPromptSlot],
 * [promptText]).
 */
@Serializable
data class WechatSettings(
    /** [WX_API_MAIN] = reuse the main chat provider; [WX_API_CUSTOM] = the fields below. */
    val apiMode: String = WX_API_MAIN,
    /** Legacy: a provider id from the main settings. Unused since the custom mode grew its own URL/key/model fields. */
    val customProviderId: String = "",
    /** 独立 API 的接口地址（Base URL，同主设置的自定义服务；/v1 拼接去重由适配器处理）。 */
    val customBaseUrl: String = "",
    /** 独立 API 的模型名。 */
    val customModel: String = "",
    /** 模型列表路径与对话接口路径：不同中转的拼接习惯不同，可改（同主设置的高级兼容字段）。 */
    val customModelsPath: String = "/v1/models",
    val customChatPath: String = "/v1/chat/completions",
    /** 用户自己的提示词，按槽位分组（[WechatPromptSlot.id] → 提示词）。内置默认不存这里。 */
    val promptPresets: Map<String, List<WechatPromptPreset>> = emptyMap(),
    /** 各槽位当前选用的提示词（[WechatPromptSlot.id] → 提示词 id）。没记录或指向不存在的 = 用内置默认。 */
    val promptSelection: Map<String, String> = emptyMap(),
    /**
     * 带档位的槽位（[WechatPromptSlot.tiered]）当前选用的内置版本（[WechatPromptSlot.id] →
     * [WX_TIERS] 之一）。没记录或不认识 = 文字版。
     */
    val promptTiers: Map<String, String> = emptyMap(),
    /**
     * 提示词设置页顶部「内容版本」单选最后选的版本（[WX_TIERS] 之一）。点它把四个带档位的
     * 槽位一起换成那一版；之后各槽位实际用的是哪个版本以 [promptTiers] 为准。
     */
    val contentTier: String = WX_TIER_TEXT,
    /**
     * 联系人头像提示词的写法（[WX_AVATAR_FORMATS] 之一）：AI 写出来的提示词是中文描述、
     * 英文描述还是 danbooru 标签。槽位本身的规则文案始终是中文，写法要求由请求组装时
     * 追加，切写法不动用户写过的提示词。
     */
    val avatarPromptFormat: String = WX_AVATAR_FORMAT_TAGS,
    /**
     * World books attached to the phone — legacy, app-wide. These now live per conversation
     * ([WechatSessionSettings]); the value here only seeds a conversation's phone the first
     * time it is opened, and nothing reads it afterwards.
     */
    val worldBookIds: List<String> = emptyList(),
    /** Character budget for the attached world books per request; 0 = unlimited. */
    val worldBookCharLimit: Int = 50000,
    /** Legacy app-wide entry exclusions (see [worldBookIds]); seeds [WechatSessionSettings] once. */
    val worldBookExcludedEntries: Map<String, List<String>> = emptyMap(),
    /** Carry recent story floors into phone requests as background context. */
    val includeStoryContext: Boolean = true,
    /** Legacy app-wide story floor count / filter (see [worldBookIds]); seeds the conversation once. */
    val storyContextFloors: Int = 10,
    val storyContextFilter: String = WX_STORY_FILTER_ALL,
    val storyContextFilterTags: String = "",
    /** How many recent window messages to include as chat history. */
    val historyMessageLimit: Int = 40,
    /** Generation sampling temperature for phone requests. */
    val temperature: Double = 0.7,
    /**
     * Max tokens for a phone reply. Reasoning models spend it on hidden reasoning first, so a
     * small value can leave the reply itself empty.
     */
    val maxTokens: Int = 20000,
    /** Most recent messages per conversation that go into the story's request with those rules. */
    val storyInjectMaxMessages: Int = 200,
    /** Most recent moments posts that go into the story's request (`{{wxMoments}}`). */
    val storyInjectMaxMoments: Int = 10,
    /**
     * True once the legacy app-wide world books / story filter have been handed to the first
     * conversation that needed them, so they do not leak into other characters' phones.
     */
    val legacySessionSettingsMigrated: Boolean = false,
    /**
     * WeChat page skin: [WX_WX_THEME_FOLLOW_APP] (brand color from the app accent, light/dark
     * tracks the app mode), [WX_WX_THEME_CLASSIC] (stock light WeChat) or [WX_WX_THEME_NIGHT]
     * (stock dark WeChat). Unknown values resolve to follow-app at read time.
     */
    val wxTheme: String = WX_WX_THEME_FOLLOW_APP,
)

/** Typed accessor over [ExtensionSettingsStore] for [WechatSettings] (media-gen store pattern). */
class WechatSettingsStore(private val settingsStore: ExtensionSettingsStore) {

    /** The stored settings, or the defaults when there is nothing stored or it fails to read. */
    suspend fun load(): WechatSettings = runCatching { loadStrict() }.getOrDefault(WechatSettings())

    internal suspend fun loadStrict(): WechatSettings {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val element = root[SETTINGS_KEY] ?: return WechatSettings()
        return json.decodeFromJsonElement(WechatSettings.serializer(), element.jsonObject)
    }

    suspend fun save(settings: WechatSettings) {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val merged = JsonObject(
            root.toMutableMap().apply {
                val old = root[SETTINGS_KEY]?.jsonObject.orEmpty()
                val next = json.encodeToJsonElement(WechatSettings.serializer(), settings).jsonObject
                put(SETTINGS_KEY, JsonObject(old + next))
            }
        )
        settingsStore.saveSettings(EXTENSION_ID, merged)
    }

    companion object {
        const val EXTENSION_ID = "wechat"
        const val SETTINGS_KEY = "settings"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
