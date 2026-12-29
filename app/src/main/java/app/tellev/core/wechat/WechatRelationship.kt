package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 联系人攻略分析（`WechatData.relationships`）的纯函数全集：派生值、过时判断、级联清理、
 * 请求材料的拼装与结果的解析。只给用户看——本文件的输出不进任何提示词管道（聊天请求、
 * 朋友圈请求、正文注入都不读 `relationships`）。请求编排见 `WechatComms.analyzeRelationship`。
 */
// ----------------------------------------------------------------------
// 派生值（不落盘）：顶层扩展，UI 与测试直接用
// ----------------------------------------------------------------------

/** 心：信任与动情的均值。 */
val WxRelationship.heart: Int get() = (trust + affection) / 2

/** 身：亲密与独占的均值。 */
val WxRelationship.body: Int get() = (intimacy + devotion) / 2

/** 总进度：心 60% + 身 40%（用户定的加权，不要改成短板）。 */
val WxRelationship.overall: Int get() = (heart * 60 + body * 40) / 100

/** 已攻略：身心**各自** ≥ 90 —— 发生过关系只抬「身」，抬不动完成判定。 */
val WxRelationship.complete: Boolean get() = heart >= 90 && body >= 90

object WechatRelationshipOps {
    /** 单聊记录默认带多少条（[WechatPromptKit.formatHistory] 的 limit；可调值在设置 relChatLimit）。 */
    const val CHAT_MESSAGE_LIMIT = 300

    /** 每层正文最多截多少字。 */
    const val STORY_FLOOR_CHARS = 800

    /** 正文材料的总字数预算。 */
    const val STORY_BUDGET_CHARS = 36000

    /** 朋友圈足迹默认的动态条数上限（可调值在设置 relMomentsLimit）。 */
    const val MOMENTS_LIMIT = 20

    /** 纪念日条数上限（解析截断与合并后都按它）。 */
    const val MILESTONE_LIMIT = 50

    /** 分析日志的存档上限（最新的在前）。 */
    const val LOG_LIMIT = 100

    /** 日志 message 的截断长度。 */
    const val LOG_MESSAGE_CHARS = 60

    /** 批量分析一次最多的人数：输入是共享段 + N 人的聊天/群聊，太多顶爆上下文。 */
    const val BATCH_MAX_CONTACTS = 6

    /** 批量分析每人的单聊注入条数（比单人默认减半，控制一次请求的总输入）。 */
    const val BATCH_CHAT_LIMIT = 150

    /** 批量分析里 TA 所在的每个群注入的记录条数。 */
    const val BATCH_GROUP_LIMIT = 150

    private val MILESTONE_KINDS = setOf(
        WX_MS_MEET, WX_MS_CHAT, WX_MS_DATE, WX_MS_GIFT, WX_MS_KISS,
        WX_MS_NIGHT, WX_MS_CONFESS, WX_MS_FIGHT, WX_MS_PROMISE, WX_MS_OTHER,
    )

    // ----------------------------------------------------------------------
    // 过时与级联
    // ----------------------------------------------------------------------

    /** 是否过时：分析后单聊消息数或正文楼层数变了（任一变化都算有新进展）。 */
    fun isStale(rel: WxRelationship, messageCount: Int, storyFloorCount: Int): Boolean =
        rel.messageCount != messageCount || rel.storyFloorCount != storyFloorCount

    /** 联系人消失时把它的分析一并带走（删除联系人 / AI 联系人重生成两处都接）。 */
    fun WechatData.withoutRelationshipsOf(removedIds: Set<String>): WechatData {
        if (removedIds.isEmpty() || relationships.isEmpty()) return this
        return copy(relationships = relationships.filterKeys { it !in removedIds })
    }

    // ----------------------------------------------------------------------
    // 材料拼装
    // ----------------------------------------------------------------------

    /** 匹配正文用的称呼：昵称、备注、显示名去重；单字太容易误伤，不参与。 */
    fun contactAliases(contact: WxContact): List<String> =
        listOfNotNull(
            contact.nickname.trim().takeIf { it.length >= 2 },
            contact.remark.trim().takeIf { it.length >= 2 },
            contact.displayName().trim().takeIf { it.length >= 2 },
        ).distinct()

    /** 正文楼层数（非 system、有正文的），过时判断与存档记账共用。 */
    fun floorCount(messages: List<ChatMessage>): Int =
        messages.count { it.role != MessageRole.System && it.content.isNotBlank() }

    /** 一段正文材料：拼好的文本 + 计数（页脚展示与过时判断用）。 */
    data class StoryExcerpt(
        val text: String,
        /** 材料里带上的楼层数。 */
        val carriedFloors: Int,
        /** 整个正文里提到 TA 的层数（可能多于带上的）。 */
        val matchedFloors: Int,
    )

    /**
     * 正文材料，跟随「我」页的剧情上下文设置选取（对齐 [WechatPromptKit.storyLines] 的口径）：
     * 最近 [floors] 层非 system 非空楼层（开场白豁免——窗口盖住它就整层带上，不走过滤），
     * 每层先剥微信块再过 [WechatPromptKit.filterStoryFloor]，过滤后整层为空的丢弃。不再按
     * 别名挑楼层；[aliases] 只用来数 [StoryExcerpt.matchedFloors]（页脚展示）。每层截到
     * [WechatRelationshipOps.STORY_FLOOR_CHARS]，总量超 [WechatRelationshipOps.STORY_BUDGET_CHARS]
     * 时从最新往回装（保留下文、丢更旧的），输出保持楼层顺序。行格式
     * `[第 N 层 · yyyy-MM-dd HH:mm] 名字: 内容`，楼层时间取时间标签，没有就不写。
     */
    fun storyExcerpts(
        messages: List<ChatMessage>,
        aliases: List<String>,
        floors: Int,
        mode: String,
        tags: List<String>,
    ): StoryExcerpt {
        val lines = storyFloorLines(messages, floors, mode, tags)
        val carried = fitStoryLines(lines)
        return StoryExcerpt(
            text = carried.joinToString("\n"),
            carriedFloors = carried.size,
            matchedFloors = lines.count { line -> aliases.any { line.contains(it) } },
        )
    }

    /**
     * 选层、剥微信块、过滤、逐层截断后的正文行（`[第 N 层 …] 名字: 内容`）。批量分析的
     * 共享正文段与逐人命中层数都从这里取，保证与 [storyExcerpts] 同口径。
     */
    internal fun storyFloorLines(
        messages: List<ChatMessage>,
        floors: Int,
        mode: String,
        tags: List<String>,
    ): List<String> {
        data class FloorLine(val no: Int, val name: String, val time: Long, val text: String)

        val stamp = { millis: Long -> WechatTimeFormat.fmt(millis, "u-MM-dd HH:mm", Locale.US) }
        val greetingIndex = messages.indexOfFirst { it.role != MessageRole.System && it.content.isNotBlank() }
        // 先在原始楼层上开窗（开场白是否豁免由它是否在窗内决定），再逐层过滤、丢空层。
        data class RawFloor(val no: Int, val index: Int, val msg: ChatMessage)
        val window = buildList {
            var no = 0
            for ((index, msg) in messages.withIndex()) {
                if (msg.role == MessageRole.System || msg.content.isBlank()) continue
                no++
                add(RawFloor(no, index, msg))
            }
        }.takeLast(floors.coerceAtLeast(0))
        return window.mapNotNull { raw ->
            val stripped = WechatReplyParser.stripWechat(raw.msg.content)
            val text = if (raw.index == greetingIndex) stripped.trim() else WechatPromptKit.filterStoryFloor(stripped, mode, tags).trim()
            if (text.isEmpty()) return@mapNotNull null
            val name = raw.msg.name.ifBlank { if (raw.msg.role == MessageRole.User) "User" else "Character" }
            val floor = FloorLine(raw.no, name, WechatReplyParser.extractCurrentTime(raw.msg.content) ?: WX_TIME_UNSYNCED, text.take(STORY_FLOOR_CHARS))
            val time = if (wxTimeKnown(floor.time)) " · " + stamp(floor.time) else ""
            "[第 ${floor.no} 层$time] ${floor.name}: ${floor.text}"
        }
    }

    /** 行序列按总字数预算从最新往回装（保留下文、丢更旧的），输出保持原顺序。 */
    internal fun fitStoryLines(lines: List<String>, budget: Int = STORY_BUDGET_CHARS): List<String> {
        if (lines.sumOf { it.length + 1 } <= budget) return lines
        val picked = mutableListOf<String>()
        var used = 0
        for (line in lines.asReversed()) {
            val cost = line.length + 1
            if (used + cost > budget) continue
            picked.add(line)
            used += cost
        }
        return picked.asReversed()
    }

    /** 批量分析的逐人命中层数：行里含任一别名算一层（口径同 [storyExcerpts] 的 matchedFloors）。 */
    fun matchedFloorCount(lines: List<String>, aliases: List<String>): Int =
        lines.count { line -> aliases.any { line.contains(it) } }

    /** TA 的朋友圈足迹：TA 发的动态、TA 的评论、TA 赞过的动态；没有就空串。 */
    fun momentsText(data: WechatData, contactId: String, limit: Int = MOMENTS_LIMIT): String {
        val name = data.contact(contactId)?.displayName() ?: return ""
        val lines = mutableListOf<String>()
        val posts = data.moments.filter { it.contactId == contactId }.take(limit)
        for (post in posts) {
            val stamp = WechatTimeFormat.fmt(post.createdAtMillis, "u-MM-dd HH:mm", Locale.US)
            val media = post.images.mapNotNull { img -> img.declare.takeIf { it.isNotBlank() } }
                .joinToString("、") { "[$it]" }
            lines.add("$stamp ${post.text}${if (media.isEmpty()) "" else " $media"}")
        }
        if (posts.isNotEmpty()) lines.add(0, "TA 发的动态：")
        val comments = mutableListOf<String>()
        val likes = mutableListOf<String>()
        for (post in data.moments) {
            val author = data.momentAuthorName(post.contactId)
            for (comment in post.comments) {
                if (comment.authorId == contactId) {
                    comments.add("在「$author」的动态下评论：${comment.text}")
                }
            }
            if (post.contactId != contactId && contactId in post.likes) {
                val head = post.text.take(30).ifBlank { (post.images.firstOrNull()?.declare.orEmpty()).ifBlank { "（无文字）" } }
                likes.add("赞了「$author」的动态：$head")
            }
        }
        if (comments.isNotEmpty()) {
            lines.add("")
            lines.add("TA 的评论：")
            lines.addAll(comments.take(limit))
        }
        if (likes.isNotEmpty()) {
            lines.add("")
            lines.add("TA 赞过的动态：")
            lines.addAll(likes.take(limit))
        }
        if (lines.isEmpty()) return ""
        return "「$name」的朋友圈足迹（最近 $limit 条）：\n" + lines.joinToString("\n")
    }

    /**
     * TA 在的每个群的整窗记录（群名标头 + [WechatPromptKit.formatHistory]，各 [limit] 条），
     * 多个群空行分隔；TA 不在任何群里返回空串。群里的表现是评分与纪念日的重要材料。
     */
    fun groupChatsText(
        data: WechatData,
        contactId: String,
        limit: Int,
        mediaTier: String?,
        mediaFullCount: Int = WechatPromptKit.HISTORY_FULL_MEDIA_COUNT,
    ): String {
        val groups = data.chats.filter { it.type == WX_CHAT_GROUP && contactId in it.memberIds }
        if (groups.isEmpty()) return ""
        return groups.joinToString("\n\n") { chat ->
            "【群聊：${chat.groupName}】\n" + WechatPromptKit.formatHistory(data, chat, limit, mediaTier, mediaFullCount = mediaFullCount)
        }
    }

    /** 纪念日的合并落盘：全量 = 直接换成新结果；增量 = 旧 + 新按（标题，时间）去重、按时间升序（时间不详排最后），超 [WechatRelationshipOps.MILESTONE_LIMIT] 时先丢时间不详的、再丢最旧的。 */
    fun mergeMilestones(
        old: List<WxRelationshipMilestone>,
        fresh: List<WxRelationshipMilestone>,
        fullReplace: Boolean,
    ): List<WxRelationshipMilestone> {
        if (fullReplace) return fresh
        val merged = (old + fresh).distinctBy { it.title to it.timeMillis }
            .sortedWith(compareBy { if (it.timeMillis == 0L) Long.MAX_VALUE else it.timeMillis })
        if (merged.size <= MILESTONE_LIMIT) return merged
        // 超上限：优先丢时间不详的（价值最低），全丢了还超就丢最旧的——按时间升序保留。
        val dated = merged.filterNot { it.timeMillis == 0L }
        return if (dated.size > MILESTONE_LIMIT) dated.subList(dated.size - MILESTONE_LIMIT, dated.size) else dated
    }

    /**
     * 增量模式的【已知纪念日】段：每条一行 `N. 「标题」 时间｜detail`，提示词据此让模型
     * 只补新节点不重复输出。空列表返回空串（调用方整段不出）。
     */
    fun knownMilestonesText(milestones: List<WxRelationshipMilestone>): String {
        if (milestones.isEmpty()) return ""
        val stamp = { millis: Long -> WechatTimeFormat.fmt(millis, "u-MM-dd HH:mm", Locale.US) }
        return milestones.mapIndexed { index, m ->
            val time = if (m.timeMillis != 0L) stamp(m.timeMillis) else "时间不详"
            val detail = m.detail.take(60)
            "${index + 1}. 「${m.title}」 $time${if (detail.isBlank()) "" else "｜$detail"}"
        }.joinToString("\n")
    }

    /** 追加一条分析日志（最新的在前，截到 [WechatRelationshipOps.LOG_LIMIT] 条）。 */
    fun WechatData.withRelLog(log: WxRelLog): WechatData =
        copy(relLogs = (listOf(log) + relLogs).take(LOG_LIMIT))

    /**
     * 分析请求的 system 提示词：规则 + TA 的资料 + 我 + 各段材料（聊天记录 / 群聊 /
     * 朋友圈 / 正文 / 世界书）。材料段为空的整段不出。[knownMilestonesText] 非空时（增量
     * 模式）追加【已知纪念日】段，并把规则里里程碑输出的语义切成「只写新增」。
     */
    fun buildSystemPrompt(
        contact: WxContact,
        userInfo: WxUserInfo,
        chatText: String,
        momentsText: String,
        storyText: String,
        groupText: String = "",
        worldText: String = "",
        knownMilestonesText: String = "",
        milestoneIncremental: Boolean = false,
        expandNames: (String) -> String = { it },
    ): String {
        // 提示词里联系人只有昵称一个名字（remark 是用户私有的展示备注，不进请求）。
        val promptName = contactPromptName(contact)
        val nick = promptName.ifBlank { "TA" }
        val me = userInfo.nickname.ifBlank { "User" }
        val sb = StringBuilder(
            RULES_TEMPLATE
                .replace("{{nick}}", nick)
                .replace("{{me}}", me)
                .replace("{{msMode}}", msModeText(milestoneIncremental)),
        )
        sb.append("\n\n【TA 的资料】\n")
        sb.append("名字：").append(promptName)
        val relation = contact.profile.relationToMe.ifBlank { contact.relation }
        if (relation.isNotBlank()) sb.append("\n关系：").append(expandNames(relation))
        val persona = contact.profile.bio.ifBlank { contact.persona }
        if (persona.isNotBlank()) sb.append("\n人设：").append(expandNames(persona).take(600))
        sb.append("\n\n【我】\n").append(me)
        if (userInfo.description.isNotBlank()) sb.append("\n").append(expandNames(userInfo.description).take(400))
        if (chatText.isNotBlank()) sb.append("\n\n【聊天记录】\n").append(chatText)
        if (groupText.isNotBlank()) sb.append("\n\n【群聊】\n").append(groupText)
        if (momentsText.isNotBlank()) sb.append("\n\n【").append(nick).append("的朋友圈】\n").append(momentsText)
        if (storyText.isNotBlank()) sb.append("\n\n【正文剧情】\n").append(storyText)
        if (worldText.isNotBlank()) sb.append("\n\n【世界设定】\n").append(worldText)
        if (knownMilestonesText.isNotBlank()) sb.append("\n\n【已知纪念日】\n").append(knownMilestonesText)
        return sb.toString()
    }

    /** 纪念日语义段：增量 = 只写新增；全量 = 输出全部并整体替换（单人 / 批量共用一条文案）。 */
    private fun msModeText(milestoneIncremental: Boolean): String =
        if (milestoneIncremental) {
            "本次请求附有【已知纪念日】段（如果有）：里面列出的都是已经记录过的事件，**不要再输出它们**；milestones 只写新材料里**新发现**的关系节点，没有新发现就输出空数组。"
        } else {
            "milestones 输出材料里全部够格的节点（不只新增的）：输出结果将**整体替换**已有记录。"
        }

    /**
     * 批量分析里一个人的私有材料段（共享的「我」/ 正文 / 世界书不在这里，见
     * [buildBatchSystemPrompt]）。
     */
    data class BatchContactMaterial(
        val contact: WxContact,
        val chatText: String,
        val groupText: String,
        val momentsText: String,
        /** 增量模式的【已知纪念日】段；全量模式传空串。 */
        val knownMilestonesText: String = "",
    )

    /**
     * 批量分析的 system 提示词：共享材料（我 / 正文 / 世界书）只发一次，每人一段私有材料
     * （资料 / 聊天记录 / 群聊 / 朋友圈 / 已知纪念日）。纪念日语义与单人相同：增量 = 只补
     * 新增，全量 = 每人整体替换。
     */
    fun buildBatchSystemPrompt(
        contacts: List<BatchContactMaterial>,
        userInfo: WxUserInfo,
        storyText: String,
        worldText: String,
        milestoneIncremental: Boolean,
        expandNames: (String) -> String = { it },
    ): String {
        val me = userInfo.nickname.ifBlank { "User" }
        val sb = StringBuilder(
            BATCH_RULES_TEMPLATE
                .replace("{{me}}", me)
                .replace("{{msMode}}", msModeText(milestoneIncremental)),
        )
        sb.append("\n\n【我】\n").append(me)
        if (userInfo.description.isNotBlank()) sb.append("\n").append(expandNames(userInfo.description).take(400))
        if (storyText.isNotBlank()) sb.append("\n\n【共享材料 · 正文剧情】\n").append(storyText)
        if (worldText.isNotBlank()) sb.append("\n\n【共享材料 · 世界设定】\n").append(worldText)
        for (m in contacts) {
            // 同单人版：提示词里只有一个身份名（昵称），备注不进请求。
            val promptName = contactPromptName(m.contact)
            val nick = promptName.ifBlank { "TA" }
            sb.append("\n\n【联系人：").append(nick).append("】\n")
            sb.append("【TA 的资料】\n")
            sb.append("名字：").append(promptName)
            val relation = m.contact.profile.relationToMe.ifBlank { m.contact.relation }
            if (relation.isNotBlank()) sb.append("\n关系：").append(expandNames(relation))
            val persona = m.contact.profile.bio.ifBlank { m.contact.persona }
            if (persona.isNotBlank()) sb.append("\n人设：").append(expandNames(persona).take(600))
            if (m.chatText.isNotBlank()) sb.append("\n\n【聊天记录】\n").append(m.chatText)
            if (m.groupText.isNotBlank()) sb.append("\n\n【群聊】\n").append(m.groupText)
            if (m.momentsText.isNotBlank()) sb.append("\n\n【").append(nick).append("的朋友圈】\n").append(m.momentsText)
            if (m.knownMilestonesText.isNotBlank()) sb.append("\n\n【已知纪念日】\n").append(m.knownMilestonesText)
        }
        return sb.toString()
    }

    // ----------------------------------------------------------------------
    // 输出解析（逐字段宽容读取，见 [WechatJson]；不再整块 DTO 解码）
    // ----------------------------------------------------------------------

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val milestoneTimeFormats = listOf(
        "u-MM-dd HH:mm:ss",
        "u-MM-dd HH:mm",
        "u-MM-dd",
    ).map { java.time.format.DateTimeFormatter.ofPattern(it, Locale.US) }

    /** 模型给的事件时间：`yyyy-MM-dd HH:mm`（容忍带秒 / 只有日期），解不出 = 0。古代年份同样解析。 */
    internal fun parseMilestoneTime(raw: String): Long {
        val text = raw.trim()
        if (text.isEmpty()) return 0L
        val zone = java.time.ZoneId.systemDefault()
        for (format in milestoneTimeFormats) {
            val parsed = runCatching { java.time.LocalDateTime.parse(text, format) }.getOrNull()
            if (parsed != null) return parsed.atZone(zone).toInstant().toEpochMilli()
            val dateOnly = runCatching { java.time.LocalDate.parse(text, format) }.getOrNull()
            if (dateOnly != null) return dateOnly.atStartOfDay(zone).toInstant().toEpochMilli()
        }
        return 0L
    }

    /**
     * 解析模型的 JSON 输出为可落盘的分析。剥 think 块后取第一个 `{` 到最后一个 `}`，
     * 宽松解析；没有 JSON 或解不出返回 null。分值钳到 0-100，字段截断，里程碑按时间
     * 升序（时间不详的排最后）取前 [WechatRelationshipOps.MILESTONE_LIMIT] 条。
     * 联系人 id 由调用方填，不信模型。
     */
    fun parse(reply: String, contactId: String): WxRelationship? {
        val cleaned = WechatReplyParser.THINK_BLOCK.replace(reply, " ")
        val start = cleaned.indexOf('{')
        if (start < 0) return null
        val end = cleaned.lastIndexOf('}')
        if (end <= start) return null
        val obj = runCatching { json.parseToJsonElement(cleaned.substring(start, end + 1)).jsonObject }
            .getOrNull() ?: return null
        return obj.toRelationship(contactId)
    }

    /**
     * JSON 对象 → 落盘模型：**逐字段宽容读取**（[WechatJson]）。
     * scores 的 Int 字段此前整块解码：模型写成 "75" 或 75.5 就整次分析失败
     * （2026-12-25 收口）；现在坏值按 0 落、文本数字照收。整对象没实质内容返回 null
     * （批量模式里它对应「这个人没解析出结果」）。
     */
    private fun JsonObject.toRelationship(contactId: String): WxRelationship? {
        val scores = obj("scores")
        val notes = obj("notes")
        val milestones = elements("milestones")
            .mapNotNull { it as? JsonObject }
            .map { m ->
                val kind = m.text("kind").trim().lowercase(Locale.US)
                WxRelationshipMilestone(
                    kind = if (kind in MILESTONE_KINDS) kind else WX_MS_OTHER,
                    title = m.text("title").trim().take(24),
                    timeMillis = parseMilestoneTime(m.text("time")),
                    detail = m.text("detail").trim().take(160),
                    quote = m.text("quote").trim().take(80),
                    source = when (m.text("source").trim().lowercase(Locale.US)) {
                        WX_REL_SOURCE_WECHAT -> WX_REL_SOURCE_WECHAT
                        WX_REL_SOURCE_STORY -> WX_REL_SOURCE_STORY
                        else -> ""
                    },
                )
            }
            .sortedWith(compareBy { if (it.timeMillis == 0L) Long.MAX_VALUE else it.timeMillis })
            .take(MILESTONE_LIMIT)
        val trust = (scores?.intOrNull("trust") ?: 0).coerceIn(0, 100)
        val affection = (scores?.intOrNull("affection") ?: 0).coerceIn(0, 100)
        val intimacy = (scores?.intOrNull("intimacy") ?: 0).coerceIn(0, 100)
        val devotion = (scores?.intOrNull("devotion") ?: 0).coerceIn(0, 100)
        val summary = text("summary").trim().take(120)
        if (trust == 0 && affection == 0 && intimacy == 0 && devotion == 0 &&
            summary.isBlank() && milestones.isEmpty()
        ) {
            return null
        }
        return WxRelationship(
            contactId = contactId,
            stage = text("stage").trim().take(16),
            summary = summary,
            trust = trust,
            affection = affection,
            intimacy = intimacy,
            devotion = devotion,
            trustNote = notes?.text("trust").orEmpty().trim().take(80),
            affectionNote = notes?.text("affection").orEmpty().trim().take(80),
            intimacyNote = notes?.text("intimacy").orEmpty().trim().take(80),
            devotionNote = notes?.text("devotion").orEmpty().trim().take(80),
            milestones = milestones,
        )
    }

    /**
     * 批量输出的解析：优先按 JSON 数组逐人解析（每人一个带 name 的对象），退化时容忍
     * 模型只回了一个对象。结果按 name 匹配联系人（昵称 / 显示名 / 备注，已匹配过的跳过），
     * 匹配不上的条目与没解析出的人一并留在返回值之外，由调用方按失败记账——返回
     * contactId → 分析，绝不把一个人的结果写到另一个头上。
     */
    fun parseBatch(reply: String, contacts: List<WxContact>): Map<String, WxRelationship> {
        val cleaned = WechatReplyParser.THINK_BLOCK.replace(reply, " ")
        // 数组优先（逐元素宽容：坏元素跳过，不连累其他联系人的分析）；退化时接受单个对象。
        val objects = runCatching {
            val start = cleaned.indexOf('[')
            val end = cleaned.lastIndexOf(']')
            if (start < 0 || end <= start) emptyList()
            else json.parseToJsonElement(cleaned.substring(start, end + 1)).jsonArray.toList()
        }.getOrNull().orEmpty().mapNotNull { it as? JsonObject }
        val items = objects.ifEmpty {
            runCatching {
                val start = cleaned.indexOf('{')
                val end = cleaned.lastIndexOf('}')
                if (start < 0 || end <= start) emptyList()
                else listOf(json.parseToJsonElement(cleaned.substring(start, end + 1)).jsonObject)
            }.getOrNull().orEmpty()
        }
        val matched = mutableMapOf<String, WxRelationship>()
        for (item in items) {
            val name = item.text("name").trim()
            if (name.isEmpty()) continue
            val contact = contacts.firstOrNull { c ->
                c.id !in matched &&
                    (c.nickname.trim() == name || c.displayName().trim() == name || c.remark.trim() == name)
            } ?: continue
            item.toRelationship(contact.id)?.let { matched[contact.id] = it }
        }
        return matched
    }

    // ----------------------------------------------------------------------
    // 内置提示词（与其它内置提示词一样是中文原始字符串，不走 i18n、不进提示词槽）
    // ----------------------------------------------------------------------

    // 评分 / 铁律 / 阶段 / 纪念日 / 条目字段五段在单人与批量两个模板间共用：一处改，两边生效。
    private const val RULES_SCORING = """【评分】四个维度各 0-100，衡量的是 TA 对「我」的单向状态（不是关系亲密度，也不是「我」对 TA 的态度）：
- trust 信任：愿意对「我」说真话、暴露弱点、把秘密交给「我」。0 戒备；40 普通朋友；70 交心；90+ 毫无保留。
- affection 动情：在意、想念、吃醋、离不开。0 无感；40 有好感；70 明显喜欢；90+ 非你不可。
- intimacy 亲密：身体上的进度与默契（牵手、拥抱、接吻、同房、主动索取）。0 无接触；40 牵手拥抱；70 接吻以上；90+ 身体完全接纳并主动。
- devotion 独占：身心是否只属于「我」——排他、占有欲、愿意为「我」拒绝别人、以「我」为重心。0 随时可以走；40 认定了「我」；70 明确排他；90+ 完全属于「我」。"""

    private const val RULES_IRON = """【铁律】
1. 攻略的完成标准是「身心都完全属于我」。发生性关系只是亲密维度的一个节点，不代表动情和独占；肉体关系先行、心不在这儿的，affection / devotion 必须给低分。
2. 【TA 的资料】（关系、人设）写明的就是这段关系的**现状**，是权威材料：资料里已经写明关系很近（如恋人、夫妻、纠缠多年的旧情人、暗恋成痴）的，必须如实给到相应的高分——不能因为聊天记录和正文里还没有相处情节，就一律按陌生处理。资料之外（聊天、正文）没写到的进展才不猜，分数宁低不高；每个维度的 note 用一句话点出依据（引用事实，不空泛）。
3. 材料里 TA 的「内心」是 TA 没说出口的真实想法，权重高于嘴上说的。
4. 倒退也算：争吵、疏远、被发现脚踏两条船之后分数要降。"""

    private const val RULES_STAGE = """【阶段】stage：≤ 8 字概括当前关系阶段（如「初识」「暧昧期」「恋人」「貌合神离」）。summary：≤ 60 字，一句话说清现在卡在哪、TA 的真实态度。资料已写明关系时按资料定阶段；资料也没写、材料里又没有任何相处情节的，才是「初识」低分。没发生的事不要编造。"""

    private const val RULES_MILESTONE = """【纪念日】milestones：只记**关系节点**——改变了两人关系性质、或事后会被任何一方长久记得（会再提起、会庆祝、会回想起来的）事件。够格的只有四类：
1. 第一次类：第一次见面 / 第一次约会 / 第一次接吻 / 第一次发生关系 / 第一次表白 / 第一次吵架 / 第一次和好 / 称呼第一次变化（开始叫名字、改叫昵称）。其中「第一次见面」只要材料里能看出初遇场景就必记，title 写「第一次见面」或「初遇」。
2. 质变时刻：关系在某个具体瞬间升温或破裂——一句戳中内心的告白、一个被撞破的场面、一次下定的决心。
3. 承诺与信物：明确的约定、定情信物、改备注、见家长、同居决定。
4. 共同重大经历：一起渡过危险、生病照顾、旅行、共同保守的秘密。
资料里明确提到的关键往事（如「三年前在一起」「早已是他的人」）也算节点，可记入，time 定不出就省略、source 留空。
不够格的不要凑数：日常闲聊、单方面的小动作（递东西、招呼坐近、带礼上门、一句玩笑）、没有改变任何关系的普通场面，一概不算。每条自问「一周后双方还会主动想起或提起这件事吗」，不会就不记。宁缺毋滥：材料里没有够格的就输出空数组；一段关系通常 3~10 条，按时间先后。"""

    private const val RULES_ENTRY = """每条：kind 从 meet / chat / date / gift / kiss / night / confess / fight / promise / other 里选最接近的；title ≤ 12 字；time 取材料里该事件的时间（格式 yyyy-MM-dd HH:mm，定不出就省略）；detail 一两句经过；quote 原话摘录 ≤ 40 字（没有就省略）；source 为 "wechat"（聊天记录 / 朋友圈）或 "story"（正文），来自资料写明的往事就留空。"""

    private val RULES_TEMPLATE = """你是「{{nick}}」的攻略观察员。材料是「{{me}}」与 TA 之间的【TA 的资料】（关系、人设）、聊天记录（含 TA 在的群聊）、朋友圈足迹、正文剧情和世界设定。
你的任务：客观评估 TA 对「{{me}}」的攻略进度，并整理两人之间有纪念价值的事件。结果是给玩家看的攻略面板，不进入任何角色扮演。

$RULES_SCORING

$RULES_IRON

$RULES_STAGE

$RULES_MILESTONE
{{msMode}}
$RULES_ENTRY

【输出】只输出一个 JSON 对象，放在 ```json 代码块里，不要任何解释：
{
  "stage": "暧昧期",
  "summary": "嘴上不承认，但每天等我的消息",
  "scores": { "trust": 80, "affection": 62, "intimacy": 71, "devotion": 55 },
  "notes": { "trust": "把和前任的事只告诉了我", "affection": "…", "intimacy": "…", "devotion": "…" },
  "milestones": [
    { "kind": "meet", "title": "第一次见面", "time": "2025-10-12 20:15", "detail": "自习室借笔，她先开的口", "quote": "同学，借支笔", "source": "story" }
  ]
}"""

    private val BATCH_RULES_TEMPLATE = """你是多位联系人的攻略观察员。材料里【我】和【共享材料】（正文剧情、世界设定）人人相同；每个【联系人：名字】段是这个人各自的资料、聊天记录（含在的群聊）和朋友圈足迹。
你的任务：逐个客观评估每位联系人对「{{me}}」的攻略进度，并整理各人有纪念价值的事件。结果是给玩家看的攻略面板，不进入任何角色扮演。每个人的评估彼此独立，不要拿甲的情况影响乙的分数。

$RULES_SCORING

$RULES_IRON

$RULES_STAGE

$RULES_MILESTONE
{{msMode}}
$RULES_ENTRY

【输出】只输出一个 JSON 数组，放在 ```json 代码块里，不要任何解释。按材料里【联系人：名字】的出现顺序，每人一个对象，name 抄材料里标注的名字：
[
  { "name": "林芝夏", "stage": "暧昧期", "summary": "嘴上不承认，但每天等我的消息", "scores": { "trust": 80, "affection": 62, "intimacy": 71, "devotion": 55 }, "notes": { "trust": "把和前任的事只告诉了我", "affection": "…", "intimacy": "…", "devotion": "…" }, "milestones": [ { "kind": "meet", "title": "第一次见面", "time": "2025-10-12 20:15", "detail": "自习室借笔，她先开的口", "quote": "同学，借支笔", "source": "story" } ] }
]
材料不足以分析的人输出 {"name":"名字"}（其余字段省略）；材料里没有的人不要编造，也不要遗漏材料里有的人。"""
}
