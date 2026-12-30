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
    /** 对方（AI）主动加用户好友：`[加好友]理由`，进会话弹层等用户处理。 */
    const val MARK_FRIEND_ASK = "加好友"

    /** 累计被拒这么多次后不再「主动申请」（§16；用户在 UI 看得到被拒史）。 */
    const val MAX_REJECTS = 3

    /** 主动敲门频率的设置上限（§8：每刷新段 0~3 人可配）。 */
    const val KNOCK_SETTING_MAX = 3

    /** 每个刷新段**至少**几人来敲门——默认值（设置项 [WechatSettings.knockMinPerSegment] 可调 0~3）。 */
    const val MIN_KNOCKS_PER_SEGMENT = 1

    /** 把设置里的敲门频率钳进合法范围 0..[KNOCK_SETTING_MAX]。 */
    fun clampKnocksPerSegment(value: Int): Int = value.coerceIn(0, KNOCK_SETTING_MAX)

    /** 一轮回复最多收几条印象标签（模型写成流水账时截断，不让档案膨胀）。 */
    private const val MAX_IMPRESSIONS = 8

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
     * 解析一轮打招呼回复为消息。与正式聊天同一套白名单（2026-12-25 对齐：此前只收文本 / 语音 /
     * 图片 / 视频，红包、转账、定位、引用整行丢弃——而提示词和历史又教了这些写法），全部算对方发的。
     * 结构化行（`[好友申请]` / `[印象]` / `[敲门]` / `[结束]`）与 `<location>` 块不是消息，先剥掉再看；
     * 带时间戳的行按手机时钟解析且整轮单调。
     */
    fun parseGreetingReply(
        reply: String,
        chat: WxChat,
        data: WechatData,
        personId: String,
        nowMillis: Long,
        /** SINGLE 槽位的内容档位：档位不支持的图片 / 视频由 assembler 降级成说明文字。 */
        mediaTier: String? = null,
    ): List<WxMessage> = parseGreetingLines(reply, chat, data, personId, nowMillis, mediaTier).messages

    /** 一轮打招呼回复解析出的东西：落库的消息 + 解析出的消息行（位置行要再读）+ 动作行。 */
    data class GreetingLines(
        val messages: List<WxMessage>,
        /** 交给 assembler 的全部消息行（红包 / 转账 / 定位 / 引用 …）。 */
        val lines: List<WechatReplyParser.ParsedLine>,
        /** 动作行（`[领取红包]` / `[收转账]` / `[视频来电]` …）：不产生消息，由调用方处置。 */
        val actionLines: List<WechatReplyParser.ParsedLine>,
    )

    fun parseGreetingLines(
        reply: String,
        chat: WxChat,
        data: WechatData,
        personId: String,
        nowMillis: Long,
        mediaTier: String? = null,
    ): GreetingLines {
        val body = stripStructuralLines(
            WechatMoodOps.stripMoodBlocks(WechatLocationOps.stripLocationBlocks(WechatReplyParser.unwrapJsonShell(reply))),
        )
        if (body.isBlank()) return GreetingLines(emptyList(), emptyList(), emptyList())
        val parsed = WechatReplyParser.parseLines(body)
        val actionLines = parsed.filter { it.action.isNotEmpty() }
        // 括号动作行（`act`）不是消息；其余类型与正式聊天一样全收。
        val lines = parsed.filter { it.action.isEmpty() && it.act == null }
        if (lines.isEmpty()) return GreetingLines(emptyList(), emptyList(), actionLines)
        // 与正式聊天同一套行解析：注入对端名字（发送人 / 反转归属 / 引用名），
        // 时间戳按手机时钟、整轮单调，媒体按档位降级（§3.4 / §7.3）。
        val messages = WechatReplyAssembler.messagesFromLines(
            chat = chat,
            data = data,
            lines = lines,
            clock = nowMillis,
            mediaTier = mediaTier,
            aiReply = true,
            peerName = data.nearbyPeople.firstOrNull { it.id == personId }?.name,
        )
        return GreetingLines(messages, lines, actionLines)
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
        /** 对方主动加用户好友（`[加好友]` 行）：窗口弹层等用户同意 / 婉拒。 */
        val friendRequest: Boolean = false,
        val friendRequestReason: String = "",
        /** 解析出的消息行（`[定位]` 行要再读一遍落位置）。 */
        val lines: List<WechatReplyParser.ParsedLine> = emptyList(),
        /** 动作行（领取红包 / 收退转账 / [视频来电]）：落库时交给 [WechatReplyAssembler.actionsFromLines]。 */
        val actionLines: List<WechatReplyParser.ParsedLine> = emptyList(),
    )

    fun parseGreetingTurn(
        reply: String,
        chat: WxChat,
        data: WechatData,
        personId: String,
        nowMillis: Long,
        mediaTier: String? = null,
    ): GreetingTurn {
        // 模型把整轮打包成 {"reply","decision","impression"} 的情况先拆回行协议（2026-12-25）。
        val text = WechatReplyParser.unwrapJsonShell(reply)
        val parsed = parseGreetingLines(text, chat, data, personId, nowMillis, mediaTier)
        return GreetingTurn(
            messages = parsed.messages,
            impressions = parseImpressions(text),
            ended = hasEndSignal(text),
            verdict = parseFriendVerdict(text),
            friendRequest = parseFriendAsk(text) != null,
            friendRequestReason = parseFriendAsk(text).orEmpty(),
            lines = parsed.lines,
            actionLines = parsed.actionLines,
        )
    }

    /** `[加好友]理由` 行：对方主动想加用户；没有返回 null（理由可空）。 */
    fun parseFriendAsk(reply: String): String? {
        for (raw in reply.lines()) {
            val line = raw.trim().trim('*', '`', '"', '“', '”').trim()
            val regex = Regex("""[【\[]\s*${MARK_FRIEND_ASK}\s*[】\]]\s*[:：]?\s*(.*)""")
            val match = regex.find(line) ?: continue
            return match.groupValues[1].trim().removeSuffix("。")
        }
        return null
    }

    /** 结构化行整行剥掉（它们不是气泡），剥完再交给行解析器。 */
    private fun stripStructuralLines(reply: String): String = reply.lines()
        .filter { raw ->
            val line = raw.trim()
            line.isEmpty() || !(
                line.contains(MARK_VERDICT) || line.contains(MARK_IMPRESSION) ||
                    line.contains(MARK_KNOCK) ||
                    line.contains("[${MARK_FRIEND_ASK}]") || line.contains("【${MARK_FRIEND_ASK}】") ||
                    line.startsWith("[${MARK_END}]") || line.startsWith("【${MARK_END}】")
                )
        }.joinToString("\n")

    /** 括号包着的结构化标记（任意位置）：`[好友申请]` / `【印象】` 等。 */
    private val STRUCTURAL_MARKER = Regex(
        """[【\[]\s*(?:${MARK_VERDICT}|${MARK_IMPRESSION}|${MARK_KNOCK}|${MARK_FRIEND_ASK}|${MARK_END})\s*[】\]]""",
    )

    /**
     * 正式私聊也剥结构化标记行（2026-12-25）：联系人转正后，模型偶尔把裁决轮的
     * `[好友申请]同意：…` / `[印象]…` 行带进普通回复。与临时会话的 [stripStructuralLines] 不同，
     * 这里只认**括号包着标记**的行——私聊里「我看到你的好友申请了」是正文，不能按 contains 剥。
     */
    fun stripStructuralMarkerLines(reply: String): String =
        reply.lines().filter { it.isBlank() || !STRUCTURAL_MARKER.containsMatchIn(it) }.joinToString("\n")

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
     * 结果——调用方兜底：请求本身失败（两次 [VerdictAttempt.text] 都为 null，[FriendRequestOutcome.lastError]
     * 有值）只报错不算被拒；有文本但解析不出才按婉拒处理（计数与冷却照记）。请求与解析通过
     * [request] 注入，模块与测试共用同一套规则。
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
    // 敲门资格
    // ----------------------------------------------------------------------

    /**
     * 一个人现在能不能来敲门（V2 §8.2 硬过滤）：没转正、未被拒满 [MAX_REJECTS] 次、
     * 本刷新段还没敲过（敲过门的人 [WxNearbyPerson.greetedMe] 且其打招呼会话停留在该段）、
     * 会话没有 ended。心情不再拦人（打分表里戒备 −5 / 烦躁 −3 自己会沉底）。
     * 注意：这里的「排除转正」只限敲门——心情刷新的范围**不含**这条过滤（见
     * WechatNearbyGenerator 的名单口径注释，恒全量本地人含转正）。
     */
    fun knockEligible(
        person: WxNearbyPerson,
        segmentKey: String,
        chat: WxGreetingChat? = null,
    ): Boolean {
        if (person.promotedContactId != null) return false
        if (person.rejectedCount >= MAX_REJECTS) return false
        // 被拒后冷 1 个刷新段（2026-12-28）：刚被拒的同一段不再敲门，紧接的下一段也跳过，
        // 再下一段恢复。老档 rejectedSegment 为空 / 格式坏 → 没有冷却（解析失败按无冷却）。
        val rejected = person.rejectedSegment.takeIf { it.isNotBlank() }
        if (rejected != null) {
            val nowIndex = WechatTimeFormat.segmentIndex(segmentKey)
            val rejectedNext = WechatTimeFormat.segmentIndexAfter(rejected)
            if (nowIndex != null && rejectedNext != null && nowIndex <= rejectedNext) return false
        }
        // 2026-12-27：凌晨的推销 / 招揽不进候选（房产 / 保险 / 课程中介半夜敲门不合常理）；
        // 夜场营生不受限，普通交友也不受限。
        if (whiteSolicitorAtDawn(person, segmentKey)) return false
        if (person.greetedMe && chat?.lastActiveSegment == segmentKey) return false
        return chat?.ended != true
    }

    /** 凌晨 + 推销 / 招揽（sales / recruit）：不合常理的半夜敲门。 */
    fun whiteSolicitorAtDawn(person: WxNearbyPerson, segmentKey: String): Boolean =
        WechatTimeFormat.nearbySegmentPart(segmentKey) == "dawn" &&
            person.shade == WX_SHADE_NONE &&
            person.isSoliciting

    /** 本刷新段已经敲过门的人数（敲门落进临时会话的 `nearbyMeta.lastActiveSegment`）。 */
    fun knocksThisSegment(data: WechatData, segmentKey: String): Int {
        val views = NearbyChatStore.views(data)
        return data.nearbyPeople.count { person ->
            person.greetedMe && views.any { it.personId == person.id && it.lastActiveSegment == segmentKey }
        }
    }

    /** 敲门打分的门槛（V2 §8.2）：低于这个分不敲。 */
    const val KNOCK_MIN_SCORE = 3

    /** 我在同城动态里和 TA 互动过 / 我给 TA 的帖子点过赞时的加分。 */
    const val KNOCK_SCORE_MY_LIKE = 4
    const val KNOCK_SCORE_FEED_CONTACT = 2
    const val KNOCK_SCORE_SAME_PLACE = 1

    /**
     * 敲门候选打分（V2 §8.2，纯函数）：来意（sales / recruit +5、seekHelp +4、dating +3、
     * 其余 +2）+ 阶层（公众人物 −4）+ 心情（愉悦 / 平静 / 低落 / 烦躁 / 戒备 = +2 / 0 / −1 / −3 / −5）
     * + 我给 TA 朋友圈点过赞 +4 + 同城动态互动过 +2 + 同在一地点 +1。
     */
    fun knockScore(person: WxNearbyPerson, myPlaceName: String, data: WechatData): Int {
        var score = 0
        when (person.profile.hidden.intent) {
            WX_INTENT_SALES, WX_INTENT_RECRUIT -> score += 5
            WX_INTENT_SEEK_HELP -> score += 4
            WX_INTENT_DATING -> score += 3
            else -> score += 2
        }
        if (person.profile.hidden.socialClass.contains("公众人物")) score -= 4
        val mood = person.mood?.mood.orEmpty()
        score += when {
            mood.contains("愉悦") -> 2
            mood.contains("平静") -> 0
            mood.contains("低落") -> -1
            mood.contains("烦躁") -> -3
            mood.contains("戒备") -> -5
            else -> 0
        }
        // 我给 TA 朋友圈点过赞（V2 §7：陌生人 moments 的 likes 含 WX_MOMENT_ME）。
        if (person.moments.any { WX_MOMENT_ME in it.likes }) score += KNOCK_SCORE_MY_LIKE
        // 我在同城动态和 TA 互动过：TA 的帖子我赞过 / 评论过，或我对 TA 的帖子…（同一条规则的两侧）。
        val interacted = data.localFeed?.posts.orEmpty().any { post ->
            post.authorId == person.id &&
                (WX_ME in post.likes || post.comments.any { it.authorId == WX_ME })
        }
        if (interacted) score += KNOCK_SCORE_FEED_CONTACT
        // TA 此刻和我同在一个地点。
        if (myPlaceName.isNotBlank() && person.placeName == myPlaceName) score += KNOCK_SCORE_SAME_PLACE
        return score
    }

    /**
     * 敲门候选（V2 §8.2）：硬过滤（雾团、已转正、拉黑、本段敲过、被拒满 3 次、ended 会话、
     * 性别不符设置——仅女性模式下的男性）后按 [knockScore] 降序取**还差的人数**；
     * 这是「每段至少 N 人敲门」的实现：先取分数达标的，人数不够时再按分数往下补，
     * 保证只要池子里还有合格的人就能凑够 N。本段已经够数时返回空列表（提示词整段不进）。
     * [excludePersonIds] = 不进候选的人（并发刷新时本轮要换掉的未保留名单：刷了也会被删，不白花调用）。
     */
    fun knockCandidates(
        data: WechatData,
        segmentKey: String,
        minPerSegment: Int = MIN_KNOCKS_PER_SEGMENT,
        genderMode: String = WX_NEARBY_GENDER_ANY,
        myPlaceName: String = "",
        excludePersonIds: Set<String> = emptySet(),
    ): List<WxNearbyPerson> {
        val need = (clampKnocksPerSegment(minPerSegment) - knocksThisSegment(data, segmentKey))
            .coerceAtLeast(0)
        if (need == 0) return emptyList()
        return orderedKnockCandidates(data, segmentKey, genderMode, myPlaceName, excludePersonIds).take(need)
    }

    /**
     * 按敲门分数降序的合格人选（不看本段已敲人数、不看分数门槛）：[knockCandidates] 与
     * [ensureMinimumKnocks] 共用。分数达标的排前面，低分的排在后面只用于凑够「至少 N 人」。
     */
    private fun orderedKnockCandidates(
        data: WechatData,
        segmentKey: String,
        genderMode: String,
        myPlaceName: String,
        excludePersonIds: Set<String> = emptySet(),
    ): List<WxNearbyPerson> {
        val chatOf = NearbyChatStore.views(data).associateBy { it.personId }
        val blocked = data.nearbyBlocklist.map { it.trim() }.toSet()
        val femaleOnly = normalizeNearbyGenderMode(genderMode) == WX_NEARBY_GENDER_FEMALE_ONLY
        val ranked = data.nearbyPeople.asSequence()
            .filter { it.region.isBlank() && it.promotedContactId == null }
            .filter { it.id !in excludePersonIds }
            .filter { it.name.trim() !in blocked }
            .filter { !(femaleOnly && it.gender == "男") }
            .filter { knockEligible(it, segmentKey, chatOf[it.id]) }
            .map { it to knockScore(it, myPlaceName, data) }
            .sortedByDescending { (_, score) -> score }
            .toList()
        return ranked.filter { (_, score) -> score >= KNOCK_MIN_SCORE }.map { it.first } +
            ranked.filter { (_, score) -> score < KNOCK_MIN_SCORE }.map { it.first }
    }

    /**
     * 保证本段敲门人数**至少** [minPerSegment]：AI 没写够（或压根没写）时，按分数顺序挑还差的
     * 人，用 [WechatNearbyKnock.fallbackOpening] 的本地开场白补敲门。已够数原样返回；
     * 池子里没有合格的人就尽量补、补不满也不报错。0 = 不保证。
     */
    fun ensureMinimumKnocks(
        data: WechatData,
        segmentKey: String,
        minPerSegment: Int,
        nowMillis: Long,
        genderMode: String = WX_NEARBY_GENDER_ANY,
        myPlaceName: String = "",
    ): WechatData {
        val min = clampKnocksPerSegment(minPerSegment)
        if (min <= 0) return data
        val need = (min - knocksThisSegment(data, segmentKey)).coerceAtLeast(0)
        if (need == 0) return data
        // 本地兜底只补没回过的人（2026-12-28）：兜底开场白是「第一次搭话」口吻，用于老会话会穿帮；
        // AI 写够则不受影响（B 组由提示词分组负责）。
        val people = orderedKnockCandidates(data, segmentKey, genderMode, myPlaceName)
            .filter { !hasRepliedGreeting(data, it) }
            .take(need)
        if (people.isEmpty()) return data
        val events = people.map { person ->
            WechatNearbyKnock.KnockEvent(
                personId = person.id,
                text = WechatNearbyKnock.fallbackOpening(person),
                name = person.name,
                reason = WechatNearbyKnock.fallbackReason(person),
                fallback = true,
            )
        }
        return applyKnockEvents(data, events, segmentKey, nowMillis)
    }

    /**
     * 敲门事件落地：每人一条打招呼开场进它的打招呼会话（没有则建），greetedMe / interacted
     * 置位、「附近的人」入口红点 +1。personId 匹配不到的（M4 的世界书人物变动等）整条丢弃。
     * 数量由调用方控制（「每段至少 N 人」：候选名单只列还差的人；批量生成最多 2 人），这里
     * 不再按每段总人数截断——本段已经敲过门的人再来一条会跳过，避免重复。
     */
    fun applyKnockEvents(
        data: WechatData,
        events: List<WechatNearbyKnock.KnockEvent>,
        segmentKey: String,
        nowMillis: Long,
    ): WechatData {
        // 人不在档（解析出的名字对不回来、或已被换一批刷掉）或文本为空的整条丢弃，不开空会话。
        val known = data.nearbyPeople.mapTo(HashSet()) { it.id }
        val events = events.filter { it.personId in known && it.text.isNotBlank() }
        if (events.isEmpty()) return data
        var chats = NearbyChatStore.views(data)
        // 同一批里同一人多条敲门只落第一条（AI 偶尔重复输出同一行）。
        val knocked = LinkedHashSet<String>()
        for (event in events) {
            if (event.personId in knocked) continue
            val existing = chats.firstOrNull { it.personId == event.personId }
            // 本段已经敲过门的人不再重复敲（提示词里不会列他，模型偶尔仍会写）。
            if (existing?.lastActiveSegment == segmentKey) continue
            val person = data.nearbyPeople.first { it.id == event.personId }
            // 已转正的人不再吃敲门（候选名单本来不含他们，AI 按名字写时宽松匹配仍可能对到）：
            // 落进打招呼临时会话只会造成「头像跳、发消息进去是空的」——整条丢弃，不补。
            if (person.promotedContactId != null) continue
            // 2026-12-27：AI 仍可能挑白档中介在凌晨敲门（批量生成内嵌敲门不走候选资格），
            // 落档前再挡一道——不落这条，少掉的由 ensureMinimumKnocks 另补。
            if (whiteSolicitorAtDawn(person, segmentKey)) continue
            val message = greetingMessage(
                event.personId, senderIsMe = false, text = event.text, nowMillis = nowMillis,
            ).copy(senderName = person.name, fromAi = true)
            // V2 §8.1：reason 落 knockReason（空 reason 不覆盖旧值），加好友后个人卡可见、进后续提示词。
            // 兜底标记跟 reason 走：这次写了新 reason 就按这次是不是兜底，没写沿用旧值。
            val reason = event.reason.trim().ifBlank { existing?.knockReason.orEmpty() }
            val fallback = if (event.reason.trim().isBlank() && existing != null) existing.knockFallback else event.fallback
            chats = if (existing == null) {
                chats + WxGreetingChat(
                    personId = event.personId,
                    messages = listOf(message),
                    lastActiveSegment = segmentKey,
                    knockReason = reason,
                    knockFallback = fallback,
                    knockSeen = false,
                    // 新会话从 0 起算：这条敲门就是 1 条未读。
                    readMessageCount = 0,
                )
            } else {
                chats.map {
                    if (it.personId != event.personId) it
                    else it.copy(
                        messages = it.messages + message,
                        lastActiveSegment = segmentKey,
                        knockReason = reason,
                        knockFallback = fallback,
                        knockSeen = false,
                        // 旧档 -1 视作全部已读：先把追加前的消息定格成已读，新敲门才计 1 条未读。
                        readMessageCount = if (it.readMessageCount < 0) it.messages.size else it.readMessageCount,
                    )
                }
            }
            knocked += event.personId
        }
        if (knocked.isEmpty()) return data
        val withChats = NearbyChatStore.replace(data, chats)
        return withChats.copy(
            nearbyPeople = withChats.nearbyPeople.map {
                if (it.id !in knocked) it else it.copy(greetedMe = true, interacted = true)
            },
        )
    }

    /** 还没在地图 / 附近页读过的敲门条数（顶栏「N 人给你打过招呼」用；打开会话即算已读）。 */
    fun unreadKnockCount(data: WechatData): Int {
        // 已转正的人不吃敲门通道（见 applyKnockEvents）：历史误落的敲门不再顶红点；
        // 已经回过的人不算「打招呼」——对方再发来的是新回复，走自己的角标（2026-12-28）。
        val known = data.nearbyPeople
            .filter { it.promotedContactId == null && !hasRepliedGreeting(data, it) }
            .mapTo(HashSet()) { it.id }
        return NearbyChatStore.views(data).count { it.personId in known && !it.knockSeen }
    }

    /**
     * user 是否回过这个人的招呼（2026-12-28 统一口径）：临时会话里有我发的消息，或
     * （转正后）正式单聊里有我发的消息。顶部横幅计数 / 卡片「聊过 / 新回复」标签 /
     * 敲门提示词分组 / 本地兜底都走这一份，禁止各处另写。
     */
    fun hasRepliedGreeting(data: WechatData, person: WxNearbyPerson): Boolean {
        if (NearbyChatStore.view(data, person.id)?.messages?.any { it.senderId == WX_ME } == true) return true
        val contactId = person.promotedContactId ?: return false
        return data.chats.any { chat ->
            chat.type == WX_CHAT_SINGLE && chat.contactId == contactId &&
                chat.messages.any { it.senderId == WX_ME }
        }
    }

    /**
     * 附近的人侧还有没有没消费的提醒：新人（isNew）没看过档案 / 敲门没看 / 打招呼会话
     * 有未读的对方消息。发现页「地图」「附近的人」两行的红点用同一口径。
     */
    fun nearbyReminders(data: WechatData): Boolean {
        if (data.nearbyPeople.any { it.isNew }) return true
        val known = data.nearbyPeople.mapTo(HashSet()) { it.id }
        return NearbyChatStore.views(data).any {
            it.personId in known && (!it.knockSeen || unreadGreetingCount(data, it.personId) > 0)
        }
    }

    /**
     * 打招呼会话里还没看过的对方消息条数（「回复」按钮的数字角标）：
     * [WxGreetingChat.readMessageCount] 之后、对方发的消息；自己发的不算。
     */
    fun unreadGreetingCount(data: WechatData, personId: String): Int {
        // 已转正的人不吃打招呼通道的未读：敲门/招呼历史上能按名字误落到转正者的临时会话里，
        // 而转正者点「发消息」打开的是正式私聊——未读挂在那边就成了「头像跳、点进去是空的」。
        if (data.nearbyPeople.any { it.id == personId && it.promotedContactId != null }) return 0
        val chat = NearbyChatStore.view(data, personId) ?: return 0
        val read = if (chat.readMessageCount < 0) chat.messages.size
        else chat.readMessageCount.coerceIn(0, chat.messages.size)
        return chat.messages.drop(read).count { it.senderId != WX_ME }
    }

    /** 顶栏提示点一下：全部敲门标已读（未回复的红点不受影响，按最后一条消息实时算）。 */
    fun dismissKnockBanner(data: WechatData): WechatData {
        val views = NearbyChatStore.views(data)
        if (views.none { !it.knockSeen }) return data
        return NearbyChatStore.replace(data, views.map { it.copy(knockSeen = true) })
    }

    // ----------------------------------------------------------------------
    // 提示词
    // ----------------------------------------------------------------------

    /**
     * 第 1 / 3 类结构化档案压成一段（世界书角色的档案实时读条目，不走这里）。
     * V2 §5.3：明面 + 说话习惯 + 隐藏层（真实职业 / 经济 / 来意 / 秘密等），隐藏层整段
     * 标注「仅你知道」——只进提示词，加好友前不在 UI 显示。
     * [annotateHidden] = false 时不加标注（[contactPersonaText] 用：转正写进联系人
     * persona，档案里不该有提示词口吻的话）。
     */
    fun profileText(person: WxNearbyPerson, annotateHidden: Boolean = true): String =
        profileTextOf(person.profile, person.gender, annotateHidden)

    /**
     * 心情刷新名单用的**瘦身档案**（2026-12-24）：推「这段时间心情 / 位置怎么变」只需要
     * 身份、性格、职业、感情、作息、阶层、来意、秘密、社会关系；签名 / 外貌 / 身材 /
     * 说话方式五件套 / 经济 / 爱好 / bio 对心情零贡献，砍掉省 token。说话方式不在此处——
     * 敲门候选人要写第一条消息，他们的完整档案由敲门一节单独给。
     */
    fun profileTextSlim(person: WxNearbyPerson): String {
        val p = person.profile
        val h = p.hidden
        val genderText = when (person.gender.trim()) {
            WX_GENDER_MALE, "男" -> "男"
            WX_GENDER_FEMALE, "女" -> "女"
            else -> ""
        }
        val open = listOf(
            "性别" to genderText,
            "年龄" to (if (p.age > 0) "${p.age}" else p.ageBand),
            "身份" to p.identity, "与我的关系" to p.relationToMe,
        ).filter { it.second.isNotBlank() }
        val hidden = listOf(
            "真实职业" to h.jobReal, "感情状态" to h.loveStatus, "作息" to h.schedule,
            "阶层" to h.socialClass,
            "来意" to (if (h.intentDetail.isNotBlank() || h.intent != WX_INTENT_CHAT) intentLabel(h.intent, h.intentDetail) else ""),
            "秘密" to h.secret,
            "性格" to p.personality, "关系" to p.relations,
        ).filter { it.second.isNotBlank() }
        val text = open.joinToString("；") { "${it.first}：${it.second}" }
        if (text.isEmpty() && hidden.isEmpty()) return ""
        return buildString {
            append(text)
            if (hidden.isNotEmpty()) {
                if (isNotEmpty()) append("。（以下仅你知道）")
                append(hidden.joinToString("；") { "${it.first}：${it.second}" })
            }
        }
    }

    /** [profileText] 的档案本体：联系人（[WxContact.profile]）与附近的人共用这一套渲染。 */
    fun profileTextOf(profile: WxNearbyProfile, gender: String, annotateHidden: Boolean = true): String {
        val p = profile
        val h = p.hidden
        // 性别两套口径：附近的人存「男 / 女」，联系人存 WX_GENDER_* 常量——归一后再渲染，
        // 未知 / unknown 不进档案文本（空档案判断不把性别算进去）。
        val genderText = when (gender.trim()) {
            WX_GENDER_MALE, "男" -> "男"
            WX_GENDER_FEMALE, "女" -> "女"
            else -> ""
        }
        val open = listOf(
            "性别" to genderText, "签名" to p.signature,
            "年龄" to (if (p.age > 0) "${p.age}" else p.ageBand),
            "身份" to p.identity, "与我的关系" to p.relationToMe,
            "外貌" to p.appearance, "身材" to p.figure,
        ).filter { it.second.isNotBlank() }
        val speech = listOf(
            "说话方式" to p.speechStyle, "口头禅" to p.catchphrase, "称呼习惯" to p.addressing,
            "回复节奏" to p.replyRhythm, "文字习惯" to p.textHabit,
        ).filter { it.second.isNotBlank() }
        val hidden = listOf(
            "真实职业" to h.jobReal, "经济" to h.economy, "爱好" to h.hobbies,
            "感情状态" to h.loveStatus, "作息" to h.schedule, "阶层" to h.socialClass,
            "来意" to (if (h.intentDetail.isNotBlank() || h.intent != WX_INTENT_CHAT) intentLabel(h.intent, h.intentDetail) else ""),
            "秘密" to h.secret,
            // 弱点（2026-12-27）：能被拿捏的心理 / 情感软肋，是 AI 推进关系的抓手（不向用户展示）。
            "弱点" to h.weakness,
            "性格" to p.personality, "关系" to p.relations, "背景" to p.bio,
        ).filter { it.second.isNotBlank() }
        val text = open.joinToString("；") { "${it.first}：${it.second}" }
        if (text.isEmpty() && speech.isEmpty() && hidden.isEmpty()) return ""
        return buildString {
            append(text)
            if (speech.isNotEmpty()) {
                if (isNotEmpty()) append("；")
                append(speech.joinToString("；") { "${it.first}：${it.second}" })
            }
            if (hidden.isNotEmpty()) {
                if (annotateHidden) append("。（以下仅你知道）") else if (isNotEmpty()) append("；")
                append(hidden.joinToString("；") { "${it.first}：${it.second}" })
            }
        }
    }

    /** 转正时写进联系人 persona 的完整档案（含隐藏层，V2 §5.3；不带「仅你知道」标注）。 */
    fun contactPersonaText(person: WxNearbyPerson): String = profileText(person, annotateHidden = false)

    /** 联系人对应的详细档案（derived：nearbyPeople 里 promotedContactId 指回该联系人的那条）。 */
    fun linkedNearbyPerson(data: WechatData, contact: WxContact): WxNearbyPerson? =
        data.nearbyPeople.firstOrNull { it.promotedContactId == contact.id }

    /**
     * 聊天窗顶栏「创建分支」提醒条的资格（2026-12-28 实装；2026-12-29 改口径）：
     *  - 活动群（附近人动态建的群）→ 提醒；
     *  - 转正联系人私聊（链接了附近档案且非世界书来源 source=worldbook）→ 提醒；
     *  - 陌生人临时会话（chat.nearbyPersonId 非空，contactId 指向附近人，contacts 里查不到）
     *    与普通联系人 → 不提醒。临时会话转正后 chat.nearbyPersonId 被清空
     *    （[WechatContactMerge]），自然落进上面的联系人分支恢复显示。
     */
    fun branchHintEligible(data: WechatData, chat: WxChat): Boolean = when {
        chat.type == WX_CHAT_GROUP -> data.activities.any { it.groupId == chat.id }
        else -> data.contact(chat.contactId)
            ?.let { linkedNearbyPerson(data, it) }
            ?.let { it.source != "worldbook" } == true
    }

    /** 某联系人此刻的心情（读侧，2026-12-27）：链接的附近档案优先，其次联系人自带的 mood。 */
    fun contactMoodFor(data: WechatData, contact: WxContact): WxMoodState? =
        linkedNearbyPerson(data, contact)?.mood ?: contact.mood

    /**
     * 联系人生效的结构化档案（统一档案 2026-12-24）：优先链接的附近档案（转正者，编辑入口
     * 在那边），其次联系人自带的 [WxContact.profile]（AI 直接生成的）。都没有 = 空档案。
     */
    fun contactProfile(data: WechatData, contact: WxContact): WxNearbyProfile =
        linkedNearbyPerson(data, contact)?.profile?.takeIf { it.hasContent() } ?: contact.profile

    /** 联系人的「与我的关系」：档案 relationToMe 优先，空档回落联系人自身的 relation。 */
    fun contactRelationText(data: WechatData, contact: WxContact): String =
        contactProfile(data, contact).relationToMe.ifBlank { contact.relation }

    /**
     * 联系人注入行（2026-12-24 压缩协议，三规则）。返回**不含名字**的行尾（带前导「，」）：
     *  - 随机生成 / 转正的联系人（自带档案）：压缩叙述流——排除作息 / 经济 / 爱好 / 签名，
     *    其余全注；key 只留三处语义必需的（与 user 的关系 / 秘密 / 来意），其余裸值裸排；
     *  - 世界书联系人（worldBookRef 非空）：详细设定由世界书条目自己的注入管线带，这里只注
     *    「身份 + 与 user 的关系」骨架，不与条目重复；
     *  - 无档案（手动 / 旧档）：返回 null，调用方回落旧的 关系 + persona 文本。
     * [slim] = true（地图 / 附近模块的联系人段专用）：只留位置推演需要的字段——性别 / 年龄 /
     * 身份 / 实际职业 / 作息 / 来意 / 与 user 的关系；外貌、身材、说话方式、性格、秘密、bio
     * 是正文塑造用的，对「此刻在哪」零贡献。正文 {{wxContacts}} 等其他注入点保持全量。
     * 不做宏展开（{{user}} 等由调用方的 expandNames / background.expand 处理）。
     */
    fun contactPromptLine(data: WechatData, contact: WxContact, slim: Boolean = false): String? {
        val profile = contactProfile(data, contact)
        if (!profile.hasContent()) return null
        val user = data.userInfo.nickname.ifBlank { "User" }
        // 世界书联系人：骨架行。
        if (contact.worldBookRef != null) {
            val identity = profile.identity.takeIf { it.isNotBlank() } ?: ""
            return buildString {
                append("，").append(identity)
                append("。与 ").append(user).append(" 的关系：")
                append(profile.relationToMe.ifBlank { contact.relation })
            }
        }
        // 随机生成 / 转正：压缩叙述流。
        val genderText = when (contact.gender.trim()) {
            WX_GENDER_MALE, "男" -> "男"
            WX_GENDER_FEMALE, "女" -> "女"
            else -> ""
        }
        val ageText = if (profile.age > 0) "${profile.age}岁" else profile.ageBand
        val head = listOf(genderText, ageText, profile.identity).filter { it.isNotBlank() }
        val h = profile.hidden
        val speech = listOf(
            profile.speechStyle.takeIf { it.isNotBlank() }?.let { "说话$it" },
            profile.catchphrase.takeIf { it.isNotBlank() }?.let { "口头禅「$it」" },
            profile.addressing.takeIf { it.isNotBlank() },
            profile.replyRhythm.takeIf { it.isNotBlank() },
            profile.textHabit.takeIf { it.isNotBlank() },
        ).filterNotNull()
        val inner = listOf(
            profile.personality, profile.relations, h.loveStatus, h.socialClass,
        ).filter { it.isNotBlank() }
        return buildString {
            append("，").append(head.joinToString("，"))
            if (h.jobReal.isNotBlank()) append("，实际上是").append(h.jobReal)
            if (slim) {
                // 瘦身行（地图 / 附近模块）：补作息（位置推演的关键——夜猫子深夜不在家），
                // 其余（外貌 / 说话 / 性格内心 / 秘密 / bio）全砍。
                if (h.schedule.isNotBlank()) append("，作息：").append(h.schedule)
            } else {
                val looks = listOf(profile.appearance, profile.figure).filter { it.isNotBlank() }
                if (looks.isNotEmpty()) append("，").append(looks.joinToString("、"))
                if (speech.isNotEmpty()) append("；").append(speech.joinToString("、"))
                if (inner.isNotEmpty()) append("；").append(inner.joinToString("，"))
                if (h.secret.isNotBlank()) append("；秘密：").append(h.secret)
                if (h.weakness.isNotBlank()) append("；弱点：").append(h.weakness)
            }
            if (h.intent != WX_INTENT_CHAT || h.intentDetail.isNotBlank()) {
                append("；来意：").append(intentLabel(h.intent, h.intentDetail))
            }
            append("。与 ").append(user).append(" 的关系：")
            append(profile.relationToMe.ifBlank { contact.relation })
            if (!slim && profile.bio.isNotBlank()) append("——").append(profile.bio)
        }
    }

    /**
 * 关系阶段（2026-12-27）：话题卡里的「攻略」要按当前关系阶段给推进话术。只注入数值，
 * 让模型自己判断该试探 / 邀约 / 示弱哪一步；没有分析记录返回空串。
 */
internal fun relationshipStageSuffix(rel: WxRelationship?): String {
    if (rel == null) return ""
    val head = rel.stage.takeIf { it.isNotBlank() }?.let { "；关系阶段：$it" } ?: "；关系阶段"
    val nums = "（信任${rel.trust}/好感${rel.affection}/亲密${rel.intimacy}/投入${rel.devotion}）"
    val summary = rel.summary.trim().take(60).takeIf { it.isNotBlank() }?.let { "——$it" } ?: ""
    return head + nums + summary
}

/** 联系人的完整人设文本：档案渲染（含隐藏层、不标「仅你知道」）优先，空档回落联系人的 persona。 */
    fun contactPersonaText(data: WechatData, contact: WxContact): String {
        val person = linkedNearbyPerson(data, contact)
        if (person != null) return contactPersonaText(person)
        val base = profileTextOf(contact.profile, contact.gender, annotateHidden = false)
            .ifBlank { contact.persona }
        return base
    }

    /** 读上下文用的联系人副本：把 relation / persona 换成档案渲染（无档案原样返回）。 */
    fun resolvedContact(data: WechatData, contact: WxContact): WxContact {
        val profile = contactProfile(data, contact)
        if (!profile.hasContent()) return contact
        return contact.copy(
            relation = profile.relationToMe.ifBlank { contact.relation },
            persona = contactPersonaText(data, contact),
        )
    }

    /** [WxNearbyHidden.intent] 的可读写法：带具体说明时拼成「来意（说明）」。 */
    private fun intentLabel(intent: String, detail: String): String {
        val base = when (intent) {
            WX_INTENT_CHAT -> "无聊想找人聊"
            WX_INTENT_DATING -> "想认识人、找对象"
            WX_INTENT_SALES -> "推销、揽客"
            WX_INTENT_RECRUIT -> "招人、拉会员"
            WX_INTENT_SEEK_HELP -> "求助"
            WX_INTENT_NETWORK -> "拓展人脉"
            WX_INTENT_CURIOSITY -> "随便看看"
            else -> intent
        }
        return if (detail.isBlank()) base else "$base（$detail）"
    }

    /**
     * 打招呼临时会话的历史行文本：与正式聊天同一份 [WechatPromptKit.formatHistory]（短时间戳
     * `[HH:mm]`、红包 / 转账领取状态、媒体提示词占位、[内心]），对端名由调用方给出（陌生人
     * 不在联系人名册里）。会话不存在（还没聊过）返回空串。
     */
    fun nearbyHistoryText(
        data: WechatData,
        chat: WxChat?,
        peerName: String,
        limit: Int,
        mediaTier: String?,
        mediaFullCount: Int,
    ): String = if (chat == null) {
        ""
    } else {
        WechatPromptKit.formatHistory(
            data, chat, limit, mediaTier, shortTime = true, peerName = peerName, mediaFullCount = mediaFullCount,
        )
    }

    /**
     * 打招呼临时会话的系统提示词（§5）：底 = 微信私聊槽位文本（复用微信档位），叠加
     * [greetingFrameText] 出的「陌生人 / 半临时会话」框架（可冷淡警惕、不透露隐私、不秒回、
     * 可结束，含 V2 §10.8 的隐藏层 / 说话习惯 / 我做过的事），再拼打招呼历史与行协议。
     * 回复行协议与私聊一致，只输出该窗口的行。
     */
    fun buildGreetingPrompt(
        settingsSingleText: String,
        /** 「陌生人提示词」槽位文本（[WechatPromptSlot.NEARBY]，清空已由 promptText 回内置）。 */
        settingsNearbyText: String,
        person: WxNearbyPerson,
        profileText: String,
        placeName: String,
        data: WechatData,
        nowMillis: Long,
        /** 历史行文本（[nearbyHistoryText] 出；空 = 还没聊过，不带记录块）。 */
        historyText: String = "",
        /** 最近一次 TA 主动敲门的原因（V2 §8.3；进提示词让对方前后说法一致）。 */
        knockReason: String = "",
        /** SINGLE 槽的内容档位：决定「输出要求」里允许的消息类型（文本 / 图片 / 视频同源）。 */
        mediaTier: String? = null,
        /** 聊天话题卡开关：开着时提示词尾部追加 3 条下一句的输出规则。 */
        topicCards: Boolean = false,
        /** 位置声明段（[WechatLocationPrompt.singleChatTailSection]，临时会话变体）：空 = 不教。 */
        locationSection: String = "",
    ): String {
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val vars = greetingMacros(data, nowMillis, myName) + ("chatName" to person.name)
        val parts = mutableListOf<String>()
        parts += WechatPromptKit.WECHAT_WORLD_LINE
        parts += WechatPromptKit.expandMacros(settingsSingleText, vars)
        parts += greetingFrameText(
            settingsNearbyText, person, profileText, placeName, data, nowMillis, knockReason, mediaTier,
        )
        // 用户和这个陌生人真实互动过的动态 / 朋友圈（2026-12-26 拍板：没互动的不注入）。
        WechatInteractionOps.interactedText(data, listOf(person.id), header = "用户和这个陌生人互动过")
            .takeIf { it.isNotBlank() }
            ?.let { parts += it }
        if (historyText.isNotBlank()) {
            parts += "【打招呼记录】（按时间先后，每行一条，格式：[HH:mm] [消息类型]昵称: 内容）\n$historyText"
        }
        if (topicCards) {
            parts += WechatPromptKit.expandMacros(WechatPromptKit.TOPIC_CARDS_RULE, vars)
        }
        if (locationSection.isNotBlank()) {
            parts += locationSection
        }
        // 即时心情回报（2026-12-27）：临时会话的【此刻心情】已在 greetingFrameText 里，这里只教回报格式。
        parts += WechatPromptKit.MOOD_REPORT_RULE
        return parts.joinToString("\n\n")
    }

    /**
     * 临时会话的位置声明段（2026-12-25）：与私聊同一段文字，对象是陌生人；对方上一轮已知的位置
     * 取档案的 [WxNearbyPerson.placeName]。没地图 / 没词典 → 空。
     */
    fun greetingLocationSection(person: WxNearbyPerson, data: WechatData): String =
        WechatLocationPrompt.singleChatTailSection(
            person.name, data.map,
            peerPlace = person.placeName,
            myPlace = data.map?.myPlace.orEmpty(),
        ).orEmpty()

    /**
     * 打招呼临时会话的框架：场景行 + 「陌生人提示词」槽位全文（身份 / 态度 / 行协议都在
     * 槽位里，按内容版本分三档）+ 数据块。行协议不再 app 拼——与私聊 / 通话槽位同待遇；
     * app 只保留三样动态内容：通话场景的场景行与护栏句、数据块（含隐藏层人称修正）、
     * [加好友] 已处理后的抑制行。预设模式（V2 §2.2）把整段垫在尾注里，普通模式与 SINGLE
     * 槽文本拼成 system；[callScene] = 视频通话场景（槽位里的文字聊天标记由护栏句压住）。
     */
    fun greetingFrameText(
        settingsNearbyText: String,
        person: WxNearbyPerson,
        profileText: String,
        placeName: String,
        data: WechatData,
        nowMillis: Long,
        knockReason: String = "",
        mediaTier: String? = null,
        callScene: Boolean = false,
    ): String = buildString {
        val myName = data.userInfo.nickname.ifBlank { "User" }
        if (callScene) {
            append("【本次会话】现在是微信「附近的人」里与陌生人 ")
            append(person.name)
            append(" 的视频通话（还不是用户的好友）：你扮演 ")
            append(person.name)
            append(" 本人。")
            append("下面陌生人规则里的 [结束]、[加好友] 是文字聊天的标记，通话中不要输出；")
            append("要结束通话时按通话规则单独输出一行 [挂断]。\n")
        }
        append(WechatPromptKit.expandMacros(
            settingsNearbyText.ifBlank {
                WechatPromptSlot.NEARBY.defaultText(normalizeTier(mediaTier))
            },
            mapOf("user" to myName, "chatName" to person.name),
        ))
        append("\n【对方（用户）】")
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
        // V2 §10.8：隐藏层 + 敲门原因 + 规则行（结构化档案才有；世界书角色的档案实时读条目）。
        // 人称统一对 AI：你 = 陌生人本人，「对方（用户）」才是用户。
        if (person.worldBookRef == null) {
            val h = person.profile.hidden
            val hidden = listOf(
                "真实职业" to h.jobReal, "经济" to h.economy,
                "来意" to (if (h.intentDetail.isNotBlank() || h.intent != WX_INTENT_CHAT) intentLabel(h.intent, h.intentDetail) else ""),
                "秘密" to h.secret, "作息" to h.schedule,
            ).filter { it.second.isNotBlank() }
            if (hidden.isNotEmpty() || knockReason.isNotBlank()) {
                append("\n【你的隐藏档案 · 仅你自己知道】")
                append(hidden.joinToString("｜") { "${it.first}：${it.second}" })
                if (knockReason.isNotBlank()) append("\n（你主动来找对方的原因：").append(knockReason.trim()).append("）")
                append("\n规则：你按真实动机行事，但不会主动说破；话题碰到时可以承认、回避或撒谎，取决于性格。")
                append("带着招揽来意时会把对话往你的目的引（来店里、换个联系方式、去某个地方），被拒绝时的反应贴性格。")
            }
            val p = person.profile
            val speech = listOf(
                "口头禅" to p.catchphrase, "称呼习惯" to p.addressing, "回复节奏" to p.replyRhythm, "文字习惯" to p.textHabit,
            ).filter { it.second.isNotBlank() }
            if (speech.isNotEmpty()) {
                append("\n【你的说话习惯】").append(speech.joinToString(" / ") { "${it.first}：${it.second}" }).append("——全程保持。")
            }
            // 「给 TA 朋友圈第 N 条点过赞」已被 [WechatInteractionOps] 的互动段取代（带正文与点赞事实），
            // 这里不再重复输出编号。
        }
        if (person.impressions.isNotEmpty()) {
            append("\n【你对用户的印象】").append(person.impressions.joinToString("、"))
        }
        // [加好友] 教学句在槽位里常驻；还没提过且没被处理过才真的允许，提过（pending 或
        // 已处理）就压一句抑制（材料 fix 2026-12-27 决策 7：pending 期间也不许再提）。
        val view = NearbyChatStore.view(data, person.id)
        val canAskFriend = person.promotedContactId == null &&
            view?.friendRequestSettled != true &&
            view?.pendingFriendRequest != true
        if (!canAskFriend) {
            append("\n输出要求里的 [加好友] 你已经提过申请")
            append(
                when {
                    view?.friendRequestSettled == true -> "且有了结果"
                    view?.pendingFriendRequest == true -> "、对方还没处理"
                    // 转正联系人（申请已通过或用户手动加的）：已是好友。
                    else -> "且对方已是你的好友"
                },
            )
            append("，不要再提。")
        }
    }

    /** 打招呼一轮的用户侧输入（新消息 + 提醒只扮演对方）。 */
    fun greetingUserTurn(text: String, myName: String, personName: String): String =
        "$myName 发来消息：${text.trim()}\n" +
            "请以 $personName 的身份回复。只输出下面这些，不要裸写对话：\n" +
            "第一行写时间标签 <CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>（换成当前时间）；\n" +
            "然后写一个 <wechat date=\"yyyy-MM-dd\" chatType=\"私聊\" chatName=\"$personName\"> 块，" +
            "块内每行「[HH:mm] [消息类型]发送人: 消息内容」，发送人一律写「$personName」；\n" +
            "最后一条消息写完后另起一行写 </wechat>，不能省略。"

    /** 好友申请裁决的系统提示词（§5）：由 AI 按人设、世界观状态、聊天表现、当前心情、历史印象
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
        /** 历史行文本（[nearbyHistoryText] 出，裁决前的聊天记录；空 = 还没聊过）。 */
        historyText: String = "",
        /** 全局破限槽位文本（普通路径同款；空 = 未设置。进 task 段开头，保持与槽文本的先后）。 */
        jailbreakText: String = "",
        /** 「好友申请提示词」槽位文本（[WechatPromptSlot.FRIEND_REQUEST]；空 = 用内置默认）。 */
        settingsFriendRequestText: String = "",
        /**
         * 申请方（用户）的身份材料（2026-12-25 补上；模块从 ctx.toText([ME]) 取）：TA 判断
         * 要不要通过申请，得知道申请人是谁——此前身份只随预设路径的 persona 走，双注修复后
         * 两条路径都只剩一个昵称。
         */
        myIdentity: String = "",
    ): WxModulePrompt {
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val vars = greetingMacros(data, nowMillis, myName) + ("chatName" to person.name)
        // head：三段式定稿模板（设计 §6.5），定位 = VERDICT 那一句。
        val head = wxModulePromptHead(WxModuleTaskKinds.VERDICT)
        val materialText = buildString {
            append("【你的档案】").append(profileText.ifBlank { "（世界观里的普通路人，贴合一个普通人的样子）" })
            person.mood?.let { mood ->
                append("\n【此刻心情】").append(mood.mood)
                if (mood.reason.isNotBlank()) append("（${mood.reason}）")
            }
            if (person.statusText.isNotBlank()) append("\n【你最近在干啥】").append(person.statusText)
            if (placeName.isNotBlank()) append("\n【你此刻的位置】").append(placeName)
            if (person.impressions.isNotEmpty()) {
                append("\n【你对用户的印象】").append(person.impressions.joinToString("、"))
            }
            append("\n【对方（申请人）】").append(myName)
            if (myIdentity.isNotBlank()) append("\n【申请人是谁】").append(myIdentity)
            if (person.rejectedCount > 0) {
                append("\n【申请历史】对方此前已向你申请过 ").append(person.rejectedCount)
                append(" 次好友，都被你拒绝了（拒绝理由见聊天记录）；这次按验证语和聊天表现重新判断——")
                append("还是死缠烂打就继续拒，态度确实不一样了也可以松口。")
            }
            if (verifyText.isNotBlank()) append("\n【验证语】").append(verifyText.trim())
            if (historyText.isNotBlank()) {
                append("\n\n【刚聊过的内容】（聊天表现按这个判断）\n").append(historyText)
            }
        }
        val task = listOf(
            if (jailbreakText.isNotBlank()) WechatPromptKit.expandMacros(jailbreakText, vars) else "",
            WechatPromptKit.expandMacros(
                settingsFriendRequestText.ifBlank { WechatPromptSlot.FRIEND_REQUEST.defaultText() },
                vars,
            ),
            buildString {
                append("【输出要求】第一行先给对方回一句话（格式：[HH:mm] [文本]")
                append(person.name)
                append(": 内容，可选但没有更生硬）；第二行输出恰好一行裁决结果，格式三选一：\n")
                append("[好友申请]同意：一句理由\n[好友申请]婉拒：一句理由\n[好友申请]拒绝：一句理由\n")
                append("最后可以另起一行输出 [印象]标签1、标签2（你对这次接触的印象，可选）。")
                append("不要输出其他任何解释。")
            },
        ).filter { it.isNotBlank() }.joinToString("\n\n")
        return WxModulePrompt(head = head, materials = wxModuleMaterials(materialText), task = task)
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


    /** 提示词里的宏（私聊同款：{{user}} / {{chatName}} / {{date}} / {{time}}…）。 */
    private fun greetingMacros(data: WechatData, nowMillis: Long, myName: String): Map<String, String> {
        val time = WechatTimeFormat.fmt(nowMillis, "u-MM-dd HH:mm EEEE")
        return mapOf(
            "user" to myName,
            "chatName" to "",
            "chatType" to "私聊",
            "date" to WechatTimeFormat.fmt(nowMillis, "u-MM-dd"),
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

    /** 第 1 / 3 类档案压成联系人 persona（V2 §5.3：含隐藏层；世界书角色档案挂引用，persona 留简述即可）。 */
    private fun personaSummary(person: WxNearbyPerson): String {
        val text = contactPersonaText(person)
        return text.ifBlank { "在「附近的人」认识的 ${person.name}（档案来自世界书条目）" }
    }

    /**
     * 附近档案 → 读侧联系人投影（2026-12-25 拍板 #9）：id 沿用 person.id（转正建档也是这个
     * id，附近成员日后转正，群成员引用不用改）。**只用于读与提示词，不落盘**——落盘走
     * [promoteToContact]（它还会迁移会话 / 朋友圈 / 作息）。活动群的附近成员经
     * [WechatData.groupMember] 用它拿到与联系人同一套档案行。
     */
    fun personAsContact(person: WxNearbyPerson): WxContact = WxContact(
        id = person.id,
        nickname = person.name,
        // 统一档案：结构化档案原样挂到联系人（档案不再只以 personaSummary 压缩文本的
        // 形态存在，信息零损失）。relation / persona 仍写快照，兼容直接读这两个字段的旁路。
        persona = personaSummary(person),
        relation = person.profile.relationToMe.ifBlank { person.profile.relations },
        profile = person.profile,
        avatarPath = person.avatarPath.orEmpty(),
        avatarOriginalPath = person.avatarOriginalPath,
        avatarPrompt = person.avatarPrompt,
        shade = person.shade,
        source = "ai",
        placeName = person.placeName.takeIf { it.isNotBlank() },
        placeRegion = person.region,
        worldBookRef = person.worldBookRef,
        nearbySource = "nearby-" + person.source,
    )

    /**
     * 把一个附近的人转正成正式联系人（§5 加好友同意）：建档（**id 直接沿用 person.id**，
     * 不再走「名字即 id」规则；source 仍是 "ai"、nearbySource 记来源），同一条会话原地
     * 变成正式私聊（清 `nearbyPersonId` / `nearbyMeta`，消息不搬、senderId 不改写），
     * person 保留并记 [WxNearbyPerson.promotedContactId]（= 自己的 id）。已在档
     * （重跑、或已转正）原样返回。
     * V2 §7.1：TA 的陌生人朋友圈迁入 [WechatData.moments]（contactId 改成新联系人、按主流
     * 规则重新编号），此后正常出现在信息流与注入里。
     */
    fun promoteToContact(data: WechatData, personId: String, nowMillis: Long = 0L): WechatData {
        val person = data.nearbyPeople.firstOrNull { it.id == personId } ?: return data
        if (person.promotedContactId != null) return data
        // V5 §4.2：同名联系人合并——归一化名字撞上既有联系人时不新建，档案直接挂过去
        // （保留原联系人 id / 备注 / 聊天记录，头像按 V5 §4.4 覆盖）。
        val sameName = WechatContactMerge.findSameNameContact(data, person.name)
        if (sameName != null) {
            return WechatContactMerge.linkPersonToContact(data, personId, sameName.id, nowMillis)
        }
        val contactId = person.id
        val contact = personAsContact(person)
        // 同一条会话原地转正：只清临时标记，消息 / 会话 id 都不动。
        val nearbyChat = NearbyChatStore.chat(data, personId)
        // 陌生人朋友圈迁入主流：重新编号（从 nextNo 起，转正时序号只增不减），id 换新的。
        var no = WechatMomentsOps.nextNo(data)
        val migratedMoments = person.moments.map { post ->
            post.copy(id = "wxp-promoted-" + java.util.UUID.randomUUID().toString().take(8), no = no++, contactId = contactId)
        }
        return WechatContactMerge.withNearbyRoutineDefaults(
            data.copy(
                contacts = data.contacts + contact,
                chats = if (nearbyChat == null) data.chats else data.chats.map {
                    if (it.id != nearbyChat.id) it
                    else it.copy(contactId = contactId, nearbyPersonId = "", nearbyMeta = null)
                },
                moments = data.moments + migratedMoments,
                nearbyPeople = data.nearbyPeople.map {
                    if (it.id != personId) it
                    else it.copy(interacted = true, persisted = true, promotedContactId = contactId, moments = emptyList())
                },
            ),
        )
    }

    /**
     * 一轮打招呼的落库：追加对方消息、并入印象、记结束、刷新 `nearbyMeta.lastActiveSegment`
     * 与 person 的互动位（greetedByMe / interacted）。[personId] 不在档时原样返回。
     */
    fun applyGreetingTurn(
        data: WechatData,
        personId: String,
        turn: GreetingTurn,
        segmentKey: String,
    ): WechatData {
        val chat = NearbyChatStore.view(data, personId) ?: WxGreetingChat(personId = personId)
        val impressions = (data.nearbyPeople.firstOrNull { it.id == personId }?.impressions.orEmpty() + turn.impressions)
            .distinct()
        val ask = turn.friendRequest && !chat.friendRequestSettled
        val updated = chat.copy(
            messages = chat.messages + turn.messages,
            lastActiveSegment = segmentKey,
            ended = chat.ended || turn.ended,
            // 旧档 -1 先把旧消息定格成已读，这轮新回复才是未读（窗口开着时 UI 会立刻标读）。
            readMessageCount = if (chat.readMessageCount < 0) chat.messages.size else chat.readMessageCount,
            // 对方主动加好友：挂起等用户处理；处理过后（settled）不再提。
            pendingFriendRequest = chat.pendingFriendRequest || ask,
            friendRequestReason = if (ask) turn.friendRequestReason else chat.friendRequestReason,
        )
        val withChat = NearbyChatStore.put(data, updated)
        return withChat.copy(
            nearbyPeople = withChat.nearbyPeople.map {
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
        val existing = NearbyChatStore.view(data, personId)
        if (existing?.ended == true) return data
        val messages = existing?.messages.orEmpty() + message
        val updated = (existing ?: WxGreetingChat(personId = personId)).copy(
            messages = messages,
            lastActiveSegment = segmentKey,
            // 自己发消息时用户就在会话里：之前所有对方消息一并算已读。
            readMessageCount = messages.size,
        )
        val withChat = NearbyChatStore.put(data, updated)
        return withChat.copy(
            nearbyPeople = withChat.nearbyPeople.map {
                if (it.id != personId) it else it.copy(greetedByMe = true, interacted = true)
            },
        )
    }

    /** 一条拒绝落在打招呼会话里：对方的行、理由就是内容（空理由不落）。 */
    fun withRejectMessage(data: WechatData, personId: String, reason: String, nowMillis: Long): WechatData {
        if (reason.isBlank()) return data
        val person = data.nearbyPeople.firstOrNull { it.id == personId }
        // fromAi 必须为 true：它算对方的一轮回复，否则「生成回复」按钮（看上一轮 AI 回复之后
        // 有没有我的消息）永远清不掉，空点又会发一轮请求（2026-12-25）。
        val message = greetingMessage(personId, senderIsMe = false, text = reason, nowMillis = nowMillis)
            .copy(senderName = person?.name.orEmpty(), fromAi = true)
        val existing = NearbyChatStore.view(data, personId)
        val updated = (existing ?: WxGreetingChat(personId = personId)).copy(
            messages = existing?.messages.orEmpty() + message,
            // 旧档 -1：先把旧消息定格已读，这条拒绝才算未读。
            readMessageCount = if (existing == null || existing.readMessageCount < 0) {
                existing?.messages?.size ?: 0
            } else {
                existing.readMessageCount
            },
        )
        return NearbyChatStore.put(data, updated)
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
