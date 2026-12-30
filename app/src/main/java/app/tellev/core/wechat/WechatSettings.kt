package app.tellev.core.wechat

import kotlinx.coroutines.sync.withLock

import app.tellev.core.extension.ExtensionSettingsStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** API source for phone-side generation. */
const val WX_API_MAIN = "main"
const val WX_API_CUSTOM = "custom"

/**
 * 独立 API 支持多份配置：旧版的单一 url/模型/路径字段迁移为首个配置（固定 id），
 * 密钥也沿用旧 SecretStore id（见 [customApiSecretId]），升级不清密钥。
 */
const val WX_API_LEGACY_PROFILE_ID = "legacy"

/**
 * 独立 API 的一份配置（名称 + 接口地址/模型/两条路径）。密钥不进设置 json，
 * 按 [customApiSecretId] 存 SecretStore。
 */
@Serializable
data class WxCustomApiProfile(
    val id: String,
    /** 显示名，配置切换下拉里用；用户可改。 */
    val name: String,
    /** 接口地址（Base URL，同主设置的自定义服务；/v1 拼接去重由适配器处理）。 */
    val baseUrl: String = "",
    /** 模型名。 */
    val model: String = "",
    /** 模型列表路径与对话接口路径：不同中转的拼接习惯不同，可改。 */
    val modelsPath: String = "/v1/models",
    val chatPath: String = "/v1/chat/completions",
    /** 附加请求体（JSON 文本）：原样并入对话请求 body 末尾，可覆盖 temperature 等同名参数；空/非法则忽略。 */
    val extraBodyJson: String = "",
)

/** 独立 API 密钥的 SecretStore id：按配置分 id，旧版唯一密钥归入迁移出的首个配置。 */
fun customApiSecretId(profileId: String): String =
    if (profileId == WX_API_LEGACY_PROFILE_ID) WX_CUSTOM_API_KEY_SECRET_ID else "$WX_CUSTOM_API_KEY_SECRET_ID-$profileId"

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

/** 通话画面的时段设定（[WechatSettings.callDayNight]）：按微信全局时间算 / 固定白天 / 固定夜晚。 */
const val WX_CALL_DAYNIGHT_AUTO = "auto"
const val WX_CALL_DAYNIGHT_DAY = "day"
const val WX_CALL_DAYNIGHT_NIGHT = "night"

/** 全部画面时段选项。 */
val WX_CALL_DAYNIGHTS: List<String> = listOf(WX_CALL_DAYNIGHT_AUTO, WX_CALL_DAYNIGHT_DAY, WX_CALL_DAYNIGHT_NIGHT)

/** [value] when it is one of [WX_CALL_DAYNIGHTS]; anything else（旧/损坏的设置）is auto. */
fun normalizeCallDayNight(value: String?): String =
    if (value in WX_CALL_DAYNIGHTS) value!! else WX_CALL_DAYNIGHT_AUTO

// ---- 附近的人设置（V2 docs/WECHAT_NEARBY_V2_DESIGN.md §1 / §6）----

/** 附近的人性别：仅女性（默认）。 */
const val WX_NEARBY_GENDER_FEMALE_ONLY = "femaleOnly"
/** 附近的人性别：女多男少（女性约三分之二）。 */
const val WX_NEARBY_GENDER_FEMALE_LEAN = "femaleLean"
/** 附近的人性别：男多女少（男性约三分之二；V6 docs/WECHAT_NEARBY_V6_DESIGN.md §3.2）。 */
const val WX_NEARBY_GENDER_MALE_LEAN = "maleLean"
/** 附近的人性别：不限。 */
const val WX_NEARBY_GENDER_ANY = "any"

/** 全部附近的人性别选项，按设置菜单里的顺序（仅女性 · 女多男少 · 男多女少 · 不限）。 */
val WX_NEARBY_GENDER_MODES: List<String> = listOf(
    WX_NEARBY_GENDER_FEMALE_ONLY,
    WX_NEARBY_GENDER_FEMALE_LEAN,
    WX_NEARBY_GENDER_MALE_LEAN,
    WX_NEARBY_GENDER_ANY,
)

/** [mode] when it is one of [WX_NEARBY_GENDER_MODES]; anything else（旧/损坏的设置）is femaleOnly. */
fun normalizeNearbyGenderMode(mode: String?): String =
    if (mode in WX_NEARBY_GENDER_MODES) mode!! else WX_NEARBY_GENDER_FEMALE_ONLY

/**
 * 地图 / 附近的人模块 AI 调用的材料配置（V2 §2.4，2026-12-24 复核后修订）：总开关一组，
 * 各调用只取自己用得上的材料（§2.5）。世界书的「哪几本 / 全量还是关键词 / 字数上限」
 * 沿用微信世界书设置，不重复配置。联系人朋友圈已退出材料（AI 生成的朋友圈定位会外泄
 * 联系人行踪，且对定位无增量贡献）；聊天记录是熟人信息，生成 / 刷新陌生人用不上，默认关。
 */
@Serializable
data class WxModuleContextSettings(
    /** 角色卡背景。 */
    val character: Boolean = true,
    /** 世界书。 */
    val worldBook: Boolean = true,
    /** 正文最近剧情。 */
    val story: Boolean = true,
    /** 微信聊天记录（熟人信息，默认关）。 */
    val chats: Boolean = false,
    /** 每个会话取最近几条。 */
    val chatLimit: Int = 20,
    /** 只取几天内（微信时间）；-1 = 不限。 */
    val chatDays: Int = 3,
    /** 联系人档案（名字、关系、身份、住处；模块路径走瘦身行）。 */
    val contacts: Boolean = true,
    /** 已互动的附近的人档案。 */
    val nearby: Boolean = true,
    /** 同城动态（陌生人内容，生成 / 刷新陌生人正对口，默认开）。 */
    val feed: Boolean = true,
    /** 同城动态取最近几条。 */
    val feedLimit: Int = 30,
    /**
     * 注入行截断长度（字符数；0 = 不截）：【微信联系人】与【已互动的附近的人】两段**共用**
     * 这一个值，每行超长即截。模块路径联系人瘦身行 60~90 字、附近行更短，默认 240 富余。
     */
    val injectChars: Int = 240,
    /** 「我」的身份。 */
    val me: Boolean = true,
)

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
    /** [WX_API_MAIN] = reuse the main chat provider; [WX_API_CUSTOM] = 独立 API 配置列表。 */
    val apiMode: String = WX_API_MAIN,
    /** 独立 API 的多份配置（[WxCustomApiProfile]）；空列表时回退读旧字段。 */
    val customApiProfiles: List<WxCustomApiProfile> = emptyList(),
    /** 当前生效的配置 id；指向不存在的配置时回退列表第一份。 */
    val customActiveProfileId: String = "",
    /** Legacy: a provider id from the main settings. Unused since the custom mode grew its own URL/key/model fields. */
    val customProviderId: String = "",
    // ---- 旧版单配置字段：只在迁移前读取；API 设置页保存时镜像当前激活配置，保证降级可用。 ----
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
     * [WechatPromptSlot.tierChoices] 之一）。没记录或不认识 = 文字版；CALL 槽的旧存档由
     * [WechatSettingsStore] 的迁移按单聊档位补齐。
     */
    val promptTiers: Map<String, String> = emptyMap(),
    /**
     * 提示词设置页顶部「内容版本」单选最后选的版本（[WX_TIERS] 之一）。点它把四个带档位的
     * 槽位一起换成那一版；之后各槽位实际用的是哪个版本以 [promptTiers] 为准。
     */
    val contentTier: String = WX_TIER_TEXT,
    /**
     * 强力破限模式（预设模式）：开 = 微信聊天回复改走正文同款预设管线（DefaultPromptEngine）；
     * 关 = 与旧版请求完全一致。默认关。
     */
    val presetMode: Boolean = false,
    /** 强力破限模式选用的预设名（显示用）；空 = 未选择。 */
    val presetModePresetName: String = "",
    /**
     * 强力破限模式的 ST 预设 JSON 副本：从主预设库选择时拷贝一份存这里，请求时只用这份副
     * 本——主库后续改条目/删预设都不影响微信；条目开关也只改这份副本。
     */
    val presetModePresetJson: String = "",
    /**
     * 老存档一次性迁移标记：此前微信侧独立导入的预设已尝试写入主预设库（主库已有内容相同
     * 的预设则跳过）。标记后不再重复导入，用户删掉主库那份也不会被再导回来。
     */
    val presetModeLibraryMigrated: Boolean = false,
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
    /**
     * 「去除条目内的脚本」（2026-12-30 默认关，手机级，与 [worldBookCharLimit] 同级）：开 =
     * 世界书条目里嵌的脚本（EJS 等模板）不执行，发送前整段去掉只留文字
     * （[WechatPromptKit.stripWorldScripts]），微信各请求的世界书文字都走这一份；关 = 强力
     * 破限模式下把选中的条目改成常驻、整本书交给预设引擎按预设位置注入
     * （[WechatComms.worldBooksForEngine]），普通模式下脚本原文照发。
     * 选哪些条目一律由微信「世界书设置」决定，与本开关无关。
     */
    val worldBookStripScripts: Boolean = false,
    /** Legacy app-wide entry exclusions (see [worldBookIds]); seeds [WechatSessionSettings] once. */
    val worldBookExcludedEntries: Map<String, List<String>> = emptyMap(),
    /** Legacy app-wide extra picks (see [worldBookIds]); seeds [WechatSessionSettings] once. */
    val worldBookExtraEntries: Map<String, List<String>> = emptyMap(),
    /** 勾了就全注入；false = 关键词条目扫正文楼层命中才注入（会话级字段镜像，见 [WechatSessionSettings]，默认关）。 */
    val worldBookAlwaysInject: Boolean = false,
    /** Carry recent story floors into phone requests as background context. */
    val includeStoryContext: Boolean = true,
    /** Legacy app-wide story floor count / filter (see [worldBookIds]); seeds the conversation once. */
    val storyContextFloors: Int = 10,
    val storyContextFilter: String = WX_STORY_FILTER_ALL,
    val storyContextFilterTags: String = "",
    /** How many recent window messages to include as private chat history (reply and proxy send alike). */
    val historyMessageLimit: Int = 200,
    /**
     * 聊天记录 / 朋友圈里最近多少条图片 / 视频的提示词全文进请求（[WechatPromptKit.mediaHistoryText]）：
     * 更早的只保留提示词开头一小段（提示词动辄上千字，全文全带会吃掉大量 token）。
     * 仅在 [mediaPromptFullEnabled] 开着时生效；默认 3，范围 1–50。
     */
    val mediaPromptFullCount: Int = 3,
    /**
     * 「只保留最近几条完整提示词」开关：true = 按 [mediaPromptFullCount] 截断（最近 N 条全文、
     * 更早的只留开头一小段）；false = 不限制、全部全文进请求。默认开。
     */
    val mediaPromptFullEnabled: Boolean = true,
    /**
     * 群聊窗口的聊天历史条数（群聊回复与 AI 代发共用）。此前与私聊共用 [historyMessageLimit]，
     * 本版拆开各管各的；旧存档里没有这个字段，读出来落默认值。
     */
    val groupHistoryMessageLimit: Int = 200,
    /**
     * 朋友圈请求注入聊天记录的时间窗口（距微信当前时间往回看）：天数，-1 = 不限时间。
     * 与 [momentsHistoryHours] 合成一个窗口；只影响朋友圈刷新 / 互动，聊天回复不受它管。
     */
    val momentsHistoryDays: Int = 1,
    /** 朋友圈请求注入聊天记录的时间窗口的小时部分（0–23），配合 [momentsHistoryDays]。 */
    val momentsHistoryHours: Int = 0,
    /** 朋友圈请求每个窗口注入的最大记录条数（时间过滤先做，超出留最新的）。 */
    val momentsHistoryMaxPerChat: Int = 100,
    /**
     * 私聊请求里 TA 所在群聊注入的每群记录条数（[WechatPromptKit.peerGroupHistoryText]）；
     * 0 = 私聊不带群聊记录。
     */
    val peerGroupHistoryLimit: Int = 200,
    /** 私聊请求最多注入 TA 所在的群数（按最近一条消息时间取最近的）。 */
    val peerGroupHistoryMaxChats: Int = 10,
    /** 私聊请求里群聊记录的总字符预算，超出先丢最久没动静的整群；0 = 不限。 */
    val peerGroupHistoryCharBudget: Int = 60000,
    /**
     * 私聊请求里 TA 所在群聊记录的时间窗口（距微信当前时间往回看）：天数，-1 = 不限时间，
     * 与 [momentsHistoryDays] 同款语义；只影响聊天回复 / 分析请求，正文注入不受它管。
     */
    val peerGroupHistoryDays: Int = 2,
    /** 私聊里群聊记录时间窗口的小时部分（0–23），配合 [peerGroupHistoryDays]。 */
    val peerGroupHistoryHours: Int = 0,
    /**
     * 群聊请求里「群成员与用户的私聊记录」（[WechatPromptKit.groupMemberPrivateHistoryText]）
     * 每个私聊注入的条数；0 = 群聊不带这块。群聊里大多是 NPC，成员们私下和用户聊过什么、
     * 群里发生的事在私聊里被提起过没有，群窗口没有这些就对不上话。
     */
    val groupMemberPrivateLimit: Int = 150,
    /** 群成员私聊记录的时间窗口（距微信当前时间往回看）：天数，-1 = 不限时间。 */
    val groupMemberPrivateDays: Int = 2,
    /** 群成员私聊记录时间窗口的小时部分（0–23），配合 [groupMemberPrivateDays]。 */
    val groupMemberPrivateHours: Int = 0,
    /** Generation sampling temperature for phone requests. */
    val temperature: Double = 0.7,
    /** Sampling top_p for phone requests; null = 不发送（留空走服务端默认）。 */
    val topP: Double? = null,
    /**
     * Max tokens for a phone reply. Reasoning models spend it on hidden reasoning first, so a
     * small value can leave the reply itself empty.
     */
    val maxTokens: Int = 20000,
    /** Most recent messages per private conversation that go into the story's request with those rules. */
    val storyInjectMaxMessages: Int = 200,
    /** 正文注入里群聊窗口的同款上限；此前与私聊共用 [storyInjectMaxMessages]，本版拆开，旧存档落默认值。 */
    val storyInjectMaxGroupMessages: Int = 200,
    /** Most recent moments posts that go into the story's request (`{{wxMoments}}`). */
    val storyInjectMaxMoments: Int = 10,
    /**
     * 微信 → 正文 注入的聊天记录和朋友圈时间窗口：距微信当前时间往回看的天数，-1 = 不限时间。
     * 先按时间过滤，再按上面三个条数截断；私聊、群聊、朋友圈共用。
     */
    val storyInjectDays: Int = 3,
    /** 时间窗口的小时部分（0–23），配合 [storyInjectDays]。 */
    val storyInjectHours: Int = 0,
    /**
     * 微信 → 正文 注入的联系人行截断长度（{{wxContacts}} 每行总长，字符数；0 = 不截）。
     * 统一档案压缩行一般 130~180 字，默认 200 能完整放下；调小 = 标题式头衔。
     */
    val storyContactChars: Int = 200,
    /**
     * 「微信内容贴近回复注入」（默认关）：关 = 微信内容走世界书条目（现状不变）；开 =
     * 条目不再渲染，聊天记录 / 朋友圈大块改作独立 system 消息贴在请求末尾（时间标签之前），
     * squash 折叠折不到，正文必然读到——正文总不看微信内容时打开这个。
     */
    val storyTailInject: Boolean = false,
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
    // ---- 关系分析（攻略进度）----
    /** 自动分析模式：[WX_REL_AUTO_MANUAL] 只手动；[WX_REL_AUTO_FLOORS] 正文每新增 N 层重跑已分析过的联系人。 */
    val relAutoMode: String = WX_REL_AUTO_MANUAL,
    /** [WX_REL_AUTO_FLOORS] 模式下的层数阈值。 */
    val relAutoFloors: Int = 20,
    /** 分析请求注入的单聊记录条数（[WechatRelationshipOps.CHAT_MESSAGE_LIMIT] 的可调版）。 */
    val relChatLimit: Int = 300,
    /** 分析请求里 TA 所在的每个群注入的记录条数。 */
    val relGroupLimit: Int = 200,
    /** 分析请求注入的朋友圈足迹条数。 */
    val relMomentsLimit: Int = 20,
    /** 分析请求的温度：直接用它，不再钳聊天温度。 */
    val relTemperature: Double = 0.6,
    /** 纪念日全量替换：关 = 注入已知列表、AI 只补增量（默认）；开 = 不注入、AI 输出全部并替换。 */
    val relMilestoneFullReplace: Boolean = false,
    /** 总览过滤男性：开（默认）= 男性联系人不进总览列表，顶部统计也不计入；关 = 全部展示。 */
    val relFilterMale: Boolean = true,
    /**
     * 回复落地后自动收起聊天窗口的计时条：开（默认）= 与旧版一致，回复一到计时条照旧消失；
     * 关 = 计时条定格显示这轮总耗时，用户在窗口里的第一次触碰（点、滑、打字）才碰掉。
     */
    val autoHideReplyTimer: Boolean = true,
    /**
     * 主动敲门频率：每个刷新段**至少**有几人来敲门（0~3 可配，0 = 不保证）。
     * AI 没写够时由 [WechatGreetingOps.ensureMinimumKnocks] 用档案本地补一条。
     * 读取时一律经 [WechatGreetingOps.clampKnocksPerSegment] 钳进合法范围；默认 1。
     */
    val knockMinPerSegment: Int = WechatGreetingOps.MIN_KNOCKS_PER_SEGMENT,
    // ---- 通话互动增强（docs/WECHAT_VIDEO_CALL_DESIGN.md §8）----
    /**
     * 通话动作条的自定义动作列表（[WxCallAction]）；null = 用内置默认（[WechatCallActions.builtin]）。
     * 「恢复默认」写回 null。
     */
    val callActions: List<WxCallAction>? = null,
    /** AI 话题卡开关：回复顺风车带 3 条「你接下来可以说的话」，点选填进输入框。 */
    val callTopicCards: Boolean = true,
    /** 聊天窗口的 AI 话题卡开关（正式聊 + 陌生人临时会话共用；⋯ 菜单切换）。 */
    val chatTopicCards: Boolean = false,
    /** 通话画面的时段（[WX_CALL_DAYNIGHTS] 之一）：auto 按微信全局时间，day / night 固定。 */
    val callDayNight: String = WX_CALL_DAYNIGHT_AUTO,
    /**
     * 通话页是否展示透视眼睛开关（⋯ 菜单，2026-12-21 修正轮：原「透视画面」全局开关已
     * 并入眼睛——眼睛点亮后一直生效，直到用户手动关掉，菜单项只剩显隐）。
     * 关 = 输入框旁不展示眼睛，透视功能整体不可用。
     */
    val callXray: Boolean = true,
    /**
     * 通话页界面风格（2026-12-22）：false（默认）= 旧浅色磨砂气泡；true = 深色界面
     * （上下渐变加深、深色半透明气泡、对话区限高 40% + 顶部渐隐）。
     */
    val callDarkUi: Boolean = false,
    // ---- 地图 / 附近的人（V2 docs/WECHAT_NEARBY_V2_DESIGN.md §1）----
    /**
     * 附近的人性别（[WX_NEARBY_GENDER_MODES] 之一）：批量生成的性别要求 + 敲门候选过滤
     * （仅女性模式下的男性不进候选）。世界书角色不受影响，仅女性模式下不进敲门候选。
     */
    val nearbyGenderMode: String = WX_NEARBY_GENDER_FEMALE_ONLY,
    /**
     * 附近的人年龄下限（岁，V6 docs/WECHAT_NEARBY_V6_DESIGN.md §3.3）：0 = 不限。
     * 只写进批量生成提示词，不做硬过滤；min > max 由设置页保存时对调。
     */
    val nearbyAgeMin: Int = 0,
    /** 附近的人年龄上限（岁）；0 = 不限。同上只进提示词。 */
    val nearbyAgeMax: Int = 0,
    /** 人群构成开关（保留字段兼容旧存档；干净版不读取、无 UI 入口）。 */
    val nearbyEdgePeople: Boolean = true,
    /**
     * 附近的人刷新串行（2026-12-25，默认开）：开 = 「刷新随机陌生人」先创建人、落库后再刷心情，
     * 「刷新世界书陌生人」先扫世界书再刷心情——同一时刻只有一个 LLM 请求在跑，且心情刷新
     * 看得到刚建的人；关 = 两路请求并发（旧默认）。入口：附近的人页右上角 ⋯ 菜单。
     */
    val nearbySerialRefresh: Boolean = true,
    /**
     * 地图类 AI 调用（初始化 / 全量重生成 / 增量）的材料配置（[WxModuleContextSettings]）：
     * 地图页 ⋯ 菜单「上下文注入设置」编辑。聊天记录默认关——地图初始化时手机上基本没有
     * 聊天内容，全量重生成的地名线索主要在正文与档案里。
     */
    val mapContext: WxModuleContextSettings = WxModuleContextSettings(),
    /**
     * 附近的人「生成新人」（换一批 / 首推 / 用户点题）调用的材料配置：单独一组。
     * 入口在附近的人页右上角 ⋯ 菜单（2026-12-25 从「我」页迁来）。
     */
    val nearbyContext: WxModuleContextSettings = WxModuleContextSettings(),
    /**
     * 附近的人「刷新心情」调用的材料配置（2026-12-25 拆分）：刷新范围含已转正联系人，
     * 聊天记录默认开——他们的心情要跟着和用户的微信聊天走，每会话默认取最近 100 条
     * （2026-12-28 用户拍板，旧默认 20）；世界书默认关——被刷新者的档案已带世界观烙印。
     * 联系人名单段 / 附近名单段 / 单行截断不是这个调用的材料（转正联系人在刷新名单里
     * 自带瘦身档案），设置页不显示这三节。
     */
    val refreshContext: WxModuleContextSettings =
        WxModuleContextSettings(chats = true, worldBook = false, chatLimit = 100),
    /**
     * 同城动态类调用（刷新动态 / 活动召集 / 评论回复，2026-12-25 拍板 #5）的材料配置：
     * 默认 聊天记录关——动态是公开墙，不默认把私密聊天外泄上去（转正联系人发帖想呼应聊天
     * 由用户自己开）。联系人名单 / 附近名单两节不在这个调用的材料里（可发帖的人名单是
     * 任务输入恒注），设置页不显示。入口在附近的人页右上角 ⋯ 菜单。
     */
    val feedContext: WxModuleContextSettings = WxModuleContextSettings(),
    /**
     * 活动群类调用（建群开场 / 去现场偶遇开场，2026-12-25 拍板 #10）的材料配置：
     * 聊天记录（群成员与用户的私聊）开、同城动态开（活动出自哪条帖）、我关——
     * 【基本信息】已有昵称与描述，开了额外带正文 persona。活动信息 / 群成员档案两节
     * 恒注、不走配置。入口同在附近的人页 ⋯ 菜单。
     */
    val activityGroupContext: WxModuleContextSettings = WxModuleContextSettings(chats = true, me = false),
    /**
     * 微信「剧情分支」模块上下文设置（2026-12-26）：创建分支时的材料快照口径（聊天记录默认开，
     * 按天数/条数截取）与分支总结任务读取的配置组。按模块拆开惯例单独一组，入口在剧情分支
     * 创建页 / 列表页。
     */
    val branchContext: WxModuleContextSettings = WxModuleContextSettings(chats = true),
    /**
     * 一次性迁移标记（2026-12-24 复核）：附近通道首版默认值全开（含聊天记录）且随设置落盘，
     * 数据类默认值改了也救不回已存档的 true——首读时把 nearbyContext.chats 纠回 false。
     */
    val nearbyCtxDefaultsMigrated: Boolean = false,
    /**
     * 一次性迁移标记（2026-12-28）：[refreshContext] 聊天记录条数旧默认 20 已随设置落盘，
     * 数据类默认改成 100 也救不回已存档——首读时把 refreshContext.chatLimit 抬到 100。
     */
    val refreshChatLimitMigrated: Boolean = false,
) {
    /**
     * 请求组装用的有效条数：开关关着 = 0（不截断、全部全文）。
     * 调用方一律用这个，而不是直接读 [mediaPromptFullCount]。
     */
    val effectiveMediaPromptFullCount: Int
        get() = if (mediaPromptFullEnabled) mediaPromptFullCount else 0
}

/** Typed accessor over [ExtensionSettingsStore] for [WechatSettings] (media-gen store pattern). */
class WechatSettingsStore(private val settingsStore: ExtensionSettingsStore) {

    /** The stored settings, or the defaults when there is nothing stored or it fails to read. */
    suspend fun load(): WechatSettings = try {
        loadForEdit()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A failed read must not silently send a private phone request to the main API.
        WechatSettings(apiMode = WX_API_CUSTOM)
    }

    internal suspend fun loadForEdit(): WechatSettings =
        decode(settingsStore.getSettings(EXTENSION_ID))

    private fun decode(root: JsonObject): WechatSettings {
        val element = root[SETTINGS_KEY] ?: return WechatSettings()
        return migrateCallPromptTier(migrateLegacyCustomApi(json.decodeFromJsonElement(
            WechatSettings.serializer(),
            migrateRefreshChatLimit(
                migrateLegacyMediaPromptLimit(migrateLegacyInjectLimits(migrateNearbyCtxDefaults(element.jsonObject))),
            ),
        )))
    }

    /**
     * 「视频通话提示词」槽位分档位之前不存在 call 的档位记录：旧存档里没有这一项的，按当前
     * 单聊档位补上（生图版 → 生图版，其余 → 文字版）。补过之后按普通档位记录走，用户后续
     * 自己改这格的档位照存；没迁移的话 normalizeTier 的默认文字版会把老生图版用户的通话
     * 提示词悄悄换成无画面版。
     */
    private fun migrateCallPromptTier(settings: WechatSettings): WechatSettings {
        val callId = WechatPromptSlot.CALL.id
        // 没有选过任何档位的存档按默认文字版读，无需写死一条 call 记录。
        if (settings.promptTiers.isEmpty() || callId in settings.promptTiers) return settings
        val tier = if (settings.slotTier(WechatPromptSlot.SINGLE) == WX_TIER_IMAGE) WX_TIER_IMAGE else WX_TIER_TEXT
        return settings.copy(promptTiers = settings.promptTiers + (callId to tier))
    }

    /**
     * 旧版单配置（url/模型/路径 + 唯一密钥）→ 首份 [WxCustomApiProfile]（id 固定
     * [WX_API_LEGACY_PROFILE_ID]，密钥 id 沿用旧值，见 [customApiSecretId]）。
     * 已有配置列表则不再动；旧字段本身原样保留，不删。
     */
    private fun migrateLegacyCustomApi(settings: WechatSettings): WechatSettings {
        if (settings.customApiProfiles.isNotEmpty()) return settings
        if (settings.customBaseUrl.isBlank() && settings.customModel.isBlank()) return settings
        return settings.copy(
            customApiProfiles = listOf(WxCustomApiProfile(
                id = WX_API_LEGACY_PROFILE_ID,
                name = settings.customModel.trim().ifBlank { settings.customBaseUrl.trim() },
                baseUrl = settings.customBaseUrl,
                model = settings.customModel,
                modelsPath = settings.customModelsPath,
                chatPath = settings.customChatPath,
            )),
            customActiveProfileId = WX_API_LEGACY_PROFILE_ID,
        )
    }

    /**
     * 聊天窗口注入条数在可配置之前一直存着旧默认 40（encodeDefaults 把默认值也落盘）：
     * 存档里还没有朋友圈时间范围字段（本版才写入的）说明这份存档出自旧版，把 40 一次性
     * 抬到新默认 200。此后用户在新 UI 里自己存 40 不受影响——那时时间范围字段已在盘上。
     * 群聊记录的同款迁移：每群条数旧默认 100 存盘的，在时间窗字段出现前一次性抬到 200。
     */
    private fun migrateLegacyInjectLimits(obj: JsonObject): JsonObject {
        var out = obj
        if ("momentsHistoryDays" !in out &&
            out["historyMessageLimit"] is JsonPrimitive &&
            (out["historyMessageLimit"] as JsonPrimitive).content == "40"
        ) {
            out = JsonObject(out.toMutableMap().apply { put("historyMessageLimit", JsonPrimitive(200)) })
        }
        if ("peerGroupHistoryDays" !in out &&
            out["peerGroupHistoryLimit"] is JsonPrimitive &&
            (out["peerGroupHistoryLimit"] as JsonPrimitive).content == "100"
        ) {
            out = JsonObject(out.toMutableMap().apply { put("peerGroupHistoryLimit", JsonPrimitive(200)) })
        }
        return out
    }

    /**
     * 旧版「历史图片 / 视频提示词」只有一个数字：0 = 不限制（全部全文）。新版拆成开关 +
     * 条数，存档里还没有开关字段且条数是 0 的，迁移成「开关关、条数回到默认 3」；
     * 条数 1–50 的原样保留、开关默认开。
     */
    private fun migrateLegacyMediaPromptLimit(obj: JsonObject): JsonObject {
        if ("mediaPromptFullEnabled" in obj) return obj
        val count = obj["mediaPromptFullCount"] as? JsonPrimitive ?: return obj
        if (count.content != "0") return obj
        return JsonObject(obj.toMutableMap().apply {
            put("mediaPromptFullCount", JsonPrimitive(3))
            put("mediaPromptFullEnabled", JsonPrimitive(false))
        })
    }

    /**
     * 附近通道材料默认值迁移（2026-12-24 复核）：首版 [WxModuleContextSettings] 全开且
     * encodeDefaults 把 nearbyContext.chats=true 落了盘，数据类默认改了也救不回已存档。
     * 在 JSON 层做（同 [migrateLegacyInjectLimits] 的版本标记法）：旧档没有
     * `nearbyCtxDefaultsMigrated` 键（字段那时不存在）→ 把 nearbyContext.chats 纠回 false
     * 并写标记；新存档的键永远在盘上（encodeDefaults），不再被动——用户后来自己开的
     * true 不动。联系人朋友圈材料同版退出，字段已删、按未知键忽略，无需纠。
     */
    private fun migrateNearbyCtxDefaults(obj: JsonObject): JsonObject {
        if ("nearbyCtxDefaultsMigrated" in obj) return obj
        val ctx = obj["nearbyContext"] as? JsonObject ?: return obj
        val chats = ctx["chats"] as? JsonPrimitive ?: return obj
        if (chats.content != "true") return obj
        return JsonObject(obj.toMutableMap().apply {
            put("nearbyContext", JsonObject(ctx.toMutableMap().apply { put("chats", JsonPrimitive(false)) }))
            put("nearbyCtxDefaultsMigrated", JsonPrimitive(true))
        })
    }

    /**
     * 「刷新心情」聊天记录条数默认值迁移（2026-12-28）：旧默认 20 随设置落了盘，数据类
     * 默认改成 100 也救不回已存档。在 JSON 层做（同 [migrateNearbyCtxDefaults] 的版本标记法）：
     * 旧档没有 `refreshChatLimitMigrated` 键且 refreshContext.chatLimit == 20 → 抬到 100
     * 并写标记；新存档的键永远在盘上，用户之后自己改回 20 不受影响。
     */
    private fun migrateRefreshChatLimit(obj: JsonObject): JsonObject {
        if ("refreshChatLimitMigrated" in obj) return obj
        val ctx = obj["refreshContext"] as? JsonObject ?: return obj
        val limit = ctx["chatLimit"] as? JsonPrimitive ?: return obj
        if (limit.content != "20") return obj
        return JsonObject(obj.toMutableMap().apply {
            put("refreshContext", JsonObject(ctx.toMutableMap().apply { put("chatLimit", JsonPrimitive(100)) }))
            put("refreshChatLimitMigrated", JsonPrimitive(true))
        })
    }

    private val editLock = kotlinx.coroutines.sync.Mutex()
    private val updates = kotlinx.coroutines.flow.MutableSharedFlow<WechatSettings>(
        extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    internal val changes: kotlinx.coroutines.flow.SharedFlow<WechatSettings> get() = updates

    suspend fun save(settings: WechatSettings) = editLock.withLock { persist(settings) }

    internal suspend fun edit(
        credentials: WechatApiCredentials? = null,
        editedKeys: Map<String, String> = emptyMap(),
        transform: suspend (WechatSettings) -> WechatSettings,
    ): WechatSettings = editLock.withLock {
        val current = loadForEdit()
        val next = transform(current)
        if (credentials != null && (current.customApiProfiles != next.customApiProfiles || editedKeys.isNotEmpty())) {
            credentials.saveEdits(current.customApiProfiles, next.customApiProfiles, editedKeys) {
                if (next != current) persist(next)
            }
        } else if (next != current) persist(next)
        next
    }

    private suspend fun persist(settings: WechatSettings) {
        val root = settingsStore.getSettings(EXTENSION_ID)
        // Never overwrite a malformed settings payload with fallback defaults.
        decode(root)
        val merged = JsonObject(
            root.toMutableMap().apply {
                val old = root[SETTINGS_KEY]?.jsonObject.orEmpty()
                val next = json.encodeToJsonElement(WechatSettings.serializer(), settings).jsonObject
                put(SETTINGS_KEY, JsonObject(old + next))
            }
        )
        settingsStore.saveSettings(EXTENSION_ID, merged)
        updates.tryEmit(settings)
    }

    companion object {
        const val EXTENSION_ID = "wechat"
        const val SETTINGS_KEY = "settings"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
