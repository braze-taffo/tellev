package app.tellev.core.wechat

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object WechatPromptHistory {
    /** Message time in the prompt's stamp format, `[yyyy-MM-dd HH:mm]`; empty when undated. */
    private fun historyStamp(millis: Long): String =
        if (millis > 0L) "[${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))}] " else ""

    /** The `[类型]` tag the reply format puts in front of the sender, for one stored message. */
    private fun historyTypeTag(msg: WxMessage): String = when (msg.type) {
        WX_MSG_VOICE -> "[语音]"
        WX_MSG_IMAGE -> "[图片]"
        WX_MSG_VIDEO -> "[视频]"
        WX_MSG_REDPACKET -> "[红包]"
        WX_MSG_TRANSFER -> "[转账]"
        WX_MSG_LOCATION -> "[定位]"
        WX_MSG_QUOTE -> "[引用]"
        else -> "[文本]"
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
    fun formatHistory(data: WechatData, chat: WxChat, limit: Int, mediaTier: String? = null): String {
        val messages = chat.messages.takeLast(limit.coerceAtLeast(1))
        val myName = data.userInfo.nickname.ifBlank { "User" }
        // The newest few pictures / videos keep their whole prompt, the older ones a head of it.
        val full = messages.indices.filter { messages[it].type == WX_MSG_IMAGE || messages[it].type == WX_MSG_VIDEO }
            .takeLast(WechatPromptKit.HISTORY_FULL_MEDIA_COUNT).toSet()
        return messages.mapIndexed { index, msg ->
            val stamp = historyStamp(msg.createdAtMillis)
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
                WX_MSG_REDPACKET -> payload(amount, msg.note)
                WX_MSG_TRANSFER -> payload(msg.targetName, amount, msg.note)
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
                    // Text messages only — no other kind ever carries a thought.
                    if (msg.type == WX_MSG_TEXT && msg.inner.isNotBlank()) "${msg.text}[内心]${msg.inner}" else msg.text
            }
            "$stamp${historyTypeTag(msg)}$name: $body"
        }.joinToString("\n")
    }

    /** Prompt text inside a stored `[image]…[/image]` / `[video]…[/video]` tag. */
    private val MEDIA_TAG_PROMPT = Regex("""^\[(?:image|video)\]([\s\S]*)\[/[^\]]+\]$""", RegexOption.IGNORE_CASE)

    /** How much of an older picture's prompt the history keeps (prompts run over 1,000 characters). */
    private const val HISTORY_MEDIA_PROMPT_CHARS = 80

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
        mediaHistoryText(msg.type, mediaPrompt(msg.text), msg.declare, full, tier)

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
}
