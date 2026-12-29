package app.tellev.feature.wechat.greeting

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.WorldBook
import app.tellev.core.wechat.NearbyChatStore
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatGreetingOps
import app.tellev.core.wechat.WechatNearbyKnock
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WechatPromptSlot
import app.tellev.core.wechat.WechatReplyAssembler
import app.tellev.core.wechat.WxModuleTask
import app.tellev.core.wechat.WxModuleTaskKinds
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.moduleTaskMaterials
import app.tellev.core.wechat.promptText
import app.tellev.core.wechat.slotTier
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_QUOTE
import app.tellev.core.wechat.WX_MSG_REDPACKET
import app.tellev.core.wechat.WX_MSG_TEXT
import app.tellev.core.wechat.WX_MSG_TRANSFER
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WX_MSG_VOICE
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxMessage
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.feature.wechat.WxModuleHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 打招呼闭环模块（M5；设计纪要 §5 / §8 / §16 / §17.2）。
 * 负责：临时会话（进 chats、`nearbyPersonId` 标记；不挂主列表角标，读 SINGLE 档位文本作底）、加好友裁决
 * （同意 / 婉拒 / 拒绝，解析失败重试一次仍失败按婉拒）、转正建档、印象标签、主动敲门
 * （[WechatNearbyKnock] 的实现）。AI 调用一律走 [WxModuleHost.comms] 的 `runModuleGeneration`；
 * 落库变换与解析都是 [WechatGreetingOps] 的纯函数，本类只串流程与报错。
 */
internal class WxGreetingModule(private val host: WxModuleHost) {

    /**
     * 一次加好友裁决进行中（防重入）。只管裁决这一条请求：会话里的发送 / 「生成回复」照常可用，
     * 两者互不阻塞（2026-12-25 之前它和回复轮共用一个 busy，回复生成中点加好友会被静默吞掉）。
     * 窗口按它显示转圈。
     */
    private val _friendBusy = MutableStateFlow(false)
    val friendBusy: StateFlow<Boolean> = _friendBusy

    /** 最近一次被拒的说明（输入栏上方的说明行；空 = 没有被拒中）。 */
    private val _friendDenied = MutableStateFlow<String?>(null)
    val friendDenied: StateFlow<String?> = _friendDenied

    /** 一次性提示（已加为好友等）；UI 弹层确认后 [clearNotice]。 */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice

    /** 用户点掉一次性提示。 */
    fun clearNotice() { _notice.value = null }

    /**
     * 进 / 停留在某人的打招呼会话 → 敲门徽章熄灭、已有消息全部算已读（回复按钮数字角标清零）。
     * 会话开着时每来一条新消息都会再调一次，保证生成中的回复落下时直接读掉。
     */
    fun markKnockSeen(personId: String) {
        val chat = NearbyChatStore.view(host.data.value, personId) ?: return
        if (chat.knockSeen && chat.readMessageCount == chat.messages.size) return
        host.scope.launch {
            host.updatePhone { data ->
                val current = NearbyChatStore.view(data, personId) ?: return@updatePhone data
                NearbyChatStore.put(
                    data,
                    current.copy(knockSeen = true, readMessageCount = current.messages.size),
                )
            }
        }
    }

    // ----------------------------------------------------------------------
    // 临时会话
    // ----------------------------------------------------------------------

    /**
     * 在临时会话里发一条消息（文字 / 语音 / 图片 / 视频，[quote] 非空 = 引用该条发出引用消息）。
     * 与正式聊天同口径：**只落库不调 API**——生成中也能继续发，攒够后点「生成回复」一轮取回
     * （[generateGreetingReply]）。生成中忙态由回复轮管理，这里不占。
     */
    fun sendGreetingMessage(personId: String, text: String, type: String = WX_MSG_TEXT, quote: WxMessage? = null) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val snapshot = host.data.value
        val person = snapshot.nearbyPeople.firstOrNull { it.id == personId } ?: return
        if (person.promotedContactId != null) return
        if (NearbyChatStore.view(snapshot, personId)?.ended == true) return
        if (!snapshot.timeSynced) {
            host.reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        val userMessage = WechatGreetingOps.greetingMessage(
            personId, senderIsMe = true, text = trimmed, type = type, nowMillis = snapshot.nowMillis,
        ).let { base ->
            // 引用名与 WechatReplyAssembler.userMessage 同口径：我的 → 昵称，陌生人 → person.name。
            if (quote == null) base else base.copy(
                type = WX_MSG_QUOTE,
                quoteSenderId = quote.senderId,
                quoteSenderName = if (quote.senderId == WX_ME) snapshot.userInfo.nickname else person.name,
                quoteText = quote.text.trim(),
            )
        }
        host.scope.launch {
            host.updatePhone { data ->
                val segmentKey = WechatTimeFormat.nearbySegmentKey(data.nowMillis)
                WechatGreetingOps.withUserGreetingMessage(data, personId, userMessage, segmentKey)
            }
        }
        // 用户重新开口 = 被拒说明行翻篇。
        _friendDenied.value = null
    }

    /** 「生成回复」：把攒下的待回复消息（可能多条）作为触发语境，让陌生人接一轮。 */
    fun generateGreetingReply(personId: String) {
        runGreetingRound(personId) { it }
    }

    /**
     * 「重新生成」：删掉 [staleIds]（最近一轮 AI 消息）后重新取一轮。入口由窗口按
     * [WechatPromptKit.lastReplyIds] 口径控制——该轮之前没有「我」的消息（敲门开场）不出现。
     */
    fun regenerateGreetingReply(personId: String, staleIds: List<String>, chatId: String) {
        if (staleIds.isEmpty()) return
        runGreetingRound(personId) { data ->
            var next = data
            for (id in staleIds) {
                if (next.chat(chatId)?.messages?.any { msg -> msg.id == id } == true) {
                    next = WechatReplyAssembler.deletedMessage(next, chatId, id)
                }
            }
            next
        }
    }

    /**
     * 临时会话的一轮回复（忙态 / 计时 / 停止复用宿主回复管线）：[mutate] 在请求前改档
     * （重新生成 = 删掉旧一轮），触发语境 = 攒下的全部待回复消息（[pendingTurnText]）。
     */
    private fun runGreetingRound(personId: String, mutate: (WechatData) -> WechatData) {
        val snapshot = host.data.value
        val person = snapshot.nearbyPeople.firstOrNull { it.id == personId } ?: return
        if (person.promotedContactId != null) return
        val chat = NearbyChatStore.chat(snapshot, personId)
        if (NearbyChatStore.view(snapshot, personId)?.ended == true) return
        if (!snapshot.timeSynced) {
            host.reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        val turnText = pendingTurnText(chat)
        // 忙态 / 停止 / 话题卡的 key 用会话 id：窗口按 chat.id 读这些状态，临时会话 id 被占用时
        // 会生成 `wxc-xxxx`，与 personId 不同——此前按 personId 记，窗口的转圈 / 停止 / 话题卡全部错位。
        val roundKey = chat?.id ?: personId
        val startedAt = host.beginReplyRound(roundKey) ?: return
        val job = host.scope.launch {
            var success = false
            var boundSessionId: String? = null
            try {
                val sessionId = host.sessionId.value
                boundSessionId = sessionId
                if (sessionId == null || !host.updatePhone(mutate)) return@launch
                // 配图后台生成：每张落地回刷页面数据（与正式聊天 onMediaSettled 等价，2026-12-25 五期）。
                val result = host.comms.replyToNearbyChat(
                    sessionId, personId, turnText,
                    mediaScope = host.scope,
                    onMediaSettled = { host.refreshPhoneData(sessionId) },
                )
                success = result.ok
                if (result.ok) {
                    // 话题卡：回复顺带 3 条下一句（骨架按开关解析，关着 = 空表清空）。
                    host.publishChatTopics(roundKey, result.topicCards)
                } else {
                    host.reportError(result.error)
                }
            } finally {
                host.endReplyRound(roundKey, startedAt, success)
                // 每轮结束（成功 / 失败 / 取消）都重读存档回写页面数据：落库的新消息不再
                // 要退出重进才出现（2026-12-25 五期，同正式聊天 runReply 收尾）。
                // 取消时协程已不在激活态，suspend 调用要挂 NonCancellable 才能跑完。
                withContext(kotlinx.coroutines.NonCancellable) {
                    host.refreshPhoneData(boundSessionId)
                }
            }
        }
        host.trackReplyJob(roundKey, job)
    }

    /**
     * 待回复消息的触发语境：与正式聊天同口径（[WechatPromptKit.latestPrivateUserMessages]，即
     * 上一轮 AI 回复之后我发的全部普通消息，视频通话行不算），一条一行——文字 / 语音带内容，
     * 红包 / 转账等动作消息只提醒（内容已在历史里）；引用消息带上被引用内容。
     * 空表（纯续聊）退回「（继续聊）」。
     */
    private fun pendingTurnText(chat: WxChat?): String {
        val pending = chat?.let { WechatPromptKit.latestPrivateUserMessages(it) }.orEmpty()
        if (pending.isEmpty()) return "（继续聊）"
        return pending.joinToString("\n") { msg ->
            when (msg.type) {
                WX_MSG_TEXT, WX_MSG_VOICE -> msg.text
                WX_MSG_QUOTE -> "（引用「${msg.quoteSenderName}: ${msg.quoteText}」）${msg.text}"
                WX_MSG_REDPACKET -> "（我发了一个红包）"
                WX_MSG_TRANSFER -> "（我发了一笔转账）"
                WX_MSG_IMAGE -> "（我发了一张图片）"
                WX_MSG_VIDEO -> "（我发了一段视频）"
                else -> "（我发了一条消息）"
            }
        }
    }

    // ----------------------------------------------------------------------
    // 加好友裁决
    // ----------------------------------------------------------------------

    /** 发起「加好友」请求（可带验证语），AI 裁决同意 / 婉拒 / 拒绝；同意则转正建档。 */
    fun requestFriend(personId: String, verifyText: String) {
        if (_friendBusy.value) return
        _friendBusy.value = true
        host.scope.launch {
            try {
                val snapshot = host.data.value
                if (!snapshot.timeSynced) {
                    host.reportError(UiStrings.get(S.wx_error_time_not_synced))
                    return@launch
                }
                val person = snapshot.nearbyPeople.firstOrNull { it.id == personId }
                if (person == null || person.promotedContactId != null) return@launch
                val segmentKey = WechatTimeFormat.nearbySegmentKey(snapshot.nowMillis)
                val sessionId = host.sessionId.value
                val settings = host.settingsStore.load()
                val mediaTier = settings.slotTier(WechatPromptSlot.SINGLE)
                // 裁决材料（ME）：先采再拼——prompt 要把「申请人是谁」写进 materials 段。
                val ctx = sessionId?.let {
                    runCatching {
                        host.comms.collectModuleContext(it, snapshot, moduleTaskMaterials(WxModuleTaskKinds.VERDICT), WxModuleTaskKinds.VERDICT)
                    }.getOrNull()
                } ?: app.tellev.core.wechat.WxModuleContext()
                val prompt = WechatGreetingOps.buildFriendRequestPrompt(
                    person = person,
                    profileText = profileTextOf(snapshot, person),
                    verifyText = verifyText,
                    placeName = placeNameOf(snapshot, person),
                    data = snapshot,
                    nowMillis = snapshot.nowMillis,
                    historyText = WechatGreetingOps.nearbyHistoryText(
                        snapshot, NearbyChatStore.chat(snapshot, personId), person.name,
                        settings.historyMessageLimit, mediaTier, settings.effectiveMediaPromptFullCount,
                    ),
                    jailbreakText = settings.promptText(WechatPromptSlot.JAILBREAK),
                    settingsFriendRequestText = settings.promptText(WechatPromptSlot.FRIEND_REQUEST),
                    myIdentity = ctx.me,
                )
                val userTurn = WechatGreetingOps.friendRequestUserTurn(
                    verifyText, snapshot.userInfo.nickname.ifBlank { "User" }, person.name,
                )
                // V2 §2.2：裁决走通用 runModuleTask（kind=verdict，跟随强力破限开关）。
                val task = WxModuleTask(
                    kind = WxModuleTaskKinds.VERDICT,
                    prompt = prompt,
                    userTurn = userTurn,
                    context = ctx,
                    validate = { WechatGreetingOps.parseFriendVerdict(it) != null },
                )
                var lastReply = ""
                val outcome = WechatGreetingOps.friendVerdictWithRetry { attempt ->
                    // 原样重发同一请求（纪要 §16）。
                    val generated = if (sessionId != null) {
                        host.comms.runModuleTask(sessionId, snapshot, task)
                    } else {
                        host.comms.runModuleGeneration(prompt.joined(), userTurn)
                    }
                    if (generated.ok) lastReply = generated.text
                    WechatGreetingOps.VerdictAttempt(
                        if (generated.ok) generated.text else null,
                        generated.error,
                    )
                }
                if (outcome.verdict == null) {
                    if (lastReply.isBlank()) {
                        // 两次都是请求本身失败（接口异常）：不算被拒、不落冷却，报错后可立即重试。
                        host.reportError(outcome.lastError ?: UiStrings.get(S.wx_error_parse_failed))
                        return@launch
                    }
                    // AI 有回话但解析不出协议：按婉拒兜底并提示，不吞掉。
                    host.updatePhone {
                        WechatGreetingOps.withFriendReject(it, personId, segmentKey)
                    }
                    host.reportError(outcome.lastError ?: UiStrings.get(S.wx_error_parse_failed))
                    _friendDenied.value = UiStrings.get(S.wx_hi_rejected_note)
                    return@launch
                }
                // 请求本身计入（无论结果）；同意的转正在 applyFriendAgree 里一起做。
                host.updatePhone { WechatGreetingOps.withFriendRequestCounted(it, personId) }
                when (val verdict = outcome.verdict!!) {
                    is WechatGreetingOps.FriendVerdict.Agree -> applyFriendAgree(personId, lastReply, verdict.reason)
                    is WechatGreetingOps.FriendVerdict.PoliteReject -> applyFriendReject(personId, segmentKey, verdict.reason)
                    is WechatGreetingOps.FriendVerdict.Reject -> applyFriendReject(personId, segmentKey, verdict.reason)
                }
            } finally {
                _friendBusy.value = false
            }
        }
    }

    /** 同意：可能附带的一句回复照常解析进临时会话，然后整段转正。 */
    private suspend fun applyFriendAgree(personId: String, reply: String, reason: String) {
        val snapshot = host.data.value
        val turn = WechatGreetingOps.parseGreetingTurn(
            reply,
            chat = snapshot.chats.firstOrNull { it.nearbyPersonId == personId }
                ?: WxChat(id = personId, type = WX_CHAT_SINGLE, contactId = personId, nearbyPersonId = personId),
            data = snapshot,
            personId = personId,
            nowMillis = snapshot.nowMillis,
            mediaTier = host.settingsStore.load().slotTier(WechatPromptSlot.SINGLE),
        )
        val segmentKey = WechatTimeFormat.nearbySegmentKey(snapshot.nowMillis)
        host.updatePhone { data ->
            val afterTurn = WechatGreetingOps.applyGreetingTurn(data, personId, turn, segmentKey)
            WechatGreetingOps.promoteToContact(afterTurn, personId, snapshot.nowMillis)
        }
        _friendDenied.value = null
        _notice.value = if (reason.isBlank()) {
            UiStrings.get(S.wx_hi_promoted_text_no_reason)
        } else {
            UiStrings.get(S.wx_hi_promoted_text, reason)
        }
    }

    /** 婉拒 / 拒绝：理由落进打招呼会话、计数与冷却记档、person 保留。 */
    private suspend fun applyFriendReject(personId: String, segmentKey: String, reason: String) {
        host.updatePhone { data ->
            val counted = WechatGreetingOps.withFriendReject(data, personId, segmentKey)
            WechatGreetingOps.withRejectMessage(counted, personId, reason, data.nowMillis)
        }
        _friendDenied.value = reason.ifBlank { UiStrings.get(S.wx_hi_rejected_note) }
        // 「通过 / 拒绝都要有通知」：拒绝也弹一次结果层，不只留一行灰字。
        _notice.value = if (reason.isBlank()) {
            UiStrings.get(S.wx_hi_reject_notice_no_reason)
        } else {
            UiStrings.get(S.wx_hi_reject_notice, reason)
        }
    }

    /** AI 主动加好友：用户同意 → 原地转正（与用户发起后同意同一条路径）。 */
    fun acceptIncomingFriendRequest(personId: String) {
        host.scope.launch {
            val now = host.data.value.nowMillis
            host.updatePhone { data ->
                val chat = NearbyChatStore.view(data, personId)
                val cleared = if (chat == null) data else NearbyChatStore.put(
                    data,
                    chat.copy(
                        pendingFriendRequest = false,
                        friendRequestReason = "",
                        friendRequestSettled = true,
                    ),
                )
                WechatGreetingOps.promoteToContact(cleared, personId, now)
            }
            _notice.value = UiStrings.get(S.wx_hi_promoted_text_no_reason)
        }
    }

    /** AI 主动加好友：用户婉拒 → 清挂起并标记已处理（之后对方不再提）。 */
    fun rejectIncomingFriendRequest(personId: String) {
        host.scope.launch {
            host.updatePhone { data ->
                val chat = NearbyChatStore.view(data, personId) ?: return@updatePhone data
                NearbyChatStore.put(
                    data,
                    chat.copy(
                        pendingFriendRequest = false,
                        friendRequestReason = "",
                        friendRequestSettled = true,
                    ),
                )
            }
            _friendDenied.value = UiStrings.get(S.wx_hi_incoming_declined_note)
        }
    }

    // ----------------------------------------------------------------------
    // 档案与位置
    // ----------------------------------------------------------------------

    /**
     * 档案文本：世界书角色实时读条目内容（条目被改跟着变）；其余用生成时就落好的结构化档案，
     * 不让 AI 现编。
     */
    private suspend fun profileTextOf(data: WechatData, person: app.tellev.core.wechat.WxNearbyPerson): String {
        val ref = person.worldBookRef
        if (person.source == "worldbook" && ref != null) {
            val book: WorldBook? = runCatching { host.dataStore.readWorldBook(ref.bookId) }.getOrNull()
            val entry = book?.entries?.firstOrNull { it.id == ref.entryId }
            if (entry != null && entry.content.isNotBlank()) return entry.content
        }
        return WechatGreetingOps.profileText(person)
    }

    /** 对方此刻所在地点的显示名（用户改名优先；没有位置时为空）。 */
    private fun placeNameOf(data: WechatData, person: app.tellev.core.wechat.WxNearbyPerson): String =
        person.placeName
}
