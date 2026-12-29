package app.tellev.core.wechat

import app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX
import app.tellev.core.media.DEFAULT_MEDIA_VIDEO_TAG_REGEX
import app.tellev.core.media.MediaTagScanner
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageReasoning
import app.tellev.core.model.MessageRole
import java.util.UUID

/**
 * The phone's pure reply assembly, free of storage and providers (so the rules are unit-tested
 * directly): parsed lines → stored messages, the window a story block belongs to, and how the
 * story's floors merge into the phone. [WechatComms] persists what these compute.
 */
object WechatReplyAssembler {

    /** 折叠比较用的连续空白。 */
    private val WHITESPACE_RUN = Regex("\\s+")

    /** 一条动作行解析出的落地动作：把 [kind]（`WX_ACTION_*`）写到 [targetMessageId] 上，操作人是 [contactName]。 */
    data class ResolvedAction(
        val kind: String,
        val targetMessageId: String,
        /** 操作人的联系人 id（按展示名/昵称解析，解析不出为空，[contactName] 兜底展示）。 */
        val contactId: String = "",
        val contactName: String = "",
    )

    /** 回复行里的名字 → 身份：只用于寻名，不落盘（不是虚拟联系人）。 */
    private data class MemberRef(val id: String, val displayName: String, val nickname: String)

    /**
     * 寻名名册：联系人 / 群成员走 [WechatPromptKit.chatMembers] + contacts；传入 [peerName]
     * （附近人的显示名）时给单聊补一条同名条目。陌生人的 id 不在 contacts 里，不补的话
     * 发送人名、引用名与动作归属名都会空。正式联系人传 null，名册与原来完全一致。
     */
    private fun memberRefs(data: WechatData, chat: WxChat, peerName: String?): List<MemberRef> {
        val members = WechatPromptKit.chatMembers(chat).mapNotNull { data.groupMember(it) }
            .map { MemberRef(it.id, it.displayName(), it.nickname) }
        if (chat.type == WX_CHAT_GROUP || peerName.isNullOrBlank()) return members
        if (chat.contactId.isBlank() || members.any { it.id == chat.contactId }) return members
        return members + MemberRef(chat.contactId, peerName, peerName)
    }

    /**
     * Parsed lines as stored messages of [chat]. Stamped times resolve against [clock] and never
     * precede the window's last message; an unstamped line takes the clock. In a window that has
     * no message yet they start from [earliest] instead (a story block is dated before the story's
     * end, so an empty window must not push its messages forward to the clock). [shiftMs] moves
     * the stamped lines of a block as a whole ([WechatReplyParser.midnightShiftMs]).
     */
    fun messagesFromLines(
        chat: WxChat,
        data: WechatData,
        lines: List<WechatReplyParser.ParsedLine>,
        clock: Long,
        earliest: Long = clock,
        clampToWindow: Boolean = true,
        shiftMs: Long = 0L,
        /** The content tier of the window's slot; a kind it does not ask for degrades to text. */
        mediaTier: String? = null,
        /** 拆拼手气份额的随机源；测试传定种。 */
        random: kotlin.random.Random = kotlin.random.Random,
        /**
         * True for a reply the phone generated for this window (not a story block or AI 代发):
         * the model plays only the window's peer, so a single-chat line addressed as the user
         * is re-attributed to the peer and an inverted `[引用]` is repaired. Story blocks may
         * legitimately carry `{{wxMe}}` lines, so they leave this false.
         */
        aiReply: Boolean = false,
        /**
         * 单聊对端是附近人时的显示名（person.name）：它的 id 不在 contacts 里，不注入的话
         * 发送人 / 引用 / 动作归属的名字都会空。正式联系人传 null（默认，行为不变）。
         */
        peerName: String? = null,
    ): List<WxMessage> {
        val members = memberRefs(data, chat, peerName)
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val now = clock
        val newMessages = mutableListOf<WxMessage>()
        // Stamped `[date time]` values resolve against the phone clock and never precede the
        // message before them. Phone replies start from the last message already in the window;
        // story blocks dated by their own floor (clampToWindow = false) only stay monotonic
        // within the block — the floor's time is the truth, even when the window ran later.
        var prevTime = if (clampToWindow) {
            chat.messages.lastOrNull()?.createdAtMillis?.takeIf { it != 0L } ?: earliest
        } else {
            0L
        }
        // resolve() clamps against the unshifted previous stamp; the shift moves the whole
        // block afterwards, so one shifted line never double-shifts the next one.
        var prevResolved = prevTime
        // A line without a sender (the older prompt-only media lines) continues the previous speaker.
        var lastSenderName: String? = null

        // A name on a line → who sent it: the user, a contact of this window, or — in a single
        // chat — the peer. An unknown name in a group stays a raw label.
        fun senderOf(name: String?): Pair<String, String> {
            if (name != null && name == myName) return WX_ME to myName
            val member = members.firstOrNull { name != null && (it.displayName == name || it.nickname == name) }
            if (member != null) return member.id to member.displayName
            if (chat.type != WX_CHAT_GROUP) return chat.contactId to peerName.orEmpty()
            return "" to name.orEmpty()
        }

        // The quoted original's sender: a message with the same text already in the window
        // tells the truth when the model omitted (or wrote) the name wrongly.
        fun quotedSenderFromHistory(text: String): Pair<String, String>? {
            val quoted = text.trim()
            if (quoted.isEmpty()) return null
            val hit = chat.messages.lastOrNull {
                it.type != WX_MSG_SYSTEM && it.text.trim() == quoted
            } ?: return null
            return when {
                hit.senderId == WX_ME -> WX_ME to myName
                hit.senderId.isNotBlank() -> hit.senderId to (
                    data.contact(hit.senderId)?.displayName()
                        ?: hit.senderName.ifBlank { if (hit.senderId == chat.contactId) peerName.orEmpty() else "" }
                    )
                else -> "" to hit.senderName
            }
        }

        for (line in lines) {
            val (rawSenderId, rawSenderName) = senderOf(line.sender ?: lastSenderName)
            // A phone reply is the AI playing the window's peer: a single-chat line the model
            // addressed as the user is the inverted form (`[引用]赵阳: 原话|回复`). Re-attribute
            // it to the peer instead of rendering it as the user's own message.
            val inverted = aiReply && chat.type != WX_CHAT_GROUP && rawSenderId == WX_ME
            val (senderId, senderName) = if (inverted) {
                chat.contactId to (data.contact(chat.contactId)?.displayName() ?: peerName.orEmpty())
            } else {
                rawSenderId to rawSenderName
            }
            lastSenderName = line.sender ?: lastSenderName
            // Only stamped lines move with the block; an unstamped one takes the clock as before.
            val resolved = WechatReplyParser.resolveMessageTime(line.time, now, prevResolved)
            var createdAt = resolved + if (line.time != null) shiftMs else 0L
            prevResolved = resolved
            if (createdAt < prevTime) createdAt = prevTime
            prevTime = createdAt
            fun message(type: String, text: String) = WxMessage(
                id = newId(), senderId = senderId, senderName = senderName,
                type = type, text = text, createdAtMillis = createdAt, fromAi = true,
            )
            when (line.type) {
                // Text lines may embed media tags (app media format parity).
                WX_MSG_TEXT -> {
                    val segments = splitMediaSegments(line.text)
                    // The thought rides the line's last text segment (a line that only shows
                    // something has no words to hide a thought behind — it is dropped).
                    val lastText = segments.indexOfLast { it is MediaSegment.Text }
                    segments.forEachIndexed { i, segment ->
                        when (segment) {
                            is MediaSegment.Text -> newMessages += message(WX_MSG_TEXT, segment.value)
                                .let {
                                    if (line.act != null) it.copy(act = line.act) else it
                                }
                                .let { if (i == lastText && line.inner.isNotBlank()) it.copy(inner = line.inner) else it }
                            is MediaSegment.Tag -> {
                                val kind = if (segment.isVideo) WX_MSG_VIDEO else WX_MSG_IMAGE
                                // A kind the window's content tier does not ask for degrades to a text
                                // message saying what it showed: the model wrote past its rules, and a
                                // media bubble here would only run into generation (or the wrong kind).
                                if (tierShows(mediaTier, kind)) {
                                    newMessages += message(kind, segment.originalTag)
                                        .copy(mediaStatus = WX_MEDIA_PENDING, declare = segment.declare)
                                } else if (segment.declare.isNotBlank()) {
                                    newMessages += message(WX_MSG_TEXT, segment.declare.trim())
                                }
                            }
                        }
                    }
                }
                WX_MSG_IMAGE, WX_MSG_VIDEO ->
                    if (tierShows(mediaTier, line.type)) {
                        newMessages += message(line.type, line.text)
                            .copy(mediaStatus = WX_MEDIA_PENDING, declare = line.declare)
                    } else if (line.declare.isNotBlank()) {
                        newMessages += message(WX_MSG_TEXT, line.declare.trim())
                    }
                // Voice: transcript is the spoken words only; the withheld thought rides the
                // message apart from it, and the length derives from the spoken words.
                WX_MSG_VOICE -> newMessages += message(WX_MSG_VOICE, line.text)
                    .copy(durationSec = voiceDurationSec(line.text), inner = line.inner)
                WX_MSG_REDPACKET -> newMessages += message(WX_MSG_REDPACKET, "")
                    .copy(
                        amount = line.amount,
                        note = line.note,
                        shares = packetShares(chat, line, random),
                    )
                WX_MSG_TRANSFER -> newMessages += message(WX_MSG_TRANSFER, "")
                    .copy(amount = line.amount, note = line.note, targetName = line.targetName)
                WX_MSG_LOCATION -> newMessages += message(WX_MSG_LOCATION, "")
                    .copy(targetName = line.targetName, note = line.note)
                WX_MSG_QUOTE -> {
                    val declared = line.quoteSender
                    val (quoteId, quoteName) = when {
                        // Inverted quote in a single-chat AI reply: the quoted person is the
                        // user — or whichever earlier message the quoted text matches.
                        inverted -> quotedSenderFromHistory(line.quoteText) ?: (WX_ME to myName)
                        declared != null -> senderOf(declared)
                        else -> quotedSenderFromHistory(line.quoteText)
                            ?: (if (aiReply && chat.type != WX_CHAT_GROUP) WX_ME to myName else "" to "")
                    }
                    newMessages += message(WX_MSG_QUOTE, line.text).copy(
                        quoteSenderId = quoteId,
                        quoteSenderName = quoteName.ifBlank { declared.orEmpty() },
                        quoteText = line.quoteText,
                    )
                }
            }
        }
        return newMessages
    }

    /**
     * 旧版 AI 回复遗留的错误数据修复（读取时执行，幂等）：
     *  - 私聊里 AI 把发送人写成用户的消息（`senderName` 非空；手发与 AI 代发都为空）改回窗口对方；
     *    其中被引用者缺失的引用行同时补上被引用者（按原话在窗口里找到的发送人，否则用户）。
     *  - 视频通话里整行只有括号动作的 AI 台词行直接移除——它原本就不该作为一条气泡存在。
     * 正文导入的消息（[WechatData.storyImports] 记录过的 id）不动：正文里的 `{{wxMe}}` 是合法的。
     */
    fun normalizeLegacy(data: WechatData): WechatData {
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val storyIds = data.storyImports.flatMap { it.messageIds }.toHashSet()
        var changed = false
        val chats = data.chats.map { chat ->
            if (chat.type != WX_CHAT_SINGLE) return@map chat
            var chatChanged = false
            val kept = mutableListOf<WxMessage>()
            for (msg in chat.messages) {
                if (msg.fromAi && msg.id !in storyIds) {
                    // 通话里的纯动作台词行：不落一条静默气泡（与新的解析兜底一致）。
                    // act 非空的是动作/道具行（文本本身就是 [prop:…] 或动作句），不是误写的
                    // 静默台词——尤其 [prop:戳一戳:2] 整串都在方括号里，不能当纯动作删掉。
                    if (msg.callId != null && msg.act == null && msg.type == WX_MSG_TEXT &&
                        WechatReplyParser.isActionOnlySpeech(msg.text)
                    ) {
                        chatChanged = true
                        continue
                    }
                    // 手机回复的 AI 只扮演对方：把用户当发送人的行改回对方。
                    if (msg.senderId == WX_ME && msg.senderName.isNotBlank() && chat.contactId.isNotBlank()) {
                        chatChanged = true
                        var fixed = msg.copy(senderId = chat.contactId, senderName = "")
                        if (fixed.type == WX_MSG_QUOTE && fixed.quoteSenderId.isBlank()) {
                            val quotedText = fixed.quoteText.trim()
                            val hit = if (quotedText.isEmpty()) null else kept.lastOrNull {
                                it.type != WX_MSG_SYSTEM && it.text.trim() == quotedText
                            }
                            val (qId, qName) = when {
                                hit == null || hit.senderId == WX_ME -> WX_ME to myName
                                hit.senderId.isNotBlank() ->
                                    hit.senderId to (data.contact(hit.senderId)?.displayName() ?: hit.senderName)
                                else -> "" to hit.senderName
                            }
                            fixed = fixed.copy(quoteSenderId = qId, quoteSenderName = qName)
                        }
                        kept += fixed
                        continue
                    }
                }
                kept += msg
            }
            if (chatChanged) {
                changed = true
                chat.copy(messages = kept)
            } else {
                chat
            }
        }
        var result = if (changed) data.copy(chats = chats) else data
        // 时钟哨兵迁移（2026-12-27 古代世界观）：旧档用 0 表示「未同步 / 正文无时间标签」。
        // 现在负数也是合法时间（公元 698 这类 1970 年前的世界观），0 只剩「1970 年」一种
        // 事实语义；把旧档里的 0 迁到专用哨兵，免得被当成一个已同步的 1970 年。
        if (result.nowMillis == 0L) result = result.copy(nowMillis = WX_TIME_UNSYNCED)
        if (result.storyTimeMillis == 0L) result = result.copy(storyTimeMillis = WX_TIME_UNSYNCED)
        return result
    }

    /**
     * 群聊红包的拼手气份额：份数写在行里（`金额元|份数|留言`），没写就是 1 份，夹在群人数内；
     * 单聊不拆。红包落库瞬间调用一次，之后一切（AI 抢红包、用户点、领取详情）只读这份序列。
     * 金额不够每份 1 分时退化为一份整额（[WechatWalletOps.luckyShares] 拆不出时兜底）。
     */
    private fun packetShares(
        chat: WxChat,
        line: WechatReplyParser.ParsedLine,
        random: kotlin.random.Random,
    ): List<Long> {
        if (chat.type != WX_CHAT_GROUP) return emptyList()
        val cents = WechatWalletOps.centsOf(line.amount) ?: return emptyList()
        val members = chat.memberIds.size.coerceAtLeast(1)
        val count = (if (line.count > 0) line.count else 1).coerceIn(1, members)
        return WechatWalletOps.luckyShares(cents, count, random).ifEmpty { listOf(cents) }
    }

    // ----------------------------------------------------------------------
    // Story ⇄ phone
    // ----------------------------------------------------------------------

    /** What reading the story's floors changed; see [mergeStory]. */
    data class StoryMerge(
        /** The phone as it is after the merge. */
        val data: WechatData,
        /** False when reading the floors changed nothing at all (no write is needed then). */
        val changed: Boolean,
        /** Messages added, per window id. */
        val addedPerChat: Map<String, Int> = emptyMap(),
        /** Blocks whose `chatName` matched no contact or group, or held no usable line. */
        val unrouted: Int = 0,
        /** (window id, message id) of the pictures / videos added, for media generation. */
        val media: List<Pair<String, String>> = emptyList(),
        /** (postId, imageId) of the moments pictures added, for media generation. */
        val momentMedia: List<Pair<String, String>> = emptyList(),
        /** Moments lines whose author or referenced post matched nothing on the phone. */
        val unroutedMoments: Int = 0,
        /** What each skipped moments line was, for the notice ([WechatMomentsOps.SkippedLine]). */
        val skippedMoments: List<WechatMomentsOps.SkippedLine> = emptyList(),
        /** 正文某块写了一行 `[视频来电]`：要落到 [WechatData.pendingVideoCall] 的待处理来电。 */
        val pendingVideoCall: WxPendingCall? = null,
        /** 本次同步里 `<location>` 真正新增的生地名（待规划提示用，2026-12-28）。 */
        val locationAddedPlaces: List<String> = emptyList(),
        /** `<location>` 里格式完整却没对上任何联系人或附近人的角色名（未识别提示用）。 */
        val locationUnresolved: List<String> = emptyList(),
    )

    /**
     * [syncWithStory] without the storage: what reading the story's floors [messages] changes
     * in the phone [data]. Pure, so the rules are unit-tested directly.
     *
     * Every floor is read once — tracked by its id and the hash of its text — so a floor that is
     * regenerated or edited loses the messages it had produced and is read again, and a floor
     * that disappears takes its messages along. A re-read floor that writes the same picture
     * gets the picture it had back ([reusePicture], [reusePostPictures]): an edit that only moved
     * the time tag costs no ComfyUI run and does not change what the window shows. An AI floor
     * that holds no time at all (no valid tag, no complete time in its blocks — see
     * [scanStoryTime]) is not
     * story the phone can date: its blocks are skipped and it is left unread, so a later edit
     * that adds the tag brings its content in. The clock follows [scanStoryTime]: while the
     * story's time stays put the phone keeps whatever time it reached on its own; the moment it
     * moves — forward or back — the clock moves with it. The first sync ever also realigns once
     * unconditionally, retiring the real-clock seed older builds wrote into `nowMillis`.
     */
    /**
     * 动作行（`[领取红包]` / `[收转账]` / `[退转账]` / `[抢红包]名字…`）→ 落地动作列表。
     * 整额红包 / 转账的目标 = 本窗口里「我」发的、还没被处理的：**一个动作行对应一条，
     * 同一个回复里写多行就按从新到旧依次消费**（先把两条都处理掉）；负载可以写金额
     * （「66.66」）或备注片段来指定处理哪条，指定了却匹配不上就忽略这一行。群聊拼手气
     * 红包（有份额）的多行动作行都落在同一条上补抢，且不限发送人，例外。
     * 金额不在这里定：拼手气份额发送时已随机拆好，领取只按先后对号入座。
     */
    fun actionsFromLines(
        chat: WxChat,
        data: WechatData,
        lines: List<WechatReplyParser.ParsedLine>,
        /** 同 [messagesFromLines]：单聊对端是附近人时的显示名；正式联系人传 null。 */
        peerName: String? = null,
    ): List<ResolvedAction> {
        if (lines.none { it.action.isNotEmpty() }) return emptyList()
        val members = memberRefs(data, chat, peerName)
        fun contactOf(name: String): MemberRef? =
            members.firstOrNull { it.displayName == name || it.nickname == name }
        fun resolve(name: String?): Pair<String, String> {
            val clean = name?.trim().orEmpty()
            if (clean.isEmpty()) return "" to ""
            val contact = contactOf(clean)
            return (contact?.id ?: "") to (contact?.displayName ?: clean)
        }
        // 本回复内已认领目标的 id：领取与转账各一个池，按新到旧依次消费；群红包记已排队的
        // 名单（多行动作行加起来不能超过份额，同一成员也不重复领）。
        val consumedPackets = mutableSetOf<String>()
        val consumedTransfers = mutableSetOf<String>()
        val queuedClaims = mutableMapOf<String, MutableSet<String>>()
        val myName = data.userInfo.nickname.trim()
        fun pick(candidates: List<WxMessage>, payload: String, consumed: MutableSet<String>): WxMessage? {
            val free = candidates.filter { it.id !in consumed }.reversed()
            if (free.isEmpty()) return null
            if (payload.isBlank()) return free.first()
            val cents = WechatWalletOps.centsOf(payload)
            // 写了金额按金额挑，写了别的按备注 / 收款人包含挑；都匹配不上就不猜。
            return free.firstOrNull { cents != null && WechatWalletOps.centsOf(it.amount) == cents } ?:
                free.firstOrNull { it.note.contains(payload) || it.targetName.contains(payload) }
        }
        val out = mutableListOf<ResolvedAction>()
        for (line in lines) {
            if (line.action.isEmpty()) continue
            when (line.action) {
                WX_ACTION_CLAIMED -> {
                    // 群聊拼手气（有份额）：同一回复的多行动作行都补抢最新那条没抢完的
                    // （消息列表里最后一条符合条件的），不管谁发的；负载是抢红包的成员名单
                    // （按先后依次领剩余份额）。{{user}} 抢不抢由用户自己点：名单里解析出
                    // 「我」的名字就跳过、不占名额；已抢过的（含本回复前面几行写过的）不再领。
                    val groupPacket = chat.messages.lastOrNull {
                        it.type == WX_MSG_REDPACKET &&
                            it.shares.isNotEmpty() && it.actionState.isEmpty() && it.claims.size < it.shares.size
                    }
                    if (groupPacket != null) {
                        val claimed = groupPacket.claims.map { it.contactId.ifBlank { it.name } }.toMutableSet()
                        val queued = queuedClaims.getOrPut(groupPacket.id) { mutableSetOf() }
                        for (name in namesOf(line.text)) {
                            if (queued.size + groupPacket.claims.size >= groupPacket.shares.size) break
                            val (id, shown) = resolve(name)
                            if (id == WX_ME || name.trim() == myName) continue
                            val key = id.ifBlank { name.trim() }
                            if (key.isBlank() || !claimed.add(key) || !queued.add(key)) continue
                            out += ResolvedAction(WX_ACTION_CLAIMED, groupPacket.id, id, shown)
                        }
                        continue
                    }
                    // 无份额红包（单聊，或旧群里发的整额红包）：一个动作行对应一条。
                    val candidates = chat.messages.filter {
                        it.senderId == WX_ME && it.type == WX_MSG_REDPACKET && it.actionState.isEmpty() && it.shares.isEmpty()
                    }
                    val target = pick(candidates, line.text, consumedPackets) ?: continue
                    consumedPackets += target.id
                    if (chat.type == WX_CHAT_GROUP) {
                        // 整额的群红包（历史数据）：负载写名字就按名字抢，没写就一条匿名领取。
                        val names = namesOf(line.text).ifEmpty { listOf("") }
                        names.forEach { name ->
                            val (id, shown) = resolve(name.ifBlank { null })
                            out += ResolvedAction(WX_ACTION_CLAIMED, target.id, id, shown)
                        }
                    } else {
                        val shown = (data.contact(chat.contactId)?.displayName() ?: peerName.orEmpty())
                            .ifBlank { resolve(line.text.ifBlank { null }).second }
                        out += ResolvedAction(WX_ACTION_CLAIMED, target.id, chat.contactId, shown)
                    }
                }
                WX_ACTION_ACCEPTED, WX_ACTION_RETURNED -> {
                    val candidates = chat.messages.filter {
                        it.senderId == WX_ME && it.type == WX_MSG_TRANSFER && it.actionState.isEmpty()
                    }
                    val target = pick(candidates, line.text, consumedTransfers) ?: continue
                    consumedTransfers += target.id
                    // 收/退转账：负载写了名字就按名字（群聊定向转账），没写就按转账收款人，
                    // 再兜底单聊对方。
                    val name = line.text.takeIf { it.isNotBlank() && contactOf(it) != null }
                        ?: target.targetName
                    val (id, shown) = resolve(name.ifBlank { null })
                    out += ResolvedAction(line.action, target.id, id.ifBlank { chat.contactId }, shown)
                }
            }
        }
        return out
    }

    /** 名单负载：`张三、李四` / `张三|李四` / `张三, 李四` / 空格分隔都收。 */
    private fun namesOf(payload: String): List<String> =
        payload.split('|', '｜', '、', ',', '，', ' ', '\t').map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * 把 [actions] 写回 [chatId] 窗口里对应的消息：红包追加 [WxPacketClaim]（金额按剩余
     * 份额对号入座，份额拆满即整条标记已领取；没有份额的单聊红包领取一次即满），
     * 转账直接写状态。同一条消息的多个动作按顺序叠。
     */
    fun applyActions(data: WechatData, chatId: String, actions: List<ResolvedAction>): WechatData {
        if (actions.isEmpty()) return data
        return data.copy(
            chats = data.chats.map { chat ->
                if (chat.id != chatId) chat else chat.copy(
                    messages = chat.messages.map { msg ->
                        val mine = actions.filter { it.targetMessageId == msg.id }
                        if (mine.isEmpty()) msg else mine.fold(msg) { acc, action ->
                            when (action.kind) {
                                WX_ACTION_CLAIMED -> {
                                    val index = acc.claims.size
                                    val cents = acc.shares.getOrNull(index)
                                        ?: WechatWalletOps.centsOf(acc.amount) ?: 0L
                                    acc.copy(
                                        claims = acc.claims + WxPacketClaim(action.contactId, action.contactName.ifBlank { "?" }, cents),
                                        actionState = if (acc.shares.isEmpty() || index + 1 >= acc.shares.size) WX_ACTION_CLAIMED else acc.actionState,
                                    )
                                }
                                WX_ACTION_ACCEPTED -> acc.copy(actionState = WX_ACTION_ACCEPTED)
                                WX_ACTION_RETURNED -> acc.copy(actionState = WX_ACTION_RETURNED)
                                else -> acc
                            }
                        }
                    },
                )
            },
        )
    }

    /**
     * 我点一条群里的拼手气红包（[WechatViewModel.claimRedpacket] 的落地变换，纯函数可测）：
     * 没抢完就按先后领下一份（金额取自 [WxMessage.shares]，追加 [WxPacketClaim]，领满整条
     * 标已领取），并插一条系统行告诉模型我抢到了多少；已抢完且没我的份 → 只插一条
     * 「手慢了」的系统行（这条红包后面已有同文案的不重复插）。我发的、整额红包、系统行
     * 已插过的不动。系统行盖 [nowMillis]（手机时钟），与用户动作的其他落地一致，是手机侧
     * 的记录、不随正文楼层重读消失。
     *
     * [claimedNotice] / [missedNotice] 由调用方按 i18n 拼（发件人显示名与金额在这里才解得
     * 出），返回拼好的文案；文案不入库的场合（重复点击、我发的）不会调用它们。
     */
    fun claimByMe(
        data: WechatData,
        chatId: String,
        messageId: String,
        claimedNotice: (sender: String, cents: Long) -> String,
        missedNotice: (sender: String) -> String,
        nowMillis: Long,
    ): WechatData {
        val chat = data.chats.firstOrNull { it.id == chatId } ?: return data
        val message = chat.messages.firstOrNull { it.id == messageId } ?: return data
        if (message.senderId == WX_ME || message.type != WX_MSG_REDPACKET || message.shares.isEmpty()) return data
        val sender = data.contact(message.senderId)?.displayName() ?: message.senderName.ifBlank { "?" }
        val full = message.actionState == WX_ACTION_CLAIMED || message.claims.size >= message.shares.size
        if (full) {
            // 抢完了：没我的份才提示手慢，且同一条红包后面已有同文案的系统行就不再插。
            if (message.claims.any { it.contactId == WX_ME }) return data
            val notice = missedNotice(sender)
            val after = chat.messages.dropWhile { it.id != messageId }.drop(1)
            if (after.any { it.type == WX_MSG_SYSTEM && it.text == notice }) return data
            return data.copy(chats = data.chats.map {
                if (it.id != chatId) it else chat.copy(messages = it.messages + WxMessage(
                    id = newId(), senderId = "", type = WX_MSG_SYSTEM, text = notice, createdAtMillis = nowMillis,
                ))
            })
        }
        // 没抢完：领下一份（对号入座），领满整条标已领取，再插「我抢到了」的系统行。
        val cents = message.shares[message.claims.size]
        val updated = message.copy(
            claims = message.claims + WxPacketClaim(WX_ME, data.userInfo.nickname.ifBlank { "User" }, cents),
            actionState = if (message.claims.size + 1 >= message.shares.size) WX_ACTION_CLAIMED else message.actionState,
        )
        val notice = claimedNotice(sender, cents)
        return data.copy(chats = data.chats.map {
            if (it.id != chatId) it else chat.copy(
                messages = chat.messages.map { if (it.id == messageId) updated else it } + WxMessage(
                    id = newId(), senderId = "", type = WX_MSG_SYSTEM, text = notice, createdAtMillis = nowMillis,
                ),
            )
        })
    }

    /**
     * 楼层正文的内容指纹（§4.3 2026-12-25）：去掉思考块、全部时间标签、全部 `<location>`
     * 块，折叠空白后的 hashCode。只改时间标签 / 位置块 / 排版的编辑指纹不变；正文真改了才变。
     */
    fun storyFloorBodyHash(content: String): Int {
        val stripped = WechatLocationOps.stripLocationBlocks(
            WechatReplyParser.removeAllTimeTags(MessageReasoning.block.replace(content, " ")),
        )
        return stripped.replace(WHITESPACE_RUN, " ").trim().hashCode()
    }

    fun mergeStory(data: WechatData, messages: List<ChatMessage>, mediaTier: String? = null): StoryMerge {
        val scan = scanStoryTime(messages)
        val storyTime = scan.latestTag ?: WX_TIME_UNSYNCED
        val byId = messages.associateBy { it.id }
        // 1. Floors read earlier whose TIME changed, or that are gone, lose what they had
        // produced. Content-only edits leave both the phone's data and the record alone
        // (方案 a：只有时间变才动); the user's WeChat-side edits on that floor survive them.
        // 2026-12-25 §4.3：时间变了但正文指纹没变（微信回写只改了时间标签 / 位置块）→ 记录保留，
        // 只把 floorTime 刷成当前值，不撤回不重导；老记录 bodyHash=0 仍按现状重导一次。
        val stale = data.storyImports.filter { imp ->
            if (!byId.containsKey(imp.storyMessageId)) return@filter true
            val current = scan.floorTimes[imp.storyMessageId]
            when {
                // 楼层还在但已无时间（标签被删）：时间变了 → 撤回；重读循环里无时间
                // 楼层整层跳过，所以只撤不重导。
                current == null -> imp.storyMessageId in scan.untagged
                // 扫描窗口内可比对：时间相同算未变（内容改了不算）。
                current == imp.floorTime -> false
                // 时间变了但正文指纹相同：保留记录（仅刷新 floorTime）。
                imp.bodyHash != 0 && imp.bodyHash == storyFloorBodyHash(byId.getValue(imp.storyMessageId).content) -> false
                else -> true
            }
        }
        val valid = data.storyImports
            .filterNot { imp -> stale.any { it.storyMessageId == imp.storyMessageId } }
            .map { imp ->
                val current = scan.floorTimes[imp.storyMessageId]
                if (current != null && current != imp.floorTime) imp.copy(floorTime = current) else imp
            }
        var chats = data.chats
        var moments = data.moments
        if (stale.isNotEmpty()) {
            val gone = stale.flatMap { it.messageIds }.toSet()
            chats = chats.map { window -> window.copy(messages = window.messages.filterNot { it.id in gone }) }
            // Their moments contribution goes too: posts whole (comments with them), comments
            // and likes per the record, and replies to withdrawn comments as well.
            val gonePosts = stale.flatMap { it.momentPostIds }.toSet()
            val goneComments = stale.flatMap { it.momentCommentIds }.map { it.substringAfterLast(':') }.toSet()
            val goneLikes = stale.flatMap { it.momentLikes }.toSet()
            if (gonePosts.isNotEmpty() || goneComments.isNotEmpty() || goneLikes.isNotEmpty()) {
                moments = moments.mapNotNull { post ->
                    if (post.id in gonePosts) return@mapNotNull null
                    var updated = post.copy(
                        likes = post.likes.filterNot { (post.id + ":" + it) in goneLikes },
                        comments = post.comments.filterNot { it.id in goneComments },
                    )
                    var changed = true
                    while (changed) {
                        changed = false
                        val ids = updated.comments.map { it.id }.toSet()
                        val dropped = updated.comments.filter { it.replyToId.isNotBlank() && it.replyToId !in ids }
                        if (dropped.isNotEmpty()) {
                            updated = updated.copy(comments = updated.comments - dropped.toSet())
                            changed = true
                        }
                    }
                    updated
                }
            }
        }
        // What the stale floors had stored, floor by floor: a re-read floor's pictures are
        // looked up in what its previous read left (see reusePicture / reusePostPictures).
        val removedMessages = data.chats.flatMap { it.messages }.associateBy { it.id }
        val removedPosts = data.moments.associateBy { it.id }
        val earlierPictures = stale.associate { imp ->
            imp.storyMessageId to imp.messageIds.mapNotNull { removedMessages[it] }.toMutableList()
        }
        val earlierPosts = stale.associate { imp ->
            imp.storyMessageId to imp.momentPostIds.mapNotNull { removedPosts[it] }.toMutableList()
        }
        // 2. Floors not read yet (new, or changed in step 1) have their blocks added.
        val base = data.copy(chats = chats, moments = moments)
        val imports = valid.toMutableList()
        val addedPerChat = mutableMapOf<String, Int>()
        val media = mutableListOf<Pair<String, String>>()
        val momentMedia = mutableListOf<Pair<String, String>>()
        var unrouted = 0
        var unroutedMoments = 0
        val skippedMoments = mutableListOf<WechatMomentsOps.SkippedLine>()
        var addedMomentPosts = 0
        var actionsApplied = false
        // 正文里 [视频来电] 动作行的落点（一个回复至多记一通；同一时间本来就至多一条待处理来电）。
        var incomingCall: WxPendingCall? = null
        // The feed as the floors so far have built it: each floor's interactions reach the
        // posts the floors before it created, never the ones it writes itself.
        var feedMoments = moments
        for (floor in messages) {
            if (floor.role != MessageRole.Character || imports.any { it.storyMessageId == floor.id }) continue
            // A floor without any time is skipped whole: no blocks, no import record — until
            // the user edits a tag in, this read never happened.
            val floorTime = scan.floorTimes[floor.id] ?: continue
            val created = mutableListOf<String>()
            var momentApply: WechatMomentsOps.MomentApply? = null
            for (block in WechatReplyParser.extractReplyBlocks(floor.content)) {
                // 正文只路由到联系人 / 群聊；陌生人的临时会话即使 id 撞上也不接正文块（§5）。
                val routed = routeBlock(data, chats.filter { it.nearbyPersonId.isBlank() }, block)
                if (routed == null) {
                    unrouted++
                    continue
                }
                val (window, isNew) = routed
                // Times resolve against this floor's own tag, not the window's last message.
                val lines = WechatReplyParser.parseBlock(block)
                // [视频来电] 动作行不产生消息：私聊块里写它 = 对方发起视频通话，置待处理
                // 来电标记（调用方写 pendingVideoCall，接听才建通话）。群聊块里不识别。
                val callLine = lines.firstOrNull { it.action == WX_ACTION_VIDEO_CALL }
                if (callLine != null && window.type == WX_CHAT_SINGLE && incomingCall == null) {
                    incomingCall = WxPendingCall(
                        id = "call-${newId()}",
                        contactId = window.contactId,
                        createdAtMillis = floorTime,
                    )
                }
                var fresh = messagesFromLines(
                    // Action lines (claim red packets / accept & return transfers / grab red packets) do not produce messages,
                    // they only write back status — same semantics as phone replies (WechatComms.appendReply).
                    window, data, lines.filter { it.action.isEmpty() }, floorTime, clampToWindow = false,
                    // A block dated with the evening it started in but written after midnight
                    // must not land before the message it answers.
                    shiftMs = WechatReplyParser.midnightShiftMs(
                        lines, window.messages.lastOrNull()?.createdAtMillis ?: 0L, floorTime,
                    ),
                    mediaTier = mediaTier,
                )
                if (fresh.isEmpty()) {
                    // 纯通话动作块（只有 [视频来电] / [挂断]，没有消息行）：标记已置，不算未路由。
                    if (lines.any { it.action == WX_ACTION_VIDEO_CALL || it.action == WX_ACTION_HANG_UP }) continue
                    unrouted++
                    continue
                }
                earlierPictures[floor.id]?.let { spare -> fresh = fresh.map { reusePicture(it, spare) } }
                // 模型有时把窗口最近几行原样搬回块里：发送人和内容（折叠空白后）都与窗口
                // 最近 20 条中某条完全相同的新文本消息直接丢弃。4 个字以内的短消息（「嗯」
                // 「哈哈」）真人也会连发，媒体消息（两条相同的图片行是合法行为）不参与。
                fun copyKey(m: WxMessage): String? {
                    if (m.type != WX_MSG_TEXT) return null
                    val text = m.text.trim().replace(WHITESPACE_RUN, " ")
                    if (text.length < 5) return null
                    return "${m.senderId}|$text"
                }
                val seen = window.messages.takeLast(20).mapNotNull { copyKey(it) }.toMutableSet()
                fresh = fresh.filter { m -> copyKey(m)?.let { seen.add(it) } ?: true }
                if (fresh.isEmpty()) {
                    if (lines.any { it.action == WX_ACTION_VIDEO_CALL || it.action == WX_ACTION_HANG_UP }) continue
                    unrouted++
                    continue
                }
                if (isNew) chats = chats + window
                chats = chats.map {
                    if (it.id != window.id) it else it.copy(messages = it.messages + fresh, unread = it.unread + fresh.size)
                }
                created += fresh.map { it.id }
                addedPerChat[window.id] = (addedPerChat[window.id] ?: 0) + fresh.size
                // A picture taken back from the earlier read is finished already: only the
                // rest is generated.
                media += fresh.filter {
                    (it.type == WX_MSG_IMAGE || it.type == WX_MSG_VIDEO) && it.mediaStatus == WX_MEDIA_PENDING
                }.map { window.id to it.id }
                // Action lines land the same way phone replies do: claims take shares in order
                // against the window as it stands (this block's own messages included).
                if (lines.any { it.action.isNotEmpty() }) {
                    val chatNow = chats.firstOrNull { it.id == window.id } ?: window
                    val actions = actionsFromLines(chatNow, data, lines)
                    if (actions.isNotEmpty()) {
                        chats = applyActions(base.copy(chats = chats), window.id, actions).chats
                        actionsApplied = true
                    }
                }
            }
            // The same floor's moments: posts by contacts, likes and comments on the feed as
            // it stands. A floor never interacts with what it itself wrote.
            val momentBlocks = WechatReplyParser.extractMomentsBlocks(floor.content)
            if (momentBlocks.isNotEmpty()) {
                var apply = WechatMomentsOps.applyMomentsBlocks(
                    base.copy(chats = chats, moments = feedMoments),
                    momentBlocks,
                    clock = floorTime,
                    fromAi = true,
                    storyMessageId = floor.id,
                    mediaTier = mediaTier,
                )
                apply = reusePostPictures(apply, earlierPosts[floor.id])
                momentApply = apply
                feedMoments = apply.data.moments
                addedMomentPosts += apply.addedPosts
                unroutedMoments += apply.unrouted
                skippedMoments += apply.skipped
                momentMedia += apply.media
            }
            imports += WxStoryImport(
                storyMessageId = floor.id,
                floorTime = floorTime,
                messageIds = created,
                momentPostIds = momentApply?.createdPosts?.map { it.id } ?: emptyList(),
                momentCommentIds = momentApply?.createdComments?.map { "${it.first}:${it.second.id}" } ?: emptyList(),
                momentLikes = momentApply?.createdLikes?.map { "${it.first}:${it.second}" } ?: emptyList(),
                bodyHash = storyFloorBodyHash(floor.content),
            )
        }
        // The clock rules (M6 2026-12-25): migrate once to the story's time; then the clock only
        // moves forward with the story, or to 0 when the story carries no time at all. A story
        // time that falls behind the phone clock never drags it back — the lag is left to the
        // 「正文时间落后」 confirmation, and storyTimeMillis still records where the story stands.
        var nowMillis = data.nowMillis
        var clockMigrated = data.clockMigrated
        if (!clockMigrated) {
            nowMillis = storyTime
            clockMigrated = true
        } else if (storyTime == WX_TIME_UNSYNCED) {
            nowMillis = WX_TIME_UNSYNCED
        } else if (storyTime > nowMillis) {
            nowMillis = storyTime
        }
        // Whatever the floors built up to stands; the intermediate states fed the next floor only.
        val finalMoments = feedMoments
        val momentsUnread = data.momentsUnread + addedMomentPosts
        val changed = stale.isNotEmpty() || addedPerChat.isNotEmpty() || actionsApplied || imports != data.storyImports ||
            nowMillis != data.nowMillis || clockMigrated != data.clockMigrated || storyTime != data.storyTimeMillis ||
            finalMoments != data.moments || momentsUnread != data.momentsUnread || incomingCall != null
        val merged = data.copy(
            chats = chats,
            moments = finalMoments,
            momentsUnread = momentsUnread,
            storyImports = imports,
            nowMillis = nowMillis,
            storyTimeMillis = storyTime,
            clockMigrated = clockMigrated,
        )
        return StoryMerge(
            merged, changed, addedPerChat, unrouted, media, momentMedia, unroutedMoments, skippedMoments,
            incomingCall,
        )
    }

    /**
     * A line of a re-read floor as stored, with the picture this floor's previous read made
     * for the same line (type, prompt and sender) when that one had finished. The earlier
     * pictures are taken in order, so two equal lines keep two pictures. A line whose earlier
     * picture had not finished — or that has none — stays pending and is generated again.
     */
    private fun reusePicture(message: WxMessage, earlier: MutableList<WxMessage>): WxMessage {
        if (message.type != WX_MSG_IMAGE && message.type != WX_MSG_VIDEO) return message
        val index = earlier.indexOfFirst {
            it.type == message.type && it.text == message.text && it.senderId == message.senderId &&
                it.mediaStatus == WX_MEDIA_DONE && it.mediaPath.isNotBlank()
        }
        if (index < 0) return message
        val picture = earlier.removeAt(index)
        return message.copy(
            mediaStatus = WX_MEDIA_DONE,
            mediaPath = picture.mediaPath,
            mediaFormat = picture.mediaFormat,
            posterPath = picture.posterPath,
        )
    }

    /**
     * The batch as applied, with the pictures of this floor's previous read in place of the
     * ones it just created: a new post takes the pictures of the same author's post of that
     * read when both ask for the same prompts in the same order, slot by slot (a slot whose
     * earlier picture had not finished is still generated). A post with no counterpart is left
     * as written. [earlier] is consumed; null when the floor had no previous read.
     */
    private fun reusePostPictures(
        apply: WechatMomentsOps.MomentApply,
        earlier: MutableList<WxMomentPost>?,
    ): WechatMomentsOps.MomentApply {
        if (earlier == null || apply.createdPosts.isEmpty() || apply.media.isEmpty()) return apply
        var moments = apply.data.moments
        val pending = apply.media.toMutableList()
        for (created in apply.createdPosts) {
            val index = earlier.indexOfFirst { it.contactId == created.contactId }
            if (index < 0) continue
            val old = earlier.removeAt(index)
            if (created.images.size != old.images.size) continue
            // Kind and prompt decide the slot; a reworded summary alone keeps the picture.
            if (created.images.indices.any {
                    created.images[it].type != old.images[it].type || created.images[it].prompt != old.images[it].prompt
                }
            ) continue
            // The feed's own copy of the post is edited in place: it also carries the likes
            // and comments this same batch gave it.
            moments = moments.map { stored ->
                if (stored.id != created.id) stored else stored.copy(
                    images = stored.images.mapIndexed { i, image ->
                        val picture = old.images[i]
                        if (picture.status == WX_MEDIA_DONE && picture.path.isNotBlank()) {
                            pending.removeAll { (postId, imageId) -> postId == created.id && imageId == image.id }
                            image.copy(status = WX_MEDIA_DONE, path = picture.path, error = "", format = picture.format, posterPath = picture.posterPath)
                        } else {
                            image
                        }
                    },
                )
            }
        }
        return apply.copy(data = apply.data.copy(moments = moments), media = pending)
    }

    /**
     * The window a block belongs to, by its `chatName`: a contact's display name or nickname
     * (私聊 — a contact without a window yet gets one), or a group's name (群聊). When the block
     * does not say which kind, a contact is tried first. A name that matches nothing is not a
     * window: the block is skipped rather than misfiled — with one exception, a block the story
     * named after the user themself ([userNamedWindow]). Second value: the window is new.
     */
    fun routeBlock(
        data: WechatData,
        chats: List<WxChat>,
        block: WechatReplyParser.ReplyBlock,
    ): Pair<WxChat, Boolean>? {
        val name = block.chatName?.trim().orEmpty()
        if (name.isEmpty()) return null
        fun group() = chats.firstOrNull { it.type == WX_CHAT_GROUP && it.groupName == name }?.let { it to false }
        fun single(contact: WxContact): Pair<WxChat, Boolean> {
            val existing = chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == contact.id }
            return (existing ?: WxChat(id = contact.id, type = WX_CHAT_SINGLE, contactId = contact.id)) to (existing == null)
        }
        fun byName(): Pair<WxChat, Boolean>? =
            data.contacts.firstOrNull { it.displayName() == name || it.nickname == name }?.let(::single)
        val routed = when (block.chatType) {
            WX_CHAT_GROUP -> group()
            WX_CHAT_SINGLE -> byName()
            else -> byName() ?: group()
        }
        if (routed != null) return routed
        // The story named a private window after the user instead of the contact (it plays the
        // contact, to whom the user is the other party). The words are still the contact's:
        // they go to the one contact who speaks in the block, instead of being dropped whole.
        if (block.chatType == WX_CHAT_GROUP || name != data.userInfo.nickname.trim() || name.isEmpty()) return null
        val speakers = WechatReplyParser.parseBlock(block)
            .mapNotNull { line -> line.sender?.let { s -> data.contacts.firstOrNull { !it.blocked && (it.displayName() == s || it.nickname == s) } } }
            .distinctBy { it.id }
        return speakers.singleOrNull()?.let(::single)
    }

    /** How the story's floors date themselves; see [scanStoryTime]. */
    data class StoryTimeScan(
        /** The story's time: that of the newest AI floor that has one; null = none. */
        val latestTag: Long?,
        /** Whether the newest AI floor itself carries a time tag (true when there is no AI floor). */
        val latestFloorHasTag: Boolean,
        /** Time of each dated AI floor, by floor id (the newest 200 floors only). */
        val floorTimes: Map<String, Long>,
        /** Ids of the AI floors that hold no time at all — the phone skips them whole. */
        val untagged: Set<String>,
        /** Ids of the AI floors dated by their blocks, they being without a valid time tag. */
        val inferred: Set<String>,
        /** Whether the newest AI floor is one of [inferred] (false when there is no AI floor). */
        val latestFloorInferred: Boolean,
    )

    /**
     * Where the story's timeline stands. A floor's time is the newest of what it says itself:
     * its `<CurrentDateTime>` tags (the newest valid one) and the complete times its
     * `<wechat>` / `<moments>` blocks carry ([WechatReplyParser.latestBlockTime]) — the tag
     * names the time when the floor is over, but a floor whose tag is missing, or older than
     * its own last message, is still dated by what its messages say. A floor with neither is
     * not story the phone can date.
     *
     * Scanning backwards from the newest AI floor, the first floor with a time sets the
     * story's time (a floor without one does not stop the scan — the floor before it still
     * dates the phone). Only AI floors count; a tag in a user message is the user's quoting,
     * not the story's clock. Only the newest 200 floors are read: only floors at the end ever
     * get imported, and a long session must not rescan everything.
     */
    fun scanStoryTime(messages: List<ChatMessage>): StoryTimeScan {
        val aiFloors = messages.filter { it.role == MessageRole.Character }.takeLast(200)
        val floorTimes = mutableMapOf<String, Long>()
        val tagged = mutableSetOf<String>()
        val inferred = mutableSetOf<String>()
        val untagged = mutableSetOf<String>()
        for (floor in aiFloors) {
            val tag = WechatReplyParser.extractCurrentTime(floor.content)
            val fromBlocks = WechatReplyParser.latestBlockTime(floor.content)
            val time = when {
                tag == null -> fromBlocks
                fromBlocks == null -> tag
                else -> maxOf(tag, fromBlocks)
            }
            when {
                time == null -> untagged += floor.id
                tag == null -> {
                    floorTimes[floor.id] = time
                    inferred += floor.id
                }
                else -> {
                    floorTimes[floor.id] = time
                    tagged += floor.id
                }
            }
        }
        val latestTag = aiFloors.lastOrNull { it.id in floorTimes }?.let { floorTimes[it.id] }
        val latestFloorHasTag = aiFloors.isEmpty() || aiFloors.last().id in tagged
        val latestFloorInferred = aiFloors.isNotEmpty() && aiFloors.last().id in inferred
        return StoryTimeScan(latestTag, latestFloorHasTag, floorTimes, untagged, inferred, latestFloorInferred)
    }

    // ----------------------------------------------------------------------
    // 写回时间的目标楼层（手动设置时间 / AI 生成时间的共用落点）
    // ----------------------------------------------------------------------

    /**
     * The floor a written-back `<CurrentDateTime>` tag lands on: the last AI floor, trailing
     * user floors skipped. The greeting is a Character floor too, so a story that never got
     * past it is dated by writing the tag onto the greeting ([scanStoryTime] reads the same
     * set of floors — the two can't drift apart). Null when the session has no AI floor at
     * all: the clock-only path stays as it is.
     */
    fun timeTargetFloor(messages: List<ChatMessage>): ChatMessage? =
        messages.lastOrNull { it.role == MessageRole.Character }

    // ----------------------------------------------------------------------
    // The user's own edits to a window
    // ----------------------------------------------------------------------

    /** A message the user sends, as [WechatViewModel.sendMessage] stores it. */
    fun userMessage(
        data: WechatData,
        id: String,
        text: String,
        createdAtMillis: Long,
        quote: WxMessage? = null,
        quoteText: String = quote?.text.orEmpty(),
    ): WxMessage {
        // The quoted line names its sender the way the window shows them.
        val quotedName = quote?.let { q ->
            when {
                q.senderId == WX_ME -> data.userInfo.nickname
                q.senderId.isBlank() -> q.senderName
                else -> data.contact(q.senderId)?.displayName() ?: q.senderName
            }
        }.orEmpty()
        return WxMessage(
            id = id,
            senderId = WX_ME,
            // Answering an earlier message makes it a quote, like the AI's own replies.
            type = if (quote != null) WX_MSG_QUOTE else WX_MSG_TEXT,
            text = text,
            createdAtMillis = createdAtMillis,
            quoteSenderId = quote?.senderId.orEmpty(),
            quoteSenderName = quotedName,
            quoteText = quoteText.trim(),
        )
    }

    /**
     * 「我」发出的语音条（聊天窗口的语音按钮 → 输入这段语音说的话，[WechatViewModel.sendVoiceMessage]
     * 落档）。时长和联系人的语音同一口径（每 4 字 1 秒，1~60 秒）；「我」没有绑定音色，
     * 点开只展开文字、不走 TTS。
     */
    fun userVoiceMessage(data: WechatData, id: String, text: String, createdAtMillis: Long): WxMessage =
        userMessage(data, id, text, createdAtMillis)
            .copy(type = WX_MSG_VOICE, durationSec = voiceDurationSec(text))

    /** 语音条时长（秒）：每 4 字 1 秒，夹在 1~60 秒。联系人与「我」的语音同一口径。 */
    fun voiceDurationSec(text: String): Int = (text.length / 4).coerceIn(1, 60)

    /**
     * 「我」发出的位置消息（＋面板「位置」→ 已规划地点列表，2026-12-29）：落 [定位] 消息
     * （targetName = 地点名，note = 地点描述），与 AI 的 [定位] 行同类型——气泡可点回微信
     * 地图（wxLocationBubbleJump），拼进模型历史也是同一行格式（[定位] 地点|描述）。
     */
    fun userLocationMessage(id: String, placeName: String, note: String, createdAtMillis: Long): WxMessage =
        WxMessage(
            id = id,
            senderId = WX_ME,
            type = WX_MSG_LOCATION,
            targetName = placeName.trim(),
            note = note.trim(),
            createdAtMillis = createdAtMillis,
        )

    /**
     * The phone with the message [messageId] of the window [chatId] saying [text] instead.
     * [inner] rewrites the withheld thought too; null leaves it alone, blank clears it.
     */
    fun editedMessage(
        data: WechatData,
        chatId: String,
        messageId: String,
        text: String,
        inner: String? = null,
        /** 道具连发合并时同步更新 act 的次数（`prop:戳一戳:3`）；null = 不动。 */
        act: String? = null,
    ): WechatData = data.copy(
        chats = data.chats.map { chat ->
            if (chat.id != chatId) chat else chat.copy(messages = chat.messages.map {
                if (it.id != messageId) it else it.copy(
                    text = text,
                    inner = inner ?: it.inner,
                    act = act ?: it.act,
                )
            })
        },
    )

    /**
     * The phone without the message [messageId] of the window [chatId]. A story floor that had
     * produced it no longer lists it, so the floor counts as read and does not bring it back.
     */
    fun deletedMessage(data: WechatData, chatId: String, messageId: String): WechatData = data.copy(
        chats = data.chats.map { chat ->
            if (chat.id != chatId) chat else chat.copy(messages = chat.messages.filterNot { it.id == messageId })
        },
        storyImports = data.storyImports.map { it.copy(messageIds = it.messageIds - messageId) },
    )

    // ----------------------------------------------------------------------
    // 视频通话（docs/WECHAT_VIDEO_CALL_DESIGN.md）：通话消息 / 来电 / 帧的文档变换（纯函数）
    // ----------------------------------------------------------------------

    /**
     * 普通私聊回复里写了 `[视频来电]` 时是否该置待处理来电：单聊窗口 + 档位支持通话
     * （文字版 / 生图版；视频版没有通话，群聊不支持通话）。通话轮次的通话规则明确禁止
     * 写这一行，调用方也不会把通话轮次交到这里。
     */
    fun acceptsIncomingCall(
        chat: WxChat,
        mediaTier: String,
        lines: List<WechatReplyParser.ParsedLine>,
    ): Boolean = chat.type == WX_CHAT_SINGLE &&
        tierSupportsCall(mediaTier) &&
        lines.any { it.action == WX_ACTION_VIDEO_CALL }

    /**
     * 正文来了 `[视频来电]`：[call] 落 [WechatData.pendingVideoCall]。同一时间至多一条，
     * 新来电顶替旧来电——被顶替的旧来电在它的私聊里落一条「未接来电」系统记录
     * （[missedText]，不带 callId：无内容可看，不可点击）。
     */
    fun withIncomingCall(data: WechatData, call: WxPendingCall, missedText: String): WechatData {
        if (data.pendingVideoCall?.id == call.id) return data
        val old = data.pendingVideoCall
        val chats = if (old == null) data.chats else data.chats.map { chat ->
            if (chat.type == WX_CHAT_SINGLE && chat.contactId == old.contactId) {
                chat.copy(messages = chat.messages + WxMessage(
                    id = newId(), senderId = "", type = WX_MSG_SYSTEM, text = missedText,
                    createdAtMillis = data.nowMillis,
                ))
            } else {
                chat
            }
        }
        return data.copy(chats = chats, pendingVideoCall = call)
    }

    /** 清掉待处理来电（接听建了通话，或用户拒接）；[missedText] 非空时落「未接来电」记录。 */
    fun withoutPendingCall(data: WechatData, missedText: String = ""): WechatData {
        val old = data.pendingVideoCall ?: return data
        val chats = if (missedText.isEmpty()) data.chats else data.chats.map { chat ->
            if (chat.type == WX_CHAT_SINGLE && chat.contactId == old.contactId) {
                chat.copy(messages = chat.messages + WxMessage(
                    id = newId(), senderId = "", type = WX_MSG_SYSTEM, text = missedText,
                    createdAtMillis = data.nowMillis,
                ))
            } else {
                chat
            }
        }
        return data.copy(chats = chats, pendingVideoCall = null)
    }

    /**
     * AI 显式声明的帧生成完（或失败）后落库：带 [callId] 的 image 消息追加进私聊
     * （通话页渲染成背景而非气泡，私聊列表过滤通话内容消息）；时间不早于窗口已有消息
     * （帧生成落在台词之后）。[xrayPrompt] = AI 在画面行里写的透视提示词（非空时记在
     * 帧消息上，历史注入里原样带回给模型）。
     */
    fun withCallFrame(
        data: WechatData,
        chatId: String,
        callId: String,
        prompt: String,
        declare: String,
        path: String,
        format: String,
        error: String,
        status: String,
        xrayPrompt: String? = null,
    ): WechatData {
        val chat = data.chat(chatId) ?: return data
        val createdAt = maxOf(data.nowMillis, chat.messages.maxOfOrNull { it.createdAtMillis } ?: 0L)
        val frame = WxMessage(
            id = newId(),
            senderId = chat.contactId,
            senderName = data.contact(chat.contactId)?.displayName().orEmpty(),
            type = WX_MSG_IMAGE,
            // 帧消息的 text 与普通图片消息同构（原始 tag），declare 存中文简述：formatHistory
            // 与预设模式楼层还原照常工作。
            text = WechatReplyParser.mediaTag(WX_MSG_IMAGE, prompt),
            declare = declare,
            mediaStatus = status,
            mediaPath = path,
            mediaFormat = format.ifBlank { "png" },
            mediaError = error,
            createdAtMillis = createdAt,
            fromAi = true,
            callId = callId,
            xrayPrompt = xrayPrompt.orEmpty(),
        )
        return data.copy(chats = data.chats.map {
            if (it.id != chatId) it else it.copy(messages = it.messages + frame)
        })
    }

    /**
     * 一帧落定（声明帧或兜底续帧）：更新 [WxVideoCall.lastFramePath]，并把路径追加进
     * [WxVideoCall.framePaths]（按完成先后），供通话页左右滑动回看。兜底续帧仍不落消息、
     * 不进上下文；这里只是让用户能看到它。[xrayPath] 非空 = 这帧的透视同时完成
     * （2026-12-21 通话三期）：[WxVideoCall.xrayFramePaths] 追加同位元素，保持两列平行
     * （无透视的帧占位空串）。
     */
    fun withCallLastFrame(data: WechatData, callId: String, path: String, xrayPath: String? = null): WechatData =
        data.copy(
            videoCalls = data.videoCalls.map {
                if (it.id != callId) it
                else it.copy(
                    lastFramePath = path,
                    framePaths = it.framePaths + path,
                    xrayFramePaths = it.xrayFramePaths + xrayPath.orEmpty(),
                )
            },
        )

    /**
     * 某帧的透视图生成完（2026-12-21 通话三期）：把路径写进 [WxVideoCall.xrayFramePaths]
     * 的最后一格（主帧落定时已占位空串，透视串行生成在后）。两列长度不齐（旧数据）先补齐。
     */
    fun withCallXrayFrame(data: WechatData, callId: String, xrayPath: String): WechatData = data.copy(
        videoCalls = data.videoCalls.map {
            if (it.id != callId) it
            else {
                val xrays = it.xrayFramePaths.toMutableList()
                while (xrays.size < it.framePaths.size) xrays += ""
                if (xrays.isNotEmpty()) xrays[xrays.size - 1] = xrayPath
                it.copy(xrayFramePaths = xrays)
            }
        },
    )

    /**
     * 建一场通话（接听瞬间）：[WxVideoCall] 进 [WechatData.videoCalls]，同一条私聊里随后
     * 的通话消息都带它的 id。
     */
    fun withNewCall(data: WechatData, call: WxVideoCall): WechatData = data.copy(
        videoCalls = data.videoCalls + call,
    )

    /**
     * 结束一场通话：起止与时长写回记录，并在私聊里落「通话时长 mm:ss」系统记录行
     * （[durationText]，带 callId 可点击进快照页）。通话已不在文档里（异常路径）原样返回。
     *
     * [endedAtMillis] 是记录行在故事时间线上的时刻（调用方给：= 手机当前时钟，普通消息同一
     * 来源），[durationSec] 是真实通话秒数——两者独立：时长是给人看的秒表数字，不参与时钟
     * 推导（早先按 `endedAt - startedAt` 反推，会把故事时间差当成通话时长，已废）。
     */
    fun withEndedCall(
        data: WechatData,
        callId: String,
        endedAtMillis: Long,
        durationText: String,
        durationSec: Int,
    ): WechatData {
        val call = data.videoCalls.firstOrNull { it.id == callId } ?: return data
        // 幂等：该通话已有「通话时长」系统记录就不重复追加（挂断时内存先乐观落一条、
        // 随后异步落盘可能对同一场通话再跑一次 transform——2026-12-22）。
        val hasRecord = data.chats.any { chat ->
            chat.type == WX_CHAT_SINGLE && chat.contactId == call.contactId &&
                chat.messages.any { it.callId == callId && it.type == WX_MSG_SYSTEM }
        }
        val record = WxMessage(
            id = newId(), senderId = "", type = WX_MSG_SYSTEM, text = durationText,
            createdAtMillis = maxOf(endedAtMillis, call.startedAtMillis), callId = callId,
        )
        return data.copy(
            videoCalls = data.videoCalls.map {
                if (it.id != callId) it else it.copy(endedAtMillis = endedAtMillis, durationSec = durationSec)
            },
            chats = if (hasRecord) data.chats else data.chats.map {
                if (it.type == WX_CHAT_SINGLE && it.contactId == call.contactId) {
                    it.copy(messages = it.messages + record)
                } else {
                    it
                }
            },
        )
    }

    private fun newId(): String = "wx-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"

    /**
     * 进程被杀的通话收尾：通话进行中 app 进程直接被杀，挂断回执（「通话时长」记录行，
     * [withEndedCall]）没机会写，而通话内容只在通话页 / 快照显示（普通私聊列表把带 callId
     * 的消息过滤掉）——重启后私聊只剩一个红点，整场通话没有入口。绑定会话读档时跑这里：
     * `endedAtMillis == 0`（从未正常结束）的通话按「已结束」收尾，落一条可点击的记录行
     * （→ 快照页，帧与台词都在）。
     *
     * 时长按手机时钟上这场通话最后一条消息的时刻兜底算（真实流逝的秒数已随进程丢失）；
     * 一条消息都没有（接通即被杀）落 00:00。已有记录行的通话不动（防重跑重复落）。
     */
    fun closeStaleCalls(data: WechatData, durationText: (Int) -> String): WechatData {
        val stale = data.videoCalls.filter { it.endedAtMillis == 0L }
        if (stale.isEmpty()) return data
        var out = data
        for (call in stale) {
            val chat = out.chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == call.contactId }
            val callMessages = chat?.messages?.filter { it.callId == call.id }.orEmpty()
            if (callMessages.any { it.type == WX_MSG_SYSTEM }) continue
            val lastActivity = callMessages.maxOfOrNull { it.createdAtMillis } ?: 0L
            val endedAt = maxOf(call.startedAtMillis, lastActivity)
            val durationSec = ((endedAt - call.startedAtMillis).coerceAtLeast(0L) / 1000L).toInt()
            out = withEndedCall(out, call.id, endedAtMillis = endedAt, durationText = durationText(durationSec), durationSec = durationSec)
        }
        return out
    }

    /** Text/media segmentation of one reply line. */
    private sealed class MediaSegment {
        data class Text(val value: String) : MediaSegment()
        /** [declare] is the Chinese summary written right in front of the tag, when there is one. */
        data class Tag(val originalTag: String, val isVideo: Boolean, val declare: String) : MediaSegment()
    }

    /** 画面/declare 结构方括号标签：不算动作段（媒体扫描照常处理）。 */
    private val STRUCTURAL_SQUARE_TAG =
        Regex("""^\[/?(?:image|img|video|img_Declare|video_Declare|pic_Declare)]$""", RegexOption.IGNORE_CASE)

    /**
     * 台词里的动作中括号段 `[动作/神态]`（通话新格式，一行可有多个、夹在语气段之间）：
     * 按方括号配对找出所有非结构标签区间（包住嵌套，如 `[想发[image]又算了]` 整体算一个
     * 动作段）；媒体标签扫描跳过这些区间，动作文字里的方括号不会被当成媒体标签（2026-12-22）。
     */
    private fun actionBracketSpans(text: String): List<IntRange> {
        val spans = mutableListOf<IntRange>()
        var i = 0
        while (i < text.length) {
            if (text[i] != '[') {
                i++
                continue
            }
            var depth = 0
            var j = i
            while (j < text.length) {
                when (text[j]) {
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) break
                    }
                }
                j++
            }
            if (j >= text.length) {
                i++
                continue
            }
            val bracket = text.substring(i, j + 1)
            if (!STRUCTURAL_SQUARE_TAG.matches(bracket)) spans += i..j
            i = j + 1
        }
        return spans
    }

    private fun splitMediaSegments(text: String): List<MediaSegment> {
        val actionSpans = actionBracketSpans(text)
        val tags = MediaTagScanner.scanMediaTagsMulti(
            text,
            listOf(DEFAULT_MEDIA_TAG_REGEX, DEFAULT_MEDIA_VIDEO_TAG_REGEX),
        ).filter { tag -> actionSpans.none { tag.matchIndex in it } }.sortedBy { it.matchIndex }
        if (tags.isEmpty()) {
            return if (text.isBlank()) emptyList() else listOf(MediaSegment.Text(text.trim()))
        }
        val out = mutableListOf<MediaSegment>()
        var cursor = 0
        for (tag in tags) {
            // The declare block belongs to the picture, not to the words before it.
            val from = MediaTagScanner.declareSpanBefore(text, tag.matchIndex)?.range?.first ?: tag.matchIndex
            val before = text.substring(cursor, from).trim()
            if (before.isNotEmpty()) out += MediaSegment.Text(before)
            val isVideo = tag.originalTag.startsWith("[video]", ignoreCase = true)
            out += MediaSegment.Tag(tag.originalTag, isVideo, tag.declare.orEmpty())
            cursor = tag.matchIndex + tag.originalTag.length
        }
        val tail = text.substring(cursor).trim()
        if (tail.isNotEmpty()) out += MediaSegment.Text(tail)
        return out
    }
}
