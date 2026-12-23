package app.tellev.core.wechat

import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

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

    /** 「去现场」开场的字数上限（贴进正文输入框的一段，别写成小作文）。 */
    private const val OPENING_MAX_CHARS = 400

    /** 活动发布的三个时间档（简化：不从完整时间选择器走）。 */
    const val BUCKET_SOON = "soon"
    const val BUCKET_TONIGHT = "tonight"
    const val BUCKET_TOMORROW = "tomorrow"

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
        placeId: String,
        startMillis: Long,
        maxPeople: Int,
        nowMillis: Long,
    ): WechatData {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return data
        val activity = WxActivity(
            id = newId(),
            title = trimmed,
            description = description.trim(),
            placeId = placeId,
            startMillis = startMillis,
            organizerId = WX_ME,
            organizerKind = ORGANIZER_ME,
            maxPeople = maxPeople.coerceIn(MIN_PEOPLE, MAX_PEOPLE),
            status = STATUS_OPEN,
        )
        return data.copy(activities = data.activities + activity)
    }

    /** 一条 AI 顺带发起的活动草稿（动态刷新同一次回复里解析出来）。 */
    data class ActivityDraft(
        val organizerId: String = "",
        /** nearby | contact（按传入的作者表定）。 */
        val organizerKind: String = WechatLocalFeedOps.KIND_NEARBY,
        val title: String = "",
        val description: String = "",
        val placeId: String = "",
        val startMillis: Long = 0L,
        val maxPeople: Int = DEFAULT_PEOPLE,
    )

    @Serializable
    private data class ActivityDto(
        val authorId: String = "",
        val title: String = "",
        val description: String = "",
        val placeId: String = "",
        val inHours: Double = Double.NaN,
        val maxPeople: Int = DEFAULT_PEOPLE,
    )

    /**
     * 解析动态刷新回复里 AI 发起的活动：发起人须在 [authors]（id → 作者）里、标题非空，
     * inHours 收 0.5~48（坏值丢弃整条），placeId 不在 [validPlaceIds] 里则置空。
     */
    fun parseActivityDrafts(
        reply: String,
        authors: Map<String, WechatLocalFeedOps.FeedAuthor>,
        validPlaceIds: Set<String> = emptySet(),
        nowMillis: Long,
    ): List<ActivityDraft> {
        val obj = WechatLocalFeedOps.replyJsonObject(reply) ?: return emptyList()
        val array = runCatching { obj["activities"]?.jsonArray }.getOrNull() ?: return emptyList()
        val out = mutableListOf<ActivityDraft>()
        for (element in array) {
            val dto = runCatching { json.decodeFromJsonElement(ActivityDto.serializer(), element.jsonObject) }.getOrNull() ?: continue
            val author = authors[dto.authorId.trim()] ?: continue
            val title = dto.title.trim()
            if (title.isEmpty()) continue
            if (dto.inHours.isNaN() || dto.inHours < 0.5 || dto.inHours > 48.0) continue
            out += ActivityDraft(
                organizerId = author.id,
                organizerKind = author.kind,
                title = title.take(24),
                description = dto.description.trim().take(120),
                placeId = dto.placeId.trim().takeIf { it in validPlaceIds } ?: "",
                startMillis = nowMillis + (dto.inHours * 3600_000L).toLong(),
                maxPeople = dto.maxPeople.coerceIn(MIN_PEOPLE, MAX_PEOPLE),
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
                placeId = draft.placeId,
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
    )

    /** 发起人与用户占掉的席位数（用户发起时发起人就是用户，只占 1 席）。 */
    private fun reservedSlots(activity: WxActivity): Int =
        if (activity.organizerKind == ORGANIZER_ME) 1 else 2

    /** 还差几个人：上限减去「发起人 + 用户」。 */
    fun participantQuota(activity: WxActivity, already: Int = 0): Int =
        (activity.maxPeople - reservedSlots(activity) - already).coerceIn(0, MAX_PEOPLE)

    /**
     * 召集的提示词：从候选里挑 [needed] 个对这个活动感兴趣的人，给一句报名时会说的话
     * （活动群开场的素材，也在落档的参与者上留个理由）。
     */
    fun buildRecruitPrompt(
        activity: WxActivity,
        placeName: String,
        candidates: List<Candidate>,
        needed: Int,
        myName: String,
        dayPart: String,
    ): String = buildString {
        appendLine("微信里用户同城圈子的一个活动正在召集伙伴，请从候选里挑 ${needed.coerceAtLeast(1)} 个")
        appendLine("对这个活动感兴趣、时间上也说得通的人（宁缺毋滥，不够就少挑）。")
        appendLine("【活动】${activity.title}")
        if (activity.description.isNotBlank()) appendLine("【活动说明】${activity.description}")
        if (placeName.isNotBlank()) appendLine("【地点】$placeName")
        if (dayPart.isNotBlank()) appendLine("【现在是】$dayPart")
        appendLine("【发起人】${if (activity.organizerKind == ORGANIZER_ME) myName else activity.organizerId}")
        appendLine("【候选】id 只能从下面这些里选：")
        for (candidate in candidates) {
            val mood = candidate.mood.takeIf { it.isNotBlank() }?.let { "，心情 $it" }.orEmpty()
            val place = candidate.placeName.takeIf { it.isNotBlank() }?.let { "，此刻在 $it" }.orEmpty()
            appendLine("* ${candidate.id}｜${candidate.name}$mood$place｜${candidate.persona.ifBlank { "（按名字贴合普通人）" }}")
        }
        appendLine("只输出 JSON：{\"participants\":[{\"id\",\"reason\"}]}，最多 $needed 个。")
    }

    @Serializable
    private data class ParticipantDto(val id: String = "", val reason: String = "")

    /** 解析召集回复：id 必须在 [candidateIds] 里、去重、截到 [maxCount] 个。 */
    fun parseRecruitReply(reply: String, candidateIds: Set<String>, maxCount: Int): List<String> {
        val obj = WechatLocalFeedOps.replyJsonObject(reply) ?: return emptyList()
        val array = runCatching { obj["participants"]?.jsonArray }.getOrNull() ?: return emptyList()
        val out = mutableListOf<String>()
        for (element in array) {
            val dto = runCatching { json.decodeFromJsonElement(ParticipantDto.serializer(), element.jsonObject) }.getOrNull() ?: continue
            val id = dto.id.trim()
            if (id in candidateIds && id !in out) out += id
            if (out.size >= maxCount) break
        }
        return out
    }

    /** 报名落档：追加参与者（去重、不超上限）；已结束 / 已建群的活动不变。 */
    fun withRecruits(data: WechatData, activityId: String, participantIds: List<String>): WechatData {
        if (participantIds.isEmpty()) return data
        return data.copy(
            activities = data.activities.map { activity ->
                if (activity.id != activityId || activity.status == STATUS_ENDED) activity
                else activity.copy(
                    participantIds = (activity.participantIds + participantIds)
                        .distinct()
                        .take((activity.maxPeople - reservedSlots(activity)).coerceAtLeast(0)),
                )
            },
        )
    }

    /** 手动勾选参与者的落档（同一套上限；空表 = 没动）。 */
    fun withPickedParticipants(data: WechatData, activityId: String, participantIds: List<String>): WechatData =
        withRecruits(data, activityId, participantIds)

    // ----------------------------------------------------------------------
    // 落地微信群（§9：成员 = 发起人 + 用户 + 参与者；参与者是持久角色）
    // ----------------------------------------------------------------------

    /** 群开场的行（`名字: 内容` 解析产出，落成群消息）。 */
    data class OpeningLine(val name: String, val text: String)

    /**
     * 建活动群：附近参与者先用 [WechatGreetingOps.promoteToContact] 转正（参与者是持久
     * 角色，群聊 UI 只认联系人），然后建 [WX_CHAT_GROUP]（成员 = 参与者的联系人 id）、
     * activity 记 groupId、把 [lines] 作为 AI 开场消息落进群。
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

        // 参与者里的附近的人转正（已在档的联系人原样；重跑不会重复建）。
        // promoteToContact 会顺带建一个（可能空的）私聊窗口：建群场景下把这次新冒出来的
        // 空私聊清掉，聊天列表只留活动群（有打招呼历史的私聊不受影响）。
        val knownChatIds = data.chats.mapTo(HashSet()) { it.id }
        var current = data
        val memberIds = mutableListOf<String>()
        for (participantId in activity.participantIds) {
            val person = current.nearbyPeople.firstOrNull { it.id == participantId }
            val contactId = person?.promotedContactId
                ?: current.contacts.firstOrNull { it.id == participantId }?.id
                ?: run {
                    current = WechatGreetingOps.promoteToContact(current, participantId, nowMillis)
                    current.nearbyPeople.firstOrNull { it.id == participantId }?.promotedContactId
                }
            if (contactId != null && current.contacts.any { it.id == contactId } && contactId !in memberIds) {
                memberIds += contactId
            }
        }
        if (memberIds.isEmpty()) return data

        val chatId = "wxc-" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 6)
        val messages = lines.mapNotNull { line ->
            val text = line.text.trim()
            if (text.isEmpty()) return@mapNotNull null
            val sender = current.contacts.firstOrNull {
                it.displayName() == line.name.trim() || it.nickname == line.name.trim()
            }?.id ?: memberIds.first()
            WxMessage(
                id = "wx-" + UUID.randomUUID().toString().substring(0, 8),
                senderId = sender,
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
        )
        return current.copy(
            chats = current.chats
                .filterNot { it.id !in knownChatIds && it.type == WX_CHAT_SINGLE && it.messages.isEmpty() } + chat,
            activities = current.activities.map {
                if (it.id != activityId) it
                else it.copy(groupId = chatId, participantIds = it.participantIds)
            },
        )
    }

    /**
     * 群开场的提示词：建群后 AI 以每个参与者的口吻各说一句话（贴人设与活动主题），
     * 每行一条 `名字: 内容`，2~4 行，不写用户的话。
     */
    fun buildGroupOpeningPrompt(
        activity: WxActivity,
        placeName: String,
        participants: List<Candidate>,
        myName: String,
        dayPart: String,
    ): String = buildString {
        appendLine("微信活动群刚建好。请以每个参与者的口吻各发一句话开场（贴人设：有人热络、")
        appendLine("有人淡淡一句、有人直接问细节），2~4 行，每行格式：名字: 内容。")
        appendLine("【活动】${activity.title}")
        if (activity.description.isNotBlank()) appendLine("【活动说明】${activity.description}")
        if (placeName.isNotBlank()) appendLine("【地点】$placeName")
        if (dayPart.isNotBlank()) appendLine("【现在是】$dayPart")
        appendLine("【群成员（除用户 $myName 外）】")
        for (participant in participants) {
            appendLine("* ${participant.name}｜${participant.persona.ifBlank { "（按名字贴合普通人）" }}")
        }
        appendLine("不要写 $myName 说的话，不要解释，只输出那几行。")
    }

    /** 解析群开场：`名字: 内容` 逐行收（最多 4 行，空内容丢）。 */
    fun parseOpeningLines(reply: String): List<OpeningLine> {
        val regex = Regex("""^\s*([^\s:：]{1,16})\s*[:：]\s*(.+)$""")
        val out = mutableListOf<OpeningLine>()
        for (raw in reply.lines()) {
            val line = raw.trim().trim('*', '`').trim()
            if (line.isEmpty()) continue
            val match = regex.find(line) ?: continue
            val name = match.groupValues[1].trim()
            val text = match.groupValues[2].trim()
            if (name.isEmpty() || text.isEmpty()) continue
            out += OpeningLine(name, text)
            if (out.size >= 4) break
        }
        return out
    }

    // ----------------------------------------------------------------------
    // 「去现场」（§9：到点在活动卡上手动点，走偶遇同一套正文触发，多角色版）
    // ----------------------------------------------------------------------

    /**
     * 「去现场」的多角色偶遇开场提示词（§6 第 2 档 AI 设计）：只写用户侧动作 + 碰见谁 /
     * 氛围钩子，**不替参与者写台词和反应**（不抢正文 AI 的活）；产出贴进正文输入框，
     * 用户确认后自己发。
     */
    fun buildEncounterPrompt(
        activity: WxActivity,
        placeName: String,
        participants: List<Candidate>,
        myName: String,
        myPlaceName: String,
        dayPart: String,
    ): String = buildString {
        appendLine("用户要到正在进行的线下活动「${activity.title}」现场，请写一段可放进正文的偶遇开场：")
        appendLine("只写用户（$myName）抵达现场的动作与所见——此刻${participants.joinToString("、") { it.name }}")
        appendLine("都在这里参加这个活动，把每个人的状态 / 气氛钩子写进去，让正文接着演。")
        if (activity.description.isNotBlank()) appendLine("【活动说明】${activity.description}")
        if (placeName.isNotBlank()) appendLine("【地点】$placeName")
        if (myPlaceName.isNotBlank() && myPlaceName != placeName) appendLine("【用户从哪来】$myPlaceName")
        if (dayPart.isNotBlank()) appendLine("【现在是】$dayPart")
        appendLine("【在场的人】")
        for (participant in participants) {
            appendLine("* ${participant.name}｜${participant.persona.ifBlank { "（按名字贴合普通人）" }}")
        }
        appendLine("【要求】一段话，不超过 $OPENING_MAX_CHARS 字；只写用户的动作与观察，")
        appendLine("不替任何人写台词和反应；不要解释、不要分点。")
    }

    /** 解析偶遇开场：剥代码栅栏与引号，取正文（超长截断；空 = 请求失败 / 没写）。 */
    fun parseEncounterOpening(reply: String): String {
        val stripped = reply.replace(Regex("```(?:json)?", RegexOption.IGNORE_CASE), "").trim()
        val body = stripped.lines().firstOrNull { it.isNotBlank() }?.trim() ?: ""
        return body.trim('*', '"', '“', '”', '「', '」').trim().take(OPENING_MAX_CHARS)
    }

    fun newId(): String = "wxa-" + java.util.UUID.randomUUID().toString().substring(0, 8)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
}
