package app.tellev.core.wechat

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray

/**
 * 主动敲门（V2 docs/WECHAT_NEARBY_V2_DESIGN.md §8 / §10.6）：候选资格与打分在
 * [WechatGreetingOps.knockCandidates] / [knockScore]，这里出懒刷新请求里的敲门一节
 * （§10.6 新稿，多人与单人一种写法），并解析心情刷新 JSON 里的 `knocks` 字段。
 * `reason` 落 [WxGreetingChat.knockReason]，`text` 照旧作为对方第一条消息。
 */
internal object WechatNearbyKnock {

    /** 一个敲门事件：某人主动给用户发了临时会话打招呼。 */
    data class KnockEvent(
        val personId: String,
        val text: String,
        val name: String = "",
        /** 她为什么主动找用户（真实动机；V2 §8.1 落 [WxGreetingChat.knockReason]）。 */
        val reason: String = "",
        /** true = 这条不是 AI 写的，是 [fallbackOpening] 的本地兜底（UI 标注「本地兜底」）。 */
        val fallback: Boolean = false,
    )

    /** 批量生成里新人敲门的上限（V3 §2.2①：最多 2 人，无打分门槛）。 */
    const val MAX_BATCH_KNOCKS = 2

    /**
     * 「每段至少 N 人敲门」的本地兜底开场白（AI 没写够时用）：按来意给一句符合人设的话，
     * 有口头禅就带在前面。不是 AI 文案，只在凑数时用；true 动机见 [fallbackReason]。
     */
    fun fallbackOpening(person: WxNearbyPerson): String {
        val intent = person.profile.hidden.intent
        val base = when {
            intent == WX_INTENT_SALES -> "在吗？看你也在附近，我们店最近有活动，要不要了解一下？"
            intent == WX_INTENT_RECRUIT -> "在吗？这边有个不错的机会，想跟你聊两句。"
            intent == WX_INTENT_SEEK_HELP -> "不好意思打扰一下，能请你帮个忙吗？"
            intent == WX_INTENT_DATING -> "刚刷到你也在附近，方便认识一下吗？"
            intent == WX_INTENT_NETWORK -> "看你也在附近，交个朋友？"
            intent == WX_INTENT_CURIOSITY -> "刷到你在附近，过来打个招呼。"
            else -> "嗨，你也在这附近呀？"
        }
        val hook = person.profile.catchphrase.trim().take(12)
        return if (hook.isBlank()) base else "$hook，$base"
    }

    /** 本地兜底开场的真实动机（落在 [WxGreetingChat.knockReason]）。 */
    fun fallbackReason(person: WxNearbyPerson): String = when {
        person.profile.hidden.intent == WX_INTENT_SALES -> "想拉个客人，顺便探探你的消费能力"
        person.profile.hidden.intent == WX_INTENT_RECRUIT -> "想招人、拉会员"
        person.profile.hidden.intent == WX_INTENT_SEEK_HELP -> "有事想找人帮忙"
        person.profile.hidden.intent == WX_INTENT_DATING -> "想认识你，看看有没有机会"
        person.profile.hidden.intent == WX_INTENT_NETWORK -> "想拓展人脉"
        else -> "看到你在附近，想搭句话"
    }

    /**
     * 把批量生成 `knocks` 里只带名字的事件对回本批新人（V3 §2.2①：按 name 匹配、上限 2），
     * 得到可直接交给 [WechatGreetingOps.applyKnockEvents] 的 personId 事件。
     */
    fun bindBatchKnocks(events: List<KnockEvent>, people: List<WxNearbyPerson>): List<KnockEvent> =
        events.mapNotNull { event ->
            val name = event.name.trim()
            if (name.isEmpty() || event.text.isBlank()) return@mapNotNull null
            val person = people.firstOrNull { it.name == name }
                ?: people.firstOrNull { it.name.contains(name) || name.contains(it.name) }
                ?: return@mapNotNull null
            KnockEvent(personId = person.id, text = event.text, name = person.name, reason = event.reason)
        }.distinctBy { it.personId }.take(MAX_BATCH_KNOCKS)

    /**
     * 懒刷新请求里「主动敲门」的一节（V2 §10.6 新稿；多人与单人合并成一种写法）：
     * 资格与人数（还差 [minPerSegment] 人）都在 [WechatGreetingOps.knockCandidates]。
     * 这是**最低人数**要求：名单里每人必须写一条，程序侧没写够还会本地补足。
     * 没有合格的人返回空串（这节整段不进请求）。
     */
    fun promptSection(
        data: WechatData,
        segmentKey: String,
        nowMillis: Long,
        minPerSegment: Int = WechatGreetingOps.MIN_KNOCKS_PER_SEGMENT,
        /** 性别设置（[WechatSettings.nearbyGenderMode]）：仅女性模式下的男性不进候选。 */
        genderMode: String = WX_NEARBY_GENDER_ANY,
        /** 我此刻的地点名（同地点 +1 分）。 */
        myPlaceName: String = "",
        /** 不进候选的人（并发刷新时本轮要换掉的未保留名单，与心情刷新名单同一份排除）。 */
        excludePersonIds: Set<String> = emptySet(),
    ): String {
        val people = WechatGreetingOps.knockCandidates(
            data, segmentKey, minPerSegment, genderMode, myPlaceName, excludePersonIds,
        )
        if (people.isEmpty()) return ""
        val myName = data.userInfo.nickname.ifBlank { "User" }
        // 2026-12-28 分组：没回过的人 = 第一次搭话（现状写法）；回过的人 = 接着对话发新消息
        // （否则「她发出的第一条消息」会对老会话写出「在的，这个点还没睡」这种接话怪文）。
        val fresh = people.filter { !WechatGreetingOps.hasRepliedGreeting(data, it) }
        val replied = people.filter { WechatGreetingOps.hasRepliedGreeting(data, it) }
        return buildString {
            append("【主动敲门】本时段下列人**都要**主动给用户（")
            append(myName)
            append("）发消息（至少 ${people.size} 人，名单里每人写一条，不要漏）。\n")
            append("动机是否成立，看人：\n")
            append("* 带招揽来意（sales / recruit）的人：本来就在找人搭话，几乎随时会敲。开场是她的业务话术，\n")
            append("  但要有个人味，不要像群发广告。\n")
            append("* 普通人（chat / dating / curiosity / seekHelp / network）：需要一个此刻成立的理由——\n")
            append("  心情、正在做的事、地点、用户的身份或最近的动作（见【我最近的动作】）。\n")
            append("* 公众人物：几乎不会主动找陌生人，除非有很强的理由（比如用户先点了她的赞）。\n\n")
            val actions = myRecentActions(data)
            if (actions.isNotEmpty()) {
                append("【我最近的动作】\n")
                actions.forEach { append("- ").append(it).append('\n') }
                append('\n')
            }
            if (fresh.isNotEmpty()) {
                append("【主动打招呼】（还没回过你消息的人，按第一次搭话写）\n")
                fresh.forEachIndexed { index, person ->
                    appendPersonBlock(index + 1, person, data)
                }
                append("【打招呼的写法】text = 她发出的第一条消息，用她的说话习惯（口头禅、称呼、句长、标点）。\n\n")
            }
            if (replied.isNotEmpty()) {
                append("【主动发新消息】（已经回过你消息的人，接着之前的对话往下说）\n")
                replied.forEachIndexed { index, person ->
                    appendPersonBlock(index + 1, person, data)
                    val history = recentGreetingHistory(data, person, myName)
                    if (history.isNotBlank()) {
                        append("\n【你们的聊天记录】（最近几条，按时间先后）\n").append(history).append('\n')
                    }
                }
                append("【新消息的写法】接着这段对话往下说，不要重新自我介绍、不要从头寒暄；\n")
                append("reason = 她现在为什么主动来找你。\n\n")
            }
            append("【输出】每人在 knocks 里给一个对象：\n")
            append("reason = 她为什么主动找用户（一句话，贴来意、性格、心情、触发点。这是真实动机，可以和她说出口的话不一样）\n")
            append("text = 她这次发来的消息（按上面两节各自的写法）。\n")
            append("不要把真实动机直接说破，除非她的来意本身就是明着招揽。\n")
            append("只写名单里的人，一人一个，不要多写。")
        }
    }

    /** 敲门一节里一个人的材料块（档案 / 心情 / 近况 / 位置 / 触发点）。 */
    private fun StringBuilder.appendPersonBlock(index: Int, person: WxNearbyPerson, data: WechatData) {
        append("【第 ").append(index).append(" 人】").append(person.name).append('\n')
        append("【档案】").append(
            WechatGreetingOps.profileText(person).ifBlank { "（世界观里的普通路人，按名字贴合普通人）" },
        )
        person.mood?.let { mood ->
            append("\n【心情】").append(mood.mood)
            if (mood.reason.isNotBlank()) append("（${mood.reason}）")
        }
        if (person.statusText.isNotBlank()) append("\n【最近在干啥】").append(person.statusText)
        if (person.placeName.isNotBlank()) append("\n【位置】").append(person.placeName)
        val trigger = knockTrigger(person, data)
        if (trigger.isNotBlank()) append("\n【触发点】").append(trigger)
        append('\n')
    }

    /**
     * 回过的人最近几条临时会话记录（B 组「主动发新消息」用）：`昵称: 内容` 单行格式，
     * 媒体行按 [图片]/[视频]/[语音] 占位，每条截 100 字。心情刷新请求的材料段不收陌生人
     * 临时会话（`moduleChatsText` 只收 mainChats），所以这节必须由敲门节自己拼。
     */
    fun recentGreetingHistory(data: WechatData, person: WxNearbyPerson, myName: String, limit: Int = 6): String {
        val chat = NearbyChatStore.view(data, person.id) ?: return ""
        return chat.messages.takeLast(limit).joinToString("\n") { message ->
            val who = if (message.senderId == WX_ME) myName else person.name
            val text = when (message.type) {
                WX_MSG_IMAGE -> "[图片]"
                WX_MSG_VIDEO -> "[视频]"
                WX_MSG_VOICE -> "[语音]"
                else -> message.text.take(100)
            }
            "$who: $text"
        }
    }

    /**
     * 我最近的动作（V2 §10.6 / §10.7，敲门与心情刷新共用）：最近点赞过谁的朋友圈、
     * 我自己发过的朋友圈（从主流取最近几条自己的帖子）。
     */
    fun myRecentActions(data: WechatData, limit: Int = 4): List<String> {
        val actions = mutableListOf<String>()
        for (post in data.moments.sortedByDescending { it.createdAtMillis }) {
            if (WX_ME in post.likes && post.contactId != WX_ME) {
                val author = data.momentAuthorName(post.contactId)
                actions += "给 $author 朋友圈的帖子点了赞"
            }
            if (post.contactId == WX_ME && post.text.isNotBlank()) {
                val hours = ((data.nowMillis - post.createdAtMillis).coerceAtLeast(0L)) / 3_600_000L
                actions += if (hours > 0) "$hours 小时前发了一条朋友圈：${post.text.take(40)}" else "刚发了一条朋友圈：${post.text.take(40)}"
            }
            if (actions.size >= limit) break
        }
        return actions
    }

    /** 一个人的敲门触发点（提示词里给 AI 的线索）：我赞过她朋友圈 / 同城互动过 / 同一地点。 */
    private fun knockTrigger(person: WxNearbyPerson, data: WechatData): String = buildList {
        if (person.moments.any { WX_MOMENT_ME in it.likes }) add("用户给她的朋友圈点过赞")
        if (data.localFeed?.posts.orEmpty().any {
                it.authorId == person.id && (WX_ME in it.likes || it.comments.any { c -> c.authorId == WX_ME })
            }
        ) {
            add("用户在同城动态里和 TA 互动过")
        }
        // 同地点由打分体现，触发点里只在有别的线索时才不是它单独成立——这里照实给。
    }.joinToString("；")

    // ----------------------------------------------------------------------
    // JSON 协议（V2 §8.1：knocks 进心情刷新的 JSON，不再用「JSON 里夹 [敲门] 行」）
    // ----------------------------------------------------------------------

    /** 名字的宽松形态：只留字母数字（去掉空格 / 标点 / 引号 / 括号），用来对回模型写毛了的名字。 */
    private fun looseName(s: String): String = s.filter { it.isLetterOrDigit() }

    /**
     * 解析心情刷新回复里的 `knocks` 字段：按名字（精确 → 去标点后精确 → 包含）对回
     * [WxNearbyPerson.id]，匹配不到的整条丢弃；没给 [data] 只解析（调用方自行对 id）。
     * 2026-12-25 加去标点匹配：模型写成「江棠（邻居）」/ `江棠 ` 之类以前直接丢弃 → 走兜底。
     */
    fun parseKnockEvents(reply: String, data: WechatData? = null): List<KnockEvent> {
        val obj = WechatNearbyGenerator.replyJsonObject(reply) ?: return emptyList()
        val array = runCatching { obj["knocks"]?.jsonArray }.getOrNull() ?: return emptyList()
        val events = mutableListOf<KnockEvent>()
        for (element in array) {
            // 逐字段宽容读取（[WechatJson]）：字段类型漂移只丢这一条，不连累其他敲门。
            val knock = element as? JsonObject ?: continue
            val name = knock.text("name").trim()
            val text = knock.text("text").trim()
            if (name.isEmpty() || text.isEmpty()) continue
            val reason = knock.text("reason").trim()
            if (data == null) {
                events += KnockEvent(personId = "", text = text, name = name, reason = reason)
                continue
            }
            val loose = looseName(name)
            // 已转正的人不接敲门：候选名单不含他们，名字解析也不该对回去（宽松 contains
            // 匹配下转正者还会抢走同陌生人的敲门，落档后点「发消息」看到的却是正式私聊）。
            val pool = data.nearbyPeople.filter { it.promotedContactId == null }
            val person = pool.firstOrNull { it.name == name }
                ?: loose.takeIf { it.isNotEmpty() }?.let { l -> pool.firstOrNull { looseName(it.name) == l } }
                ?: pool.firstOrNull { it.name.contains(name) || name.contains(it.name) }
                ?: continue
            events += KnockEvent(personId = person.id, text = text, name = name, reason = reason)
        }
        return events
    }
}
