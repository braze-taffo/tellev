package app.tellev.core.wechat

import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray

/**
 * 同城动态墙（M6，设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md §7 / §16）的纯逻辑：
 * 生成协议（动态 JSON 的提示词与解析）、用户发帖、点赞、评论与作者回复、互动建档提示。
 * 全部纯函数，JVM 可测；AI 调用走 `WechatComms.runModuleGeneration`
 * （实现在 `feature/wechat/feed/WxFeedModule.kt`，只拼参数与落盘）。
 *
 * 正文注入规则（§7）：本模块**不往 `WechatStoryBridge` 塞任何东西**——注入只由 M4 的
 * 档案条目负责；这里也绝不新增注入路径。
 */
internal object WechatLocalFeedOps {

    /** 动态墙保留的最大条数（新的在前，超出的从尾部丢）。 */
    const val MAX_POSTS = 30

    /** 单条动态的评论上限（模型 / 用户刷屏时截断，不让存档膨胀）。 */
    const val MAX_COMMENTS = 30

    /** 一次刷新生成的动态条数下限 / 上限（§7：3~6 条）。 */
    const val FEED_MIN = 3
    const val FEED_MAX = 6

    /** 作者类型（[WxFeedPost.authorKind]）：附近的人 | 联系人 | 我。 */
    const val KIND_NEARBY = "nearby"
    const val KIND_CONTACT = "contact"
    const val KIND_ME = "me"

    /** 作者回复单条的字数上限（模型偶尔写半段独白进来）。 */
    private const val REPLY_MAX_CHARS = 160

    /** 一条互动建档提示加进 recentNotes 后，小动态最多保留几条。 */
    const val MAX_RECENT_NOTES = 4

    /** 生成 / 回复请求的用户侧输入（systemPrompt 已带全部材料）。 */
    const val USER_TURN = "请按上面的要求生成，只输出一个 JSON 对象，不要额外说明。"
    const val COMMENT_REPLY_USER_TURN = "请按上面的要求回复，只输出一个 JSON 对象，不要额外说明。"

    // ----------------------------------------------------------------------
    // 输入材料
    // ----------------------------------------------------------------------

    /**
     * 动态刷新的**任务输入**（2026-12-25 拍板 #5 迁 runModuleTask 后）：背景材料
     * （角色卡 / 世界书 / 正文 / 聊天记录 / 同城动态 / 我）改由 [WxModuleContext] 按
     * `feedContext` 开关裁剪后整块进 materials 段，这里只留恒注的任务输入。
     */
    data class FeedInputs(
        /** 地点词典摘要（地点名供模型选）。 */
        val placeDigest: String = "",
        /** 可发帖的人的摘要（名字｜身份｜关系｜此刻在｜近况｜人设一句话），一段多行文本。 */
        val authorsDigest: String = "",
        /** 本刷新段的同城氛围事件（一行一条）。 */
        val localEvents: String = "",
        /** 我此刻在哪。 */
        val myPlaceName: String = "",
        /** 时段中文（凌晨 / 上午 / 下午 / 晚上）。 */
        val dayPart: String = "",
    )

    /** 送进生成请求的一个可发帖的人（附近的人或联系人）。 */
    data class FeedAuthor(
        val id: String,
        val name: String,
        /** [KIND_NEARBY] | [KIND_CONTACT]。 */
        val kind: String,
        /** 人设一句话（附近的人取档案 / 联系人取 persona）。 */
        val persona: String = "",
        val placeName: String = "",
        /** 近况（statusText 或心情原因），空 = 没刷过。 */
        val statusText: String = "",
    )

    /** 可发帖 / 可召集名单里的一项（拍板 #6：AI 抄名字，app 按名字对回人）。 */
    data class RosterEntry(
        /** 附近的人 id 或联系人 id。 */
        val id: String,
        /** 显示名（联系人备注优先；名单行与解析都用它）。 */
        val name: String,
        /** [KIND_NEARBY] | [KIND_CONTACT]。 */
        val kind: String,
    )

    /**
     * 可发帖 / 可召集名单（2026-12-25 拍板 #7：= 本地的附近的人 + 联系人，不引入别的陌生人；
     * 刷新动态 / 召集 / 手动选人弹层三处共用）。规则（拍板 #8）：
     *  1. 本地附近的人（`region` 为空），跳过已转正的（`promotedContactId` 非空——联系人是同一人）；
     *  2. 跳过「未转正但名字与某联系人相同」的附近条目（昵称 / 备注都认，[WechatContactMerge.mergeNameKey]）；
     *  3. 联系人（远方雾区的不发帖不召集——`placeRegion` 非空跳过）；
     *  4. 按显示名去重，同名联系人只留档案更全的一个；
     *  5. 显示名 = `displayName()`（备注优先，UI 上动态作者也显示备注）。
     */
    fun roster(data: WechatData): List<RosterEntry> {
        val contactNameKeys = data.contacts
            .flatMap { listOf(WechatContactMerge.mergeNameKey(it.nickname), WechatContactMerge.mergeNameKey(it.displayName())) }
            .filter { it.isNotEmpty() }
            .toSet()
        val nearbyEntries = data.nearbyPeople
            .filter { it.region.isBlank() && it.promotedContactId == null }
            .filter { it.name.isNotBlank() && WechatContactMerge.mergeNameKey(it.name) !in contactNameKeys }
            .map { RosterEntry(it.id, it.name, KIND_NEARBY) }
        // 同名联系人只留档案更全的一个（昵称 / 备注任一键撞上都算同名；取巧但稳定的丰富度：
        // persona + relation + 档案关键字段总长）。先按丰富度选胜者，再按原联系人顺序输出。
        val keptIds = mutableSetOf<String>()
        val takenKeys = mutableSetOf<String>()
        for (contact in data.contacts.filter { it.placeRegion.isBlank() }.sortedByDescending { contactRichness(it) }) {
            val keys = listOf(
                WechatContactMerge.mergeNameKey(contact.nickname),
                WechatContactMerge.mergeNameKey(contact.displayName()),
            ).filter { it.isNotEmpty() }
            if (keys.any { it in takenKeys }) continue
            keptIds += contact.id
            takenKeys += keys
        }
        val contactEntries = data.contacts
            .filter { it.placeRegion.isBlank() && it.id in keptIds }
            .map { RosterEntry(it.id, it.displayName(), KIND_CONTACT) }
        // 整体再按显示名去重（附近先来先留，防两条同名）。
        val seen = mutableSetOf<String>()
        return (nearbyEntries + contactEntries).filter {
            WechatContactMerge.mergeNameKey(it.name).takeIf { key -> key.isNotEmpty() && seen.add(key) } != null
        }
    }

    /** 联系人档案丰富度（同名去重留谁用）：persona / 关系 / 档案明面字段的字符总量。 */
    private fun contactRichness(contact: WxContact): Int =
        contact.persona.length + contact.relation.length +
            with(contact.profile) { identity.length + appearance.length + bio.length + personality.length }

    /**
     * 名字 → 名单项（拍板 #6：AI 写名字照抄名单，app 按名字对回人）。精确命中（trim + 归一化
     * + 大小写折叠）优先；否则唯一包含匹配（AI 写的名字是某项的子串或反过来，且只命中一个）；
     * 都不中或命中多个返回 null（调用方丢弃——旧帖作者解析失败静默跳过，拍板 #12）。
     */
    fun resolveRosterName(roster: List<RosterEntry>, raw: String): RosterEntry? {
        val key = WechatContactMerge.mergeNameKey(raw)
        if (key.isEmpty()) return null
        roster.firstOrNull { WechatContactMerge.mergeNameKey(it.name) == key }?.let { return it }
        return roster.filter {
            val name = WechatContactMerge.mergeNameKey(it.name)
            name.isNotEmpty() && (name.contains(key) || key.contains(name))
        }.singleOrNull()
    }

    // ----------------------------------------------------------------------
    // 生成协议
    // ----------------------------------------------------------------------

    /**
     * 动态刷新的提示词（三段式，2026-12-25 拍板 #5 迁 runModuleTask）：让 AI 以附近的人与
     * 联系人的口吻发 [count] 条小动态（BBS / 微博感），贴人设、地点、时段与最近剧情；可顺带
     * 发起活动（活动协议在同一次回复里解析）。
     *
     * [tier] 是内容版本（[WX_TIERS]）：文字版不带任何媒体字段，生图版要 imagePrompt，
     * 视频版要 videoPrompt —— 与单聊 / 群聊 / 朋友圈同一套约定。
     * [ctx] 是 `feedContext` 裁过的材料（拍板 #5）：角色卡 / 世界书 / 正文 / 聊天记录 /
     * 同城动态（已有动态摘要，AI 靠它避开选题重复）/ 我。
     * [myName] 只用于「不要替用户发帖」一句。
     */
    fun buildFeedPrompt(
        inputs: FeedInputs,
        count: Int,
        myName: String,
        tier: String = WX_TIER_IMAGE,
        ctx: WxModuleContext = WxModuleContext(),
    ): WxModulePrompt {
        val normalized = normalizeTier(tier)
        val head = wxModulePromptHead(WxModuleTaskKinds.FEED) + "\n\n" +
            "你在为微信「同城动态」按世界观生成一个小动态墙（BBS / 微博感）。发帖的人都是" +
            "世界观里真实活在这座城市的人（附近的人与用户的好友），不是泛泛路人；" +
            when (normalized) {
                WX_TIER_TEXT -> "这个版本不配图也不配视频：每条只写文字，不要输出媒体字段。"
                WX_TIER_IMAGE -> "每条动态可以配一张图：imagePrompt 写英文生图提示词，画面要贴发帖人与本地场景。"
                else -> "每条动态可以配一段短视频：videoPrompt 写英文视频提示词，描述 3~5 秒的一镜画面。"
            } +
            "\n每条动态都要贴发帖人的人设、此刻地点、时段和最近剧情，像随手发的。"
        val materials = wxModuleMaterials(
            // 背景材料节（feedContext 开关裁过，空节自动跳过）。
            ctx.toText(listOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
                WxModuleMaterials.CHATS, WxModuleMaterials.FEED, WxModuleMaterials.ME)),
            buildString {
                if (inputs.placeDigest.isNotBlank()) {
                    appendLine("【地点词典】placeName 只能从下面的地名里选：")
                    appendLine(inputs.placeDigest)
                }
                if (inputs.authorsDigest.isNotBlank()) {
                    appendLine("【可发帖的人】author 名字只能从下面这些名字里一字不差地选：")
                    appendLine(inputs.authorsDigest)
                }
                if (inputs.localEvents.isNotBlank()) {
                    appendLine("【本时段同城事件】（动态可以呼应，别逐条复读）")
                    appendLine(inputs.localEvents)
                }
                if (inputs.myPlaceName.isNotBlank()) {
                    appendLine("【用户现在在哪】${inputs.myPlaceName}")
                }
                if (inputs.dayPart.isNotBlank()) {
                    appendLine("【现在是】${inputs.dayPart}")
                }
            }.trim(),
        )
        val task = buildString {
            appendLine("【要求】")
            appendLine("* 生成 $count 条动态，作者互不相同、内容互不重复。")
            // V2 §10.9：带招揽来意的人夜里会发招揽帖。
            appendLine("* 带招揽来意（sales / recruit）的人夜里会发招揽帖，帖子要像那个人会发的（明面身份为主、")
            appendLine("  露一点钩子），不要群发广告腔。")
            if (myName.isNotBlank()) {
                appendLine("* 不要替用户（$myName）发帖，用户自己会发。")
            }
            when (normalized) {
                WX_TIER_TEXT -> appendLine("* 每条字段：author（名字照抄【可发帖的人】）、text（一两句话，可带语气词 / 表情文字）、placeName（从地点词典选地名；没有合适的给空串）。")
                WX_TIER_IMAGE -> appendLine("* 每条字段：author（名字照抄【可发帖的人】）、text（一两句话，可带语气词 / 表情文字）、imagePrompt（英文生图提示词，配图画面；没有合适的给空串）、placeName（从地点词典选地名；没有合适的给空串）。")
                else -> appendLine("* 每条字段：author（名字照抄【可发帖的人】）、text（一两句话，可带语气词 / 表情文字）、videoPrompt（英文视频提示词，3~5 秒一镜的画面；没有合适的给空串）、placeName（从地点词典选地名；没有合适的给空串）。")
            }
            appendLine("* 可以顺带让其中 0~1 人发起一个同城活动（凑局 / 招人），字段：author、title、description、placeName、inHours（几小时后开始，写 0.5~48 的数字，如 2 或 2.5，不要写「2小时后」）、maxPeople（写数字 2~10）。")
            val mediaField = when (normalized) {
                WX_TIER_TEXT -> ""
                WX_TIER_IMAGE -> ",\"imagePrompt\""
                else -> ",\"videoPrompt\""
            }
            appendLine("只输出 JSON：{\"posts\":[{\"author\",\"text\"$mediaField,\"placeName\"}],\"activities\":[{\"author\",\"title\",\"description\",\"placeName\",\"inHours\",\"maxPeople\"}]}")
        }
        return WxModulePrompt(head = head, materials = materials, task = task)
    }

    /** 一条解析出的动态草稿（模块转成 [WxFeedPost] 落档）。 */
    data class FeedDraft(
        val authorId: String = "",
        /** [KIND_NEARBY] | [KIND_CONTACT]（按传入的作者表定）。 */
        val authorKind: String = KIND_NEARBY,
        val text: String = "",
        /** 媒体提示词（生图版 = 生图提示词，视频版 = 视频提示词）；空 = 不带媒体。 */
        val imagePrompt: String = "",
        /** [WX_MSG_IMAGE] | [WX_MSG_VIDEO]（按解析时的内容版本定）。 */
        val mediaType: String = WX_MSG_IMAGE,
        val placeName: String = "",
    )

    
    /**
     * 解析动态刷新回复。校验（§7）：author（名字，拍板 #6）经 [resolveRosterName] 对不回
     * 名单的整条丢弃；text 为空的丢弃；同一作者同文本去重；placeName 不在 [validPlaceNames]
     * 里则置空。[tier] 决定取哪个媒体字段、落哪种媒体：文字版忽略媒体，生图版取 imagePrompt，
     * 视频版取 videoPrompt（模型把两者混杂时只认本版本要的那一个）。
     */
    fun parseFeedDrafts(
        reply: String,
        roster: List<RosterEntry>,
        validPlaceNames: Set<String> = emptySet(),
        tier: String = WX_TIER_IMAGE,
    ): List<FeedDraft> {
        val normalized = normalizeTier(tier)
        val mediaType = if (normalized == WX_TIER_VIDEO) WX_MSG_VIDEO else WX_MSG_IMAGE
        val obj = replyJsonObject(reply) ?: return emptyList()
        val array = runCatching { obj["posts"]?.jsonArray }.getOrNull() ?: return emptyList()
        val out = mutableListOf<FeedDraft>()
        val seen = mutableSetOf<String>()
        for (element in array) {
            // 逐字段宽容读取（[WechatJson]）：一条帖里某个字段类型漂移只丢这条，不再整块解码失败。
            val post = element as? JsonObject ?: continue
            val entry = resolveRosterName(roster, post.text("author").ifBlank { post.text("authorId") }) ?: continue
            val text = post.text("text").trim()
            if (text.isEmpty()) continue
            val key = "${entry.id}|$text"
            if (key in seen) continue
            seen += key
            val mediaPrompt = when (normalized) {
                WX_TIER_TEXT -> ""
                WX_TIER_VIDEO -> post.text("videoPrompt")
                else -> post.text("imagePrompt")
            }
            out += FeedDraft(
                authorId = entry.id,
                authorKind = entry.kind,
                text = text,
                imagePrompt = mediaPrompt,
                mediaType = mediaType,
                placeName = post.text("placeName").takeIf { it in validPlaceNames } ?: "",
            )
        }
        return out
    }

    /**
     * 回复是不是一份可用的动态 JSON（runModuleTask 预设路径的 [WxModuleTask.validate] 用）：
     * 能抠出 posts 或 activities 数组（键在即可，空数组也算模型按协议出的）。
     */
    fun hasFeedPayload(reply: String): Boolean {
        val obj = replyJsonObject(reply) ?: return false
        return listOf("posts", "activities").any { key ->
            runCatching { obj[key]?.jsonArray }.getOrNull() != null
        }
    }

    /**
     * 把一次刷新的动态落进存档（纯函数）：新的在前、旧的跟在后面，超出 [MAX_POSTS] 从尾部丢；
     * 用户自己发的帖 / 用户赞过的帖不会被这次刷新顶掉（只是往后排）。
     */
    fun applyFeedRefresh(data: WechatData, drafts: List<FeedDraft>, nowMillis: Long): WechatData {
        if (drafts.isEmpty()) return data
        val fresh = drafts.mapIndexed { index, draft ->
            WxFeedPost(
                id = newId(),
                authorId = draft.authorId,
                authorKind = draft.authorKind,
                text = draft.text,
                imagePrompt = draft.imagePrompt,
                mediaType = draft.mediaType,
                createdAtMillis = nowMillis + index,
                placeName = draft.placeName,
                fromAi = true,
            )
        }
        val merged = (fresh + data.localFeed?.posts.orEmpty()).take(MAX_POSTS)
        return data.copy(localFeed = WxLocalFeed(posts = merged))
    }

    // ----------------------------------------------------------------------
    // 用户动作（发帖 / 点赞 / 评论）
    // ----------------------------------------------------------------------

    /** 用户发帖：authorKind="me"，插到最前；空文本原样返回。 */
    fun withUserPost(data: WechatData, text: String, placeName: String, nowMillis: Long): WechatData {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return data
        val post = WxFeedPost(
            id = newId(),
            authorId = WX_ME,
            authorKind = KIND_ME,
            text = trimmed,
            createdAtMillis = nowMillis,
            placeName = placeName.takeIf { it.isNotBlank() } ?: "",
        )
        val posts = (listOf(post) + data.localFeed?.posts.orEmpty()).take(MAX_POSTS)
        return data.copy(localFeed = WxLocalFeed(posts = posts))
    }

    /** 点赞开关：「me」进出 [WxFeedPost.likes]；帖子不在档原样返回。 */
    fun withToggledLike(data: WechatData, postId: String): WechatData = data.copy(
        localFeed = data.localFeed?.let { feed ->
            feed.copy(
                posts = feed.posts.map { post ->
                    if (post.id != postId) post
                    else if (WX_ME in post.likes) post.copy(likes = post.likes - WX_ME)
                    else post.copy(likes = post.likes + WX_ME)
                },
            )
        },
    )

    /** 用户评论落档（追加到该帖评论区尾部）；帖子不在档 / 空文本原样返回。 */
    fun withUserComment(data: WechatData, postId: String, text: String, nowMillis: Long): WechatData {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return data
        return data.copy(
            localFeed = data.localFeed?.let { feed ->
                feed.copy(
                    posts = feed.posts.map { post ->
                        if (post.id != postId) post
                        else post.copy(
                            comments = (post.comments + WxFeedComment(
                                id = newId(),
                                authorId = WX_ME,
                                authorKind = KIND_ME,
                                text = trimmed,
                                createdAtMillis = nowMillis,
                                // 2026-12-26：评论先只落本地，攒成「待回复」等批量生成；
                                // 自己发的帖 / 作者已注销的帖没人可回，不标记。
                                awaitingReply = isReplyableAuthor(data, post),
                            )).takeLast(MAX_COMMENTS),
                        )
                    },
                )
            },
        )
    }

    // ----------------------------------------------------------------------
    // 批量互动（2026-12-26：评论只落本地，点「生成回复」一次请求处理全部欠回复的帖子）
    // ----------------------------------------------------------------------

    /** 一帖是否还有能回评论的作者（自己发的帖 / 作者已注销的帖不算）。 */
    fun isReplyableAuthor(data: WechatData, post: WxFeedPost): Boolean = when {
        post.authorId == WX_ME || post.authorKind == KIND_ME -> false
        post.authorKind == KIND_CONTACT -> data.contact(post.authorId) != null
        else -> data.nearbyPeople.any { it.id == post.authorId }
    }

    /** 送进批量回复请求的一帖（[comments] = 该帖下用户还没被回复的评论文本）。 */
    data class PendingInteraction(
        val postId: String,
        val author: FeedAuthor,
        val postText: String,
        val placeName: String,
        /** 用户在该帖下等待回复的评论（1~N 条，按时间先后）。 */
        val comments: List<String>,
        /** 这次请求覆盖的评论 id：落档时只清这些，生成期间新加的评论继续待回复。 */
        val commentIds: Set<String>,
        /** 同一作者其他被用户点过赞的动态摘要（只作为「对方已经知道」的背景，不要求回复）。 */
        val likedPosts: List<String> = emptyList(),
    )

    /** 待回复数（动态页顶部提示条显示；作者已注销 / 自己发的帖不计）。 */
    fun awaitingCount(data: WechatData): Int =
        data.localFeed?.posts.orEmpty()
            .filter { isReplyableAuthor(data, it) }
            .sumOf { post -> post.comments.count { it.authorId == WX_ME && it.awaitingReply } }

    /** 按帖子聚合待回复评论（保持帖子在墙上的顺序；作者不可回的帖跳过）。 */
    fun pendingInteractions(data: WechatData): List<Pair<WxFeedPost, List<WxFeedComment>>> =
        data.localFeed?.posts.orEmpty().filter { isReplyableAuthor(data, it) }.mapNotNull { post ->
            val comments = post.comments.filter { it.authorId == WX_ME && it.awaitingReply && it.text.isNotBlank() }
            if (comments.isEmpty()) null else post to comments
        }

    /**
     * 批量回复的提示词：一次让各帖作者分别回用户在自己帖下的评论。帖子用 1..N 编号引用
     * （模型对名字 / 帖子文本敏感，对内部 id 不敏感）；作者可能不是同一人，明确要求不串人设。
     */
    fun buildBatchReplyPrompt(
        items: List<PendingInteraction>,
        myName: String,
        dayPart: String,
        ctx: WxModuleContext = WxModuleContext(),
    ): WxModulePrompt {
        // 注意：模块任务首条已声明「不是角色扮演」，这里不要再用「扮演」措辞。
        val head = wxModulePromptHead(WxModuleTaskKinds.FEED_INTERACTIONS) + "\n\n" +
            "微信「同城动态」里，用户在多条动态下留了言。下面每帖只由该帖作者本人给出回复；" +
            "不同帖子的作者可能不是同一个人，不要串人设、不要替别人回复。"
        val materials = wxModuleMaterials(
            ctx.toText(listOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY)),
            buildString {
                items.forEachIndexed { index, item ->
                    if (index > 0) appendLine()
                    appendLine("【第 ${index + 1} 帖 · 作者：${item.author.name}】")
                    appendLine("你的档案：${item.author.persona.ifBlank { "（世界观里的普通人，按名字贴合）" }}")
                    if (item.author.statusText.isNotBlank()) appendLine("你最近在干啥：${item.author.statusText}")
                    if (item.placeName.isNotBlank()) appendLine("你此刻的位置：${item.placeName}")
                    if (dayPart.isNotBlank()) appendLine("现在是：$dayPart")
                    appendLine("你发的动态：${item.postText}")
                    appendLine("用户（$myName）的评论：")
                    item.comments.forEach { appendLine("- $it") }
                    if (item.likedPosts.isNotEmpty()) {
                        appendLine("（用户还赞过你的其他动态：${item.likedPosts.joinToString("；") { clipFeed(it) }}——对方已经知道，不用专门道谢。）")
                    }
                }
            }.trim(),
        )
        val task = "【输出要求】按每帖作者的人设回复用户在该帖下的评论，每帖 1~2 条（可以接住一句再追问，" +
            "也可以调侃 / 呛回去），不写别人的反应。只输出 JSON：{\"replies\":[{\"post\":1,\"text\":\"…\"}]}，" +
            "post 是上面帖子的编号（1 起）；每条不超过 $REPLY_MAX_CHARS 字；只回上面列出的帖子，不要解释。"
        return WxModulePrompt(head = head, materials = materials, task = task)
    }

    /** 批量回复的解析结果：帖子编号（1 起）→ 文本。 */
    data class BatchReply(val postIndex: Int, val text: String)

    /** 解析批量回复：坏 JSON / 编号越界 / 文本空 → 丢弃该项；每帖最多 2 条。 */
    fun parseBatchReplies(reply: String, postCount: Int): List<BatchReply> {
        val obj = replyJsonObject(reply) ?: return emptyList()
        val array = runCatching { obj["replies"]?.jsonArray }.getOrNull() ?: return emptyList()
        val out = mutableListOf<BatchReply>()
        for (element in array) {
            val item = element as? JsonObject ?: continue
            // 宽容读取编号：模型可能写 "1"、"1号"、"第1帖"、1.0（与全仓 WechatJson 口径一致）。
            val index = item.intOrNull("post") ?: continue
            if (index !in 1..postCount) continue
            val text = item.text("text").trim().take(REPLY_MAX_CHARS)
            if (text.isEmpty()) continue
            if (out.count { it.postIndex == index } >= 2) continue
            if (out.any { it.postIndex == index && it.text == text }) continue
            out += BatchReply(index, text)
        }
        return out
    }

    /** 回复是不是一份可用的批量 JSON（预设路径 validate 用）。 */
    fun hasBatchReplyPayload(reply: String): Boolean {
        val obj = replyJsonObject(reply) ?: return false
        return runCatching { obj["replies"]?.jsonArray }.getOrNull() != null
    }

    /**
     * 批量回复落档：编号对回这次请求的帖子（1 起），作者沿用帖子作者，用户待回复评论清标记。
     * 返回 (新数据, 有回复的附近人作者 id，用于互动建档)。
     */
    fun withBatchReplies(
        data: WechatData,
        items: List<PendingInteraction>,
        replies: List<BatchReply>,
        nowMillis: Long,
    ): Pair<WechatData, Set<String>> {
        if (replies.isEmpty()) return data to emptySet()
        val byPost = replies.groupBy { it.postIndex }
        val updatedAuthors = mutableSetOf<String>()
        var next = data
        items.forEachIndexed { index, item ->
            val texts = byPost[index + 1]?.map { it.text }.orEmpty()
            if (texts.isEmpty()) return@forEachIndexed
            val before = next.localFeed?.posts?.firstOrNull { it.id == item.postId } ?: return@forEachIndexed
            val fresh = texts.take(2).mapIndexed { offset, text ->
                WxFeedComment(
                    id = newId(),
                    authorId = before.authorId,
                    authorKind = before.authorKind,
                    text = text,
                    createdAtMillis = nowMillis + offset,
                    fromAi = true,
                )
            }
            next = next.copy(
                localFeed = next.localFeed?.let { feed ->
                    feed.copy(
                        posts = feed.posts.map { post ->
                            if (post.id != item.postId) post
                            else post.copy(
                                comments = (post.comments + fresh).takeLast(MAX_COMMENTS).map { comment ->
                                    // 只清这次请求真正覆盖的评论；生成期间新加的评论继续待回复。
                                    if (comment.id in item.commentIds) comment.copy(awaitingReply = false) else comment
                                },
                            )
                        },
                    )
                },
            )
            if (item.author.kind == KIND_NEARBY) updatedAuthors += item.author.id
        }
        return next to updatedAuthors
    }

    /** 指定帖子下用户的待回复标记清掉（作者已注销、没人可回时用，避免提示条永远不消失）。 */
    fun clearAwaitingForPosts(data: WechatData, postIds: Set<String>): WechatData {
        if (postIds.isEmpty()) return data
        val feed = data.localFeed ?: return data
        val cleaned = feed.posts.map { post ->
            if (post.id !in postIds) post
            else post.copy(
                comments = post.comments.map {
                    if (it.authorId == WX_ME) it.copy(awaitingReply = false) else it
                },
            )
        }
        return data.copy(localFeed = feed.copy(posts = cleaned))
    }

    private fun clipFeed(text: String): String {
        val oneLine = text.trim().replace('\n', ' ')
        return if (oneLine.length <= 40) oneLine else oneLine.take(40) + "…"
    }

    /**
     * 互动建档（§7 互动影响好感 / 心情；附近的人没有好感字段）：给作者的小动态里记一条
     * 「和用户在动态下聊了几句」，后续打招呼 / 刷新的表情都用得上。只对附近的人落档
     * （联系人的近况走正文）。
     */
    fun withFeedChatNote(data: WechatData, personId: String, note: String = "和用户在动态下聊了几句"): WechatData = data.copy(
        nearbyPeople = data.nearbyPeople.map {
            if (it.id != personId) it
            else it.copy(
                recentNotes = (listOf(note) + it.recentNotes).distinct().take(MAX_RECENT_NOTES),
                interacted = true,
            )
        },
    )

    // ----------------------------------------------------------------------
    // 展示辅助（UI / 提示词共用的纯函数）
    // ----------------------------------------------------------------------

    /** 动态作者显示名：我 → 昵称；附近的人 / 联系人按档取名；查不到返回 null（UI 显示「已注销」）。 */
    fun authorName(data: WechatData, authorId: String, authorKind: String): String? = when {
        authorId == WX_ME || authorKind == KIND_ME -> data.userInfo.nickname.ifBlank { "User" }
        authorKind == KIND_CONTACT -> data.contact(authorId)?.displayName()
        else -> data.nearbyPeople.firstOrNull { it.id == authorId }?.name
    }

    /** 动态作者对应的附近的人（打招呼 / 互动建档用）；联系人或我返回 null。 */
    fun authorPerson(data: WechatData, authorId: String): WxNearbyPerson? =
        data.nearbyPeople.firstOrNull { it.id == authorId }

    /** 一条动态是否还能「打招呼」：作者是附近的人且未转正（转正后走私聊）。 */
    fun canGreetAuthor(data: WechatData, post: WxFeedPost): Boolean {
        if (post.authorId == WX_ME || post.authorKind != KIND_NEARBY) return false
        val person = authorPerson(data, post.authorId) ?: return false
        return person.promotedContactId == null
    }

    /**
     * 动态作者对应的私聊联系人 id（卡片上「发消息」跳转用）：联系人作者直接用作者 id
     * （联系人已被删则 null）；附近的人作者取转正后的联系人 id（未转正 / 查不到 null）。
     */
    fun chatContactIdFor(data: WechatData, post: WxFeedPost): String? = when {
        post.authorId == WX_ME || post.authorKind == KIND_ME -> null
        post.authorKind == KIND_CONTACT -> post.authorId.takeIf { data.contact(it) != null }
        else -> authorPerson(data, post.authorId)?.promotedContactId?.takeIf { it.isNotBlank() }
    }

    /** 新 id（动态 / 评论共用；`wxf-` 短码，与消息的 `wx-` / 打招呼的 `g-` 区分）。 */
    fun newId(): String = "wxf-" + UUID.randomUUID().toString().substring(0, 8)

    /** 从回复里抠出 JSON 对象：剥代码栅栏，取首个 `{` 到最后一个 `}`。坏 JSON 返回 null。 */
    internal fun replyJsonObject(reply: String): JsonObject? = WechatNearbyGenerator.replyJsonObject(reply)

    // ----------------------------------------------------------------------
    // 配图落档（AI 发图提示词 → 后台生图 → 回填 imagePath）
    // ----------------------------------------------------------------------

    /**
     * 还缺配图的动态：有 [WxFeedPost.imagePrompt]、[WxFeedPost.imagePath] 为空、
     * 且不在 [attempted]（本次会话已失败过的帖，避免每次进 tab 反复撞生图引擎）。
     */
    fun postsAwaitingImage(data: WechatData, attempted: Set<String> = emptySet()): List<WxFeedPost> =
        data.localFeed?.posts.orEmpty().filter {
            it.imagePrompt.isNotBlank() && it.imagePath.isNullOrBlank() && it.id !in attempted
        }

    /**
     * 给指定动态回填媒体路径（帖不在档 / 空路径 / 已有媒体原样返回）。[format] / [posterPath]
     * 由生成结果带上：视频是 mp4 + 首帧封面，图片沿用 png。
     */
    fun withPostImage(
        data: WechatData,
        postId: String,
        imagePath: String,
        format: String = "",
        posterPath: String = "",
    ): WechatData {
        if (imagePath.isBlank()) return data
        val feed = data.localFeed ?: return data
        if (feed.posts.none { it.id == postId && it.imagePath.isNullOrBlank() }) return data
        return data.copy(
            localFeed = feed.copy(
                posts = feed.posts.map {
                    if (it.id != postId || !it.imagePath.isNullOrBlank()) it
                    else it.copy(
                        imagePath = imagePath,
                        format = format.ifBlank { it.format },
                        posterPath = posterPath,
                    )
                },
            ),
        )
    }
}
