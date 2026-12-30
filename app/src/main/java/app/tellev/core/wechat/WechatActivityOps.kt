package app.tellev.core.wechat

import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray

/**
 * 活动 / 临时群聊（M6，设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md §9 / §16）的纯逻辑：
 * 发布（用户 / AI）、报名（AI 挑人 / 手动勾选）、落地微信群、状态流转（open→live→ended）、
 * 「去现场」的多角色偶遇开场提示词。全部纯函数，JVM 可测；AI 调用走
 * `WechatComms.runModuleGeneration`，落群复用 `WechatGreetingOps.promoteToContact`。
 */
internal object WechatActivityOps {

    /** 人数上限的取值范围与默认值（§9：默认 6，发起时可调 2~10）。 */
    const val MIN_PEOPLE = 2
    const val MAX_PEOPLE = 10
    const val DEFAULT_PEOPLE = 6

    /** 进行中的活动到结束的时长（§9：开始 + 2 小时）。 */
    const val DURATION_MILLIS: Long = 2L * 60 * 60 * 1000

    /** 状态值（[WxActivity.status]）：报名中 | 进行中 | 已结束。 */
    const val STATUS_OPEN = "open"
    const val STATUS_LIVE = "live"
    const val STATUS_ENDED = "ended"

    /** 用户发起的活动：发起人就是「我」。 */
    const val ORGANIZER_ME = "me"

    /** 召集 / 建群开场 / 去现场请求的用户侧输入（systemPrompt 已带全部材料）。 */
    const val USER_TURN = "请按上面的要求输出，不要额外说明。"
    /** 开场类（非 JSON 输出）的用户侧输入。 */
    const val OPENING_USER_TURN = "请按上面的要求输出那几行，不要额外说明。"

    /** 「去现场」开场的字数上限（贴进正文输入框的一段，别写成小作文）。 */
    private const val OPENING_MAX_CHARS = 400

    /** 活动发布的三个时间档（简化：不从完整时间选择器走）。 */
    const val BUCKET_SOON = "soon"
    const val BUCKET_TONIGHT = "tonight"
    const val BUCKET_TOMORROW = "tomorrow"

    /** 召集性别要求（[WxActivity.genderFilter]）：不限 / 仅男性 / 仅女性 / 按比例。 */
    const val GENDER_ANY = "any"
    const val GENDER_MALE_ONLY = "maleOnly"
    const val GENDER_FEMALE_ONLY = "femaleOnly"
    const val GENDER_RATIO = "ratio"

    /** 按比例时男女份数的取值范围（1~9）。 */
    const val RATIO_MIN = 1
    const val RATIO_MAX = 9

    // ----------------------------------------------------------------------
    // 发布
    // ----------------------------------------------------------------------

    /** 时间档 → 开始时刻（微信时间）：1 小时后 / 今晚 20:00（已过则 2 小时后）/ 明天 10:00。 */
    fun resolveStartMillis(nowMillis: Long, bucket: String): Long {
        val zone = ZoneId.systemDefault()
        val base = Instant.ofEpochMilli(nowMillis).atZone(zone)
        return when (bucket) {
            BUCKET_TONIGHT -> {
                val tonight = base.withHour(20).withMinute(0).withSecond(0).withNano(0)
                if (tonight.toInstant().toEpochMilli() > nowMillis) tonight.toInstant().toEpochMilli()
                else nowMillis + 2L * 60 * 60 * 1000
            }
            BUCKET_TOMORROW ->
                base.plusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli()
            else -> nowMillis + 60L * 60 * 1000
        }
    }

    /**
     * 用户发起一个活动：organizer = 我、status = open，落 [WechatData.activities]。
     * [maxPeople] 收到 [MIN_PEOPLE]~[MAX_PEOPLE]（越界取边界）；空标题返回原档。
     */
    fun withUserActivity(
        data: WechatData,
        title: String,
        description: String,
        placeName: String,
        startMillis: Long,
        maxPeople: Int,
        nowMillis: Long,
        /** 召集性别要求（发布表单选；默认不限）。见 [normalizeGenderFilter]。 */
        genderFilter: String = GENDER_ANY,
        /** 按比例时男女份数（1~[RATIO_MAX]）。 */
        maleRatio: Int = RATIO_MIN,
        femaleRatio: Int = RATIO_MIN,
    ): WechatData {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return data
        val activity = WxActivity(
            id = newId(),
            title = trimmed,
            description = description.trim(),
            placeName = placeName,
            startMillis = startMillis,
            organizerId = WX_ME,
            organizerKind = ORGANIZER_ME,
            maxPeople = maxPeople.coerceIn(MIN_PEOPLE, MAX_PEOPLE),
            status = STATUS_OPEN,
            genderFilter = normalizeGenderFilter(genderFilter),
            maleRatio = maleRatio.coerceIn(RATIO_MIN, RATIO_MAX),
            femaleRatio = femaleRatio.coerceIn(RATIO_MIN, RATIO_MAX),
        )
        return data.copy(activities = data.activities + activity)
    }

    /** 性别要求值兜底：四个已知值原样返回，旧档 / 坏值按「不限」。 */
    fun normalizeGenderFilter(value: String?): String = when (value) {
        GENDER_MALE_ONLY, GENDER_FEMALE_ONLY, GENDER_RATIO -> value
        else -> GENDER_ANY
    }

    /**
     * 比例档的生效男女份数（越界值收敛到 [RATIO_MIN]~[RATIO_MAX]）。
     * 召集提示词与活动卡显示共用这一份口径，避免两处数字对不上。
     */
    fun genderRatio(activity: WxActivity): Pair<Int, Int> =
        activity.maleRatio.coerceIn(RATIO_MIN, RATIO_MAX) to
            activity.femaleRatio.coerceIn(RATIO_MIN, RATIO_MAX)

    /**
     * 召集提示词里的性别要求文字（2026-12-26）：只描述要求交给 AI，**不做代码过滤**。
     * 不限返回空串（调用方不往提示词里加节）。
     */
    fun genderRequirementText(activity: WxActivity): String = when (normalizeGenderFilter(activity.genderFilter)) {
        GENDER_MALE_ONLY -> "只收男性报名"
        GENDER_FEMALE_ONLY -> "只收女性报名"
        GENDER_RATIO -> {
            val (male, female) = genderRatio(activity)
            "男女比例约 $male : $female（男 : 女）"
        }
        else -> ""
    }

    /** 人物性别 → 提示词里的「男 / 女」：复用 [WechatNearbyGenerator.normalizeGender]（含 lowercase / 男性 等变体），未知返回空。 */
    fun genderLabel(raw: String): String = WechatNearbyGenerator.normalizeGender(raw)

    /** 一条 AI 顺带发起的活动草稿（动态刷新同一次回复里解析出来）。 */
    data class ActivityDraft(
        val organizerId: String = "",
        /** nearby | contact（按传入的作者表定）。 */
        val organizerKind: String = WechatLocalFeedOps.KIND_NEARBY,
        val title: String = "",
        val description: String = "",
        val placeName: String = "",
        val startMillis: Long = 0L,
        val maxPeople: Int = DEFAULT_PEOPLE,
    )

    /**
     * 解析动态刷新回复里 AI 发起的活动：发起人（名字，拍板 #6）经 [resolveRosterName] 对不回
     * 名单的整条丢弃，标题非空，inHours 收 0.5~48（坏值丢弃整条），placeName 不在
     * [validPlaceNames] 里则置空。
     */
    fun parseActivityDrafts(
        reply: String,
        roster: List<WechatLocalFeedOps.RosterEntry>,
        validPlaceNames: Set<String> = emptySet(),
        nowMillis: Long,
    ): List<ActivityDraft> {
        val obj = WechatLocalFeedOps.replyJsonObject(reply) ?: return emptyList()
        val array = runCatching { obj["activities"]?.jsonArray }.getOrNull() ?: return emptyList()
        val out = mutableListOf<ActivityDraft>()
        for (element in array) {
            // 逐字段宽容读取（[WechatJson]）：inHours 写成「2小时后」、maxPeople 写成「6人」
            // 都按数字收（2026-12-25；此前整块 DTO 解码，Double 字段解不开会丢掉整条活动）。
            val activity = element as? JsonObject ?: continue
            val entry = WechatLocalFeedOps.resolveRosterName(
                roster,
                activity.text("author").ifBlank { activity.text("authorId") },
            ) ?: continue
            val title = activity.text("title").trim()
            if (title.isEmpty()) continue
            val inHours = activity.doubleOrNull("inHours") ?: continue
            if (inHours < 0.5 || inHours > 48.0) continue
            out += ActivityDraft(
                organizerId = entry.id,
                organizerKind = entry.kind,
                title = title.take(24),
                description = activity.text("description").trim().take(120),
                placeName = activity.text("placeName").takeIf { it in validPlaceNames } ?: "",
                startMillis = nowMillis + (inHours * 3600_000L).toLong(),
                maxPeople = (activity.intOrNull("maxPeople") ?: DEFAULT_PEOPLE).coerceIn(MIN_PEOPLE, MAX_PEOPLE),
            )
        }
        return out
    }

    /** AI 发起的活动落档（organizer = 那位发帖人）；重复标题的同发起人不重复落。 */
    fun withActivityDrafts(data: WechatData, drafts: List<ActivityDraft>): WechatData {
        if (drafts.isEmpty()) return data
        val known = data.activities.map { "${it.organizerId}|${it.title}" }.toSet()
        val fresh = drafts.filter { "${it.organizerId}|${it.title}" !in known }.map { draft ->
            WxActivity(
                id = newId(),
                title = draft.title,
                description = draft.description,
                placeName = draft.placeName,
                startMillis = draft.startMillis,
                organizerId = draft.organizerId,
                organizerKind = draft.organizerKind,
                maxPeople = draft.maxPeople,
                status = STATUS_OPEN,
            )
        }
        if (fresh.isEmpty()) return data
        return data.copy(activities = data.activities + fresh)
    }

    // ----------------------------------------------------------------------
    // 状态流转（open → live → ended；手动结束可提前）
    // ----------------------------------------------------------------------

    /** 一个活动此刻的状态：到点 live、开始 2 小时后 ended；手动结束过的保持 ended。 */
    fun statusOf(activity: WxActivity, nowMillis: Long): String = when {
        activity.status == STATUS_ENDED -> STATUS_ENDED
        nowMillis > activity.startMillis + DURATION_MILLIS -> STATUS_ENDED
        nowMillis >= activity.startMillis -> STATUS_LIVE
        else -> STATUS_OPEN
    }

    /** 全量状态流转（进 tab / 任何落盘动作后顺手算一遍，不额外定时器）。 */
    fun applyStatusFlow(data: WechatData, nowMillis: Long): WechatData {
        val changed = data.activities.any { statusOf(it, nowMillis) != it.status }
        if (!changed) return data
        return data.copy(activities = data.activities.map { it.copy(status = statusOf(it, nowMillis)) })
    }

    /** 手动结束（进行中 / 报名中都可以点；结束后群保留）。 */
    fun withEnded(data: WechatData, activityId: String): WechatData = data.copy(
        activities = data.activities.map {
            if (it.id != activityId) it else it.copy(status = STATUS_ENDED)
        },
    )

    /**
     * 聊天被删后的整档清理（聊天窗口 / 滑动删除 / 通讯录删除同一条 deleteChat 链路共用）：
     * 过滤 [chatIds] 里的会话，并把落在这些群里的活动自动结束、清掉 groupId——群已经没了，
     * 卡片不该再显示「已建群 / 进群」死入口。没有命中时原样返回；单趟完成，不额外 copy。
     */
    fun withChatsRemoved(data: WechatData, chatIds: Set<String>): WechatData {
        if (chatIds.isEmpty()) return data
        val chats = data.chats.filterNot { it.id in chatIds }
        val activities = data.activities.map {
            if (it.groupId.isNotBlank() && it.groupId in chatIds) {
                it.copy(status = STATUS_ENDED, groupId = "")
            } else {
                it
            }
        }
        if (chats.size == data.chats.size && activities == data.activities) return data
        return data.copy(chats = chats, activities = activities)
    }

    /** 活动状态的中文名（[STATUS_OPEN]/[STATUS_LIVE]/[STATUS_ENDED]；未知原样返回）。 */
    fun statusLabel(status: String): String = when (status) {
        STATUS_OPEN -> "报名中"
        STATUS_LIVE -> "进行中"
        STATUS_ENDED -> "已结束"
        else -> status
    }

    /**
     * 【活动信息】段（2026-12-25 拍板 #10，恒注）：标题 / 说明 / 地点 / 开始时间（含
     * 「X 小时后开始 / 已开始 X 分钟」）/ 发起人 / 报名者 / 状态。群聊窗口的 `chat.id` 是
     * 某活动的 `groupId` 时，普通路径在群成员名单之后插这段；预设路径走尾注注入。
     * `groupId` 不对应任何活动返回空串（调用方不插）。
     */
    fun activityInfoSection(data: WechatData, chat: WxChat, nowMillis: Long): String {
        if (chat.type != WX_CHAT_GROUP) return ""
        val text = activityInfoText(data, chat.id, nowMillis)
        return if (text.isBlank()) "" else "【活动信息】\n$text"
    }

    fun activityInfoText(data: WechatData, groupId: String, nowMillis: Long): String {
        val activity = data.activities.firstOrNull { it.groupId == groupId } ?: return ""
        return buildString {
            appendLine("活动：${activity.title}")
            if (activity.description.isNotBlank()) appendLine("说明：${activity.description}")
            val place = activity.placeName.takeIf { it.isNotBlank() }
                ?.let { name -> data.map?.places?.firstOrNull { it.name == name }?.displayName ?: name }
            if (place != null) appendLine("地点：$place")
            appendLine("开始时间：${WechatNearbyGenerator.nowAnchor(activity.startMillis).ifBlank { "（未定）" }}")
            if (activity.startMillis > nowMillis) {
                appendLine("（${((activity.startMillis - nowMillis) / 3_600_000L).coerceAtLeast(1)} 小时后开始）")
            } else {
                appendLine("（已开始 ${((nowMillis - activity.startMillis) / 60_000L).coerceAtLeast(0)} 分钟）")
            }
            appendLine("发起人：" + data.groupMember(activity.organizerId)?.displayName().orEmpty().ifBlank { "我" })
            genderRequirementText(activity).takeIf { it.isNotBlank() }?.let { appendLine("性别要求：$it") }
            val participants = activity.participantIds.mapNotNull { data.groupMember(it)?.displayName() }
            if (participants.isNotEmpty()) appendLine("报名者：${participants.joinToString("、")}")
            append("状态：${statusLabel(statusOf(activity, nowMillis))}")
        }.trim()
    }

    // ----------------------------------------------------------------------
    // 报名（AI 挑人 / 手动勾选）
    // ----------------------------------------------------------------------

    /** 送进召集请求的一个候选（附近的人或联系人）。 */
    data class Candidate(
        val id: String,
        val name: String,
        /** 人设一句话。 */
        val persona: String = "",
        val placeName: String = "",
        /** 心情（附近的人有，联系人没有）。 */
        val mood: String = "",
        /** 性别（男 / 女，未知为空）：召集时给 AI 判活动的性别要求用。 */
        val gender: String = "",
    )

    /** 发起人与用户占掉的席位数（用户发起时发起人就是用户，只占 1 席）。 */
    private fun reservedSlots(activity: WxActivity): Int =
        if (activity.organizerKind == ORGANIZER_ME) 1 else 2

    /** 还差几个人：上限减去「发起人 + 用户」。 */
    fun participantQuota(activity: WxActivity, already: Int = 0): Int =
        (activity.maxPeople - reservedSlots(activity) - already).coerceIn(0, MAX_PEOPLE)

    /**
     * 当前「已在活动里的人数」：参与者 + 发起人 / 用户占掉的席位（2026-12-26 统一口径——
     * 卡片进度与召集名额共用它，别人发起的活动不再少算发起人那一席）。
     */
    fun joinedCount(activity: WxActivity): Int =
        (activity.participantIds.size + reservedSlots(activity)).coerceAtMost(activity.maxPeople)

    /**
     * 召集的提示词（三段式，2026-12-25 §4 修订）：从候选里挑 [needed] 个对这个活动感兴趣的
     * 人，给一句报名时会说的话（活动群开场的素材，也在落档的参与者上留个理由）。
     * 修订点：候选 / 发起人都写**名字**（拍板 #6，不再让 AI 抄内部 id）；补【开始时间】
     * （AI 要判「时间上说得通」）；[ctx] 是 `feedContext` 裁过的背景材料（拍板 #5）。
     */
    fun buildRecruitPrompt(
        activity: WxActivity,
        placeName: String,
        startLine: String,
        organizerName: String,
        candidates: List<Candidate>,
        needed: Int,
        dayPart: String,
        ctx: WxModuleContext = WxModuleContext(),
    ): WxModulePrompt {
        val head = wxModulePromptHead(WxModuleTaskKinds.RECRUIT) + "\n\n" +
            "微信里用户同城圈子的一个活动正在召集伙伴，请从候选里挑人对报名做一次推演。"
        val materials = wxModuleMaterials(
            ctx.toText(listOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
                WxModuleMaterials.CHATS, WxModuleMaterials.FEED, WxModuleMaterials.ME)),
            buildString {
                appendLine("【活动】${activity.title}")
                if (activity.description.isNotBlank()) appendLine("【活动说明】${activity.description}")
                if (placeName.isNotBlank()) appendLine("【地点】$placeName")
                if (startLine.isNotBlank()) appendLine("【开始时间】$startLine")
                if (dayPart.isNotBlank()) appendLine("【现在是】$dayPart")
                appendLine("【发起人】$organizerName")
                genderRequirementText(activity).takeIf { it.isNotBlank() }?.let { appendLine("【性别要求】$it") }
            }.trim(),
            buildString {
                appendLine("【候选】name 只能从下面这些名字里一字不差地选（发起人不在其中）：")
                for (candidate in candidates) {
                    val gender = candidate.gender.takeIf { it.isNotBlank() }?.let { "，$it" }.orEmpty()
                    val mood = candidate.mood.takeIf { it.isNotBlank() }?.let { "，心情 $it" }.orEmpty()
                    val place = candidate.placeName.takeIf { it.isNotBlank() }?.let { "，此刻在 $it" }.orEmpty()
                    appendLine("* ${candidate.name}$gender$mood$place｜${candidate.persona.ifBlank { "（按名字贴合普通人）" }}")
                }
            }.trim(),
        )
        // 性别要求只写进提示词（拍板：AI 挑错就错了，app 不按结果过滤）。
        val genderRule = genderRequirementText(activity).takeIf { it.isNotBlank() }
            ?.let { "。本活动的性别要求：$it——按候选行标注的性别挑，不够就少挑，别为了凑数挑不符合的" }
            .orEmpty()
        val task = "【要求】挑 ${needed.coerceAtLeast(1)} 个对这个活动感兴趣、时间上也说得通的人" +
            "（宁缺毋滥，不够就少挑）$genderRule，每人给一句报名时会说的话。\n" +
            "只输出 JSON：{\"participants\":[{\"name\",\"reason\"}]}，最多 $needed 个。"
        return WxModulePrompt(head = head, materials = materials, task = task)
    }

    /**
     * 解析召集回复（§4 修订）：participants 数组元素接受 `{"name"}`（名字照抄，经
     * [WechatLocalFeedOps.resolveRosterName] 对回人）、兼容 `{"id"}` 与纯字符串数组；
     * 去重、截到 [maxCount] 个，返回候选 id。
     */
    fun parseRecruitReply(
        reply: String,
        candidates: List<Candidate>,
        maxCount: Int,
        roster: List<WechatLocalFeedOps.RosterEntry> = emptyList(),
    ): List<String> {
        val obj = WechatLocalFeedOps.replyJsonObject(reply) ?: return emptyList()
        val array = runCatching { obj["participants"]?.jsonArray }.getOrNull() ?: return emptyList()
        val out = mutableListOf<String>()
        for (element in array) {
            // 纯字符串数组：元素就是名字；对象数组取 name（兼容旧 id）。
            val raw = when (element) {
                is JsonPrimitive -> if (element is JsonNull) "" else element.content
                is JsonObject -> element.text("name").ifBlank { element.text("id") }
                else -> ""
            }
            val key = WechatContactMerge.mergeNameKey(raw)
            if (key.isEmpty()) continue
            // 名单命中 → entry id；名单没给（旧调用方）退回候选表按名字 / id 直配。
            val id = WechatLocalFeedOps.resolveRosterName(roster, raw)?.id
                ?: candidates.firstOrNull {
                    WechatContactMerge.mergeNameKey(it.name) == key || WechatContactMerge.mergeNameKey(it.id) == key
                }?.id
                ?: continue
            if (id !in out) out += id
            if (out.size >= maxCount) break
        }
        return out
    }

    /** 报名落档：追加参与者（去重、不超上限）；已结束 / 已建群的活动不变（2026-12-28 补守卫）。 */
    fun withRecruits(data: WechatData, activityId: String, participantIds: List<String>): WechatData {
        if (participantIds.isEmpty()) return data
        return data.copy(
            activities = data.activities.map { activity ->
                if (activity.id != activityId || activity.status == STATUS_ENDED || activity.groupId.isNotBlank()) activity
                else activity.copy(
                    participantIds = (activity.participantIds + participantIds)
                        .distinct()
                        .take((activity.maxPeople - reservedSlots(activity)).coerceAtLeast(0)),
                )
            },
        )
    }

    /**
     * 手动勾选参与者的落档：**整表替换**（弹窗里取消勾选 = 减人，2026-12-28 修复——
     * 原来走 [withRecruits] 的并集追加，去掉的人保存时又被加回来，减不掉）。
     * 同一套上限；已结束 / 已建群的活动不变——群已落地，名单再改就和群成员对不上了。
     */
    fun withPickedParticipants(data: WechatData, activityId: String, participantIds: List<String>): WechatData =
        data.copy(
            activities = data.activities.map { activity ->
                if (activity.id != activityId || activity.status == STATUS_ENDED || activity.groupId.isNotBlank()) activity
                else activity.copy(
                    participantIds = participantIds.distinct()
                        .take((activity.maxPeople - reservedSlots(activity)).coerceAtLeast(0)),
                )
            },
        )

    // ----------------------------------------------------------------------
    // 落地微信群（§9：成员 = 发起人 + 用户 + 参与者；参与者是持久角色）
    // ----------------------------------------------------------------------

    /** 群开场的行（`名字: 内容` 解析产出，落成群消息）。 */
    /**
     * 群开场的行（`名字: 内容` 解析产出，落成群消息）。[senderId] 是解析时按名字对回的
     * 群成员 id（拍板 #6：AI 写名字，app 按名字匹配；对不回的行整行丢弃，不再误归属）。
     */
    data class OpeningLine(val name: String, val text: String, val senderId: String = "")

    /**
     * 建活动群（2026-12-25 拍板 #9：**不再把附近参与者转正成联系人**）：附近的人以原 id
     * 直接进群（[WechatData.groupMember] 负责读侧投影，联系人与附近的人档案已是同一份），
     * 建 [WX_CHAT_GROUP]（成员 = 参与者原 id）、activity 记 groupId、把 [lines] 作为 AI
     * 开场消息落进群。参与者日后转正时 id 不变（promoteToContact 沿用 person.id），
     * memberIds 不用改。
     * 已建过群 / 已结束 / 没有可用成员的活动原样返回。
     */
    fun withActivityGroup(
        data: WechatData,
        activityId: String,
        lines: List<OpeningLine>,
        nowMillis: Long,
    ): WechatData {
        val activity = data.activities.firstOrNull { it.id == activityId } ?: return data
        if (activity.groupId.isNotBlank() || activity.status == STATUS_ENDED) return data

        // 成员 = 发起人（不是用户时）+ 参与者原 id（附近的人 id / 联系人 id 同一 id 空间）；转正兼容见上。
        // 2026-12-26：发起人此前不进群，活动群开场也不是发起人说的——用户发起时发起人就是用户，
        // 用户在群里是隐含的，不用进 memberIds；发起人是别人时必须在群里。
        fun known(id: String): Boolean =
            data.nearbyPeople.any { it.id == id } || data.contacts.any { it.id == id }
        val participantIds = activity.participantIds.filter(::known)
        // 没有可用参与者就不建群（只有发起人的群没意义；调用方在无参与者时也已经报错）。
        if (participantIds.isEmpty()) return data
        val memberIds = buildList {
            if (activity.organizerKind != ORGANIZER_ME && activity.organizerId.isNotBlank() && known(activity.organizerId)) {
                add(activity.organizerId)
            }
            addAll(participantIds)
        }.distinct()

        val chatId = "wxc-" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 6)
        val messages = lines.mapNotNull { line ->
            val text = line.text.trim()
            if (text.isEmpty()) return@mapNotNull null
            WxMessage(
                id = "wx-" + UUID.randomUUID().toString().substring(0, 8),
                senderId = line.senderId.ifBlank { memberIds.first() },
                senderName = line.name.trim(),
                type = WX_MSG_TEXT,
                text = text,
                createdAtMillis = nowMillis,
                fromAi = true,
            )
        }
        val chat = WxChat(
            id = chatId,
            type = WX_CHAT_GROUP,
            groupName = activity.title,
            memberIds = memberIds,
            messages = messages,
            // 动态创建的活动群默认开「AI 帮我想回复」（2026-12-28）；手动建群不默认开。
            topicCards = true,
        )
        return data.copy(
            chats = data.chats + chat,
            activities = data.activities.map {
                if (it.id != activityId) it
                else it.copy(groupId = chatId, participantIds = it.participantIds)
            },
        )
    }

    /**
     * 群开场的提示词（三段式，kind = ACTIVITY_GROUP_OPENING，非 JSON 输出）：建群后 AI 以
     * 每个参与者的口吻各说一句话（贴人设与活动主题），每行一条 `名字: 内容`，2~4 行，
     * 不写用户的话。参与者按名字列（拍板 #6：行首名字照抄名单）。[ctx] 是
     * `activityGroupContext` 裁过的材料（拍板 #10）。
     */
    fun buildGroupOpeningPrompt(
        activity: WxActivity,
        placeName: String,
        participants: List<Candidate>,
        myName: String,
        dayPart: String,
        ctx: WxModuleContext = WxModuleContext(),
        /** 发起人显示名（2026-12-26）：非用户发起时要求开场第一句由发起人说；空 = 不要求。 */
        organizerName: String = "",
    ): WxModulePrompt {
        val head = wxModulePromptHead(WxModuleTaskKinds.ACTIVITY_GROUP_OPENING) + "\n\n" +
            "微信活动群刚建好，请以每个参与者的口吻各发一句话开场（贴人设：有人热络、" +
            "有人淡淡一句、有人直接问细节）。"
        val materials = wxModuleMaterials(
            ctx.toText(listOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
                WxModuleMaterials.ME)),
            buildString {
                appendLine("【活动】${activity.title}")
                if (activity.description.isNotBlank()) appendLine("【活动说明】${activity.description}")
                if (placeName.isNotBlank()) appendLine("【地点】$placeName")
                if (dayPart.isNotBlank()) appendLine("【现在是】$dayPart")
                appendLine("【群成员（除用户 $myName 外，行首名字一字不差照抄）】")
                for (participant in participants) {
                    appendLine("* ${participant.name}｜${participant.persona.ifBlank { "（按名字贴合普通人）" }}")
                }
            }.trim(),
        )
        val firstRule = if (organizerName.isNotBlank()) {
            "第一行必须由发起人 $organizerName 先说（组织者先开口），其余各行再按参与者人设分配。\n"
        } else {
            ""
        }
        val task = "【输出要求】2~4 行，每行格式：名字: 内容（名字照抄上面的群成员名单）。" +
            firstRule +
            "不要写 $myName 说的话，不要解释，只输出那几行。"
        return WxModulePrompt(head = head, materials = materials, task = task)
    }

    /**
     * 解析群开场：`名字: 内容` 逐行收（最多 4 行，空内容丢）。[participants] 非空时行首
     * 名字经 [WechatLocalFeedOps.resolveRosterName] 对回人、写进 [OpeningLine.senderId]，
     * **对不回的行丢弃**（2026-12-25 修订：旧行为落到第一个成员头上，是误归属）。
     */
    fun parseOpeningLines(
        reply: String,
        participants: List<Candidate> = emptyList(),
    ): List<OpeningLine> {
        val regex = Regex("""^\s*([^\s:：]{1,16})\s*[:：]\s*(.+)$""")
        val out = mutableListOf<OpeningLine>()
        for (raw in reply.lines()) {
            val line = raw.trim().trim('*', '`').trim()
            if (line.isEmpty()) continue
            val match = regex.find(line) ?: continue
            val name = match.groupValues[1].trim()
            val text = match.groupValues[2].trim()
            if (name.isEmpty() || text.isEmpty()) continue
            if (participants.isNotEmpty()) {
                val entry = WechatLocalFeedOps.resolveRosterName(
                    participants.map { WechatLocalFeedOps.RosterEntry(it.id, it.name, "") },
                    name,
                ) ?: continue
                out += OpeningLine(name, text, entry.id)
            } else {
                out += OpeningLine(name, text)
            }
            if (out.size >= 4) break
        }
        return out
    }

    /** 开场类回复是不是可用的（[WxModuleTask.validate] 用）：至少一行能按 `名字: 内容` 抠出。 */
    fun hasOpeningPayload(reply: String): Boolean = parseOpeningLines(reply).isNotEmpty()

    /** 召集回复是不是可用的（[WxModuleTask.validate] 用）：至少一个名字能对回名单。 */
    fun hasRecruitPayload(reply: String, roster: List<WechatLocalFeedOps.RosterEntry>): Boolean =
        parseRecruitReply(reply, emptyList(), Int.MAX_VALUE, roster).isNotEmpty()

    /**
     * 把 [lines] 作为 AI 消息追加进活动群（「去现场」落群用，§3.3）；senderId 空的行按
     * 名字对不回成员时丢弃。群不在档 / 无有效行原样返回。
     */
    fun withGroupMessages(
        data: WechatData,
        groupId: String,
        lines: List<OpeningLine>,
        nowMillis: Long,
    ): WechatData {
        if (lines.isEmpty()) return data
        val chat = data.chat(groupId)?.takeIf { it.type == WX_CHAT_GROUP } ?: return data
        val messages = lines.mapNotNull { line ->
            val text = line.text.trim()
            if (text.isEmpty() || line.senderId.isBlank()) return@mapNotNull null
            WxMessage(
                id = "wx-" + UUID.randomUUID().toString().substring(0, 8),
                senderId = line.senderId,
                senderName = line.name.trim(),
                type = WX_MSG_TEXT,
                text = text,
                createdAtMillis = nowMillis,
                fromAi = true,
            )
        }
        if (messages.isEmpty()) return data
        return data.copy(
            chats = data.chats.map { if (it.id != groupId) it else it.copy(messages = it.messages + messages) },
        )
    }

    // ----------------------------------------------------------------------
    // 「去现场」（§9：到点在活动卡上手动点，走偶遇同一套正文触发，多角色版）
    // ----------------------------------------------------------------------

    /**
     * 「去现场」的开场提示词（三段式，kind = ACTIVITY_ENCOUNTER，非 JSON 输出；2026-12-25
     * §3.3 改成与建群开场同格式 `名字: 内容` 行）：只写用户侧动作 + 碰见谁 / 氛围钩子，
     * **不替参与者写台词和反应**（不抢正文 AI 的活）。参与者按名字列（拍板 #6）。[ctx] 是
     * `activityGroupContext` 裁过的材料（拍板 #10）。
     */
    fun buildEncounterPrompt(
        activity: WxActivity,
        placeName: String,
        participants: List<Candidate>,
        myName: String,
        myPlaceName: String,
        dayPart: String,
        ctx: WxModuleContext = WxModuleContext(),
    ): WxModulePrompt {
        val head = wxModulePromptHead(WxModuleTaskKinds.ACTIVITY_ENCOUNTER) + "\n\n" +
            "用户（$myName）要到正在进行的线下活动「${activity.title}」现场。"
        val materials = wxModuleMaterials(
            ctx.toText(listOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
                WxModuleMaterials.ME)),
            buildString {
                appendLine("【活动】${activity.title}")
                if (activity.description.isNotBlank()) appendLine("【活动说明】${activity.description}")
                if (placeName.isNotBlank()) appendLine("【地点】$placeName")
                if (myPlaceName.isNotBlank() && myPlaceName != placeName) appendLine("【用户从哪来】$myPlaceName")
                if (dayPart.isNotBlank()) appendLine("【现在是】$dayPart")
                appendLine("【在场的人（行首名字一字不差照抄）】")
                for (participant in participants) {
                    appendLine("* ${participant.name}｜${participant.persona.ifBlank { "（按名字贴合普通人）" }}")
                }
            }.trim(),
        )
        val task = buildString {
            appendLine("【输出要求】只写用户（$myName）抵达现场的动作与所见——此刻上面的在场的人")
            appendLine("都在这里参加这个活动，把每个人的状态 / 气氛钩子写进去，让正文接着演；")
            appendLine("然后每个在场的人按 `名字: 内容` 各写一句话反应（贴人设）。")
            appendLine("一段话 + 各人一行，总共不超过 $OPENING_MAX_CHARS 字；只写用户的动作与观察，")
            appendLine("不替任何人写台词和反应（反应行除外）；不要解释。")
        }
        return WxModulePrompt(head = head, materials = materials, task = task)
    }

    /** 回填正文输入框用的开场文本：多行合成一段（行间空格），超长截断。 */
    fun openingText(lines: List<OpeningLine>): String =
        lines.joinToString(" ") { "${it.name}：${it.text}" }.take(OPENING_MAX_CHARS)

    fun newId(): String = "wxa-" + java.util.UUID.randomUUID().toString().substring(0, 8)
}
