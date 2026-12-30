package app.tellev.feature.wechat

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.wechat.WX_CALL_DAYNIGHT_AUTO
import app.tellev.core.wechat.WX_CALL_DAYNIGHT_DAY
import app.tellev.core.wechat.WX_CALL_DAYNIGHT_NIGHT
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_QUOTE
import app.tellev.core.wechat.WX_MSG_TEXT
import app.tellev.core.wechat.WX_MEDIA_DONE
import app.tellev.core.wechat.WxCallAction
import app.tellev.core.wechat.WechatCallActions
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.peerDisplayName
import app.tellev.feature.wechat.nearby.rememberNearbyAvatarFile
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WechatSettings
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxMessage
import app.tellev.core.wechat.WxVideoCall
import app.tellev.core.wechat.CallDayPart
import app.tellev.core.wechat.normalizeCallDayNight
import app.tellev.core.wechat.WechatPromptSlot
import app.tellev.core.wechat.slotTier
import app.tellev.core.wechat.tierCallHasFrames
import app.tellev.core.tts.TtsPlayPhase
import app.tellev.core.tts.TtsTextCleaner
import app.tellev.feature.tts.TtsWaveBars
import app.tellev.feature.tts.ttsErrorMessage
import coil.compose.SubcomposeAsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import android.graphics.BitmapFactory
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.rememberLottieComposition
import app.tellev.core.wechat.WX_CALL_ACT_LINE
import app.tellev.core.wechat.WX_CALL_PROP_HEART
import app.tellev.core.wechat.WX_CALL_PROP_POKE
import app.tellev.core.wechat.WX_CALL_PROP_HAMMER
import app.tellev.core.wechat.WX_CALL_PROP_LIPS
import app.tellev.core.wechat.WX_CALL_PROP_SPLASH
import app.tellev.core.wechat.WX_CALL_ACT_PROP_PREFIX
import app.tellev.core.wechat.WxCallProp
import app.tellev.core.wechat.WxCallProps

/**
 * 视频通话页的四种状态（docs/WECHAT_VIDEO_CALL_DESIGN.md §1/§3.4），状态由调用方传入：
 * - [Dialing] 用户主叫拨打页（假振铃 1-2s 必接通）；
 * - [InCall] 通话中（背景帧 + 计时 + 半透明气泡 + 输入/红挂断）；
 * - [Incoming] 正文来电页（app 级覆盖层）；
 * - [Snapshot] 已结束通话的只读快照（点私聊里的「通话时长」记录进入）。
 */
internal sealed interface VideoCallPageState {
    data class Dialing(val contactId: String) : VideoCallPageState
    data class InCall(
        val callId: String,
        val contactId: String,
        /** 接通瞬间的 SystemClock.elapsedRealtime，通话计时按它每秒刷新。 */
        val startedElapsed: Long,
        /** 挂断：页面显示总结卡片（[summary]），随后自动退出。 */
        val endedNotice: Boolean = false,
        /** 挂断总结：真实时长与双方台词句数；null = 没有总结（兜底显示「通话已结束」文字）。 */
        val summary: WechatViewModel.CallSummary? = null,
        /** 本轮 AI 给的话题卡（§8.6）：点一张少一张；新回复带了就整体替换。 */
        val topicCards: List<String> = emptyList(),
        /** 闭麦（真开关）：开着时输入框禁发台词（2026-12-21 通话三期）。 */
        val muted: Boolean = false,
        /** 后置镜头状态（纯提示词仿真）：后置钮亮灭与「切回前置」语义按它。 */
        val camRear: Boolean = false,
        /** 遮挡镜头状态（纯提示词仿真）：钮亮 = 对方看到的画面黑了。 */
        val covered: Boolean = false,
        /** 透视开关：输入框内眼睛亮着就持续生效，每轮回复都带透视规则，直到用户再点一下关掉。 */
        val xrayOn: Boolean = false,
    ) : VideoCallPageState
    data class Incoming(val contactId: String) : VideoCallPageState
    data class Snapshot(val call: WxVideoCall) : VideoCallPageState
}

/**
 * 本场通话生成过的全部帧（相对数据根，按生成先后）：新文档用 [WxVideoCall.framePaths]
 * （声明帧与兜底续帧都在内）；旧文档没有该字段时回退——该通话的 DONE 帧消息按序，
 * 再加 [WxVideoCall.lastFramePath]（若不在末尾）。失败的帧（ERROR）不参与。
 */
internal fun callFramePaths(data: WechatData, chat: WxChat?, callId: String): List<String> {
    val call = data.videoCalls.firstOrNull { it.id == callId }
    val recorded = call?.framePaths.orEmpty().filter { it.isNotBlank() }
    val declared = chat?.messages?.mapNotNull {
        if (it.callId == callId && it.type == WX_MSG_IMAGE &&
            it.mediaStatus == WX_MEDIA_DONE && it.mediaPath.isNotBlank()
        ) it.mediaPath else null
    }.orEmpty()
    val base = recorded.ifEmpty { declared }
    val last = call?.lastFramePath?.takeIf { it.isNotBlank() }
    return if (last != null && base.lastOrNull() != last) base + last else base
}

/** 本场通话当前应展示的背景帧：帧序列的最后一张（最新）；没有任何帧时为 null。 */
internal fun callBackgroundPath(data: WechatData, chat: WxChat?, callId: String): String? =
    callFramePaths(data, chat, callId).lastOrNull()

/**
 * 与 [callFramePaths] 同序的透视图路径（2026-12-21 通话三期）：i 号帧的透视，没生成的
 * 帧是 null。两列长度可能不齐（旧数据没有透视列），一律 getOrNull 兜住。
 */
internal fun callXrayPaths(data: WechatData, chat: WxChat?, callId: String): List<String?> {
    val frames = callFramePaths(data, chat, callId)
    val call = data.videoCalls.firstOrNull { it.id == callId }
    val indices = call?.framePaths.orEmpty().indices.filter { !call?.framePaths?.get(it).isNullOrBlank() }
    return frames.indices.map { index ->
        indices.getOrNull(index)?.let { call?.xrayFramePaths?.getOrNull(it) }?.takeIf { it.isNotBlank() }
    }
}

/** 本场通话的对话消息（通话页气泡）：双方台词与引用；帧图走背景、记录行走私聊列表。 */
internal fun callDialogueMessages(chat: WxChat?, callId: String): List<WxMessage> =
    chat?.messages?.filter {
        it.callId == callId && (it.type == WX_MSG_TEXT || it.type == WX_MSG_QUOTE)
    }.orEmpty()

/** 本场通话里用户已发出、尚未被对方回复的消息条数（同私聊「待回复」口径）。 */
internal fun callPendingCount(chat: WxChat?, callId: String): Int {
    if (chat == null) return 0
    return WechatPromptKit.latestUserMessages(chat).count { it.callId == callId }
}

/** 本场通话里对方已回复的消息条数（台词 / 道具 / 画面帧）：最小化小窗据此判断来了新回复。 */
internal fun callReplyCount(chat: WxChat?, callId: String): Int {
    if (chat == null) return 0
    return chat.messages.count { it.callId == callId && it.fromAi && it.senderId != WX_ME }
}

@Composable
internal fun WechatVideoCallPage(
    state: VideoCallPageState,
    data: WechatData,
    chat: WxChat?,
    dataRoot: File,
    generating: Boolean = false,
    frameBusy: Boolean = false,
    /** 透视图异步生成中（2026-12-21 修正轮）：主帧已渲染，顶栏转圈继续转。 */
    xrayBusy: Boolean = false,
    /** 微信全局设置（§8.7）：通话 ⋯ 菜单读写画面时段 / 话题卡 / 动作列表；快照页不读不写。 */
    settings: WechatSettings = WechatSettings(),
    onSaveSettings: (WechatSettings) -> Unit = {},
    onSend: (String) -> Unit = {},
    onCallAction: (WxCallAction) -> Unit = {},
    onGenerateReply: () -> Unit = {},
    /** 通话页「停止」：中止本轮在途回复（通话继续，待回复消息保留）。 */
    onCancelReply: () -> Unit = {},
    /** 本场通话上一轮回复耗时（秒）：回复落地后显示，触碰消失；null = 无。 */
    callReplyDurationSec: Int? = null,
    /** 触碰通话页时消掉耗时条（同私聊窗口）。 */
    onDismissCallReplyDuration: () -> Unit = {},
    onHangUp: () -> Unit = {},
    onMinimize: () -> Unit = {},
    /** 闭麦（2026-12-21 通话三期）：唯一真开关，开着时禁发台词。 */
    onToggleMute: (Boolean) -> Unit = {},
    /** 切后置镜头（纯提示词仿真）：[target] = 镜头对着什么（可空）。 */
    onRearCamera: (Boolean, String) -> Unit = { _, _ -> },
    /** 截屏（纯提示词仿真）。 */
    onScreenshot: () -> Unit = {},
    /** 遮挡镜头 toggle（纯提示词仿真）。 */
    onToggleCover: (Boolean) -> Unit = {},
    /** 发一个道具（戳一戳带按住计到的次数）：本地播动画 + 落 `[prop:]` 消息。 */
    onSendProp: (String, Int) -> Unit = { _, _ -> },
    /** 透视开关（输入框内）。 */
    onToggleXrayOn: () -> Unit = {},
    /** 文字版通话背景图：选来的图字节 + 扩展名（按联系人落档）。 */
    onSaveCallBackground: (ByteArray, String) -> Unit = { _, _ -> },
    /** 恢复默认通话背景（大头像）。 */
    onClearCallBackground: () -> Unit = {},
    /** 编辑通话消息（messageId + 新台词 + 新内心）。 */
    onEditMessage: (String, String, String?) -> Unit = { _, _, _ -> },
    /** 删除通话消息。 */
    onDeleteMessage: (String) -> Unit = {},
    /** AI 道具特效队列（VM 排队）：通话页顺序播、播完消费。 */
    propFxQueue: List<WechatViewModel.CallPropFx> = emptyList(),
    onConsumePropFx: (Long) -> Unit = {},
    onAccept: () -> Unit = {},
    onDecline: () -> Unit = {},
    onCancel: () -> Unit = {},
    onClose: () -> Unit = {},
    /** 点头像进联系人资料页（拨号 / 通话 / 快照共用）；null = 不提供入口。 */
    onOpenProfile: ((String) -> Unit)? = null,
) {
    when (state) {
        is VideoCallPageState.Dialing -> DialingPage(
            data = data, contactId = state.contactId, onCancel = onCancel,
            onAvatarClick = onOpenProfile?.let { cb -> { cb(state.contactId) } },
        )
        is VideoCallPageState.InCall -> CallPage(
            state = state, data = data, chat = chat, dataRoot = dataRoot,
            generating = generating, frameBusy = frameBusy, xrayBusy = xrayBusy,
            settings = settings, onSaveSettings = onSaveSettings,
            onSend = onSend, onCallAction = onCallAction, onGenerateReply = onGenerateReply,
            onCancelReply = onCancelReply,
            callReplyDurationSec = callReplyDurationSec,
            onDismissCallReplyDuration = onDismissCallReplyDuration,
            onHangUp = onHangUp, onMinimize = onMinimize,
            onToggleMute = onToggleMute, onRearCamera = onRearCamera,
            onScreenshot = onScreenshot, onToggleCover = onToggleCover,
            onSendProp = onSendProp, onToggleXrayOn = onToggleXrayOn,
            onSaveCallBackground = onSaveCallBackground,
            onClearCallBackground = onClearCallBackground,
            onEditMessage = onEditMessage, onDeleteMessage = onDeleteMessage,
            propFxQueue = propFxQueue, onConsumePropFx = onConsumePropFx,
            onOpenProfile = onOpenProfile,
        )
        is VideoCallPageState.Incoming -> IncomingPage(
            data = data, contactId = state.contactId, onAccept = onAccept, onDecline = onDecline,
        )
        is VideoCallPageState.Snapshot -> SnapshotPage(
            state = state, data = data, chat = chat, dataRoot = dataRoot,
            settings = settings,
            onClose = onClose,
            onOpenProfile = onOpenProfile,
        )
    }
}

// ----------------------------------------------------------------------
// 通话中 / 快照共用的画面舞台
// ----------------------------------------------------------------------

@Composable
private fun CallPage(
    state: VideoCallPageState.InCall,
    data: WechatData,
    chat: WxChat?,
    dataRoot: File,
    generating: Boolean,
    frameBusy: Boolean,
    /** 透视图异步生成中（2026-12-21 修正轮）：主帧已渲染，顶栏转圈继续转。 */
    xrayBusy: Boolean,
    settings: WechatSettings,
    onSaveSettings: (WechatSettings) -> Unit,
    onSend: (String) -> Unit,
    onCallAction: (WxCallAction) -> Unit,
    onGenerateReply: () -> Unit,
    onCancelReply: () -> Unit = {},
    /** 本场通话上一轮回复耗时（秒）：回复落地后显示，触碰消失；null = 无。 */
    callReplyDurationSec: Int? = null,
    /** 触碰通话页时消掉耗时条（同私聊窗口）。 */
    onDismissCallReplyDuration: () -> Unit = {},
    onHangUp: () -> Unit,
    onMinimize: () -> Unit,
    onToggleMute: (Boolean) -> Unit,
    onRearCamera: (Boolean, String) -> Unit,
    onScreenshot: () -> Unit,
    onToggleCover: (Boolean) -> Unit,
    /** 发一个道具（戳一戳带按住计到的次数）：本地播动画 + 落 `[prop:]` 消息。 */
    onSendProp: (String, Int) -> Unit,
    /** 透视开关（输入框内）。 */
    onToggleXrayOn: () -> Unit,
    /** 文字版通话背景图：选来的图字节 + 扩展名。 */
    onSaveCallBackground: (ByteArray, String) -> Unit = { _, _ -> },
    /** 恢复默认通话背景（大头像）。 */
    onClearCallBackground: () -> Unit = {},
    /** 编辑通话消息（2026-12-21）：messageId + 新台词 + 新内心（null = 不改内心）。 */
    onEditMessage: (String, String, String?) -> Unit = { _, _, _ -> },
    /** 删除通话消息（台词与动作道具都可删）。 */
    onDeleteMessage: (String) -> Unit = {},
    /** AI 道具特效队列（VM 排队，最小化时攒着）：通话页顺序播、播完消费。 */
    propFxQueue: List<WechatViewModel.CallPropFx> = emptyList(),
    onConsumePropFx: (Long) -> Unit = {},
    /** 点头像进联系人资料页；null = 不提供入口。 */
    onOpenProfile: ((String) -> Unit)? = null,
) {
    // 挂断总结卡片直接从 state.summary 取（挂断后 ViewModel 会更新 InCall 状态携带它）。
    val summary = state.summary
    // 通话计时：从接通瞬间起算，每 0.4s 刷新一次（秒数显示稳定）。
    var nowElapsed by remember(state.callId) { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.callId) {
        while (true) {
            nowElapsed = android.os.SystemClock.elapsedRealtime()
            delay(400)
        }
    }
    val elapsed = (nowElapsed - state.startedElapsed).coerceAtLeast(0L)
    var input by rememberSaveable(state.callId) { mutableStateOf("") }
    var bubblesVisible by rememberSaveable(state.callId) { mutableStateOf(true) }
    // 放大镜透视态（2026-12-21 通话三期）：进入后收起气泡与底部三栏，全屏看透视。
    var lensOpen by rememberSaveable(state.callId) { mutableStateOf(false) }
    // 后置镜头输入弹窗（可空目标）/ 道具选择浮层 / 动作管理弹窗。
    var rearDialogOpen by remember { mutableStateOf(false) }
    var propMenuOpen by remember { mutableStateOf(false) }
    var actionEditorOpen by remember { mutableStateOf(false) }
    // 消息长按菜单的去处（2026-12-21）：编辑弹窗 / 删除确认，与私聊窗口同款组件与语义。
    var editingMsg by remember { mutableStateOf<WxMessage?>(null) }
    var deletingMsg by remember { mutableStateOf<WxMessage?>(null) }
    // 只读上下文说明（2026-12-26）：通话与聊天共用材料，这里把本轮固定项和调整入口列清。
    var contextInfoOpen by rememberSaveable(state.callId) { mutableStateOf(false) }
    val busy = generating && !state.endedNotice
    var busySec by remember(state.callId) { mutableIntStateOf(1) }
    LaunchedEffect(busy) {
        if (busy) {
            busySec = 1
            while (true) {
                delay(1000)
                busySec++
            }
        }
    }
    val pending = callPendingCount(chat, state.callId)
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    // 文字版通话（无画面）：背景是自传背景图或大头像，不出现帧占位 / 透视 / 画面时段。
    val textCall = !tierCallHasFrames(settings.slotTier(WechatPromptSlot.SINGLE))
    val callBackground = data.contact(state.contactId)?.callBackgroundPath?.takeIf { it.isNotBlank() }
    val scope = rememberCoroutineScope()
    val pickBackground = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val bytes = withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                }
                if (bytes != null) {
                    val ext = when (context.contentResolver.getType(uri)) {
                        "image/jpeg" -> "jpg"
                        "image/webp" -> "webp"
                        "image/gif" -> "gif"
                        "image/avif" -> "avif"
                        "image/heic", "image/heif" -> "heic"
                        else -> "png"
                    }
                    onSaveCallBackground(bytes, ext)
                }
            }
        }
    }
    // 头像光环（§8.2）：回复生成中亮思考弧；本场任一对方台词在 TTS 合成 / 播放中亮呼吸光环。
    // 播放不自动连播：光环跟着手点的那句走（key 是 "wx-call-${msg.id}"）。
    val graph = LocalTellevGraph.current
    val ttsPlayback by graph.ttsPlayer.state.collectAsState()
    val ttsSynthesis by graph.ttsRuntime.synthesisState.collectAsState()
    val dialogue = callDialogueMessages(chat, state.callId)
    val speaking = dialogue.any { msg ->
        val lineKey = "wx-call-${msg.id}"
        ttsSynthesis.isSpinning(lineKey) ||
            (ttsPlayback.key == lineKey &&
                (ttsPlayback.phase == TtsPlayPhase.SYNTHESIZING || ttsPlayback.phase == TtsPlayPhase.PLAYING))
    }
    val avatarGlow = when {
        busy -> WxAvatarGlow.Thinking
        speaking -> WxAvatarGlow.Speaking
        else -> WxAvatarGlow.None
    }
    // 画面时段（§8.4）：auto 按微信全局时间；固定白天 / 夜晚由 ⋯ 菜单当场切换。
    // 文字版没有帧图，时段滤镜不参与（统一按白天 = 无滤镜无暗角）。
    val dayPart = if (textCall) CallDayPart.DAY else when (normalizeCallDayNight(settings.callDayNight)) {
        WX_CALL_DAYNIGHT_DAY -> CallDayPart.DAY
        WX_CALL_DAYNIGHT_NIGHT -> CallDayPart.NIGHT
        else -> WechatTimeFormat.callDayPart(data.nowMillis)
    }
    // 动作条的反馈动效（§8.5）：戳的涟漪 / 爱心飘过 / 小字上浮，纯展示层不吃触摸。
    // 长按连发时每颗脉冲一个动效，同时在场（抖音式爱心就是一层层叠着飘上去的）。
    val fxList = remember { mutableStateListOf<CallFx>() }
    var fxTick by remember { mutableIntStateOf(0) }
    // 通话页根节点尺寸（px）：爱心粒子按根坐标从按下点 / 底部随机位置出生。
    var callRootSize by remember { mutableStateOf(IntSize.Zero) }
    val heartDensity = LocalDensity.current
    val heartConfig = LocalConfiguration.current
    val heartFallbackW = with(heartDensity) { heartConfig.screenWidthDp.dp.toPx() }
    val heartFallbackH = with(heartDensity) { heartConfig.screenHeightDp.dp.toPx() }
    val heartRootSize: () -> IntSize = {
        callRootSize.takeIf { it.width > 0 && it.height > 0 }
            ?: IntSize(heartFallbackW.roundToInt(), heartFallbackH.roundToInt())
    }
    val heartFxAt: (Offset) -> CallFx = { origin ->
        val size = heartRootSize()
        newHeartFx(++fxTick, origin, size.width.toFloat(), size.height.toFloat())
    }
    val emitHeart: (Offset) -> Unit = { origin -> fxList += heartFxAt(origin) }
    val emitBottomHeart: () -> Unit = {
        val size = heartRootSize()
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        val origin = Offset(
            w * (0.25f + Random.nextFloat() * 0.5f),
            h * (0.76f + Random.nextFloat() * 0.08f),
        )
        fxList += newHeartFx(++fxTick, origin, w, h)
    }
    // 一颗道具 → 一次特效（2026-12-21 修正轮）：戳一戳 = 涟漪（自己发）或震屏 N 下（AI 发），
    // 爱心 = 大爱心粒子（单独的粒子系统，长按连发走 emitHeart），其余播 Lottie。胶囊点击重播走同一个构造。
    val buildPropFx: (WxCallProp, Int, Boolean) -> CallFx = { prop, count, fromAi ->
        when {
            prop.id == WX_CALL_PROP_POKE && fromAi -> CallFx(
                id = ++fxTick, emoji = "", text = "", ripple = false,
                shake = true, shakeCount = count.coerceAtLeast(1),
            )
            prop.id == WX_CALL_PROP_POKE -> CallFx(
                id = ++fxTick, emoji = "", text = UiStrings.get(S.wx_call_fx_poked), ripple = true,
            )
            prop.id == WX_CALL_PROP_HEART -> {
                val size = heartRootSize()
                newHeartFx(
                    ++fxTick,
                    Offset(size.width * 0.5f, size.height * 0.82f),
                    size.width.toFloat(),
                    size.height.toFloat(),
                )
            }
            else -> CallFx(
                id = ++fxTick, emoji = "", text = "", ripple = false,
                prop = prop, shake = prop.id == WX_CALL_PROP_HAMMER,
            )
        }
    }
    // AI 道具特效队列（VM 排队）：顺序逐个播、每颗之间留间隔；最小化时页面不在场，
    // 队列攒着，展开后在这里一次性按序补播（播一条消费一条）。[prop:爱心:N] 依次弹 N 颗。
    LaunchedEffect(propFxQueue) {
        while (true) {
            val item = propFxQueue.firstOrNull() ?: break
            val prop = WxCallProps.byId(item.propId)
            if (prop == null) {
                onConsumePropFx(item.key)
                continue
            }
            if (prop.id == WX_CALL_PROP_HEART) {
                val n = item.count.coerceAtLeast(1)
                repeat(n) { i ->
                    emitBottomHeart()
                    if (i < n - 1) delay(CALL_ACTION_REPEAT_MILLIS)
                }
                delay(450L)
                onConsumePropFx(item.key)
                continue
            }
            fxList += buildPropFx(prop, item.count, true)
            // 等这颗播完再上下一颗：按道具窗口给足间隔（戳一戳按次数放大）。
            val window = when (prop.id) {
                WX_CALL_PROP_HAMMER -> 1900L
                WX_CALL_PROP_SPLASH -> 2300L
                WX_CALL_PROP_LIPS -> 2600L
                WX_CALL_PROP_POKE -> 400L * item.count.coerceAtLeast(1) + 500L
                else -> 1500L
            }
            delay(window)
            onConsumePropFx(item.key)
        }
    }
    // 话题卡（§8.6）：点一张填进输入框并从行里移除；新回复带新一批时重置。
    var usedCards by remember(state.topicCards) { mutableStateOf(setOf<String>()) }
    val topicCards = state.topicCards.filter { it !in usedCards }
    // 返回键 / 侧边滑动返回 = 最小化（与左上角按钮一致）；挂断只走红色挂断钮 / 对方 [挂断]；
    // 透视态里返回先退出透视。
    BackHandler(enabled = !state.endedNotice) {
        when {
            lensOpen -> lensOpen = false
            rearDialogOpen -> rearDialogOpen = false
            else -> onMinimize()
        }
    }
    // 道具反馈：用户点道具 = 本地立即播动画（AI 的道具走 VM 队列补播）。
    val launchPropFx: (WxCallProp, Int) -> Unit = { prop, count ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        fxList += buildPropFx(prop, count, false)
    }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { callRootSize = it.size }
            // 与私聊窗口一致：页面内第一次按下就碰掉定格耗时条（不拦截子元素触摸）。
            .pointerInput(state.callId) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    onDismissCallReplyDuration()
                }
            },
    ) {
        CallStage(
        data = data,
        dataRoot = dataRoot,
        contactId = state.contactId,
        timerText = WechatPromptKit.callClock(elapsed),
        frames = callFramePaths(data, chat, state.callId),
        xrayPaths = callXrayPaths(data, chat, state.callId),
        textCall = textCall,
        backgroundPath = callBackground,
        carouselKey = state.callId,
        frameBusy = frameBusy && !state.endedNotice && !textCall,
        xrayBusy = xrayBusy && !state.endedNotice && !textCall,
        messages = dialogue,
        generating = busy,
        endedNotice = state.endedNotice,
        summary = summary,
        bubblesVisible = bubblesVisible && !lensOpen,
        avatarGlow = avatarGlow,
        dayPart = dayPart,
        darkUi = settings.callDarkUi,
        fxList = fxList,
        onFxDone = { fxList.remove(it) },
        stageActions = WechatCallActions.effective(settings.callActions),
        // 镜片态里点空白被镜片层吃掉（点一下 = 移动镜片中心），到不了这里——
        // 「点空白收起/展开聊天框」和透视互不打架。
        onBackgroundTap = { bubblesVisible = !bubblesVisible },
        onMinimize = if (state.endedNotice) null else onMinimize,
        lensOpen = lensOpen,
        onLensDismiss = { lensOpen = false },
        onLensOpen = if (textCall) null else { { lensOpen = true } },
        sideTools = if (state.endedNotice) null else {
            {
                CallSideTools(
                    muted = state.muted,
                    camRear = state.camRear,
                    covered = state.covered,
                    onToggleMute = { onToggleMute(!state.muted) },
                    onRearCamera = { if (state.camRear) onRearCamera(false, "") else rearDialogOpen = true },
                    onScreenshot = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onScreenshot()
                    },
                    onToggleCover = { onToggleCover(!state.covered) },
                )
            }
        },
        onEditMessage = { editingMsg = it },
        onDeleteMessage = { deletingMsg = it },
        onReplayProp = { msg ->
            val (prop, count) = WxCallProps.parseAct(msg.act)
            if (prop != null) {
                if (prop.id == WX_CALL_PROP_HEART) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    val n = count.coerceAtLeast(1)
                    scope.launch {
                        repeat(n) { i ->
                            emitBottomHeart()
                            if (i < n - 1) delay(CALL_ACTION_REPEAT_MILLIS)
                        }
                    }
                } else {
                    launchPropFx(prop, count)
                }
            }
        },
        onAvatarClick = onOpenProfile?.let { cb -> { cb(state.contactId) } },
        headerMenu = {
            CallHeaderMenu(
                dayNight = normalizeCallDayNight(settings.callDayNight),
                topicCardsOn = settings.callTopicCards,
                xrayOn = settings.callXray,
                darkUiOn = settings.callDarkUi,
                textCall = textCall,
                hasBackground = callBackground != null,
                onSetDayNight = { onSaveSettings(settings.copy(callDayNight = it)) },
                onToggleTopicCards = { onSaveSettings(settings.copy(callTopicCards = it)) },
                onToggleXray = { onSaveSettings(settings.copy(callXray = it)) },
                onToggleDarkUi = { onSaveSettings(settings.copy(callDarkUi = it)) },
                onOpenActionEditor = { actionEditorOpen = true },
                onOpenContextInfo = { contextInfoOpen = true },
                onPickBackground = { pickBackground.launch("image/*") },
                onClearBackground = onClearCallBackground,
            )
        },
    ) {
        if (!state.endedNotice && !lensOpen) {
            Column(Modifier.fillMaxWidth()) {
                if (pending > 0) {
                    CallNoticeBar(
                        pendingCount = pending,
                        generating = busy,
                        elapsedSec = busySec,
                        onGenerate = onGenerateReply,
                        onCancel = onCancelReply,
                    )
                } else if (callReplyDurationSec != null && !settings.autoHideReplyTimer) {
                    // 回复落地后的定格耗时条（同私聊窗口）：触碰页面即消失。
                    CallReplyDoneBar(sec = callReplyDurationSec)
                }
                // 动作条（§8.5）：点 chip = 动作句落一条我的消息（进下一轮上下文）+ 画面反馈。
                // 最左侧固定「道具」入口（2026-12-21 通话三期）：点开原地弹出道具选择浮层。
                // 戳一戳道具按住连计数（140ms 脉冲）、松手按总次数发送。
                CallActionBar(
                    actions = WechatCallActions.effective(settings.callActions),
                    propMenuOpen = propMenuOpen,
                    onTogglePropMenu = { propMenuOpen = !propMenuOpen },
                    onHeartPulse = { origin -> emitHeart(origin) },
                    onProp = { prop, count ->
                        propMenuOpen = false
                        // 爱心在按住期间已逐颗现场弹出（松手只落总次数的消息），别在这里再补播旧的大爱心。
                        if (prop.id != WX_CALL_PROP_HEART) launchPropFx(prop, count)
                        onSendProp(prop.id, count)
                    },
                    onAction = { action ->
                        fxList += CallFx(
                            id = ++fxTick,
                            emoji = action.emoji,
                            text = action.text,
                            ripple = false,
                        )
                        onCallAction(action)
                    },
                    onManage = { actionEditorOpen = true },
                )
                // 话题卡（§8.6）：输入框有内容时整行隐藏（不抢空间、不误覆盖草稿）。
                val xrayOnHint = stringResource(R.string.wx_call_xray_on_hint)
                val xrayOffHint = stringResource(R.string.wx_call_xray_off_hint)
                if (topicCards.isNotEmpty() && input.isBlank()) {
                    ChatTopicCardsRow(
                        cards = topicCards,
                        onPick = { card ->
                            input = card
                            usedCards = usedCards + card
                        },
                    )
                }
                CallInputBar(
                    value = input,
                    onValueChange = { input = it },
                    enabled = !state.muted,
                    sendEnabled = input.isNotBlank(),
                    placeholder = if (state.muted) {
                        stringResource(R.string.wx_call_muted_hint)
                    } else {
                        stringResource(R.string.wx_call_input_hint)
                    },
                    sendLabel = stringResource(R.string.wx_send),
                    hangUpLabel = stringResource(R.string.wx_call_hangup),
                    showEye = settings.callXray && !textCall,
                    xrayOn = state.xrayOn,
                    // 点一下切换的同时把状态讲清楚（用户拍板：就点弹窗，不设首次引导气泡）。
                    onToggleXrayOn = {
                        onToggleXrayOn()
                        Toast.makeText(context, if (!state.xrayOn) xrayOnHint else xrayOffHint, Toast.LENGTH_SHORT).show()
                    },
                    onSend = {
                        val text = input.trim()
                        if (text.isNotEmpty() && !state.muted) {
                            input = ""
                            onSend(text)
                        }
                    },
                    onHangUp = onHangUp,
                )
            }
        }
    }
    }
    if (rearDialogOpen) {
        CallRearDialog(
            rear = state.camRear,
            onConfirm = { target ->
                rearDialogOpen = false
                onRearCamera(true, target)
            },
            onBack = {
                rearDialogOpen = false
                onRearCamera(false, "")
            },
            onDismiss = { rearDialogOpen = false },
        )
    }
    // 编辑台词（2026-12-21）：同私聊的编辑弹窗——台词必填 + 内心选填（清空即删内心）。
    // 从当前 dialogue 里按 id 找，消息已被删掉（旧 id）就不弹。
    dialogue.firstOrNull { it.id == editingMsg?.id }?.let { target ->
        var text by remember(target.id) { mutableStateOf(target.text) }
        var inner by remember(target.id) { mutableStateOf(target.inner) }
        WxDialog(
            onDismiss = { editingMsg = null },
            title = stringResource(R.string.wx_msg_edit_title),
            content = {
                Column {
                    WxTextField(text, { text = it }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 6)
                    if (target.type == WX_MSG_TEXT) {
                        Spacer(Modifier.height(10.dp))
                        WxTextField(
                            inner, { inner = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = stringResource(R.string.wx_inner_edit_hint),
                            minLines = 1, maxLines = 4,
                        )
                    }
                }
            },
            confirmText = stringResource(R.string.wx_save),
            onConfirm = {
                onEditMessage(target.id, text, inner)
                editingMsg = null
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    // 删除确认：台词与动作道具胶囊都走这里（动作道具只删不改）。
    deletingMsg?.let { target ->
        WxDialog(
            onDismiss = { deletingMsg = null },
            text = stringResource(R.string.wx_msg_delete_confirm),
            confirmText = stringResource(R.string.wx_msg_delete),
            onConfirm = {
                onDeleteMessage(target.id)
                deletingMsg = null
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }
    if (actionEditorOpen) {
        CallActionEditor(
            settings = settings,
            onSave = {
                actionEditorOpen = false
                onSaveSettings(it)
            },
            onDismiss = { actionEditorOpen = false },
        )
    }
    if (contextInfoOpen) {
        WxContextInfoDialog(
            title = stringResource(R.string.wx_ctxinfo_title_call),
            subtitle = data.contact(state.contactId)?.displayName()?.takeIf { it.isNotBlank() },
            sections = wxCallContextInfoSections(data, settings, chat),
            onDismiss = { contextInfoOpen = false },
        )
    }
}

@Composable
private fun SnapshotPage(
    state: VideoCallPageState.Snapshot,
    data: WechatData,
    chat: WxChat?,
    dataRoot: File,
    settings: WechatSettings,
    onClose: () -> Unit,
    onOpenProfile: ((String) -> Unit)? = null,
) {
    val call = state.call
    var bubblesVisible by rememberSaveable(call.id) { mutableStateOf(true) }
    // 快照的放大镜（2026-12-21 通话三期）：当前帧有透视图时可以开镜片回看。
    var lensOpen by rememberSaveable(call.id) { mutableStateOf(false) }
    // 快照画面按通话当时的时间算时段（§8.4）：结束时刻优先（为 0 用开始时刻），
    // 回看时与当时一致；固定白天 / 夜晚的设置照常生效。
    val frames = callFramePaths(data, chat, call.id)
    // 没有帧的通话快照（文字版通话，或帧没生成出来）：用背景图 / 大头像背景，不显示「等待画面」与透视。
    val textCall = frames.isEmpty()
    val callBackground = data.contact(call.contactId)?.callBackgroundPath?.takeIf { it.isNotBlank() }
    val dayPart = if (textCall) CallDayPart.DAY else when (normalizeCallDayNight(settings.callDayNight)) {
        WX_CALL_DAYNIGHT_DAY -> CallDayPart.DAY
        WX_CALL_DAYNIGHT_NIGHT -> CallDayPart.NIGHT
        else -> WechatTimeFormat.callDayPart(
            if (call.endedAtMillis != 0L) call.endedAtMillis else call.startedAtMillis,
        )
    }
    BackHandler(enabled = lensOpen) { lensOpen = false }
    CallStage(
        data = data,
        dataRoot = dataRoot,
        contactId = call.contactId,
        timerText = WechatPromptKit.callClock(call.durationSec * 1000L),
        frames = frames,
        xrayPaths = callXrayPaths(data, chat, call.id),
        textCall = textCall,
        backgroundPath = callBackground,
        carouselKey = call.id,
        frameBusy = false,
        messages = callDialogueMessages(chat, call.id),
        generating = false,
        endedNotice = false,
        bubblesVisible = bubblesVisible && !lensOpen,
        dayPart = dayPart,
        darkUi = settings.callDarkUi,
        onBackgroundTap = { if (lensOpen) lensOpen = false else bubblesVisible = !bubblesVisible },
        lensOpen = lensOpen,
        onLensDismiss = { lensOpen = false },
        // 快照不放 ⋯ 菜单（只读，§8.3），但右侧工具栏位置照常保留放大镜（有透视的帧才亮）。
        onLensOpen = if (textCall) null else { { lensOpen = true } },
        onAvatarClick = onOpenProfile?.let { cb -> { cb(call.contactId) } },
        // 快照只读：关闭入口收到顶栏左上角（与通话中最小化钮同款小圆钮）。
        onClose = onClose,
    ) {
        // 快照底部照搬通话页结构（动作条 + 输入栏）并整块禁用：聊天框位置与通话页一致，
        // 发消息 / 动作 / 道具都不生效（2026-12-22 用户要求）。
        if (!lensOpen) {
            CallActionBar(
                actions = WechatCallActions.effective(settings.callActions),
                propMenuOpen = false,
                onTogglePropMenu = {},
                onHeartPulse = {},
                onProp = { _, _ -> },
                onAction = {},
                onManage = {},
                enabled = false,
            )
            CallInputBar(
                value = "",
                onValueChange = {},
                enabled = false,
                sendEnabled = false,
                placeholder = stringResource(R.string.wx_call_snapshot_readonly),
                sendLabel = stringResource(R.string.wx_send),
                hangUpLabel = stringResource(R.string.wx_call_hangup),
                showEye = false,
                xrayOn = false,
                onToggleXrayOn = {},
                onSend = {},
                onHangUp = {},
                showHangUp = false,
            )
        }
    }
}

@Composable
private fun CallStage(
    data: WechatData,
    dataRoot: File,
    contactId: String,
    timerText: String,
    frames: List<String>,
    /** 与 [frames] 同序的透视图路径（2026-12-21 通话三期）：放大镜按当前帧取。 */
    xrayPaths: List<String?> = emptyList(),
    /** 文字版通话（无画面）：不显示等待画面占位，用背景图或大头像背景，不出现透视。 */
    textCall: Boolean = false,
    /** 文字版通话的自传背景图（相对数据根）；null = 默认大头像背景。 */
    backgroundPath: String? = null,
    carouselKey: String,
    frameBusy: Boolean,
    /** 透视图异步生成中（2026-12-21 修正轮）：主帧已渲染，顶栏转圈继续转。 */
    xrayBusy: Boolean = false,
    messages: List<WxMessage>,
    generating: Boolean,
    endedNotice: Boolean,
    summary: WechatViewModel.CallSummary? = null,
    bubblesVisible: Boolean,
    /** 头像光环状态（§8.2）：顶栏与空帧占位的大头像共用（None 不创建动画）。 */
    avatarGlow: WxAvatarGlow = WxAvatarGlow.None,
    /** 画面时段（§8.4）：帧图滤镜 + 暗角；DAY 无滤镜无暗角。 */
    dayPart: CallDayPart = CallDayPart.DAY,
    /** 深色界面（2026-12-22）：上下渐变加深、深色半透明气泡、对话区限高 40% + 顶部渐隐。 */
    darkUi: Boolean = false,
    /** 动作反馈动效（§8.5）：可多颗同时在场上（长按连发的爱心一层层飘）。纯展示层，不吃触摸。 */
    fxList: List<CallFx> = emptyList(),
    onFxDone: (CallFx) -> Unit = {},
    onBackgroundTap: () -> Unit,
    onMinimize: (() -> Unit)? = null,
    /** 顶栏左上角的关闭钮（快照页用）：与最小化钮同款半透明圆钮；null = 不显示。 */
    onClose: (() -> Unit)? = null,
    /** 放大镜透视态开着（全屏镜片看当前帧的透视图）。 */
    lensOpen: Boolean = false,
    /** 退出透视态（点空白 / 底部胶囊 / 返回键）。 */
    onLensDismiss: (() -> Unit)? = null,
    /** 打开透视态的备用入口（快照页没有右侧工具栏时用）：有透视的帧才显示。 */
    onLensOpen: (() -> Unit)? = null,
    /** 生效的通话动作清单（§8.5）：动作胶囊的 label / emoji 按它解析；快照页用内置。 */
    stageActions: List<WxCallAction> = WechatCallActions.builtin(),
    /** 右侧竖排工具栏（2026-12-21 通话三期）：闭麦 / 后置 / 截屏 / 遮挡；快照页不传。 */
    sideTools: (@Composable () -> Unit)? = null,
    /** 气泡长按菜单（2026-12-21：通话消息可编辑删除，同私聊）。 */
    onEditMessage: (WxMessage) -> Unit = {},
    onDeleteMessage: (WxMessage) -> Unit = {},
    onReplayProp: (WxMessage) -> Unit = {},
    /** 顶栏右侧的 ⋯ 菜单（§8.3）；快照页不传（只读）。 */
    headerMenu: (@Composable () -> Unit)? = null,
    /** 点头像进资料页；null = 不提供入口。 */
    onAvatarClick: (() -> Unit)? = null,
    bottom: @Composable () -> Unit,
) {
    val lastIndex = frames.lastIndex
    var frameIndex by rememberSaveable(carouselKey) { mutableIntStateOf(-1) }
    // 右侧竖排工具栏收起状态（2026-12-22）：按场通话记住，收起后只留一颗箭头圆钮。
    var toolsCollapsed by rememberSaveable(carouselKey) { mutableStateOf(false) }
    // 透视态里「按住」钮：按住期间整屏显示透视图、隐藏可拖圆镜片；松手后圆镜片保持关闭，
    // 直到用户点右侧「圆透镜」按钮才重新显示（2026-12-22 用户要求）。
    var holdXray by rememberSaveable(carouselKey) { mutableStateOf(false) }
    var lensCircleVisible by rememberSaveable(carouselKey) { mutableStateOf(true) }
    LaunchedEffect(lensOpen) {
        if (!lensOpen) {
            holdXray = false
            lensCircleVisible = true
        }
    }
    // 帧序列变化（新帧落地）：跟到最右（最新）；用户滑回旧帧后来了新图也跳最新。
    LaunchedEffect(frames.size) {
        frameIndex = if (frames.isEmpty()) -1 else frames.lastIndex
    }
    val shownIndex = frameIndex.coerceIn(0, lastIndex.coerceAtLeast(0))
    val shownXray = xrayPaths.getOrNull(shownIndex)
    // 透视按钮只在「新透视图落地、用户还没点开看过」时闪动：点开一次就记住这张透视图，
    // 这次不再闪；下一张新透视图（路径变了）再重新闪。按 call 隔离，换场通话重新算。
    var seenXrayPath by rememberSaveable(carouselKey) { mutableStateOf<String?>(null) }
    val lensFlashing = shownXray != null && shownXray != seenXrayPath
    LaunchedEffect(lensOpen, shownXray) {
        if (lensOpen && shownXray != null) seenXrayPath = shownXray
    }
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val gradientHeight = (screenHeightDp * 0.58f).dp
    // 深色界面的底部遮罩随气泡显隐淡出（旧样式保持原来的直接显隐）。
    val bottomScrimAlpha by animateFloatAsState(
        targetValue = if (bubblesVisible) 1f else 0f,
        animationSpec = tween(if (darkUi) 220 else 0),
        label = "call-bottom-scrim-alpha",
    )
    // 震屏（大锤 / AI 的戳一戳，2026-12-21 修正轮）：只震画面层（气泡与底部不动）；
    // 戳一戳连 N 下晃 N 下，每下之间留小间隔。
    val shakeFx = fxList.lastOrNull { it.shake }
    val shakeX = remember { Animatable(0f) }
    LaunchedEffect(shakeFx?.id) {
        val fx = shakeFx ?: return@LaunchedEffect
        val swings = listOf(16f, -13f, 9f, -6f, 3f, 0f)
        repeat(fx.shakeCount.coerceAtLeast(1)) { i ->
            swings.forEach { v -> shakeX.animateTo(v, tween(55)) }
            if (i < fx.shakeCount - 1) delay(160)
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // 吃掉空白处的触摸，不漏给底下的聊天窗口（同 WxSlideOver 的教训）；
            // 点画面空白处收起/展开气泡层；横向拖动交给轮播翻帧。
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onBackgroundTap,
            ),
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { translationX = shakeX.value }) {
            CallFrameCarousel(
                data = data,
                frames = frames,
                index = shownIndex,
                dataRoot = dataRoot,
                contactId = contactId,
                avatarGlow = avatarGlow,
                dayPart = dayPart,
                textCall = textCall,
                backgroundPath = backgroundPath,
                onAvatarClick = onAvatarClick,
                onIndexChange = { frameIndex = it },
            )
        }
        // 帧生成中：旧帧上覆一层细微 shimmer（§1.3）。
        if (frameBusy && !textCall) {
            val shimmer by rememberInfiniteTransition(label = "call-shimmer").animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Reverse),
                label = "call-shimmer-alpha",
            )
            Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.03f + 0.05f * shimmer)))
        }
        // 昼夜暗角（§8.4）：本机屏幕感——四周收拢、边缘压暗；在顶部/底部压暗渐变之下。
        CallVignette(dayPart)
        // 顶部渐变压暗（常驻）：顶栏信息叠在亮画面上也读得清；深色界面更高更暗。
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(if (darkUi) maxOf((screenHeightDp * 0.15f).dp, 110.dp) else 200.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Black.copy(alpha = if (darkUi) 0.55f else 0.42f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )
        // 底部渐变压暗，气泡叠在图上可读；气泡收起时不压暗，整张画面无遮挡。
        if (darkUi) {
            // 深色界面：50% 屏高、三段渐变更暗，随气泡显隐淡出/淡入。
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height((screenHeightDp * 0.50f).dp)
                    .graphicsLayer { alpha = bottomScrimAlpha }
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to Color.Transparent,
                                0.45f to Color.Black.copy(alpha = 0.35f),
                                1f to Color.Black.copy(alpha = 0.8f),
                            ),
                        ),
                    ),
            )
        } else if (bubblesVisible) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(gradientHeight)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))),
            )
        }
        Column(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            CallHeader(
                data = data,
                contactId = contactId,
                timerText = timerText,
                frameBusy = frameBusy || xrayBusy,
                avatarGlow = avatarGlow,
                onMinimize = onMinimize,
                onClose = onClose,
                menu = headerMenu,
                darkUi = darkUi,
                onAvatarClick = onAvatarClick,
            )
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                if (bubblesVisible) {
                    CallMessages(
                        messages = messages,
                        generating = generating,
                        data = data,
                        contactId = contactId,
                        actions = stageActions,
                        darkUi = darkUi,
                        onEditMessage = onEditMessage,
                        onDeleteMessage = onDeleteMessage,
                        onReplayProp = onReplayProp,
                    )
                }
            }
            bottom()
        }
        // 顶部中央的胶囊分页指示器（信息条下方）：当前帧高亮长条，前后小点暗示还有更多；
        // 透视态里随底部三栏一起隐藏，给透视图让位。
        if (frames.size > 1 && !lensOpen) {
            FrameDots(
                count = frames.size,
                index = shownIndex,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 66.dp),
            )
        }
        // 放大镜透视态：全屏镜片 / 按住整屏透视图。层在工具栏之下——透视态里右侧两颗钮
        // 始终可点；点镜片圆内移动镜片，点圆和两颗钮以外任意处退出（返回键也可退出）。
        if (!endedNotice && !textCall && lensOpen && shownXray != null) {
            CallLensOverlay(
                xrayPath = shownXray,
                dataRoot = dataRoot,
                dayPart = dayPart,
                holdXray = holdXray,
                circleVisible = lensCircleVisible,
                onDismiss = { onLensDismiss?.invoke() },
            )
        }
        // 右侧竖排工具栏（2026-12-21 通话三期）：不参与气泡收展手势；放大镜**常驻**最下
        // （2026-12-21 修正轮）：当前帧有透视 = 亮态可点，没有 = 暗态点了轻提示；透视异步
        // 生成完成后闪动提醒，但点开看过一次后这次就不再闪，等下一张新透视图再重新闪。
        // 收起/展开钮与工具同规格、固定在列底（底锚定，两态同一屏幕位置）。透视态只留
        // 「透视放大镜」+「按住」两颗钮在列底同位显示。
        val hasLens = onLensOpen != null && !textCall
        if (!endedNotice && (lensOpen || sideTools != null || hasLens)) {
            val toastEmpty = stringResource(R.string.wx_call_lens_empty)
            val gap = 10.dp
            val toggleHeight = 38.dp
            val lensSlot = 44.dp
            val holdHeight = 48.dp
            val toolsHeight = if (sideTools != null) 182.dp else 0.dp
            val contentHeight = (if (sideTools != null) toolsHeight + gap else 0.dp) +
                (if (hasLens) lensSlot else 0.dp)
            // 固定列宽（48dp，容纳按住眼的加大热区）：收起/展开、透视态切换时中轴与图标位置不变，
            // 修掉收起动画结束时整列 44↔38 宽度跳变造成的 3dp 抖动（2026-12-22）。
            val columnWidth = if (hasLens) holdHeight else toggleHeight
            // 透视态三颗钮（圆透镜 38 + 间距 + 退出 44 + 按住眼 48）比普通态高，取二者较大值。
            val lensModeHeight = 38.dp + gap + lensSlot + holdHeight
            val fullHeight = maxOf(
                toggleHeight + gap + contentHeight,
                if (hasLens) lensModeHeight else 0.dp,
            )
            Box(Modifier.align(Alignment.CenterEnd).padding(end = 10.dp)) {
                Column(
                    Modifier.width(columnWidth).height(fullHeight),
                    verticalArrangement = Arrangement.Bottom,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (lensOpen && hasLens) {
                        // 透视态：圆透镜显隐开关（上，圆环图标）→ 红色 X 退出（中，与进入前
                        // 放大镜同槽位，一眼看出是退出）→ 按住看全屏的眼睛（下，热区 48dp）。
                        Box(Modifier.size(toggleHeight), contentAlignment = Alignment.Center) {
                            CallToolButton(
                                icon = WxIcLensCircle,
                                contentDescription = R.string.wx_call_lens_circle,
                                active = lensCircleVisible,
                                onClick = { lensCircleVisible = !lensCircleVisible },
                            )
                        }
                        Spacer(Modifier.height(gap))
                        Box(Modifier.size(lensSlot), contentAlignment = Alignment.Center) {
                            CallToolButton(
                                icon = WxIcClose,
                                contentDescription = R.string.wx_call_lens_exit,
                                active = false,
                                highlight = true,
                                accent = Wx.red,
                                onClick = { onLensDismiss?.invoke() },
                            )
                        }
                        CallHoldToolButton(
                            pressed = holdXray,
                            onHoldChange = { held ->
                                holdXray = held
                                // 松手后圆镜片保持关闭，不自动弹回；等用户点上面的圆透镜钮再显示。
                                if (!held) lensCircleVisible = false
                            },
                        )
                    } else {
                        AnimatedVisibility(
                            visible = !toolsCollapsed,
                            enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                if (sideTools != null) {
                                    sideTools()
                                    if (hasLens) Spacer(Modifier.height(gap))
                                }
                                if (hasLens) {
                                    Box(Modifier.size(lensSlot), contentAlignment = Alignment.Center) {
                                        CallLensToolButton(
                                            ready = shownXray != null,
                                            flashing = lensFlashing,
                                            toastEmpty = toastEmpty,
                                            onOpen = onLensOpen ?: {},
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(gap))
                        CallToolsToggleButton(
                            expanded = !toolsCollapsed,
                            highlight = toolsCollapsed && lensFlashing,
                            onClick = { toolsCollapsed = !toolsCollapsed },
                        )
                    }
                }
            }
        }
        // 动作反馈动效（§8.5）：涟漪 / 爱心 / 上浮小字，放最上层、不吃触摸（pointerInput 不挂）；
        // 每颗独立动画，长按连发时同时在场、各自淡出。
        fxList.forEach { current ->
            key(current.id) { CallFxLayer(fx = current, onDone = { onFxDone(current) }, darkUi = darkUi) }
        }
        if (endedNotice) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                if (summary != null) {
                    // 挂断总结卡片：像真通话的结束回执，ViewModel 停留约 2.6s 后自动退出。
                    Column(
                        Modifier
                            .widthIn(min = 240.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 28.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        WxIcon(
                            WxIcCallEnd,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.9f),
                            modifier = Modifier.size(30.dp),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.wx_call_ended),
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            WechatPromptKit.callClock(summary.durationSec * 1000L) + " · " +
                                stringResource(R.string.wx_call_summary_lines, summary.lines),
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = 14.sp,
                        )
                    }
                } else {
                    Text(
                        stringResource(R.string.wx_call_ended),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

/**
 * 通话舞台的大头像（文字版通话 / 首帧未到时的默认背景）：正式联系人用联系人头像；
 * 临时会话（附近陌生人）没有联系人记录，回落到附近档案的头像与名字——2026-12-25 之前
 * 舞台区两处只走 [WxContactAvatar]，陌生人永远显示「?」占位（顶栏早有陌生人分支，这里漏了）。
 */
@Composable
private fun WxCallStageAvatar(data: WechatData, contactId: String) {
    val contact = data.contact(contactId)
    val nearbyPerson = if (contact == null) data.nearbyPeople.firstOrNull { it.id == contactId } else null
    if (nearbyPerson != null) {
        WxAvatar(
            file = rememberNearbyAvatarFile(nearbyPerson),
            name = nearbyPerson.name.ifBlank { "?" },
            size = 140.dp,
        )
    } else {
        WxContactAvatar(data = data, contactId = contactId, size = 140.dp)
    }
}

/**
 * 通话页顶栏：最小化钮 + 联系人圆形头像 + 名字 +「视频通话 · 计时」+ 帧生成的转圈 + ⋯ 菜单。
 * 计时并进副标题（以前整条顶栏只有一个孤零零的 mm:ss），一眼知道在跟谁通、通了多久。
 * 头像带状态光环（§8.2）：回复生成中思考弧、台词播放中呼吸光环——通话页整页深色，光环用白色。
 */
@Composable
private fun CallHeader(
    data: WechatData,
    contactId: String,
    timerText: String,
    frameBusy: Boolean,
    avatarGlow: WxAvatarGlow,
    onMinimize: (() -> Unit)?,
    /** 快照页顶栏左上角的关闭钮；null = 不显示。 */
    onClose: (() -> Unit)? = null,
    menu: (@Composable () -> Unit)? = null,
    darkUi: Boolean = false,
    /** 点头像进联系人资料页；null = 不可点。 */
    onAvatarClick: (() -> Unit)? = null,
) {
    val contact = data.contact(contactId)
    // 临时会话（附近人）没有联系人记录：名字 / 头像回落到附近档案。
    val nearbyPerson = if (contact == null) data.nearbyPeople.firstOrNull { it.id == contactId } else null
    val name = contact?.displayName().orEmpty().ifBlank { nearbyPerson?.name.orEmpty() }.ifBlank { "?" }
    val callLabel = stringResource(R.string.wx_plus_video_call)
    val shadow = if (darkUi) {
        Shadow(Color.Black.copy(alpha = 0.7f), Offset(0f, 1f), 4f)
    } else {
        Shadow(Color.Black.copy(alpha = 0.45f), Offset(0f, 1f), 3f)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onClose != null) {
            // 快照关闭：顶栏左上角同款半透明圆钮（与通话中最小化钮同位同规格）。
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.30f))
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                WxIcon(
                    WxIcClose,
                    contentDescription = stringResource(R.string.wx_call_close),
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
        } else if (onMinimize != null) {
            // 最小化：只收起通话页，通话继续（微信内悬浮小窗，点它回全屏）。
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.30f))
                    .clickable(onClick = onMinimize),
                contentAlignment = Alignment.Center,
            ) {
                WxIcon(
                    WxIcMinimize,
                    contentDescription = stringResource(R.string.wx_call_minimize),
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
        }
        Box(
            Modifier.then(
                if (onAvatarClick != null) Modifier.clickable(onClick = onAvatarClick) else Modifier,
            ),
        ) {
            WxAvatarRing(
                glow = avatarGlow,
                size = 36.dp,
                corner = 18.dp,
                tint = Color.White,
            ) {
                WxAvatar(
                    file = if (nearbyPerson != null) rememberNearbyAvatarFile(nearbyPerson) else rememberWxAvatarFile(contact),
                    name = name,
                    size = 36.dp,
                    corner = 18.dp,
                    modifier = Modifier.border(1.dp, Color.White.copy(alpha = 0.55f), CircleShape),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(shadow = shadow),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                WxIcon(
                    WxIcCamera,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "$callLabel · $timerText",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(shadow = shadow),
                )
                // 信号指示（仿真）：画面在生成 = 只亮一格（信号一般），空闲 = 三格全亮（信号良好）。
                // 只留图标——「信号良好」四个字在窄屏会被名字和计时挤变形。
                Spacer(Modifier.width(8.dp))
                CallSignalBars(busy = frameBusy)
            }
        }
        // 本轮画面正在生成：右上角的转圈（靠近页面上方，一眼能看到）。
        if (frameBusy) {
            Spacer(Modifier.width(8.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = Color.White,
            )
        }
        // ⋯ 菜单（§8.3）：画面时段 / 话题卡 / 通话动作管理；快照页不挂。
        if (menu != null) {
            Spacer(Modifier.width(6.dp))
            Box {
                val menuOpen = remember { mutableStateOf(false) }
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.30f))
                        .clickable { menuOpen.value = true },
                    contentAlignment = Alignment.Center,
                ) {
                    WxIcon(
                        WxIcMore,
                        contentDescription = stringResource(R.string.wx_more),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(expanded = menuOpen.value, onDismissRequest = { menuOpen.value = false }) {
                    menu()
                }
            }
        }
    }
}

/**
 * 通话页的 ⋯ 菜单内容（§8.3）：画面时段（单选三项，选中即生效——菜单无遮罩，画面当场可见）、
 * 话题卡开关、通话动作管理。写 [WechatSettings]，改动立即生效。
 * [textCall] = 文字版通话（无画面）：隐藏画面时段 / 透视按钮，改为通话背景图上传 / 恢复默认。
 */
@Composable
private fun CallHeaderMenu(
    dayNight: String,
    topicCardsOn: Boolean,
    xrayOn: Boolean,
    darkUiOn: Boolean,
    onSetDayNight: (String) -> Unit,
    onToggleTopicCards: (Boolean) -> Unit,
    onToggleXray: (Boolean) -> Unit,
    onToggleDarkUi: (Boolean) -> Unit,
    onOpenActionEditor: () -> Unit,
    onOpenContextInfo: () -> Unit = {},
    textCall: Boolean = false,
    hasBackground: Boolean = false,
    onPickBackground: () -> Unit = {},
    onClearBackground: () -> Unit = {},
) {
    if (textCall) {
        // 文字版背景图：选一张相册图当通话背景，或恢复默认大头像背景。
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wx_call_menu_background_pick)) },
            onClick = onPickBackground,
        )
        if (hasBackground) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.wx_call_menu_background_reset)) },
                onClick = onClearBackground,
            )
        }
    } else {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wx_call_menu_daynight)) },
            enabled = false,
            onClick = {},
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wx_call_menu_daynight_auto)) },
            leadingIcon = {
                RadioButton(selected = dayNight == WX_CALL_DAYNIGHT_AUTO, onClick = null)
            },
            onClick = { onSetDayNight(WX_CALL_DAYNIGHT_AUTO) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wx_call_menu_daynight_day)) },
            leadingIcon = {
                RadioButton(selected = dayNight == WX_CALL_DAYNIGHT_DAY, onClick = null)
            },
            onClick = { onSetDayNight(WX_CALL_DAYNIGHT_DAY) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wx_call_menu_daynight_night)) },
            leadingIcon = {
                RadioButton(selected = dayNight == WX_CALL_DAYNIGHT_NIGHT, onClick = null)
            },
            onClick = { onSetDayNight(WX_CALL_DAYNIGHT_NIGHT) },
        )
    }
    DropdownMenuItem(
        text = { Text(stringResource(R.string.wx_call_menu_topic_cards)) },
        trailingIcon = {
            Switch(checked = topicCardsOn, onCheckedChange = null)
        },
        onClick = { onToggleTopicCards(!topicCardsOn) },
    )
    if (!textCall) {
        // 透视按钮显隐（2026-12-21 修正轮）：开 = 输入框旁展示透视眼睛开关；
        // 关 = 不展示，透视功能整体不可用（眼睛点亮后一直生效，直到用户手动关掉）。
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wx_call_menu_eye)) },
            trailingIcon = {
                Switch(checked = xrayOn, onCheckedChange = null)
            },
            onClick = { onToggleXray(!xrayOn) },
        )
    }
    // 深色界面（2026-12-22）：切到深色半透明气泡 + 加深渐变 + 对话区限高 40% + 顶部渐隐。
    DropdownMenuItem(
        text = { Text(stringResource(R.string.wx_call_menu_dark_ui)) },
        trailingIcon = {
            Switch(checked = darkUiOn, onCheckedChange = null)
        },
        onClick = { onToggleDarkUi(!darkUiOn) },
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.wx_call_menu_actions)) },
        onClick = onOpenActionEditor,
    )
    // 只读上下文说明：通话与聊天共用同一条请求路径，材料开关也共用。
    DropdownMenuItem(
        text = { Text(stringResource(R.string.wx_ctxinfo_entry)) },
        onClick = onOpenContextInfo,
    )
}

/** 信号格指示：三根柱，[busy] 时只亮一根（信号一般），否则三根全亮（信号良好）。 */
@Composable
private fun CallSignalBars(busy: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.Bottom) {
        val heights = listOf(6.dp, 9.dp, 12.dp)
        heights.forEachIndexed { index, h ->
            val lit = !busy || index == 0
            Box(
                Modifier
                    .padding(end = 2.dp)
                    .size(width = 3.dp, height = h)
                    .background(
                        if (lit) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.32f),
                        RoundedCornerShape(1.dp),
                    ),
            )
        }
    }
}

/**
 * 通话画面轮播：左右拖动手感（跟手、松手吸附、首尾 0.2 橡皮筋）；新帧落地自动跟到最新。
 * 每页一张静态帧图；首帧未到 = 头像暗化占位。
 */
@Composable
private fun CallFrameCarousel(
    data: WechatData,
    frames: List<String>,
    index: Int,
    dataRoot: File,
    contactId: String,
    avatarGlow: WxAvatarGlow,
    dayPart: CallDayPart,
    textCall: Boolean = false,
    backgroundPath: String? = null,
    /** 占位大头像点击进联系人资料页；null = 不可点。 */
    onAvatarClick: (() -> Unit)? = null,
    onIndexChange: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().background(Color.Black)) {
        val widthPx = constraints.maxWidth.toFloat()
        if (frames.isEmpty()) {
            if (textCall) {
                // 文字版通话（或已结束的通话快照）：有自传背景图就铺满，没有就大头像背景。
                // 不显示「等待画面…」（文字版不生成帧，永远等不到）。
                val bg = backgroundPath?.takeIf { it.isNotBlank() }
                if (bg != null) {
                    SubcomposeAsyncImage(
                        model = File(dataRoot, bg),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .padding(top = 96.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.then(
                                if (onAvatarClick != null) Modifier.clickable(onClick = onAvatarClick) else Modifier,
                            ),
                        ) {
                            WxAvatarRing(glow = avatarGlow, size = 140.dp, corner = 70.dp, tint = Color.White) {
                                WxCallStageAvatar(data = data, contactId = contactId)
                            }
                        }
                    }
                }
                return@BoxWithConstraints
            }
            // 首帧还没到：头像压暗、整体放在顶栏下方（2026-12-21 通话三期——原来居中，
            // 「等待画面」字样会和底部气泡区撞在一起）；光环照常亮（§8.2）。
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(top = 96.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.alpha(0.5f).then(
                        if (onAvatarClick != null) Modifier.clickable(onClick = onAvatarClick) else Modifier,
                    ),
                ) {
                    WxAvatarRing(glow = avatarGlow, size = 140.dp, corner = 70.dp, tint = Color.White) {
                        WxContactAvatar(data = data, contactId = contactId, size = 140.dp)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.wx_call_frame_pending),
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 14.sp,
                )
            }
            return@BoxWithConstraints
        }
        // 轮播位移（像素）：拖动直接写它；吸附/新帧归位用动画协程写它。
        var offsetPx by remember { mutableFloatStateOf(0f) }
        var current by remember { mutableIntStateOf(index.coerceIn(0, frames.lastIndex)) }
        var settleJob by remember { mutableStateOf<Job?>(null) }
        val scope = rememberCoroutineScope()
        val slideSpec = tween<Float>(400, easing = CubicBezierEasing(0.25f, 1f, 0.5f, 1f))
        // 外部改目标（新帧落地）：相邻页滑过去，跨多页直接跳。
        LaunchedEffect(index, frames.size, widthPx) {
            val target = index.coerceIn(0, frames.lastIndex)
            if (target == current) return@LaunchedEffect
            settleJob?.cancel()
            if (abs(target - current) > 1) {
                current = target
                offsetPx = 0f
            } else {
                val dir = if (target > current) 1 else -1
                animate(offsetPx, -dir * widthPx, animationSpec = slideSpec) { value, _ -> offsetPx = value }
                current = target
                offsetPx = 0f
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(frames.size, current, widthPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var total = 0f
                        var dragging = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val dx = change.positionChange().x
                            total += dx
                            if (!dragging && abs(total) > viewConfiguration.touchSlop) {
                                dragging = true
                                settleJob?.cancel()
                            }
                            if (dragging) {
                                change.consume()
                                val next = offsetPx + dx
                                val overscroll =
                                    (current == 0 && next > 0f) || (current == frames.lastIndex && next < 0f)
                                // 首尾越界阻尼 0.2：还能拉动，但明显发涩，松手回弹。
                                offsetPx += if (overscroll) dx * 0.2f else dx
                            }
                        }
                        if (!dragging) return@awaitEachGesture
                        val threshold = widthPx * 0.2f
                        val target = when {
                            offsetPx <= -threshold && current < frames.lastIndex -> current + 1
                            offsetPx >= threshold && current > 0 -> current - 1
                            else -> current
                        }
                        if (target == current) {
                            // 没到翻页阈值 / 边界回弹：轻微弹性回位。
                            settleJob = scope.launch {
                                animate(offsetPx, 0f, animationSpec = spring(dampingRatio = 0.72f, stiffness = 480f)) { value, _ ->
                                    offsetPx = value
                                }
                            }
                        } else {
                            val dir = if (target > current) 1 else -1
                            settleJob = scope.launch {
                                animate(offsetPx, -dir * widthPx, animationSpec = slideSpec) { value, _ -> offsetPx = value }
                                current = target
                                offsetPx = 0f
                                onIndexChange(target)
                            }
                        }
                    }
                },
        ) {
            for (i in (current - 1)..(current + 1)) {
                if (i !in frames.indices) continue
                key(i) {
                    FrameImage(
                        path = frames[i],
                        dataRoot = dataRoot,
                        dayPart = dayPart,
                        modifier = Modifier
                            .fillMaxSize()
                            .offset {
                                IntOffset(
                                    ((i - current) * widthPx + offsetPx).roundToInt(),
                                    0,
                                )
                            },
                    )
                }
            }
        }
    }
}

/** 单帧：Coil 加载媒体文件铺满裁切（静态，不做呼吸缩放/位移动画）；按画面时段套滤镜（§8.4）。 */
@Composable
private fun FrameImage(path: String, dataRoot: File, dayPart: CallDayPart, modifier: Modifier) {
    Box(modifier) {
        SubcomposeAsyncImage(
            model = File(dataRoot, path),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            colorFilter = callDayColorFilter(dayPart),
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * 画面时段 → 帧图滤镜（§8.4）：语义是「本机屏幕感」，模拟看屏幕的环境光，不改画面内容
 * 本身的色调。黄昏轻微偏暖（R×1.06、B×0.90）；夜晚压暗 ×0.82 再轻暖（R×1.04、B×0.92，
 * 乘进同一组系数）；白天无滤镜。
 */
private fun callDayColorFilter(part: CallDayPart): ColorFilter? = when (part) {
    CallDayPart.DAY -> null
    CallDayPart.DUSK -> ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
        1.06f, 0f, 0f, 0f, 0f,
        0f, 1.00f, 0f, 0f, 0f,
        0f, 0f, 0.90f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    )))
    CallDayPart.NIGHT -> {
        val dim = 0.82f
        ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
            dim * 1.04f, 0f, 0f, 0f, 0f,
            0f, dim, 0f, 0f, 0f,
            0f, 0f, dim * 0.92f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )))
    }
}

/**
 * 昼夜暗角（§8.4）：径向渐变，边缘压暗——黄昏 alpha 0.18、夜晚 0.34；白天没有。
 * 叠在画面上、顶部/底部压暗渐变之下（先画暗角再画遮罩渐变）。
 */
@Composable
private fun CallVignette(part: CallDayPart) {
    if (part == CallDayPart.DAY) return
    val edge = if (part == CallDayPart.NIGHT) 0.34f else 0.18f
    Canvas(Modifier.fillMaxSize()) {
        drawRect(
            brush = Brush.radialGradient(
                0f to Color.Transparent,
                0.55f to Color.Transparent,
                1f to Color.Black.copy(alpha = edge),
                center = Offset(size.width / 2f, size.height / 2f),
                radius = maxOf(size.width, size.height) * 0.72f,
            ),
        )
    }
}

/** 顶部胶囊分页指示器：激活项拉伸成高亮长条，超过 5 张时两端的点缩小并随窗口跟随。 */
@Composable
private fun FrameDots(count: Int, index: Int, modifier: Modifier = Modifier) {
    val window = 5
    val start = (index - window / 2).coerceIn(0, (count - window).coerceAtLeast(0))
    val end = (start + window).coerceAtMost(count)
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.28f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in start until end) {
            val active = i == index
            val edge = count > window && ((i == start && start > 0) || (i == end - 1 && end < count))
            val width by animateDpAsState(
                targetValue = when {
                    active -> 18.dp
                    edge -> 4.dp
                    else -> 6.dp
                },
                animationSpec = tween(260, easing = CubicBezierEasing(0.25f, 1f, 0.5f, 1f)),
                label = "dot-width",
            )
            Box(
                Modifier
                    .size(width = width, height = if (active) 6.dp else if (edge) 4.dp else 6.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (active) 0.95f else 0.45f)),
            )
        }
    }
}


/**
 * 通话消息气泡区：只显示本场通话的台词；整块对话区是一块带边框的半透明深色面板
 * （与背景画面分开，「对话框」有自己可见的轮廓），限高在底部约 3/5 屏、内部滚动；
 * 不再显示联系人头像；气泡用浅色磨砂透明样式（点气泡展开/收起 [内心]）。
 */
@Composable
private fun CallMessages(
    messages: List<WxMessage>,
    generating: Boolean,
    data: WechatData,
    contactId: String,
    /** 生效的通话动作清单（§8.5）：动作胶囊按 id 找 label / emoji（内置走四语言）。 */
    actions: List<WxCallAction> = emptyList(),
    /** 长按台词气泡 → 编辑（2026-12-21：通话消息与私聊同款可编辑）。 */
    onEditMessage: (WxMessage) -> Unit = {},
    /** 长按气泡 / 动作道具胶囊 → 删除（动作道具只删不改）。 */
    onDeleteMessage: (WxMessage) -> Unit = {},
    /** 点击道具胶囊 → 重播该道具动画（2026-12-21 修正轮）。 */
    onReplayProp: (WxMessage) -> Unit = {},
    /** 深色界面（2026-12-22）：限高 40% + 顶部渐隐遮罩。 */
    darkUi: Boolean = false,
) {
    val scroll = rememberScrollState()
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    // 只在「来了新消息（条数变多）」或「开始生成」时自动滚到底；删除 / 编辑不改滚动位置。
    var lastCount by remember { mutableIntStateOf(-1) }
    LaunchedEffect(messages.size, generating) {
        val count = messages.size
        if (lastCount < 0 || count > lastCount || generating) {
            scroll.animateScrollTo(scroll.maxValue)
        }
        lastCount = count
    }
    // 两种界面共用 48% 限高（2026-12-22 折中：旧版 57.6% 太顶、深色版 40% 有点远）。
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.48f).dp
    // 顶部渐隐带高度（容器 18%）：首条消息前预留等高的空白，让消息从渐隐带下沿开始，
    // 内容铺满限高时第一条也完整可见；往上滚的旧消息仍会穿过渐隐带淡出（2026-12-22 用户要求）。
    val fadeBand = maxHeight * 0.18f
    // 对话区顶部渐隐（两种界面共用）：上滚的旧消息在容器顶部 18% 淡出，无生硬边界。
    val fadeMask = Modifier
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val fadeHeight = size.height * 0.18f
            if (fadeHeight > 0f) {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black),
                        startY = 0f,
                        endY = fadeHeight,
                    ),
                    topLeft = Offset.Zero,
                    size = size.copy(height = fadeHeight),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
    // 对话区去掉外框与底色（2026-12-21 通话三期）：背景画面全屏出血，气泡直接浮在画面上，
    // 可读性交给底部渐变压暗与气泡自己的磨砂底——不再「弹窗套弹窗」。
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .heightIn(max = maxHeight)
            .then(fadeMask)
            .verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 首条消息前方的留白 = 渐隐带高度：渐隐只吃掉上滚的旧消息，不吃第一条。
        Spacer(Modifier.height(fadeBand))
        messages.forEach { msg ->
            val mine = msg.senderId == WX_ME
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
            ) {
                if (msg.act != null) {
                    // 通话动作（§8.5）：画成我方小胶囊（图标 + 「戳一戳 ×3」），不按台词气泡画；
                    // 无语音入口、不可展开，不计入挂断总结。AI 误输出的纯动作行兜底渲染成胶囊，
                    // 长按给「编辑 / 删除」菜单；道具胶囊保持点击重播、长按删除。
                    CallActCapsule(
                        msg = msg, actions = actions,
                        onReplay = { onReplayProp(msg) },
                        onEdit = { onEditMessage(msg) },
                        onDelete = { onDeleteMessage(msg) },
                    )
                } else {
                    CallBubble(
                        msg = msg,
                        mine = mine,
                        expanded = expanded[msg.id] == true,
                        onToggleInner = { expanded[msg.id] = expanded[msg.id] != true },
                        contact = data.contact(msg.senderId) ?: data.contact(contactId),
                        onEdit = { onEditMessage(msg) },
                        onDelete = { onDeleteMessage(msg) },
                        darkUi = darkUi,
                    )
                }
            }
        }
        if (generating) {
            // 对方正在说话：声波动画 + 一行状态，不再是干等一行灰字。
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                val genGradient = if (darkUi) {
                    listOf(Color(0xFF121216).copy(alpha = 0.62f), Color(0xFF121216).copy(alpha = 0.54f))
                } else {
                    listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.14f))
                }
                val genBorder = if (darkUi) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.28f)
                Row(
                    Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Brush.verticalGradient(genGradient))
                        .border(1.dp, genBorder, RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TtsWaveBars(color = Color.White.copy(alpha = 0.92f), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.wx_call_speaking),
                        fontSize = 15.sp,
                        color = Color.White.copy(alpha = 0.92f),
                    )
                }
            }
        }
    }
}

/** 通话气泡：浅色磨砂玻璃（半透明乳白渐变 + 细白描边）；我方用主题色半透明。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CallBubble(
    msg: WxMessage,
    mine: Boolean,
    expanded: Boolean,
    onToggleInner: () -> Unit,
    contact: WxContact? = null,
    /** 长按菜单（2026-12-21）：编辑 / 删除，与私聊同款；双方台词都可改。 */
    onEdit: () -> Unit = {},
    onDelete: () -> Unit = {},
    /** 深色界面（2026-12-22）：深色半透明底 + 细白描边。 */
    darkUi: Boolean = false,
) {
    val hasInner = msg.inner.isNotBlank()
    val graph = LocalTellevGraph.current
    val context = LocalContext.current
    val ttsSettings by graph.ttsRuntime.settings.collectAsState()
    val ttsPlayback by graph.ttsPlayer.state.collectAsState()
    val ttsSynthesis by graph.ttsRuntime.synthesisState.collectAsState()
    val cacheRevision by graph.ttsRuntime.cacheRevision.collectAsState()
    val voiceKey = "wx-call-${msg.id}"
    val speakText = remember(msg.text) { TtsTextCleaner.speechText(msg.text) }
    // 通话台词只给联系人发的话加语音入口（「我」的不加）；括号里的动作描写不进 TTS 入参。
    val voiceCaller = LocalWechatVoiceCaller.current
    val mayUseVoice = LocalWechatVoiceAccess.current
    val voice = contact?.ttsVoice.orEmpty().takeIf {
        !mine && it.isNotBlank() && speakText.isNotBlank() && mayUseVoice() && ttsSettings.isReady()
    }
    val synthesizing = ttsSynthesis.isSpinning(voiceKey) ||
        (ttsPlayback.key == voiceKey && ttsPlayback.phase == TtsPlayPhase.SYNTHESIZING)
    val playing = ttsPlayback.key == voiceKey && ttsPlayback.phase == TtsPlayPhase.PLAYING
    // 已生成进缓存（可立即播放）vs 还没生成：静态图标区分。
    val ready = remember(cacheRevision, ttsSettings, voice, msg.text, contact?.ttsCfg, contact?.ttsTimesteps, contact?.ttsEmotion) {
        voice != null && graph.ttsRuntime.isCached(
            context = voiceCaller,
            voice = voice,
            rawText = msg.text,
            cfgValue = contact?.ttsCfg,
            inferenceTimesteps = contact?.ttsTimesteps,
            emotionOverride = contact?.ttsEmotion,
        )
    }
    val pending = voice != null && !ready
    val maxWidth = ((LocalConfiguration.current.screenWidthDp - 24).dp) * 0.78f
    val shape = RoundedCornerShape(
        topStart = 18.dp,
        topEnd = 18.dp,
        bottomStart = if (mine) 18.dp else 6.dp,
        bottomEnd = if (mine) 6.dp else 18.dp,
    )
    // 单个气泡保持轻描边（边界感的下限）；对话区容器没有外框（2026-12-21 通话三期）。
    val gradient = if (darkUi) {
        if (mine) {
            val brand = lerp(Wx.brand, Color.Black, 0.45f)
            listOf(brand.copy(alpha = 0.68f), brand.copy(alpha = 0.56f))
        } else {
            listOf(Color(0xFF121216).copy(alpha = 0.60f), Color(0xFF121216).copy(alpha = 0.56f))
        }
    } else if (mine) {
        listOf(Wx.brand.copy(alpha = 0.62f), Wx.brand.copy(alpha = 0.40f))
    } else {
        listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.15f))
    }
    val textShadow = if (darkUi) {
        Shadow(Color.Black.copy(alpha = 0.55f), Offset(0f, 1f), 4f)
    } else {
        Shadow(Color.Black.copy(alpha = 0.35f), Offset(0f, 1f), 2f)
    }
    // 正在播放的那句（§8.2）：描边跟着呼吸（点了哪句、哪句在说一眼可见）；其余气泡照旧轻描边。
    val borderAlpha = if (playing) {
        rememberInfiniteTransition(label = "call-bubble-breath").animateFloat(
            initialValue = if (darkUi) 0.18f else 0.25f,
            targetValue = if (darkUi) 0.65f else 0.75f,
            animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
            label = "call-bubble-breath-alpha",
        ).value
    } else {
        if (darkUi) 0.12f else 0.32f
    }
    var menuOpen by remember { mutableStateOf(false) }
    Box(
        Modifier
            .widthIn(max = maxWidth)
            .clip(shape)
            .background(Brush.verticalGradient(gradient))
            .border(1.dp, Color.White.copy(alpha = borderAlpha), shape)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { if (hasInner) onToggleInner() },
                onLongClick = { menuOpen = true },
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        // 长按菜单（与私聊消息同款：编辑 / 删除）。
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.wx_msg_edit)) },
                onClick = {
                    menuOpen = false
                    onEdit()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.wx_msg_delete)) },
                onClick = {
                    menuOpen = false
                    onDelete()
                },
            )
        }
        Column {
            // 台词里的括号段（朗读指令 / 动作神态）弱化（2026-12-21 通话三期）：
            // 小一号、半透明灰字——它占的面积常比正文还大，抢戏。
            val annotated = remember(msg.text) { buildCallSpeech(msg.text) }
            Text(
                annotated,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                color = Color.White,
                style = TextStyle(shadow = textShadow),
            )
            // 每句联系人台词后跟一个语音图标：合成中转圈，播放中声波动画，再点重播。
            if (voice != null) {
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .align(Alignment.End)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.20f))
                        .clickable {
                            // 同微信语音条：播放中再点一下 = 停止，下次点从头播。
                            if (ttsPlayback.key == voiceKey && ttsPlayback.phase != TtsPlayPhase.IDLE) {
                                graph.ttsPlayer.stop()
                                return@clickable
                            }
                            graph.ttsPlayer.play(
                                key = voiceKey,
                                // 传原文：剥不剥括号由 TtsRuntime 按当前 provider 决定（VoxCPM2 保留指令）；
                                // 联系人语音设置里保存的情绪 / cfg / steps 覆盖 App 全局值（null = 跟随全局）。
                                synthesize = {
                                    check(mayUseVoice())
                                    graph.ttsRuntime.synthesizeInteractive(
                                        context = voiceCaller,
                                        key = voiceKey,
                                        voice = voice,
                                        rawText = msg.text,
                                        cfgValue = contact?.ttsCfg,
                                        inferenceTimesteps = contact?.ttsTimesteps,
                                        emotionOverride = contact?.ttsEmotion,
                                    )
                                },
                                onError = { error ->
                                    Toast.makeText(
                                        context,
                                        ttsErrorMessage(context, error),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        synthesizing -> CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                        playing -> TtsWaveBars(color = Color.White, modifier = Modifier.size(14.dp))
                        else -> WxIcon(
                            if (pending) WxIcVoicePending else WxIcVoice,
                            contentDescription = stringResource(R.string.tts_voice_play_cd),
                            tint = Color.White.copy(alpha = if (pending) 0.7f else 1f),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            if (hasInner) {
                if (expanded) {
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.22f)))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        msg.inner,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        fontStyle = FontStyle.Italic,
                        color = Color.White.copy(alpha = 0.82f),
                        style = TextStyle(shadow = textShadow),
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        stringResource(R.string.wx_inner_collapse),
                        fontSize = 11.sp,
                        color = Color.White.copy(alpha = 0.65f),
                    )
                } else {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WxIcon(
                            WxIcInner,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.78f),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            stringResource(R.string.wx_inner_label),
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.78f),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 通话页待回复条（同私聊窗口的待回复条）：有用户消息未回复时出现，「生成回复」按钮才请求；
 * 生成中换成转圈 + 已等待秒数 + 「停止」（中止这轮在途请求，待回复消息保留）。
 */
@Composable
private fun CallNoticeBar(
    pendingCount: Int,
    generating: Boolean,
    elapsedSec: Int,
    onGenerate: () -> Unit,
    onCancel: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.38f))
            .border(1.dp, Color.White.copy(alpha = 0.18f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (generating) {
                stringResource(R.string.wx_typing_indicator)
            } else {
                stringResource(R.string.wx_pending_bar, pendingCount)
            },
            fontSize = 13.sp,
            color = Color.White,
            modifier = Modifier.weight(1f),
        )
        if (generating) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = Color.White,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.wx_typing_elapsed, elapsedSec),
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.82f),
            )
            if (onCancel != null) {
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.wx_stop),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                        .clickable(onClick = onCancel)
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                )
            }
        } else {
            Text(
                stringResource(R.string.wx_generate_reply),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Wx.brand)
                    .clickable(onClick = onGenerate)
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            )
        }
    }
}

/** 通话页回复落地后的定格耗时条：与待回复条同款深色悬浮卡片，触碰页面即消失。 */
@Composable
private fun CallReplyDoneBar(sec: Int) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.38f))
            .border(1.dp, Color.White.copy(alpha = 0.18f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.wx_reply_done_elapsed, sec),
            fontSize = 13.sp,
            color = Color.White,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 通话页输入栏：左侧透视眼睛开关 + 半透明输入框 + 发送 + 红色挂断钮。 */
@Composable
private fun CallInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    sendEnabled: Boolean,
    placeholder: String,
    sendLabel: String,
    hangUpLabel: String,
    /** 是否展示眼睛开关（⋯ 菜单的「透视按钮」控制，2026-12-21 修正轮）。 */
    showEye: Boolean,
    /** 透视开关：亮着 = 每轮回复强制画面行 + 透视提示词（一直生效，再点一下才关掉）。 */
    xrayOn: Boolean,
    onToggleXrayOn: () -> Unit,
    onSend: () -> Unit,
    onHangUp: () -> Unit,
    /** 快照页禁用态不显示红色挂断钮（关闭入口在顶栏左上角）。 */
    showHangUp: Boolean = true,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 透视开关（眼睛图标——与工具栏放大镜区分：眼睛=要透视，放大镜=看透视）；
        // 点亮后一直生效，放输入框旁最直觉；亮起带品牌色微光。
        if (showEye) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (xrayOn) Wx.brand.copy(alpha = 0.45f) else Color.Black.copy(alpha = 0.30f))
                    .clickable(onClick = onToggleXrayOn),
                contentAlignment = Alignment.Center,
            ) {
                WxIcon(
                    WxIcEye,
                    contentDescription = stringResource(R.string.wx_call_xray_once_desc),
                    tint = if (xrayOn) Color.White else Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
        }
        Box(
            Modifier
                .weight(1f)
                .background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(20.dp))
                .padding(horizontal = 14.dp, vertical = 9.dp),
        ) {
            val style = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, color = Color.White)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                maxLines = 4,
                textStyle = style,
                cursorBrush = SolidColor(Color.White),
                modifier = Modifier.fillMaxWidth(),
            )
            if (value.isEmpty()) {
                Text(placeholder, style = style.copy(color = Color.White.copy(alpha = 0.62f)), maxLines = 1)
            }
        }
        if (value.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .height(40.dp)
                    .background(Wx.brand, RoundedCornerShape(8.dp))
                    .clickable(enabled = sendEnabled, onClick = onSend)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(sendLabel, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (showHangUp) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Wx.red)
                    .clickable(onClick = onHangUp),
                contentAlignment = Alignment.Center,
            ) {
                WxIcon(WxIcCallEnd, contentDescription = hangUpLabel, tint = Color.White, modifier = Modifier.size(26.dp))
            }
        }
    }
}

// ----------------------------------------------------------------------
// 动作条（§8.5）/ 话题卡（§8.6）/ 反馈动效 / 动作管理
// ----------------------------------------------------------------------

/** 一次动作的画面反馈：涟漪（戳一戳）/ 表情飘过 / 小字上浮 / 道具 Lottie。纯展示层，不吃触摸。 */
private data class CallFx(
    /** 递增序号：同一种动作连点也能各自完整播一遍（key 触发动画重放）。 */
    val id: Int,
    /** 飘过画面的表情；空 = 不飘表情。 */
    val emoji: String,
    /** 上浮消失的小字（动作句）；空 = 不上浮。 */
    val text: String,
    /** 画面中央的涟漪（戳一戳专属）。 */
    val ripple: Boolean,
    /** 道具动画（2026-12-21 通话三期）：非空时播该道具的 Lottie 特效层。 */
    val prop: WxCallProp? = null,
    /** 震屏（大锤 / AI 的戳一戳）：画面层左右晃（[CallStage] 消费）。 */
    val shake: Boolean = false,
    /** 震屏次数（戳一戳连 N 下晃 N 下，间隔播放）；大锤固定 1。 */
    val shakeCount: Int = 1,
    /** 爱心粒子（2026-12-22）：非空时按独立粒子系统渲染（随机贝塞尔轨迹/大小/旋转/透明度三段）。 */
    val heart: HeartParticle? = null,
)

/**
 * 爱心粒子参数（每颗独立随机）：从 [origin] 出发，经 [ctrl1]/[ctrl2] 沿三次贝塞尔曲线飘到 [end]；
 * [sizeDp] 基准大小、飘行过程中再放大 [grow]；[startRotation] 随机初始倾角、[durationMs] 寿命、
 * [color] 随机红/粉/珊瑚色。
 */
private data class HeartParticle(
    val origin: Offset,
    val ctrl1: Offset,
    val ctrl2: Offset,
    val end: Offset,
    val sizeDp: Float,
    val grow: Float,
    val startRotation: Float,
    val durationMs: Int,
    val color: Color,
)

/** 抖音式点赞爱心配色（红/粉/珊瑚，偶尔混一点紫）。 */
private val HEART_COLORS = listOf(
    Color(0xFFFF3B5C),
    Color(0xFFFF5C7C),
    Color(0xFFFF7BA6),
    Color(0xFFFF9DBB),
    Color(0xFFE53E5B),
    Color(0xFFC471FF),
)

/**
 * 生成一颗随机爱心粒子：起点 [origin]，终点向上飘 22%~55% 屏高、横向随机偏移 ±12%~38% 屏宽，
 * 控制点随机形成弧线与摇摆；基准大小 40~84dp 随机、寿命 1.6~2.6s 随机。
 */
private fun newHeartFx(id: Int, origin: Offset, screenW: Float, screenH: Float): CallFx {
    val rnd = Random.Default
    val sign = if (rnd.nextBoolean()) 1f else -1f
    val dx = (0.12f + rnd.nextFloat() * 0.26f) * screenW * sign
    val up = (0.22f + rnd.nextFloat() * 0.33f) * screenH
    val end = Offset(
        (origin.x + dx).coerceIn(screenW * 0.06f, screenW * 0.94f),
        (origin.y - up).coerceAtLeast(screenH * 0.04f),
    )
    val ctrl1 = Offset(
        origin.x + (rnd.nextFloat() - 0.5f) * 0.36f * screenW,
        origin.y - (0.05f + rnd.nextFloat() * 0.18f) * screenH,
    )
    val ctrl2 = Offset(
        end.x + (rnd.nextFloat() - 0.5f) * 0.30f * screenW,
        end.y + (0.02f + rnd.nextFloat() * 0.16f) * screenH,
    )
    return CallFx(
        id = id, emoji = "", text = "", ripple = false,
        heart = HeartParticle(
            origin = origin,
            ctrl1 = ctrl1,
            ctrl2 = ctrl2,
            end = end,
            sizeDp = 40f + rnd.nextFloat() * 44f,
            grow = 0.18f + rnd.nextFloat() * 0.30f,
            startRotation = (rnd.nextFloat() * 2f - 1f) * 26f,
            durationMs = 1600 + rnd.nextInt(1000),
            color = HEART_COLORS[rnd.nextInt(HEART_COLORS.size)],
        ),
    )
}

/** 戳一戳按住计数的脉冲间隔：140ms 加一下（抖音节奏）；松手按总次数发一次消息。 */
private const val CALL_ACTION_REPEAT_MILLIS = 140L

/**
 * 动作条（§8.5）：输入栏上方一行横向滚动的 chip。点 chip = 动作句落一条我的消息（进下一轮）
 * + 反馈动效；尾部一枚 + 打开动作管理。道具浮层里戳一戳/爱心支持按住连计数、松手按总次数发送。
 * [enabled] = false 时整块只读置灰（快照页用）。
 */
@Composable
private fun CallActionBar(
    actions: List<WxCallAction>,
    /** 道具浮层开着（2026-12-21 通话三期）：动作条最左的 🎁 点开，原地弹出五颗道具 chip。 */
    propMenuOpen: Boolean,
    onTogglePropMenu: () -> Unit,
    /** 爱心每喷出一颗（按住首颗 + 140ms 脉冲）：回调出生点（根坐标），调用方当场生成粒子。 */
    onHeartPulse: (Offset) -> Unit = {},
    onProp: (WxCallProp, Int) -> Unit,
    onAction: (WxCallAction) -> Unit,
    onManage: () -> Unit,
    enabled: Boolean = true,
) {
    val haptics = LocalHapticFeedback.current
    // 戳一戳按住计数：按下先记 1 下，按住期间每 140ms 加一下，松手把总次数一次性交给
    // onProp 发送（不逐次发消息）。每 +1 震一下（2026-12-22 用户要求）。
    var pokeHeld by remember { mutableStateOf(false) }
    var pokeCount by remember { mutableIntStateOf(1) }
    LaunchedEffect(pokeHeld) {
        if (!pokeHeld) return@LaunchedEffect
        while (true) {
            delay(CALL_ACTION_REPEAT_MILLIS)
            if (!pokeHeld) break
            pokeCount++
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    // 爱心按住连发（2026-12-22 抖音式）：按下即弹第一颗并振动；之后每 140ms +1、震一下、
    // 从按下位置再弹一颗；松手按总次数落一条消息。chip 上实时显示 `爱心 ×N`。
    var heartHeld by remember { mutableStateOf(false) }
    var heartCount by remember { mutableIntStateOf(1) }
    var heartOrigin by remember { mutableStateOf(Offset.Zero) }
    var heartChipOrigin by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(heartHeld) {
        if (!heartHeld) return@LaunchedEffect
        while (true) {
            delay(CALL_ACTION_REPEAT_MILLIS)
            if (!heartHeld) break
            heartCount++
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onHeartPulse(heartOrigin)
        }
    }
    // 道具入口的礼物盒每隔几秒摇一下（2026-12-21）：周期 3.6s，只在前 ~0.9s 内摆动几下，
    // 其余时间静止——不抢注意力，但第一眼能看出这是颗「活的」入口，不是普通动作 chip。
    val giftTilt by rememberInfiniteTransition(label = "prop-gift").animateFloat(
        initialValue = 0f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = 3600
                0f at 0 using LinearEasing
                0f at 2600 using LinearEasing
                -16f at 2760 using FastOutSlowInEasing
                12f at 2930 using FastOutSlowInEasing
                -8f at 3100 using FastOutSlowInEasing
                0f at 3270 using FastOutSlowInEasing
            },
        ),
        label = "prop-gift-tilt",
    )
    Column(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f)) {
        // 道具浮层：动作条正上方一行五颗，选完自动收起（发消息 + 播动画由调用方处理）。
        // 戳一戳 / 爱心按住不动持续计数（chip 上实时显示 ×N），松手才发送；其余道具单击即发。
        if (propMenuOpen) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WxCallProps.all.forEach { prop ->
                    val isPoke = prop.id == WX_CALL_PROP_POKE
                    val isHeart = prop.id == WX_CALL_PROP_HEART
                    val heldCount = when {
                        isPoke && pokeHeld -> pokeCount
                        isHeart && heartHeld -> heartCount
                        else -> 0
                    }
                    val label = UiStrings.get(prop.labelKey)
                    val shape = RoundedCornerShape(50)
                    Row(
                        Modifier
                            .then(
                                if (isHeart) {
                                    Modifier.onGloballyPositioned { heartChipOrigin = it.positionInRoot() }
                                } else {
                                    Modifier
                                },
                            )
                            .clip(shape)
                            .background(Wx.brand.copy(alpha = if (heldCount > 0) 0.50f else 0.30f))
                            .border(1.dp, Wx.brand.copy(alpha = if (heldCount > 0) 0.80f else 0.55f), shape)
                            .then(
                                when {
                                    !enabled -> Modifier
                                    isPoke -> Modifier.pointerInput(prop.id) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            down.consume()
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            pokeCount = 1
                                            pokeHeld = true
                                            try {
                                                while (true) {
                                                    val event = awaitPointerEvent()
                                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                    if (!change.pressed) break
                                                    // 按住期间吃掉事件，别让道具行横向滚动。
                                                    event.changes.forEach { it.consume() }
                                                }
                                            } finally {
                                                pokeHeld = false
                                            }
                                            val count = pokeCount.coerceAtLeast(1)
                                            pokeCount = 1
                                            onProp(prop, count)
                                        }
                                    }
                                    isHeart -> Modifier.pointerInput(prop.id) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            down.consume()
                                            val origin = heartChipOrigin + down.position
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            heartCount = 1
                                            heartOrigin = origin
                                            heartHeld = true
                                            onHeartPulse(origin)
                                            try {
                                                while (true) {
                                                    val event = awaitPointerEvent()
                                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                    if (!change.pressed) break
                                                    event.changes.forEach { it.consume() }
                                                }
                                            } finally {
                                                heartHeld = false
                                            }
                                            val count = heartCount.coerceAtLeast(1)
                                            heartCount = 1
                                            onProp(prop, count)
                                        }
                                    }
                                    else -> Modifier.clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onProp(prop, 1)
                                    }
                                },
                            )
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (heldCount > 0) "$label ×$heldCount" else label,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            // 各 chip 高度不一（文字 chip 比图标 + 号高），不设 Top 对齐 + 号会偏上。
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 最左固定的「道具」入口（2026-12-21 通话三期）：点开/收起道具浮层。
            // 常亮品牌色（2026-12-21 从黑底改）：与浮层里的道具 chip、话题卡同一套视觉语言，
            // 加礼物盒图标 + 周期性摇动，和普通黑底动作 chip 一眼区分。
            val propShape = RoundedCornerShape(50)
            Row(
                Modifier
                    .clip(propShape)
                    .background(Wx.brand.copy(alpha = if (propMenuOpen) 0.45f else 0.30f))
                    .border(1.dp, Wx.brand.copy(alpha = if (propMenuOpen) 0.7f else 0.55f), propShape)
                    .then(
                        if (enabled) {
                            Modifier.clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onTogglePropMenu()
                            }
                        } else Modifier,
                    )
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WxIcon(
                    WxIcGift,
                    contentDescription = UiStrings.get(S.wx_call_prop_title),
                    tint = Color.White,
                    modifier = Modifier.size(14.dp).graphicsLayer { rotationZ = giftTilt },
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    UiStrings.get(S.wx_call_prop_title),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            actions.forEach { action ->
            val shape = RoundedCornerShape(50)
            val chipBase = Modifier
                .clip(shape)
                .background(Color.Black.copy(alpha = 0.38f))
                .border(1.dp, Color.White.copy(alpha = 0.22f), shape)
            Box(
                chipBase
                    .then(
                        if (enabled) {
                            Modifier.clickable {
                                // 轻触反馈一声（§8.5），不做音效。互动型道具（戳一戳 / 爱心）已移入
                                // 道具浮层，动作条只剩纯提示词类，全部单击即可。
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onAction(action)
                            }
                        } else Modifier,
                    )
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    action.label,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        // 尾部的 +：动作条拉到最后就能加动作（同 ⋯ 菜单的「通话动作…」）。
        val plusShape = RoundedCornerShape(50)
        Box(
            Modifier
                .clip(plusShape)
                .background(Color.Black.copy(alpha = 0.38f))
                .border(1.dp, Color.White.copy(alpha = 0.30f), plusShape)
                .then(if (enabled) Modifier.clickable(onClick = onManage) else Modifier)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            WxIcon(
                WxIcAdd,
                contentDescription = stringResource(R.string.wx_call_act_add),
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
        }
    }
}

/** 话题卡行（§8.6）已在 [ChatTopicCardsRow] 共享（聊天窗口与通话页同一视觉）。 */

/**
 * 动作反馈动效（§8.5）：涟漪 0→56dp 450ms 淡出 + 小字上浮消失；表情从画面底部飘过；
 * 其余动作只有小字上浮。动画走完回调 [onDone] 清掉，同一个动作再点能重放。
 */
@Composable
private fun CallFxLayer(fx: CallFx, onDone: () -> Unit, darkUi: Boolean = false) {
    // 爱心粒子（2026-12-22）：每颗独立随机轨迹/大小/旋转/透明度三段，抖音式飘心。
    if (fx.heart != null) {
        CallHeartParticle(fx.id, fx.heart, onDone)
        return
    }
    // 道具动画（大锤 / 水枪 / 口红印）走独立特效层：Lottie + 各自的配套效果。
    if (fx.prop != null) {
        CallPropFxLayer(fx = fx, onDone = onDone)
        return
    }
    val progress = remember(fx.id) { Animatable(0f) }
    LaunchedEffect(fx.id) {
        // 涟漪按它的 450ms 走；表情飘过慢些看得清。
        progress.animateTo(1f, tween(if (fx.emoji.isNotEmpty()) 1300 else 900, easing = CubicBezierEasing(0.25f, 1f, 0.5f, 1f)))
        onDone()
    }
    val p = progress.value
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heightPx = constraints.maxHeight.toFloat()
        if (fx.ripple) {
            // 戳一戳：画面中央一圈涟漪扩散淡出，纯展示层（不吃触摸——手势零改动）。
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size((56.dp.value * p).dp.coerceAtLeast(1.dp))
                    .graphicsLayer { alpha = (1f - p).coerceIn(0f, 1f) }
                    .border(2.dp, Color.White.copy(alpha = 0.55f * (1f - p)), CircleShape),
            )
        }
        if (fx.emoji.isNotEmpty()) {
            // 大表情从画面底部飘过：整屏高度上浮 + 后半程淡出。
            Text(
                fx.emoji,
                fontSize = 52.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset { IntOffset(0, -(heightPx * p).roundToInt()) }
                    .graphicsLayer { alpha = (1f - p).coerceIn(0f, 1f) * 0.95f },
            )
        } else if (fx.text.isNotEmpty()) {
            // 小字上浮消失：涟漪中央 / 画面中下方。
            Text(
                fx.text,
                color = Color.White,
                fontSize = 14.sp,
                style = if (darkUi) {
                    TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.7f), Offset(0f, 1f), 4f))
                } else {
                    TextStyle.Default
                },
                modifier = Modifier
                    .align(if (fx.ripple) Alignment.Center else Alignment.Center)
                    .offset { IntOffset(0, if (fx.ripple) (72.dp.value * p).roundToInt() else -(40.dp.value * p).roundToInt()) }
                    .graphicsLayer { alpha = (1f - p).coerceIn(0f, 1f) }
                    .then(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ),
            )
        }
    }
}

/** 一颗爱心粒子（2026-12-22）：随机贝塞尔曲线向上飘、沿切线旋转、pop 放大后继续变大、三段透明度。 */
@Composable
private fun CallHeartParticle(fxId: Int, heart: HeartParticle, onDone: () -> Unit) {
    val progress = remember(fxId) { Animatable(0f) }
    LaunchedEffect(fxId) {
        progress.animateTo(1f, tween(heart.durationMs, easing = LinearEasing))
        onDone()
    }
    val p = progress.value
    // 位置用 ease-out 参数：出生喷得快、后段慢慢飘（避免整屏匀速飞太快）。
    val inv = 1f - p
    val tEase = 1f - inv * inv * inv
    val pos = cubicBezierPoint(heart.origin, heart.ctrl1, heart.ctrl2, heart.end, tEase)
    val tangent = cubicBezierTangent(heart.origin, heart.ctrl1, heart.ctrl2, heart.end, tEase)
    val tangentAngle = if (tangent.x * tangent.x + tangent.y * tangent.y > 1f) {
        (atan2(tangent.y, tangent.x) * 180f / Math.PI.toFloat()) + 90f
    } else 0f
    val rot = (tangentAngle + heart.startRotation * (1f - p * 0.7f)).coerceIn(-60f, 60f)
    // 大小：出生 0.25→1.12 过冲→1.0 回弹，随后随飘行继续放大。
    val scale = when {
        p < 0.12f -> 0.25f + 0.87f * (p / 0.12f)
        p < 0.20f -> 1.12f - 0.12f * ((p - 0.12f) / 0.08f)
        else -> 1f + heart.grow * ((p - 0.20f) / 0.80f)
    }
    // 透明度三段：前 8% 淡入 → 保持 → 末 35% 淡出。
    val alpha = when {
        p < 0.08f -> p / 0.08f
        p < 0.65f -> 1f
        else -> 1f - (p - 0.65f) / 0.35f
    }.coerceIn(0f, 1f)
    val sizePx = with(LocalDensity.current) { heart.sizeDp.dp.toPx() }
    Box(
        Modifier
            .offset { IntOffset((pos.x - sizePx / 2f).roundToInt(), (pos.y - sizePx / 2f).roundToInt()) }
            .size(heart.sizeDp.dp)
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
                rotationZ = rot
            },
    ) {
        Canvas(Modifier.fillMaxSize()) { drawHeartPath(heart.color) }
    }
}

private fun cubicBezierPoint(p0: Offset, p1: Offset, p2: Offset, p3: Offset, t: Float): Offset {
    val u = 1f - t
    val a = u * u * u
    val b = 3f * u * u * t
    val c = 3f * u * t * t
    val d = t * t * t
    return Offset(
        a * p0.x + b * p1.x + c * p2.x + d * p3.x,
        a * p0.y + b * p1.y + c * p2.y + d * p3.y,
    )
}

private fun cubicBezierTangent(p0: Offset, p1: Offset, p2: Offset, p3: Offset, t: Float): Offset {
    val u = 1f - t
    val a = 3f * u * u
    val b = 6f * u * t
    val c = 3f * t * t
    return Offset(
        a * (p1.x - p0.x) + b * (p2.x - p1.x) + c * (p3.x - p2.x),
        a * (p1.y - p0.y) + b * (p2.y - p1.y) + c * (p3.y - p2.y),
    )
}

/** 在 [DrawScope] 里画标准爱心（Material heart 路径按画布缩放）。 */
private fun DrawScope.drawHeartPath(color: Color) {
    val w = size.width
    val h = size.height
    fun x(v: Float) = v / 24f * w
    fun y(v: Float) = v / 24f * h
    val path = Path().apply {
        moveTo(x(12f), y(21.35f))
        lineTo(x(10.55f), y(20.03f))
        cubicTo(x(5.4f), y(15.36f), x(2f), y(12.28f), x(2f), y(8.5f))
        cubicTo(x(2f), y(5.42f), x(4.42f), y(3f), x(7.5f), y(3f))
        cubicTo(x(9.24f), y(3f), x(10.91f), y(3.81f), x(12f), y(5.09f))
        cubicTo(x(13.09f), y(3.81f), x(14.76f), y(3f), x(16.5f), y(3f))
        cubicTo(x(19.58f), y(3f), x(22f), y(5.42f), x(22f), y(8.5f))
        cubicTo(x(22f), y(12.28f), x(18.6f), y(15.36f), x(13.45f), y(20.04f))
        close()
    }
    drawPath(path, color)
}

/** 通话动作胶囊（§8.5 + 2026-12-21 通话三期）：图标 + 「戳一戳 ×3」/ 动作句 / 道具名，小胶囊；道具长按删除、动作长按弹编辑/删除。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CallActCapsule(
    msg: WxMessage,
    actions: List<WxCallAction>,
    /** 点击重播该道具的动画（2026-12-21 修正轮；只有道具胶囊可重播）。 */
    onReplay: () -> Unit = {},
    /** AI 误输出纯动作行的改字入口（长按菜单）。 */
    onEdit: () -> Unit = {},
    onDelete: () -> Unit = {},
) {
    // 道具胶囊（act = prop:名[:次数]）：品牌色更浓，显示道具名（带 ×N）——双方都播了
    // 同一段动画，点一下还能重播。
    val (prop, count) = WxCallProps.parseAct(msg.act)
    val action = actions.firstOrNull { it.id == msg.act }
    val shape = RoundedCornerShape(50)
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier
            .clip(shape)
            .background(if (prop != null) Wx.brand.copy(alpha = 0.72f) else Wx.brand.copy(alpha = 0.55f))
            .border(1.dp, Color.White.copy(alpha = 0.28f), shape)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { if (prop != null) onReplay() },
                onLongClick = { if (prop != null) onDelete() else menuOpen = true },
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (prop == null) {
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.wx_msg_edit)) },
                    onClick = {
                        menuOpen = false
                        onEdit()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.wx_msg_delete)) },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
        if (prop != null) {
            WxIcon(
                WxIcSparkle,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.size(13.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                if (count > 1) {
                    stringResource(R.string.wx_call_act_chip_count, UiStrings.get(prop.labelKey), count)
                } else {
                    UiStrings.get(prop.labelKey)
                },
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            return@Row
        }
        val emoji = action?.emoji.orEmpty()
        // ❤️ 的 label 本身就是表情：带 ×N 时 count 文案已含它，不重复画前缀。
        if (emoji.isNotEmpty() && emoji != action?.label) {
            Text(emoji, fontSize = 14.sp)
            Spacer(Modifier.width(5.dp))
        } else if (emoji.isEmpty()) {
            WxIcon(
                WxIcInner,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(13.dp),
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(
            if (count > 1) stringResource(R.string.wx_call_act_chip_count, action?.label ?: msg.text, count)
            else (action?.label ?: msg.text),
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * 通话动作管理弹窗（§8.5，⋯ 菜单 → 通话动作…）：增删改排序自定义动作，「恢复默认」写回
 * null（[WechatSettings.callActions]），完成把整张清单写回设置。内置动作进来时也展开成
 * 可编辑的行（label / text 现值），改哪条存哪条。
 */
@Composable
private fun CallActionEditor(
    settings: WechatSettings,
    onSave: (WechatSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    // 展示口径剥掉括号（2026-12-21）：用户只改纯文字，括号保存时由 ensureBrackets 补。
    var rows by remember {
        mutableStateOf(WechatCallActions.effective(settings.callActions).map { a ->
            a.copy(text = WechatCallActions.stripBrackets(a.text))
        })
    }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Wx.bg0)
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                .padding(16.dp),
        ) {
            Text(
                stringResource(R.string.wx_call_act_editor_title),
                color = Wx.fg0,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.wx_call_act_editor_hint),
                color = Wx.fg2,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(10.dp))
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rows.forEachIndexed { index, action ->
                    CallActionEditorRow(
                        action = action,
                        onChange = { rows = rows.toMutableList().apply { set(index, it) } },
                        onMoveUp = {
                            if (index > 0) rows = rows.toMutableList().apply {
                                add(index - 1, removeAt(index))
                            }
                        },
                        onMoveDown = {
                            if (index < rows.lastIndex) rows = rows.toMutableList().apply {
                                add(index + 1, removeAt(index))
                            }
                        },
                        onDelete = { rows = rows.filterIndexed { i, _ -> i != index } },
                        canMoveUp = index > 0,
                        canMoveDown = index < rows.lastIndex,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Wx.bg2)
                        .clickable { rows += WxCallAction(id = "act-${System.currentTimeMillis()}", label = "", text = "") }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(stringResource(R.string.wx_call_act_add), color = Wx.fg0, fontSize = 14.sp)
                }
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Wx.bg2)
                        .clickable {
                            rows = WechatCallActions.builtin().map { a ->
                                a.copy(text = WechatCallActions.stripBrackets(a.text))
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(stringResource(R.string.wx_call_act_restore), color = Wx.fg0, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Wx.bg2)
                        .clickable(onClick = onDismiss)
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.wx_cancel), color = Wx.fg2, fontSize = 15.sp)
                }
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Wx.brand)
                        .clickable {
                            onSave(
                                settings.copy(
                                    callActions = rows
                                        .filter { it.label.isNotBlank() && it.text.isNotBlank() }
                                        .map {
                                            it.copy(
                                                label = it.label.trim(),
                                                text = WechatCallActions.ensureBrackets(it.text),
                                            )
                                        }
                                        .ifEmpty { null },
                                ),
                            )
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.wx_save), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** 动作管理的一行：名称 / 句子两栏输入 + 表情（可选）+ 上移 / 下移 / 删除。 */
@Composable
private fun CallActionEditorRow(
    action: WxCallAction,
    onChange: (WxCallAction) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Wx.bg1)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WxCallEditorField(
                value = action.label,
                hint = stringResource(R.string.wx_call_act_field_label),
                onValueChange = { onChange(action.copy(label = it)) },
                modifier = Modifier.weight(1f),
            )
            WxCallEditorField(
                value = action.emoji,
                hint = stringResource(R.string.wx_call_act_field_emoji),
                onValueChange = { onChange(action.copy(emoji = it)) },
                modifier = Modifier.width(56.dp),
            )
            WxEditorIconButton(WxIcBack, enabled = canMoveUp, contentDescription = R.string.wx_call_act_move_up, onClick = onMoveUp)
            WxEditorIconButton(
                WxIcBack,
                enabled = canMoveDown,
                contentDescription = R.string.wx_call_act_move_down,
                onClick = onMoveDown,
                flip = true,
            )
            WxEditorIconButton(WxIcDelete, enabled = true, contentDescription = R.string.wx_call_act_delete, onClick = onDelete)
        }
        WxCallEditorField(
            value = action.text,
            hint = stringResource(R.string.wx_call_act_field_text),
            onValueChange = { onChange(action.copy(text = it)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun WxCallEditorField(value: String, hint: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Wx.bg2)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        val style = TextStyle(fontSize = 14.sp, color = Wx.fg0)
        BasicTextField(value = value, onValueChange = onValueChange, textStyle = style, modifier = Modifier.fillMaxWidth())
        if (value.isEmpty()) Text(hint, style = style.copy(color = Wx.fg2), maxLines = 1)
    }
}

@Composable
private fun WxEditorIconButton(icon: WxIconData, enabled: Boolean, contentDescription: Int, onClick: () -> Unit, flip: Boolean = false) {
    Box(
        Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(if (enabled) Wx.bg2 else Wx.bg1)
            .alpha(if (enabled) 1f else 0.4f)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        WxIcon(
            icon,
            contentDescription = stringResource(contentDescription),
            tint = Wx.fg1,
            modifier = Modifier.size(16.dp).graphicsLayer { scaleX = if (flip) -1f else 1f },
        )
    }
}

// ----------------------------------------------------------------------
// 拨打页 / 来电页
// ----------------------------------------------------------------------

@Composable
private fun DialingPage(
    data: WechatData,
    contactId: String,
    onCancel: () -> Unit,
    /** 大头像点击进联系人资料页；null = 不可点。 */
    onAvatarClick: (() -> Unit)? = null,
) {
    BackHandler { onCancel() }
    val name = data.peerDisplayName(contactId).ifBlank { "?" }
    val pulse by rememberInfiniteTransition(label = "dialing").animateFloat(
        initialValue = 1f,
        targetValue = 1.32f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "dialing-pulse",
    )
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Wx.coverTop, Wx.coverBottom)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Column(
            Modifier.fillMaxSize().navigationBarsPadding().statusBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            Box(contentAlignment = Alignment.Center) {
                // 呼叫动画：头像外一圈缓慢呼吸的白色光晕。
                Box(
                    Modifier
                        .size(132.dp)
                        .graphicsLayer {
                            scaleX = pulse
                            scaleY = pulse
                            alpha = 0.22f
                        }
                        .background(Color.White, CircleShape),
                )
                Box(
                    Modifier.then(
                        if (onAvatarClick != null) Modifier.clickable(onClick = onAvatarClick) else Modifier,
                    ),
                ) {
                    WxContactAvatar(data = data, contactId = contactId, size = 100.dp)
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.wx_call_dialing),
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 14.sp,
            )
            Spacer(Modifier.weight(1.3f))
            Box(
                Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Wx.red)
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                WxIcon(
                    WxIcCallEnd,
                    contentDescription = stringResource(R.string.wx_call_hangup),
                    tint = Color.White,
                    modifier = Modifier.size(30.dp),
                )
            }
            Spacer(Modifier.height(44.dp))
        }
    }
}

@Composable
private fun IncomingPage(data: WechatData, contactId: String, onAccept: () -> Unit, onDecline: () -> Unit) {
    val name = data.peerDisplayName(contactId).ifBlank { "?" }
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Wx.coverTop, Wx.coverBottom)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Column(
            Modifier.fillMaxSize().navigationBarsPadding().statusBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            WxContactAvatar(data = data, contactId = contactId, size = 110.dp)
            Spacer(Modifier.height(20.dp))
            Text(name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.wx_call_incoming),
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 15.sp,
            )
            Spacer(Modifier.weight(1.2f))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 56.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                CallRoundButton(
                    color = Wx.red,
                    icon = WxIcCallEnd,
                    label = stringResource(R.string.wx_call_decline),
                    onClick = onDecline,
                )
                CallRoundButton(
                    color = Wx.brand,
                    icon = WxIcCall,
                    label = stringResource(R.string.wx_call_accept),
                    onClick = onAccept,
                )
            }
            Spacer(Modifier.height(48.dp))
        }
    }
}

@Composable
private fun CallRoundButton(color: Color, icon: WxIconData, label: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(68.dp).clip(CircleShape).background(color).clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            WxIcon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(label, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
    }
}

// ----------------------------------------------------------------------
// 最小化悬浮小窗（微信根层挂载，只在微信内可见）
// ----------------------------------------------------------------------

/**
 * 最小化后的通话小窗：最新帧缩略图 + 计时，点卡片恢复全屏，右下小红钮挂断；
 * 按住可拖动，位置限制在屏幕可见范围内（不拖出屏幕、不压状态栏）。
 * 通话状态本身在 ViewModel 里，离开微信只是不渲染这个窗，切回来还在。
 */
@Composable
internal fun WechatMinimizedCall(
    call: WechatViewModel.VideoCallSession,
    data: WechatData,
    dataRoot: File,
    /** 小窗缩略图与通话页同款昼夜滤镜（§8.4）：通话页传它当场的时段，最小化画面不突变。 */
    dayPart: CallDayPart = CallDayPart.DAY,
    onExpand: () -> Unit,
    onHangUp: () -> Unit,
    /** 小窗已闪动提示过新回复：清掉会话上的未读标记。 */
    onReplySeen: () -> Unit = {},
) {
    var nowElapsed by remember(call.callId) { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(call.callId) {
        while (true) {
            nowElapsed = android.os.SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    val elapsed = (nowElapsed - call.startedElapsed).coerceAtLeast(0L)
    val thumb = callFramePaths(data, data.chat(call.chatId), call.callId).lastOrNull()
    // 没有帧（文字版通话 / 帧没出来）：用联系人自传的通话背景图，再没有就大头像。
    val callBackground = data.contact(call.contactId)?.callBackgroundPath?.takeIf { it.isNotBlank() }
    val brand = Wx.brand
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxW = constraints.maxWidth.toFloat()
        val maxH = constraints.maxHeight.toFloat()
        var drag by remember(call.callId) { mutableStateOf(Offset.Zero) }
        // 按住（按下到松手）：亮光圈，让用户知道小窗已经可以拖了。
        var pressed by remember(call.callId) { mutableStateOf(false) }
        // 屏幕尺寸变了（旋转 / 分屏）：位置重置回右上角。
        LaunchedEffect(maxW, maxH) { drag = Offset.Zero }
        val glow by animateFloatAsState(
            targetValue = if (pressed) 1f else 0f,
            animationSpec = tween(durationMillis = 150),
            label = "wx-call-mini-glow",
        )
        // 按住时光圈呼吸（0.55~1 来回），松手停回 1。
        val pulse = remember { Animatable(1f) }
        LaunchedEffect(pressed) {
            if (pressed) {
                while (true) {
                    pulse.animateTo(0.55f, tween(durationMillis = 480, easing = FastOutSlowInEasing))
                    pulse.animateTo(1f, tween(durationMillis = 480, easing = FastOutSlowInEasing))
                }
            } else {
                pulse.snapTo(1f)
            }
        }
        // 小窗最小化期间来了新的 AI 回复：绿色光圈快闪 + 轻缩放三下提示（纯展示层）。
        // 本地回复条数变化覆盖「小窗在场时来到的回复（含异步落地的画面帧）」；
        // 会话上的 unreadReply 覆盖「最小化后离开微信、回来才挂载小窗」的场景。
        val replyCount = callReplyCount(data.chat(call.chatId), call.callId)
        var lastReplyCount by remember(call.callId) { mutableIntStateOf(replyCount) }
        var unreadSeen by remember(call.callId) { mutableStateOf(false) }
        val notify = remember(call.callId) { Animatable(0f) }
        LaunchedEffect(replyCount, call.unreadReply) {
            val roomUnread = call.unreadReply && !unreadSeen
            val arrived = replyCount > lastReplyCount || roomUnread
            lastReplyCount = replyCount
            if (call.unreadReply) {
                unreadSeen = true
            } else {
                unreadSeen = false
            }
            if (arrived) {
                notify.snapTo(0f)
                repeat(3) {
                    notify.animateTo(1f, tween(durationMillis = 160))
                    notify.animateTo(0f, tween(durationMillis = 220))
                }
                if (call.unreadReply) onReplySeen()
            }
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(drag.x.roundToInt(), drag.y.roundToInt()) }
                // 单手势同时管「点一下恢复全屏」和「按住拖动」：旧的 clickable + detectDragGestures
                // 并存会把首次拖动吞掉（要按住慢拖 / 第二次才动），这里合成一个 awaitEachGesture。
                .pointerInput(call.callId, maxW, maxH) {
                    val pointerScope = this
                    awaitEachGesture {
                        // 默认 requireUnconsumed：按下落在内部控件（挂断红钮）上由子控件消费，不参与拖动。
                        val down = awaitFirstDown()
                        pressed = true
                        try {
                            var overSlop = Offset.Zero
                            val dragChange = awaitTouchSlopOrCancellation(down.id) { change, over ->
                                change.consume()
                                overSlop = over
                            }
                            if (dragChange != null) {
                                drag = clampedMiniDrag(drag + overSlop, pointerScope.size, maxW, maxH)
                                drag(dragChange.id) { change ->
                                    drag = clampedMiniDrag(
                                        drag + change.positionChange(),
                                        pointerScope.size, maxW, maxH,
                                    )
                                    change.consume()
                                }
                            } else {
                                // 没过拖动阈值就抬手 = 点一下恢复全屏（被取消 / 被消费的不算点击）。
                                val up = currentEvent.changes.firstOrNull { it.id == down.id }
                                if (up != null && up.changedToUpIgnoreConsumed() && !up.isConsumed) {
                                    onExpand()
                                }
                            }
                        } finally {
                            pressed = false
                        }
                    }
                }
                .statusBarsPadding()
                .padding(12.dp),
        ) {
            // 按住光圈：环卡片一圈略外扩的微信绿描边（三层描边模拟柔光），垫在卡片下面。
            // 新回复闪烁复用同一圈：按住时呼吸，回复到达时快闪三下（不按住也亮）。
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        val press = glow * pulse.value
                        val flash = notify.value
                        val s = 1f + 0.05f * press + 0.07f * flash
                        scaleX = s
                        scaleY = s
                        alpha = maxOf(press, flash)
                    }
                    .drawBehind {
                        val corner = CornerRadius(12.dp.toPx(), 12.dp.toPx())
                        drawRoundRect(
                            color = brand.copy(alpha = 0.16f),
                            topLeft = Offset.Zero,
                            size = size,
                            cornerRadius = corner,
                            style = Stroke(width = 7.dp.toPx()),
                        )
                        drawRoundRect(
                            color = brand.copy(alpha = 0.42f),
                            topLeft = Offset.Zero,
                            size = size,
                            cornerRadius = corner,
                            style = Stroke(width = 3.dp.toPx()),
                        )
                        drawRoundRect(
                            color = brand,
                            topLeft = Offset.Zero,
                            size = size,
                            cornerRadius = corner,
                            style = Stroke(width = 1.5.dp.toPx()),
                        )
                    },
            )
            Column(
                Modifier
                    .width(104.dp)
                    .graphicsLayer {
                        val s = 1f + 0.03f * glow + 0.04f * notify.value
                        scaleX = s
                        scaleY = s
                    }
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .border(1.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(12.dp)),
            ) {
                Box(Modifier.fillMaxWidth().height(124.dp), contentAlignment = Alignment.Center) {
                    if (thumb != null) {
                        SubcomposeAsyncImage(
                            model = File(dataRoot, thumb),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            colorFilter = callDayColorFilter(dayPart),
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (callBackground != null) {
                        SubcomposeAsyncImage(
                            model = File(dataRoot, callBackground),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(Modifier.alpha(0.8f)) {
                            WxContactAvatar(data = data, contactId = call.contactId, size = 56.dp)
                        }
                    }
                    // 小窗同款暗角（§8.4）：夜晚缩略图不是一张凭空变亮的图。
                    CallVignette(dayPart)
                    Text(
                        WechatPromptKit.callClock(elapsed),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.wx_call_mini_hint),
                        color = Color.White.copy(alpha = 0.82f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Wx.red)
                            .clickable(onClick = onHangUp),
                        contentAlignment = Alignment.Center,
                    ) {
                        WxIcon(
                            WxIcCallEnd,
                            contentDescription = stringResource(R.string.wx_call_hangup),
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 小窗拖动偏移限位：卡片（含自身外边距）整个留在可视区内；基准位置在右上角，
 * 所以 x ≤ 0 表示往左拖、y ≥ 0 表示往下拖（不往状态栏外拖）。
 */
private fun clampedMiniDrag(offset: Offset, nodeSize: IntSize, maxW: Float, maxH: Float): Offset {
    if (nodeSize.width <= 0 || nodeSize.height <= 0) return Offset.Zero
    val minX = -(maxW - nodeSize.width).coerceAtLeast(0f)
    val maxY = (maxH - nodeSize.height).coerceAtLeast(0f)
    return Offset(
        offset.x.coerceIn(minX, 0f),
        offset.y.coerceIn(0f, maxY),
    )
}

// ----------------------------------------------------------------------
// app 级来电覆盖层（根导航层挂载）
// ----------------------------------------------------------------------

/**
 * app 级全屏来电覆盖层（§1.4/§3.4）：挂在根导航层，无论用户当前在正文页、角色页还是
 * 任何界面，有待处理来电就盖上来电页（挂在根级才能盖住正文页）。正在通话/拨打中不弹，
 * 通话结束后 pending 还在就自动补弹（§5）；不自动过期。接听 → 打开微信并进该私聊的
 * 通话页；拒接 → 私聊落「未接来电」。
 */
@Composable
internal fun WechatIncomingCallHost(
    viewModel: WechatViewModel,
    answer: (Boolean) -> Unit,
) {
    val data by viewModel.data.collectAsState()
    val dialing by viewModel.dialingChatId.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val pending = data.pendingVideoCall ?: return
    // 正在拨打时先不盖；通话中照常弹——接听会先结束当前通话（§1.5 修订）。
    if (dialing != null) return
    val graph = LocalTellevGraph.current
    val accent = app.tellev.ui.theme.LocalThemeAccent.current
    val appDark = androidx.compose.material3.MaterialTheme.colorScheme.background.luminance() < 0.5f
    val palette = resolveWxPalette(settings.wxTheme, appDark, accent)
    val dataRoot = remember { graph.dataStore.layout.root.toFile() }
    androidx.compose.runtime.CompositionLocalProvider(LocalWxPalette provides palette) {
        WechatVideoCallPage(
            state = VideoCallPageState.Incoming(pending.contactId),
            data = data,
            chat = null,
            dataRoot = dataRoot,
            onAccept = { answer(true) },
            onDecline = { answer(false) },
        )
    }
}

// ----------------------------------------------------------------------
// 通话三期（2026-12-21）：右侧工具栏 / 道具特效 / 放大镜透视
// ----------------------------------------------------------------------

/**
 * 台词里的中括号动作段（`[动作/神态]`，2026-12-22）：比台词小一号、暖米白、不缩小到朗读
 * 指令那种小灰字——动作描写是要读的画面内容，和纯功能性的语气指令区分开。
 */
private val CALL_SPEECH_ACTION = Regex("""\[[^\[\]]*]""")

/** 台词里的语气朗读指令段（英文半角括号 `(情绪/语速/音量)`）：小一号半透明灰字弱化。 */
private val CALL_SPEECH_BRACKET = Regex("""[（(][^（）()]*[）)]""")

/** 通话台词里的动作描述色调：暖米白，和正文冷白拉开，配正文同款阴影在亮暗背景上都能读。 */
private val CALL_ACTION_TINT = Color(0xFFFFE9C8)

private fun buildCallSpeech(text: String): AnnotatedString = buildAnnotatedString {
    // 动作中括号与语气括号按出现位置合并排序：动作用 15sp 暖米白（括号符本身压暗），
    // 语气指令维持原来 13sp、白 0.55 的弱化样式。
    val matches = (CALL_SPEECH_ACTION.findAll(text) + CALL_SPEECH_BRACKET.findAll(text))
        .sortedBy { it.range.first }
    var cursor = 0
    for (m in matches) {
        if (m.range.first < cursor) continue
        append(text.substring(cursor, m.range.first))
        val value = m.value
        if (value.startsWith("[") && value.endsWith("]") && value.length >= 2) {
            withStyle(SpanStyle(fontSize = 15.sp, color = Color.White.copy(alpha = 0.55f))) { append("[") }
            withStyle(SpanStyle(fontSize = 15.sp, color = CALL_ACTION_TINT.copy(alpha = 0.95f))) {
                append(value.substring(1, value.length - 1))
            }
            withStyle(SpanStyle(fontSize = 15.sp, color = Color.White.copy(alpha = 0.55f))) { append("]") }
        } else {
            withStyle(SpanStyle(fontSize = 13.sp, color = Color.White.copy(alpha = 0.55f))) {
                append(value)
            }
        }
        cursor = m.range.last + 1
    }
    append(text.substring(cursor))
}

/** 半透明毛玻璃圆钮（右侧工具栏 / 快照放大镜共用）：[active] = 状态亮起（用 [accent] 色）。 */
@Composable
private fun CallToolButton(
    icon: WxIconData,
    contentDescription: Int,
    active: Boolean,
    /** 高亮态：实色 [accent] 底 + 亮白描边 + 发光阴影（透视就绪的放大镜、红色退出钮用）。 */
    highlight: Boolean = false,
    /** 高亮 / 亮起态的强调色：默认品牌绿；退出钮传红。 */
    accent: Color = Wx.brand,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Box(
        Modifier
            .size(38.dp)
            .then(
                if (highlight) {
                    Modifier.shadow(10.dp, CircleShape, ambientColor = accent, spotColor = accent)
                } else {
                    Modifier
                },
            )
            .clip(CircleShape)
            .background(
                when {
                    highlight -> accent
                    active -> accent.copy(alpha = 0.55f)
                    else -> Color.Black.copy(alpha = 0.30f)
                },
            )
            .border(
                if (highlight) 1.5.dp else 1.dp,
                if (highlight) Color.White.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.30f),
                CircleShape,
            )
            .clickable {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        WxIcon(
            icon,
            contentDescription = stringResource(contentDescription),
            tint = Color.White,
            modifier = Modifier.size(if (highlight) 21.dp else 19.dp),
        )
    }
}

/**
 * 右侧工具栏的放大镜透视钮（2026-12-21）：当前帧有透视图时实色高亮（常亮，不一直闪）；
 * 只在 [flashing]（新透视图落地、用户还没点开看过）时放大缩小四次弹一下 + 外围光环循环
 * 扩散；点开过一次后 [flashing] 变 false，本次不再闪。没有透视时暗态，点了轻提示。
 */
@Composable
private fun CallLensToolButton(
    ready: Boolean,
    flashing: Boolean,
    toastEmpty: String,
    onOpen: () -> Unit,
) {
    val context = LocalContext.current
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(flashing) {
        if (flashing) {
            repeat(4) {
                pulse.animateTo(1.45f, tween(170))
                pulse.animateTo(0.92f, tween(150))
                pulse.animateTo(1.06f, tween(120))
            }
            pulse.animateTo(1f, tween(100))
        } else {
            pulse.snapTo(1f)
        }
    }
    Box(contentAlignment = Alignment.Center) {
        if (ready) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Wx.brand.copy(alpha = 0.28f)),
            )
        }
        // 闪动提醒只在未点开过时存在：光环动画也只在此分支组合，点开后彻底停下。
        if (flashing) {
            val ringT = rememberInfiniteTransition(label = "call-lens-ring").animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart),
                label = "call-lens-ring-t",
            ).value
            Box(
                Modifier
                    .size(44.dp)
                    .graphicsLayer {
                        val s = 1f + 0.5f * ringT
                        scaleX = s
                        scaleY = s
                        alpha = 0.65f * (1f - ringT)
                    }
                    .clip(CircleShape)
                    .background(Wx.brand),
            )
        }
        Box(
            Modifier.graphicsLayer {
                scaleX = pulse.value
                scaleY = pulse.value
            },
        ) {
            CallToolButton(
                icon = WxIcSearch,
                contentDescription = R.string.wx_call_tool_lens,
                active = ready,
                highlight = ready,
                onClick = {
                    if (ready) onOpen() else {
                        android.widget.Toast.makeText(context, toastEmpty, android.widget.Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }
}

/** 右侧工具栏收起/展开钮：与工具同规格（38dp 圆钮 + 19dp 图标），展开态朝下（收起）、收起态朝上（展开）。 */
@Composable
private fun CallToolsToggleButton(
    expanded: Boolean,
    highlight: Boolean,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Box(
        Modifier
            .size(38.dp)
            .then(
                if (highlight) {
                    Modifier.shadow(10.dp, CircleShape, ambientColor = Wx.brand, spotColor = Wx.brand)
                } else {
                    Modifier
                },
            )
            .clip(CircleShape)
            .background(if (highlight) Wx.brand else Color.Black.copy(alpha = 0.30f))
            .border(
                if (highlight) 1.5.dp else 1.dp,
                if (highlight) Color.White.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.30f),
                CircleShape,
            )
            .clickable {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        WxIcon(
            if (expanded) WxIcChevronDown else WxIcChevronUp,
            contentDescription = stringResource(
                if (expanded) R.string.wx_call_tools_collapse else R.string.wx_call_tools_expand,
            ),
            tint = Color.White,
            modifier = Modifier.size(19.dp),
        )
    }
}

/**
 * 透视态的「按住」钮（2026-12-22）：按住期间整屏显示透视图（隐藏可拖圆镜片），松手回原图与圆镜片。
 * 按下/松手各有一次震动与视觉反馈（按钮放大高亮 + 品牌色微光）。
 */
@Composable
private fun CallHoldToolButton(
    pressed: Boolean,
    onHoldChange: (Boolean) -> Unit,
) {
    val view = LocalView.current
    val scale by animateFloatAsState(
        targetValue = if (pressed) 1.10f else 1f,
        animationSpec = tween(110),
        label = "call-hold-scale",
    )
    val glow by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(110),
        label = "call-hold-glow",
    )
    Box(
        // 热区 48dp（视觉仍 38dp 圆钮）：按在边缘附近也算点到，不再必须正中（2026-12-22 用户要求）。
        Modifier
            .size(48.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    onHoldChange(true)
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        onHoldChange(false)
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .then(
                    if (pressed) {
                        Modifier.shadow(10.dp, CircleShape, ambientColor = Wx.brand, spotColor = Wx.brand)
                    } else {
                        Modifier
                    },
                )
                .clip(CircleShape)
                .background(
                    if (pressed) Wx.brand.copy(alpha = 0.55f + 0.45f * glow)
                    else Color.Black.copy(alpha = 0.30f),
                )
                .border(
                    if (pressed) 1.5.dp else 1.dp,
                    if (pressed) Color.White.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.30f),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            WxIcon(
                WxIcEye,
                contentDescription = stringResource(R.string.wx_call_hold_xray),
                tint = Color.White,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/**
 * 右侧竖排工具栏（2026-12-21 通话三期）：闭麦 / 切后置 / 截屏 / 遮挡。闭麦是唯一真开关
 * （开着禁发台词）；其余全是纯提示词仿真——点一下落一条设备动作消息，让 AI 以为发生了。
 */
@Composable
private fun CallSideTools(
    muted: Boolean,
    camRear: Boolean,
    covered: Boolean,
    onToggleMute: () -> Unit,
    onRearCamera: () -> Unit,
    onScreenshot: () -> Unit,
    onToggleCover: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        CallToolButton(WxIcMic, R.string.wx_call_tool_mute, active = muted, onClick = onToggleMute)
        Spacer(Modifier.height(10.dp))
        CallToolButton(WxIcRefresh, R.string.wx_call_tool_rear, active = camRear, onClick = onRearCamera)
        Spacer(Modifier.height(10.dp))
        CallToolButton(WxIcScreenshot, R.string.wx_call_tool_shot, active = false, onClick = onScreenshot)
        Spacer(Modifier.height(10.dp))
        CallToolButton(WxIcEyeOff, R.string.wx_call_tool_cover, active = covered, onClick = onToggleCover)
    }
}

/** 切后置的极简输入弹窗：问「镜头对着什么」（可空），后置状态下多一颗「切回前置」。 */
@Composable
private fun CallRearDialog(
    rear: Boolean,
    onConfirm: (String) -> Unit,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    var target by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Wx.bg0)
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                .padding(20.dp),
        ) {
            Text(
                UiStrings.get(S.wx_call_rear_title),
                color = Wx.fg0,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(12.dp))
            BasicTextField(
                value = target,
                onValueChange = { target = it },
                textStyle = TextStyle(fontSize = 15.sp, color = Wx.fg0),
                cursorBrush = SolidColor(Wx.brand),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Wx.bg1)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                UiStrings.get(S.wx_call_rear_hint),
                color = Wx.fg2,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Wx.bg1)
                        .clickable(onClick = onDismiss)
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(UiStrings.get(S.wx_cancel), color = Wx.fg1, fontSize = 15.sp)
                }
                if (rear) {
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Wx.bg1)
                            .clickable(onClick = onBack)
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(UiStrings.get(S.wx_call_rear_back), color = Wx.fg0, fontSize = 15.sp)
                    }
                }
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Wx.brand)
                        .clickable { onConfirm(target.trim()) }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(UiStrings.get(S.wx_call_rear_confirm), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

/**
 * 道具特效层（2026-12-21 通话三期）：大锤 = Lottie 砸下 + 震屏（CallStage 消费）+ 裂纹淡出；
 * 水枪 = 水花铺开；口红印 = 唇印盖印（缩放砸上 + 回弹）。素材是透明底 Lottie，播完即销毁。
 */
@Composable
private fun CallPropFxLayer(fx: CallFx, onDone: () -> Unit) {
    val prop = fx.prop ?: return
    val composition by rememberLottieComposition(LottieCompositionSpec.Asset(prop.asset))
    val progress = remember(fx.id) { Animatable(0f) }
    // 窗口时长：大锤留出裂纹淡出的尾巴；水枪完整播；唇印盖印后加一段停留。
    val windowMs = when (prop.id) {
        WX_CALL_PROP_HAMMER -> 1700
        WX_CALL_PROP_SPLASH -> 2100
        else -> 2400
    }
    LaunchedEffect(fx.id, composition) {
        progress.animateTo(1f, tween(windowMs, easing = LinearEasing))
        onDone()
    }
    val p = progress.value
    val comp = composition
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (comp != null) {
            val compDur = comp.duration.toFloat().takeIf { it > 0f } ?: 1500f
            val play = (p * windowMs / compDur).coerceAtMost(1f)
            val size = (constraints.maxWidth * (if (prop.id == WX_CALL_PROP_SPLASH) 0.92f else 0.62f)).dp
            var scale = 1f
            if (prop.id == WX_CALL_PROP_LIPS) {
                // 盖印：从 2.4x 快速砸到 1.0，轻微回弹。
                val stamp = (p / 0.30f).coerceIn(0f, 1f)
                scale = 2.4f - 1.4f * stamp + 0.18f * kotlin.math.sin(stamp * Math.PI).toFloat() * (1f - stamp)
            }
            val alpha = when {
                p > 0.85f -> ((1f - p) / 0.15f).coerceIn(0f, 1f)
                else -> 1f
            }
            LottieAnimation(
                composition = comp,
                progress = { play },
                modifier = Modifier
                    .size(size)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        this.alpha = alpha
                    },
            )
        }
        // 大锤：砸下后（p > 0.3）画面上随机裂纹淡出——锤子素材没有裂纹，裂纹在这里补。
        if (prop.id == WX_CALL_PROP_HAMMER && p > 0.30f) {
            val crackAlpha = when {
                p < 0.45f -> ((p - 0.30f) / 0.15f).coerceIn(0f, 1f) * 0.75f
                else -> ((1f - p) / 0.55f).coerceIn(0f, 1f) * 0.75f
            }
            CallCrackOverlay(seed = fx.id, alpha = crackAlpha, impact = p.coerceAtMost(1f))
        }
    }
}

/** 大锤的随机裂纹（简笔白色折线，从撞击点放射）：种子取 fx.id，同一颗锤子形状固定。 */
@Composable
private fun CallCrackOverlay(seed: Int, alpha: Float, impact: Float, modifier: Modifier = Modifier) {
    if (alpha <= 0.01f) return
    // 裂纹形状在组合期按种子定死（DrawScope 里不能 remember），绘制期只按 reach 画。
    val cracks = remember(seed) {
        val rnd = Random(seed)
        List(7) {
            var angle = rnd.nextFloat() * (2f * Math.PI).toFloat()
            buildList {
                add(0f to 0f)
                repeat(5) {
                    angle += ((rnd.nextFloat() - 0.5f) * 0.9f).toFloat()
                    val len = 0.5f + rnd.nextFloat() * 0.7f
                    add(cos(angle) * len to sin(angle) * len)
                }
            }
        }
    }
    Canvas(modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.42f
        val reach = size.width * 0.14f * impact.coerceIn(0.4f, 1f)
        cracks.forEach { pts ->
            val path = Path()
            pts.forEachIndexed { i, (px, py) ->
                if (i == 0) path.moveTo(cx, cy) else path.lineTo(cx + px * reach, cy + py * reach)
            }
            drawPath(
                path,
                Color.White.copy(alpha = 0.9f),
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

/**
 * 放大镜透视态（2026-12-22 改版）：
 * - 普通态：全屏可拖圆形镜片看透视图（羽化边缘 + 1.05x 微距）；点圆内 = 把镜片移到点击处，
 *   点圆外任意处 = 退出透视模式（无退出按钮，返回键也可退出）。
 * - 按住态（[holdXray]）：隐藏圆镜片，整屏显示透视图（轻微放大淡入），松手恢复原图与圆镜片。
 * 构图与底图「大致相似」而非像素对齐（seed 由生图工作流管），微距缩放吃掉轻微的轮廓偏移。
 */
@Composable
private fun CallLensOverlay(
    xrayPath: String,
    dataRoot: File,
    dayPart: CallDayPart,
    holdXray: Boolean,
    /** 圆镜片是否显示：按住整屏透视松手后保持关闭，直到用户点右侧圆透镜按钮（2026-12-22）。 */
    circleVisible: Boolean,
    onDismiss: () -> Unit,
) {
    val file = remember(xrayPath) { File(dataRoot, xrayPath) }
    val bitmap by produceState<ImageBitmap?>(initialValue = null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
        }
    }
    val lensColorFilter = callDayColorFilter(dayPart)
    val xrayAlpha by animateFloatAsState(
        targetValue = if (holdXray) 1f else 0f,
        animationSpec = tween(120),
        label = "call-xray-full-alpha",
    )
    val xrayScale by animateFloatAsState(
        targetValue = if (holdXray) 1f else 1.035f,
        animationSpec = tween(140),
        label = "call-xray-full-scale",
    )
    // 按住时立刻收起圆镜片；松手后是否回来由 circleVisible 决定（用户点圆透镜钮才回来）。
    val showCircle = circleVisible && !holdXray && xrayAlpha < 0.02f
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        var center by remember { mutableStateOf(Offset.Unspecified) }
        if (center.isUnspecified) center = Offset(w / 2f, h / 2f)
        // 半径 0.54w（直径约 108% 屏宽）：透视与底图前后差异可能很大，镜片要够大才能
        // 一眼对照出改动区域（2026-12-21 从 0.235w 放大；2026-12-22 按用户要求再扩大 50%）。
        val lensRadius = w * 0.54f
        val img = bitmap
        Box(
            Modifier
                .fillMaxSize()
                // 按住态不处理手势（整屏透视图 + 两颗钮）；普通态点圆内移镜片，点圆外退出。
                .pointerInput(holdXray, showCircle, w, h) {
                    if (!holdXray) {
                        detectTapGestures { tap ->
                            if (showCircle) {
                                val c = center
                                if (c.isSpecified && (tap - c).getDistance() <= lensRadius) {
                                    center = tap
                                } else {
                                    onDismiss()
                                }
                            }
                        }
                    }
                }
                .pointerInput(holdXray, showCircle, w, h) {
                    if (!holdXray && showCircle) {
                        detectDragGestures(
                            onDragStart = { start ->
                                if (center.isUnspecified) center = start
                            },
                        ) { change, drag ->
                            change.consume()
                            if (!center.isUnspecified) center += drag
                        }
                    }
                },
        ) {
            // 按住整屏透视图：与背景帧同款 ContentScale.Crop + 时段滤镜，淡入并轻微回落。
            if (img != null && xrayAlpha > 0.004f) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = xrayAlpha
                            scaleX = xrayScale
                            scaleY = xrayScale
                        }
                        .drawBehind {
                            val cropScale = maxOf(w / img.width, h / img.height)
                            val dstW = img.width * cropScale
                            val dstH = img.height * cropScale
                            drawImage(
                                image = img,
                                srcOffset = IntOffset.Zero,
                                srcSize = IntSize(img.width, img.height),
                                dstOffset = IntOffset(
                                    ((w - dstW) / 2f).roundToInt(),
                                    ((h - dstH) / 2f).roundToInt(),
                                ),
                                dstSize = IntSize(dstW.roundToInt(), dstH.roundToInt()),
                                colorFilter = lensColorFilter,
                            )
                        },
                )
            }
            // 普通态：离屏合成（透视图 + 径向渐变 DstIn 羽化遮罩），只露圆内、边缘平滑过渡。
            if (showCircle && img != null) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            if (center.isSpecified) {
                                // 与背景帧同款 ContentScale.Crop 变换，再围绕镜心放大 1.05x：
                                // 镜下那一点保持不动，透视与底图对得上。
                                val cropScale = maxOf(w / img.width, h / img.height)
                                val dx = (w - img.width * cropScale) / 2f
                                val dy = (h - img.height * cropScale) / 2f
                                val zoom = 1.05f
                                val srcX = (center.x - dx) / cropScale
                                val srcY = (center.y - dy) / cropScale
                                val dstW = img.width * cropScale * zoom
                                val dstH = img.height * cropScale * zoom
                                drawImage(
                                    image = img,
                                    srcOffset = IntOffset.Zero,
                                    srcSize = IntSize(img.width, img.height),
                                    dstOffset = IntOffset(
                                        (center.x - srcX * cropScale * zoom).roundToInt(),
                                        (center.y - srcY * cropScale * zoom).roundToInt(),
                                    ),
                                    dstSize = IntSize(dstW.roundToInt(), dstH.roundToInt()),
                                    colorFilter = lensColorFilter,
                                )
                                // 遮罩要铺满整屏再 DstIn：圆外必须由绘制操作覆盖才能清掉透视图
                                // （drawCircle 只作用于圆内像素，圆外会保留整屏透视图）；径向渐变
                                // 圆内不透明、羽化后圆外透明，整屏 drawRect 一次性把圆外清干净。
                                drawRect(
                                    brush = Brush.radialGradient(
                                        0f to Color.White,
                                        0.62f to Color.White,
                                        1f to Color.Transparent,
                                        center = center,
                                        radius = lensRadius,
                                    ),
                                    topLeft = Offset.Zero,
                                    size = size,
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        },
                )
            }
        }
    }
}
