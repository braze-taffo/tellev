package app.tellev.core.wechat

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 打招呼临时会话（M5）的纯逻辑：消息构造、请求提示词、回复解析、加好友裁决、
 * 印象标签、被拒冷却、主动敲门资格与转正建档（设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md
 * §5 / §8 / §16 / §18.3）。全部纯函数，JVM 可测；AI 调用走 `WechatComms.runModuleGeneration`
 * （实现在 `feature/wechat/greeting/WxGreetingModule.kt`，只拼参数）。
 */
internal object WechatGreetingOps {

    /** 结构化行的标记（提示词里教、解析里认）：都不是消息行，落库前整行剥掉。 */
    const val MARK_VERDICT = "好友申请"
    const val MARK_IMPRESSION = "印象"
    const val MARK_KNOCK = "敲门"
    const val MARK_END = "结束"

    /** 累计被拒这么多次后不再「主动申请」（§16；用户在 UI 看得到被拒史）。 */
    const val MAX_REJECTS = 3

    /** 主动敲门频率的设置上限（§8：每刷新段 0~3 人可配）。 */
    const val KNOCK_SETTING_MAX = 3

    /** 每个刷新段最多几人来敲门——默认值（§8：1；设置项 [WechatSettings.knockMaxPerSegment] 可调 0~3）。 */
    const val MAX_KNOCKS_PER_SEGMENT = 1

    /** 把设置里的敲门频率钳进合法范围 0..[KNOCK_SETTING_MAX]。 */
    fun clampKnocksPerSegment(value: Int): Int = value.coerceIn(0, KNOCK_SETTING_MAX)

    /** 一轮回复最多收几条印象标签（模型写成流水账时截断，不让档案膨胀）。 */
    private const val MAX_IMPRESSIONS = 8

    /** 开场白一条最多多少字：超长截断（模型偶尔写半段自白进来）。 */
    private const val OPENER_MAX_CHARS = 80

    // ----------------------------------------------------------------------
    // 消息构造
    // ----------------------------------------------------------------------

    /**
     * 一条打招呼消息。id 用 `g-` 短码（与正式私聊的 `wx-` 区分，故事导入不会碰它们）；
     * 发送人 [WX_ME] 或 [personId]，时间取手机共享时钟。语音带时长（与联系人的语音同一口径），
     * 图片 / 视频把 [text] 当提示词存进 app 自己的 tag（打招呼会话本期不出图，气泡只显示占位）。
     */
    fun greetingMessage(
        personId: String,
        senderIsMe: Boolean,
        text: String,
        type: String = WX_MSG_TEXT,
        nowMillis: Long,
    ): WxMessage {
        val base = WxMessage(
            id = "g-" + UUID.randomUUID().toString().substring(0, 8),
            senderId = if (senderIsMe) WX_ME else personId,
            type = type,
            text = text.trim(),
            createdAtMillis = nowMillis,
        )
        return when (type) {
            WX_MSG_VOICE -> base.copy(durationSec = WechatReplyAssembler.voiceDurationSec(base.text))
            WX_MSG_IMAGE, WX_MSG_VIDEO -> base.copy(text = WechatReplyParser.mediaTag(type, base.text))
            else -> base
        }
    }

    /**
     * 解析一轮打招呼回复为消息。只留文本 / 语音 / 图片三种行（红包、转账、定位、引用等
     * 陌生人临时会话没有的功能整行丢弃），全部算对方发的。结构化行（`[好友申请]` / `[印象]` /
     * `[敲门]` / `[结束]`）不是消息，先剥掉再看；带时间戳的行按手机时钟解析且整轮单调。
     */
    fun parseGreetingReply(reply: String, personId: String, nowMillis: Long): List<WxMessage> {
        val body = stripStructuralLines(reply)
        if (body.isBlank()) return emptyList()
        val lines = WechatReplyParser.parseLines(body)
        val out = mutableListOf<WxMessage>()
        var prev = nowMillis
        for (line in lines) {
            if (line.action.isNotEmpty() || line.act != null) continue
            if (line.type != WX_MSG_TEXT && line.type != WX_MSG_VOICE && line.type != WX_MSG_IMAGE) continue
            val at = WechatReplyParser.resolveMessageTime(line.time, nowMillis, prev)
            prev = at
            val message = WxMessage(
                id = "g-" + UUID.randomUUID().toString().substring(0, 8),
                senderId = personId,
                type = line.type,
                text = line.text.trim(),
                inner = line.inner,
                createdAtMillis = at,
                fromAi = true,
            )
            out += when (line.type) {
                WX_MSG_VOICE -> message.copy(durationSec = WechatReplyAssembler.voiceDurationSec(message.text))
                WX_MSG_IMAGE -> message.copy(declare = line.declare)
                else -> message
            }
        }
        return out
    }

    /**
     * 印象标签行：`[印象]标签1、标签2`（一行或多行都收）。按「、，,;；」拆、去重、截到
     * [MAX_IMPRESSIONS] 条；没有行返回空表。
     */
    fun parseImpressions(reply: String): List<String> {
        val regex = Regex("""[【\[]\s*${MARK_IMPRESSION}\s*[】\]]\s*(.*)""")
        val out = mutableListOf<String>()
        for (match in regex.findAll(reply)) {
            for (part in match.groupValues[1].split('、', '，', ',', ';', '；')) {
                val tag = part.trim().trim('*', '`', '"', '“', '”').trim()
                if (tag.isEmpty() || tag.length > 24) continue
                if (out.none { it == tag }) out += tag
                if (out.size >= MAX_IMPRESSIONS) return out
            }
        }
        return out
    }

    /** 对方明确结束了（输出一行 `[结束]`）：会话进入只能回看的状态。 */
    fun hasEndSignal(reply: String): Boolean =
        reply.lines().any { raw ->
            val line = raw.trim().trim('*', '`', '"', '“', '”').trim()
            line.startsWith("[${MARK_END}]") || line.startsWith("【${MARK_END}】") ||
                line.equals("[${MARK_END}]", ignoreCase = true)
        }

    /** 一轮打招呼回复的全部产出：消息 + 印象 + 结束信号 + 好友裁决。 */
    data class GreetingTurn(
        val messages: List<WxMessage>,
        val impressions: List<String>,
        val ended: Boolean,
        val verdict: FriendVerdict?,
    )

    fun parseGreetingTurn(reply: String, personId: String, nowMillis: Long): GreetingTurn = GreetingTurn(
        messages = parseGreetingReply(reply, personId, nowMillis),
        impressions = parseImpressions(reply),
        ended = hasEndSignal(reply),
        verdict = parseFriendVerdict(reply),
    )

    /** 结构化行整行剥掉（它们不是气泡），剥完再交给行解析器。 */
    private fun stripStructuralLines(reply: String): String = reply.lines()
        .filter { raw ->
            val line = raw.trim()
            line.isEmpty() || !(
                line.contains(MARK_VERDICT) || line.contains(MARK_IMPRESSION) ||
                    line.contains(MARK_KNOCK) || line.startsWith("[${MARK_END}]") ||
                    line.startsWith("【${MARK_END}】")
                )
        }.joinToString("\n")

    // ----------------------------------------------------------------------
    // 加好友裁决
    // ----------------------------------------------------------------------

    /** 好友申请的裁决。[reason] 是模型给的一句理由（可能为空）。 */
    sealed class FriendVerdict {
        data class Agree(val reason: String) : FriendVerdict()
        data class PoliteReject(val reason: String) : FriendVerdict()
        data class Reject(val reason: String) : FriendVerdict()
    }

    /** `[好友申请]同意：…`：裁决词最多几个字（模型偶尔写长句进来，按关键词归类）。 */
    private val VERDICT_LINE = Regex("""[【\[]\s*${MARK_VERDICT}\s*[】\]]\s*[:：]?\s*([^\s:：]{1,8})\s*[:：]?\s*(.*)""")

    /**
     * 裁决行解析：`[好友申请]同意：理由` / `婉拒` / `拒绝`。只认括号包着「好友申请」的行；
     * 一条都没有（模型没写、或写成了别的格式）返回 null —— 调用方按纪要 §16 重试一次后兜底。
     */
    fun parseFriendVerdict(reply: String): FriendVerdict? {
        for (raw in reply.lines()) {
            val line = raw.trim().trim('*', '`', '"', '“', '”').trim()
            val match = VERDICT_LINE.find(line) ?: continue
            val kind = match.groupValues[1]
            val reason = match.groupValues[2].trim().removeSuffix("。")
            return when {
                kind.contains("婉") || kind.contains("勉强") || kind.contains("暂") || kind.contains("再") -> FriendVerdict.PoliteReject(reason)
                kind.contains("不") -> FriendVerdict.Reject(reason)
                kind.contains("同意") || kind.contains("答应") || kind.contains("接受") || kind.contains("愿意") -> FriendVerdict.Agree(reason)
                kind.contains("拒") -> FriendVerdict.Reject(reason)
                else -> null
            }
        }
        return null
    }

    /**
     * 一次裁决请求的结果（[friendVerdictWithRetry] 的注入点）：[text] 为 null 表示这次请求
     * 本身失败（[error] 是已本地化的原因），有文本但不合协议也是一次失败。
     */
    data class VerdictAttempt(val text: String?, val error: String? = null)

    /** 裁决的最终结果：[verdict] null = 两次都没解析出（调用方按婉拒兜底并提示，纪要 §16）。 */
    data class FriendRequestOutcome(
        val verdict: FriendVerdict?,
        val attempts: Int,
        val lastError: String? = null,
    )

    /**
     * 加好友裁决的请求节奏（纪要 §16）：解析失败重试一次（原样重发请求），仍失败不硬编
     * 结果——调用方按婉拒处理（计数与冷却照记）并把 [FriendRequestOutcome.lastError] /
     * 解析失败提示给用户。请求与解析通过 [request] 注入，模块与测试共用同一套规则。
     */
    suspend inline fun friendVerdictWithRetry(crossinline request: suspend (attempt: Int) -> VerdictAttempt): FriendRequestOutcome {
        val first = request(1)
        val firstVerdict = first.text?.let { parseFriendVerdict(it) }
        if (firstVerdict != null) return FriendRequestOutcome(firstVerdict, 1, first.error)
        // 解析失败重试一次（原样重发同一请求）；仍失败不硬编结果，由调用方兜底。
        val second = request(2)
        val secondVerdict = second.text?.let { parseFriendVerdict(it) }
        return FriendRequestOutcome(secondVerdict, 2, second.error)
    }

    // ----------------------------------------------------------------------
    // 被拒冷却 / 敲门资格
    // ----------------------------------------------------------------------

    /**
     * 还能不能申请加好友：被拒后同一人冷 1 个刷新段（[WxNearbyPerson.rejectedSegment] 不是
     * 当前段），且累计被拒 < [MAX_REJECTS]。
     */
    fun canRequestAgain(person: WxNearbyPerson, segmentKey: String): Boolean =
        person.rejectedSegment != segmentKey && person.rejectedCount < MAX_REJECTS

    /**
     * 一个人现在能不能来敲门（§8）：心情非「戒备 / 烦躁」（还没刷新过 = 无法判断，放行）、
     * 未被拒满 [MAX_REJECTS] 次、本刷新段还没敲过（敲过门的人 [WxNearbyPerson.greetedMe] 且
     * 其打招呼会话停留在该段）、没转正。本段已敲的人数与每段上限由调用方传入。
     */
    fun knockEligible(
        person: WxNearbyPerson,
        segmentKey: String,
        chat: WxGreetingChat? = null,
        knocksThisSegment: Int = 0,
        maxPerSegment: Int = MAX_KNOCKS_PER_SEGMENT,
    ): Boolean {
        if (knocksThisSegment >= maxPerSegment) return false
        if (person.promotedContactId != null) return false
        if (person.rejectedCount >= MAX_REJECTS) return false
        if (person.greetedMe && chat?.lastActiveSegment == segmentKey) return false
        val mood = person.mood?.mood.orEmpty()
        return !(mood.contains("戒备") || mood.contains("烦躁"))
    }

    /** 本刷新段已经敲过门的人数（敲门落进打招呼会话的 [WxGreetingChat.lastActiveSegment]）。 */
    fun knocksThisSegment(data: WechatData, segmentKey: String): Int =
        data.nearbyPeople.count { person ->
            person.greetedMe && data.greetingChats.any { it.personId == person.id && it.lastActiveSegment == segmentKey }
        }

    /** 心情的排序权重：较好者优先（愉悦 > 平静 > 低落，戒备 / 烦躁已被资格筛掉）。 */
    private fun moodRank(person: WxNearbyPerson): Int = when {
        person.mood?.mood?.contains("愉悦") == true -> 0
        person.mood?.mood?.contains("平静") == true -> 1
        else -> 2
    }

    /** 敲门候选：本地（雾团里的人不算附近列表）、未转正、资格通过的，心情较好在前。 */
    fun knockCandidates(data: WechatData, segmentKey: String, maxPerSegment: Int = MAX_KNOCKS_PER_SEGMENT): List<WxNearbyPerson> {
        val chatOf = data.greetingChats.associateBy { it.personId }
        val knocked = knocksThisSegment(data, segmentKey)
        return data.nearbyPeople.asSequence()
            .filter { it.region.isBlank() && it.promotedContactId == null }
            .filter { knockEligible(it, segmentKey, chatOf[it.id], knocked, maxPerSegment) }
            .sortedBy { moodRank(it) }
            .take(maxPerSegment.coerceAtLeast(0))
            .toList()
    }

    /**
     * 敲门事件落地：每人一条打招呼开场进它的打招呼会话（没有则建），greetedMe / interacted
     * 置位、「附近的人」入口红点 +1。personId 匹配不到的（M4 的世界书人物变动等）整条丢弃。
     * [maxPerSegment] 是设置里的每段敲门上限（0 = 关闭）：按本段剩余名额截断，本段已敲过的
     * 人再来一条也不占名额。
     */
    fun applyKnockEvents(
        data: WechatData,
        events: List<WechatNearbyKnock.KnockEvent>,
        segmentKey: String,
        nowMillis: Long,
        maxPerSegment: Int = MAX_KNOCKS_PER_SEGMENT,
    ): WechatData {
        // 人不在档（解析出的名字对不回来、或已被换一批刷掉）或文本为空的整条丢弃，不开空会话。
        val known = data.nearbyPeople.mapTo(HashSet()) { it.id }
        val events = events.filter { it.personId in known && it.text.isNotBlank() }
        if (events.isEmpty()) return data
        val remaining = (clampKnocksPerSegment(maxPerSegment) - knocksThisSegment(data, segmentKey)).coerceAtLeast(0)
        if (remaining == 0) return data
        var chats = data.greetingChats
        // 同一批里同一人多条敲门只落第一条（AI 偶尔重复输出同一行）。
        val knocked = LinkedHashSet<String>()
        var applied = 0
        for (event in events) {
            if (event.personId in knocked) continue
            if (applied >= remaining) break
            val existing = chats.firstOrNull { it.personId == event.personId }
            // 本段已经敲过门的人不再占名额（提示词里不会列他，模型偶尔仍会写）。
            if (existing?.lastActiveSegment == segmentKey) continue
            val person = data.nearbyPeople.first { it.id == event.personId }
            val message = greetingMessage(
                event.personId, senderIsMe = false, text = event.text, nowMillis = nowMillis,
            ).copy(senderName = person.name, fromAi = true)
            chats = if (existing == null) {
                chats + WxGreetingChat(
                    personId = event.personId,
                    messages = listOf(message),
                    lastActiveSegment = segmentKey,
                )
            } else {
                chats.map {
                    if (it.personId != event.personId) it
                    else it.copy(messages = it.messages + message, lastActiveSegment = segmentKey)
                }
            }
            knocked += event.personId
            applied++
        }
        if (knocked.isEmpty()) return data
        return data.copy(
            greetingChats = chats,
            nearbyPeople = data.nearbyPeople.map {
                if (it.id !in knocked) it else it.copy(greetedMe = true, interacted = true)
            },
            nearbyUnread = data.nearbyUnread + knocked.size,
        )
    }

    // ----------------------------------------------------------------------
    // 提示词
    // ----------------------------------------------------------------------

    /** 第 1 / 3 类结构化档案压成一段（世界书角色的档案实时读条目，不走这里）。 */
    fun profileText(person: WxNearbyPerson): String {
        val p = person.profile
        val parts = listOf(
            "性别" to person.gender, "身份" to p.identity, "外貌" to p.appearance, "身材" to p.figure,
            "性格" to p.personality, "说话方式" to p.speechStyle, "关系" to p.relations, "简介" to p.bio,
        ).filter { it.second.isNotBlank() }
        if (parts.isEmpty()) return ""
        return parts.joinToString("；") { "${it.first}：${it.second}" }
    }

    /** `HH:mm`（打招呼历史与回复协议都用短时间，纪要 §5）。 */
    private fun shortStamp(millis: Long): String =
        if (millis <= 0L) "" else "[${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))}] "

    /** 打招呼历史的行文本（私聊同款行协议，让对方读得懂自己的输出格式）。 */
    fun greetingHistoryText(data: WechatData, chat: WxGreetingChat?, limit: Int = 30): String {
        if (chat == null) return ""
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val name = data.nearbyPeople.firstOrNull { it.id == chat.personId }?.name ?: chat.personId
        return chat.messages.takeLast(limit).joinToString("\n") { msg ->
            val tag = when (msg.type) {
                WX_MSG_VOICE -> "[语音]"
                WX_MSG_IMAGE, WX_MSG_VIDEO -> "[图片]"
                else -> "[文本]"
            }
            val body = when {
                msg.type == WX_MSG_VOICE -> msg.text.ifBlank { "（语音）" }
                msg.type == WX_MSG_IMAGE || msg.type == WX_MSG_VIDEO ->
                    msg.declare.ifBlank { "（图片）" }
                else -> msg.text
            }
            val spoken = if (msg.inner.isNotBlank()) "$body[内心]${msg.inner}" else body
            "${shortStamp(msg.createdAtMillis)}$tag${if (msg.senderId == WX_ME) myName else name}: $spoken"
        }
    }

    /**
     * 打招呼临时会话的系统提示词（§5）：底 = 微信私聊槽位文本（复用微信档位），叠加
     * 「陌生人 / 半临时会话」框架（可冷淡警惕、不透露隐私、不秒回、可结束），再拼对方档案
     * （[profileText]：世界书角色为条目正文，其余为结构化档案）、心情近况、位置、印象、
     * 打招呼历史与行协议。回复行协议与私聊一致，只输出该窗口的行。
     */
    fun buildGreetingPrompt(
        settingsSingleText: String,
        person: WxNearbyPerson,
        profileText: String,
        placeName: String,
        data: WechatData,
        nowMillis: Long,
        chat: WxGreetingChat? = null,
    ): String {
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val vars = greetingMacros(data, nowMillis, myName)
        val parts = mutableListOf<String>()
        parts += WechatPromptKit.expandMacros(settingsSingleText, vars)
        parts += buildString {
            append("【本次会话】这是微信「附近的人」里的陌生人临时会话（")
            append(person.name)
            append("还不是用户的好友，聊完不一定加）：你扮演 ")
            append(person.name)
            append(" 本人。")
            append("这是陌生人之间的搭话，你可以保持冷淡、警惕，可以不透露隐私、不秒回；")
            append("对方聊得让你没兴趣时，直接输出一行 [结束] 结束这次聊天。\n")
            append("【对方（用户）】")
            append(myName)
            if (data.userInfo.description.isNotBlank()) {
                append("，")
                append(WechatPromptKit.expandStoryNames(data.userInfo.description, myName, person.name))
            }
            append("\n【你的档案】")
            append(profileText.ifBlank { "（世界观里的普通路人，按名字自行贴合一个普通人的样子，不虚构超出设定的身份）" })
            person.mood?.let { mood ->
                append("\n【此刻心情】")
                append(mood.mood)
                if (mood.reason.isNotBlank()) append("（${mood.reason}）")
            }
            if (person.statusText.isNotBlank()) append("\n【你最近在干啥】").append(person.statusText)
            if (person.recentNotes.isNotEmpty()) {
                append("\n【你最近的小动态】").append(person.recentNotes.take(3).joinToString("；"))
            }
            if (placeName.isNotBlank()) append("\n【你此刻的位置】").append(placeName)
            if (person.impressions.isNotEmpty()) {
                append("\n【你对用户的印象】").append(person.impressions.joinToString("、"))
            }
        }
        val history = greetingHistoryText(data, chat)
        if (history.isNotBlank()) {
            parts += "【打招呼记录】（按时间先后，每行一条，格式：[HH:mm] [消息类型]昵称: 内容）\n$history"
        }
        parts += buildString {
            append("【输出要求】每行一条消息，格式：[HH:mm] [文本|语音|图片]")
            append(person.name)
            append(": 内容。只输出这个临时会话的行，不要解释、不要旁白、不要写用户说的话。")
            append("图片行把画面描述写在内容里（中文一句话即可），语音行写说出来的一句话。")
            append("想让对方对你的印象更具体时，可在最后另起一行输出 [印象]标签1、标签2（可选）。")
            append("想结束这次聊天时，在最后另起一行输出 [结束]。")
        }
        return parts.joinToString("\n\n")
    }

    /** 打招呼一轮的用户侧输入（新消息 + 提醒只扮演对方）。 */
    fun greetingUserTurn(text: String, myName: String, personName: String): String =
        "$myName 发来消息：${text.trim()}\n请以 $personName 的身份回复（行格式见上）。"

    /** 开场白请求的用户侧输入（系统提示词已带全部上下文，这里只要结果）。 */
    const val OPENER_USER_TURN = "请按上面的要求输出 3 条开场白，每条一行。"

    /**
     * 好友申请裁决的系统提示词（§5）：由 AI 按人设、世界观状态、聊天表现、当前心情、历史印象
     * 裁决同意 / 婉拒 / 拒绝。心情差成功率明显低、拒绝理由贴心情；输出协议是「可选的一条
     * 回复消息行 + 恰好一行 [好友申请]裁决：理由 + 可选 [印象]」。
     */
    fun buildFriendRequestPrompt(
        person: WxNearbyPerson,
        profileText: String,
        verifyText: String,
        placeName: String,
        data: WechatData,
        nowMillis: Long,
        chat: WxGreetingChat? = null,
        /** 全局破限槽位文本（私聊请求同款垫在最前；空 = 未设置）。 */
        jailbreakText: String = "",
    ): String {
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val vars = greetingMacros(data, nowMillis, myName)
        val parts = mutableListOf<String>()
        if (jailbreakText.isNotBlank()) parts += WechatPromptKit.expandMacros(jailbreakText, vars)
        parts += buildString {
            append("你扮演微信「附近的人」里的陌生人 ")
            append(person.name)
            append("（还不是用户的好友），现在对方给你发来了加好友申请，由你根据人设、世界观状态、")
            append("刚才聊天的表现、当前心情和对对方的印象裁决：同意 / 婉拒（还想再接触但不急着加）/ 拒绝。\n")
            append("【你的档案】").append(profileText.ifBlank { "（世界观里的普通路人，贴合一个普通人的样子）" })
            person.mood?.let { mood ->
                append("\n【此刻心情】").append(mood.mood)
                if (mood.reason.isNotBlank()) append("（${mood.reason}）")
                append("——心情差时同意的概率明显更低，拒绝的理由要贴合心情和近况。")
            }
            if (person.statusText.isNotBlank()) append("\n【你最近在干啥】").append(person.statusText)
            if (placeName.isNotBlank()) append("\n【你此刻的位置】").append(placeName)
            if (person.impressions.isNotEmpty()) {
                append("\n【你对用户的印象】").append(person.impressions.joinToString("、"))
            }
            append("\n【对方（申请人）】").append(myName)
            if (verifyText.isNotBlank()) append("\n【验证语】").append(verifyText.trim())
        }
        val history = greetingHistoryText(data, chat)
        if (history.isNotBlank()) {
            parts += "【刚聊过的内容】（聊天表现按这个判断）\n$history"
        }
        parts += buildString {
            append("【输出要求】第一行先给对方回一句话（格式：[HH:mm] [文本]")
            append(person.name)
            append(": 内容，可选但没有更生硬）；第二行输出恰好一行裁决结果，格式三选一：\n")
            append("[好友申请]同意：一句理由\n[好友申请]婉拒：一句理由\n[好友申请]拒绝：一句理由\n")
            append("最后可以另起一行输出 [印象]标签1、标签2（你对这次接触的印象，可选）。")
            append("不要输出其他任何解释。")
        }
        return parts.filter { it.isNotBlank() }.joinToString("\n\n")
    }

    /** 好友申请一轮的用户侧输入。 */
    fun friendRequestUserTurn(verifyText: String, myName: String, personName: String): String {
        val head = if (verifyText.isNotBlank()) {
            "$myName 向你发来了加好友申请，验证语：「${verifyText.trim()}」"
        } else {
            "$myName 向你发来了加好友申请（没写验证语）"
        }
        return "$head\n请以 $personName 的身份裁决并按上面的格式输出。"
    }

    /**
     * 「AI 帮我想开场白」（§8）：读对方档案 / 心情 / 近况 / 地点，出 2~3 条不同风格的开场白，
     * 每行一条、不带引号不带编号——UI 做成 chip 点选填进输入框。
     */
    fun buildOpenerPrompt(
        person: WxNearbyPerson,
        profileText: String,
        placeName: String,
        data: WechatData,
        nowMillis: Long,
    ): String {
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val parts = mutableListOf<String>()
        parts += buildString {
            append("用户要在微信「附近的人」里向陌生人 ")
            append(person.name)
            append(" 打第一次招呼，请替用户（")
            append(myName)
            append("）想 3 条不同风格的开场白（比如一条自然的、一条带点幽默的、一条直接一点但有分寸的）。")
            append("每条都要符合用户的身份、贴合对方档案和此刻时段，避免冒犯，单条不超过 40 字。\n")
            append("【对方档案】").append(profileText.ifBlank { "（世界观里的普通路人，按名字贴合普通人）" })
            person.mood?.let { append("\n【对方此刻心情】").append(it.mood) }
            if (person.statusText.isNotBlank()) append("\n【对方最近在干啥】").append(person.statusText)
            if (person.recentNotes.isNotEmpty()) {
                append("\n【对方最近的小动态】").append(person.recentNotes.take(3).joinToString("；"))
            }
            if (placeName.isNotBlank()) append("\n【对方此刻的位置】").append(placeName)
        }
        parts += "【输出要求】每条一行，一行一条开场白，共 3 行；不要编号、不要引号、不要解释。"
        return parts.joinToString("\n\n")
    }

    /** 开场白回复解析：逐行剥列表记号与引号，非空的收，最多 3 条、单条截断。 */
    fun parseOpeners(reply: String): List<String> {
        val BULLET = Regex("""^(?:[-•*]|\d+[.、)])\s*""")
        val lines = reply.lines().mapNotNull { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            // 先记下有没有编号 / 项目符号（* 号两端剥掉后就看不出标记了），再剥记号。
            val marked = BULLET.containsMatchIn(trimmed)
            val line = BULLET.replace(
                trimmed.trim('*', '`', '"', '“', '”', '「', '」', '『', '』').trim(),
                "",
            ).trim().trim('"', '“', '”', '`', '*', '`', '「', '」', '『', '』').take(OPENER_MAX_CHARS)
            if (line.isEmpty()) null else line to marked
        }
        // 模型爱先来一句前言：有编号 / 项目符号的行占多数时，前言行（无记号）整批丢掉。
        val marked = lines.filter { it.second }.map { it.first }
        val picked = if (marked.size >= 2 && lines.size > marked.size) marked else lines.map { it.first }
        val out = mutableListOf<String>()
        for (line in picked) {
            if (out.none { it == line }) out += line
            if (out.size >= 3) return out
        }
        return out
    }

    /** 提示词里的宏（私聊同款：{{user}} / {{chatName}} / {{date}} / {{time}}…）。 */
    private fun greetingMacros(data: WechatData, nowMillis: Long, myName: String): Map<String, String> {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm EEEE", Locale.getDefault()).format(Date(nowMillis))
        return mapOf(
            "user" to myName,
            "chatName" to "",
            "chatType" to "私聊",
            "date" to SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(nowMillis)),
            "time" to time,
            "now" to time,
            "members" to "",
        )
    }

    /**
     * 私聊槽位文本之前照例垫一层全局破限槽（私聊请求同款，读法参考 WechatComms.forSession）：
     * 读不到（未接）时返回空串，调用方过滤掉。
     */
    private fun settingsJailbreakIfPresent(data: WechatData, vars: Map<String, String>): String = ""

    // ----------------------------------------------------------------------
    // 转正（加好友同意）
    // ----------------------------------------------------------------------

    /**
     * 转正后的联系人 id：沿用 AI 联系人的「名字即 id」规则（[WechatContactMerge.aiContactId]），
     * 已有同名 id（重名老联系人）时加 `-2`、`-3`… 后缀保证是新建，不碰旧档。
     */
    fun promotionContactId(data: WechatData, name: String): String {
        val base = WechatContactMerge.aiContactId(name)
        if (data.contacts.none { it.id == base }) return base
        var index = 2
        while (data.contacts.any { it.id == "$base-$index" }) index++
        return "$base-$index"
    }

    /** 第 1 / 3 类档案压成联系人 persona（世界书角色档案挂引用，persona 留简述即可）。 */
    private fun personaSummary(person: WxNearbyPerson): String {
        val text = profileText(person)
        return text.ifBlank { "在「附近的人」认识的 ${person.name}（档案来自世界书条目）" }
    }

    /**
     * 把一个附近的人转正成正式联系人（§5 加好友同意）：建档（id 沿用 AI 联系人规则、
     * source 仍是 "ai"、nearbySource 记来源）、打招呼消息迁进正式私聊窗口（对方的行带上
     * 发送人名），打招呼会话从 [WechatData.greetingChats] 移除、person 保留并记
     * [WxNearbyPerson.promotedContactId]。已在档（重跑、或已转正）原样返回。
     */
    fun promoteToContact(data: WechatData, personId: String, nowMillis: Long = 0L): WechatData {
        val person = data.nearbyPeople.firstOrNull { it.id == personId } ?: return data
        if (person.promotedContactId != null) return data
        val contactId = promotionContactId(data, person.name)
        val contact = WxContact(
            id = contactId,
            nickname = person.name,
            persona = personaSummary(person),
            relation = person.profile.relations,
            avatarPath = person.avatarPath.orEmpty(),
            avatarPrompt = person.avatarPrompt,
            source = "ai",
            placeId = person.placeId.takeIf { it.isNotBlank() },
            placeRegion = person.region,
            worldBookRef = person.worldBookRef,
            nearbySource = "nearby-" + person.source,
        )
        val chat = data.greetingChats.firstOrNull { it.personId == personId }
        val moved = chat?.messages.orEmpty().map { message ->
            if (message.senderId == personId) message.copy(senderName = person.name) else message
        }
        return data.copy(
            contacts = data.contacts + contact,
            chats = data.chats + WxChat(
                id = contactId,
                type = WX_CHAT_SINGLE,
                contactId = contactId,
                messages = moved,
            ),
            greetingChats = data.greetingChats.filterNot { it.personId == personId },
            nearbyPeople = data.nearbyPeople.map {
                if (it.id != personId) it else it.copy(interacted = true, persisted = true, promotedContactId = contactId)
            },
        )
    }

    /**
     * 一轮打招呼的落库：追加对方消息、并入印象、记结束、刷新 [WxGreetingChat.lastActiveSegment]
     * 与 person 的互动位（greetedByMe / interacted）。[personId] 不在档时原样返回。
     */
    fun applyGreetingTurn(
        data: WechatData,
        personId: String,
        turn: GreetingTurn,
        segmentKey: String,
    ): WechatData {
        val chat = data.greetingChats.firstOrNull { it.personId == personId }
            ?: WxGreetingChat(personId = personId)
        val impressions = (data.nearbyPeople.firstOrNull { it.id == personId }?.impressions.orEmpty() + turn.impressions)
            .distinct()
        return data.copy(
            greetingChats = run {
                val updated = chat.copy(
                    messages = chat.messages + turn.messages,
                    lastActiveSegment = segmentKey,
                    ended = chat.ended || turn.ended,
                )
                if (data.greetingChats.none { it.personId == personId }) data.greetingChats + updated
                else data.greetingChats.map { if (it.personId == personId) updated else it }
            },
            nearbyPeople = data.nearbyPeople.map {
                if (it.id != personId) it
                else it.copy(greetedByMe = true, interacted = true, impressions = impressions)
            },
        )
    }

    /**
     * 用户消息落库（没有会话则建）：打招呼是双向动作，发出即算打过招呼。
     * [ended] 为 true 的会话不再收消息（UI 已禁用，这里是兜底）。
     */
    fun withUserGreetingMessage(data: WechatData, personId: String, message: WxMessage, segmentKey: String): WechatData {
        if (data.nearbyPeople.none { it.id == personId }) return data
        val existing = data.greetingChats.firstOrNull { it.personId == personId }
        if (existing?.ended == true) return data
        val updated = (existing ?: WxGreetingChat(personId = personId)).copy(
            messages = existing?.messages.orEmpty() + message,
            lastActiveSegment = segmentKey,
        )
        return data.copy(
            greetingChats = if (existing == null) data.greetingChats + updated
            else data.greetingChats.map { if (it.personId == personId) updated else it },
            nearbyPeople = data.nearbyPeople.map {
                if (it.id != personId) it else it.copy(greetedByMe = true, interacted = true)
            },
        )
    }

    /** 一条拒绝落在打招呼会话里：对方的行、理由就是内容（空理由不落）。 */
    fun withRejectMessage(data: WechatData, personId: String, reason: String, nowMillis: Long): WechatData {
        if (reason.isBlank()) return data
        val message = greetingMessage(personId, senderIsMe = false, text = reason, nowMillis = nowMillis)
        val existing = data.greetingChats.firstOrNull { it.personId == personId }
        val updated = (existing ?: WxGreetingChat(personId = personId)).copy(
            messages = existing?.messages.orEmpty() + message,
        )
        return data.copy(
            greetingChats = if (existing == null) data.greetingChats + updated
            else data.greetingChats.map { if (it.personId == personId) updated else it },
        )
    }

    /** 一次被拒的落库：计数 +1、记下被拒的刷新段（冷 1 段）、person 保留、标记已互动。 */
    fun withFriendReject(data: WechatData, personId: String, segmentKey: String): WechatData = data.copy(
        nearbyPeople = data.nearbyPeople.map {
            if (it.id != personId) it
            else it.copy(
                friendRequestCount = it.friendRequestCount + 1,
                rejectedCount = it.rejectedCount + 1,
                rejectedSegment = segmentKey,
                interacted = true,
            )
        },
    )

    /** 一次（无论结果）申请的落库：计数 +1、标记已互动。 */
    fun withFriendRequestCounted(data: WechatData, personId: String): WechatData = data.copy(
        nearbyPeople = data.nearbyPeople.map {
            if (it.id != personId) it else it.copy(friendRequestCount = it.friendRequestCount + 1, interacted = true)
        },
    )
}
