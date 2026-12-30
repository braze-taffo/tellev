package app.tellev.feature.wechat

import app.tellev.core.plugin.builtin.LibraryChoices
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import app.tellev.feature.wechat.feed.WxFeedModule
import app.tellev.feature.wechat.greeting.WxGreetingModule
import app.tellev.feature.wechat.map.WxMapModule
import app.tellev.feature.wechat.nearby.WxNearbyModule
import app.tellev.core.security.SecretStore
import app.tellev.core.tts.TtsAudioPlayer
import app.tellev.core.tts.TtsPlayPhase
import app.tellev.core.tts.TtsRuntime
import app.tellev.core.tts.TtsTextCleaner
import app.tellev.core.storage.StDataStore
import app.tellev.core.model.ChatMessage
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.media.MediaRecord
import app.tellev.core.model.MessageRole
import app.tellev.core.wechat.WechatComms
import app.tellev.core.wechat.WechatMediaFiles
import app.tellev.core.wechat.WechatContactInherit
import app.tellev.core.wechat.WechatDataCleanup
import app.tellev.core.wechat.WechatMediaLibrary
import app.tellev.core.wechat.WechatMomentsOps
import app.tellev.core.wechat.WechatProxySendOps
import app.tellev.core.wechat.WechatRelationshipOps
import app.tellev.core.wechat.WechatWalletOps
import app.tellev.core.wechat.WxRelationship
import app.tellev.core.wechat.WechatSessionSettings
import app.tellev.core.wechat.WechatStoryBridge
import app.tellev.core.wechat.WX_TIME_UNSYNCED
import app.tellev.core.wechat.wxTimeKnown
import app.tellev.core.wechat.WxCallProps
import app.tellev.core.wechat.WX_CALL_ACT_CAM_FRONT
import app.tellev.core.wechat.WX_CALL_ACT_CAM_REAR
import app.tellev.core.wechat.WX_CALL_ACT_COVER_OFF
import app.tellev.core.wechat.WX_CALL_ACT_COVER_ON
import app.tellev.core.wechat.WX_CALL_ACT_MIC_OFF
import app.tellev.core.wechat.WX_CALL_ACT_MIC_ON
import app.tellev.core.wechat.WX_CALL_ACT_PROP_PREFIX
import app.tellev.core.wechat.WX_CALL_ACT_SCREENSHOT
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_LOCATION
import app.tellev.core.wechat.WX_MSG_QUOTE
import app.tellev.core.wechat.WX_MSG_REDPACKET
import app.tellev.core.wechat.WX_MSG_TRANSFER
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WX_MSG_VOICE
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WX_ACTION_ACCEPTED
import app.tellev.core.wechat.WX_ACTION_CLAIMED
import app.tellev.core.wechat.WX_ACTION_RETURNED
import app.tellev.core.wechat.WX_MEDIA_GENERATING
import app.tellev.core.wechat.WX_MEDIA_PENDING
import app.tellev.core.wechat.WX_MSG_SYSTEM
import app.tellev.core.wechat.WX_CHAT_GROUP
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WechatReplyAssembler
import app.tellev.core.wechat.WxCallAction
import app.tellev.core.wechat.WechatCallActions
import app.tellev.core.wechat.WechatReplyParser
import app.tellev.core.wechat.WX_MSG_TEXT
import app.tellev.core.wechat.WX_CALL_DIRECTION_IN
import app.tellev.core.wechat.WX_CALL_DIRECTION_OUT
import app.tellev.core.wechat.WechatPromptSlot
import app.tellev.core.wechat.tierSupportsCall
import app.tellev.core.wechat.tierCallHasFrames
import app.tellev.core.wechat.slotTier
import app.tellev.core.wechat.WxVideoCall
import app.tellev.core.wechat.WX_REL_AUTO_FLOORS
import app.tellev.core.wechat.WX_REL_TRIGGER_AUTO
import app.tellev.core.wechat.WX_REL_TRIGGER_MANUAL
import app.tellev.core.wechat.WechatActivityOps
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatLocationOps
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.personaDiffersFromPhone
import app.tellev.core.wechat.personaMismatchDismissed
import app.tellev.core.wechat.withPersonaCopied
import app.tellev.core.wechat.withPersonaMismatchDismissed
import app.tellev.core.wechat.withLinkedWorldBookDefaulted
import app.tellev.core.wechat.withoutEmptyStoryFilter
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.ChatSession
import app.tellev.core.model.PresetCategory
import app.tellev.core.model.WorldBookEntry
import app.tellev.core.wechat.WechatSettings
import app.tellev.core.wechat.WechatSettingsStore
import app.tellev.core.wechat.WechatStore
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxMessage
import app.tellev.core.wechat.WxMomentComment
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * ViewModel of the WeChat phone screen. Owns one phone document (per main chat session) and
 * exposes mutations that persist through [WechatStore]. The phone binds to the most recently
 * active chat session so personas/story context follow whichever story the user is playing.
 */
class WechatViewModel(
    // WxModuleHost 的依赖放宽可见性（设计纪要 §18.2）：扩展模块（地图 / 附近的人等）经
    // 宿主接口取用，不新增构造参数。
    override val dataStore: StDataStore,
    override val comms: WechatComms,
    override val settingsStore: WechatSettingsStore,
    override val store: WechatStore,
    private val secretStore: SecretStore,
    /** Tells the story chat about this phone; null where the story bridge is not wired. */
    override val storyBridge: WechatStoryBridge? = null,
    /** The story's world-book token budget right now (null = unknown), for the injection size note. */
    val storyWorldInfoBudget: () -> Int? = { null },
    /**
     * App 级「使用微信」总开关（App 设置里，运行时镜像在 [app.tellev.TellevGraph]）。
     * 关闭时本 ViewModel 停止故事同步；重新打开的上升沿触发一次补读，把关闭期间
     * 正文里产生的楼层解析进来。
     */
    val enabled: StateFlow<Boolean> = MutableStateFlow(true),
    /** TTS 运行时：回复落地后按联系人的「自动生成语音」开关把新语音消息排进合成队列；null = 不预生成。 */
    private val ttsRuntime: TtsRuntime? = null,
    /** TTS 播放器：联系人开了「生成完自动播放」时，自动生成的语音合成完成自动播一次。 */
    private val ttsPlayer: TtsAudioPlayer? = null,
    private val may: (PluginPermission) -> Boolean = { true },
) : ViewModel(), WxModuleHost {

    // One job tree for the active phone. Already queued media can finish in the original
    // phone, but its callbacks only publish if that phone is still visible.
    private fun childScope(parent: CoroutineScope) =
        CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))

    private var phoneScope = childScope(viewModelScope)
    private val moduleClient = PhoneModuleClient(comms, this)
    internal val voiceCaller get() = app.tellev.core.plugin.PluginCallContext(
        comms.actor, Services.AUDIO_TTS, _sessionId.value, comms.upstream?.callChain.orEmpty(), comms.upstream?.callerChain.orEmpty(),
    )
    private fun submit(service: String, action: String, body: JsonObjectBuilder.() -> Unit = {}) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            moduleClient.action(id, service, action, body)
            if (service != Services.WECHAT_CALL) refreshPhone(id)
        }
    }


    private val _data = MutableStateFlow(WechatData())
    override val data: StateFlow<WechatData> = _data

    init {
        // 模块预设路径回退普通路径时的轻提示（V2 §2.2：不静默）走 error snackbar 通道。
        comms.fallbackNotice = { message -> _error.value = message }
        // M1/M2（2026-12-25）：微信侧位置 / 时间变更回写正文最近 AI 楼层（共用一个去抖 Job）。
        comms.locationWriteBack = { sessionId, changes ->
            requestFloorWriteBack(sessionId, time = null, changes = changes)
        }
        comms.clockWriteBack = { sessionId, millis ->
            requestFloorWriteBack(sessionId, time = millis, changes = emptyList())
        }
        // 微信聊天新追加的待规划地名 → 「规划新地点」横幅（2026-12-29，与正文 / 分支同款）。
        comms.newPlacesNotice = { names -> announceLocationResults(names, emptyList()) }
    }

    /** 扩展模块的宿主接线（地图 / 附近的人 / 打招呼 / 同城动态；设计纪要 §18.2）。 */
    override val scope: CoroutineScope get() = viewModelScope
    internal val mapModule by lazy { WxMapModule(this) }
    internal val nearbyModule by lazy { WxNearbyModule(this) }
    internal val greetingModule by lazy { WxGreetingModule(this) }
    internal val feedModule by lazy { WxFeedModule(this) }

    /**
     * The persona the story conversation has picked (passed in by [bindTo]). The phone does
     * NOT read the app live: its user info is its own copy ([WechatData.personaSourceId],
     * [withPersonaCopied]). This only drives the mismatch prompt — when the story switches
     * to another persona or edits the current one, entering 我 asks whether to follow.
     */
    private val _persona = MutableStateFlow<app.tellev.core.model.Persona?>(null)
    val persona: StateFlow<app.tellev.core.model.Persona?> = _persona

    /** Sessions whose incompatible document was already announced (one hint per session). */
    private val incompatibleReported: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Read one phone document as stored — the user info is the phone's own copy. A document
     * that exists but cannot be decoded (older / incompatible schema) reads as an empty phone
     * and is announced once: the user is told to start a new conversation, never dropped out
     * of the app. The stored file is kept as is (writes through [updatePhone] abort).
     */
    private suspend fun readPhone(id: String): WechatData {
        val (data, incompatible) = store.readChecked(id)
        if (incompatible && incompatibleReported.add(id)) {
            reportError(UiStrings.get(S.wx_error_data_incompatible))
        }
        return data
    }

    internal suspend fun refreshPhone(id: String) {
        if (_sessionId.value != id) return
        val version = bindingVersion
        val phone = readPhone(id)
        currentCoroutineContext().ensureActive()
        if (_sessionId.value == id && bindingVersion == version) publishPhone(phone)
    }

    /**
     * 正文身份与微信存档不一致时给出询问：值 = 正文当前选中的身份。进「我」页时检查
     * （[onMePageEntered]）；选择「保持」会把当时的不一致快照记进微信存档
     * （[keepChatPersona]），只要快照原样不变，再进页也不再问。
     *
     * 「不一致」不只是换人（id 不同）：正文身份的名称/描述改了（id 不变），存档里
     * 拷贝的那份也就过期了，同样要问；微信里手改过的昵称/描述也视为不一致。
     */
    private val _personaMismatch = MutableStateFlow<app.tellev.core.model.Persona?>(null)
    val personaMismatch: StateFlow<app.tellev.core.model.Persona?> = _personaMismatch

    private fun refreshPersonaMismatch() {
        val persona = _persona.value
        val phone = _data.value
        _personaMismatch.value =
            if (persona != null && phone.personaDiffersFromPhone(persona) && !phone.personaMismatchDismissed(persona)) persona
            else null
    }

    /** Called when the 我 page is entered: re-check against the latest saved phone and persona. */
    fun onMePageEntered() {
        refreshPersonaMismatch()
    }

    /** 「跟随正文身份」：把正文选中的身份（昵称+描述）拷贝进微信自有存档。 */
    fun followChatPersona() {
        val persona = _persona.value ?: return
        phoneScope.launch {
            if (updatePhone { it.withPersonaCopied(persona) }) {
                refreshPersonaMismatch()
            }
        }
    }

    /**
     * 「保持」：把这次的不一致快照记进微信存档，之后进页不再重复询问；正文换人/改资料或
     * 微信里手改昵称/描述后快照失效，会重新询问。界面先弹过「不一致可能影响生成」的警告才走到这。
     */
    fun keepChatPersona() {
        val persona = _persona.value ?: return
        _personaMismatch.value = null
        phoneScope.launch {
            updatePhone { it.withPersonaMismatchDismissed(persona) }
            refreshPersonaMismatch()
        }
    }

    private val _settings = MutableStateFlow(WechatSettings())
    val settings: StateFlow<WechatSettings> = _settings

    /** Main session the phone is bound to; null only before the async init resolves. */
    private val _sessionId = MutableStateFlow<String?>(null)
    override val sessionId: StateFlow<String?> = _sessionId

    /** Display info of the bound session (title + character name) for the phone header. */
    private val _sessionInfo = MutableStateFlow<SessionInfo?>(null)
    val sessionInfo: StateFlow<SessionInfo?> = _sessionInfo

    /**
     * 正在生成回复的聊天（chat id → 本轮开始时刻 [android.os.SystemClock.elapsedRealtime]）。
     * 按聊天独立：不同联系人可以同时各跑一轮，互不阻塞；同一聊天仍单飞。
     */
    private val _busyChats = MutableStateFlow<Map<String, Long>>(emptyMap())
    val busyChats: StateFlow<Map<String, Long>> = _busyChats

    /** 该聊天是否正在生成（窗口的「对方正在输入…」与计时秒数）。 */
    fun busySince(chatId: String): Long = _busyChats.value[chatId] ?: 0L

    /** 聊天窗口话题卡（chat id → 3 条可点的下一句话）：仅存内存，新一轮回复覆盖。 */
    private val _chatTopics = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val chatTopics: StateFlow<Map<String, List<String>>> = _chatTopics

    override fun publishChatTopics(chatId: String, topics: List<String>) {
        _chatTopics.update { if (topics.isEmpty()) it - chatId else it + (chatId to topics) }
    }

    /**
     * 用户发出一条消息：只消耗掉与消息文本相同的那张话题卡（2026-12-28：同一轮的四张要能
     * 逐张点完，不因发了一条就整组清掉）；文本对不上（手打 / 红包等）不动剩下的卡——
     * 当前轮的卡要到下一轮回复发布新卡时才整体替换。
     */
    private fun consumeChatTopic(chatId: String, text: String) {
        val topics = _chatTopics.value[chatId] ?: return
        if (text in topics) {
            val rest = topics - text
            _chatTopics.update { if (rest.isEmpty()) it - chatId else it + (chatId to rest) }
        }
    }

    /** 最近一轮成功回复的总耗时（chat id → 秒）：定格耗时条显示用，仅存内存、随进程消失。 */
    private val _replyDurations = MutableStateFlow<Map<String, Int>>(emptyMap())
    val replyDurations: StateFlow<Map<String, Int>> = _replyDurations

    /** 用户在窗口里的第一次触碰碰掉了定格耗时条（「任何动作都消失」）：这条聊天不再显示。 */
    fun dismissReplyDuration(chatId: String) {
        if (_replyDurations.value.containsKey(chatId)) {
            _replyDurations.update { it - chatId }
        }
    }

    /** 每场通话最近一轮成功回复的总耗时（call id → 秒）：通话页定格耗时条显示用。 */
    private val _callReplyDurations = MutableStateFlow<Map<String, Int>>(emptyMap())
    val callReplyDurations: StateFlow<Map<String, Int>> = _callReplyDurations

    /** 用户在通话页里的第一次触碰碰掉了定格耗时条：这场通话不再显示。 */
    fun dismissCallReplyDuration(callId: String) {
        if (_callReplyDurations.value.containsKey(callId)) {
            _callReplyDurations.update { it - callId }
        }
    }

    // ----------------------------------------------------------------------
    // 视频通话（docs/WECHAT_VIDEO_CALL_DESIGN.md）：内存态通话会话
    // ----------------------------------------------------------------------

    /** 一场进行中的视频通话（内存态）：帧的英文提示词链只活在这里，不落盘（§2）。 */
    data class VideoCallSession(
        val callId: String,
        val chatId: String,
        val contactId: String,
        /** 用户主叫（out）还是对方主叫（in）——决定接通首轮的触发语境（§4.3）。 */
        val outgoing: Boolean,
        /** 接通后由用户先开口：发起通话时填的第一句话已落成带 callId 的用户消息。 */
        val userOpened: Boolean = false,
        /** 故事时钟锚点：落「通话时长」记录的时间不早于它；时长按真实流逝算。 */
        val startedAtMillis: Long,
        /** 接通瞬间的 [android.os.SystemClock.elapsedRealtime]：计时与每轮已进行时长按它算。 */
        val startedElapsed: Long,
        /** 上一帧画面的英文提示词（帧链）；null = 本场还没有帧。 */
        val lastFramePrompt: String? = null,
        /** 上一帧的透视提示词（帧链的透视列）；兜底续帧沿用它，null = 本场还没有透视帧。 */
        val lastXrayPrompt: String? = null,
        /** 透视开关（输入框旁的眼睛）：点一下常开，每轮回复都带透视规则，除非用户再点一下关掉。 */
        val xrayOn: Boolean = false,
        /** 闭麦（真开关）：开着时输入框禁发台词，只有动作 / 道具 / 设备钮可用。 */
        val muted: Boolean = false,
        /** 后置镜头状态（纯提示词仿真）：决定右侧工具栏的后置钮亮灭与「切回前置」语义。 */
        val camRear: Boolean = false,
        /** 遮挡镜头状态（纯提示词仿真）：工具栏的遮挡钮亮起表示「对方看到的是黑画面」。 */
        val covered: Boolean = false,
        /** 对方已挂断：页面提示「通话已结束」，随后自动退出。 */
        val endedNotice: Boolean = false,
        /** 已最小化：微信内显示悬浮小窗，点它恢复全屏；离开微信不挂断。 */
        val minimized: Boolean = false,
        /** 最小化期间收到了新的 AI 回复：小窗闪动提示一次后清掉（跨离开微信再回来也能提示）。 */
        val unreadReply: Boolean = false,
        /** 挂断后的总结（时长 + 对话句数）：通话页据此显示总结卡片再退出。 */
        val summary: CallSummary? = null,
        /** 本轮 AI 给的话题卡（§8.6）：随每轮回复整体刷新，没带就保留上一批；内存态不落盘。 */
        val topicCards: List<String> = emptyList(),
    )

    /** 挂断总结卡片的数据：真实流逝的时长与本场通话里双方说过的台词句数。 */
    data class CallSummary(val durationSec: Int, val lines: Int)

    private val _videoCall = MutableStateFlow<VideoCallSession?>(null)
    val videoCall: StateFlow<VideoCallSession?> = _videoCall

    /** 正在假振铃的私聊窗口 id（拨打页）；null = 没在拨打。 */
    private val _dialingChatId = MutableStateFlow<String?>(null)
    val dialingChatId: StateFlow<String?> = _dialingChatId

    /** 通话中正在等本轮回复的窗口 id（通话页「对方正在输入…」）。 */
    private val _videoCallBusyChatId = MutableStateFlow<String?>(null)
    val videoCallBusyChatId: StateFlow<String?> = _videoCallBusyChatId

    /** 通话帧正在生成（通话页背景 shimmer）。 */
    private val _videoCallFrameBusy = MutableStateFlow(false)
    val videoCallFrameBusy: StateFlow<Boolean> = _videoCallFrameBusy

    /** 正在跑「AI 代发」的聊天（可多个同时跑）：busy 的一个子状态，窗口显示「正在代写…」。 */
    private val _composingChats = MutableStateFlow<Set<String>>(emptySet())
    val composingChats: StateFlow<Set<String>> = _composingChats

    /** 正在跑钱包初始化：钱包页按钮位换转圈。 */
    private val _initializingWallet = MutableStateFlow(false)
    val initializingWallet: StateFlow<Boolean> = _initializingWallet

    /** True while AI contact generation is running. */
    private val _generatingContacts = MutableStateFlow(false)
    val generatingContacts: StateFlow<Boolean> = _generatingContacts

    /** 正在分析攻略的联系人 id；null = 空闲。同一时间只跑一个。 */
    private val _analyzingContactId = MutableStateFlow<String?>(null)
    val analyzingContactId: StateFlow<String?> = _analyzingContactId

    /** 正文楼层数（最近一次同步的快照），攻略结果的「有新进展」判断用。 */
    private val _storyFloorCount = MutableStateFlow(0)
    val storyFloorCount: StateFlow<Int> = _storyFloorCount

    /** 头像批量进度（done 不含正在出的那张）；null = 没在跑。 */
    data class AvatarBatchProgress(val total: Int, val done: Int)

    private val _generatingAvatars = MutableStateFlow<AvatarBatchProgress?>(null)
    val generatingAvatars: StateFlow<AvatarBatchProgress?> = _generatingAvatars

    /** 正在出图的联系人 id（批量与资料页单发共用），按钮/入口据此转圈。 */
    private val _generatingAvatarIds = MutableStateFlow<Set<String>>(emptySet())
    val generatingAvatarIds: StateFlow<Set<String>> = _generatingAvatarIds

    /**
     * Result popup that outlives leaving the phone: set when AI contact generation settles,
     * shown by WechatScreen's root wherever the user happens to be. If the story session was
     * switched mid-flight the popup is dropped (the result still landed in the session's own
     * phone); consumed on OK.
     */
    data class PendingDialog(val title: String, val message: String)

    private val _pendingDialog = MutableStateFlow<PendingDialog?>(null)
    val pendingDialog: StateFlow<PendingDialog?> = _pendingDialog

    fun consumePendingDialog() {
        _pendingDialog.value = null
    }

    /** One-shot error snackbar text. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /**
     * A notice that content was skipped (a story line the phone could not place). Unlike
     * [error] it stays on the phone until the user taps it away: it explains what was lost,
     * and vanishing after a few seconds left the user guessing what the number meant.
     */
    private val _skippedNotice = MutableStateFlow<String?>(null)
    val skippedNotice: StateFlow<String?> = _skippedNotice

    data class SessionInfo(
        val sessionId: String,
        val title: String,
        val characterId: String?,
        /** 会话创建时间（首条楼层的时间）；0 = 未知，「我」页副标题用它。 */
        val createdAtMillis: Long = 0L,
    )

    /** The window the user is looking at; what arrives elsewhere is unread and announced. */
    private val _openChatId = MutableStateFlow<String?>(null)
    val openChatId: StateFlow<String?> = _openChatId

    /**
     * A message that just arrived in a window the user is not looking at (a reply written in
     * the story). Shown as a banner at the top of the phone, like WeChat's own in-app notice.
     */
    data class NewMessageNotice(val chatId: String, val title: String, val preview: String, val seq: Long)

    private val _notice = MutableStateFlow<NewMessageNotice?>(null)
    val notice: StateFlow<NewMessageNotice?> = _notice
    private var noticeSeq = 0L

    /**
     * 用户当前是否在微信 tab（TellevRoot 上报）。决定新消息横幅走页内还是全局：
     * 在 → 页内横幅（WechatScreen）；不在 → 全局队列（app 其它页面顶部）。
     */
    private val _tabActive = MutableStateFlow(false)
    fun setTabActive(active: Boolean) {
        _tabActive.value = active
    }

    /**
     * App 内全局顶部横幅（微信样式）：不在微信 tab 时用户也要看到新单聊/群聊消息与
     * 朋友圈生成成功。一次显示一条（队列 FIFO），同 key 合并：预览换成最新、计数累加。
     * 宿主 [WxGlobalBannerHost] 依次显示、5 秒或点按消失（[dismissGlobalNotice]）。
     */
    data class GlobalNotice(
        val key: String,
        val chatId: String?,
        val title: String,
        val preview: String,
        val count: Int,
        val seq: Long,
    )

    private val _globalNotices = MutableStateFlow<List<GlobalNotice>>(emptyList())
    val globalNotices: StateFlow<List<GlobalNotice>> = _globalNotices

    fun dismissGlobalNotice(seq: Long) {
        _globalNotices.value = _globalNotices.value.filterNot { it.seq == seq }
    }

    private fun enqueueGlobalNotice(key: String, chatId: String?, title: String, preview: String) {
        val list = _globalNotices.value.toMutableList()
        val existing = list.indexOfFirst { it.key == key }
        if (existing >= 0) {
            val old = list[existing]
            list[existing] = old.copy(preview = preview, count = old.count + 1, seq = ++noticeSeq)
        } else {
            list += GlobalNotice(key, chatId, title, preview, 1, ++noticeSeq)
        }
        _globalNotices.value = list
    }

    /** 新消息横幅的路由：人在微信 → 页内；不在 → 全局队列。 */
    private fun announceNewMessage(chatId: String, title: String, preview: String) {
        if (_tabActive.value) {
            _notice.value = NewMessageNotice(chatId, title, preview, ++noticeSeq)
        } else {
            enqueueGlobalNotice("chat:$chatId", chatId, title, preview)
        }
    }

    /** 朋友圈生成成功：无论人在哪都全局横幅（微信页内也显示这一条）。 */
    private fun announceMomentsResult(addedPosts: Int, addedComments: Int) {
        val count = addedPosts + addedComments
        if (count > 0) {
            enqueueGlobalNotice(
                MOMENTS_NOTICE_KEY, null,
                UiStrings.get(S.wx_tab_discover),
                UiStrings.get(S.wx_banner_moments_new, count),
            )
        }
    }

    /** 点朋友圈横幅：请 [app.tellev.feature.wechat.WechatScreen] 打开朋友圈子页。 */
    private val _openMomentsRequest = MutableStateFlow(0)
    val openMomentsRequest: StateFlow<Int> = _openMomentsRequest

    fun requestOpenMoments() {
        _openMomentsRequest.value++
    }

    fun consumeOpenMomentsRequest() {
        if (_openMomentsRequest.value > 0) _openMomentsRequest.value = 0
    }

    /**
     * 点聊天横幅（不在微信时的全局横幅）：请 [app.tellev.feature.wechat.WechatScreen] 打开那个
     * 窗口。窗口开没开由屏幕层同步回 [openChat]——这里只投递请求，不自己清未读。
     */
    private val _openChatRequest = MutableStateFlow<String?>(null)
    val openChatRequest: StateFlow<String?> = _openChatRequest

    fun requestOpenChat(chatId: String) {
        _openChatRequest.value = chatId
    }

    fun consumeOpenChatRequest() {
        _openChatRequest.value = null
    }

    /** Where the phone's clock stands, from the story's newest AI floor ([TimeSyncState]). */
    data class TimeSync(val state: TimeSyncState, val clockMillis: Long)

    enum class TimeSyncState {
        /** No clock at all: the phone is read-only until the story (or the user) names a time. */
        UNSYNCED,
        /**
         * The newest AI floor has neither a time tag nor dated blocks; the clock holds the
         * floor before it (the banner asks for a dated floor or a manual time).
         */
        STALE,
        /**
         * The newest AI floor dates the story — a time tag, or dated wechat/moments blocks
         * alone: the clock rule takes the newest of the three, so blocks-only floors are
         * quietly usable and raise no banner.
         */
        SYNCED,
    }

    private val _timeSync = MutableStateFlow(TimeSync(TimeSyncState.UNSYNCED, 0L))
    val timeSync: StateFlow<TimeSync> = _timeSync

    /**
     * 正文时间落后确认（M6 2026-12-25）：值 =（正文最近楼层时间, 微信时间），null = 不弹。
     * 每次 syncStory 跑完检查；差 ≥ 1 分钟且用户没对这一对点过「不改」才出。
     */
    private val _timeBehindPrompt = MutableStateFlow<Pair<Long, Long>?>(null)
    val timeBehindPrompt: StateFlow<Pair<Long, Long>?> = _timeBehindPrompt

    /** 用户点过「不改」的那一对（会话内记忆，不进存档）；任一值变了会再弹。 */
    private var dismissedTimeBehind: Pair<Long, Long>? = null

    /** 正文时间落后确认的最小差（一分钟以内的漂移不算：M2 回写正常时不该有漂移）。 */
    private val WX_TIME_BEHIND_MIN_GAP_MS = 60_000L

    init {
        viewModelScope.launch {
            val loaded = attemptPhoneOperation { settingsStore.loadForEdit() }.getOrElse {
                reportError(UiStrings.get(S.wx_error_data_unreadable))
                return@launch
            }
            _settings.value = loaded
            migratePresetModePresetToLibrary(loaded)
        }
        viewModelScope.launch {
            settingsStore.changes.collect { current -> _settings.value = current }
        }
        // 总开关重新打开：补读关闭期间正文里新增或变化的楼层（逐层只读一次的记录
        // 仍在，没读过的层按正常规则导入）。
        var wasEnabled = enabled.value
        viewModelScope.launch {
            enabled.collect { on ->
                if (!on && wasEnabled) resetPhoneTasks()
                if (on && !wasEnabled) {
                    _sessionId.value?.let { refreshPhone(it) }
                    resyncStory()
                }
                wasEnabled = on
            }
        }
    }

    private fun resetPhoneTasks() {
        phoneScope.cancel()
        phoneScope = childScope(viewModelScope)
        abandonCallState()
        replyJobs.clear()
        _busyChats.value = emptyMap()
        _composingChats.value = emptySet()
        _replyDurations.value = emptyMap()
        _callReplyDurations.value = emptyMap()
        _callPropFxQueue.value = emptyList()
        _busyMoments.value = false
        _aiTimeBusy.value = false
        _initializingWallet.value = false
        _generatingContacts.value = false
        _analyzingContactId.value = null
        _analyzingBatch.value = false
        _generatingAvatars.value = null
        _generatingAvatarIds.value = emptySet()
        stopPhoneAudio()
    }

    internal fun canUseVoice(): Boolean {
        if (!enabled.value || !may(PluginPermission.MEDIA)) return false
        val hub = comms.pluginHub ?: return may(PluginPermission.NETWORK)
        return try {
            app.tellev.core.tts.SpeechRoute.select(hub, voiceCaller).current()
        } catch (_: app.tellev.core.tts.TtsException) {
            false
        }
    }

    private fun ownsNativeCalls(): Boolean {
        val hub = comms.pluginHub ?: return true
        return try {
            hub.useNative(
                comms.actor, Services.WECHAT_CALL, buildJsonObject { put("action", "read") },
                comms.upstream?.callerChain.orEmpty(),
            ) && may(PluginPermission.WECHAT_WRITE)
        } catch (_: app.tellev.core.plugin.PluginException) {
            false
        }
    }

    internal fun canConfigureVoice() = canUseVoice() && may(PluginPermission.SETTINGS_MANAGE)

    private fun stopPhoneAudio() {
        ttsPlayer?.let { if (it.state.value.key?.startsWith("wx-") == true) it.stop() }
    }

    override fun onCleared() {
        stopPhoneAudio()
        super.onCleared()
    }

    /** The conversation the phone should show; the latest [bindTo] wins over earlier ones. */
    private var mirrorSession = false
    private var wantedSession: ChatSession? = null
    private var bindingVersion = 0L
    /** fork 遗留闸门：至少成功绑定过一次真实会话后，才允许解绑清空（避免启动期空 session 误清）。 */
    private var boundOnce = false
    private val bindMutex = Mutex()

    /**
     * Bind the phone to the conversation open in the chat tab. Contacts, chats and moments are
     * one document per session, so a new session (or another character's session) starts with
     * an empty phone and switching back restores the previous one. With no conversation open
     * the phone shows nothing at all (the screen masks with a hint); its stored document is
     * untouched and comes back when that conversation is opened again.
     */
    fun bindTo(session: ChatSession?, persona: app.tellev.core.model.Persona? = null, mirror: Boolean = false) {
        val changed = wantedSession?.id != session?.id || mirror != mirrorSession
        mirrorSession = mirror
        wantedSession = session
        // 正文身份在提前返回之前就要更新：同一会话内切换 persona 不经过任何绑定流程。
        // 换人后微信不实时跟随（用户信息是自有存档），只刷新不一致询问的状态。
        _persona.value = persona
        if (!changed) {
            refreshPersonaMismatch()
            return
        }
        refreshPersonaMismatch()
        // 换会话/换人：草稿与「要打开哪个聊天」是会话内的临时 UI 状态，不能带到下一个会话。
        // 上游 2.0 在 bindTo 里同步清；合并时这两行被 fork 版漏掉，切会话后旧草稿/旧打开请求会残留。
        // 必须同步清（不能放进下面的协程）：调用方常在 bindTo 后立刻读状态。
        _drafts.value = emptyMap()
        _openChatRequest.value = null
        if (session == null) {
            if (!boundOnce && _sessionId.value == null) return
            viewModelScope.launch {
                bindMutex.withLock {
                    // A real session may have been picked while this unbind was queued.
                    if (wantedSession != null) return@withLock
                    abandonCallState()
                    _sessionId.value = null
                    _sessionInfo.value = null
                    _data.value = WechatData()
                    _mediaStory.value = MediaStoryAlbum()
                    storyBridge?.sessionId = null
                    lastSession = null
                    clearFloorWriteBack()
                    announcedLocationUnresolved.clear()
                    _timeBehindPrompt.value = null
                    dismissedTimeBehind = null
                }
            }
            return
        }
        val id = session.id
        if (boundOnce && _sessionId.value == id) return
        viewModelScope.launch {
            bindMutex.withLock {
                // Sessions can be switched quickly one after the other: only the last ask counts.
                val target = wantedSession ?: return@withLock
                val targetId = target.id.ifBlank { DEFAULT_SESSION_ID }
                val version = ++bindingVersion
                if (boundOnce && _sessionId.value == targetId) return@withLock
                // A phone that lived under the unbound pseudo session moves to the first real
                // conversation once, so it does not look lost; one that was trashed comes back.
                // 镜像手机（插件面板开的第二块屏）只读不写：不认领 legacy、不从回收站恢复。
                if (!mirrorSession) {
                    store.adoptLegacyDefault(targetId)
                    store.restoreFromTrash(targetId)
                }
                _sessionInfo.value = SessionInfo(
                    sessionId = targetId,
                    title = target.title,
                    characterId = target.characterId,
                    createdAtMillis = target.messages.firstOrNull()?.createdAtMillis ?: 0L,
                )
                abandonCallState()
                _sessionId.value = targetId
                _mediaStory.value = MediaStoryAlbum()
                // 进程在通话中被杀的兜底（§1.5 视频通话设计文档）：挂断回执没写过、通话内容
                // 在私聊列表被过滤——读档时把从未正常结束的通话收尾落「通话时长」记录行，
                // 快照入口由此恢复（红点背后的话也就点得进去了）。
                val loaded = readPhone(targetId)
                if (!updatePhone { WechatReplyAssembler.closeStaleCalls(it) { sec ->
                        UiStrings.get(S.wx_call_duration, WechatPromptKit.callClock(sec * 1000L))
                    } }
                ) {
                    _data.value = loaded
                }
                refreshPersonaMismatch()
                boundOnce = true
                storyBridge?.sessionId = targetId
                lastSession = target
                clearFloorWriteBack()
                announcedLocationUnresolved.clear()
                _timeBehindPrompt.value = null
                dismissedTimeBehind = null
                initializeSessionSettings(target)
                collectOrphanPhones()
                syncStory(targetId, target.messages, version)
            }
        }
    }

    /**
     * Give a conversation its own world books and story filter the first time its phone is
     * opened. A new conversation of the same character starts from what the previous
     * conversation of that character had chosen, then goes its own way. The very first one
     * keeps what the phone used app-wide before the split — once, so another character's first
     * conversation does not inherit it.
     */
    private suspend fun initializeSessionSettings(session: ChatSession) {
        // 角色卡关联世界书（角色卡内嵌书）：会话首次初始化时默认勾选一次。
        val linkedId = session.characterId?.takeIf { it.isNotBlank() }
            ?.let(StDataStore::embeddedCharacterBookId)
        val own = _data.value.sessionSettings
        if (own == null) {
            val initial = (previousConversationSettings(session) ?: takeLegacySessionSettings() ?: WechatSessionSettings())
                .withoutEmptyStoryFilter()
                .withLinkedWorldBookDefaulted(linkedId)
            updatePhone { current -> if (current.sessionSettings != null) current else current.copy(sessionSettings = initial) }
            return
        }
        // A filter pair that carries nothing — the old seeded default, or what an earlier
        // migration turned it into — goes back to the defaults once (see [withoutEmptyStoryFilter]).
        // Old phones also get the character-linked world book checked once.
        val next = own.withoutEmptyStoryFilter().withLinkedWorldBookDefaulted(linkedId)
        if (next != own) {
            updateSessionSettings { it.withoutEmptyStoryFilter().withLinkedWorldBookDefaulted(linkedId) }
        }
    }

    /** What the previous conversation of the same character has set, newest conversation first. */
    private suspend fun previousConversationSettings(session: ChatSession): WechatSessionSettings? {
        val characterId = session.characterId ?: return null
        val others = attemptPhoneOperation { dataStore.listChatSessionSummaries(characterId) }.getOrDefault(emptyList())
            .filter { it.id != session.id }
            .sortedByDescending { it.lastMessageAtMillis }
        for (other in others) {
            attemptPhoneOperation { store.read(other.id).sessionSettings }.getOrNull()?.let { return it }
        }
        return null
    }

    private suspend fun takeLegacySessionSettings(): WechatSessionSettings? {
        val settings = _settings.value
        if (settings.legacySessionSettingsMigrated) return null
        val next = settings.copy(legacySessionSettingsMigrated = true)
        if (!persistSettings(next)) return null
        return WechatSessionSettings(
            worldBookIds = settings.worldBookIds,
            worldBookExcludedEntries = settings.worldBookExcludedEntries,
            storyContextFloors = settings.storyContextFloors,
            storyContextFilter = settings.storyContextFilter,
            storyContextFilterTags = settings.storyContextFilterTags,
        )
    }

    /** The selected lifecycle service owns reconciliation, including after bulk imports and deletions. */
    private suspend fun collectOrphanPhones() {
        val hub = comms.pluginHub
        if (hub == null) {
            attemptPhoneOperation { app.tellev.core.plugin.capabilities.reconcilePhones(dataStore, store) }
            return
        }
        attemptPhoneOperation {
            hub.call(comms.actor, Services.SOCIAL_WECHAT_STATUS, buildJsonObject { put("action", "reconcile") },
                _sessionId.value, comms.upstream?.callChain.orEmpty(), comms.upstream?.callerChain.orEmpty())
        }
    }

    private var storySyncJob: Job? = null

    /**
     * The story's state changed (a reply finished, a floor was regenerated or deleted). It
     * changes on every streamed token, so the phone waits for it to settle before reading.
     */
    fun onStoryChanged(session: ChatSession?) {
        if (mirrorSession || session == null || session.id != wantedSession?.id) return
        wantedSession = session
        val id = _sessionId.value ?: return
        val version = bindingVersion
        lastSession = session
        storySyncJob?.cancel()
        storySyncJob = phoneScope.launch {
            delay(800)
            syncStory(id, session.messages, version)
        }
    }

    /** The last story state seen; kept so the phone can re-read it when it comes to the front. */
    private var lastSession: ChatSession? = null

    /**
     * Recheck the most recent story snapshot when returning to the phone.
     */
    fun resyncStory() {
        lastSession?.let { onStoryChanged(it) }
    }

    /**
     * Read the story's floors into the phone ([WechatComms.syncWithStory]): the shared clock
     * and the `<wechat>` blocks written in the story. What arrived in a window the user is not
     * looking at stays unread and is announced once.
     */
    private suspend fun syncStory(id: String, messages: List<ChatMessage>, version: Long) {
        if (bindingVersion != version || _sessionId.value != id) return
        // 开关关着时不同步（comms 里也有闸门；这里提前走，避免误报「文档不可读」）。
        if (!enabled.value) return
        val open = _openChatId.value
        val seenIds = _data.value.chats.flatMapTo(HashSet()) { chat -> chat.messages.map { it.id } }
        val merge = comms.syncWithStory(
            id, messages, readChatId = open, mediaScope = viewModelScope,
            onMediaSettled = {
                // The phone may have been rebound to another conversation meanwhile.
                refreshPhone(id)
            },
        ) ?: run {
            if (bindingVersion == version) reportError(UiStrings.get(S.wx_error_data_unreadable))
            return
        }
        if (bindingVersion != version || _sessionId.value != id) return
        if (merge.changed) prefetchNewVoices(merge.data, seenIds, chatId = null)
        if (merge.changed) {
            when {
                merge.unrouted > 0 -> _skippedNotice.value = UiStrings.get(S.wx_story_unrouted, merge.unrouted)
                merge.unroutedMoments > 0 -> reportMomentsUnrouted(merge.unroutedMoments, merge.skippedMoments)
            }
            val announced = merge.addedPerChat.keys.firstOrNull { it != open }
            if (announced != null) {
                val chat = merge.data.chat(announced)
                val last = chat?.messages?.lastOrNull()
                if (chat != null && last != null) {
                    announceNewMessage(
                        announced,
                        merge.data.chatDisplayName(chat).ifBlank { UiStrings.get(S.wx_chat_unnamed) },
                        messagePreview(last),
                    )
                }
            }
        }
        // Also when nothing changed: the state is the document as stored, never a view that a
        // cancelled sync left behind. The pictures of this merge are still being generated on
        // their own job; each one updates the state as it lands.
        _data.value = merge.data
        // The clock's state follows the story even when nothing else moved: an edit that only
        // added or removed a time tag still changes what the banners must say.
        updateTimeSync(messages)
        refreshTimeBehindPrompt()
        maybeAutoAnalyze(_storyFloorCount.value)
    }

    /**
     * 剧情分支窗口的楼层变了（生成 / 编辑 / 删除 / 合并 / 打开）：把分支 story 里的
     * `<location>` 声明落到本会话手机的地图（2026-12-28）。分支是另一条时间线，这里只动
     * 位置与地名词典——不导入微信块、不推进时钟。2026-12-28 二期：带白名单（主角 / 群成员
     * + 我，由分支控制器按分支元数据推导），名单外的人不落、不提示；[messages] 只含锚点后
     * 的自生楼层，前缀快照里的旧声明不再被重扫。地图 / 附近页 / 档案面板都读同一份
     * [_data]，落地后立即刷新；新生地名同样点亮「发现」红点并给横幅提示。
     */
    fun onBranchStoryFloors(
        baseSessionId: String,
        messages: List<ChatMessage>,
        allowedContactIds: Set<String>,
        allowedNearbyIds: Set<String>,
    ) {
        if (!enabled.value) return
        viewModelScope.launch {
            // 手机已绑定到别的正文会话：分支不属于它，不落。
            val id = _sessionId.value ?: return@launch
            if (baseSessionId.isNotBlank() && baseSessionId != id) return@launch
            val result = comms.applyBranchStoryLocations(id, messages, allowedContactIds, allowedNearbyIds)
                ?: return@launch
            _data.value = result.data
            announceLocationResults(result.addedPlaces, result.unresolvedNames)
        }
    }

    /** 本会话里已经提示过「没认出」的名字：每轮同步都会重扫全部楼层，同一名字只吵一次。 */
    private val announcedLocationUnresolved = HashSet<String>()

    /**
     * 正文 / 分支 `<location>` 的两类提示（2026-12-28，走微信顶部横幅队列）：
     *  - 新地点：正文提到地名词典里没有的地方 → 提醒去地图「规划新地点」（红点 / 菜单项之外
     *    再多一次显式提示）；
     *  - 没认出：格式完整但名字对不上任何联系人或附近人的行 → 告诉用户这行为什么没生效，
     *    以前是静默丢弃。
     */
    private fun announceLocationResults(addedPlaces: List<String>, unresolvedNames: List<String>) {
        val freshPlaces = addedPlaces.filter { it.isNotBlank() }.distinct()
        if (freshPlaces.isNotEmpty()) {
            enqueueGlobalNotice(
                LOCATION_NOTICE_KEY, null,
                UiStrings.get(S.wx_map_title),
                UiStrings.get(S.wx_location_notice_new, freshPlaces.take(3).joinToString("、")),
            )
        }
        val freshUnresolved = unresolvedNames.filter { it.isNotBlank() && announcedLocationUnresolved.add(it) }
        if (freshUnresolved.isNotEmpty()) {
            enqueueGlobalNotice(
                LOCATION_UNRESOLVED_NOTICE_KEY, null,
                UiStrings.get(S.wx_map_title),
                UiStrings.get(S.wx_location_notice_unresolved, freshUnresolved.take(3).joinToString("、")),
            )
        }
    }

    /** 按当前存档刷新「正文时间落后」提示（M6）：storyTime > 0、落后 ≥ 1 分钟、且不是点过不改的那一对。 */
    private fun refreshTimeBehindPrompt() {
        val data = _data.value
        val story = data.storyTimeMillis
        val now = data.nowMillis
        val pair = story to now
        _timeBehindPrompt.value =
            if (wxTimeKnown(now) && wxTimeKnown(story) && now - story >= WX_TIME_BEHIND_MIN_GAP_MS && pair != dismissedTimeBehind) pair else null
    }

    /**
     * 正文时间落后弹窗点「以微信时间为准」：写回正文最近 AI 楼层（现有 writeTimeTag：
     * 失败报 wx_time_write_failed + 触发重同步）并清提示；时钟本来就是 nowMillis，不用再 set。
     */
    fun acceptTimeBehind() {
        val shownNow = _timeBehindPrompt.value?.second ?: return
        _timeBehindPrompt.value = null
        viewModelScope.launch {
            writeTimeTag(_data.value.nowMillis.takeIf { wxTimeKnown(it) } ?: shownNow)
        }
    }

    /** 正文时间落后弹窗点「不改」：记住这一对不再问，清提示；之后仍可从时间横幅手动处理。 */
    fun dismissTimeBehind() {
        dismissedTimeBehind = _timeBehindPrompt.value ?: return
        _timeBehindPrompt.value = null
    }

    /** The notice for skipped moments lines, naming what each one was (up to a few). */
    private fun reportMomentsUnrouted(count: Int, skipped: List<WechatMomentsOps.SkippedLine>) {
        val lines = skipped.take(UNROUTED_NAMED).joinToString(" / ") { line ->
            when (line.kind) {
                WechatMomentsOps.SkippedLine.Kind.POST -> UiStrings.get(S.wx_moments_unrouted_post, line.name)
                WechatMomentsOps.SkippedLine.Kind.LIKE ->
                    UiStrings.get(S.wx_moments_unrouted_like, line.name, "#" + line.post)
                WechatMomentsOps.SkippedLine.Kind.COMMENT ->
                    UiStrings.get(S.wx_moments_unrouted_comment, line.name, "#" + line.post)
            }
        }
        _skippedNotice.value = UiStrings.get(S.wx_moments_unrouted, count, lines)
    }

    /**
     * A call, a chat reply or a Moments refresh can advance the clock without
     * changing the story. Keep the time shown in the header in sync with the
     * saved phone, preserving the latest story floor's sync status.
     */
    private fun publishPhone(phone: WechatData) {
        _data.value = phone
        val sync = _timeSync.value
        if (sync.clockMillis == phone.nowMillis) return
        _timeSync.value = when {
            !phone.timeSynced -> TimeSync(TimeSyncState.UNSYNCED, 0L)
            sync.state == TimeSyncState.UNSYNCED -> TimeSync(TimeSyncState.STALE, phone.nowMillis)
            else -> sync.copy(clockMillis = phone.nowMillis)
        }
    }

    /** Re-derive [TimeSync] from the phone's clock and the story's newest AI floor. */
    private fun updateTimeSync(messages: List<ChatMessage>) {
        _storyFloorCount.value = WechatRelationshipOps.floorCount(messages)
        val data = _data.value
        val scan = WechatReplyAssembler.scanStoryTime(messages)
        _timeSync.value = when {
            !data.timeSynced -> TimeSync(TimeSyncState.UNSYNCED, WX_TIME_UNSYNCED)
            // 时间规则本来就是三个标签取最大：wechat/moments 块单独给了时间也算同步，
            // 不再弹「推定」横幅；最新一层三层都没有才提示（STALE）。
            scan.latestFloorHasTag || scan.latestFloorInferred -> TimeSync(TimeSyncState.SYNCED, data.nowMillis)
            else -> TimeSync(TimeSyncState.STALE, data.nowMillis)
        }
    }

    /**
     * The user sets the clock by hand (the banner / the time row's dialog). The clock moves
     * first (响应优先), then the time is written back onto the story's last AI floor as a
     * `<CurrentDateTime>` tag: the banner reads floors, not the clock — only a written-back
     * tag turns it off — and a floor whose text carries the tag is what makes the model
     * produce one on its own next turn. A story without any AI floor (or no write channel)
     * keeps the old clock-only behavior.
     */
    fun setTimeManually(millis: Long) {
        if (!wxTimeKnown(millis)) return
        viewModelScope.launch {
            if (updatePhone { it.copy(nowMillis = millis) }) {
                lastSession?.let { updateTimeSync(it.messages) }
            }
            writeTimeTag(millis)
        }
    }

    /**
     * 由宿主注入：把正文某层的文本原样替换（[ChatViewModel.rewriteFloorText]，不重跑
     * 正则/宏），返回更新后的会话；null = 写回被拒（会话不匹配 / 正在生成）。
     * 时间写回正文的唯一通道。
     */
    var storyFloorRewriter: (suspend (sessionId: String, messageId: String, newContent: String) -> ChatSession?)? = null

    /** 「AI生成时间」跑着：横幅的按钮位换转圈，重复点击被挡。 */
    private val _aiTimeBusy = MutableStateFlow(false)
    val aiTimeBusy: StateFlow<Boolean> = _aiTimeBusy

    /**
     * 「AI生成时间」：按世界书、角色卡和正文楼层推一个时间（楼层的时间标签豁免于剧情
     * 过滤器，见 [WechatComms.inferStoryTime]），推出来就走手动设置同一条写回路径。
     * 不再确认一步——推得不准，用户可以再手动改。
     */
    fun inferTime() {
        if (_aiTimeBusy.value) return
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            _aiTimeBusy.value = true
            try {
                val result = comms.inferStoryTime(id, _data.value)
                val millis = result.millis ?: run {
                    reportError(UiStrings.get(S.wx_time_ai_failed, failureDetail(result)))
                    return@launch
                }
                updatePhone { it.copy(nowMillis = millis) }
                writeTimeTag(millis)
                _data.value = readPhone(id)
                lastSession?.let { updateTimeSync(it.messages) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                reportError(UiStrings.get(S.wx_time_ai_failed, error.message ?: ""))
            } finally {
                if (isActive) _aiTimeBusy.value = false
            }
        }
    }

    /** [WechatComms.TimeInference.reason] codes → localized text of 「AI生成时间失败：…」. */
    private fun failureDetail(result: WechatComms.TimeInference): String = when (result.reason) {
        "no_provider" -> UiStrings.get(S.wx_error_no_provider)
        "no_floor" -> UiStrings.get(S.wx_time_ai_no_floor)
        "request_failed" -> UiStrings.get(S.wx_time_ai_request_failed, result.detail.orEmpty())
        "unparseable" -> UiStrings.get(S.wx_time_ai_unparseable)
        "implausible" -> UiStrings.get(S.wx_time_ai_implausible, result.detail.orEmpty())
        else -> result.reason.orEmpty()
    }

    /**
     * 两条时间路径的共用落点：把时间标签写回正文最近一个 AI 楼层（跳过末尾的用户楼层；
     * 只有开场白时落在开场白上），写回成功即重读故事——导入记录按楼层时间失效，微信里
     * 这层带来的消息撤回并按新时间重导。没有 AI 楼层（无可写目标）或写回通道不在时
     * 什么都不做：时钟已在调用方先行设置。
     */
    private suspend fun writeTimeTag(millis: Long) {
        val session = lastSession ?: return
        val target = WechatReplyAssembler.timeTargetFloor(session.messages) ?: return
        val rewriter = storyFloorRewriter ?: return
        val content = WechatReplyParser.floorWithTimeTag(target.content, millis)
        val updated = rewriter(session.id, target.id, content) ?: run {
            reportError(UiStrings.get(S.wx_time_write_failed))
            return
        }
        if (updated.id == session.id) {
            onStoryChanged(updated)
        }
    }

    // ----------------------------------------------------------------------
    // M1/M2 微信 → 正文回写（2026-12-25）：位置行 + 时间标签，800ms 去抖合并
    // ----------------------------------------------------------------------

    /** 回写防抖：800ms 内的位置 / 时间变更合并成一次楼层改写。 */
    private val WRITE_BACK_DEBOUNCE_MILLIS = 800L

    private var writeBackJob: Job? = null
    private var writeBackSessionId: String? = null

    /** 待写时间（true = 有；真正写时改读 [_data].nowMillis，更新的赢）。 */
    private var pendingTimeWrite = false

    /** 待写位置变更（contactId → 变更；同一个人后者覆盖）。 */
    private val pendingLocationChanges = LinkedHashMap<String, WechatLocationOps.FloorLocationChange>()

    /**
     * 收下一次回写请求并重置 800ms 去抖：位置变更累加（同一个人后者覆盖），时间只记
     * 「有」——到时读 [_data].nowMillis。会话变了先丢弃旧请求的待写内容。
     */
    private fun requestFloorWriteBack(
        sessionId: String,
        time: Long?,
        changes: List<WechatLocationOps.FloorLocationChange>,
    ) {
        if (writeBackSessionId != sessionId) {
            writeBackJob?.cancel()
            pendingTimeWrite = false
            pendingLocationChanges.clear()
            writeBackSessionId = sessionId
        }
        if (time != null) pendingTimeWrite = true
        for (change in changes) pendingLocationChanges[change.contactId] = change
        if (!pendingTimeWrite && pendingLocationChanges.isEmpty()) return
        writeBackJob?.cancel()
        writeBackJob = viewModelScope.launch {
            delay(WRITE_BACK_DEBOUNCE_MILLIS)
            flushFloorWriteBack(sessionId)
        }
    }

    /** 清掉待写态并取消去抖 Job（切会话 / 解绑时）。 */
    private fun clearFloorWriteBack() {
        writeBackJob?.cancel()
        writeBackJob = null
        writeBackSessionId = null
        pendingTimeWrite = false
        pendingLocationChanges.clear()
    }

    /**
     * 去抖到期后真正改写楼层（与手动时间那两条路径不同：静默，不报错不重试）：
     * 先换位置行（M1），再换时间标签（M2，仅当有待写时间且时钟已同步、最新楼层时间还没
     * 等于手机时钟）；内容与目标楼层一样就不写；rewriter 返回 null（正文在生成 / 会话
     * 不匹配）静默放弃。写回成功即 onStoryChanged（现有逻辑会再同步一次）。
     */
    private suspend fun flushFloorWriteBack(sessionId: String) {
        val changes = pendingLocationChanges.values.toList()
        val wantsTime = pendingTimeWrite
        pendingLocationChanges.clear()
        pendingTimeWrite = false
        if (_sessionId.value != null && _sessionId.value != sessionId) return
        val session = lastSession ?: return
        val target = WechatReplyAssembler.timeTargetFloor(session.messages) ?: return
        val rewriter = storyFloorRewriter ?: return
        val data = _data.value
        var content = target.content
        if (changes.isNotEmpty()) content = WechatLocationOps.mergeFloorLocationBlock(content, data, changes)
        if (wantsTime && data.timeSynced && wxTimeKnown(data.nowMillis) &&
            WechatReplyAssembler.scanStoryTime(session.messages).latestTag != data.nowMillis
        ) {
            content = WechatReplyParser.floorWithTimeTag(content, data.nowMillis)
        }
        if (content == target.content) return
        val updated = rewriter(session.id, target.id, content) ?: return
        if (updated.id == session.id) onStoryChanged(updated)
    }

    /** Dismiss the new-message banner (it also dismisses itself after a while). */
    fun dismissNotice() {
        _notice.value = null
    }

    /** One-line preview of a message for lists and the banner. */
    private fun messagePreview(message: WxMessage): String = when (message.type) {
        WX_MSG_IMAGE -> UiStrings.get(S.wx_preview_image)
        WX_MSG_VIDEO -> UiStrings.get(S.wx_preview_video)
        WX_MSG_VOICE -> UiStrings.get(S.wx_preview_voice)
        WX_MSG_REDPACKET -> UiStrings.get(S.wx_preview_redpacket)
        WX_MSG_TRANSFER -> UiStrings.get(S.wx_preview_transfer)
        WX_MSG_LOCATION -> UiStrings.get(S.wx_preview_location)
        WX_MSG_QUOTE -> UiStrings.get(S.wx_preview_quote) + message.text
        else -> message.text
    }

    /** The conversation was deleted in the chat tab: its phone goes with it. */
    fun deletePhone(sessionId: String) {
        viewModelScope.launch { store.delete(sessionId) }
    }

    fun consumeError() {
        _error.value = null
    }

    fun consumeSkippedNotice() {
        _skippedNotice.value = null
    }

    /** Show one message on the phone's snackbar (errors and short confirmations alike). */
    override fun reportError(message: String?) {
        if (!message.isNullOrBlank()) _error.value = message
    }

    /**
     * 附近的人刷新有变化（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §5.7）：全局横幅，
     * 同 key 合并（计数累加、预览换最新）。空串 = 本轮无变化，不发。
     * 用户正停在附近的人页时不出**页内**横幅（汇总条已在眼前）——全局宿主照常出。
     */
    override fun notifyNearbyRefreshed(preview: String) {
        if (preview.isBlank()) return
        enqueueGlobalNotice(
            NEARBY_REFRESH_NOTICE_KEY, null,
            UiStrings.get(S.wx_nearby_refresh_notice_title),
            preview,
        )
    }
    /** 把裁好的头像字节写进 user/avatars/，回调返回数据根的相对路径（联系人存它）。 */
    fun saveContactAvatar(contactId: String, bytes: ByteArray, onSaved: (String) -> Unit) {
        phoneScope.launch {
            val rel = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                attemptPhoneOperation {
                    val dir = java.io.File(dataStore.layout.root.toFile(), "user/avatars").apply { mkdirs() }
                    val name = "av-${contactId.hashCode().toUInt().toString(16)}-${UUID.randomUUID()}.png"
                    app.tellev.core.storage.DurableFileOps.write(java.io.File(dir, name).toPath(), bytes)
                    "user/avatars/$name"
                }.getOrNull()
            }
            if (rel != null) onSaved(rel)
        }
    }

    /**
     * [WechatStore.update] on the bound session. A document that cannot be read aborts the
     * write and is reported on the snackbar instead of crashing or overwriting the phone.
     */
    override suspend fun updatePhone(transform: (WechatData) -> WechatData): Boolean {
        currentCoroutineContext().ensureActive()
        val id = _sessionId.value ?: return false
        val version = bindingVersion
        val updated = attemptPhoneOperation { store.patch(id, transform) }.getOrElse {
            reportError(UiStrings.get(S.wx_error_data_unreadable))
            return false
        }
        // The stored document is what the screen shows: the user info is the phone's own copy.
        currentCoroutineContext().ensureActive()
        if (version != bindingVersion || _sessionId.value != id) return false
        publishPhone(updated)
        return true
    }

    /** 重读存档并回写页面数据（正式聊天 runReply 收尾那行的提炼；临时会话轮结束 / 配图落地也走它）。 */
    override suspend fun refreshPhoneData(sessionId: String?) {
        if (sessionId == null || _sessionId.value == null) return
        runCatching { readPhone(sessionId) }.getOrNull()?.let { publishPhone(it) }
    }

    // ----------------------------------------------------------------------
    // Chats
    // ----------------------------------------------------------------------

    fun openChat(chatId: String) {
        _openChatId.value = chatId
        // 揭示动画的条数在 unread 清零前快照（窗口拿不到清零前的状态了）：
        // 未读都在窗口尾部，「最后 N 条」就是新到的消息。
        _data.value.chat(chatId)?.takeIf { it.unread > 0 }?.let { chat ->
            pendingReveals[chatId] = chat.unread.coerceAtMost(chat.messages.size)
        }
        val id = _sessionId.value ?: return
        phoneScope.launch {
            updatePhone { current ->
                current.copy(chats = current.chats.map {
                    if (it.id == chatId && it.unread > 0) it.copy(unread = 0) else it
                })
            }
        }
    }

    /**
     * 进聊天窗口要逐条揭示的未读条数（[openChat] 快照），取走即清。
     * Null = 这窗口没有待揭示的（已读窗口直接满列表）。
     */
    fun takePendingReveal(chatId: String): Int? = pendingReveals.remove(chatId)

    private val pendingReveals = mutableMapOf<String, Int>()

    /**
     * 输入框草稿（chat id → 未发送的文字）：草稿放 ViewModel 而不是窗口的
     * rememberSaveable，切出窗口（推入层卸载）再进来不丢；换聊天也各存各的。
     * 仅存内存，发出去即清。
     */
    private val _drafts = MutableStateFlow<Map<String, String>>(emptyMap())
    val drafts: StateFlow<Map<String, String>> = _drafts

    fun setDraft(chatId: String, text: String) {
        if (_drafts.value[chatId].orEmpty() == text) return
        _drafts.value = if (text.isEmpty()) _drafts.value - chatId else _drafts.value + (chatId to text)
    }

    /** The user left the chat window: what arrives from now on is unread again. */
    fun closeChat() {
        _openChatId.value = null
    }

    /**
     * Open (creating on first use) the single chat with a contact — the entry action from the
     * contact editor's 发消息 button. [onOpened] receives the chat id on the main thread.
     */
    /**
     * 打开陌生人临时会话时保证空会话存在（chats 统一后窗口按 chat 渲染；不进主列表、不挂未读）。
     * 已有会话 / 已转正时原样返回。
     */
    fun ensureNearbyChat(personId: String) {
        if (personId.isBlank()) return
        viewModelScope.launch {
            updatePhone { data ->
                if (app.tellev.core.wechat.NearbyChatStore.view(data, personId) != null) data
                else app.tellev.core.wechat.NearbyChatStore.put(
                    data,
                    app.tellev.core.wechat.WxGreetingChat(personId = personId),
                )
            }
        }
    }

    fun openSingleChat(contactId: String, onOpened: (String) -> Unit) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            var chatId = ""
            val stored = updatePhone { current ->
                val existing = current.chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == contactId }
                // A single chat is the conversation with one contact, so it takes the contact's
                // id (unless something else already holds it, e.g. a chat from an older build).
                chatId = existing?.id ?: contactId.takeIf { id -> current.chats.none { it.id == id } } ?: newChatId()
                if (existing != null) current else current.copy(chats = current.chats + WxChat(
                    id = chatId,
                    type = WX_CHAT_SINGLE,
                    contactId = contactId,
                ))
            }
            if (stored) onOpened(chatId)
        }
    }

    /**
     * Persist the user's message. No reply is requested: the user can send several messages
     * and ask for one reply with [generateReply], or let the story answer instead. With
     * [quote] the message answers an earlier one (long-press → 引用), citing [quoteText].
     */
    fun sendMessage(chatId: String, text: String, quote: WxMessage? = null, quoteText: String = quote?.text.orEmpty()) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        consumeChatTopic(chatId, trimmed)
        // 视频通话进行中：这个联系人的私聊不能发消息，必须先在通话页挂断。
        if (chatLockedByCall(chatId)) {
            reportError(UiStrings.get(S.wx_call_chat_locked))
            return
        }
        // A message needs a time to be stamped with; before the sync there is none (S0).
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        phoneScope.launch {
            // The message is dated from the phone's shared clock, like everything else.
            val now = _data.value.nowMillis
            updatePhone { current ->
                val message = WechatReplyAssembler.userMessage(current, newMessageId(), trimmed, now, quote, quoteText)
                current.copy(chats = current.chats.map { chat ->
                    if (chat.id != chatId) chat else chat.copy(messages = chat.messages + message)
                })
            }
        }
    }

    /**
     * 「我」发一条语音（输入栏语音按钮 → 弹窗输入这段语音说的话）：落 voice 类型的消息，
     * 同 [sendMessage] 的门控（通话锁 / 时间同步），不自动请求回复。点开只展开文字——
     * 「我」没有可设置的音色，不走 TTS。
     */
    fun sendVoiceMessage(chatId: String, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        consumeChatTopic(chatId, trimmed)
        if (chatLockedByCall(chatId)) {
            reportError(UiStrings.get(S.wx_call_chat_locked))
            return
        }
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        phoneScope.launch {
            val now = _data.value.nowMillis
            updatePhone { current ->
                val message = WechatReplyAssembler.userVoiceMessage(current, newMessageId(), trimmed, now)
                current.copy(chats = current.chats.map { chat ->
                    if (chat.id != chatId) chat else chat.copy(messages = chat.messages + message)
                })
            }
        }
    }

    /**
     * 「我」发一条位置（＋面板「位置」→ 已规划地点列表，2026-12-29）：落 [定位] 消息。
     * **不动「我」的位置**（2026-12-29 用户纠正）：微信发定位是分享，不一定「我在这」——
     * 「我」的位置只由 AI 的 `<location>` 声明分析改变。不触发 AI 回复。
     * 门控与 [sendMessage] 一致（通话锁 / 时间同步）。
     */
    fun sendLocationMessage(chatId: String, place: WxPlace) {
        if (chatLockedByCall(chatId)) {
            reportError(UiStrings.get(S.wx_call_chat_locked))
            return
        }
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        viewModelScope.launch {
            val now = _data.value.nowMillis
            updatePhone { current ->
                val message = WechatReplyAssembler.userLocationMessage(
                    newMessageId(), place.name, place.description, now,
                )
                current.copy(
                    chats = current.chats.map { chat ->
                        if (chat.id != chatId) chat else chat.copy(messages = chat.messages + message)
                    },
                )
            }
        }
    }

    /** Change what a message says (long-press → 编辑). Blank text leaves it as it was. */
    fun editMessage(chatId: String, messageId: String, text: String, inner: String? = null) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        phoneScope.launch {
            updatePhone { WechatReplyAssembler.editedMessage(it, chatId, messageId, trimmed, inner?.trim()) }
        }
    }

    /** Remove a message (long-press → 删除). */
    fun deleteMessage(chatId: String, messageId: String) {
        phoneScope.launch {
            updatePhone { WechatReplyAssembler.deletedMessage(it, chatId, messageId) }
        }
    }

    /**
     * Reply, in one go, to everything the user sent into [chatId] since its last reply — the
     * 「生成回复」 button. Does nothing while another reply is being generated.
     */
    fun generateReply(chatId: String) = requestReply(chatId, emptyList())

    private fun requestReply(chatId: String, staleIds: List<String>) {
        val id = _sessionId.value ?: return
        // 同一聊天仍单飞；别的聊天在生成不影响这里（并行聊天）。
        if (_busyChats.value.containsKey(chatId)) return
        if (chatLockedByCall(chatId)) {
            reportError(UiStrings.get(S.wx_call_chat_locked))
            return
        }
        // Same read-only rule as sending: an unsynced phone cannot hold a conversation.
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        // busy 在点下按钮这一刻同步置上：同一聊天的第二次点击在协程启动前就被挡住。
        val startedAt = android.os.SystemClock.elapsedRealtime()
        _busyChats.update { it + (chatId to startedAt) }
        val job = phoneScope.launch { runReply(id, chatId, startedAt, staleIds) }
        replyJobs[chatId] = job
        job.invokeOnCompletion { if (replyJobs[chatId] === job) replyJobs.remove(chatId) }
    }

    /** 每个聊天在途回复的 Job（「停止」钮）：取消即中止请求（适配器 callGuard 随取消 cancel socket）。 */
    private val replyJobs = mutableMapOf<String, kotlinx.coroutines.Job>()

    /**
     * 模块（陌生人临时会话等）发起的一轮回复复用同一条忙态 / 计时 / 停止管线：
     * 已在生成时返回 null。
     */
    override fun beginReplyRound(chatId: String): Long? {
        if (_busyChats.value.containsKey(chatId)) return null
        val startedAt = android.os.SystemClock.elapsedRealtime()
        _busyChats.update { it + (chatId to startedAt) }
        return startedAt
    }

    override fun endReplyRound(chatId: String, startedAt: Long, recordDuration: Boolean) {
        _busyChats.update { it - chatId }
        if (recordDuration) {
            val sec = ((android.os.SystemClock.elapsedRealtime() - startedAt) / 1000L).toInt().coerceAtLeast(1)
            _replyDurations.update { it + (chatId to sec) }
        }
    }

    override fun trackReplyJob(chatId: String, job: kotlinx.coroutines.Job) {
        replyJobs[chatId] = job
        job.invokeOnCompletion { if (replyJobs[chatId] === job) replyJobs.remove(chatId) }
    }

    /**
     * 「停止」：取消 [chatId] 这轮在途回复——协程取消经适配器的 callGuard 立即 cancel OkHttp
     * 阻塞读，消息不落地；busy 与耗时条当场解除，可重新点「生成回复」。没有在途回复时是空操作。
     */
    fun cancelReply(chatId: String) {
        // The UI owns its wait. Also notify the selected provider, which may own an external task.
        nativeCancelReply(chatId)
        submit(Services.WECHAT_CHAT, "stop") { put("chatId", chatId) }
    }

    internal fun nativeCancelReply(chatId: String) {
        replyJobs.remove(chatId)?.cancel()
        _busyChats.update { it - chatId }
        _replyDurations.update { it - chatId }
    }

    /** 该聊天是否被一场进行中的视频通话占着（通话里不能发私聊消息/要回复）。 */
    private fun chatLockedByCall(chatId: String): Boolean {
        val call = _videoCall.value ?: return false
        return call.chatId == chatId && !call.endedNotice
    }

    /**
     * 「＋」→ 重新生成：撤掉最近一轮 AI 回复（[staleIds] 是点下去那一刻的
     * [WechatPromptKit.lastReplyIds]，见 [app.tellev.feature.wechat.WechatChatWindow]），再对
     * 那批待回复的用户消息重新要一次。逐条走 [WechatReplyAssembler.deletedMessage]：导入
     * 记录同步清理，正文楼层不会再把撤掉的导回来。点下去到落地之间列表变了也没关系——
     * 删的是 id，新到的消息不在其中。生成中不动。
     */
    fun regenerateReply(chatId: String, staleIds: List<String>) {
        if (staleIds.isNotEmpty()) requestReply(chatId, staleIds.toList())
    }

    /**
     * Manual media retry from a failed bubble. The bubble must show "generating" at once
     * (status written and the state refreshed before the picture is requested) — otherwise it
     * stays a failed slot the user can tap again, queuing one generation per tap. A message
     * that is already pending / generating is left alone.
     */
    fun retryMedia(chatId: String, messageId: String) {
        val id = _sessionId.value ?: return
        val status = _data.value.chat(chatId)?.messages?.firstOrNull { it.id == messageId }?.mediaStatus
        if (status == WX_MEDIA_GENERATING || status == WX_MEDIA_PENDING) return
        viewModelScope.launch {
            // comms 落完 GENERATING 就回调重读：转圈先画出来，图出来后再刷一次。
            val settled = comms.generateMedia(id, chatId, messageId, onStarted = { _data.value = readPhone(id) })
            if (settled != null) _data.value = settled
        }
    }

    // ----------------------------------------------------------------------
    // 「+」面板：红包 / 转账 / AI 代发
    // ----------------------------------------------------------------------

    /** The wallet fields the user may edit by hand (钱包页点数字改）。 */
    enum class WalletField { BALANCE, ASSETS, DEBT }

    /** 「我」发红包：金额（「66.66」）、个数（群聊拼手气份数，单聊传 1）与留言，立即落库为红包消息。 */
    fun sendRedpacket(chatId: String, amountText: String, note: String, count: Int = 1) {
        sendMoney(chatId, amountText, note, WX_MSG_REDPACKET, targetName = "", packetCount = count)
    }

    /** 「我」发转账：群聊时 [targetName] 是收款人的显示名，单聊留空（转给对方）。 */
    fun sendTransfer(chatId: String, amountText: String, note: String, targetName: String) {
        sendMoney(chatId, amountText, note, WX_MSG_TRANSFER, targetName.trim())
    }

    /**
     * 红包 / 转账的共同落库路径：金额解析到分（无效报错）；钱包必须已初始化（没建账
     * 无从校验余额，直接拦下），且零钱足够（[WechatWalletOps] 的推导口径）；消息盖
     * 手机时钟的时间戳。群聊红包按 [packetCount]（用户填的份数）预拆拼手气份额——
     * 份数由发红包的人定，可以少于群人数，抢不到是常态；金额不够每份 1 分直接拦。
     */
    private fun sendMoney(
        chatId: String,
        amountText: String,
        note: String,
        type: String,
        targetName: String,
        packetCount: Int = 1,
    ) {
        val cents = WechatWalletOps.centsOf(amountText)
        if (cents == null) {
            reportError(UiStrings.get(S.wx_error_amount_invalid))
            return
        }
        // 红包/转账不消耗话题卡（文本对不上自然不匹配，当前轮的卡保留）。
        // 视频通话进行中：这个联系人的私聊不能发红包/转账（同文字消息的封锁）。
        if (chatLockedByCall(chatId)) {
            reportError(UiStrings.get(S.wx_call_chat_locked))
            return
        }
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        if (_data.value.wallet == null) {
            reportError(UiStrings.get(S.wx_error_wallet_not_initialized))
            return
        }
        // 拼手气份数：群聊取用户填的个数（夹在 1 和群人数之间），单聊整份。
        val group = type == WX_MSG_REDPACKET && _data.value.chats.firstOrNull { it.id == chatId }?.type == WX_CHAT_GROUP
        val memberCount = _data.value.chats.firstOrNull { it.id == chatId }?.memberIds?.size ?: 1
        val shareCount = if (group) packetCount.coerceIn(1, memberCount.coerceAtLeast(1)) else 1
        if (group && cents < shareCount) {
            reportError(UiStrings.get(S.wx_error_redpacket_split, shareCount))
            return
        }
        val balance = WechatWalletOps.balanceCents(_data.value) ?: 0L
        if (balance - cents < 0L) {
            reportError(UiStrings.get(S.wx_error_insufficient, WechatWalletOps.format(balance)))
            return
        }
        viewModelScope.launch {
            updatePhone { current ->
                val chat = current.chats.firstOrNull { it.id == chatId } ?: return@updatePhone current
                // 群聊红包 = 拼手气：份数 = 用户填的个数，发送瞬间系统随机拆好（AI 抢红包时按
                // 先后依次对应份额，页面在领取前不显示明细）。
                val shares = if (type == WX_MSG_REDPACKET && chat.type == WX_CHAT_GROUP) {
                    WechatWalletOps.luckyShares(cents, shareCount)
                } else {
                    emptyList()
                }
                val message = WxMessage(
                    id = newMessageId(),
                    senderId = WX_ME,
                    type = type,
                    amount = WechatWalletOps.amountText(cents),
                    note = note.trim(),
                    targetName = targetName,
                    shares = shares,
                    createdAtMillis = current.nowMillis,
                )
                current.copy(chats = current.chats.map {
                    if (it.id != chatId) it else chat.copy(messages = chat.messages + message)
                })
            }
        }
    }

    /**
     * 「AI 代发」：按指令生成我的消息并直接发出。不预览（发完可长按编辑 / 删除）；之后
     * 仍由用户点「生成回复」。与「生成回复」互斥（同一个 busy），代发期间输入栏上方显示
     * 「正在代写…」。图片在 viewModelScope 里后台生成，每张落地刷新一次。
     */
    fun composeForMe(chatId: String, instruction: String) {
        val id = _sessionId.value ?: return
        // 同一聊天单飞；其他聊天可以同时代发（并行聊天）。
        if (_busyChats.value.containsKey(chatId) || _composingChats.value.contains(chatId)) return
        val trimmed = instruction.trim()
        if (trimmed.isEmpty()) return
        if (chatLockedByCall(chatId)) {
            reportError(UiStrings.get(S.wx_call_chat_locked))
            return
        }
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        _composingChats.update { it + chatId }
        _busyChats.update { it + (chatId to android.os.SystemClock.elapsedRealtime()) }
        viewModelScope.launch {
            try {
                val result = comms.composeForMe(
                    id, chatId, trimmed,
                    mediaScope = viewModelScope,
                    onMediaSettled = { if (_sessionId.value == id) _data.value = readPhone(id) },
                )
                if (!result.ok) {
                    reportError(result.error)
                } else if (result.dropped.isNotEmpty()) {
                    // 部分行没发出：说清为什么（替对方写 / 金额无效 / 零钱不足），消息照常已发。
                    val reasons = result.dropped.map { dropped ->
                        UiStrings.get(
                            when (dropped.reason) {
                                WechatProxySendOps.DropReason.NOT_ME -> S.wx_compose_drop_not_me
                                WechatProxySendOps.DropReason.BAD_AMOUNT -> S.wx_compose_drop_amount
                                WechatProxySendOps.DropReason.NO_WALLET -> S.wx_compose_drop_no_wallet
                                WechatProxySendOps.DropReason.OVER_BALANCE -> S.wx_compose_drop_balance
                            },
                        )
                    }.distinct()
                    _skippedNotice.value = UiStrings.get(S.wx_compose_dropped, result.dropped.size, reasons.joinToString("、"))
                }
                _data.value = readPhone(id)
            } finally {
                _busyChats.update { it - chatId }
                _composingChats.update { it - chatId }
            }
        }
    }

    // ----------------------------------------------------------------------
    // 钱包
    // ----------------------------------------------------------------------

    /**
     * 钱包初始化 / 重新初始化（[WechatComms.initializeWallet]）：整体替换资产档案，
     * 记账起点推到此刻。生成中按钮转圈；失败报 snackbar，旧档案不动。
     */
    fun initializeWallet() {
        val id = _sessionId.value ?: return
        if (_initializingWallet.value) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        viewModelScope.launch {
            _initializingWallet.value = true
            val result = comms.initializeWallet(id)
            _initializingWallet.value = false
            if (!result.ok) reportError(result.error)
            _data.value = readPhone(id)
        }
    }

    /** 手改钱包的三个数字：零钱改的是基数（起点后的增减由推导叠加），总资产改完重锚定现金锚点，负债直接写。 */
    fun editWallet(field: WalletField, amountText: String) {
        if (_data.value.wallet == null) return
        // 零钱 / 负债允许改成 0（centsOf 只收正数），其余无效值照常报错。
        val cents = WechatWalletOps.centsOf(amountText)
            ?: amountText.trim().takeIf { it.matches(Regex("""[¥￥]?0+(\.0+)?元?""")) }?.let { 0L }
            ?: run {
                reportError(UiStrings.get(S.wx_error_amount_invalid))
                return
            }
        viewModelScope.launch {
            updatePhone { current ->
                val wallet = current.wallet ?: return@updatePhone current
                current.copy(
                    wallet = when (field) {
                        WalletField.BALANCE -> WechatWalletOps.withEditedBalance(wallet, current, cents)
                        // 总资产含零钱：改完以「改时的零钱」重锚定，之后零钱增减继续带动总资产。
                        WalletField.ASSETS -> wallet.copy(
                            totalAssetsCents = cents,
                            cashAtInitCents = WechatWalletOps.balanceCents(current) ?: wallet.cashAtInitCents,
                        )
                        WalletField.DEBT -> wallet.copy(debtCents = cents)
                    },
                )
            }
        }
    }

    /** The user opened a red packet. */
    fun claimRedpacket(chatId: String, messageId: String) {
        // 群拼手气（不管谁发）：点一下领下一份，被抢完了只补一条「手慢了」的系统行；
        // 整额红包（单聊、旧数据）和我发的走原来的整条领取。
        val message = _data.value.chats.firstOrNull { it.id == chatId }?.messages?.firstOrNull { it.id == messageId }
        if (message != null && message.senderId != WX_ME &&
            message.type == WX_MSG_REDPACKET && message.shares.isNotEmpty()
        ) {
            viewModelScope.launch {
                updatePhone { current ->
                    WechatReplyAssembler.claimByMe(
                        current, chatId, messageId,
                        claimedNotice = { sender, cents ->
                            UiStrings.get(S.wx_sys_redpacket_group_claimed, sender, WechatWalletOps.amountText(cents))
                        },
                        missedNotice = { sender -> UiStrings.get(S.wx_sys_redpacket_missed, sender) },
                        nowMillis = current.nowMillis,
                    )
                }
            }
        } else {
            actOnMessage(chatId, messageId, WX_ACTION_CLAIMED)
        }
    }

    /** The user accepted (or returned) a transfer. */
    fun answerTransfer(chatId: String, messageId: String, accept: Boolean) =
        actOnMessage(chatId, messageId, if (accept) WX_ACTION_ACCEPTED else WX_ACTION_RETURNED)

    /**
     * Mark the user's action on a red packet / transfer and leave a system line behind it, so
     * the bubble shows the outcome and the model — who sees that line in the chat history —
     * knows it happened.
     */
    private fun actOnMessage(chatId: String, messageId: String, action: String) {
        viewModelScope.launch {
            // The persisted notice names the user as the phone shows them (inherited persona
            // name when no nickname is stored) — the transform itself is not suspend.
            val myName = _data.value.userInfo.nickname
            updatePhone { current ->
                val chat = current.chats.firstOrNull { it.id == chatId } ?: return@updatePhone current
                val message = chat.messages.firstOrNull { it.id == messageId } ?: return@updatePhone current
                if (message.actionState.isNotEmpty()) return@updatePhone current
                val sender = if (message.senderId == WX_ME) myName
                else current.contact(message.senderId)?.displayName() ?: message.senderName
                val notice = when (action) {
                    WX_ACTION_CLAIMED -> UiStrings.get(S.wx_sys_redpacket_claimed, sender)
                    WX_ACTION_ACCEPTED -> UiStrings.get(S.wx_sys_transfer_accepted, sender)
                    else -> UiStrings.get(S.wx_sys_transfer_returned, sender)
                }
                val acted = message.copy(actionState = action)
                val messages = chat.messages.map { if (it.id == messageId) acted else it } + WxMessage(
                    id = newMessageId(),
                    senderId = "",
                    type = WX_MSG_SYSTEM,
                    text = notice,
                    // The notice sits on the story's timeline, not the real one.
                    createdAtMillis = current.nowMillis,
                )
                current.copy(chats = current.chats.map { if (it.id == chatId) chat.copy(messages = messages) else it })
            }
        }
    }

    /**
     * 回复落地后，把带「回复后自动生成语音」开关的联系人的新语音消息排进 TTS 后台队列
     * （[TtsRuntime.prefetch]），一条接一条合成进缓存；手动点语音走
     * [TtsRuntime.synthesizeInteractive] 插队，正在生成的同一 key 任务直接复用。
     * [seenIds] 是落地前的消息 id 快照，新消息 = 不在快照里；[chatId] 非空只扫该窗口。
     */
    private fun prefetchNewVoices(data: WechatData, seenIds: Set<String>, chatId: String? = null) {
        val tts = ttsRuntime ?: return
        if (!canUseVoice() || !tts.settings.value.isReady()) return
        val chats = if (chatId != null) listOfNotNull(data.chat(chatId)) else data.chats
        for (chat in chats) {
            for (msg in chat.messages) {
                if (msg.id in seenIds) continue
                if (msg.type != WX_MSG_VOICE || msg.senderId == WX_ME) continue
                // 与聊天窗口取联系人同口径：群聊按发送人，单聊发送人查不到时回退窗口对象。
                val contact = data.contact(msg.senderId)
                    ?: (if (chat.type == WX_CHAT_SINGLE) data.contact(chat.contactId) else null)
                    ?: continue
                if (!contact.ttsAutoGenerate) continue
                // 与语音气泡一致：只读口语正文（[内心] 不进 TTS）。
                val spoken = WechatReplyParser.splitInnerThought(msg.text).first
                if (TtsTextCleaner.speechText(spoken).isBlank()) continue
                enqueueVoicePrefetch(tts, "wx-voice-${msg.id}", contact, spoken)
            }
        }
    }

    /**
     * 视频通话回复落地后，把该场通话里 AI 新说的台词（[WX_MSG_TEXT] / [WX_MSG_QUOTE]）排进
     * TTS 后台队列；key 用通话页的 `wx-call-<id>`，手动点播直接复用同一任务/缓存。
     * 与通话页气泡同口径：传 `msg.text` 原文，联系人同样取自发送人（回退窗口联系人）。
     */
    private fun prefetchNewCallVoices(data: WechatData, chatId: String, callId: String, seenIds: Set<String>) {
        val tts = ttsRuntime ?: return
        if (!canUseVoice() || !tts.settings.value.isReady()) return
        val chat = data.chat(chatId) ?: return
        val chatContact = data.contact(chat.contactId)
        for (msg in chat.messages) {
            if (msg.id in seenIds) continue
            if (msg.callId != callId) continue
            if (msg.senderId == WX_ME || msg.act != null) continue
            if (msg.type != WX_MSG_TEXT && msg.type != WX_MSG_QUOTE) continue
            val contact = data.contact(msg.senderId) ?: chatContact ?: continue
            if (!contact.ttsAutoGenerate) continue
            if (TtsTextCleaner.speechText(msg.text).isBlank()) continue
            enqueueVoicePrefetch(tts, "wx-call-${msg.id}", contact, msg.text)
        }
    }

    /**
     * 一条新语音的后台预生成；联系人开了「生成完自动播放」时，合成完成后自动播一次
     * （不打断/重复用户已经手动点了的同一条语音）。
     */
    private fun enqueueVoicePrefetch(tts: TtsRuntime, key: String, contact: WxContact, rawText: String) {
        val voice = contact.ttsVoice.trim()
        if (voice.isBlank()) return
        val owner = phoneScope
        val autoPlay = contact.ttsAutoPlay
        tts.prefetch(
            context = voiceCaller,
            key = key,
            voice = voice,
            rawText = rawText,
            cfgValue = contact.ttsCfg,
            inferenceTimesteps = contact.ttsTimesteps,
            emotionOverride = contact.ttsEmotion,
            isWanted = { owner.isActive && canUseVoice() },
            onReady = if (autoPlay) {
                { file ->
                    // 预生成回调在 IO 线程：播放器切回主线程再操作（与手动点播同线程）。
                    owner.launch {
                        if (!canUseVoice()) return@launch
                        val player = ttsPlayer ?: return@launch
                        val current = player.state.value
                        if (current.key != key || current.phase == TtsPlayPhase.IDLE) {
                            player.play(key = key, synthesize = { file }, onError = {})
                        }
                    }
                }
            } else {
                null
            },
        )
    }

    private suspend fun runReply(sessionId: String, chatId: String, startedAt: Long, staleIds: List<String>) {
        // 新一轮开始：上一轮的定格耗时不带进来（这轮失败时也不显示旧值）。
        _replyDurations.update { it - chatId }
        // 落地前的消息 id 快照：落地后据此找出这轮新来的语音消息做自动预生成。
        val seenIds = _data.value.chat(chatId)?.messages?.mapTo(HashSet()) { it.id }.orEmpty()
        try {
            // 落地那一刻再看人在不在窗口（点下按钮后可能已经退出）：不在 = 未读 + 横幅。
            // 配图在 viewModelScope 里后台生成：busy 在文字落地时即解除，不等 ComfyUI；
            // 每张图出完刷新一次数据，气泡从占位变图。
            val result = comms.replyToChat(
                sessionId, chatId,
                windowOpen = { _openChatId.value == chatId },
                mediaScope = viewModelScope,
                onMediaSettled = { if (_sessionId.value == sessionId) _data.value = readPhone(sessionId) },
            )
            if (result.ok) {
                val sec = ((android.os.SystemClock.elapsedRealtime() - startedAt) / 1000L).toInt().coerceAtLeast(1)
                _replyDurations.update { it + (chatId to sec) }
                // 话题卡开关开着时，回复顺带 3 条下一句（没带 = 清掉旧的）。
                publishChatTopics(chatId, result.topicCards)
            }
            if (!result.ok) reportError(result.error)
            val data = readPhone(sessionId)
            _data.value = data
            if (result.ok) prefetchNewVoices(data, seenIds, chatId)
            if (result.ok && _openChatId.value != chatId) {
                val chat = data.chat(chatId)
                val last = chat?.messages?.lastOrNull()
                // 只写了 [视频来电] 的一轮没有新消息：别把上一条（用户自己的）当新消息播报，
                // 来电由 app 级覆盖层提示。
                val callOnly = result.incomingCall && last?.senderId == WX_ME
                if (chat != null && last != null && last.id !in seenIds && !callOnly) {
                    announceNewMessage(
                        chatId,
                        data.chatDisplayName(chat).ifBlank { UiStrings.get(S.wx_chat_unnamed) },
                        messagePreview(last),
                    )
                }
            }
        } finally {
            if (currentCoroutineContext().isActive) _busyChats.update { it - chatId }
        }
    }

    fun deleteChat(chatId: String) {
        setDraft(chatId, "")
        val id = _sessionId.value ?: return
        phoneScope.launch {
            updatePhone { current ->
                // 删的是活动群时活动自动结束（过滤会话 + 清 groupId，一趟完成，不留「进群」死入口）。
                WechatActivityOps.withChatsRemoved(current, setOf(chatId))
            }
        }
    }

    // ----------------------------------------------------------------------
    // 视频通话（docs/WECHAT_VIDEO_CALL_DESIGN.md）
    // ----------------------------------------------------------------------

    /** 通话专属协程作用域：挂断时整体取消，在途请求与帧随之丢弃（§3.3）。 */
    private var callScope: CoroutineScope? = null

    /** 通话在途回复（接通开场或手动「生成回复」）的 Job：通话页「停止」只取消它，通话继续。 */
    private var callRoundJob: kotlinx.coroutines.Job? = null

    private fun callCoroutineScope(): CoroutineScope =
        callScope ?: childScope(phoneScope).also { callScope = it }

    private fun cancelCallScope() {
        callScope?.cancel()
        callScope = null
        callRoundJob = null
    }

    private var dialJob: Job? = null

    /** 本场通话的帧计数：onFrameSettled 可能在 replyToCall 返回前就回调，按计数差判忙碌。 */
    private var callFramesLaunched = 0
    private var callFramesSettled = 0

    private fun refreshCallFrameBusy() {
        _videoCallFrameBusy.value = callFramesLaunched > callFramesSettled
    }

    /**
     * 透视图生成中的计数（2026-12-21 修正轮）：主帧落地即渲染，透视在后台异步补——
     * 补的这段时间顶栏转圈还要继续转，就靠这组计数。
     */
    private var callXrayLaunched = 0
    private var callXraySettled = 0
    private val _videoCallXrayBusy = MutableStateFlow(false)
    val videoCallXrayBusy: StateFlow<Boolean> = _videoCallXrayBusy

    private fun refreshCallXrayBusy() {
        _videoCallXrayBusy.value = callXrayLaunched > callXraySettled
    }

    /** 通话入口门控（§1.1）：仅私聊 + SINGLE 槽当前档位支持通话（文字版 / 生图版；视频版没有通话）。 */
    fun videoCallAvailable(chat: WxChat): Boolean =
        chat.type == WX_CHAT_SINGLE && tierSupportsCall(_settings.value.slotTier(WechatPromptSlot.SINGLE))

    /**
     * 点「＋」面板的「视频通话」：假振铃 1-2s 后必接通（§1.2），接通即触发对方首轮回复。
     * [openingText] 非空 = 用户填了接通后的第一句话：接通时先落一条带 callId 的用户消息，
     * 首轮由对方接这句话（而不是对方先开口）。
     */
    fun startVideoCall(chatId: String, openingText: String = "") {
        submit(Services.WECHAT_CALL, "start") { put("chatId", chatId); put("openingText", openingText) }
    }

    internal fun nativeStartVideoCall(chatId: String, openingText: String, autoReply: Boolean = true) {
        val sessionId = _sessionId.value ?: return
        if (_videoCall.value != null || _dialingChatId.value != null) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        val chat = _data.value.chat(chatId) ?: return
        if (!videoCallAvailable(chat)) return
        val opening = openingText.trim()
        _dialingChatId.value = chatId
        dialJob = phoneScope.launch {
            delay(1500)
            if (_dialingChatId.value != chatId) return@launch
            _dialingChatId.value = null
            connectCall(sessionId, chatId, chat.contactId, outgoing = true, openingLine = opening, autoReply = autoReply)
        }
    }

    /** 拨打页返回 / 取消：不建通话、不落记录（§5）。 */
    fun cancelDial() {
        submit(Services.WECHAT_CALL, "cancelDial")
    }

    internal fun nativeCancelDial() {
        dialJob?.cancel()
        dialJob = null
        _dialingChatId.value = null
    }

    /** 接听待处理来电：清 pending（不落未接）、建 in 方向通话，对方先开口（§1.4）。 */
    fun acceptIncomingCall() {
        submit(Services.WECHAT_CALL, "accept")
    }

    internal fun nativeAcceptIncomingCall(autoReply: Boolean = true) {
        val sessionId = _sessionId.value ?: return
        val pending = _data.value.pendingVideoCall ?: return
        if (_dialingChatId.value != null) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        phoneScope.launch {
            var chatId = ""
            val stored = updatePhone { current ->
                if (current.pendingVideoCall != pending || !current.timeSynced) return@updatePhone current
                val existing = current.chats.firstOrNull {
                    it.type == WX_CHAT_SINGLE && it.contactId == pending.contactId
                }
                chatId = existing?.id ?: newChatId()
                val cleared = WechatReplyAssembler.withoutPendingCall(current)
                if (existing != null) {
                    cleared
                } else {
                    // 联系人还没有私聊窗口（异常数据）：建一个，通话消息才有地方落。
                    cleared.copy(
                        chats = cleared.chats + WxChat(
                            id = chatId, type = WX_CHAT_SINGLE, contactId = pending.contactId,
                        ),
                    )
                }
            }
            if (!stored || chatId.isBlank()) return@launch
            // Do not end an existing call until this exact incoming call has been claimed.
            endActiveCallForIncoming()
            requestOpenChat(chatId)
            connectCall(sessionId, chatId, pending.contactId, outgoing = false, autoReply = autoReply)
        }
    }

    /** 拒接 / 关掉来电页：清 pending 并落「未接来电」记录（不带 callId，不可点击）。 */
    fun declineIncomingCall() {
        submit(Services.WECHAT_CALL, "decline")
    }

    internal fun nativeDeclineIncomingCall() {
        val pending = _data.value.pendingVideoCall ?: return
        phoneScope.launch {
            updatePhone {
                if (it.pendingVideoCall != pending) return@updatePhone it
                WechatReplyAssembler.withoutPendingCall(it, missedText = UiStrings.get(S.wx_call_missed))
            }
        }
    }

    private fun connectCall(
        sessionId: String,
        chatId: String,
        contactId: String,
        outgoing: Boolean,
        autoReply: Boolean,
        openingLine: String = "",
    ) {
        val callId = "call-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"
        val startedAtMillis = _data.value.nowMillis
        val startedElapsed = android.os.SystemClock.elapsedRealtime()
        val call = WxVideoCall(
            id = callId,
            contactId = contactId,
            direction = if (outgoing) WX_CALL_DIRECTION_OUT else WX_CALL_DIRECTION_IN,
            startedAtMillis = startedAtMillis,
            endedAtMillis = 0L,
            durationSec = 0,
            lastFramePath = "",
        )
        // 用户填的第一句话：和建通话同一次落档，首轮请求前它已经在记录里（带 callId，只在通话页显示）。
        val opening = openingLine.trim()
        val userOpened = outgoing && opening.isNotEmpty()
        phoneScope.launch {
            val stored = updatePhone { current ->
                val withCall = WechatReplyAssembler.withNewCall(current, call)
                if (!userOpened) {
                    withCall
                } else {
                    val message = WechatReplyAssembler.userMessage(current, newMessageId(), opening, current.nowMillis)
                        .copy(callId = callId)
                    withCall.copy(chats = withCall.chats.map { chat ->
                        if (chat.id != chatId) chat else chat.copy(messages = chat.messages + message)
                    })
                }
            }
            if (!stored || _sessionId.value != sessionId) return@launch
            callFramesLaunched = 0
            callFramesSettled = 0
            _videoCallFrameBusy.value = false
            val session = VideoCallSession(
                callId = callId,
                chatId = chatId,
                contactId = contactId,
                outgoing = outgoing,
                userOpened = userOpened,
                startedAtMillis = startedAtMillis,
                startedElapsed = startedElapsed,
            )
            _videoCall.value = session
            if (!autoReply) return@launch
            val startedAt = android.os.SystemClock.elapsedRealtime()
            callRoundJob = callCoroutineScope().launch { runCallRound(session, opening = true, startedAt = startedAt) }
        }
    }

    /**
     * 通话页发一句：落带 callId 的用户消息，不自动请求（同私聊窗口：可连发多条，
     * 再点「生成回复」要一轮）。生成中也可以继续发送（只入列，不并发请求）。
     */
    fun sendCallMessage(text: String) {
        submit(Services.WECHAT_CALL, "message") { put("text", text) }
    }

    internal fun nativeSendCallMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val session = _videoCall.value ?: return
        if (session.endedNotice) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        phoneScope.launch {
            updatePhone { current ->
                val message = WechatReplyAssembler.userMessage(current, newMessageId(), trimmed, current.nowMillis)
                    .copy(callId = session.callId)
                current.copy(chats = current.chats.map { chat ->
                    if (chat.id != session.chatId) chat else chat.copy(messages = chat.messages + message)
                })
            }
        }
    }

    /**
     * 每场通话最近一次可连发动作（戳一戳 / ❤️）触发的真实时钟时刻（System.currentTimeMillis）：
     * 手机时钟在通话里不走，连发的 1.5s 窗口只能按真实流逝算。**每次触发都刷新**——窗口
     * 从最近一次触发起算，长按脉冲间隔 140ms，多久都合在同一条里；挂断 / 结束时清掉。
     */
    private val callActionAt = mutableMapOf<String, Long>()

    /**
     * 通话动作条的一颗（§8.5）：把动作句落一条带 callId 的动作消息（act 标 id），进下一轮
     * 上下文，不自动请求。可连发的动作（戳一戳 / ❤️，长按按 140ms 脉冲自动触发）有合并：
     * 最后一条未被回复的同类动作 1.5s 内再触发，改写它成计数句（「（连戳了你 N 下）」/
     * 「（连发了 N 个爱心）」），计数递增、没有上限——生成中途被改写的那条，在途请求用的
     * 是旧版本，下一轮自然带上新版本。其余动作每次新开一条。
     */
    /**
     * 通话动作条的一颗（§8.5，2026-12-21 修正轮简化）：动作条只剩纯提示词类动作
     * （凑近 / 沉默 / 自定义），每次点击新开一条动作消息，不自动请求。
     * 互动型道具（戳一戳 / 爱心）走 [sendCallProp]，连发合并在那边做。
     */
    fun sendCallAction(action: WxCallAction) {
        sendCallAct(action.id, action.text)
    }

    /** 通话动作条当前生效的清单：设置里的自定义，null（或空）用内置默认。 */
    fun callActions(settings: WechatSettings): List<WxCallAction> = WechatCallActions.effective(settings.callActions)

    /**
     * 通话设备动作 / 道具的落库（2026-12-21 通话三期）：act 标 id、[text] 是进上下文的
     * 句子（设备动作句用真实昵称写明是谁的状态变化；道具句是 `[prop:名]` 原文）。
     * 不自动请求（同动作条：进下一轮）。
     */
    fun sendCallAct(actId: String, text: String) {
        submit(Services.WECHAT_CALL, "act") { put("actId", actId); put("text", text) }
    }

    internal fun nativeSendCallAct(actId: String, text: String) {
        val session = _videoCall.value ?: return
        if (session.endedNotice) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        phoneScope.launch {
            updatePhone { current ->
                val message = WechatReplyAssembler.userMessage(current, newMessageId(), text, current.nowMillis)
                    .copy(callId = session.callId, act = actId)
                current.copy(chats = current.chats.map { chat ->
                    if (chat.id != session.chatId) chat else chat.copy(messages = chat.messages + message)
                })
            }
        }
    }

    /** 我的展示名（设备动作句里的「谁」）：用户拍板用明确的名字，不用你我指代。 */
    private fun callMyName(): String = _data.value.userInfo.nickname.ifBlank { "User" }

    /** 闭麦（真开关，2026-12-21 通话三期）：开着时输入框禁发台词；切换各落一条设备动作。 */
    fun setCallMuted(muted: Boolean) {
        submit(Services.WECHAT_CALL, "mute") { put("muted", muted) }
    }

    internal fun nativeSetCallMuted(muted: Boolean) {
        val session = _videoCall.value ?: return
        if (session.endedNotice || session.muted == muted) return
        _videoCall.value = session.copy(muted = muted)
        val name = callMyName()
        sendCallAct(
            if (muted) WX_CALL_ACT_MIC_OFF else WX_CALL_ACT_MIC_ON,
            UiStrings.get(if (muted) S.wx_call_act_mic_off else S.wx_call_act_mic_on, name),
        )
    }

    /** 切后置（纯提示词仿真）：[target] = 镜头对着什么（可空，空按「周围环境」写）。 */
    fun setCallCameraRear(rear: Boolean, target: String) {
        submit(Services.WECHAT_CALL, "camera") { put("rear", rear); put("target", target) }
    }

    internal fun nativeSetCallCameraRear(rear: Boolean, target: String) {
        val session = _videoCall.value ?: return
        if (session.endedNotice || session.camRear == rear) return
        _videoCall.value = session.copy(camRear = rear)
        val name = callMyName()
        sendCallAct(
            if (rear) WX_CALL_ACT_CAM_REAR else WX_CALL_ACT_CAM_FRONT,
            if (rear) {
                UiStrings.get(S.wx_call_act_cam_rear, name, target.ifBlank { UiStrings.get(S.wx_call_act_cam_rear_default) })
            } else {
                UiStrings.get(S.wx_call_act_cam_front, name)
            },
        )
    }

    /** 截屏（纯提示词仿真）：落一条「截了你的画面」，app 不真的截图。 */
    fun sendCallScreenshot() {
        submit(Services.WECHAT_CALL, "screenshot")
    }

    internal fun nativeSendCallScreenshot() {
        val session = _videoCall.value ?: return
        if (session.endedNotice) return
        sendCallAct(WX_CALL_ACT_SCREENSHOT, UiStrings.get(S.wx_call_act_screenshot, callMyName()))
    }

    /** 遮挡镜头（纯提示词仿真，toggle）：开 = 对方看到的画面黑了；关 = 移开恢复。 */
    fun setCallCovered(covered: Boolean) {
        submit(Services.WECHAT_CALL, "cover") { put("covered", covered) }
    }

    internal fun nativeSetCallCovered(covered: Boolean) {
        val session = _videoCall.value ?: return
        if (session.endedNotice || session.covered == covered) return
        _videoCall.value = session.copy(covered = covered)
        val name = callMyName()
        sendCallAct(
            if (covered) WX_CALL_ACT_COVER_ON else WX_CALL_ACT_COVER_OFF,
            UiStrings.get(if (covered) S.wx_call_act_cover_on else S.wx_call_act_cover_off, name),
        )
    }

    /**
     * 一条待播的 AI 道具特效（2026-12-21 修正轮）：VM 排队、通话页顺序消费——最小化时
     * 页面不在场，特效攒在队列里，展开后按间隔逐个补播。
     */
    data class CallPropFx(val key: Long, val propId: String, val count: Int)

    private val _callPropFxQueue = MutableStateFlow<List<CallPropFx>>(emptyList())
    val callPropFxQueue: StateFlow<List<CallPropFx>> = _callPropFxQueue
    private var callPropFxKey = 0L

    /** 通话页播完一条 AI 道具特效后回调消费。 */
    fun consumeCallPropFx(key: Long) {
        _callPropFxQueue.value = _callPropFxQueue.value.filterNot { it.key == key }
    }

    /**
     * 道具（2026-12-21 修正轮，戳一戳 / 爱心已从动作条归入道具）：落一条 `[prop:名[:次数]]`
     * 消息（act = `prop:名[:N]`），特效由通话页当场播。戳一戳按住连计数、松手带总次数发一次
     * （[count] = 计到的次数，默认 1）；戳一戳 / 爱心可连发合并：1.5s 窗口内重复点不改开新条，
     * 改写已那条的次数（act 与 `[prop:]` 文本同步带计数）。
     */
    fun sendCallProp(propId: String, count: Int = 1) {
        submit(Services.WECHAT_CALL, "prop") { put("propId", propId); put("count", count) }
    }

    internal fun nativeSendCallProp(propId: String, count: Int) {
        val prop = WxCallProps.byId(propId) ?: return
        val session = _videoCall.value ?: return
        if (session.endedNotice) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        val add = count.coerceAtLeast(1)
        val mergeable = WechatCallActions.mergeableProp(WxCallProps.actOf(prop))
        phoneScope.launch {
            val wallNow = System.currentTimeMillis()
            updatePhone { current ->
                val chat = current.chat(session.chatId) ?: return@updatePhone current
                val target = if (mergeable != null) {
                    WechatCallActions.mergeTarget(
                        chat, session.callId, prop,
                        lastActionAtMillis = callActionAt[session.callId] ?: 0L,
                        wallNowMillis = wallNow,
                    )
                } else null
                if (target != null) {
                    val total = WxCallProps.parseAct(target.act).second + add
                    WechatReplyAssembler.editedMessage(
                        current, session.chatId, target.id,
                        WxCallProps.textOf(prop, total),
                        act = WxCallProps.actOf(prop, total),
                    )
                } else {
                    val message = WechatReplyAssembler.userMessage(current, newMessageId(), WxCallProps.textOf(prop, add), current.nowMillis)
                        .copy(callId = session.callId, act = WxCallProps.actOf(prop, add))
                    current.copy(chats = current.chats.map { chat ->
                        if (chat.id != session.chatId) chat else chat.copy(messages = chat.messages + message)
                    })
                }
            }
            if (mergeable != null) callActionAt[session.callId] = System.currentTimeMillis()
        }
    }

    /** 透视开关（输入框内）：点一下常开，每轮回复都带透视规则，直到用户再点一下关掉。 */
    fun toggleCallXray() {
        submit(Services.WECHAT_CALL, "alternate")
    }

    internal fun nativeToggleCallXray() {
        val session = _videoCall.value ?: return
        if (session.endedNotice) return
        _videoCall.value = session.copy(xrayOn = !session.xrayOn)
    }

    /** Built-in and installed phone pages update the same contact through host.wechat. */
    fun saveCallBackground(contactId: String, bytes: ByteArray, extension: String) =
        setCallBackground(contactId, bytes, extension)

    fun clearCallBackground(contactId: String) = setCallBackground(contactId, null, "")

    private fun setCallBackground(contactId: String, bytes: ByteArray?, extension: String) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            val result = attemptPhoneOperation { moduleClient.setBackground(id, contactId, bytes, extension) }
            if (_sessionId.value != id) return@launch
            if (result.isSuccess) refreshPhone(id) else reportError(UiStrings.get(S.wx_error_data_unreadable))
        }
    }

    /** 通话页「生成回复」：对用户在本场通话里连发的所有待回复消息要一轮回复。 */
    fun generateCallReply() {
        submit(Services.WECHAT_CALL, "generate")
    }

    internal fun nativeGenerateCallReply() {
        val session = _videoCall.value ?: return
        if (session.endedNotice) return
        if (_videoCallBusyChatId.value != null) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        val chat = _data.value.chat(session.chatId) ?: return
        if (WechatPromptKit.latestUserMessages(chat).none { it.callId == session.callId }) return
        val startedAt = android.os.SystemClock.elapsedRealtime()
        callRoundJob = callCoroutineScope().launch { runCallRound(session, opening = false, startedAt = startedAt) }
    }

    /**
     * 通话页「停止」：中止本轮在途回复（取消经适配器 callGuard 立即 cancel 阻塞读），忙碌
     * 当场解除、通话不挂断；待回复消息还在，可重新点「生成回复」。
     */
    fun cancelCallRound() {
        submit(Services.WECHAT_CALL, "stop")
    }

    internal fun nativeCancelCallRound() {
        callRoundJob?.cancel()
        callRoundJob = null
        _videoCallBusyChatId.value = null
        val callId = _videoCall.value?.callId
        if (callId != null) _callReplyDurations.update { it - callId }
    }

    private suspend fun runCallRound(
        session: VideoCallSession,
        opening: Boolean,
        startedAt: Long = android.os.SystemClock.elapsedRealtime(),
    ) {
        val sessionId = _sessionId.value ?: return
        if (_videoCall.value?.callId != session.callId) return
        val scope = callCoroutineScope()
        // 透视开关（xrayOn）常开：发请求时不复位，眼睛亮着就一直生效，直到用户再点一下关掉。
        _videoCallBusyChatId.value = session.chatId
        // 新一轮开始：上一轮的定格耗时不带进来（这轮失败时也不显示旧值）。
        _callReplyDurations.update { it - session.callId }
        // 落地前的消息 id 快照：落地后据此找出这轮新来的通话台词做自动预生成。
        val seenIds = _data.value.chat(session.chatId)?.messages?.mapTo(HashSet()) { it.id }.orEmpty()
        var result: WechatComms.CallRoundResult? = null
        try {
            result = comms.replyToCall(
                sessionId = sessionId,
                chatId = session.chatId,
                callRound = WechatComms.VideoCallRound(
                    callId = session.callId,
                    elapsedMillis = android.os.SystemClock.elapsedRealtime() - session.startedElapsed,
                    opening = opening,
                    outgoing = session.outgoing,
                    userOpened = opening && session.userOpened,
                    lastFramePrompt = session.lastFramePrompt,
                    lastXrayPrompt = session.lastXrayPrompt,
                    xrayOn = session.xrayOn,
                ),
                windowOpen = { _sessionId.value == sessionId && _openChatId.value == session.chatId },
                mediaScope = scope,
                onFrameSettled = {
                    refreshPhone(sessionId)
                    callFramesSettled++
                    refreshCallFrameBusy()
                    releaseCallScopeIfIdle()
                },
                onXrayStarted = {
                    callXrayLaunched++
                    refreshCallXrayBusy()
                },
                onXraySettled = {
                    refreshPhone(sessionId)
                    callXraySettled++
                    refreshCallXrayBusy()
                },
            )
        } finally {
            if (currentCoroutineContext().isActive) _videoCallBusyChatId.value = null
        }
        val res = result ?: return
        refreshPhone(sessionId)
        val live = _videoCall.value?.takeIf { it.callId == session.callId } ?: return
        if (res.framePrompt != null) {
            callFramesLaunched++
            refreshCallFrameBusy()
        }
        // AI 用的道具（2026-12-21 修正轮）：进特效队列按顺序播——最小化时页面不在场，
        // 特效攒在队列里，用户展开通话页后才逐个补播（间隔由通话页控制）。
        res.props.forEach { (prop, count) ->
            _callPropFxQueue.value = _callPropFxQueue.value + CallPropFx(++callPropFxKey, prop.id, count)
        }
        // 帧链延续（本轮帧成为下一轮的「上一帧」）与话题卡刷新（§8.6）一起落：新回复带了
        // 话题就整体替换，没带就保留上一批。两样都变时一次写完，避免中间态闪两帧。
        // 最小化期间收到新回复（带新 id 的 AI 通话消息 / 帧）置未读标记，小窗闪动提示。
        val freshAiReply = res.ok && _data.value.chat(session.chatId)?.messages?.any { m ->
            m.callId == session.callId && m.fromAi && m.senderId != WX_ME && m.id !in seenIds
        } == true
        val markedUnread = live.unreadReply || (live.minimized && freshAiReply)
        if (res.framePrompt != null || res.topicCards.isNotEmpty() || markedUnread != live.unreadReply) {
            _videoCall.value = live.copy(
                lastFramePrompt = res.framePrompt ?: live.lastFramePrompt,
                lastXrayPrompt = res.frameXrayPrompt ?: live.lastXrayPrompt,
                topicCards = res.topicCards.ifEmpty { live.topicCards },
                unreadReply = markedUnread,
            )
        }
        if (!res.ok) {
            reportError(res.error)
            return
        }
        val sec = ((android.os.SystemClock.elapsedRealtime() - startedAt) / 1000L).toInt().coerceAtLeast(1)
        _callReplyDurations.update { it + (session.callId to sec) }
        prefetchNewCallVoices(_data.value, session.chatId, session.callId, seenIds)
        if (res.hangup) endCallByAi(live)
    }

    /**
     * 用户挂断（红钮）：结束并落「通话时长」记录（§1.5）。会话先带总结挂住——通话页显示
     * 「通话已结束 · mm:ss · N 句对话」卡片，[CALL_SUMMARY_MILLIS] 后自动退出（与对方挂断一致）。
     */
    fun hangUpVideoCall() {
        submit(Services.WECHAT_CALL, "hangup")
    }

    internal fun nativeHangUpVideoCall() {
        val session = _videoCall.value ?: return
        if (session.endedNotice) return
        cancelCallScope()
        _videoCallBusyChatId.value = null
        callFramesLaunched = 0
        callFramesSettled = 0
        _videoCallFrameBusy.value = false
        callXrayLaunched = 0
        callXraySettled = 0
        _videoCallXrayBusy.value = false
        writeCallEnded(session)
        _videoCall.value = session.copy(endedNotice = true, minimized = false, summary = callSummary(session))
        phoneScope.launch {
            delay(CALL_SUMMARY_MILLIS)
            if (_videoCall.value?.callId == session.callId) {
                _callReplyDurations.update { it - session.callId }
                _videoCall.value = null
            }
            releaseCallScopeIfIdle()
        }
    }

    /** 最小化：通话继续，微信内显示悬浮小窗（点它回全屏）。 */
    fun minimizeVideoCall() {
        submit(Services.WECHAT_CALL, "minimize")
    }

    internal fun nativeMinimizeVideoCall() {
        val session = _videoCall.value ?: return
        if (session.endedNotice || session.minimized) return
        _videoCall.value = session.copy(minimized = true)
    }

    /** 点悬浮小窗 / 私聊里点「返回通话」：恢复全屏通话页。 */
    fun expandVideoCall() {
        submit(Services.WECHAT_CALL, "expand")
    }

    internal fun nativeExpandVideoCall() {
        val session = _videoCall.value ?: return
        if (!session.minimized) return
        _videoCall.value = session.copy(minimized = false, unreadReply = false)
    }

    /** 小窗已闪动提示过新回复：清掉未读标记。 */
    fun clearCallReplyNotice() {
        val session = _videoCall.value ?: return
        if (!session.unreadReply) return
        _videoCall.value = session.copy(unreadReply = false)
    }

    /**
     * 聊天窗口销毁（返回 / 切窗口 / 离开微信）：拨打中取消；通话中不再挂断——
     * 通话浮层已上移到微信层，离开窗口只会看到最小化小窗（§1.5 修订）。
     */
    fun onChatWindowClosed(chatId: String) {
        if (_dialingChatId.value == chatId) cancelDial()
        val call = _videoCall.value
        if (call != null && call.chatId == chatId && !call.endedNotice) minimizeVideoCall()
    }

    /**
     * 接听新来电前结束当前通话：清理在途请求与帧；已由对方挂断（endedNotice）的只清状态，
     * 正常通话补落「通话时长」记录。
     */
    private fun endActiveCallForIncoming() {
        val session = _videoCall.value ?: return
        cancelCallScope()
        _videoCallBusyChatId.value = null
        callFramesLaunched = 0
        callFramesSettled = 0
        _videoCallFrameBusy.value = false
        callXrayLaunched = 0
        callXraySettled = 0
        _videoCallXrayBusy.value = false
        _callReplyDurations.update { it - session.callId }
        _videoCall.value = null
        if (!session.endedNotice) writeCallEnded(session)
    }

    /** 对方在回复里写了 [挂断]：落记录、页面提示「通话已结束」，1.5s 后自动退出（§1.5）。 */
    private fun endCallByAi(session: VideoCallSession) {
        if (_videoCall.value?.callId != session.callId) return
        writeCallEnded(session)
        _videoCall.value = session.copy(endedNotice = true, minimized = false, summary = callSummary(session))
        phoneScope.launch {
            delay(CALL_SUMMARY_MILLIS)
            if (_videoCall.value?.callId == session.callId) {
                _callReplyDurations.update { it - session.callId }
                _videoCall.value = null
            }
            releaseCallScopeIfIdle()
        }
    }

    /** 总结卡片的停留时长：要让「通话 mm:ss · N 句对话」读得完。 */
    private val CALL_SUMMARY_MILLIS = 2600L

    /** 本场通话的总结：时长按真实流逝，句数按带 callId 的双方台词（帧图不算；动作胶囊 §8.5 也不算）。 */
    private fun callSummary(session: VideoCallSession): WechatViewModel.CallSummary {
        val elapsed = (android.os.SystemClock.elapsedRealtime() - session.startedElapsed).coerceAtLeast(0L)
        val lines = _data.value.chat(session.chatId)?.messages?.count {
            it.callId == session.callId && it.act == null && (it.type == WX_MSG_TEXT || it.type == WX_MSG_QUOTE)
        } ?: 0
        return CallSummary(durationSec = (elapsed / 1000L).toInt(), lines = lines)
    }

    private fun writeCallEnded(session: VideoCallSession) {
        callActionAt.remove(session.callId)
        val elapsed = (android.os.SystemClock.elapsedRealtime() - session.startedElapsed).coerceAtLeast(0L)
        // 记录行的时刻与微信时间同一个来源（当前 nowMillis；兜底不低于接通锚点，防时钟被拨
        // 回）——视频通话本质也是私聊，时间只由回复轮推进，挂断不再按「锚点 + 真实流逝」另算
        // 一套。收尾顺手把微信时间推到结束点（只前进）：之后的消息不会排到记录行前面。
        // 「通话时长 mm:ss」里的数字仍是真实秒数，作为独立参数传下去。
        val text = UiStrings.get(S.wx_call_duration, WechatPromptKit.callClock(elapsed))
        val realSec = (elapsed / 1000L).toInt()
        val transform: (WechatData) -> WechatData = { current ->
            val endedAt = maxOf(current.nowMillis, session.startedAtMillis)
            val updated = WechatReplyAssembler.withEndedCall(current, session.callId, endedAt, text, realSec)
            if (updated === current) current else updated.copy(nowMillis = endedAt)
        }
        // 先乐观更新内存态：挂断瞬间聊天列表/聊天窗就能看到「通话时长」记录，不用等下面
        // 整份 JSON 读改写落盘（JournaledFileWriter 备份 + fsync 可能慢上百毫秒到数秒）。
        val optimistic = transform(_data.value)
        if (optimistic !== _data.value) publishPhone(optimistic)
        phoneScope.launch {
            // 落盘 transform 幂等（withEndedCall 见已有记录不再追加）：乐观态还没落盘时补写。
            updatePhone(transform)
        }
    }

    /** 对方挂断后帧可能还在途：等它落定再释放协程作用域；没有帧在途立即释放。 */
    private fun releaseCallScopeIfIdle() {
        if (_videoCall.value != null) return
        if (callFramesLaunched > callFramesSettled) return
        cancelCallScope()
    }

    /** 切会话 / 解绑：丢弃内存态通话状态（不落记录——旧会话的文档保持原样）。 */
    private fun abandonCallState() {
        nativeCancelDial()
        cancelCallScope()
        callActionAt.clear()
        _videoCallBusyChatId.value = null
        callFramesLaunched = 0
        callFramesSettled = 0
        _videoCallFrameBusy.value = false
        callXrayLaunched = 0
        callXraySettled = 0
        _videoCallXrayBusy.value = false
        _videoCall.value?.let { session -> _callReplyDurations.update { it - session.callId } }
        _videoCall.value = null
    }

    // ----------------------------------------------------------------------
    // Moments
    // ----------------------------------------------------------------------

    /** True while a moments request (refresh or 生成互动) is running. */
    private val _busyMoments = MutableStateFlow(false)
    val busyMoments: StateFlow<Boolean> = _busyMoments

    /** The user entered the moments page: the unseen posts have been seen. */
    fun markMomentsSeen() {
        if (_data.value.momentsUnread <= 0) return
        phoneScope.launch {
            updatePhone { it.copy(momentsUnread = 0) }
        }
    }

    /** The user publishes a text post (v1), dated from the phone clock, awaiting interactions. */
    fun publishMoment(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        phoneScope.launch {
            val now = _data.value.nowMillis
            updatePhone { current -> WechatMomentsOps.userPost(current, newMomentPostId(), trimmed, now) }
        }
    }

    /** The like of the user's own on a post, toggled. */
    fun toggleMomentLike(postId: String) {
        phoneScope.launch { updatePhone { WechatMomentsOps.toggleMyLike(it, postId) } }
    }

    /** The user comments (or replies to [replyTo]) under a post; the post's author now owes a reply. */
    fun commentMoment(postId: String, text: String, replyTo: WxMomentComment? = null) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        phoneScope.launch {
            val now = _data.value.nowMillis
            updatePhone {
                WechatMomentsOps.userComment(it, postId, newMomentCommentId(), trimmed, now, replyTo?.id.orEmpty())
            }
        }
    }

    /** Change what a post says (long-press → 编辑). */
    fun editMomentPost(postId: String, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        phoneScope.launch { updatePhone { WechatMomentsOps.editedPost(it, postId, trimmed) } }
    }

    /** Remove a post; its comments go with it. */
    fun deleteMomentPost(postId: String) {
        phoneScope.launch { updatePhone { WechatMomentsOps.deletedPost(it, postId) } }
    }

    /** Change what a comment says (long-press → 编辑). */
    fun editMomentComment(postId: String, commentId: String, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        phoneScope.launch { updatePhone { WechatMomentsOps.editedComment(it, postId, commentId, trimmed) } }
    }

    /** Remove a comment; the replies to it go with it. */
    fun deleteMomentComment(postId: String, commentId: String) {
        phoneScope.launch { updatePhone { WechatMomentsOps.deletedComment(it, postId, commentId) } }
    }

    /**
     * 下拉刷新: ask the model for 1–3 contacts' new posts. Always triggered from the moments
     * page, so what arrives there is seen at once (nothing is counted unread).
     */
    fun refreshMoments() = runMoments("moments.refresh")

    fun generateMomentInteractions() = runMoments("interactions")

    private fun runMoments(action: String) {
        val id = _sessionId.value ?: return
        if (_busyMoments.value) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        phoneScope.launch {
            _busyMoments.value = true
            try {
                val receipt = moduleClient.action(id, Services.WECHAT_CHAT, action)
                refreshPhone(id)
                if (_sessionId.value != id || receipt == null) return@launch
                val result = receipt.moments()
                if (action == "interactions" && receipt.hasInteractionCounts &&
                    result.addedLikes == 0 && result.addedComments == 0
                ) {
                    reportError(UiStrings.get(S.wx_moments_no_interaction))
                } else {
                    announceMomentsResult(result.addedPosts, result.addedComments)
                    if (result.unrouted > 0) reportMomentsUnrouted(result.unrouted, result.skipped)
                }
            } finally {
                if (isActive) _busyMoments.value = false
            }
        }
    }

    /** Manual retry of a failed moments picture (from the image slot itself). */
    fun retryMomentMedia(postId: String, imageId: String) {
        val status = _data.value.momentPost(postId)?.images?.firstOrNull { it.id == imageId }?.status
        if (status == WX_MEDIA_GENERATING || status == WX_MEDIA_PENDING) return
        submit(Services.WECHAT_CHAT, "moment.media") { put("postId", postId); put("imageId", imageId) }
    }

    // ----------------------------------------------------------------------
    // Contacts & groups
    // ----------------------------------------------------------------------

    /**
     * 就地改一个联系人的部分字段：在 [updatePhone] 里取存档最新值再变换，调用方给的整份
     * 快照不会盖掉并发落档的字段（头像回写等）。聊天窗口 ⋯ 的声音参数快捷调节走这里。
     */
    fun updateContact(contactId: String, transform: (WxContact) -> WxContact) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            updatePhone { current ->
                current.copy(contacts = current.contacts.map {
                    if (it.id == contactId) transform(it) else it
                })
            }
        }
    }

    fun saveContact(contact: WxContact) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            updatePhone { current ->
                val exists = current.contacts.any { it.id == contact.id }
                val contacts = if (exists) {
                    current.contacts.map { if (it.id == contact.id) contact else it }
                } else {
                    current.contacts + contact
                }
                current.copy(contacts = contacts)
            }
        }
    }

    fun deleteContact(contactId: String) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            val previous = readPhone(id).contact(contactId)
            updatePhone { current ->
                // The contact's feed presence leaves with them: their posts, likes and comments.
                with(WechatRelationshipOps) {
                    WechatMomentsOps.cleanupRemovedContacts(
                        current.copy(
                            contacts = current.contacts.filterNot { it.id == contactId },
                            chats = current.chats.filterNot { chat ->
                                chat.type == WX_CHAT_SINGLE && chat.contactId == contactId
                            },
                        ),
                        setOf(contactId),
                    ).withoutRelationshipsOf(setOf(contactId))
                }
            }
            // 头像文件随联系人一起删，别堆在 user/avatars/ 里。
            previous?.let { deleteAvatarFiles(listOf(it.avatarPath, it.avatarOriginalPath)) }
        }
    }

    /** 跑一次联系人的攻略分析（同一时间只跑一个；失败走 snackbar）。 */
    fun analyzeRelationship(contactId: String, trigger: String = WX_REL_TRIGGER_MANUAL) {
        val id = _sessionId.value ?: return
        if (_analyzingContactId.value != null) return
        phoneScope.launch {
            _analyzingContactId.value = contactId
            val before = _data.value.relationships[contactId]?.storyFloorCount
            val receipt = try {
                moduleClient.action(id, Services.WECHAT_RELATIONSHIP, "analyze") {
                    put("contactId", contactId); put("trigger", trigger)
                }
            } finally {
                if (isActive) _analyzingContactId.value = null
            }
            refreshPhone(id)
            // Acknowledging without advancing the floor must never trigger a paid retry loop.
            val after = _data.value.relationships[contactId]?.storyFloorCount
            if (receipt != null && _sessionId.value == id && after != null && after > (before ?: -1)) {
                maybeAutoAnalyze(_storyFloorCount.value)
            }
        }
    }

    private val _analyzingBatch = MutableStateFlow(false)

    /** 批量攻略分析进行中（总览页的按钮状态与禁用都看它）。 */
    val analyzingBatch: StateFlow<Boolean> = _analyzingBatch

    /**
     * 批量攻略分析（总览页勾选，一次请求）。结果照常落盘后刷新数据；部分失败（某人没解析
     * 出来）与整体失败都走 snackbar 提示，成功有失败也提示余数。
     */
    fun analyzeRelationshipsBatch(contactIds: List<String>) {
        val id = _sessionId.value ?: return
        if (_analyzingContactId.value != null || _analyzingBatch.value) return
        phoneScope.launch {
            _analyzingBatch.value = true
            try {
                val result = moduleClient.action(id, Services.WECHAT_RELATIONSHIP, "batch") {
                    putJsonArray("contactIds") { contactIds.forEach { add(it) } }
                }
                if (result != null && result.count("failed") > 0) {
                    reportError(UiStrings.get(S.wx_rel_batch_partial, result.count("succeeded"), result.count("failed")))
                }
                refreshPhone(id)
            } finally {
                if (isActive) _analyzingBatch.value = false
            }
        }
    }

    /**
     * 自动分析：设置了「每 N 层」且当前没有分析在跑时，挑一个正文新增层数已达阈值的
     * **已分析过的**联系人重跑（没分析过的不自动跑，避免惊喜开销）。一次至多触发一个，
     * 其余等分析完成后的下一次触发点（[analyzeRelationship] 完成回调会再排一次队）。
     */
    private fun maybeAutoAnalyze(floorCount: Int) {
        if (!enabled.value || _analyzingContactId.value != null || _analyzingBatch.value) return
        phoneScope.launch {
            val s = settingsStore.load()
            if (s.relAutoMode != WX_REL_AUTO_FLOORS) return@launch
            val data = _data.value
            val due = data.relationships.values.firstOrNull { rel ->
                floorCount - rel.storyFloorCount >= s.relAutoFloors.coerceAtLeast(1)
            } ?: return@launch
            analyzeRelationship(due.contactId, trigger = WX_REL_TRIGGER_AUTO)
        }
    }

    /** 清掉一份攻略分析（⋯ 菜单的「清除分析」），可以随时重新分析。 */
    fun clearRelationship(contactId: String) {
        submit(Services.WECHAT_RELATIONSHIP, "clear") { put("contactId", contactId) }
    }

    /**
     * 加载联系人的上下文预览（与正式请求同一条拼装路径，不发请求）。联系人不存在或
     * 文档读不出时回调 null，页面显示提示即可。
     */
    fun loadRelationshipPreview(contactId: String, onLoaded: (WechatComms.RelationshipPreview?) -> Unit) {
        val id = _sessionId.value
        if (id == null) {
            onLoaded(null)
            return
        }
        phoneScope.launch {
            onLoaded(attemptPhoneOperation { moduleClient.preview(id, contactId) }.getOrNull())
        }
    }

    fun createGroup(name: String, memberIds: List<String>) {
        if (memberIds.isEmpty()) return
        val id = _sessionId.value ?: return
        phoneScope.launch {
            val now = System.currentTimeMillis()
            updatePhone { current ->
                if (current.chats.any { it.type == WX_CHAT_GROUP && it.groupName == name }) {
                    return@updatePhone current
                }
                current.copy(chats = current.chats + WxChat(
                    id = newChatId(),
                    type = WX_CHAT_GROUP,
                    groupName = name,
                    memberIds = memberIds,
                    // 手动建的群也默认开「AI 帮我想回复」，与活动群一致（2026-12-28）。
                    topicCards = true,
                ))
            }
        }
    }

    /** Group info edits (name / members) applied to the stored chat; messages are kept. */
    fun saveGroup(chat: WxChat) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            updatePhone { current ->
                current.copy(chats = current.chats.map { if (it.id == chat.id) chat else it })
            }
        }
    }

    /**
     * AI 联系人生成模式（用户已有联系人时在弹窗里选）：
     * [APPEND_NEW] 增量添加——现有联系人完全不动（同名不刷新），只追加新名字联系人；
     * [REPLACE_ALL] 全量替换——清空全部现有联系人（含手动添加）、单聊、朋友圈内容、
     * 攻略记录与头像文件后，按本次 AI 结果重建通讯录。
     */
    enum class ContactGenMode { APPEND_NEW, REPLACE_ALL }

    /**
     * AI 联系人生成：入口行上转圈（[generatingContacts]），完成/失败经 [pendingDialog]
     * 弹窗——用户已切出微信时先暂存，重新进入立刻弹出；期间切换了正文会话则丢弃弹窗
     * 并取消该会话的在途请求。只在生成成功后落库：失败原数据不动。
     */
    fun regenerateContacts(mode: ContactGenMode = ContactGenMode.APPEND_NEW) {
        val id = _sessionId.value ?: return
        if (_generatingContacts.value) return
        _generatingContacts.value = true
        phoneScope.launch {
            try {
                val count = attemptPhoneOperation { moduleClient.generateContacts(id, mode) }.getOrNull()
                if (_sessionId.value != id) return@launch
                refreshPhone(id)
                if (_sessionId.value != id) return@launch
                _pendingDialog.value = if (count != null) {
                    PendingDialog(UiStrings.get(S.wx_ai_done_title), UiStrings.get(S.wx_ai_done, count))
                } else {
                    PendingDialog(UiStrings.get(S.wx_ai_failed_title), UiStrings.get(S.wx_error_generation_failed))
                }
            } finally {
                if (_sessionId.value == id) _generatingContacts.value = false
            }
        }
    }

    /** The offer is bound to both address books. No other session's file names enter the UI. */
    internal data class ContactOffer(val size: Int, val token: String)

    internal suspend fun findInheritableContacts(): ContactOffer? {
        val id = _sessionId.value ?: return null
        return attemptPhoneOperation { moduleClient.previousContacts(id) }.getOrNull()
    }

    internal fun inheritContacts(from: ContactOffer) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            val count = attemptPhoneOperation { moduleClient.inheritContacts(id, from) }.getOrNull()
            if (_sessionId.value != id) return@launch
            refreshPhone(id)
            if (_sessionId.value != id) return@launch
            _pendingDialog.value = if (count != null) {
                PendingDialog(
                    UiStrings.get(S.wx_ai_inherit_done_title),
                    UiStrings.get(S.wx_ai_inherit_done, count),
                )
            } else {
                PendingDialog(UiStrings.get(S.wx_ai_failed_title), UiStrings.get(S.wx_error_data_unreadable))
            }
        }
    }

    // ----------------------------------------------------------------------
    // AI contact avatars
    // ----------------------------------------------------------------------

    /** 删掉数据根下换下来的头像文件（只动 user/avatars/ 里的），失败忽略。 */
    private fun deleteAvatarFiles(paths: Collection<String>) {
        val stale = paths.filter { it.startsWith("user/avatars/") }
        if (stale.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            // Cleanup is best effort. A broken sibling must never cost another phone its avatar.
            attemptPhoneOperation { store.pruneMedia(stale.toSet()) }
        }
    }

    /** 批量写回提示词（联系人 id → 提示词）。 */
    private suspend fun applyAvatarPrompts(sessionId: String, prompts: Map<String, String>): Boolean {
        if (prompts.isEmpty()) return true
        return attemptPhoneOperation {
            store.patch(sessionId) { current ->
                current.copy(contacts = current.contacts.map { c ->
                    prompts[c.id]?.let { c.copy(avatarPrompt = it) } ?: c
                })
            }
        }.isSuccess
    }

    /**
     * 落一张生成好的头像：写 avatarPath / avatarOriginalPath（可选顺带写提示词），换下的
     * 旧头像与旧原图的文件一起删。返回是否写入成功。
     */
    private suspend fun applyGeneratedAvatar(
        sessionId: String,
        contactId: String,
        originalPath: String,
        avatarPath: String,
        prompt: String? = null,
    ): Boolean {
        val previous = runCatching { readPhone(sessionId).contact(contactId) }.getOrNull()
        val oldAvatar = previous?.avatarPath.orEmpty()
        val oldOriginal = previous?.avatarOriginalPath.orEmpty()
        val ok = runCatching {
            store.update(sessionId) { current ->
                current.copy(
                    contacts = current.contacts.map { c ->
                        if (c.id != contactId) c else c.copy(
                            avatarPath = avatarPath,
                            avatarOriginalPath = originalPath,
                            avatarPrompt = prompt ?: c.avatarPrompt,
                        )
                    },
                    // 转正 / 同名关联 / 借头像的附近档案与联系人共用路径：联系人换新头像时
                    // 同步跟新，否则旧文件一删，附近页头像就悬空。
                    nearbyPeople = current.nearbyPeople.map { person ->
                        val shares = person.promotedContactId == contactId ||
                            (oldAvatar.isNotBlank() && person.avatarPath == oldAvatar) ||
                            (oldOriginal.isNotBlank() && person.avatarOriginalPath == oldOriginal)
                        if (shares) person.copy(
                            avatarPath = avatarPath,
                            avatarOriginalPath = originalPath,
                        ) else person
                    },
                )
            }
        }.isSuccess
        if (ok) {
            deleteAvatarFiles(
                previous?.let { listOf(it.avatarPath, it.avatarOriginalPath) }.orEmpty().filter {
                    it.isNotBlank() && it != avatarPath && it != originalPath
                },
            )
            if (_sessionId.value == sessionId) _data.value = readPhone(sessionId)
        }
        return ok
    }

    /**
     * 资料页「AI 生成头像 / 重新生成」：提示词为空时先让 AI 写一条（微信服务商，一次
     * 请求只写这一个联系人），然后按提示词出图。镜头轮换只在「AI 生成头像」批量里，
     * 这里按资料页提示词框的内容原样出图。[promptOverride] 是资料页提示词框的
     * 当前内容——用户改了还没保存也按改后的来，出图成功时一并写进存档。提示词与头像
     * 立即落档，其它字段仍要点保存；失败走 snackbar，不打断资料页。[onDone] 带新的
     * 头像/原图相对路径（失败时为空串），资料页用它即时刷新预览。
     */
    fun generateContactAvatar(
        contactId: String,
        promptOverride: String? = null,
        onDone: (ok: Boolean, avatarPath: String, originalPath: String) -> Unit = { _, _, _ -> },
    ) {
        val id = _sessionId.value ?: return
        if (_generatingContacts.value || _generatingAvatars.value != null) return
        if (contactId in _generatingAvatarIds.value) return
        _generatingAvatarIds.value = _generatingAvatarIds.value + contactId
        val override = promptOverride?.trim().orEmpty()
        phoneScope.launch {
            var resultOk = false
            var resultAvatar = ""
            var resultOriginal = ""
            try {
                var prompt = override.ifEmpty { readPhone(id).contact(contactId)?.avatarPrompt.orEmpty().trim() }
                if (prompt.isEmpty()) {
                    val contact = readPhone(id).contact(contactId) ?: return@launch
                    val written = moduleClient.avatarPrompts(id, listOf(contact))
                    written.error?.let { reportError(it); return@launch }
                    prompt = written.prompts[contactId]?.trim().orEmpty()
                    if (prompt.isEmpty()) {
                        reportError(UiStrings.get(S.wx_error_contact_parse))
                        return@launch
                    }
                    if (!applyAvatarPrompts(id, mapOf(contactId to prompt))) {
                        reportError(UiStrings.get(S.wx_error_data_unreadable))
                        return@launch
                    }
                }
                moduleClient.generateAvatar(id, contactId, prompt)
                val contact = readPhone(id).contact(contactId)
                if (contact?.avatarPath.isNullOrBlank()) {
                    reportError(UiStrings.get(S.wx_error_data_unreadable))
                } else {
                    resultOk = true
                    resultAvatar = contact.avatarPath
                    resultOriginal = contact.avatarOriginalPath
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                reportError(e.message ?: UiStrings.get(S.wx_error_generation_failed))
            } finally {
                if (isActive) {
                    _generatingAvatarIds.value = _generatingAvatarIds.value - contactId
                    onDone(resultOk, resultAvatar, resultOriginal)
                }
            }
        }
    }

    /** 头像批量弹窗打开时刷新一次生图可用性（设置页随时可改）。 */
    fun refreshAvatarMediaReady() {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            _avatarMediaReady.value = attemptPhoneOperation { moduleClient.avatarReady(id) }.getOrDefault(false)
        }
    }

    private val _avatarMediaReady = MutableStateFlow(false)
    val avatarMediaReady: StateFlow<Boolean> = _avatarMediaReady

    /**
     * 头像批量：先让 AI 一次重写整批的提示词——每个联系人按 [poses] 里本次分配的镜头
     * 构图（「本次的镜头用：…」写进请求，由 AI 按提示词写法落笔；镜头由弹窗进入时随机
     * 分配、重新勾选时换一个，世界书只发一遍），再逐个出图，出图提示词不再由代码拼镜头。
     * 资料页单发不参与镜头分配。失败互不拖累：提示词整体失败时整批停下；单张出图失败
     * 只计失败数。结束经 [pendingDialog] 弹窗（切出微信先暂存，回来即弹；换了正文会话则不弹）。
     */
    fun generateAvatarsBatch(contactIds: List<String>, poses: Map<String, String> = emptyMap()) {
        val id = _sessionId.value ?: return
        val ids = contactIds.toSet()
        if (ids.isEmpty()) return
        if (_generatingContacts.value || _generatingAvatars.value != null) return
        _generatingAvatars.value = AvatarBatchProgress(ids.size, 0)
        phoneScope.launch {
            var ok = 0
            var fatalMessage: String? = null
            try {
                // 1) 整批提示词一次重写：每个联系人带上自己本次的镜头（世界书只发一遍）。
                val contacts = readPhone(id).contacts.filter { it.id in ids }
                val poseByContact = contacts.associate { c ->
                    c.id to (poses[c.id] ?: WechatPromptKit.avatarPose(c.avatarPoseIndex).instruction)
                }
                if (contacts.isNotEmpty()) {
                    val written = moduleClient.avatarPrompts(id, contacts, poseByContact)
                    fatalMessage = when {
                        written.error != null && written.prompts.isEmpty() -> written.error
                        !applyAvatarPrompts(id, written.prompts) -> UiStrings.get(S.wx_error_data_unreadable)
                        else -> null
                    }
                }
                // 2) 逐个出图；写到一半模型漏掉的联系人算失败。
                if (fatalMessage == null) {
                    val withPrompts = readPhone(id).contacts.filter { it.id in ids && it.avatarPrompt.isNotBlank() }
                    for (contact in withPrompts) {
                        _generatingAvatars.value = AvatarBatchProgress(ids.size, ok)
                        _generatingAvatarIds.value = _generatingAvatarIds.value + contact.id
                        try {
                            moduleClient.generateAvatar(id, contact.id, contact.avatarPrompt.trim())
                            if (readPhone(id).contact(contact.id)?.avatarPath?.isNotBlank() == true) ok += 1
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // 单张失败只计数：提示词还在，重开批量勾上它补图即可。
                        } finally {
                            if (isActive) _generatingAvatarIds.value = _generatingAvatarIds.value - contact.id
                        }
                    }
                }
            } finally {
                if (isActive) _generatingAvatars.value = null
            }
            val failed = ids.size - ok
            if (_sessionId.value == id) {
                _pendingDialog.value = if (ok > 0 && fatalMessage == null) {
                    PendingDialog(UiStrings.get(S.wx_avatar_done_title), UiStrings.get(S.wx_avatar_done, ok, failed))
                } else {
                    PendingDialog(
                        UiStrings.get(S.wx_avatar_failed_title),
                        fatalMessage ?: UiStrings.get(S.wx_error_generation_failed),
                    )
                }
            }
        }
    }

    // ----------------------------------------------------------------------
    // Profile
    // ----------------------------------------------------------------------

    /**
     * 「我」的头像：[path] 可以是数据根的相对路径（上传裁剪后的 PNG），或
     * `builtin:<id>`（内置默认头像，见 [WX_DEFAULT_AVATARS]，旧版 `builtin:<序号>` 在
     * 读取端兼容）。换掉上一张自上传的文件时顺带删除，避免 user/avatars/ 里堆积旧图。
     */
    fun setMeAvatar(path: String, onDone: (Boolean) -> Unit = {}) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            val previous = _data.value.userInfo.avatarPath
            val ok = updatePhone { it.copy(userInfo = it.userInfo.copy(avatarPath = path)) }
            if (ok && previous.startsWith("user/avatars/av-me-")) {
                deleteAvatarFiles(listOf(previous))
            }
            onDone(ok)
        }
    }

    /** 把裁好的头像字节写进 user/avatars/av-me-*.png 并记进 userInfo.avatarPath。 */
    fun saveMeAvatar(bytes: ByteArray, onDone: (Boolean) -> Unit = {}) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            val rel = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                attemptPhoneOperation {
                    val dir = java.io.File(dataStore.layout.root.toFile(), "user/avatars").apply { mkdirs() }
                    val name = "av-me-${System.currentTimeMillis()}.png"
                    app.tellev.core.storage.DurableFileOps.write(java.io.File(dir, name).toPath(), bytes)
                    "user/avatars/$name"
                }.getOrNull()
            }
            if (rel == null) {
                reportError(UiStrings.get(S.wx_error_data_unreadable))
                onDone(false)
            } else {
                if (_sessionId.value == id) {
                    setMeAvatar(rel, onDone)
                } else onDone(false)
            }
        }
    }

    // ----------------------------------------------------------------------
    // Media library (发现 · 媒体库)
    // ----------------------------------------------------------------------

    /**
     * 头像类目的汇总结果：[loading] 是跨会话扫描还在跑；[entries] 当前会话的头像先出现，
     * 其他同角色卡会话的头像陆续补上。
     */
    data class MediaAvatarAlbum(
        val loading: Boolean = false,
        val entries: List<WechatMediaLibrary.WxMediaEntry> = emptyList(),
    )

    private val _mediaAvatars = MutableStateFlow(MediaAvatarAlbum())
    val mediaAvatars: StateFlow<MediaAvatarAlbum> = _mediaAvatars

    /** 正文「正文」分类：当前正文会话按楼层分组的媒体。 */
    data class MediaStoryAlbum(
        val floors: List<WechatMediaLibrary.WxStoryFloor> = emptyList(),
    )

    private val _mediaStory = MutableStateFlow(MediaStoryAlbum())
    val mediaStory: StateFlow<MediaStoryAlbum> = _mediaStory

    private val mediaStoryStore by lazy { MediaGenerationStore(dataStore.layout) }

    /**
     * 正文媒体删除通道：接线到 ChatViewModel.deleteMediaRecords，删除后正文聊天页内存
     * 里的媒体列表也同步刷新（WechatViewModel 自己负责先把记录和文件删掉）。
     */
    var storyMediaDeleter: ((List<MediaRecord>) -> Unit)? = null

    private var mediaAvatarJob: Job? = null
    private var mediaStoryJob: Job? = null

    /** 重新读取当前正文会话的楼层消息与媒体记录，生成「正文」分类的楼层分组。 */
    fun refreshStoryMedia() {
        val sessionId = _sessionId.value ?: return
        val sessionTitle = _sessionInfo.value?.title.orEmpty()
        mediaStoryJob?.cancel()
        mediaStoryJob = viewModelScope.launch {
            val floors = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val session = runCatching { dataStore.readChatSession(sessionId) }.getOrNull()
                    ?: return@withContext null
                val records = runCatching { mediaStoryStore.read(sessionId) }.getOrDefault(emptyList())
                WechatMediaLibrary.collectStoryFloors(records, session.messages, sessionId, sessionTitle)
            } ?: return@launch
            if (_sessionId.value == sessionId) _mediaStory.value = MediaStoryAlbum(floors)
        }
    }

    /**
     * 汇总「该角色卡所有会话」的头像：手机文档按正文会话各存一份，头像文件在继承时
     * 已复制成各自的副本（见 [WechatContactInherit]），所以要把同角色卡的其他会话
     * 文档逐个读出来汇总。只收当前存在的文件；已删会话（wechat/.deleted/）不参与。
     */
    fun refreshMediaAvatars() {
        val sessionId = _sessionId.value ?: return
        val characterId = _sessionInfo.value?.characterId
        val sessionTitle = _sessionInfo.value?.title.orEmpty()
        mediaAvatarJob?.cancel()
        mediaAvatarJob = viewModelScope.launch {
            _mediaAvatars.value = _mediaAvatars.value.copy(loading = true)
            val root = dataStore.layout.root.toFile()
            val out = LinkedHashMap<String, WechatMediaLibrary.WxMediaEntry>()
            fun addAll(entries: List<WechatMediaLibrary.WxMediaEntry>) {
                for (entry in entries) {
                    if (!java.io.File(root, entry.path).isFile) continue
                    val existing = out[entry.path]
                    if (existing == null || (!existing.inUse && entry.inUse)) out[entry.path] = entry
                }
            }
            addAll(WechatMediaLibrary.collectAvatars(_data.value, sessionId, sessionTitle))
            if (!characterId.isNullOrBlank()) {
                val siblings = runCatching { dataStore.listChatSessionSummaries(characterId) }
                    .getOrElse { emptyList() }
                for (summary in siblings) {
                    if (summary.id.isBlank() || summary.id == sessionId) continue
                    val document = runCatching { store.read(summary.id) }.getOrNull() ?: continue
                    // displayTitle 会优先角色名，同角色卡的会话就分不开了；用会话自己的标题。
                    addAll(
                        WechatMediaLibrary.collectAvatars(
                            document,
                            summary.id,
                            summary.title.ifBlank { summary.displayTitle },
                        ),
                    )
                    if (_sessionId.value != sessionId) return@launch
                }
            }
            if (_sessionId.value == sessionId) {
                _mediaAvatars.value = MediaAvatarAlbum(loading = false, entries = out.values.toList())
            }
        }
    }

    /**
     * 媒体库删除（物理删除）：先把每条引用的来源标成 [WX_MEDIA_DELETED]——
     * 聊天气泡 / 朋友圈显示「已删除」而不是留下可重试的破图——再确认没有任何手机
     * 文档还引用这些路径之后，把文件从磁盘删掉。头像条目跨会话时写回它自己的文档。
     */
    fun deleteMediaEntries(entries: List<WechatMediaLibrary.WxMediaEntry>) {
        val boundId = _sessionId.value ?: return
        if (entries.isEmpty()) return
        viewModelScope.launch {
            val storyEntries = entries.filter {
                it.source == WechatMediaLibrary.SRC_STORY && it.recordId.isNotBlank()
            }
            val wechatEntries = entries.filter { it.source != WechatMediaLibrary.SRC_STORY }
            val bySession = wechatEntries.groupBy { it.sessionId.ifBlank { boundId } }
            val docs = LinkedHashMap<String, WechatData>()
            var failed = false
            for ((sessionId, list) in bySession) {
                if (sessionId == boundId) {
                    if (updatePhone { WechatMediaLibrary.detached(it, list) }) docs[sessionId] = _data.value
                    else failed = true
                } else {
                    val updated = runCatching {
                        store.update(sessionId) { WechatMediaLibrary.detached(it, list) }
                    }.getOrNull()
                    if (updated != null) docs[sessionId] = updated
                    else {
                        // 引用没清掉就不能碰文件：留着文件是「没删掉」，删了才是数据损坏。
                        failed = true
                        reportError(UiStrings.get(S.wx_error_data_unreadable))
                    }
                }
            }
            if (failed) return@launch
            val paths = wechatEntries.asSequence()
                .flatMap { sequenceOf(it.path, it.posterPath) }
                .filter { it.isNotBlank() && !it.startsWith("builtin:") }
                .distinct()
                .toList()
            val storyBySession = storyEntries.groupBy { it.sessionId.ifBlank { boundId } }
            val removedStory = mutableListOf<MediaRecord>()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val root = dataStore.layout.root.toFile()
                for (path in paths) {
                    if (docs.values.any { WechatMediaLibrary.references(it, path) }) continue
                    runCatching { java.io.File(root, path).delete() }
                }
                for ((sessionId, list) in storyBySession) {
                    val ids = list.map { it.recordId }.toSet()
                    val targets = runCatching {
                        mediaStoryStore.read(sessionId).filter { it.id in ids }
                    }.getOrDefault(emptyList())
                    if (targets.isEmpty()) continue
                    runCatching {
                        mediaStoryStore.mutateSession(sessionId) { current ->
                            current.filterNot { it.id in ids }
                        }
                    }.onFailure {
                        failed = true
                        reportError(UiStrings.get(S.wx_error_data_unreadable))
                    }
                    if (failed) return@withContext
                    for (record in targets) {
                        sequenceOf(record.relativePath, record.posterPath)
                            .filter { !it.isNullOrBlank() }
                            .forEach { rel -> runCatching { java.io.File(root, rel!!).delete() } }
                    }
                    removedStory += targets
                }
            }
            if (removedStory.isNotEmpty()) storyMediaDeleter?.invoke(removedStory)
            refreshMediaAvatars()
            refreshStoryMedia()
        }
    }

    /**
     * 「清除本对话微信数据」（我 → 数据，2026-12-25 拍板）：身份「我」与档案设置保留，
     * 其余业务数据清空（口径见 [WechatDataCleanup.cleared]）。
     *
     * [deleteMedia] 时顺带物理删除本对话的媒体文件：聊天图 / 通话帧 / 朋友圈配图 /
     * 联系人（含通话背景）与附近的人头像 / 同城动态配图；正文媒体记录、其他会话引用的
     * 文件、「我」的头像一律不碰。坏档（解析不出）只覆盖文档、不敢动文件。
     *
     * 时钟保留（不算内容），所以清完立刻还能收发；故事里已有的 `<wechat>` 内容会像
     * 新建对话一样在下一次正文同步时重新导入（这里不主动触发同步）。
     */
    fun clearConversationData(deleteMedia: Boolean, onDone: (Boolean) -> Unit = {}) {
        val id = _sessionId.value
        if (id == null) {
            onDone(false)
            return
        }
        viewModelScope.launch {
            // 在途生成先停：不能让旧回复 / 通话把内容写回刚清空的手机。
            replyJobs.keys.toList().forEach { cancelReply(it) }
            cancelCallScope()
            _videoCall.value = null
            _dialingChatId.value = null
            _videoCallBusyChatId.value = null
            _openChatId.value = null
            writeBackJob?.cancel()
            storySyncJob?.cancel()
            val reset = runCatching { store.reset(id) { WechatDataCleanup.cleared(it) } }.getOrNull()
            if (reset == null) {
                reportError(UiStrings.get(S.wx_clear_data_failed))
                onDone(false)
                return@launch
            }
            val (before, incompatible) = reset
            _data.value = WechatDataCleanup.cleared(before)
            if (deleteMedia && !incompatible) deleteSessionMedia(id, before)
            onDone(true)
        }
    }

    /**
     * 清除数据后的媒体落盘删除（尽力而为）：[before] 是清空前的文档，路径从它收集。
     *  - 正文媒体记录（[mediaStoryStore]）里的路径跳过——正文的图片不属于微信；
     *  - 其他会话的文档原文包含该路径就跳过（坏档也能检查，不会误删别人的头像）；
     *  - 只删数据根内的相对路径。
     */
    private suspend fun deleteSessionMedia(sessionId: String, before: WechatData) {
        val candidates = WechatDataCleanup.sessionMediaPaths(before)
        if (candidates.isEmpty()) return
        // 读不到正文媒体记录就不动文件（无法确认哪些是正文的）。
        val storyRecords = runCatching { mediaStoryStore.read(sessionId) }.getOrNull() ?: return
        val storyPaths = storyRecords.flatMap { record ->
            listOfNotNull(record.relativePath, record.posterPath)
        }.filter { it.isNotBlank() }.toSet()
        val otherDocs = store.listIds()
            .filter { it != sessionId }
            .mapNotNull { runCatching { store.readRawText(it) }.getOrNull() }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            WechatDataCleanup.deleteMediaFiles(
                root = dataStore.layout.root.toFile(),
                data = before,
                protectedPaths = storyPaths,
                otherDocumentTexts = otherDocs,
            )
        }
    }

    /**
     * 媒体库里点「设为联系人头像」的直达路径：已裁好的头像复制一份换新名再挂上去。
     * [originalPath]（该头像主人的 AI 原图）也一并复制成 avai-*，之后联系人编辑里
     * 点 头像 仍能反复在原图上重裁，而不是只剩一张裁好的小图。
     */
    fun copyAvatarToContact(
        path: String,
        contactId: String,
        originalPath: String = "",
        onDone: (Boolean) -> Unit = {},
    ) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            val tag = contactId.hashCode().toUInt().toString(16).take(8).padStart(8, '0')
            val copied = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val root = dataStore.layout.root.toFile()
                val avatar = copyAvatarIntoLibrary(root, path, "av", tag)
                if (avatar.isBlank()) return@withContext null
                avatar to copyAvatarIntoLibrary(root, originalPath, "avai", tag)
            }
            if (copied == null) {
                reportError(UiStrings.get(S.wx_error_data_unreadable))
                onDone(false)
                return@launch
            }
            onDone(applyContactAvatarPath(contactId, copied.first, copied.second))
        }
    }

    /**
     * 任意图片（原图/聊天图/朋友圈图）裁好之后的字节 → 联系人头像。
     * [originalSource] 是裁剪用的那张原图（相对数据根）：复制一份 avai-* 存档，写进
     * avatarOriginalPath，保证以后点 头像 永远能回到原图上重裁。
     */
    fun saveContactAvatarFromLibrary(
        contactId: String,
        bytes: ByteArray,
        originalSource: String = "",
        onDone: (Boolean) -> Unit = {},
    ) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            val tag = contactId.hashCode().toUInt().toString(16).take(8).padStart(8, '0')
            val copied = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                attemptPhoneOperation {
                    val root = dataStore.layout.root.toFile()
                    val dir = java.io.File(root, "user/avatars").apply { mkdirs() }
                    val name = "av-$tag-${System.currentTimeMillis()}.png"
                    app.tellev.core.storage.DurableFileOps.write(java.io.File(dir, name).toPath(), bytes)
                    val avatar = "user/avatars/$name"
                    avatar to copyAvatarIntoLibrary(root, originalSource, "avai", tag)
                }.getOrNull()
            }
            if (copied == null) {
                reportError(UiStrings.get(S.wx_error_data_unreadable))
                onDone(false)
                return@launch
            }
            onDone(applyContactAvatarPath(contactId, copied.first, copied.second))
        }
    }

    /**
     * 联系人编辑里从相册新选的图：先把整张原图另存成 avai-*，对话框拿到路径写进
     * avatarOriginalPath 后再裁剪。这样裁剪过的头像每次点 头像 都能从原图重裁。
     */
    fun saveContactAvatarOriginal(
        contactId: String,
        bytes: ByteArray,
        extension: String,
        onSaved: (String) -> Unit = {},
    ) {
        if (_sessionId.value == null) return
        phoneScope.launch {
            val rel = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                attemptPhoneOperation {
                    val dir = java.io.File(dataStore.layout.root.toFile(), "user/avatars").apply { mkdirs() }
                    val tag = contactId.hashCode().toUInt().toString(16).take(8).padStart(8, '0')
                    val ext = WechatMediaFiles.extension(extension.trim())
                    val name = "avai-$tag-${System.currentTimeMillis()}.$ext"
                    app.tellev.core.storage.DurableFileOps.write(java.io.File(dir, name).toPath(), bytes)
                    "user/avatars/$name"
                }.getOrNull()
            }
            if (rel != null) onSaved(rel)
        }
    }

    /** 把数据根下的一张图复制成 user/avatars/<prefix>-<tag>-<millis>.<ext>；失败返回空串。 */
    private fun copyAvatarIntoLibrary(
        root: java.io.File,
        sourceRel: String,
        prefix: String,
        tag: String,
    ): String {
        if (sourceRel.isBlank() || sourceRel.startsWith("builtin:")) return ""
        val source = WechatMediaFiles.resolve(root, sourceRel) ?: return ""
        if (!source.isFile) return ""
        return attemptPhoneOperation {
            val extension = WechatMediaFiles.extension(source.extension)
            val dir = java.io.File(root, "user/avatars").apply { mkdirs() }
            val name = "$prefix-$tag-${System.currentTimeMillis()}.$extension"
            source.copyTo(java.io.File(dir, name), overwrite = false)
            "user/avatars/$name"
        }.getOrDefault("")
    }

    /**
     * 换联系人头像的落档：写 avatarPath / avatarOriginalPath。换下的旧文件不删——媒体库
     * 才是唯一显式删文件的地方，避免「设个头像把旧原图弄没了」。
     */
    private suspend fun applyContactAvatarPath(contactId: String, rel: String, originalRel: String): Boolean {
        val saved = updatePhone { data ->
            data.copy(contacts = data.contacts.map { contact ->
                if (contact.id != contactId) contact
                else contact.copy(avatarPath = rel, avatarOriginalPath = originalRel)
            })
        }
        return saved && _data.value.contact(contactId)?.avatarPath == rel
    }

    /** 媒体库里点「设为我的头像」：源文件复制成 av-me-*.png（当前已是同一文件则不折腾）。 */
    fun copyAvatarToMe(path: String, onDone: (Boolean) -> Unit = {}) {
        val id = _sessionId.value ?: return
        if (_data.value.userInfo.avatarPath == path) {
            onDone(true)
            return
        }
        phoneScope.launch {
            val rel = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                attemptPhoneOperation {
                    val root = dataStore.layout.root.toFile()
                    val source = WechatMediaFiles.resolve(root, path) ?: return@attemptPhoneOperation null
                    if (!source.isFile) return@attemptPhoneOperation null
                    val extension = WechatMediaFiles.extension(source.extension)
                    val name = "av-me-${System.currentTimeMillis()}.$extension"
                    val dir = java.io.File(root, "user/avatars").apply { mkdirs() }
                    source.copyTo(java.io.File(dir, name), overwrite = false)
                    "user/avatars/$name"
                }.getOrNull()
            }
            if (rel == null) {
                reportError(UiStrings.get(S.wx_error_data_unreadable))
                onDone(false)
            } else {
                if (_sessionId.value == id) {
                    setMeAvatar(rel, onDone)
                } else onDone(false)
            }
        }
    }

    /** Persist the user's WeChat nickname into the bound session document. */
    fun setNickname(name: String) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            updatePhone { current ->
                current.copy(userInfo = current.userInfo.copy(nickname = name.trim()))
            }
        }
    }

    /**
     * 「我」的角色描述：微信自有存档，填什么注入什么（聊天与朋友圈 prompt 的
     * 「用户描述」段）。跟随正文身份会整体覆盖它。
     */
    fun setUserDescription(description: String) {
        val id = _sessionId.value ?: return
        phoneScope.launch {
            updatePhone { current ->
                current.copy(userInfo = current.userInfo.copy(description = description.trim()))
            }
        }
    }

    // ----------------------------------------------------------------------
    // Settings
    // ----------------------------------------------------------------------

    private fun mayManageApi() = may(PluginPermission.PROVIDER_MANAGE) &&
        may(PluginPermission.SECRETS_MANAGE) && may(PluginPermission.NETWORK)

    fun saveSettings(settings: WechatSettings) {
        viewModelScope.launch { persistSettings(settings) }
    }

    /**
     * 话题卡（「AI 帮我想回复」）的窗口级开关（2026-12-27）：写进该会话的 [WxChat.topicCards]，
     * 不再改全局默认；别的窗口互不影响。
     */
    fun setChatTopicCards(chatId: String, enabled: Boolean) {
        viewModelScope.launch {
            updatePhone { d ->
                d.copy(chats = d.chats.map { if (it.id == chatId) it.copy(topicCards = enabled) else it })
            }
        }
    }

    /**
     * 「创建分支提醒条」点 × 关掉（2026-12-28，记住关闭）：写进该会话的
     * [WxChat.branchHintDismissed]，之后这个窗口不再弹提醒。
     */
    fun setBranchHintDismissed(chatId: String) {
        viewModelScope.launch {
            updatePhone { d ->
                d.copy(chats = d.chats.map { if (it.id == chatId) it.copy(branchHintDismissed = true) else it })
            }
        }
    }

    // 分支提醒 / 进行中横幅的「临时关闭」（2026-12-28）：只记本次 App 运行期间，不落库，
    // 重启后恢复。键分别是聊天 id 与分支 id。ViewModel 挂在 Activity 上，退出微信再进来仍在。
    private val _branchHintTempDismissed = MutableStateFlow<Set<String>>(emptySet())
    val branchHintTempDismissed: StateFlow<Set<String>> = _branchHintTempDismissed

    private val _branchBannerTempDismissed = MutableStateFlow<Set<String>>(emptySet())
    val branchBannerTempDismissed: StateFlow<Set<String>> = _branchBannerTempDismissed

    fun tempDismissBranchHint(chatId: String) {
        _branchHintTempDismissed.update { it + chatId }
    }

    fun tempDismissBranchBanner(branchId: String) {
        _branchBannerTempDismissed.update { it + branchId }
    }

    /** 设置持久化的互斥锁：并发保存（多窗口/去抖）不交叉。 */
    private val settingsLock = Mutex()

    private suspend fun persistSettings(
        settings: WechatSettings,
        editedKeys: Map<String, String>? = null,
    ): Boolean {
        return settingsLock.withLock {
            if (!may(PluginPermission.SETTINGS_MANAGE)) return@withLock false
            val previous = _settings.value
            val changesApi = editedKeys != null || previous.apiMode != settings.apiMode ||
                previous.customActiveProfileId != settings.customActiveProfileId ||
                previous.customApiProfiles != settings.customApiProfiles || previous.customProviderId != settings.customProviderId ||
                previous.customBaseUrl != settings.customBaseUrl || previous.customModel != settings.customModel ||
                previous.customChatPath != settings.customChatPath || previous.customModelsPath != settings.customModelsPath
            if (changesApi && !mayManageApi()) return@withLock false
            attemptPhoneOperation {
                _settings.value = settingsStore.edit(comms.credentials, editedKeys.orEmpty()) { current ->
                    check(current == previous)
                    check(may(PluginPermission.SETTINGS_MANAGE) && (!changesApi || mayManageApi()))
                    settings
                }
            }.onFailure {
                reportError(UiStrings.get(if (changesApi) S.wx_profile_key_failure else S.wx_error_data_unreadable))
            }.isSuccess
        }
    }

    /** 强力破限模式：主预设库里可选的预设（只列 OpenAI 分类，正文预设选择不受影响）。 */
    data class PresetOption(val id: String, val name: String)

    fun listPresetModePresetOptions(onLoaded: (List<PresetOption>) -> Unit) {
        viewModelScope.launch {
            if (!may(PluginPermission.PRESET_READ)) { onLoaded(emptyList()); return@launch }
            val options = attemptPhoneOperation {
                val local = dataStore.listPresets().filter { it.category == PresetCategory.OpenAi && it.id != "in_use" }
                LibraryChoices.presets.select(comms.pluginHub, comms.actor, local, comms.upstream)
                    .map { PresetOption(it.id, it.name) }
            }.getOrDefault(emptyList())
            onLoaded(options)
        }
    }

    /**
     * 强力破限模式：从主预设库选一个预设，把当前内容拷贝成微信侧独立副本（存设置里，
     * 请求只用副本；主库后续修改/删除不影响这里）。重新选同一个预设时保留微信侧已调好
     * 的条目开关；换预设则用新预设自带的状态。
     */
    fun selectPresetModePreset(id: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            if (!may(PluginPermission.PRESET_READ)) { onResult(false); return@launch }
            val rawText = attemptPhoneOperation { dataStore.readPreset(PresetCategory.OpenAi, id) }
                .getOrNull()?.raw?.toString()
            if (rawText == null || WechatPromptKit.parseImportedPreset(id, rawText, "openai-compatible") == null) {
                onResult(false)
                return@launch
            }
            val current = settings.value
            val json = if (current.presetModePresetName == id && current.presetModePresetJson.isNotBlank()) {
                WechatPromptKit.carryOverPresetToggles(rawText, current.presetModePresetJson)
            } else rawText
            onResult(persistSettings(current.copy(presetModePresetName = id, presetModePresetJson = json)))
        }
    }

    /** 强力破限模式：切换微信副本里一个条目的启用开关（只改副本，不动主预设）。 */
    fun togglePresetModePrompt(identifier: String, enabled: Boolean) {
        val current = settings.value
        val updated = WechatPromptKit.togglePresetPrompt(current.presetModePresetJson, identifier, enabled) ?: return
        saveSettings(current.copy(presetModePresetJson = updated))
    }

    /**
     * 老存档迁移（一次性）：此前微信侧独立导入的预设写进主预设库（不切换主库当前选择；
     * 主库已有内容相同的预设不重复导入）。迁移后旧副本原样保留，主库那份被删也不导回。
     */
    private suspend fun migratePresetModePresetToLibrary(loaded: WechatSettings) {
        if (loaded.presetModeLibraryMigrated || loaded.presetModePresetJson.isBlank()) return
        // Leave both the legacy copy and its migration flag alone until the user opts in.
        if (!may(PluginPermission.SETTINGS_MANAGE) || !may(PluginPermission.PRESET_WRITE)) return
        val stem = loaded.presetModePresetName.trim().ifBlank { "wechat-preset" }
        // 旧名是去掉 .json 的文件名，本身可能带点（如版本号）：补回扩展名，免得去后缀时被截断。
        val fileName = if (stem.endsWith(".json", ignoreCase = true)) stem else "$stem.json"
        attemptPhoneOperation {
            dataStore.importPresetCopy(loaded.presetModePresetJson.encodeToByteArray(), fileName)
        }.getOrElse {
            reportError(UiStrings.get(S.wx_error_data_unreadable))
            return
        }
        val current = settings.value
        if (current.presetModeLibraryMigrated) return
        persistSettings(current.copy(presetModeLibraryMigrated = true))
    }

    /** A world book as the settings picker shows it: id, name and its entries (for per-entry picks). */
    data class WorldBookOption(val id: String, val name: String, val entries: List<WorldBookEntry>)

    /** World book options for the settings picker, entries included. */
    fun listWorldBookOptions(onLoaded: (List<WorldBookOption>) -> Unit) {
        viewModelScope.launch {
            if (!may(PluginPermission.WORLDBOOK_READ)) { onLoaded(emptyList()); return@launch }
            val options = attemptPhoneOperation {
                LibraryChoices.fullBooks.select(comms.pluginHub, comms.actor, dataStore.listWorldBooks(), comms.upstream).map { book ->
                    WorldBookOption(id = book.id, name = book.name, entries = book.entries)
                }
            }.getOrDefault(emptyList())
            onLoaded(options)
        }
    }

    /** 关键词模式算「已生效字数」用的正文材料：楼层全文 + 扫描深度；没有正文会话时 [StoryScan.hasStory] 为 false。 */
    data class StoryScan(val messages: List<ChatMessage>, val scanDepth: Int, val hasStory: Boolean)

    fun listStoryScan(onLoaded: (StoryScan) -> Unit) {
        phoneScope.launch {
            val id = _sessionId.value
            val messages = if (id != null) {
                attemptPhoneOperation { comms.readStoryMessages(id) }.getOrDefault(emptyList())
            } else emptyList()
            val depth = attemptPhoneOperation { dataStore.readWorldInfoSettings().scanDepth }.getOrDefault(12)
            onLoaded(StoryScan(messages, depth, id != null))
        }
    }

    /** Change this conversation's own phone settings (world books, story filter). */
    fun updateSessionSettings(transform: (WechatSessionSettings) -> WechatSessionSettings) {
        phoneScope.launch {
            updatePhone { current ->
                current.copy(sessionSettings = transform(current.sessionSettings ?: WechatSessionSettings()))
            }
        }
    }

    /**
     * Check or uncheck one world book entry for this conversation. The book's own enabled flag
     * is not touched; the choice lives in [WechatSessionSettings.worldBookExcludedEntries]
     * (enabled entries, checked by default) or [WechatSessionSettings.worldBookExtraEntries]
     * (book-disabled entries, unchecked by default) — the phone's check is the only switch.
     */
    fun setWorldEntryChecked(bookId: String, entry: WorldBookEntry, checked: Boolean) {
        updateSessionSettings { own ->
            val excludedMap = if (entry.enabled) {
                val before = own.worldBookExcludedEntries[bookId].orEmpty()
                val after = if (checked) before - entry.id else (before + entry.id).distinct()
                if (after.isEmpty()) own.worldBookExcludedEntries - bookId
                else own.worldBookExcludedEntries + (bookId to after)
            } else {
                own.worldBookExcludedEntries
            }
            val extraMap = if (entry.enabled) {
                own.worldBookExtraEntries
            } else {
                val before = own.worldBookExtraEntries[bookId].orEmpty()
                val after = if (checked) (before + entry.id).distinct() else before - entry.id
                if (after.isEmpty()) own.worldBookExtraEntries - bookId
                else own.worldBookExtraEntries + (bookId to after)
            }
            own.copy(worldBookExcludedEntries = excludedMap, worldBookExtraEntries = extraMap)
        }
    }

    /** 「重置为世界书原状」：清掉本书在微信里的排除/强带记录，勾选回到书里 enabled 的状态。 */
    fun resetWorldEntries(bookId: String) {
        updateSessionSettings { own ->
            own.copy(
                worldBookExcludedEntries = own.worldBookExcludedEntries - bookId,
                worldBookExtraEntries = own.worldBookExtraEntries - bookId,
            )
        }
    }

    /**
     * Character counts the story context would carry for the settings page: the selected floors
     * before the filter and after it. Takes the page's draft values, saved or not.
     */
    suspend fun storyContextSizes(floors: Int, mode: String, tagsRaw: String): Pair<Int, Int> {
        val id = _sessionId.value ?: return 0 to 0
        val messages = attemptPhoneOperation { comms.readStoryMessages(id) }.getOrDefault(emptyList())
        return WechatPromptKit.storySizes(
            messages, floors, mode, WechatPromptKit.parseStoryFilterTags(tagsRaw),
        )
    }

    /**
     * The story lines a request would carry under the settings page's draft values, oldest
     * first — the full text of the request's 【最近剧情】 block, for the preview page.
     */
    suspend fun storyPreview(floors: Int, mode: String, tagsRaw: String): List<String> {
        val id = _sessionId.value ?: return emptyList()
        val messages = attemptPhoneOperation { comms.readStoryMessages(id) }.getOrDefault(emptyList())
        return WechatPromptKit.storyLines(
            messages, floors, mode, WechatPromptKit.parseStoryFilterTags(tagsRaw),
        )
    }

    /**
     * The closed tags the most recent AI floor carries, for the story settings page's tag
     * picker: the user taps the tags instead of typing them.
     */
    suspend fun storySuggestedTags(): List<String> {
        val id = _sessionId.value ?: return emptyList()
        val messages = attemptPhoneOperation { comms.readStoryMessages(id) }.getOrDefault(emptyList())
        val latest = messages
            .lastOrNull { it.role == MessageRole.Character && it.content.isNotBlank() }
            ?: return emptyList()
        return WechatPromptKit.scanClosedStoryTags(latest.content)
    }

    /** 独立 API 的密钥（SecretStore，不进设置 json；按配置 id 分开存）。 */
    suspend fun loadCustomApiKey(profileId: String, baseUrl: String): String? =
        if (!mayManageApi()) null else attemptPhoneOperation {
            comms.credentials.load(profileId, baseUrl)
        }.onFailure { reportError(UiStrings.get(S.wx_profile_key_failure)) }.getOrNull()

    /** Save the metadata and the edited keys in the same order as edits arrived. */
    fun saveApiSettings(
        settings: WechatSettings,
        editedKeys: Map<String, String>,
        onSaved: () -> Unit,
    ) {
        viewModelScope.launch {
            if (persistSettings(settings, editedKeys)) onSaved()
        }
    }

    /** 用页面当前填的字段测独立 API 连接（不必先保存），复用适配器的 checkStatus。 */
    fun testCustomApi(
        baseUrl: String,
        key: String,
        model: String,
        modelsPath: String,
        chatPath: String,
        extraBodyJson: String = "",
        onResult: (app.tellev.core.provider.ProviderStatus) -> Unit,
    ) {
        viewModelScope.launch {
            if (baseUrl.isBlank() || !mayManageApi()) {
                onResult(app.tellev.core.provider.ProviderStatus(false, UiStrings.get(S.wx_api_need_baseurl)))
                return@launch
            }
            val config = comms.customApiConfig(baseUrl, key, model, modelsPath, chatPath, extraBodyJson)
            onResult(comms.testCustomApi(config))
        }
    }

    /** 用页面当前填的字段拉模型列表。 */
    fun fetchCustomModels(
        baseUrl: String,
        key: String,
        modelsPath: String,
        onModels: (Result<List<String>>) -> Unit,
    ) {
        viewModelScope.launch {
            if (baseUrl.isBlank() || !mayManageApi()) {
                onModels(Result.failure(IllegalStateException(UiStrings.get(S.wx_api_need_baseurl))))
                return@launch
            }
            val config = comms.customApiConfig(baseUrl, key, "", modelsPath, "/v1/chat/completions")
            onModels(comms.fetchCustomModels(config))
        }
    }

    companion object {
        /** 朋友圈类横幅的队列 key（同 key 合并计数）。 */
        const val MOMENTS_NOTICE_KEY = "moments"

        /** 附近的人刷新变化横幅的队列 key（V6 §5.7，同 key 合并计数）。 */
        const val NEARBY_REFRESH_NOTICE_KEY = "nearby-refresh"

        /** 正文 / 分支位置声明发现新地点 → 「规划新地点」提示横幅的队列 key（2026-12-28）。 */
        private const val LOCATION_NOTICE_KEY = "location-plan"

        /** 正文 / 分支位置声明里没认出的角色名提示横幅的队列 key（2026-12-28）。 */
        private const val LOCATION_UNRESOLVED_NOTICE_KEY = "location-unresolved"

        /** Pseudo session when the app has no chat sessions yet; the phone still works. */
        private const val DEFAULT_SESSION_ID = "default"

        /** Skipped moments lines the notice names at most. */
        private const val UNROUTED_NAMED = 5

        fun newMessageId() = "wxm-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"
        fun newChatId() = "wxc-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"
        fun newMomentPostId() = "wxp-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"
        fun newMomentCommentId() = "wxc-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"
    }
}

class WechatViewModelFactory(
    private val dataStore: StDataStore,
    private val comms: WechatComms,
    private val settingsStore: WechatSettingsStore,
    private val store: WechatStore,
    private val secretStore: SecretStore,
    private val storyBridge: WechatStoryBridge? = null,
    private val storyWorldInfoBudget: () -> Int? = { null },
    private val enabled: StateFlow<Boolean> = MutableStateFlow(true),
    private val ttsRuntime: TtsRuntime? = null,
    private val ttsPlayer: TtsAudioPlayer? = null,
    private val may: (PluginPermission) -> Boolean = { true },
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        WechatViewModel(dataStore, comms, settingsStore, store, secretStore, storyBridge, storyWorldInfoBudget, enabled, ttsRuntime, ttsPlayer, may) as T
}

private inline fun <T> attemptPhoneOperation(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }
