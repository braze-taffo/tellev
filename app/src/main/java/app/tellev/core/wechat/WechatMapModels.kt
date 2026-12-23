package app.tellev.core.wechat

import kotlinx.serialization.Serializable

/**
 * 微信「地图 / 附近的人」的全部持久化模型（设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md §18.3）。
 * 全部 [Serializable] 且字段带默认值：旧存档缺字段自动补默认，新档多字段向后兼容。
 */
// ---------------------------------------------------------------------------
// 地图
// ---------------------------------------------------------------------------

/** 一张地图（按微信会话各存一份）。[id] 同时是底图随机种子来源（同图稳定）。 */
@Serializable
data class WxMapData(
    val id: String = "",
    /** 世界 / 城市名与一句话风格（AI 初始化产出）。 */
    val worldName: String = "",
    val style: String = "",
    /** 地点词典（本地 + 远方都在这里；远方地点 region 非空、不进主图布局）。 */
    val places: List<WxPlace> = emptyList(),
    /** AI 基于世界观给的片区名（不兜底通用名；没给就不画片区名）。 */
    val districts: List<WxDistrict> = emptyList(),
    /** 远方区域（雾团），一区域一条描述。 */
    val fogRegions: List<WxFogRegion> = emptyList(),
    /** contactId → 默认地点表（保底作息模拟用）。 */
    val contactDefaults: Map<String, WxContactPlaces> = emptyMap(),
    /** 「我」的默认位置：本地地点 id，或远方区域名（二选一，另一个为空）。 */
    val myPlaceId: String = "",
    val myFogRegion: String = "",
    /** 最近一次坐标校验结果（「重新生成」弹层展示用）。 */
    val lastValidation: WxMapValidation? = null,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
)

/** 一个地点。坐标归一化 0..1；[x]/[y] < 0 表示 AI 没给坐标。 */
@Serializable
data class WxPlace(
    val id: String = "",
    val name: String = "",
    /** 类型 ∈ home|work|school|cafe|park|hospital|shop|road|other，决定图钉图标与配色。 */
    val type: String = "other",
    val x: Float = -1f,
    val y: Float = -1f,
    /** 所在道路（可空；同名地点连成同一条主路）。 */
    val road: String = "",
    /** "" = 本地主城；否则为远方区域名（进雾团）。 */
    val region: String = "",
    val description: String = "",
    /** 用户手动改过的名字（显示优先于 [name]，AI 重生成不覆盖）。 */
    val manualName: String? = null,
    /** ai | fallback（保底模板）。 */
    val source: String = "ai",
    /** 坐标被兜底修正过（校验弹层提示用）。 */
    val fixed: Boolean = false,
) {
    /** 图钉 / 标签上显示的名字：用户改名优先。 */
    val displayName: String get() = manualName ?: name
}

/** 一个片区（AI 给的名字 + 大致方位 / 覆盖哪些本地地点）。 */
@Serializable
data class WxDistrict(
    val name: String = "",
    val placeIds: List<String> = emptyList(),
    /** 方位一句话（如「城市南侧」），布局落位参考。 */
    val side: String = "",
)

/** 一个远方区域（画布边缘的一个雾团）。 */
@Serializable
data class WxFogRegion(
    val name: String = "",
    val description: String = "",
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
    val placeId: String = "",
    val code: String = "",
    val message: String = "",
)

// ---------------------------------------------------------------------------
// 附近的人
// ---------------------------------------------------------------------------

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
    /** 当前地点（本地为 WxPlace.id；远方可为空）。 */
    val placeId: String = "",
    /** 第 1 / 3 类的结构化档案；第 2 类留空（实时读世界书条目）。 */
    val profile: WxNearbyProfile = WxNearbyProfile(),
    val avatarPrompt: String = "",
    val avatarPath: String? = null,
    /** 当前心情；null = 还没刷新过。 */
    val mood: WxMoodState? = null,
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
    /** 转正后的正式联系人 id；null = 还没转正。 */
    val promotedContactId: String? = null,
    val createdAtMillis: Long = 0L,
)

/** 第 1 / 3 类的结构化档案：只生成一次，之后所有上下文都从这里读。 */
@Serializable
data class WxNearbyProfile(
    val identity: String = "",
    val appearance: String = "",
    /** 身材：身高、体型、身材曲线与体态（具体描写）。 */
    val figure: String = "",
    val personality: String = "",
    val speechStyle: String = "",
    /** 和世界 / 其他角色的关系（自由文本）。 */
    val relations: String = "",
    val bio: String = "",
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
 * 一个打招呼临时会话（半临时、非正式私聊）：不进 [WechatData.chats]、不挂未读角标。
 * 消息复用 [WxMessage]（文字 / 语音 / 图片都走现有解析管线）。
 */
@Serializable
data class WxGreetingChat(
    val personId: String = "",
    val messages: List<WxMessage> = emptyList(),
    /** 最后一次活动的刷新段 key。 */
    val lastActiveSegment: String = "",
    /** 对方明确结束了（聊几轮没兴趣）；结束后还能回看但不能继续发。 */
    val ended: Boolean = false,
)

/** 一次世界书全量扫描的结果（找第 2 类角色）。 */
@Serializable
data class WxWorldBookScan(
    val bookId: String = "",
    val entryCount: Int = 0,
    val characterRefs: List<WxWorldBookRef> = emptyList(),
    val scannedAtMillis: Long = 0L,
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
    /** AI 生图的提示词（配置了引擎才落图）。 */
    val imagePrompt: String = "",
    val imagePath: String? = null,
    val createdAtMillis: Long = 0L,
    /** 发帖所在地点（可空）。 */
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
)

/** 一个活动（落地为微信群；「去现场」到点在卡片手动点）。 */
@Serializable
data class WxActivity(
    val id: String = "",
    val title: String = "",
    val description: String = "",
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
)

/** 一条同城氛围事件（懒刷新时 AI 生成，影响心情 / 动态 / 话题 / 偶遇开场）。 */
@Serializable
data class WxLocalEvent(
    val text: String = "",
    val placeId: String = "",
    /** 生效的刷新段 key。 */
    val segment: String = "",
)
