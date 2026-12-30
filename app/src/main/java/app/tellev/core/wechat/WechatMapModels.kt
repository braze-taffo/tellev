package app.tellev.core.wechat

import kotlinx.serialization.Serializable

/**
 * 微信「地图 / 附近的人」的全部持久化模型（设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md §18.3，
 * 二期 docs/WECHAT_NEARBY_V2_DESIGN.md）。
 * 全部 [Serializable] 且字段带默认值：旧存档缺字段自动补默认，新档多字段向后兼容。
 *
 * 二期起「名称即 ID」（V2 §3）：[WxPlace.name] 是地点唯一标识，所有引用存地点名；
 * 各数据类里旧 `placeId`/`myPlaceId`/`placeIds` 字段保留（默认空 / null），只为反序列化
 * 旧档，由 [app.tellev.core.wechat.map.WechatMapMigrator] 迁移成名字后不再读写。
 */
// ---------------------------------------------------------------------------
// 地图
// ---------------------------------------------------------------------------

/** 旧 id 引用 → 地点名迁移已完成的标记（V2 档）。 */
const val WX_MAP_SCHEMA_V2 = 1

/**
 * 当前 [WxMapData.mapSchema]：V2 名称即 ID + 地点类型体系 v3（home / road 退出枚举，
 * 建筑类型只描述形态，住客关系走 [WxMapData.myHomes] / contactDefaults）。
 */
const val WX_MAP_SCHEMA_CURRENT = 2

/** 一张地图（按微信会话各存一份）。[id] 同时是底图随机种子来源（同图稳定）。 */
@Serializable
data class WxMapData(
    val id: String = "",
    /** 世界 / 城市名与一句话风格（AI 初始化产出）。 */
    val worldName: String = "",
    val style: String = "",
    /**
     * 画风主题（V7 docs/WECHAT_MAP_V7_DESIGN.md §2.1）：modern_warm / modern_dark / ancient_ink /
     * xianxia_scroll / fantasy_parchment；空 / 非法按 modern_warm（老图不迁移，渲染时归一）。
     */
    val theme: String = "",
    /** 地图尺度（V7 §2.1 / §4.6）：neighborhood / district / city / region；空 / 非法按 district。 */
    val scale: String = "",
    /** 自然地貌（V7 §4.4）：0~2 个；空数组 = 不画地貌。 */
    val terrain: List<WxTerrain> = emptyList(),
    /** 地点词典（本地 + 远方都在这里；远方地点 region 非空、不进主图布局）。 */
    val places: List<WxPlace> = emptyList(),
    /** AI 基于世界观给的片区名（不兜底通用名；没给就不画片区名）。 */
    val districts: List<WxDistrict> = emptyList(),
    /** 远方区域（雾团），一区域一条描述。 */
    val fogRegions: List<WxFogRegion> = emptyList(),
    /** contactId → 默认地点表（保底作息模拟用；home / work / hangouts 存地点名）。 */
    val contactDefaults: Map<String, WxContactPlaces> = emptyMap(),
    /** 「我」的默认位置：本地地点名，或远方区域名（二选一，另一个为空）。 */
    val myPlace: String = "",
    /** 「我」的住处（可多个：自己的公寓、老家、对象家……），全是本地地点名。 */
    val myHomes: List<String> = emptyList(),
    /** 旧档迁移前存的地点 id；迁移器换算进 [myPlace] 后不再读写。 */
    val myPlaceId: String = "",
    val myFogRegion: String = "",
    /** 最近一次坐标校验结果（「重新生成」弹层展示用）。 */
    val lastValidation: WxMapValidation? = null,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
    /**
     * 存档结构版本（[WX_MAP_SCHEMA_V2] 起）：低于当前值的文档由迁移器换算（旧 id 引用 →
     * 地点名、manualName 并入 name），迁移幂等。
     */
    val mapSchema: Int = 0,
)

/** 一个地点。坐标归一化 0..1；[x]/[y] < 0 表示 AI 没给坐标。 */
@Serializable
data class WxPlace(
    /** 旧档迁移前 AI 起的地点 id；名称即 ID 后不再读写，只为反序列化旧档保留。 */
    val id: String = "",
    /** 地点名：地点的唯一标识，全图唯一（重名解析时后者并入前者）。 */
    val name: String = "",
    /**
     * 建筑形态（决定图钉图标与配色；不代表「谁住这」——住客关系走 contactDefaults.home /
     * [WxMapData.myHomes]）。取值见 [app.tellev.core.wechat.map.WxMapPlaceTypes]：
     * 通用 park/square/market/school/restaurant/shop/temple + 现代 apartment/house/work/cafe/
     * bar/hospital/cinema/gym/station/hotel + 古代 courtyard/inn/teahouse/yamen/clinic/stage +
     * 修仙 sect/cave/alchemy/arena/pavilion/spring；未知一律 other。
     */
    val type: String = "other",
    /**
     * 占地规模（V7 §2.3）：S / M / L；空 / 非法按 type 默认表（[app.tellev.core.wechat.map.WxMapPlaceSizes.of]）。
     * 只影响底图占地块的大小，不影响图钉；老档空串在布局时按类型补。
     */
    val size: String = "",
    val x: Float = -1f,
    val y: Float = -1f,
    /** 所在道路（可空；同名地点连成同一条主路）。 */
    val road: String = "",
    /** "" = 本地主城；否则为远方区域名（进雾团）。 */
    val region: String = "",
    val description: String = "",
    /** 旧档迁移前用户手动改过的名字；迁移器并入 [name] 后不再读写。 */
    val manualName: String? = null,
    /** ai | fallback（保底模板）。 */
    val source: String = "ai",
    /** 坐标被兜底修正过（校验弹层提示用）。 */
    val fixed: Boolean = false,
    /** 用户亲手改过名（[manualName] 迁移并入时置位）：全量替换时新地图必须沿用这个名字。 */
    val renamedByUser: Boolean = false,
    /**
     * 已规划 = 有坐标和描述。false = 待规划：只有名字（正文 / 微信自动追加的新地名），
     * 不画在地图上、不占名额、不进路网，由「规划新地点」的增量请求补齐。
     */
    val planned: Boolean = true,
) {
    /** 图钉 / 标签上显示的名字：即 [name]（旧档 manualName 由迁移器并入）。 */
    val displayName: String get() = name
}

/** 一个片区（AI 给的名字 + 大致方位 / 覆盖哪些本地地点）。 */
@Serializable
data class WxDistrict(
    val name: String = "",
    /** 覆盖的本地地点名。 */
    val places: List<String> = emptyList(),
    /** 旧档迁移前存的地点 id 列表；迁移器换算进 [places] 后不再读写。 */
    val placeIds: List<String> = emptyList(),
    /** 方位一句话（如「城市南侧」），布局落位参考。 */
    val side: String = "",
    /**
     * 罗盘方位（V7 §2.1）：N/NE/E/SE/S/SW/W/NW/C；空则由 side / 名字文字提取，
     * 再不行布局时按片区质心推断。C = 主角核心活动片区（居中）。
     */
    val direction: String = "",
)

/** 一个远方区域（画布边缘的一个雾团）。 */
@Serializable
data class WxFogRegion(
    val name: String = "",
    val description: String = "",
    /** 罗盘方位（V7 §2.1 / §4.3；**禁止 C**）：空则由 description 文字提取，再不行按空闲方位补。 */
    val direction: String = "",
)

/**
 * 自然地貌（V7 docs/WECHAT_MAP_V7_DESIGN.md §2.1 / §4.4）：
 * type ∈ sea（海）/ river（河）/ mountain（山）/ forest（林）；
 * side = 地貌靠地图哪一边（罗盘方位，禁止 C）。解析时非法项丢弃，最多保留 2 个。
 */
@Serializable
data class WxTerrain(
    val type: String = "",
    val side: String = "",
    /** 海名 / 江名（2026-12-26）：AI 可给「东海」「碧落江」；空 = 不画名字。山 / 林一般留空。 */
    val name: String = "",
)

/** 联系人的默认地点表（保底作息：家 / 工作 / 常去）。 */
@Serializable
data class WxContactPlaces(
    val home: String? = null,
    val work: String? = null,
    val hangouts: List<String> = emptyList(),
)

/** 一次坐标校验结果。[severe] = 该走整图兜底（非法比例 > 1/3 或地点超上限）。 */
@Serializable
data class WxMapValidation(
    val errors: List<WxMapIssue> = emptyList(),
    val severe: Boolean = false,
) {
    val ok: Boolean get() = errors.isEmpty()
}

/** 一条校验问题。code ∈ overlap|outOfBounds|missingCoord|tooMany|badRegion|badRoad。 */
@Serializable
data class WxMapIssue(
    /** 出问题的地点名。 */
    val placeName: String = "",
    val code: String = "",
    val message: String = "",
)

// ---------------------------------------------------------------------------
// 附近的人
// ---------------------------------------------------------------------------

/**
 * 三档作息（V4 docs/WECHAT_NEARBY_V4_DESIGN.md §2.1）：地点全是**地图地点名引用**
 * （白名单校验，非法整档置空）；文案贴人设与时代。旧档 null = 无回落，行为同现状。
 */
@Serializable
data class WxNearbyRoutine(
    /** 家（深夜/凌晨回落）。 */
    val home: String = "",
    /** 工作地（白天回落；可空）。 */
    val work: String = "",
    /** 常去（傍晚/夜间回落；可空）。 */
    val hangouts: List<String> = emptyList(),
    /** 三档回落时卡片显示的状态短句（与档位一一对应；空则退回通用文案）。 */
    val homeStatus: String = "",
    val workStatus: String = "",
    val hangoutStatus: String = "",
)

/**
 * 某人自上次看过以来的刷新变化（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §5.2，随存档保留）。
 * 与地图的 `moodSeen` 快照分开：moodSeen 是地图页露面即写回的一次性光环，共用会把
 * 附近列表的标记吃掉。null = 没有未看变化；不自动过期，再刷新按 [WechatNearbyGenerator.applyMoodRefresh] 累加。
 */
@Serializable
data class WxPersonChangeMark(
    /** 刷新前的心情档；空 = 心情没变。连刷几轮没看时保留**最早**那个旧值。 */
    val fromMood: String = "",
    /** 刷新前的地点名；空 = 没挪。同上保留最早值。 */
    val fromPlace: String = "",
    /** 新增朋友圈条数（连刷累加）。 */
    val newPosts: Int = 0,
    /** 最后一次变化的时间（微信时间）：卡片光环动画的 key。 */
    val atMillis: Long = 0L,
) {
    val isEmpty: Boolean get() = fromMood.isBlank() && fromPlace.isBlank() && newPosts <= 0
}

/**
 * 一个附近的人。转正前不是联系人（存 [WechatData.nearbyPeople]）；
 * 转正后 [promotedContactId] 指向正式联系人，档案照旧留在这里。
 */
@Serializable
data class WxNearbyPerson(
    val id: String = "",
    val name: String = "",
    /** 性别：男 / 女；空 = 未知（世界书角色未扫描出性别时留空）。 */
    val gender: String = "",
    /** 来源 ∈ worldbook|generated|user（第 2 / 1 / 3 类）。 */
    val source: String = "generated",
    /** 第 2 类的世界书引用：档案实时读条目内容，条目被改跟着变。 */
    val worldBookRef: WxWorldBookRef? = null,
    /** "" = 本地（主城附近）；否则远方区域名（进雾团、不算附近列表）。 */
    val region: String = "",
    /** 当前地点（本地为地点名；远方可为空）。 */
    val placeName: String = "",
    /** 旧档迁移前存的地点 id；迁移器换算进 [placeName] 后不再读写。 */
    val placeId: String = "",
    /** 第 1 / 3 类的结构化档案；第 2 类留空（实时读世界书条目）。 */
    val profile: WxNearbyProfile = WxNearbyProfile(),
    val avatarPrompt: String = "",
    val avatarPath: String? = null,
    /**
     * AI 头像原图（裁剪前）路径，相对数据根（与 [WxContact.avatarOriginalPath] 同口径）。
     * 空 = 旧档 / 关联联系人也没有原图；借用联系人头像时会连同原图一起抄过来。
     * 档案点开看大图优先用它，文件缺失或为空时回落 [avatarPath]。
     */
    val avatarOriginalPath: String = "",
    /** 当前心情；null = 还没刷新过。 */
    val mood: WxMoodState? = null,
    /**
     * 用户在地图上最后看到过的心情档（快照，随存档保留）：地图页拿 [mood] 与它对比，
     * 变了就播一次动画并把新值写回这里。空 = 还没在地图上见过。
     */
    val moodSeen: String = "",
    /** 最近在干啥（一句话近况）。 */
    val statusText: String = "",
    /** 最近小动态（新的在前）。 */
    val recentNotes: List<String> = emptyList(),
    /** 印象标签（临时会话结束后 AI 给的，影响后续态度与成功率）。 */
    val impressions: List<String> = emptyList(),
    /** 我给他打过招呼 / 他来敲过门。 */
    val greetedByMe: Boolean = false,
    val greetedMe: Boolean = false,
    /** 加好友申请与被拒计数（被拒后冷 1 个刷新段；累计 3 次不再主动申请）。 */
    val friendRequestCount: Int = 0,
    val rejectedCount: Int = 0,
    /** 上次被拒的刷新段 key（nearbySegmentKey）。 */
    val rejectedSegment: String = "",
    /** 已互动（打过招呼 / 申请过 / 聊过）→ 永久保留，换一批不刷。 */
    val interacted: Boolean = false,
    /** 创建即持久（第 3 类或已转正）→ 换一批不刷、不消失。 */
    val persisted: Boolean = false,
    /** 心情所属刷新段 key（微信时间 4 段）。 */
    val moodSegment: String = "",
    /**
     * 当前地点（placeName / region）的写入时间（微信时钟毫秒，2026-12-28 动态状态单源）。
     * 0 = 老档未知 → 新鲜度回落到 [moodSegment]（保持旧行为）。
     */
    val placeSetAtMillis: Long = 0L,
    /** 转正后的正式联系人 id；null = 还没转正。 */
    val promotedContactId: String? = null,
    val createdAtMillis: Long = 0L,
    /** 本批新刷出来、用户还没看过档案 / 会话 → 卡片显示「新」角标；看过即清（老档默认 false）。 */
    val isNew: Boolean = false,
    // ---- 二期（docs/WECHAT_NEARBY_V2_DESIGN.md §5–§7 / §9.2）----
    /** 人群底色字段（保留兼容旧存档；不参与生成提示词与界面展示）。 */
    val shade: String = WX_SHADE_NONE,
    /** 用户打的标签：有标签的人换一批不刷。 */
    val tags: List<String> = emptyList(),
    /**
     * 用户手动删掉「保留」标签 → 换一批时不再默认勾选、也不会被自动补回「保留」
     * （2026-12-28 用户口径：删了就永久算）。用户重新手动加「保留」时清回 false。
     */
    val keepSuppressed: Boolean = false,
    /** TA 的陌生人朋友圈（转正前不进主流、不占全局编号；转正时迁入 [WechatData.moments]）。 */
    val moments: List<WxMomentPost> = emptyList(),
    /** 三档作息（家/工作/常去，全是地图地点名引用）；null = 旧档没分配过，无回落。 */
    val routine: WxNearbyRoutine? = null,
    /** 未看的刷新变化（V6 §5.2：心情 / 地点 / 新朋友圈）；null = 没有未看变化。 */
    val changeMark: WxPersonChangeMark? = null,
) {
    /** 明着招揽（推销 / 招人，敲门几乎随时会来、开场即业务话术）。 */
    val isSoliciting: Boolean get() = shade == WX_SHADE_DARK ||
        profile.hidden.intent == WX_INTENT_SALES || profile.hidden.intent == WX_INTENT_RECRUIT
}

/** [WxNearbyPerson.shade] / [WxNearbyProfile.hidden] 的取值。 */
const val WX_SHADE_NONE = "none"
const val WX_SHADE_GRAY = "gray"
const val WX_SHADE_DARK = "dark"

/** 来意 intent 取值（V2 §6）。 */
const val WX_INTENT_CHAT = "chat"
const val WX_INTENT_DATING = "dating"
const val WX_INTENT_SALES = "sales"
const val WX_INTENT_RECRUIT = "recruit"
const val WX_INTENT_SEEK_HELP = "seekHelp"
const val WX_INTENT_NETWORK = "network"
const val WX_INTENT_CURIOSITY = "curiosity"

/** 全部合法来意；归一时不在此清单的按 [WX_INTENT_CHAT] 兜底。 */
val WX_INTENTS: Set<String> = setOf(
    WX_INTENT_CHAT, WX_INTENT_DATING, WX_INTENT_SALES, WX_INTENT_RECRUIT,
    WX_INTENT_SEEK_HELP, WX_INTENT_NETWORK, WX_INTENT_CURIOSITY,
)

/**
 * 第 1 / 3 类的结构化档案：只生成一次，之后所有上下文都从这里读。
 * V2 §5：明面与说话习惯字段直接可见；[hidden]（真实职业、经济、来意、秘密等）只进提示词，
 * 加好友后才在个人卡显示。[personality] / [relations] / [bio] 字段留在顶层（旧档兼容），
 * 展示与注入归隐藏层（加好友后才见）。
 */
@Serializable
data class WxNearbyProfile(
    // ---- 明面 ----
    /** 个性签名（列表卡片摘要优先显示它）。 */
    val signature: String = "",
    /** 具体年龄（岁）；0 = 旧档没有，UI 回落到 [ageBand]。 */
    val age: Int = 0,
    /** 年龄段（旧字段，只用于旧档兼容与回落显示；新生成只写 [age]）。 */
    val ageBand: String = "",
    /** **对外**表白的身份职业。 */
    val identity: String = "",
    val appearance: String = "",
    /** 身材：身高、体型、身材曲线与体态（具体描写）。 */
    val figure: String = "",
    // ---- 说话习惯 ----
    /** 说话方式总述。 */
    val speechStyle: String = "",
    /** 口头禅、惯用语。 */
    val catchphrase: String = "",
    /** 对陌生人的称呼习惯。 */
    val addressing: String = "",
    /** 回复节奏（秒回 / 隔几分钟 / 常已读不回 / 一次连发几条短句）。 */
    val replyRhythm: String = "",
    /** 标点、表情、语音习惯。 */
    val textHabit: String = "",
    // ---- 归隐藏层展示（字段留顶层，旧档兼容）----
    val personality: String = "",
    /** 社会关系：和世界 / 其他角色的关系（自由文本）。 */
    val relations: String = "",
    /** 和「我」（{{user}}）的关系（对应旧 WxContact.relation 的语义）。 */
    val relationToMe: String = "",
    val bio: String = "",
    // ---- 隐藏层 ----
    val hidden: WxNearbyHidden = WxNearbyHidden(),
) {
    /** 档案是否写有内容（全空 = 手动添加 / 旧档，调用方回落别的来源）。 */
    fun hasContent(): Boolean = signature.isNotBlank() || age > 0 || ageBand.isNotBlank() ||
        identity.isNotBlank() || appearance.isNotBlank() || figure.isNotBlank() ||
        speechStyle.isNotBlank() || catchphrase.isNotBlank() || addressing.isNotBlank() ||
        replyRhythm.isNotBlank() || textHabit.isNotBlank() || personality.isNotBlank() ||
        relations.isNotBlank() || relationToMe.isNotBlank() || bio.isNotBlank() ||
        hidden.jobReal.isNotBlank() || hidden.economy.isNotBlank() || hidden.hobbies.isNotBlank() ||
        hidden.loveStatus.isNotBlank() || hidden.schedule.isNotBlank() || hidden.socialClass.isNotBlank() ||
        hidden.intent != WX_INTENT_CHAT || hidden.intentDetail.isNotBlank() || hidden.secret.isNotBlank() ||
        hidden.weakness.isNotBlank()
}

/** 陌生人档案的隐藏层（V2 §5.1）：加好友前只进提示词，不显示。 */
@Serializable
data class WxNearbyHidden(
    /** 真实职业（与对外身份不同才有）。 */
    val jobReal: String = "",
    /** 经济状况（收入、消费、住处档次）。 */
    val economy: String = "",
    val hobbies: String = "",
    /** 感情状态。 */
    val loveStatus: String = "",
    /** 作息（早起型 / 夜猫子，几点在忙）。 */
    val schedule: String = "",
    /** 社会阶层 ∈ 底层|中产|富裕|公众人物。 */
    val socialClass: String = "",
    /** 来意（[WX_INTENTS] 之一；归一后落这里）。 */
    val intent: String = WX_INTENT_CHAT,
    /** 来意的具体说明（想拉客去哪家店、在推销什么）。 */
    val intentDetail: String = "",
    /** 秘密（不愿让陌生人知道的事）。 */
    val secret: String = "",
    /**
     * 弱点：能被拿捏的心理 / 情感软肋（吃软不吃硬、缺爱、怕被抛弃、荣誉心重、耳根子软……）。
     * 与 [secret] 区分：secret 是「藏着不说的某件事」，weakness 是「可被攻略的软肋」——
     * 是 AI 推进关系时的抓手；2026-12-28 起在档案「隐藏层」里也对用户展示
     * （附近人档案与联系人档案两处，此前只进提示词）。
     */
    val weakness: String = "",
)

/** 心情（档次 + 一句原因）。档次中文直接存：愉悦 / 平静 / 低落 / 烦躁 / 戒备。 */
@Serializable
data class WxMoodState(
    val mood: String = "",
    val reason: String = "",
)

/** 世界书条目引用（第 2 类角色的档案指针；类比联系人挂角色卡的 characterId）。 */
@Serializable
data class WxWorldBookRef(
    val bookId: String = "",
    val entryId: String = "",
)

/**
 * 陌生人临时会话的**运行时视图**（不落盘）：真实存储是 [WechatData.chats] 里的
 * [WxChat]（`nearbyPersonId` + `nearbyMeta`），本类只在 `NearbyChatStore` 的读写边界
 * 与打招呼纯函数之间转换。消息复用 [WxMessage]。
 */
data class WxGreetingChat(
    val personId: String = "",
    val messages: List<WxMessage> = emptyList(),
    /** 最后一次活动的刷新段 key。 */
    val lastActiveSegment: String = "",
    /** 对方明确结束了（聊几轮没兴趣）；结束后还能回看但不能继续发。 */
    val ended: Boolean = false,
    /** 最近一次 TA 主动敲门的原因（V2 §8：加好友后在个人卡显示；进打招呼提示词）。 */
    val knockReason: String = "",
    /** 最近一次敲门是本地兜底（AI 没写 / 名字绑不上时程序补的开场白），个人卡标注出来。 */
    val knockFallback: Boolean = false,
    /**
     * 最近一次敲门是否已在地图上被用户看到：false = 地图头像挂徽章；点开会话即置 true。
     * 默认 true 让老档不追溯亮徽章；新敲门落地时显式置 false（[WechatGreetingOps.applyKnockEvents]）。
     */
    val knockSeen: Boolean = true,
    /** 对方（AI）主动发来的加好友请求 / 理由 / 是否已处理（运行时视图，真实存储在 nearbyMeta）。 */
    val pendingFriendRequest: Boolean = false,
    val friendRequestReason: String = "",
    val friendRequestSettled: Boolean = false,
    /**
     * 已经看到过的消息条数（会话开头的前 N 条）：之后新来的消息算未读，回复按钮挂数字角标。
     * -1 = 旧档没记录 → 视为全部已读（不追溯亮角标）；新建会话从 0 起算；
     * 打开会话 / 自己发消息时置为当前 [messages] 条数。
     */
    val readMessageCount: Int = -1,
)

/** 一次世界书全量扫描的结果（找第 2 类角色）。 */
@Serializable
data class WxWorldBookScan(
    val bookId: String = "",
    val entryCount: Int = 0,
    val characterRefs: List<WxWorldBookRef> = emptyList(),
    val scannedAtMillis: Long = 0L,
    /** 扫描时视野条目 id 集合的稳定哈希（V3 §3.2；旧档为空 = 未记录，视为需要提醒）。 */
    val fingerprint: String = "",
    /**
     * 本轮被字数预算挤掉、**没扫到**的条目 id（2026-12-25）：指纹只记实际装载的条目，
     * 这些漏网的非空（红点保持亮），下一轮扫描再装载它们；全部装载时为空。
     */
    val pendingIds: List<String> = emptyList(),
)

// ---------------------------------------------------------------------------
// 同城动态 / 活动 / 氛围
// ---------------------------------------------------------------------------

/** 同城动态墙（BBS / 微博感；人群限定为附近的人 + 联系人 + 我）。 */
@Serializable
data class WxLocalFeed(
    val posts: List<WxFeedPost> = emptyList(),
)

/** 一条同城动态。 */
@Serializable
data class WxFeedPost(
    val id: String = "",
    /** 发帖人 id：附近的人 / 联系人 / "me"。 */
    val authorId: String = "",
    /** nearby | contact | me。 */
    val authorKind: String = "nearby",
    val text: String = "",
    /** AI 出的媒体提示词（生图版 = 生图提示词，视频版 = 视频提示词）；空 = 这条不带媒体。 */
    val imagePrompt: String = "",
    /** 媒体文件路径（图片 / 视频）；null = 还没生成。字段名沿用旧档。 */
    val imagePath: String? = null,
    /** 媒体种类：[WX_MSG_IMAGE]（默认）| [WX_MSG_VIDEO]（内容版本为视频版时）。 */
    val mediaType: String = WX_MSG_IMAGE,
    /** 媒体容器格式（png / mp4 …）。 */
    val format: String = "png",
    /** 视频封面首帧，相对数据根；图片为空。 */
    val posterPath: String = "",
    val createdAtMillis: Long = 0L,
    /** 发帖所在地点名（可空）。 */
    val placeName: String = "",
    /** 旧档迁移前存的地点 id；迁移器换算进 [placeName] 后不再读写。 */
    val placeId: String = "",
    /** 点赞人 id 列表（"me" = 我）。 */
    val likes: List<String> = emptyList(),
    val comments: List<WxFeedComment> = emptyList(),
    val fromAi: Boolean = false,
)

/** 一条动态评论（AI 会回复评论）。 */
@Serializable
data class WxFeedComment(
    val id: String = "",
    val authorId: String = "",
    val authorKind: String = "nearby",
    val text: String = "",
    val createdAtMillis: Long = 0L,
    val fromAi: Boolean = false,
    /**
     * 用户在自己以外的帖子下留了言、作者还没回（2026-12-26 改批量互动）：逐条落档，
     * 动态页顶部亮「待回复」，点「生成回复」一次请求统一处理；作者回复后清掉。
     */
    val awaitingReply: Boolean = false,
)

/** 一个活动（落地为微信群；「去现场」到点在卡片手动点）。 */
@Serializable
data class WxActivity(
    val id: String = "",
    val title: String = "",
    val description: String = "",
    /** 活动所在地点名。 */
    val placeName: String = "",
    /** 旧档迁移前存的地点 id；迁移器换算进 [placeName] 后不再读写。 */
    val placeId: String = "",
    val startMillis: Long = 0L,
    /** 发起人 id 与类型（nearby | contact | me）。 */
    val organizerId: String = "",
    val organizerKind: String = "nearby",
    /** 人数上限（含发起人），默认 6，发起时可调 2~10。 */
    val maxPeople: Int = 6,
    val participantIds: List<String> = emptyList(),
    /** open 报名中 | live 进行中 | ended 已结束。 */
    val status: String = "open",
    /** 落地的微信群 chatId；空 = 还没建群。 */
    val groupId: String = "",
    /**
     * 召集的性别要求（2026-12-26）：`any` 不限 / `maleOnly` 仅男性 / `femaleOnly` 仅女性 /
     * `ratio` 按比例（[maleRatio]:[femaleRatio]）。只写进召集提示词，app 不按它过滤 AI 的结果
     * （拍板：AI 挑错就错了，不做代码限制）。
     */
    val genderFilter: String = "any",
    /** 按比例时参照的男女份数（1~9）。 */
    val maleRatio: Int = 1,
    val femaleRatio: Int = 1,
)

/** 一条同城氛围事件（懒刷新时 AI 生成，影响心情 / 动态 / 话题 / 偶遇开场）。 */
@Serializable
data class WxLocalEvent(
    val text: String = "",
    /** 事件所在地点名。 */
    val placeName: String = "",
    /** 旧档迁移前存的地点 id；迁移器换算进 [placeName] 后不再读写。 */
    val placeId: String = "",
    /** 生效的刷新段 key。 */
    val segment: String = "",
)
