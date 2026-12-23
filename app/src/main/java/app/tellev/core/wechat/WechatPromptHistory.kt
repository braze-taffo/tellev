package app.tellev.core.wechat

import app.tellev.core.wechat.WechatPresetPrompt.presetModeFloors
import app.tellev.core.wechat.WechatPromptKit.chatReplyFormatReminder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object WechatPromptHistory {
    /** Message time in the prompt's stamp format, `[yyyy-MM-dd HH:mm]`; empty when undated. */
    private fun historyStamp(millis: Long, shortTime: Boolean = false): String =
        if (millis > 0L) {
            val pattern = if (shortTime) "HH:mm" else "yyyy-MM-dd HH:mm"
            "[${SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))}] "
        } else {
            ""
        }

    /**
     * The `[类型]` tag the reply format puts in front of the sender, for one stored message.
     * 通话消息补标注（§3.5 视频通话设计文档）：台词 `[视频通话]`、帧 `[视频通话·画面]`——
     * formatHistory（聊天历史 / 私聊群互注 / STORY 桥）与 presetModeFloors（预设模式历史
     * 楼层还原）都走这里，通话在所有链路里都不会伪装成普通文字。
     */
    private fun historyTypeTag(msg: WxMessage): String = when {
        msg.callId != null -> when {
            msg.type == WX_MSG_IMAGE || msg.type == WX_MSG_VIDEO -> WX_CALL_FRAME_HISTORY_TAG
            msg.act?.startsWith(WX_CALL_ACT_PROP_PREFIX) == true -> WX_CALL_PROP_HISTORY_TAG
            msg.act != null -> WX_CALL_ACT_HISTORY_TAG
            else -> WX_CALL_HISTORY_TAG
        }
        else -> when (msg.type) {
            WX_MSG_VOICE -> "[语音]"
            WX_MSG_IMAGE -> "[图片]"
            WX_MSG_VIDEO -> "[视频]"
            WX_MSG_REDPACKET -> "[红包]"
            WX_MSG_TRANSFER -> "[转账]"
            WX_MSG_LOCATION -> "[定位]"
            WX_MSG_QUOTE -> "[引用]"
            else -> "[文本]"
        }
    }

    /**
     * 「TA 参加的群聊记录」块的块头（各群分节跟在后面，见 [peerGroupHistoryText]）。规则写在
     * 块头而不是可编辑的私聊槽：老用户已存了槽位文本，改默认文案到不了他们那儿（同
     * [chatReplyFormatReminder] 不进槽的道理）。
     */
    private const val PEER_GROUP_HISTORY_HEADER =
        "【TA 参加的群聊记录】（下面这些群都是当前和用户私聊的这位联系人本人在的群，" +
            "每一条 TA 本来就看得到，你们双方都知道这些事。这些记录只是私聊的背景材料：" +
            "这次回复仍然只写这个私聊窗口，绝不要在私聊里生成任何群聊内容，" +
            "也不要替群里其他人说话，不要主动接群里别人说的话——除非用户提起。）"

    /**
     * Assemble the 「TA 参加的群聊记录」 block of one private window request: groups the peer
     * belongs to that carry messages, the most recently active [maxChats] of them, each with
     * its newest [perGroupLimit] messages in [formatHistory]'s line format. What was said in a
     * group both private parties heard — without it the peer cannot follow a reference to what
     * the group just said, nor play the two-faced side they showed there. [charBudget] caps
     * the whole block: groups pack most-recent-first, so an overflow drops the least-recent
     * whole groups, and one group alone exceeding what is left keeps only its newest lines
     * that fit (walked from the end — a plain `take` would keep the oldest). Blank when
     * [perGroupLimit] <= 0, the peer is in no group with messages, or this is a group window
     * (a group never carries private records its other members were not part of).
     *
     * [days]/[hours] cut the window first (the moments block's semantics): only messages
     * within that span of [WechatData.nowMillis] going back are imported — [days] < 0 keeps
     * every message. A group whose in-window messages are all gone drops out entirely.
     */
    fun peerGroupHistoryText(
        data: WechatData,
        chat: WxChat,
        perGroupLimit: Int,
        maxChats: Int,
        charBudget: Int,
        mediaTier: String? = null,
        days: Int = -1,
        hours: Int = 0,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
    ): String {
        if (chat.type != WX_CHAT_SINGLE || perGroupLimit <= 0) return ""
        // 时间过滤先做（朋友圈同款语义）：窗口外的消息直接丢，整群窗口内没消息就整群不出。
        val cutoff = if (days < 0) Long.MIN_VALUE else data.nowMillis -
            (days.toLong() * 86_400_000L + hours.coerceIn(0, 23).toLong() * 3_600_000L)
        val groups = data.chats
            .filter { it.type == WX_CHAT_GROUP && chat.contactId in it.memberIds }
            .map { group -> group.copy(messages = group.messages.filter { it.createdAtMillis >= cutoff }) }
            .filter { it.messages.isNotEmpty() }
            .sortedByDescending { it.messages.last().createdAtMillis }
            .take(maxChats.coerceAtLeast(1))
        if (groups.isEmpty()) return ""
        val kept = mutableListOf<String>()
        var used = PEER_GROUP_HISTORY_HEADER.length
        for (group in groups) { // 活跃倒序：装不下时从尾部整群丢
            val block = "◆ 群聊「${group.groupName.ifBlank { "（未命名群）" }}」\n" +
                formatHistory(data, group, perGroupLimit, mediaTier, mediaFullCount = mediaFullCount)
            if (charBudget > 0 && used + block.length > charBudget) {
                if (kept.isNotEmpty()) break
                // 一个群就超了剩余预算：只留从尾部数装得下的最近几行。
                val lines = block.split('\n')
                var first = lines.size
                var size = used + lines.first().length
                for (i in lines.size - 1 downTo 1) {
                    if (size + 1 + lines[i].length > charBudget) break
                    size += 1 + lines[i].length
                    first = i
                }
                if (first >= lines.size) break
                // 群标头行（第 0 行）始终保留，正文行从尾部数装得下的最近几条。
                kept += (listOf(lines.first()) + lines.subList(first, lines.size)).joinToString("\n")
                break
            }
            kept += block
            used += block.length
        }
        if (kept.isEmpty()) return ""
        return PEER_GROUP_HISTORY_HEADER + "\n\n" + kept.joinToString("\n\n")
    }

    /**
     * 「群成员与用户的私聊记录」块的块头（各成员分节跟在后面，见
     * [groupMemberPrivateHistoryText]）。要点写死在块头而不进可编辑的槽位（同
     * [PEER_GROUP_HISTORY_HEADER] 的道理）：私聊只有当事双方知道，群里其他人并不知情——
     * 这是让模型不在群里复述私聊内容的关键约束。
     */
    private const val GROUP_MEMBER_PRIVATE_HEADER =
        "【群成员与用户的私聊记录】（下面这些是本群部分成员各自与用户的私聊。" +
            "每一段私聊只有 TA 本人和用户两个人知道，群里其他成员并不知道内容，" +
            "也不要把自己当成读过别人私聊的一方。这些记录只是本群窗口的背景材料：" +
            "这次回复仍然只写这个群聊窗口，不要在群里复述或主动接私聊里的话——除非用户先提起。）"

    /**
     * Assemble the 「群成员与用户的私聊记录」 block of one group window request: private
     * chats between the user and members of this group that carry messages, the most recently
     * active first, each with its newest [perChatLimit] messages in [formatHistory]'s line
     * format. Group members are mostly NPCs — without their private histories the group
     * cannot follow a reference to what one of them said to the user in private, nor keep
     * the two-sided knowledge straight ([GROUP_MEMBER_PRIVATE_HEADER] spells that out).
     * Blank when [perChatLimit] <= 0, this is not a group window, or no member has private
     * messages. [days]/[hours] cut the window first — only messages within that span of
     * [WechatData.nowMillis] going back are imported, [days] < 0 keeps everything, a chat
     * whose in-window messages are all gone drops out entirely.
     */
    fun groupMemberPrivateHistoryText(
        data: WechatData,
        chat: WxChat,
        perChatLimit: Int,
        mediaTier: String? = null,
        days: Int = -1,
        hours: Int = 0,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
    ): String {
        if (chat.type != WX_CHAT_GROUP || perChatLimit <= 0) return ""
        // 时间过滤先做（与群聊记录块同款语义）：窗口外消息直接丢，整个私聊窗口内没消息就不出。
        val cutoff = if (days < 0) Long.MIN_VALUE else data.nowMillis -
            (days.toLong() * 86_400_000L + hours.coerceIn(0, 23).toLong() * 3_600_000L)
        val privates = data.chats
            .filter { it.type == WX_CHAT_SINGLE && it.contactId in chat.memberIds }
            .map { c -> c.copy(messages = c.messages.filter { it.createdAtMillis >= cutoff }) }
            .filter { it.messages.isNotEmpty() }
            .sortedByDescending { it.messages.last().createdAtMillis }
        if (privates.isEmpty()) return ""
        val blocks = privates.map { c ->
            val name = data.contact(c.contactId)?.let(::contactPromptName).orEmpty().ifBlank { "（未命名）" }
            "◆ 私聊「$name」\n" + formatHistory(data, c, perChatLimit, mediaTier, mediaFullCount = mediaFullCount)
        }
        return GROUP_MEMBER_PRIVATE_HEADER + "\n\n" + blocks.joinToString("\n\n")
    }

    /**
     * 朋友圈请求注入的聊天记录块（【聊天记录】）：所有有消息的窗口（私聊 + 群聊）各一节。
     * 先按时间过滤——只留距 [nowMillis] 往回 [days] 天 [hours] 小时以内的消息（[days] < 0 =
     * 不限时间）——再按 [maxPerChat] 每窗口截断，留最新的。行格式与聊天回复的历史一致，
     * 标头写法与正文注入的各窗口分节相同。范围内一条消息都没有就返回空串：请求里不带
     * 这一块。
     */
    fun momentsChatHistoryText(
        data: WechatData,
        nowMillis: Long,
        days: Int,
        hours: Int,
        maxPerChat: Int,
        mediaTier: String? = null,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
    ): String {
        if (maxPerChat <= 0) return ""
        val earliest = if (days < 0) {
            0L
        } else {
            nowMillis - (days * 24L + hours) * 60L * 60L * 1000L
        }
        val blocks = data.chats.mapNotNull { chat ->
            val inWindow = chat.messages.filter { it.createdAtMillis in earliest..nowMillis }
            if (inWindow.isEmpty()) return@mapNotNull null
            val shown = inWindow.takeLast(maxPerChat.coerceAtLeast(1))
            val name = data.chatPromptName(chat)
            val head = when (chat.type) {
                WX_CHAT_GROUP -> "◆ 群聊「${name.ifBlank { "（未命名群）" }}」"
                else -> "◆ 与「${name.ifBlank { "?" }}」的私聊"
            }
            head + "\n" + formatHistory(data, chat.copy(messages = shown), shown.size, mediaTier, mediaFullCount = mediaFullCount)
        }
        if (blocks.isEmpty()) return ""
        return "【聊天记录】（按窗口分节，每行一条，格式：[yyyy-MM-dd HH:mm] [消息类型]昵称: 内容；" +
            "这是朋友圈动态之外、各窗口里最近说过的话，供了解近况）\n\n" + blocks.joinToString("\n\n")
    }

    /**
     * Format the window history in the reply format the prompts ask for, so the model reads the
     * conversation exactly like its own output:
     * `[yyyy-MM-dd HH:mm] [类型]昵称: 内容`. Red packet / transfer / location / quote lines carry the
     * same `|-separated` payload; pictures and videos carry their Chinese summary and — for
     * the newest few — their whole prompt, the older ones a short head of it
     * ([mediaHistoryText]); system notices read `（系统提示）内容`. The same line format is
     * used for single and group chats.
     */
    fun formatHistory(
        data: WechatData,
        chat: WxChat,
        limit: Int,
        mediaTier: String? = null,
        shortTime: Boolean = false,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
    ): String {
        val messages = chat.messages.takeLast(limit.coerceAtLeast(1))
        val myName = data.userInfo.nickname.ifBlank { "User" }
        // The newest few pictures / videos keep their whole prompt, the older ones a head of it.
        // 0 = 不处理，全部全文进请求（[WechatSettings.mediaPromptFullCount]）。
        val full = messages.indices.filter { messages[it].type == WX_MSG_IMAGE || messages[it].type == WX_MSG_VIDEO }
            .takeLast(if (mediaFullCount <= 0) messages.size else mediaFullCount).toSet()
        return messages.mapIndexed { index, msg ->
            val stamp = historyStamp(msg.createdAtMillis, shortTime)
            if (msg.type == WX_MSG_SYSTEM) return@mapIndexed "${stamp}（系统提示）${msg.text}"
            // The nickname resolves by id, so a senderName stored under an older remark still
            // shows as the one identity; the stored name only serves unlisted group senders.
            val name = when {
                msg.senderId == WX_ME -> myName
                else -> data.contact(msg.senderId)?.let(::contactPromptName)
                    ?: msg.senderName.ifBlank { msg.senderId }
            }
            fun payload(vararg fields: String?) =
                fields.mapNotNull { it?.takeIf { field -> field.isNotBlank() } }.joinToString("|")
            val amount = msg.amount.takeIf { it.isNotBlank() }?.let { "${it}元" }
            val body = when (msg.type) {
                WX_MSG_IMAGE, WX_MSG_VIDEO -> mediaPlaceholder(msg, index in full, mediaTier)
                // 红包 / 转账把领取状态带上：模型据此做后续反应（谢谢老板、吐槽手气），也
                // 据此知道哪条还没领（可写 [领取红包] / [收转账] / [退转账] 动作行）。群聊
                // 拼手气的预分配份额只在这里给模型看，页面不显示；已抢的按人带金额。
                WX_MSG_REDPACKET -> payload(
                    amount,
                    msg.note,
                    moneyStateText(msg, { id -> data.contact(id)?.let(::contactPromptName) }, myName),
                )
                WX_MSG_TRANSFER -> payload(msg.targetName, amount, msg.note, moneyStateText(msg, { id -> data.contact(id)?.let(::contactPromptName) }, myName))
                WX_MSG_LOCATION -> payload(msg.targetName, msg.note)
                WX_MSG_QUOTE -> {
                    val quoteName = when {
                        msg.quoteSenderId == WX_ME -> myName
                        msg.quoteSenderId.isNotBlank() -> data.contact(msg.quoteSenderId)?.let(::contactPromptName)
                            ?: msg.quoteSenderName.ifBlank { "?" }
                        else -> msg.quoteSenderName.ifBlank { "?" }
                    }
                    payload("$quoteName: ${msg.quoteText}", msg.text)
                }
                else ->
                    // The spoken words with the thought withheld behind them, in the very
                    // notation the prompts teach: the model reads its own 口是心非 back.
                    // Text and voice messages carry a thought — no other kind ever does.
                    if ((msg.type == WX_MSG_TEXT || msg.type == WX_MSG_VOICE) && msg.inner.isNotBlank()) {
                        "${msg.text}[内心]${msg.inner}"
                    } else {
                        msg.text
                    }
            }
            "$stamp${historyTypeTag(msg)}$name: $body"
        }.joinToString("\n")
    }

    /**
     * 历史行里红包 / 转账的领取状态段（[formatHistory] 的 payload 尾段，只给模型看）：
     * 整额红包按发送人区分（{{user}} 发的「待领取 / 已领取」，自己发的「还没点开 / 已领取」）；
     * 拼手气红包（不限发送人）带上预分配份额与已抢明细——模型据此写谁抢到了、抢到多少钱、
     * {{user}} 没抢到时怎么调侃；转账标注已收款/已退还/待收款，联系人转给别人的与「我」
     * 无关，不标状态。
     */
    private fun moneyStateText(msg: WxMessage, contactName: (String) -> String?, myName: String): String = when (msg.type) {
        WX_MSG_TRANSFER -> when {
            msg.senderId != WX_ME && msg.targetName.isNotBlank() && msg.targetName != myName -> ""
            msg.actionState == WX_ACTION_ACCEPTED -> "已收款"
            msg.actionState == WX_ACTION_RETURNED -> "已退还"
            else -> "待收款"
        }
        WX_MSG_REDPACKET -> when {
            msg.shares.isEmpty() -> when {
                msg.senderId == WX_ME -> if (msg.actionState == WX_ACTION_CLAIMED) "已领取" else "待领取"
                msg.actionState == WX_ACTION_CLAIMED -> "${myName}已领取"
                else -> "${myName}还没点开"
            }
            else -> buildString {
                append("拼手气红包，份额已随机拆好（按抢的先后依次对应）：")
                append(msg.shares.joinToString("、") { WechatWalletOps.amountText(it) })
                if (msg.claims.isEmpty()) {
                    append("；还没人抢")
                } else {
                    append("；已抢：")
                    append(msg.claims.joinToString("、") { claim ->
                        val name = claim.contactId.takeIf { it.isNotBlank() }?.let { id ->
                            if (id == WX_ME) myName else contactName(id)
                        } ?: claim.name
                        "$name ${WechatWalletOps.amountText(claim.cents)}元"
                    })
                    if (msg.claims.size >= msg.shares.size) {
                        append("，已抢完")
                        if (msg.claims.none { it.contactId == WX_ME }) append("，${myName}没抢到")
                    } else {
                        append("；还剩 ${msg.shares.size - msg.claims.size} 份")
                    }
                }
            }
        }
        else -> ""
    }

    /** Prompt text inside a stored `[image]…[/image]` / `[video]…[/video]` tag. */
    private val MEDIA_TAG_PROMPT = Regex("""^\[(?:image|video)\]([\s\S]*)\[/[^\]]+\]$""", RegexOption.IGNORE_CASE)

    /** How much of an older picture's prompt the history keeps (prompts run over 1,000 characters). */
    private const val HISTORY_MEDIA_PROMPT_CHARS = 80

    /**
     * How many of the newest pictures / videos a request's history keeps with their whole
     * prompt: the model sees what a complete prompt of its own looks like, without every
     * earlier one riding along whole. The moments feed counts the same way
     * ([WechatMomentsOps.injectText]). 可调（[WechatSettings.mediaPromptFullCount]），0 = 全部
     * 全文；这里只是调用方没带设置的兜底默认。
     */
    const val HISTORY_FULL_MEDIA_COUNT = 3

    /** The prompt inside a stored `[image]…[/image]` / `[video]…[/video]` tag; blank when there is none. */
    fun mediaPrompt(tag: String): String = MEDIA_TAG_PROMPT.find(tag)?.groupValues?.get(1)?.trim().orEmpty()

    /**
     * History text of one picture / video. A kind the content tier [tier] does not ask for has
     * no notation to teach, so its line carries what it showed, in words, in parentheses — no
     * tag, no prompt: 「（简述）」, falling back to a head of the English prompt, then
     * 「（已发送）」. A kind the tier asks for reads as before: its Chinese summary when it has
     * one (always whole — it is a sentence, and for an older picture it is what tells the model
     * what was shown), then the `[image]…[/image]` / `[video]…[/video]` tag — with the whole
     * prompt for the newest ones ([full]), a short head of it for the older ones, 「（已发送）」
     * when nothing of a prompt was stored.
     */
    fun mediaHistoryText(type: String, prompt: String, declare: String, full: Boolean, tier: String? = null): String {
        if (!tierShows(tier, type)) {
            val shown = declare.trim()
            return when {
                shown.isNotEmpty() -> "（$shown）"
                prompt.isNotEmpty() -> "（" + prompt.take(HISTORY_MEDIA_PROMPT_CHARS) + "…）"
                else -> "（已发送）"
            }
        }
        val head = when {
            prompt.isEmpty() -> "（已发送）"
            !full && prompt.length > HISTORY_MEDIA_PROMPT_CHARS -> prompt.take(HISTORY_MEDIA_PROMPT_CHARS) + "…"
            else -> prompt
        }
        val summary = declare.trim().let { if (it.isEmpty()) "" else declareOpenTag(type) + it + declareCloseTag(type) }
        return summary + WechatReplyParser.mediaTag(type, head)
    }

    private fun mediaPlaceholder(msg: WxMessage, full: Boolean, tier: String? = null): String =
        mediaHistoryText(msg.type, mediaPrompt(msg.text), msg.declare, full, tier) +
            // 通话帧带透视提示词时原样跟在主标签后（2026-12-21 通话三期）：模型读到自己的
            // [image_xray] 写法，下一轮的透视画面才有连贯的参照。
            (if (msg.xrayPrompt.isNotBlank()) "[image_xray]" + msg.xrayPrompt + "[/image_xray]" else "")

    /** Latest user turn: the trailing messages the user sent since the last AI reply. */
    fun latestUserMessages(chat: WxChat, myId: String = WX_ME): List<WxMessage> {
        var lastAi = -1
        for (i in chat.messages.indices.reversed()) {
            if (chat.messages[i].fromAi && chat.messages[i].senderId != WX_ME) {
                lastAi = i
                break
            }
        }
        return chat.messages.drop(lastAi + 1).filter { it.senderId == myId }
    }

    /**
     * 私聊/群聊普通消息的待回复用户消息：视频通话的全部消息（台词/动作/道具/帧/通话记录，
     * 带 callId）都不算——既不作为待回复输入，也不重置待回复状态。
     */
    fun latestPrivateUserMessages(chat: WxChat, myId: String = WX_ME): List<WxMessage> =
        latestUserMessages(chat.copy(messages = chat.messages.filter { it.callId == null }), myId)

    /**
     * 最近一轮 AI 回复的消息 id：最后一条用户消息之后的全部消息（含同一轮带出来的系统
     * 提示）。「重新生成」撤掉的就是这一段。为空 = 没有可撤的：最后一条是用户自己发的
     * （待回复，那是 [latestPrivateUserMessages] 的事），或者这一段里没有 AI 消息、窗口里没有
     * 用户消息（重新要回复也没有可回答的内容）。
     */
    fun lastReplyIds(chat: WxChat, myId: String = WX_ME): List<String> {
        // 私聊窗口的「重新生成」只看普通消息：视频通话消息不出现在私聊列表里，也不折算成一轮回复。
        val ordinary = chat.messages.filter { it.callId == null }
        val cut = ordinary.indexOfLast { it.senderId == myId }
        if (cut < 0) return emptyList()
        val tail = ordinary.drop(cut + 1)
        if (tail.none { it.fromAi && it.senderId != myId }) return emptyList()
        return tail.map { it.id }
    }
}
