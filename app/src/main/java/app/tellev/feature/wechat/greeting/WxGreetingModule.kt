package app.tellev.feature.wechat.greeting

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.WorldBook
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatGreetingOps
import app.tellev.core.wechat.WechatNearbyKnock
import app.tellev.core.wechat.WechatPromptSlot
import app.tellev.core.wechat.promptText
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WX_MSG_TEXT
import app.tellev.feature.wechat.WxModuleHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 打招呼闭环模块（M5；设计纪要 §5 / §8 / §16 / §17.2）。
 * 负责：半临时会话（不进 chats、不挂角标，读 SINGLE 档位文本作底）、加好友裁决
 * （同意 / 婉拒 / 拒绝，解析失败重试一次仍失败按婉拒）、转正建档、印象标签、主动敲门
 * （[WechatNearbyKnock] 的实现）。AI 调用一律走 [WxModuleHost.comms] 的 `runModuleGeneration`；
 * 落库变换与解析都是 [WechatGreetingOps] 的纯函数，本类只串流程与报错。
 */
internal class WxGreetingModule(private val host: WxModuleHost) {

    /** 一次生成 / 裁决进行中（防重入；UI 按它禁用发送按钮）。 */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    /** 最近一次被拒的说明（输入栏上方的说明行；空 = 没有被拒中）。 */
    private val _friendDenied = MutableStateFlow<String?>(null)
    val friendDenied: StateFlow<String?> = _friendDenied

    /** 一次性提示（已加为好友等）；UI 弹层确认后 [clearNotice]。 */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice

    /** 用户点掉一次性提示。 */
    fun clearNotice() { _notice.value = null }

    // ----------------------------------------------------------------------
    // 临时会话
    // ----------------------------------------------------------------------

    /** 在临时会话里发一条消息并取回复（文字 / 语音 / 图片都转成对应的流格式）。 */
    fun sendGreetingMessage(personId: String, text: String) {
        if (text.isBlank() || _busy.value) return
        _busy.value = true
        host.scope.launch {
            try {
                val snapshot = host.data.value
                if (!snapshot.timeSynced) {
                    host.reportError(UiStrings.get(S.wx_error_time_not_synced))
                    return@launch
                }
                val person = snapshot.nearbyPeople.firstOrNull { it.id == personId }
                if (person == null || person.promotedContactId != null) return@launch
                if (snapshot.greetingChats.firstOrNull { it.personId == personId }?.ended == true) return@launch
                val now = snapshot.nowMillis
                val segmentKey = WechatTimeFormat.nearbySegmentKey(now)
                val userMessage = WechatGreetingOps.greetingMessage(
                    personId, senderIsMe = true, text = text, type = WX_MSG_TEXT, nowMillis = now,
                )
                if (!host.updatePhone { WechatGreetingOps.withUserGreetingMessage(it, personId, userMessage, segmentKey) }) {
                    return@launch
                }
                // 用户重新开口 = 被拒说明行翻篇。
                _friendDenied.value = null
                val current = host.data.value
                val chat = current.greetingChats.firstOrNull { it.personId == personId }
                val prompt = WechatGreetingOps.buildGreetingPrompt(
                    settingsSingleText = host.settingsStore.load().promptText(WechatPromptSlot.SINGLE),
                    person = person,
                    profileText = profileTextOf(current, person),
                    placeName = placeNameOf(current, person),
                    data = current,
                    nowMillis = now,
                    chat = chat,
                )
                val generated = host.comms.runModuleGeneration(
                    prompt,
                    WechatGreetingOps.greetingUserTurn(text, current.userInfo.nickname.ifBlank { "User" }, person.name),
                )
                if (!generated.ok) {
                    host.reportError(generated.error)
                    return@launch
                }
                val turn = WechatGreetingOps.parseGreetingTurn(generated.text, personId, now)
                if (turn.messages.isEmpty()) {
                    host.reportError(UiStrings.get(S.wx_error_parse_failed))
                    return@launch
                }
                host.updatePhone { WechatGreetingOps.applyGreetingTurn(it, personId, turn, segmentKey) }
            } finally {
                _busy.value = false
            }
        }
    }

    // ----------------------------------------------------------------------
    // 加好友裁决
    // ----------------------------------------------------------------------

    /** 发起「加好友」请求（可带验证语），AI 裁决同意 / 婉拒 / 拒绝；同意则转正建档。 */
    fun requestFriend(personId: String, verifyText: String) {
        if (_busy.value) return
        _busy.value = true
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
                if (!WechatGreetingOps.canRequestAgain(person, segmentKey)) {
                    host.reportError(
                        if (person.rejectedCount >= WechatGreetingOps.MAX_REJECTS) {
                            UiStrings.get(S.wx_hi_reject_max_note)
                        } else {
                            UiStrings.get(S.wx_hi_reject_cool_note)
                        },
                    )
                    return@launch
                }
                val chat = snapshot.greetingChats.firstOrNull { it.personId == personId }
                val prompt = WechatGreetingOps.buildFriendRequestPrompt(
                    person = person,
                    profileText = profileTextOf(snapshot, person),
                    verifyText = verifyText,
                    placeName = placeNameOf(snapshot, person),
                    data = snapshot,
                    nowMillis = snapshot.nowMillis,
                    chat = chat,
                    jailbreakText = host.settingsStore.load().promptText(WechatPromptSlot.JAILBREAK),
                )
                val userTurn = WechatGreetingOps.friendRequestUserTurn(
                    verifyText, snapshot.userInfo.nickname.ifBlank { "User" }, person.name,
                )
                var lastReply = ""
                val outcome = WechatGreetingOps.friendVerdictWithRetry { attempt ->
                    // 原样重发同一请求（纪要 §16）。
                    val generated = host.comms.runModuleGeneration(prompt, userTurn)
                    if (generated.ok) lastReply = generated.text
                    WechatGreetingOps.VerdictAttempt(
                        if (generated.ok) generated.text else null,
                        generated.error,
                    )
                }
                if (outcome.verdict == null) {
                    // 仍失败：按婉拒兜底并提示，不吞掉。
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
                _busy.value = false
            }
        }
    }

    /** 同意：可能附带的一句回复照常解析进临时会话，然后整段转正。 */
    private suspend fun applyFriendAgree(personId: String, reply: String, reason: String) {
        val snapshot = host.data.value
        val turn = WechatGreetingOps.parseGreetingTurn(reply, personId, snapshot.nowMillis)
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
    }

    // ----------------------------------------------------------------------
    // AI 开场白
    // ----------------------------------------------------------------------

    /** 「AI 帮我想开场白」：读档案 / 心情 / 近况 / 地点生成 2~3 条，回调给出（失败给空表并报错）。 */
    fun aiOpeners(personId: String, onLoaded: (List<String>) -> Unit) {
        if (_busy.value) {
            onLoaded(emptyList())
            return
        }
        _busy.value = true
        host.scope.launch {
            try {
                val snapshot = host.data.value
                if (!snapshot.timeSynced) {
                    host.reportError(UiStrings.get(S.wx_error_time_not_synced))
                    onLoaded(emptyList())
                    return@launch
                }
                val person = snapshot.nearbyPeople.firstOrNull { it.id == personId }
                if (person == null) {
                    onLoaded(emptyList())
                    return@launch
                }
                val prompt = WechatGreetingOps.buildOpenerPrompt(
                    person = person,
                    profileText = profileTextOf(snapshot, person),
                    placeName = placeNameOf(snapshot, person),
                    data = snapshot,
                    nowMillis = snapshot.nowMillis,
                )
                val generated = host.comms.runModuleGeneration(prompt, WechatGreetingOps.OPENER_USER_TURN)
                if (!generated.ok) {
                    host.reportError(generated.error)
                    onLoaded(emptyList())
                    return@launch
                }
                val openers = WechatGreetingOps.parseOpeners(generated.text)
                if (openers.isEmpty()) host.reportError(UiStrings.get(S.wx_error_parse_failed))
                onLoaded(openers.take(3))
            } finally {
                _busy.value = false
            }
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
        data.map?.places?.firstOrNull { it.id == person.placeId }?.displayName.orEmpty()
}
