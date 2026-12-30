package app.tellev.core.wechat

import kotlinx.serialization.Serializable

/**
 * WeChat module data model (native WeChat-like phone, original design — no third-party plugin
 * code). Persisted per chat session as one JSON document under `<root>/wechat/<sessionId>.json`;
 * media files live under `user/images/` and only their relative paths are stored here.
 */

/** Contact gender values. */
const val WX_GENDER_UNKNOWN = "unknown"
const val WX_GENDER_MALE = "male"
const val WX_GENDER_FEMALE = "female"

/** Chat types. */
const val WX_CHAT_SINGLE = "single"
const val WX_CHAT_GROUP = "group"

/** Story-floor filters for [WechatSettings.storyContextFilter]. */
const val WX_STORY_FILTER_ALL = "all"
const val WX_STORY_FILTER_INSIDE = "inside"
const val WX_STORY_FILTER_OUTSIDE = "outside"

/** Message types. Text messages carry the raw content; media messages keep [WxMessage.text] as
 *  the original prompt tag so the model context keeps seeing it (media-auto-gen parity).
 *  Voice: [WxMessage.text] is what was said. Red packet / transfer / location: the payload
 *  sits in [WxMessage.amount] / [WxMessage.note] / [WxMessage.targetName]. Quote: a text reply
 *  carrying [WxMessage.quoteText]. */
const val WX_MSG_TEXT = "text"
const val WX_MSG_IMAGE = "image"
const val WX_MSG_VIDEO = "video"
const val WX_MSG_SYSTEM = "system"
const val WX_MSG_VOICE = "voice"
const val WX_MSG_REDPACKET = "redpacket"
const val WX_MSG_TRANSFER = "transfer"
const val WX_MSG_LOCATION = "location"
const val WX_MSG_QUOTE = "quote"

/** 视频通话的主叫方向（[WxVideoCall.direction]）。 */
const val WX_CALL_DIRECTION_OUT = "out"
const val WX_CALL_DIRECTION_IN = "in"

/** 通话场景的行标注（历史注入 / 预设模式楼层还原时给 [WxMessage.callId] 消息用的标签）。 */
const val WX_CALL_HISTORY_TAG = "[视频通话·语音]"
const val WX_CALL_FRAME_HISTORY_TAG = "[视频通话·画面]"
const val WX_CALL_ACT_HISTORY_TAG = "[视频通话·动作]"
const val WX_CALL_PROP_HISTORY_TAG = "[视频通话·道具]"

/**
 * 通话动作的内置 id（[WxMessage.act]，[WechatSettings.callActions] 为 null 时的默认动作）。
 * act 标的是「玩家在通话里做的动作」：消息本身仍是 text（text 是进上下文的动作句），
 * id 只给 UI（渲染成动作胶囊）与提示词侧说明用。互动型的戳一戳 / 爱心已归入道具
 * （[WxCallProps]，2026-12-21 修正轮），不再是动作 id。
 */
const val WX_CALL_ACT_CLOSEUP = "closeup"
const val WX_CALL_ACT_SILENT = "silent"

/**
 * 通话内的设备状态动作（2026-12-21 通话三期）：闭麦是唯一真开关（开着禁发台词），
 * 后置 / 截屏 / 遮挡全是纯提示词仿真——只让 AI 以为发生并做出反应。act 消息的
 * [WxMessage.text] 是进上下文的句子（用真实昵称写明谁关了麦，不用你我指代）。
 */
const val WX_CALL_ACT_MIC_OFF = "mic-off"
const val WX_CALL_ACT_MIC_ON = "mic-on"
const val WX_CALL_ACT_CAM_REAR = "cam-rear"
const val WX_CALL_ACT_CAM_FRONT = "cam-front"
const val WX_CALL_ACT_SCREENSHOT = "screenshot"
const val WX_CALL_ACT_COVER_ON = "cover-on"
const val WX_CALL_ACT_COVER_OFF = "cover-off"

/** `[视频通话·动作]` 纯动作行（只许 {{user}} 发；AI 误输出时兜底解析成此 id，胶囊按 [WxMessage.text] 原文渲染）。 */
const val WX_CALL_ACT_LINE = "act"

/** AI / 用户输出的 `[视频通话·道具]` 行：act = [WX_CALL_ACT_PROP_PREFIX] + 道具 id。 */
const val WX_CALL_ACT_PROP_PREFIX = "prop:"

/**
 * Actions on a red packet / transfer ([WxMessage.actionState]); "" = not acted on yet.
 * 写回这个字段的两个来源：用户点气泡（对方发来的），或模型回复里的动作行（我发出去的，
 * 模型按场景判断要不要领——见 [WechatReplyParser] 的动作行协议）。
 */
const val WX_ACTION_CLAIMED = "claimed"
const val WX_ACTION_ACCEPTED = "accepted"
const val WX_ACTION_RETURNED = "returned"

/**
 * 视频通话的动作行（[WechatReplyParser] 解析，不产生消息）：
 *  - [WX_ACTION_HANG_UP]（`[挂断]`）：通话场景的回复置通话结束标记；
 *  - [WX_ACTION_VIDEO_CALL]（`[视频来电]`）：正文回复置「待处理来电」标记，调用方写
 *    [WechatData.pendingVideoCall]。
 */
const val WX_ACTION_HANG_UP = "hangup"
const val WX_ACTION_VIDEO_CALL = "videoCall"

/**
 * 拼手气红包的一次领取记录（[WxMessage.claims]）。群聊红包（不管谁发）在落库瞬间由
 * 系统按微信拼手气算法随机拆好 [WxMessage.shares]，模型回复动作行决定群成员谁抢
 * （按先后依次对应剩余份额），「我」点红包也领一份（[WX_ME]），抢到的份额在这里落名。
 */
@Serializable
data class WxPacketClaim(
    /** 抢到的联系人 id（解析不出名字时为空，[name] 兜底展示）。 */
    val contactId: String = "",
    /** 领取时的展示名（模型写的名字原样留档）。 */
    val name: String,
    /** 抢到的金额（分），来自预分配份额，不是模型给的。 */
    val cents: Long,
)

/** Ledger direction of [WxWalletHistory]. */
const val WX_WALLET_IN = "in"
const val WX_WALLET_OUT = "out"

/**
 * The declare block in front of a picture / video: the model's one-sentence Chinese summary
 * of what the media shows, written `[img_Declare]…[/img_Declare]` right before the
 * `[image]…[/image]` tag (same notation as the story chat, see MediaTagScanner).
 */
const val WX_DECLARE_IMAGE = "[img_Declare]"
const val WX_DECLARE_VIDEO = "[video_Declare]"

/** The declare block's opening tag for a `WX_MSG_IMAGE` / `WX_MSG_VIDEO` item. */
fun declareOpenTag(type: String): String = if (type == WX_MSG_VIDEO) WX_DECLARE_VIDEO else WX_DECLARE_IMAGE

/** The declare block's closing tag for a `WX_MSG_IMAGE` / `WX_MSG_VIDEO` item. */
fun declareCloseTag(type: String): String = if (type == WX_MSG_VIDEO) "[/video_Declare]" else "[/img_Declare]"

/** Media delivery states for [WxMessage.mediaStatus]. */
const val WX_MEDIA_PENDING = "pending"
const val WX_MEDIA_GENERATING = "generating"
const val WX_MEDIA_DONE = "done"
const val WX_MEDIA_ERROR = "error"

/**
 * 用户在媒体库里物理删除的媒体：引用位置还在，但显示「已删除」且不可重试——
 * 重试会重新生成，等于没删。文件已从磁盘移走。
 */
const val WX_MEDIA_DELETED = "deleted"

/** Sender id used for the user's own messages. */
const val WX_ME = "me"

@Serializable
data class WxContact(
    val id: String,
    /** Display name (WeChat shows the remark when set). */
    val nickname: String,
    /** User-assigned remark; wins over [nickname] in lists. */
    val remark: String = "",
    val gender: String = WX_GENDER_UNKNOWN,
    /**
     * 人群底色字段（保留兼容旧存档；不参与生成提示词与界面展示）。
     * 转正 / 同名关联时取附近档案的值（附近档案是统一档案的权威）。
     */
    val shade: String = WX_SHADE_NONE,
    /** Relationship description fed to the model as persona context. */
    val relation: String = "",
    /** Free-form persona description fed to the model. */
    val persona: String = "",
    /** Avatar path relative to the data root; blank = initials fallback. */
    val avatarPath: String = "",
    /** Linked app character card id; when set, the card file doubles as the avatar. */
    val characterId: String = "",
    /**
     * AI 头像的提示词（「角色特征提示词」栏）：头像批量/单发生成时写在这里，用户可改，
     * 重新生成按它出图。空 = 还没生成过。
     */
    val avatarPrompt: String = "",
    /**
     * AI 头像的原图（裁剪前）路径，相对数据根；点头像可拿它重新裁剪。空 = 头像不是
     * AI 生成的（上传或角色卡），没有原图可裁。
     */
    val avatarOriginalPath: String = "",
    /**
     * 头像构图轮换指针：每为这个联系人生成一次头像就 +1，出图提示词按它取下一个
     * 机位（正面/侧面 × 近景/半身循环），连续重新生成能轮着挑构图。
     */
    val avatarPoseIndex: Int = 0,
    val blocked: Boolean = false,
    /** "manual" | "ai" */
    val source: String = "manual",
    /**
     * 绑定的 TTS 音色文件名（App 设置 → TTS 语音 连接后获取的 voices 之一，如「软糯萝莉.wav」）；
     * 空 = 未绑定，该联系人的语音消息 / 通话台词不显示语音播放入口。
     */
    val ttsVoice: String = "",
    /**
     * 联系人语音设置里上次的试听文本（联系人级缓存按 联系人+音色+文本 命中）；空 = 用默认试听句。
     */
    val ttsPreviewText: String = "",
    /**
     * 该联系人独立的 VoxCPM2 风格贴合强度（cfg_value，[0,5]）；null = 跟随 App 设置的全局值。
     * 只在 VoxCPM2 引擎下参与合成与缓存 key。
     */
    val ttsCfg: Double? = null,
    /**
     * 该联系人独立的 VoxCPM2 合成精细度（inference_timesteps，[1,20]）；null = 跟随 App 设置。
     */
    val ttsTimesteps: Int? = null,
    /**
     * 该联系人独立的 IndexTTS 情绪（与设置页同一五档滑块的值）；null = 跟随 App 设置的全局值。
     * 私聊 ⋯ 菜单与联系人资料页的滑块读写这一份；群聊没有联系人档，维持全局。
     */
    val ttsEmotion: Double? = null,
    /**
     * 音色收藏（联系人级，完整服务端路径）：只有该联系人的音色目录树弹层用这份，与 App 设置
     * 页的全局收藏（TtsSettings.favoriteVoices）互不影响。服务端已不存在的音色展示时过滤，
     * 存储保留。
     */
    val ttsFavoriteVoices: List<String> = emptyList(),
    /**
     * 回复后自动生成语音：开 = 每次回复落地后，把该联系人新回复里的语音消息逐条调 TTS
     * 接口合成进缓存（不用手动点，点开即播）；生成期间手动点的语音排在当前生成的那条
     * 之后优先合成。
     */
    val ttsAutoGenerate: Boolean = false,
    /**
     * 生成完自动播放：开 = 自动生成的语音合成完成后自动播放一次（默认关；配合
     * [ttsAutoGenerate] 使用）。
     */
    val ttsAutoPlay: Boolean = false,
    /**
     * 视频通话（文字版）的背景图路径，相对数据根；空 = 用默认背景（大头像）。用户在通话页
     * ⋯ 菜单上传或恢复默认，按联系人各存一张。
     */
    val callBackgroundPath: String = "",
    // ---- 地图 / 附近的人（设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md，二期名称即 ID）----
    /**
     * 当前所在地点：地点名（位置协议标签 / 定位消息 / 作息表回落写这里）。
     * null = 还没定过位（地图未初始化或从无声明）。
     */
    val placeName: String? = null,
    /** 旧档迁移前存的地点 id；迁移器换算进 [placeName] 后不再读写。 */
    val placeId: String? = null,
    /** 所在远方区域名；"" = 本地主城（与 [placeName] 二选一：远方联系人只挂 region）。 */
    val placeRegion: String = "",
    /** 位置的来源 ∈ story|wechat|routine|manual（标签 / 消息 / 作息表 / 手动），过期回落判断用。 */
    val placeSource: String = "",
    /** 位置写入时的微信时间（0 = 没写过）；过期回落按它 + 刷新段判断。 */
    val placeSetAtMillis: Long = 0L,
    /**
     * 挂接的世界书条目（附近的人第 2 类转正后类比 characterId 挂角色卡）：
     * 档案实时读条目内容，微信请求按 WechatModuleHooks.forcedWorldEntries 强制注入。
     */
    val worldBookRef: WxWorldBookRef? = null,
    /** 转正来源 ∈ nearby-worldbook|nearby-generated|nearby-user；null = 不是附近的人转正的。 */
    val nearbySource: String? = null,
    /**
     * 结构化档案（与附近的人同一套 [WxNearbyProfile]）：AI 生成的联系人直接落这套；
     * 转正的联系人原样挂附近的人的档案。空档案 = 手动添加或旧档，回落读 relation / persona。
     */
    val profile: WxNearbyProfile = WxNearbyProfile(),
    /**
     * 联系人自身的心情（2026-12-27）：聊天回复里的 `<moods>` 块即时写回；转正者优先读
     * 链接的附近档案（[WxNearbyPerson.mood]），这里是自己生成 / 无附近档案时的存储位。
     */
    val mood: WxMoodState? = null,
) {
    fun displayName(): String = remark.ifBlank { nickname }
}

@Serializable
data class WxMessage(
    val id: String,
    /** [WX_ME] or a contact id; [senderName] is the fallback display for unlisted group senders. */
    val senderId: String,
    val senderName: String = "",
    val type: String = WX_MSG_TEXT,
    /** Text content; for media messages the original `[image]…`/`[video]…` tag. */
    val text: String = "",
    /** Text messages: the thought the model wrote after `[内心]` — words nobody in the story hears. Blank on everything else. */
    val inner: String = "",
    /** Picture / video: the Chinese summary the model wrote in front of the tag; shown and fed back, never generated from. */
    val declare: String = "",
    val mediaStatus: String = "",
    /** Generated media path relative to the data root (see [WX_MEDIA_DONE]). */
    val mediaPath: String = "",
    /** "png" | "mp4" | … */
    val mediaFormat: String = "png",
    /** First-frame poster for videos, path relative to the data root. */
    val posterPath: String = "",
    val mediaError: String = "",
    val createdAtMillis: Long = 0L,
    /** Floor index of the story message that produced this entry (-1 = user/phone-side). */
    val floorIndex: Int = -1,
    val fromAi: Boolean = false,
    /** Red packet / transfer amount in yuan as written ("66.66"); blank when unparsable. */
    val amount: String = "",
    /** Red packet greeting, transfer description or the location's street address. */
    val note: String = "",
    /** Transfer recipient (blank = the user) or the location's place name. */
    val targetName: String = "",
    /** Voice message length in seconds (derived from the transcript length). */
    val durationSec: Int = 0,
    /** Quote reply: the quoted message's sender and text ([senderId] may be blank). */
    val quoteSenderId: String = "",
    val quoteSenderName: String = "",
    val quoteText: String = "",
    /** 拼手气红包的预分配份额（分，群聊红包落库时随机拆好，不管谁发）；单聊/旧数据为空（整额）。 */
    val shares: List<Long> = emptyList(),
    /** 拼手气红包已被抢走的份额（按时间先后；金额取自 [shares]，不是模型给的）。 */
    val claims: List<WxPacketClaim> = emptyList(),
    /** Red packet / transfer state after the user tapped it (see [WX_ACTION_CLAIMED]). */
    val actionState: String = "",
    /** 属于哪场视频通话（[WxVideoCall.id]）；null = 普通消息。通话内台词、帧图、记录行都带它。 */
    val callId: String? = null,
    /**
     * 通话内用户动作标识（[WX_CALL_ACT_POKE]、设备动作 id、[WX_CALL_ACT_LINE] 或
     * [WX_CALL_ACT_PROP_PREFIX] + 道具 id）；null = 普通消息。type 仍是 text，
     * [text] 是进上下文的动作句（如「（戳了戳你）」）；通话页把它渲染成动作胶囊而非台词气泡。
     */
    val act: String? = null,
    /**
     * 通话帧的透视提示词（AI 在画面行里写的 `[image_xray]` 内容）：只挂在这条帧消息上，
     * 不并进 [text]——mediaTag / 媒体扫描的正则按「整条 text 是一个 [image] 标签」解析，
     * 拼进去会把主提示词一起吃掉。兜底续帧的透视沿用内存态帧链（不落消息）。
     */
    val xrayPrompt: String = "",
)

/**
 * 一场已结束的视频通话（[WechatData.videoCalls]）。通话里的消息以 [WxMessage.callId] 挂在
 * 私聊窗口里，本类只存通话本身的簿记：方向、起止与时长，以及兜底续帧的最新画面
 * （[lastFramePath] 不落消息、不进上下文，只供 UI 与快照回看取图）。
 */
@Serializable
data class WxVideoCall(
    val id: String,
    val contactId: String,
    /** [WX_CALL_DIRECTION_OUT] 用户主叫 / [WX_CALL_DIRECTION_IN] 对方主叫。 */
    val direction: String,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val durationSec: Int,
    /** 兜底续帧的最新画面路径（相对数据根）；空 = 没有兜底续帧过。 */
    val lastFramePath: String = "",
    /**
     * 本场通话生成过的全部帧（相对数据根，按生成完成先后排序，声明帧与兜底续帧都在内）。
     * 通话页的左右滑动回看按它取图；旧文档没有这个字段（默认空）时回退「帧消息 + lastFramePath」。
     */
    val framePaths: List<String> = emptyList(),
    /**
     * 与 [framePaths] 平行的透视图路径（开启透视时每帧多生成一张性感内衣版）：i 号帧的透视是
     * [xrayFramePaths] 的 i 号元素，没生成的帧占位空串。放大镜透视态与媒体库按它取图。
     */
    val xrayFramePaths: List<String> = emptyList(),
)

/**
 * 一条待处理的视频来电（[WechatData.pendingVideoCall]），由正文 `<wechat>` 块里的
 * `[视频来电]` 行产生。不落消息：接听才建通话，拒接 / 被新来电顶替落「未接来电」记录。
 * 同一时间至多一条，新来电顶替旧来电。
 */
@Serializable
data class WxPendingCall(
    val id: String,
    val contactId: String,
    val createdAtMillis: Long,
)

/**
 * 通话动作条上的一颗（§8.5 通话互动增强）：点它 = 以「我」的口吻把 [text] 落一条带 callId
 * 的动作消息（[WxMessage.act] 标 id），进下一轮上下文。内置动作的 label / text 走四语言、
 * 由 [WechatCallActions.builtin] 现算；自定义动作是用户填什么发什么。
 */
@Serializable
data class WxCallAction(
    /** 动作唯一 id ← 内置固定串（[WX_CALL_ACT_POKE] 等）/ 自定义 uuid。 */
    val id: String,
    /** chip 上的短标签 ← 内置走四语言，自定义是用户填的。 */
    val label: String,
    /** 进上下文的句子（用户口吻）← 内置走四语言，自定义是用户填的。 */
    val text: String,
    /** 飘过画面的表情 ← 空 = 只上浮小字。 */
    val emoji: String = "",
)

@Serializable
data class WxChat(
    val id: String,
    /** [WX_CHAT_SINGLE] or [WX_CHAT_GROUP]. */
    val type: String,
/**
     * Single chat: the peer identity id —— 联系人 = contact.id；陌生人 = 附近人 person.id
     * （同一 id 空间，转正不改；见 docs/WECHAT_CONVERSATION_UNIFY_DESIGN.md §3.1）。
     */
    val contactId: String = "",
    /**
     * 非空 = 陌生人临时会话（值是附近人 id）+ 附近档案链接；转正后清空。
     * 状态显式落在这里，不看「contact 查不到」推断（见 §3.1）。
     */
    val nearbyPersonId: String = "",
    /** 陌生人临时会话的附加状态（`nearbyPersonId` 非空时才有意义）。 */
    val nearbyMeta: WxNearbyChatMeta? = null,
    /** Group chat fields. */
    val groupName: String = "",
    val memberIds: List<String> = emptyList(),
    val unread: Int = 0,
    val pinned: Boolean = false,
/**
     * 话题卡（「AI 帮我想回复」）的**窗口级**开关（2026-12-27）：null = 跟随全局默认
     * [WechatSettings.chatTopicCards]；true / false = 这个窗口单独开 / 关。旧档缺字段自动 null。
     */
    val topicCards: Boolean? = null,
    /**
     * 「创建分支提醒条」已被用户点 × 关掉（2026-12-28，记住关闭，只对这一个会话）：
     * 关掉后这个窗口不再弹「还没建过分支」的提醒；想开走 ⋯ 菜单。
     */
    val branchHintDismissed: Boolean = false,
    val messages: List<WxMessage> = emptyList(),
)

/**
 * 陌生人临时会话的状态（docs/WECHAT_CONVERSATION_UNIFY_DESIGN.md §4.1）。
 * 字段全部带默认值；旧档没有这个对象时按默认值处理（同 [WxGreetingChat]）。
 */
@Serializable
data class WxNearbyChatMeta(
    /** 对方明确结束了（聊几轮没兴趣）；结束后还能回看但不能继续发。 */
    val ended: Boolean = false,
    /** 最后一次活动的刷新段 key（敲门资格判断用）。 */
    val lastActiveSegment: String = "",
    /** 最近一次 TA 主动敲门的原因（个人卡展示 / 进打招呼提示词）。 */
    val knockReason: String = "",
    /** 最近一次敲门是本地兜底（程序补的开场白，不是 AI 写的）；旧档没有 → false。 */
    val knockFallback: Boolean = false,
    /** 最近一次敲门是否已在地图上被用户看到；默认 true 让老档不追溯亮徽章。 */
    val knockSeen: Boolean = true,
    /** 对方（AI）主动发来的加好友请求：true = 等用户处理（窗口弹层）。 */
    val pendingFriendRequest: Boolean = false,
    /** 对方加好友的理由（`[加好友]理由`）。 */
    val friendRequestReason: String = "",
    /** 对方已经提过好友申请且用户处理过（同意 / 婉拒）：之后不再提。 */
    val friendRequestSettled: Boolean = false,
    /**
     * 已经看到过的消息条数（会话开头的前 N 条）：之后新来的消息算未读，回复按钮挂数字角标。
     * -1 = 旧档没记录 → 视为全部已读；打开会话 / 自己发消息时置为当前消息条数。
     */
    val readMessageCount: Int = -1,
)
@Serializable
data class WxUserInfo(
    val nickname: String = "",
    val avatarPath: String = "",
    /**
     * 「我」的角色描述。微信自有存档：跟随正文身份拷贝而来，或用户在「我」页手填。
     * 填什么注入什么（聊天与朋友圈 prompt 的「用户描述」段），不再隐式继承。
     */
    val description: String = "",
)

/** Moments author id for the user's own posts, likes and comments ([WX_ME]). */
const val WX_MOMENT_ME = WX_ME

/** One picture slot of a moments post; generated through the shared media pipeline. */
@Serializable
data class WxMomentImage(
    val id: String,
    /** English image prompt; the only thing stored until the picture exists. */
    val prompt: String,
    /** Generated file path relative to the data root; blank until [WX_MEDIA_DONE]. */
    val path: String = "",
    /** [WX_MEDIA_PENDING] / GENERATING / DONE / ERROR. */
    val status: String = WX_MEDIA_PENDING,
    val error: String = "",
    /** [WX_MSG_IMAGE] (default) or [WX_MSG_VIDEO]: pictures and videos share the slot. */
    val type: String = WX_MSG_IMAGE,
    /** The Chinese summary in front of the prompt ([WxMessage.declare]). */
    val declare: String = "",
    /** "png" | "mp4" | … */
    val format: String = "png",
    /** First-frame poster for videos, path relative to the data root. */
    val posterPath: String = "",
)

/**
 * One comment (or reply to another comment) under a moments post. [replyToId] is blank for a
 * direct comment on the post; otherwise the id of the comment being answered.
 */
@Serializable
data class WxMomentComment(
    val id: String,
    /** A contact id, or [WX_MOMENT_ME] for the user. */
    val authorId: String,
    val text: String,
    val replyToId: String = "",
    val createdAtMillis: Long = 0L,
    val fromAi: Boolean = false,
    /** Story floor that produced this comment; blank = not from the story. */
    val storyMessageId: String = "",
    /**
     * The user commented under a contact's post and the post's author still owes a reply; set
     * for the user's own comments only, cleared when the author answers.
     */
    val awaitingReply: Boolean = false,
    /**
     * The comment's stable number within its post (1-based, gaps kept after deletions): the
     * model references it as `动态号.序号` (`id="3.2"` / `replyTo="3.2"`). Zero on data written
     * before the field existed; [WechatMomentsOps.withCommentNos] backfills those by position.
     */
    val no: Int = 0,
)

/**
 * One moments post. [no] is the stable number the model references (`#no` in the injected
 * text, `post="no"` in likes/comments) — it is assigned once at creation and never changes.
 * [contactId] is blank for the user's own posts. Stories from a regenerated floor are
 * withdrawn through [storyMessageId].
 */
@Serializable
data class WxMomentPost(
    val id: String,
    val no: Int,
    /** Author contact id; blank = the user. */
    val contactId: String,
    val text: String = "",
    val images: List<WxMomentImage> = emptyList(),
    val createdAtMillis: Long = 0L,
    /** From the phone-side requests or the story floors; the user's own writes are false. */
    val fromAi: Boolean = false,
    /** Story floor that produced this post; blank = not from the story. */
    val storyMessageId: String = "",
    /** Liker ids in like order: contact ids or [WX_MOMENT_ME]. */
    val likes: List<String> = emptyList(),
    val comments: List<WxMomentComment> = emptyList(),
    /**
     * The user's own post that no contact has liked or commented on yet; shown as the
     * 「待互动」 bar until an interaction arrives (and kept when a round produced none).
     */
    val awaitingInteractions: Boolean = false,
    /** 朋友圈「定位」（发帖协议可选 `location="…"` 属性；空 = 没带）。 */
    val location: String? = null,
)

/**
 * 「我」的钱包（资产档案）。金额一律存「分」；[openingCents] 是 AI 初始化（或用户手改）写入
 * 的基数，之后的红包 / 转账由 [WechatWalletOps] 在此之上推导，零钱本身不落盘。
 */
@Serializable
data class WxWallet(
    /** 初始零钱基数（分）：记账起点之前的余额，AI 初始化写入或手改后重算。 */
    val openingCents: Long = 0L,
    /** 总资产（分）：存款、理财、房车折算后的全部家当（含零钱），AI 给出、可手改。 */
    val totalAssetsCents: Long = 0L,
    /**
     * 初始化/重锚定时刻的零钱（分）：总资产的现金部分以它为基准，展示值 =
     * [totalAssetsCents] − [cashAtInitCents] + 推导零钱（[WechatWalletOps.totalAssetsCents]），
     * 于是零钱的每笔增减都带动总资产。手改总资产时重锚定为改时的零钱。
     */
    val cashAtInitCents: Long = 0L,
    /** 负债（分）：房贷、花呗、借款，AI 给出、可手改。 */
    val debtCents: Long = 0L,
    /** AI 对经济状况的一句话说明（≤ 80 字，可空）。 */
    val summary: String = "",
    /**
     * 记账起点（手机时钟）：此时刻之后的红包 / 转账消息计入零钱增减；之前的已含在
     * [openingCents] 里（AI 初始化时看得到它们）。重新初始化会把它推到新的当下。
     */
    val sinceMillis: Long = 0L,
    /** 初始化的时刻（手机时钟），0 = 从未初始化过。 */
    val initializedAtMillis: Long = 0L,
    /** AI 补的、故事之前的历史明细（只展示，已含在初始零钱里，≤ [WechatWalletOps.HISTORY_LIMIT] 条）。 */
    val history: List<WxWalletHistory> = emptyList(),
    /** 同一手机时间内，只有建账时已经存在的收付计入了期初余额。旧存档缺省仍按严格晚于起点记账。 */
    val openingMessageIds: Set<String>? = null,
)

/** 一条 AI 初始化补出的历史收支；金额单位分，[direction] 是 [WX_WALLET_IN] / [WX_WALLET_OUT]。 */
@Serializable
data class WxWalletHistory(
    /** 事由（「12 月工资」）。 */
    val title: String = "",
    /** 收付的对方（「公司」「房东」，或联系人名）。 */
    val counterparty: String = "",
    val direction: String = WX_WALLET_IN,
    val cents: Long = 0L,
    /** 故事时间；0 = AI 没给出，页面排在最后。 */
    val timeMillis: Long = 0L,
)

/**
 * Settings that belong to one conversation's phone rather than to the phone as a device: which
 * world books (and entries) ride along and how story floors are filtered. A new conversation of
 * the same character starts from a copy of the previous one's values, then goes its own way.
 */
@Serializable
data class WechatSessionSettings(
    val worldBookIds: List<String> = emptyList(),
    /** Entries unchecked for the phone, per world book id (absent book = every enabled entry). */
    val worldBookExcludedEntries: Map<String, List<String>> = emptyMap(),
    /**
     * Entries the world book itself disables yet the phone checks, per book id: the phone's
     * check is the only switch, so a disabled entry rides along once picked here.
     */
    val worldBookExtraEntries: Map<String, List<String>> = emptyMap(),
    /**
     * 「条目全部注入」开关（2026-12-30 默认关）：开 = 勾选的条目不看关键词、每次请求全部
     * 注入；关 = 常驻条目必带，关键词条目要正文最近的消息命中关键词才注入
     * （[WorldInfoScanner] 的 ST 规则，递归关闭）。
     */
    val worldBookAlwaysInject: Boolean = false,
    /**
     * 角色卡关联世界书默认勾选一次性迁移标记（2026-12-30）：会话首次初始化设置时把角色卡
     * 内嵌世界书（[app.tellev.core.storage.StDataStore.embeddedCharacterBookId]）补进
     * [worldBookIds] 一次并置位；用户之后取消勾选不再自动加回。
     */
    val linkedWorldBookDefaulted: Boolean = false,
    val storyContextFloors: Int = 10,
    val storyContextFilter: String = WX_STORY_FILTER_ALL,
    val storyContextFilterTags: String = "",
)

/**
 * The filter pair that carries no story at all, put back to whole floors (the defaults):
 *  - the seeded default of the 12-07 build (whole floors + the example tag `content`), which is
 *    the app's example and not a user choice;
 *  - 「只保留标签内的内容」 with no tag, which an earlier migration wrote for the pair above.
 *    It used to fall back to whole floors; since 「空标签不留层」 it keeps nothing but the
 *    greeting, so a phone migrated then sends its requests without any recent story.
 * A pair the user deliberately chose is left alone.
 */
fun WechatSessionSettings.withoutEmptyStoryFilter(): WechatSessionSettings =
    if ((storyContextFilter == WX_STORY_FILTER_ALL && storyContextFilterTags == "content") ||
        (storyContextFilter == WX_STORY_FILTER_INSIDE && storyContextFilterTags.isBlank())
    ) {
        copy(storyContextFilter = WX_STORY_FILTER_ALL, storyContextFilterTags = "")
    } else {
        this
    }

/**
 * 角色卡关联世界书默认勾选（2026-12-30）：未迁移过的会话把 [linkedId]（角色卡内嵌世界书）
 * 补进 [worldBookIds] 一次并置位 [linkedWorldBookDefaulted]；没有关联书或已迁移过则只置位。
 * 已迁移过的不再加回，用户取消勾选后不会复活。
 */
fun WechatSessionSettings.withLinkedWorldBookDefaulted(linkedId: String?): WechatSessionSettings =
    if (linkedWorldBookDefaulted) this
    else copy(
        worldBookIds = if (linkedId.isNullOrBlank() || linkedId in worldBookIds) worldBookIds else worldBookIds + linkedId,
        linkedWorldBookDefaulted = true,
    )

/** Milestone kinds of [WxRelationshipMilestone]: icon picks only, never a fixed checklist. */
const val WX_MS_MEET = "meet"
const val WX_MS_CHAT = "chat"
const val WX_MS_DATE = "date"
const val WX_MS_GIFT = "gift"
const val WX_MS_KISS = "kiss"
const val WX_MS_NIGHT = "night"
const val WX_MS_CONFESS = "confess"
const val WX_MS_FIGHT = "fight"
const val WX_MS_PROMISE = "promise"
const val WX_MS_OTHER = "other"

/** Milestone source values ([WxRelationshipMilestone.source]). */
const val WX_REL_SOURCE_WECHAT = "wechat"
const val WX_REL_SOURCE_STORY = "story"

/** 关系分析的自动模式（[WechatSettings.relAutoMode]）：只手动 / 正文每新增 N 层自动重跑。 */
const val WX_REL_AUTO_MANUAL = "manual"
const val WX_REL_AUTO_FLOORS = "floors"

/** 一次关系分析的触发来源（[WxRelLog.trigger]）。 */
const val WX_REL_TRIGGER_MANUAL = "manual"
const val WX_REL_TRIGGER_AUTO = "auto"

/**
 * One entry of the analysis log shown at the bottom of the relationship page: when it ran,
 * what triggered it (manual / auto), and how it ended. Display-only — no prompt pipeline
 * reads it. [atMillis] is the phone clock (real clock when the phone has none yet).
 */
@Serializable
data class WxRelLog(
    val contactId: String = "",
    val atMillis: Long = 0L,
    val trigger: String = WX_REL_TRIGGER_MANUAL,
    val ok: Boolean = true,
    /** Success: the stage label; failure: the error text (trimmed to 60 chars at write). */
    val message: String = "",
)

/**
 * One memorable event between the user and a contact, picked by the model itself — every
 * relationship has different ones, there is no fixed checklist. [kind] only picks the
 * timeline icon. [timeMillis] is story time; 0 = the material carried no usable time.
 */
@Serializable
data class WxRelationshipMilestone(
    val kind: String = WX_MS_OTHER,
    val title: String = "",
    val timeMillis: Long = 0L,
    val detail: String = "",
    val quote: String = "",
    val source: String = "",
)

/**
 * One contact's 攻略 analysis, written by a manual phone-side request. Shown to the user; 2026-12-27
 * 起聊天窗口把「关系阶段 + 四个分值」注入【你扮演的对象】行（仅用于话题卡里的「攻略」话术，
 * 不再让角色照着数字演亲密）。朋友圈 / 正文注入仍不读它。The four scores grade the contact's
 * one-sided state toward 「我」; 身/心 and the overall
 * percentage are derived (see WechatRelationshipOps). Completion means 身心都属于：both derived
 * gauges ≥ 90 — having slept together is merely one step of 身, never completion by itself.
 */
@Serializable
data class WxRelationship(
    val contactId: String = "",
    /** Current stage label, ≤ 8 characters, e.g. 「暧昧期」. */
    val stage: String = "",
    /** One-sentence state of the relationship right now. */
    val summary: String = "",
    /** Willingness to tell the truth and show weakness. */
    val trust: Int = 0,
    /** Caring, missing, jealousy, can't-leave. */
    val affection: Int = 0,
    /** Physical progress and ease (holding hands → kiss → sharing a bed → taking initiative). */
    val intimacy: Int = 0,
    /** Exclusivity: body and heart belonging to 「我」 alone. */
    val devotion: Int = 0,
    /** One line of evidence per score, as written. */
    val trustNote: String = "",
    val affectionNote: String = "",
    val intimacyNote: String = "",
    val devotionNote: String = "",
    /** Memorable events, oldest first (no-time ones last), ≤ 50. */
    val milestones: List<WxRelationshipMilestone> = emptyList(),
    /** The phone clock when the analysis ran (display only). */
    val analyzedAtMillis: Long = 0L,
    /** Material bookkeeping for the staleness check: window sizes at analysis time. */
    val messageCount: Int = 0,
    val storyFloorCount: Int = 0,
    /** How many of the carried story floors mentioned this contact (display only). */
    val storyMentionCount: Int = 0,
)

/**
 * One story floor's contribution to the phone: the floor is identified by its message id and
 * the time it carried at import, so a floor whose time the user changed (or that is deleted)
 * has the messages it produced removed before it is read again. Edits that leave the time
 * alone never touch the phone — not even to redo WeChat-side edits.
 */
@Serializable
data class WxStoryImport(
    val storyMessageId: String,
    /**
     * The floor's resolved time (tag, or block-inferred) as it stood at import. Default 0
     * covers documents written before this field existed (they carried `contentHash`
     * instead): 0 never matches a real floor time, so those records re-import once — the
     * documented upgrade behaviour for the hash → time switch. Without the default, reading
     * an old document would throw and every phone write would report 数据不可读.
     */
    val floorTime: Long = 0L,
    /** Ids of the phone messages created from this floor. */
    val messageIds: List<String> = emptyList(),
    /** Ids of the moments posts created from this floor (withdrawn with the floor). */
    val momentPostIds: List<String> = emptyList(),
    /** Comments this floor created, as `postId:commentId`. */
    val momentCommentIds: List<String> = emptyList(),
    /** Likes this floor created, as `postId:likerId` (withdrawn by removing the liker). */
    val momentLikes: List<String> = emptyList(),
    /**
     * 楼层正文的内容指纹（§4.3 M2 重导抑制，2026-12-25）：去掉思考块、全部时间标签、
     * 全部 `<location>` 块并折叠空白后的 hashCode。0 = 老记录（未写指纹，时间变时按现状
     * 重导一次）；指纹相同则只刷新 [floorTime]，不撤回不重导。
     */
    val bodyHash: Int = 0,
)

/** An earlier pair kept in the media library when the user generates a new contact avatar. */
@Serializable
data class WxSavedAvatar(
    val contactId: String,
    val ownerName: String,
    val path: String,
    val originalPath: String = "",
    val prompt: String = "",
)

/**
 * 「微信时钟还没同步」的哨兵值（2026-12-27 古代世界观改造）：以前用 0 表示未同步，
 * 但 epoch 毫秒里 1970 年前的任何时间（古代世界观常见，如公元 698 年）都是负数，
 * 与"未同步"语义混在一起没法区分。改用 Long.MIN_VALUE：任何真实的 epoch 毫秒
 * （含负数）都算有效时间，只有它自己代表"没有时间"。
 */
const val WX_TIME_UNSYNCED: Long = Long.MIN_VALUE

/**
 * Snapshot recorded when the user answers 「保持」 to the persona mismatch prompt in 我: the
 * story persona (id/name/description) and the phone's own user info (nickname/description)
 * as they were then. While all five values stay identical the prompt stays quiet; any answer
 * or edit on either side changes the snapshot and the question returns.
 */
@Serializable
data class WxPersonaMismatchDismissal(
    val personaId: String = "",
    val personaName: String = "",
    val personaDescription: String = "",
    val nickname: String = "",
    val description: String = "",
)

/** [millis] 是否是一个已知的微信时间（不是 [WX_TIME_UNSYNCED]）。 */
fun wxTimeKnown(millis: Long): Boolean = millis != WX_TIME_UNSYNCED

/** One session's whole phone state. */
@Serializable
data class WechatData(
    val userInfo: WxUserInfo = WxUserInfo(),
    val contacts: List<WxContact> = emptyList(),
    val chats: List<WxChat> = emptyList(),
    val moments: List<WxMomentPost> = emptyList(),
    /**
     * The clock when the moments were last refreshed: the earliest time a refreshed post may
     * carry (a floor of the timeline the feed has already covered). 0 = never refreshed; the
     * first refresh then reaches one day back.
     */
    val momentsRefreshedAt: Long = 0L,
    /** Posts that arrived while the moments page was closed; cleared when it is opened. */
    val momentsUnread: Int = 0,
    /**
     * The phone's "now" in epoch millis: the one clock the phone and the story share. Every
* reply starts from it and names the time it ends at. [WX_TIME_UNSYNCED] = not synced yet
     * — nothing on the phone may be dated, so sending and generating are refused until the
     * story (or the user, by hand) names a time. A real ancient-world time is a negative
     * epoch (before 1970) and is valid; only the sentinel means "no time".
     */
    val nowMillis: Long = WX_TIME_UNSYNCED,
    /**
     * Where the story's timeline has reached: the newest valid time tag across its AI floors.
     * Recomputed on every sync and allowed to move backwards (a regenerated floor can take the
     * story back in time). [WX_TIME_UNSYNCED] = the story carries no time tag.
     */
    val storyTimeMillis: Long = WX_TIME_UNSYNCED,
    /**
     * Whether the clock has been realigned to the story once (older builds seeded it with the
     * real clock, which must not survive as a seemingly-synced time). Set by the first sync.
     */
    val clockMigrated: Boolean = false,
    /** This conversation's own settings; null = not initialized yet (see WechatViewModel). */
    val sessionSettings: WechatSessionSettings? = null,
    /** What the story's floors have added to the phone, per floor. */
    val storyImports: List<WxStoryImport> = emptyList(),
    /**
     * 微信身份的拷贝来源：上次「跟随正文身份」时拷贝的身份 id（null = 还没拷贝过）。
     * 微信的用户信息是自有存档（[WxUserInfo]），从不实时读 App；这个字段只用于检测
     * 正文选择的身份是否已经换人——换了就进「我」页时询问是否跟随。
     */
    val personaSourceId: String? = null,
    /**
     * 最后一次在「我」页选择「保持当前信息」时的快照（见 [WxPersonaMismatchDismissal]）。
     * null = 没选过或被「跟随」清掉。只驱动询问，不参与 prompt 组装——生成始终用 [userInfo]。
     */
    val personaMismatchDismissal: WxPersonaMismatchDismissal? = null,
    /**
     * 联系人 id → 该联系人的攻略分析（[WxRelationship]）。只给用户看：聊天请求、朋友圈
     * 请求、正文注入一律不读它。联系人删除 / AI 联系人重生成消失时随之移除。
     */
    val relationships: Map<String, WxRelationship> = emptyMap(),
    /** 分析日志（最新的在前，上限 100 条）。只给用户看；联系人删除时不清理，展示侧过滤。 */
    val relLogs: List<WxRelLog> = emptyList(),
    /**
     * 「我」的钱包（[WxWallet]）。null = 从未初始化：不校验、不记账（初始化请求会把
     * 已有的红包 / 转账算进初始零钱）。按对话存，不跨对话继承。
     */
    val wallet: WxWallet? = null,
    /** 已结束的视频通话（由早到晚追加；只增不删）。通话内的消息挂在私聊窗口的消息里。 */
    val videoCalls: List<WxVideoCall> = emptyList(),
    /** 待处理的视频来电（正文 `[视频来电]` 行产生）；null = 没有。至多一条，新顶旧。 */
    val pendingVideoCall: WxPendingCall? = null,
val savedAvatars: List<WxSavedAvatar> = emptyList(),
    // ---- 地图 / 附近的人 / 同城动态（设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md）----
    /** 地图（地点词典 / 片区 / 雾团 / 作息表）；null = 还没初始化（首次进地图或附近的人触发）。 */
    val map: WxMapData? = null,
    /** 附近的人（转正前不是联系人；第 2 / 3 类与已互动者永久保留）。 */
    val nearbyPeople: List<WxNearbyPerson> = emptyList(),
    /** 打招呼临时会话（半临时，不进 [chats]、不挂未读角标），personId 对齐 [nearbyPeople]。 */
    // 旧字段 `greetingChats` 已删除（阶段 4）：旧档里的该 key 由 ignoreUnknownKeys 静默忽略，
    // 旧打招呼记录按拍板丢弃；会话统一存在 [chats]。
    /**
     * 地图右上角「附近的人」胶囊的闪烁引导：首次生成 / 完全重新生成地图成功后点亮，
     * 引导用户进附近的人页刷新；进附近页（openNearby）清除。
     */
    val nearbyHint: Boolean = false,
    /** 心情 / 近况懒刷新所属段 key（WechatTimeFormat.nearbySegmentKey）；空 = 从没刷过。 */
    val nearbyRefreshedSegment: String = "",
    /**
     * 上次附近的人心情刷新完成时的微信时间（算「距上次过去多久」用，V4 §1.2）；0 = 从没刷过。
     * 旧档默认 0：提示词退化成只给「现在时刻」，不给「时间推进」段。
     */
    val nearbyRefreshedAtMillis: Long = 0L,
    /** 当天同城氛围事件（懒刷新时 AI 生成，影响心情 / 动态 / 话题 / 偶遇开场）。 */
    val localEvents: List<WxLocalEvent> = emptyList(),
    /** 同城动态墙；null = 从没刷过。 */
    val localFeed: WxLocalFeed? = null,
    /** 活动（报名中 / 进行中 / 已结束；结束后群保留）。 */
    val activities: List<WxActivity> = emptyList(),
    /** 世界书角色扫描结果（bookId → 扫描）；条目数变化时重扫。 */
    val worldBookScans: Map<String, WxWorldBookScan> = emptyMap(),
    /** 附近的人黑名单（只记名字，V2 §9.5）：生成同名即丢、永不进敲门候选。 */
    val nearbyBlocklist: List<String> = emptyList(),
    /**
     * 附近页刷新变化汇总条已被点掉（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §5.5）：true = 本轮不再显示，
     * **不动任何人的卡片标记**；下一轮刷新出现新变化时置回 false（汇总条重新弹出）。
     */
    val nearbyChangeBarDismissed: Boolean = false,
) {
    fun contact(id: String): WxContact? = contacts.firstOrNull { it.id == id }

    /**
     * 群成员（2026-12-25 拍板 #9：活动群不再把附近参与者转正，附近的人以原 id 进群）：
     * 联系人优先；否则查附近档案投影成读侧联系人（[WechatGreetingOps.personAsContact]，
     * 只用于读与提示词）。两边都不在档返回 null——与「联系人被删」同口径：历史消息带
     * `senderName` 照常显示。所有「群成员 → 联系人」的解析点一律走这里。
     */
    fun groupMember(id: String): WxContact? =
        contact(id) ?: nearbyPeople.firstOrNull { it.id == id }?.let { WechatGreetingOps.personAsContact(it) }

    /** False until the clock has a time to stand on (S0 — the phone is read-only then). */
    val timeSynced: Boolean get() = wxTimeKnown(nowMillis)

    fun chat(id: String): WxChat? = chats.firstOrNull { it.id == id }

    /** 主列表可见的会话：联系人 / 群聊；陌生人临时会话只进附近页（§5）。 */
    val mainChats: List<WxChat> get() = chats.filter { it.nearbyPersonId.isBlank() }

    /** 正文（`<wechat>`）可路由的会话：与主列表同一口径，陌生人天然隔离（§5）。 */
    val storyChats: List<WxChat> get() = mainChats

    /** 聊天媒体库可见的会话：默认全部（含陌生人）；按 peer 取名 / 头像（§5）。 */
    val mediaChats: List<WxChat> get() = chats

    fun momentPost(id: String): WxMomentPost? = moments.firstOrNull { it.id == id }

    /** Author display name of a moments post / comment / like: contact, or the user's nickname. */
    fun momentAuthorName(authorId: String): String = when {
        authorId == WX_ME || authorId.isBlank() ->
            userInfo.nickname.ifBlank { app.tellev.core.i18n.UiStrings.get(app.tellev.core.i18n.S.wx_me_default_nickname) }
        else -> contact(authorId)?.displayName() ?: authorId
    }

/** Chat display name: peer remark/nickname (or nearby person name), or the group name. */
    fun chatDisplayName(chat: WxChat): String = when (chat.type) {
        WX_CHAT_GROUP -> chat.groupName
        else -> this.peerOf(chat)?.name ?: ""
    }
}

/**
 * Copy a persona into the phone's own user info: the one-shot "跟随正文身份" action. The
 * phone keeps this snapshot afterwards — nothing re-reads the app, so edits on either side
 * stay independent until the user follows again.
 */
fun WechatData.withPersonaCopied(persona: app.tellev.core.model.Persona?): WechatData {
    if (persona == null) return this
    return copy(
        userInfo = userInfo.copy(
            nickname = persona.name.trim(),
            description = persona.description.trim(),
        ),
        personaSourceId = persona.id,
        personaMismatchDismissal = null,
    )
}

/**
 * Whether the story's persona has drifted from the phone's own copy: another persona was
 * picked (different id), or the current persona's name/description was edited so the
 * snapshot in the phone no longer matches. A hand-edited nickname on the phone counts too
 * — following is always an explicit choice, never silent.
 */
fun WechatData.personaDiffersFromPhone(persona: app.tellev.core.model.Persona?): Boolean {
    persona ?: return false
    return persona.id != personaSourceId ||
        userInfo.nickname != persona.name.trim() ||
        userInfo.description != persona.description.trim()
}

/** Whether the user already answered 「保持」 to exactly this persona + phone-info pair. */
fun WechatData.personaMismatchDismissed(persona: app.tellev.core.model.Persona?): Boolean {
    persona ?: return false
    val dismissed = personaMismatchDismissal ?: return false
    return dismissed.personaId == persona.id &&
        dismissed.personaName == persona.name.trim() &&
        dismissed.personaDescription == persona.description.trim() &&
        dismissed.nickname == userInfo.nickname &&
        dismissed.description == userInfo.description
}

/**
 * Record the 「保持」 answer: entering 我 again with the same persona and phone info stays quiet.
 * Any later change (another persona, edited persona, hand-edited phone nickname/description)
 * no longer matches and the question returns.
 */
fun WechatData.withPersonaMismatchDismissed(persona: app.tellev.core.model.Persona?): WechatData {
    persona ?: return this
    return copy(
        personaMismatchDismissal = WxPersonaMismatchDismissal(
            personaId = persona.id,
            personaName = persona.name.trim(),
            personaDescription = persona.description.trim(),
            nickname = userInfo.nickname,
            description = userInfo.description,
        ),
    )
}
