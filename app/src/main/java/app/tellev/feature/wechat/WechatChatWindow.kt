package app.tellev.feature.wechat

import app.tellev.core.wechat.WechatPromptKit

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.random.Random
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.LocalTellevGraph
import app.tellev.core.media.MediaRecord
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MEDIA_DELETED
import app.tellev.core.wechat.WX_MEDIA_DONE
import app.tellev.core.wechat.WX_MEDIA_ERROR
import app.tellev.core.wechat.WX_MEDIA_GENERATING
import app.tellev.core.wechat.WX_MEDIA_PENDING
import app.tellev.core.wechat.WX_ACTION_ACCEPTED
import app.tellev.core.wechat.WX_ACTION_CLAIMED
import app.tellev.core.wechat.WX_ACTION_RETURNED
import app.tellev.core.wechat.WX_CHAT_GROUP
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WX_BRANCH_PROTAGONIST_CONTACT
import app.tellev.core.wechat.WX_BRANCH_PROTAGONIST_GROUP
import app.tellev.core.wechat.WX_BRANCH_PROTAGONIST_NEARBY
import app.tellev.core.wechat.WechatGreetingOps
import app.tellev.core.wechat.branchProtagonistTargets
import app.tellev.core.wechat.dismissWechatBranchBanner
import app.tellev.core.wechat.wechatBranchStatus
import app.tellev.core.tts.TtsPlayPhase
import app.tellev.core.tts.TtsTextCleaner
import app.tellev.feature.tts.TtsEmotionSlider
import app.tellev.feature.tts.TtsVoxCpm2Sliders
import app.tellev.feature.tts.TtsWaveBars
import app.tellev.feature.tts.ttsEmotionLabel
import app.tellev.feature.tts.ttsErrorMessage
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_SYSTEM
import app.tellev.core.wechat.WX_MSG_LOCATION
import app.tellev.core.wechat.WX_MSG_QUOTE
import app.tellev.core.wechat.WX_MSG_REDPACKET
import app.tellev.core.wechat.WX_MSG_TRANSFER
import app.tellev.core.wechat.WX_MSG_VOICE
import app.tellev.core.wechat.WX_MSG_TEXT
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.PeerVoiceSettings
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatReplyAssembler
import app.tellev.core.wechat.nearbyPersonOfChat
import app.tellev.core.wechat.peerOf
import app.tellev.core.wechat.peerVoiceSettings
import app.tellev.feature.wechat.nearby.rememberNearbyAvatarFile
import app.tellev.core.wechat.WechatReplyParser
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WechatWalletOps
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxMessage
import coil.compose.SubcomposeAsyncImage
import java.io.File
import java.util.Locale

/** Minimum gap between two messages before a centered time divider is shown. */
private const val TIME_DIVIDER_GAP_MS = 5L * 60_000L

/**
 * One WeChat chat window: WeChat-style bubbles (green = me, white = peers, both with tails),
 * an explicit send button that triggers the silent generation, media slots driven by the shared
 * ComfyUI pipeline and a typing indicator while the reply is being generated.
 */
@Composable
internal fun WechatChatWindow(
    viewModel: WechatViewModel,
    data: WechatData,
    chat: WxChat,
    generating: Boolean,
    onBack: () -> Unit,
    onSetTime: () -> Unit = {},
    /** 打开联系人资料页（屏幕级推入层，盖在窗口上）：⋯ 菜单「联系人资料」的入口。 */
    onOpenProfile: (String) -> Unit = {},
    /** 打开联系人的攻略进度页（屏幕级推入层）；单聊才有入口。 */
    onOpenRelationship: (String) -> Unit = {},
    /** 打开「剧情分支」创建页（单聊窗口 ⋯ 菜单）：参数 = (挂靠对象类型, 对象 id)。
     *  不给默认值：漏传会让菜单点了没反应（2026-12-26 敲门窗口实炸），缺了直接编译报错。 */
    onOpenStoryBranch: (String, String) -> Unit,
    /** 打开指定的剧情分支窗口（进行中横幅「查看」/ ⋯ 菜单「剧情分支进行中」）：
     *  已创建的分支不能再进创建页重复建；同样不给默认值，漏接线直接编译报错。 */
    onOpenBranchWindow: (String) -> Unit,
    /** 位置气泡点击（2026-12-29）：跳微信地图聚焦该地点。参数 = (地点名, 浮条文案, 发送者头像 key 可空)。
     *  宿主在聊天窗口之上叠地图推层；不跳外部地图 app。 */
    onOpenLocationInMap: (String, String, String?) -> Unit = { _, _, _ -> },
    /** 裸开微信地图（不聚焦）：位置地图未生成 / 待规划提示弹窗的「去地图」出口。 */
    onOpenChatMap: () -> Unit = {},
    /** 临时会话等场景的插槽 / 能力位（默认 = 正式聊天原行为）。 */
    extras: ChatExtras = ChatExtras(),
) {
    val graph = LocalTellevGraph.current
    val dataRoot = remember { graph.dataStore.layout.root.toFile() }
    val context = LocalContext.current
    // 草稿按聊天存在 ViewModel 里（不随窗口推入层卸载丢失，换聊天也各存各的）。
    val drafts by viewModel.drafts.collectAsState()
    val input = drafts[chat.id].orEmpty()
    // 话题卡（⋯ 菜单 switch）：回复顺带几条下一句，点一条填进草稿；发送只消耗文本相同的那张
    // （同一轮可逐张点完），生成中整行隐藏、点「停止」后恢复未选的（2026-12-28）。
    val chatTopics by viewModel.chatTopics.collectAsState()
    val topicCards = chatTopics[chat.id].orEmpty()
    var usedTopics by remember(chat.id, topicCards) { mutableStateOf(emptySet<String>()) }
    val timeSync by viewModel.timeSync.collectAsState()
    val sessionInfo by viewModel.sessionInfo.collectAsState()
    // Before the clock is synced (S0) the window is read-only: nothing may be sent or generated.
    val synced = timeSync.state != WechatViewModel.TimeSyncState.UNSYNCED
    val nowMillis = timeSync.clockMillis.takeIf { app.tellev.core.wechat.wxTimeKnown(it) } ?: System.currentTimeMillis()
    val locale = Locale.getDefault()
    val yesterday = stringResource(R.string.wx_time_yesterday)
    val listState = rememberLazyListState()
    var lightboxRecord by remember { mutableStateOf<MediaRecord?>(null) }
    // Long-press on a bubble: its menu (quote / edit / delete), then the edit dialog, the delete
    // confirmation, or the message being answered with a quote. These hold message IDS, not
    // instances: every store write re-parses the document from disk, so all WxMessage objects
    // are replaced — a captured instance would go stale: the long-press menu would silently
    // stop matching (and dialogs would hold dead objects). Ids survive every re-parse.
    var menuForId by remember(chat.id) { mutableStateOf<String?>(null) }
    var editingId by remember(chat.id) { mutableStateOf<String?>(null) }
    var deletingId by remember(chat.id) { mutableStateOf<String?>(null) }
    var quotingId by remember(chat.id) { mutableStateOf<String?>(null) }
    // 内心描写展开的消息 id：默认折叠（默认不展示），点带内心的气泡切换；离开窗口即重置。
    var innerOpenId by remember(chat.id) { mutableStateOf<String?>(null) }
    fun messageById(id: String?): WxMessage? = id?.let { want -> chat.messages.firstOrNull { it.id == want } }
    var topMenuOpen by remember(chat.id) { mutableStateOf(false) }
    // 剧情分支进行中（2026-12-27）：该聊天主角有未合并分支时，⋯ 菜单里「开启剧情分支」
    // 改显示状态文案——分支期间该主角的聊天从创建时刻起不进正文，这里要一直看得到。
    val branchKind = when {
        chat.type == WX_CHAT_GROUP -> WX_BRANCH_PROTAGONIST_GROUP
        chat.nearbyPersonId.isNotBlank() -> WX_BRANCH_PROTAGONIST_NEARBY
        else -> WX_BRANCH_PROTAGONIST_CONTACT
    }
    val branchTargetId = when {
        chat.type == WX_CHAT_GROUP -> chat.id
        chat.nearbyPersonId.isNotBlank() -> chat.nearbyPersonId
        else -> chat.contactId
    }
    val branchRevision by graph.wechatBranchRevision.collectAsState()
    val wechatSessionId by viewModel.sessionId.collectAsState()
    var branchInProgress by remember(chat.id) { mutableStateOf(false) }
    // 该主角未合并分支的 id 与横幅关闭态（2026-12-28）：横幅点 × 记住关闭（落进分支元数据），
    // ⋯ 菜单的「分支进行中」状态文案不受影响（branchInProgress 仍真）。
    var unmergedBranchId by remember(chat.id) { mutableStateOf<String?>(null) }
    var branchBannerDismissed by remember(chat.id) { mutableStateOf(false) }
    // 两条横幅的「临时关闭」（2026-12-28）：ViewModel 内存集合，本次 App 运行期间生效，重启恢复。
    val branchHintTempDismissed by viewModel.branchHintTempDismissed.collectAsState()
    val branchBannerTempDismissed by viewModel.branchBannerTempDismissed.collectAsState()
    // 点 × 后的确认弹窗：永久关闭 / 临时关闭二选一，而不是一下点掉。
    var branchHintCloseOpen by remember(chat.id) { mutableStateOf(false) }
    var branchBannerCloseOpen by remember(chat.id) { mutableStateOf(false) }
    // 该主角是否创建过分支（不论合并状态）：「分支进行中」横幅看未合并，「创建提醒条」看存在。
    var branchExists by remember(chat.id) { mutableStateOf(false) }
    LaunchedEffect(branchKind, branchTargetId, wechatSessionId, branchRevision) {
        val sid = wechatSessionId
        if (sid.isNullOrBlank()) {
            branchInProgress = false
            unmergedBranchId = null
            branchBannerDismissed = false
            branchExists = false
            return@LaunchedEffect
        }
        val branches = runCatching { graph.dataStore.listWechatBranchSessions(sid) }.getOrDefault(emptyList())
        val match = branches.firstNotNullOfOrNull { session ->
            session.wechatBranchStatus()?.takeIf { status ->
                status.unmerged && !status.ended &&
                    status.protagonistKind == branchKind && status.protagonistId == branchTargetId
            }?.let { session.id to it.bannerDismissed }
        }
        branchInProgress = match != null
        unmergedBranchId = match?.first
        branchBannerDismissed = match?.second ?: false
        branchExists = branchProtagonistTargets(branches).contains(branchKind to branchTargetId)
    }
    // 创建分支提醒（2026-12-28；2026-12-29 改）：主推的两类窗口——转正联系人私聊 /
    // 活动群（附近人动态建的群）——还没建过分支时，顶栏下给一条提醒；建过（或进行中）不再提醒。
    // 陌生人临时会话不提醒（2026-12-29 用户口径：先聊，转正后联系人分支自然命中再显示）。
    // 世界书扫描出的附近人（source=worldbook）转正成联系人后不提醒（2026-12-28 用户口径）。
    // 口径集中在 [WechatGreetingOps.branchHintEligible]。
    val branchHintEligible = WechatGreetingOps.branchHintEligible(data, chat)
    val showBranchHint = branchHintEligible && !branchExists && !chat.branchHintDismissed &&
        chat.id !in branchHintTempDismissed
    val showBranchBanner = branchInProgress && !branchBannerDismissed &&
        unmergedBranchId?.let { it !in branchBannerTempDismissed } == true
    // 只读「上下文说明」（2026-12-26）：聊天窗口没有自己的上下文面板，这里列清本轮
    // 固定带了什么、当前条数在哪调。附近聊天 / 群聊 / 私聊共用一份构建器。
    var contextInfoOpen by rememberSaveable(chat.id) { mutableStateOf(false) }
    // ⋯ 菜单里的 TTS 情绪快捷调节弹窗（私聊/群聊共用，方便随时调试）。
    var ttsEmotionOpen by remember(chat.id) { mutableStateOf(false) }
    var ttsVoiceParamsOpen by remember(chat.id) { mutableStateOf(false) }
    val ttsSettings by graph.ttsRuntime.settings.collectAsState()
    // 多选删除模式：勾选若干条后整批删除（逐条走 deleteMessage，导入记录同步清理）。
    var selecting by rememberSaveable(chat.id) { mutableStateOf(false) }
    val selectedIds = remember(chat.id) { androidx.compose.runtime.mutableStateListOf<String>() }
    var multiDeleteConfirm by remember(chat.id) { mutableStateOf(false) }
    fun exitSelecting() {
        selecting = false
        selectedIds.clear()
    }
    BackHandler(enabled = selecting) { exitSelecting() }
    var groupInfo by remember(chat.id) { mutableStateOf(false) }
    var deleteChatConfirm by remember(chat.id) { mutableStateOf(false) }
    // 「＋」面板的三个入口：发红包 / 转账 / AI 代发的对话框。
    var redpacketOpen by remember(chat.id) { mutableStateOf(false) }
    var transferOpen by remember(chat.id) { mutableStateOf(false) }
    var composeOpen by remember(chat.id) { mutableStateOf(false) }
    // 输入栏语音按钮 → 「发语音」对话框（输入这段语音说的话，落语音条）。
    var voiceComposeOpen by remember(chat.id) { mutableStateOf(false) }
    // 位置气泡点击（2026-12-29）的两类提示弹窗：微信地图未生成 / 地点还没规划上图。
    var locationMapMissingOpen by remember(chat.id) { mutableStateOf(false) }
    // 非空 = 待规划提示开着，值是地名（弹窗文案里点名）。
    var locationUnplannedOpen by remember(chat.id) { mutableStateOf<String?>(null) }
    // ＋面板「位置」→ 已规划地点选择弹窗（选中即发送，并把「我」的位置挪过去）。
    var locationPickOpen by remember(chat.id) { mutableStateOf(false) }

    // 位置气泡点击解析（wxLocationBubbleJump）：可跳 → 带聚焦跳地图；未生成 / 待规划 → 弹提示。
    fun handleLocationTap(message: WxMessage) {
        when (val jump = wxLocationBubbleJump(data, chat, message)) {
            WxLocationBubbleJump.MapMissing -> locationMapMissingOpen = true
            WxLocationBubbleJump.Unplanned ->
                locationUnplannedOpen = message.targetName.trim().ifBlank { message.note.trim() }
            is WxLocationBubbleJump.Ready -> onOpenLocationInMap(jump.placeName, jump.label, jump.personKey)
        }
    }
    // 「＋」面板的视频通话 → 先弹开场白对话框（可填接通后的第一句，留空则对方先开口）。
    var callOpenDialog by remember(chat.id) { mutableStateOf(false) }
    // 群拼手气红包的领取详情（点红包气泡进来）：存消息 id，弹窗按实时数据找消息，
    // 抢到 / 被抢完的结果立刻反映在弹窗里。
    var packetDetailId by remember(chat.id) { mutableStateOf<String?>(null) }
    val composingChats by viewModel.composingChats.collectAsState()
    val wxSettings by viewModel.settings.collectAsState()
    val replyDurations by viewModel.replyDurations.collectAsState()
    // 视频通话状态：拨打中 / 进行中（本窗口）/ 帧生成中；快照页看的是哪一场记录。
    val activeCall by viewModel.videoCall.collectAsState()
    val dialingChatId by viewModel.dialingChatId.collectAsState()
    // 本聊天有一场进行中的视频通话（最小化时也占着）：私聊不能发消息，先在通话页挂断。
    val callInThisChat = activeCall?.let { it.chatId == chat.id && !it.endedNotice } == true
    var snapshotCallId by remember(chat.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // 离开聊天窗口（返回 / 切窗口 / 离开微信）即离开通话：拨打中取消、通话中自动挂断（§1.5）。
    DisposableEffect(chat.id) {
        onDispose { viewModel.onChatWindowClosed(chat.id) }
    }

    // 窗口层自己的报错条：聊天窗口是盖在微信页根 Scaffold 之上的推入层，根层的 snackbar
    // 在窗口里看不见（发红包被拦时报错画了却没反应）。窗口开着时报错在这里显示；
    // 与根层的消费逻辑各自独立，consumeError 幂等，重复消费无害。
    val error by viewModel.error.collectAsState()
    val windowSnackbar = remember { SnackbarHostState() }
    LaunchedEffect(error) {
        error?.let {
            windowSnackbar.currentSnackbarData?.dismiss()
            windowSnackbar.showSnackbar(it)
            viewModel.consumeError()
        }
    }

    // A quote names who said what earlier; scroll back to the newest matching message.
    // 通话内容消息（带 callId 的台词/帧）不在列表里，按可见列表算下标。
    fun jumpToQuote(from: WxMessage, quoteText: String, quoteSenderName: String) {
        if (quoteText.isBlank()) return
        val visible = chat.messages.filter { it.callId == null || it.type == WX_MSG_SYSTEM }
        val index = visible.indexOfLast { candidate ->
            candidate !== from && candidate.text == quoteText &&
                (quoteSenderName.isBlank() || senderDisplayName(data, chat, candidate) == quoteSenderName)
        }
        if (index >= 0) scope.launch { listState.animateScrollToItem(index) }
    }

    // 新消息一条条揭示：进窗口带着未读时，从「总数 - 未读」开始逐条放出；
    // 看着窗口时新到达的也并入同一循环。间隔 0.2~0.6s 随机，纯显示层——数据始终是完整一批。
    var revealed by remember(chat.id) { mutableStateOf(chat.messages.size) }
    // chat 参数在长驻协程里会过期（每次落地都是新对象，旧对象 size 永远不变）：
    // 把当前条数和「最后一条是谁发的」镜像进快照状态，下面的循环只观察它们。
    var liveCount by remember(chat.id) { mutableStateOf(chat.messages.size) }
    var lastMine by remember(chat.id) { mutableStateOf(false) }
    LaunchedEffect(chat.messages.size) {
        liveCount = chat.messages.size
        lastMine = chat.messages.lastOrNull()?.senderId == WX_ME
    }
    LaunchedEffect(chat.id) {
        val pending = viewModel.takePendingReveal(chat.id) ?: 0
        if (pending > 0) {
            var visible = liveCount - pending
            revealed = visible
            // 批次第一条立即上屏，第二条起才逐条延迟。
            if (visible < liveCount) {
                visible++
                revealed = visible
            }
            while (visible < liveCount) {
                delay(Random.nextLong(200, 601))
                visible++
                revealed = visible
            }
        }
        // 放完进场批次后挂上观察：新消息落地接着逐条放——
        // 最后一条是用户自己发的（发送即时上屏）直接显示，不进播放队列；每批第一条也立即上屏。
        snapshotFlow { liveCount }.collectLatest { count ->
            if (lastMine) {
                revealed = count
            } else {
                if (revealed < count) revealed++
                while (revealed < count) {
                    delay(Random.nextLong(200, 601))
                    revealed++
                }
            }
        }
    }

    // 自上次回复以来用户发的条数：待回复条出现/消失会改变列表视口，滚到底时要算上它。
    // 视频通话里的消息全部不算——它们不由私聊轮次回答。
    val pendingCount = WechatPromptKit.latestPrivateUserMessages(chat).size

    // 私聊列表可见消息：过滤视频通话的内容消息（callId != null 且非 system 的台词/帧），
    // 只留普通消息与通话记录行（记录行 type=system 带 callId，必须放行——§3.4）。
    val shownMessages = chat.messages.take(minOf(revealed, chat.messages.size))
        .filter { it.callId == null || it.type == WX_MSG_SYSTEM }

    LaunchedEffect(shownMessages.size, generating, pendingCount) {
        // 生成中滚到「输入中」气泡那一项（下标 = 已揭示的可见条数），其余时候滚到最后一条已揭示的。
        if (generating) {
            listState.animateScrollToItem(shownMessages.size)
        } else if (shownMessages.size > 0) {
            listState.animateScrollToItem(shownMessages.size - 1)
        }
    }

    // 输入框聚焦期间，键盘弹出/收起、待回复条出现等改变视口时把最后一条带回可见区。
    // 效果只在聚焦切换时重启，闭包里捕获的 chat/generating 停在那一帧重组：
    // 生成翻转、消息落地时视口再变化，若仍用旧值算目标，会滚到「窗口刚打开时」
    // 的位置（用户看到的历史"跳回最开头"）。这里一律经 rememberUpdatedState 读最新值。
    var inputFocused by remember(chat.id) { mutableStateOf(false) }
    val liveChat by rememberUpdatedState(chat)
    val liveGenerating by rememberUpdatedState(generating)
    LaunchedEffect(inputFocused) {
        if (!inputFocused) return@LaunchedEffect
        var lastHeight = listState.layoutInfo.viewportSize.height
        snapshotFlow { listState.layoutInfo.viewportSize.height }
            .collectLatest { height ->
                if (height == lastHeight) return@collectLatest
                lastHeight = height
                if (listState.canScrollForward) {
                    val visible = liveChat.messages.take(minOf(revealed, liveChat.messages.size))
                        .count { it.callId == null || it.type == WX_MSG_SYSTEM }
                    listState.animateScrollToItem(if (liveGenerating) visible else (visible - 1).coerceAtLeast(0))
                }
            }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Wx.bg0)
            .navigationBarsPadding()
            .imePadding()
            // 定格耗时条「任何动作都消失」：窗口内第一次按下即碰掉——点消息、点输入框、
            // 滑动、长按一律算（down 在子元素消费前就到达祖先，requireUnconsumed = false）。
            // 只是进窗口不动手不消失；条不在时重复 dismiss 无害。
            .pointerInput(chat.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    viewModel.dismissReplyDuration(chat.id)
                }
            },
    ) {
        WxTopBar(
            title = if (selecting) {
                if (selectedIds.isEmpty()) stringResource(R.string.wx_msg_multiselect)
                else stringResource(R.string.wx_multi_selected, selectedIds.size)
            } else {
                data.chatDisplayName(chat).ifBlank { stringResource(R.string.wx_chat_unnamed) }
            },
            subtitle = extras.subtitle?.invoke() ?: if (selecting || synced) {
                if (!selecting) formatPhoneClockWithWeekday(timeSync.clockMillis) else null
            } else {
                stringResource(R.string.wx_time_unsynced_hint)
            },
            // 提示语写着「点此手动设置」：未同步时副标题真的可点，直接进设置。
            onSubtitleClick = if (!selecting && !synced && extras.contactFeatures) ({ onSetTime() }) else null,
            onBack = if (selecting) ({ exitSelecting() }) else onBack,
            actions = {
                if (selecting) return@WxTopBar
                extras.topActions?.invoke(this)
                // ⋯ 菜单：联系人资料（单聊）/ 设置手机时间 / 删除该聊天。
                Box {
                    IconButton(onClick = { topMenuOpen = true }) {
                        WxIcon(WxIcMore, contentDescription = stringResource(R.string.wx_more), tint = Wx.fg0)
                    }
                    androidx.compose.material3.DropdownMenu(expanded = topMenuOpen, onDismissRequest = { topMenuOpen = false }) {
                        if (extras.contactFeatures && chat.type != WX_CHAT_GROUP && data.contact(chat.contactId) != null) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_contact_edit)) },
                                onClick = {
                                    topMenuOpen = false
                                    data.contact(chat.contactId)?.let { onOpenProfile(it.id) }
                                },
                            )
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_rel_title)) },
                                onClick = {
                                    topMenuOpen = false
                                    onOpenRelationship(chat.contactId)
                                },
                            )
                        }
                        if (extras.contactFeatures && chat.type == WX_CHAT_GROUP) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_group_info)) },
                                onClick = {
                                    topMenuOpen = false
                                    groupInfo = true
                                },
                            )
                        }
                        // 剧情分支：单聊（联系人 / 陌生人临时会话）与群聊（动态里发起的活动群等）
                        // 都能从当前对话岔出一条正文式分支。未合并分支进行中时改状态文案
                        // （2026-12-27）：该主角的聊天此刻暂不注入正文。
                        if (chat.type == WX_CHAT_SINGLE || chat.type == WX_CHAT_GROUP) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (branchInProgress) R.string.wx_branch_menu_in_progress
                                            else R.string.wx_branch_entry_menu,
                                        ),
                                    )
                                },
                                onClick = {
                                    topMenuOpen = false
                                    // 进行中直接进那条分支的窗口；只有没有未合并分支时才进创建页。
                                    if (branchInProgress) {
                                        unmergedBranchId?.let(onOpenBranchWindow)
                                    } else {
                                        onOpenStoryBranch(branchKind, branchTargetId)
                                    }
                                },
                            )
                        }
                        // 这一刻的请求带了哪些材料、当前条数在哪调：只读说明，不发请求。
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_ctxinfo_entry)) },
                            onClick = {
                                topMenuOpen = false
                                contextInfoOpen = true
                            },
                        )
                        if (extras.contactFeatures) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_time_set_manually)) },
                                onClick = {
                                    topMenuOpen = false
                                    onSetTime()
                                },
                            )
                        }
                        // 计时条收起开关：开着回复一落地就收（旧版行为），关着落地后定格
                        // 显示总耗时、第一次触碰才消失（监听在根 Column 的 pointerInput）。
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_menu_auto_hide_timer)) },
                            trailingIcon = {
                                androidx.compose.material3.Switch(
                                    checked = wxSettings.autoHideReplyTimer,
                                    onCheckedChange = null,
                                )
                            },
                            onClick = {
                                viewModel.saveSettings(wxSettings.copy(autoHideReplyTimer = !wxSettings.autoHideReplyTimer))
                            },
                        )
                        // 聊天窗口话题卡：回复顺带 3 条下一句（正式聊与陌生人同一开关）。
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_menu_chat_topic_cards)) },
                            trailingIcon = {
                                androidx.compose.material3.Switch(
                                    // 窗口级（2026-12-27）：该窗口自己的设置优先，没设过跟随全局默认。
                                    checked = chat.topicCards ?: wxSettings.chatTopicCards,
                                    onCheckedChange = null,
                                )
                            },
                            onClick = {
                                val on = chat.topicCards ?: wxSettings.chatTopicCards
                                viewModel.setChatTopicCards(chat.id, !on)
                            },
                        )
                        // 情绪快捷调节是 IndexTTS 专属（VoxCPM2 用括号指令控制语气，给的是
                        // 风格贴合强度 + 合成精细度两个滑块）。菜单上显示的当前值按私聊联系人
                        // 档（没存过=全局）算，与点开后的滑块一致。
                        if (viewModel.canConfigureVoice() && extras.contactFeatures && ttsSettings.supportsEmotion()) {
                            val menuContact = if (chat.type == WX_CHAT_SINGLE) data.contact(chat.contactId) else null
                            androidx.compose.material3.DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            R.string.wx_menu_tts_emotion,
                                            ttsEmotionLabel(menuContact?.ttsEmotion ?: ttsSettings.emotion),
                                        )
                                    )
                                },
                                onClick = {
                                    topMenuOpen = false
                                    ttsEmotionOpen = true
                                },
                            )
                        } else if (viewModel.canConfigureVoice() && extras.contactFeatures && ttsSettings.supportsVoxCpm2Params()) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_menu_tts_voice_params)) },
                                onClick = {
                                    topMenuOpen = false
                                    ttsVoiceParamsOpen = true
                                },
                            )
                        }
                        if (extras.contactFeatures) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_menu_delete_chat)) },
                                onClick = {
                                    topMenuOpen = false
                                    deleteChatConfirm = true
                                },
                            )
                        }
                    }
                }
            },
        )

        // 创建分支提醒条（2026-12-28；2026-12-29 改：临时会话不再提醒）：主推的两类窗口
        // （转正联系人 / 活动群）还没建过分支时显示；与上面「分支进行中」横幅互斥（建了就换横幅）。
        // 点条 / 「去创建」开创建页；末尾 × 先弹窗问永久关闭（WxChat.branchHintDismissed）
        // 还是临时关闭（本次 App 运行期间）。
        if (showBranchHint) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Wx.bg1)
                    .clickable { onOpenStoryBranch(branchKind, branchTargetId) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.wx_branch_hint_bar),
                    fontSize = 12.sp,
                    color = Wx.fg1,
                    modifier = Modifier.weight(1f),
                )
                BranchBannerAction(stringResource(R.string.wx_branch_banner_create)) {
                    onOpenStoryBranch(branchKind, branchTargetId)
                }
                IconClose(
                    tint = Wx.fg1,
                    onDismiss = { branchHintCloseOpen = true },
                )
            }
        }

        // 剧情分支常驻横幅（2026-12-27，对齐正文聊天页的横幅）：未合并分支进行中时，
        // 该主角的私聊 / 群聊从分支创建起的新消息不进正文——点条 / 「查看」/ ⋯ 菜单
        // 「剧情分支进行中」都直接打开那条分支的窗口（不进创建页重复建）；
        // 末尾 × 弹窗问永久关闭（落进分支元数据，正文页同源）或临时关闭（本次 App 运行期间）。
        if (showBranchBanner) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Wx.bg1)
                    .clickable { unmergedBranchId?.let(onOpenBranchWindow) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.wx_branch_menu_in_progress),
                    fontSize = 12.sp,
                    color = Wx.fg1,
                    modifier = Modifier.weight(1f),
                )
                BranchBannerAction(stringResource(R.string.wx_branch_banner_view)) {
                    unmergedBranchId?.let(onOpenBranchWindow)
                }
                IconClose(
                    tint = Wx.fg1,
                    onDismiss = { branchBannerCloseOpen = true },
                )
            }
        }

        // 话题卡浮在消息列表底部（2026-12-28）：行本身透明，胶囊半透明，滚动中的消息
        // 从这行底下透出来、不会被硬裁一条边；列表底部让出整行高度，最后一条能完整滚到行上方。
        // 生成中隐藏：这轮回复落地会换新卡，旧卡挂在那里只会误导；点「停止」中止后恢复未选的。
        val visibleTopics = topicCards.filter { it !in usedTopics }
        val showTopicCards = visibleTopics.isNotEmpty() && input.isBlank() && !selecting && !generating
        Box(Modifier.weight(1f)) {
            val emptySlot = extras.emptyState
            if (shownMessages.isEmpty() && emptySlot != null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { emptySlot() }
            } else LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = if (showTopicCards) 48.dp else 0.dp),
            ) {
                // 只放到「已揭示」为止：未揭示的消息还在文档里，只是还没显示（shownMessages 见上）。
                itemsIndexed(shownMessages, key = { _, msg -> msg.id }) { index, msg ->
                    // A contact's reply is a run of their messages between two of the user's.
                    val prev = shownMessages.getOrNull(index - 1)
                    val next = shownMessages.getOrNull(index + 1)
                    fun theirs(m: WxMessage?) = m != null && m.type != WX_MSG_SYSTEM && m.senderId != WX_ME
                    fun mineMsg(m: WxMessage?) = m != null && m.type != WX_MSG_SYSTEM && m.senderId == WX_ME
                    // ≥5 分钟的间隔把连续的对方消息切成两批回复：正文导入常把新一批续在
                    // 上轮批尾（中间没有用户消息），批尾标签若整段共用首条时间就会显示
                    // 上一轮的旧时间。切开后每批各带自己的时间。
                    fun gapAtLeast(a: WxMessage?, b: WxMessage?) = a != null && b != null &&
                        a.createdAtMillis != 0L && b.createdAtMillis != 0L &&
                        b.createdAtMillis - a.createdAtMillis >= TIME_DIVIDER_GAP_MS
                    val replyStart = theirs(msg) && (!theirs(prev) || gapAtLeast(prev, msg))
                    val replyEnd = theirs(msg) && (!theirs(next) || gapAtLeast(msg, next))
                    // Centered time label: the first message, or a ≥5 min gap since the previous
                    // one — except above a reply, which carries its time below it (a mid-reply
                    // gap starts a new reply batch instead, also labeled below).
                    val showTime = msg.createdAtMillis != 0L && !replyStart &&
                        (prev == null || prev.createdAtMillis == 0L ||
                            msg.createdAtMillis - prev.createdAtMillis >= TIME_DIVIDER_GAP_MS)
                    if (showTime) {
                        Text(
                            WechatTimeFormat.separator(msg.createdAtMillis, nowMillis, locale, yesterday),
                            fontSize = 12.sp,
                            color = Wx.fg2,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        )
                    }
                    // 消息间距：与上一条同一侧 4dp，换侧 12dp。
                    val gap = when {
                        prev == null || prev.type == WX_MSG_SYSTEM -> 6.dp
                        (theirs(prev) && theirs(msg)) || (mineMsg(prev) && mineMsg(msg)) -> 4.dp
                        else -> 12.dp
                    }
                    Box(Modifier.padding(top = if (showTime) 0.dp else gap)) {
                        WechatMessageRow(
                            data = data,
                            chat = chat,
                            message = msg,
                            dataRoot = dataRoot,
                            sessionCharacterId = sessionInfo?.characterId,
                            innerOpen = innerOpenId == msg.id,
                            onToggleInner = {
                                // 展开是把内心接到这条消息下面：展开的是靠后的消息时滚过去，别被裁掉。
                                val opening = innerOpenId != msg.id
                                innerOpenId = if (opening) msg.id else null
                                if (opening) scope.launch {
                                    val index = chat.messages.indexOfFirst { it.id == msg.id }
                                    if (index >= 0) listState.animateScrollToItem(index)
                                }
                            },
                            onMediaClick = { record -> lightboxRecord = record },
                            onRetryMedia = { viewModel.retryMedia(chat.id, msg.id) },
                            onClaimRedpacket = { viewModel.claimRedpacket(chat.id, msg.id) },
                            onPacketDetail = { packetDetailId = msg.id },
                            onCallRecordClick = { record -> record.callId?.let { snapshotCallId = it } },
                            onLocationTap = { target -> handleLocationTap(target) },
                            onAnswerTransfer = { accept -> viewModel.answerTransfer(chat.id, msg.id, accept) },
                            onJumpToQuote = { quoteText, quoteSenderName -> jumpToQuote(msg, quoteText, quoteSenderName) },
                            onAvatarTap = { target ->
                                val override = extras.onAvatarTap
                                if (override != null) {
                                    override(target)
                                } else {
                                    // 点联系人头像进资料页（私聊/群聊共用；群聊进该成员资料页）。
                                    val id = target.senderId.takeIf { it.isNotBlank() && it != WX_ME }
                                        ?: if (chat.type == WX_CHAT_SINGLE) chat.contactId else null
                                    if (id != null && data.contact(id) != null) onOpenProfile(id)
                                }
                            },
                            menuOpen = menuForId == msg.id,
                            onOpenMenu = { menuForId = msg.id },
                            onDismissMenu = { menuForId = null },
                            onQuote = {
                                menuForId = null
                                quotingId = msg.id
                            },
                            onEdit = {
                                menuForId = null
                                editingId = msg.id
                            },
                            onDelete = {
                                menuForId = null
                                deletingId = msg.id
                            },
                            // 引用回复两种会话都开（临时会话由打招呼发送链路落引用消息）。
                            quoteEnabled = true,
                            selecting = selecting,
                            selected = msg.id in selectedIds,
                            onToggleSelect = {
                                if (msg.id in selectedIds) selectedIds.remove(msg.id) else selectedIds.add(msg.id)
                            },
                            onEnterSelecting = {
                                menuForId = null
                                selecting = true
                                selectedIds.add(msg.id)
                            },
                        )
                    }
                    if (replyEnd) {
                        // Every reply says when it came in — year, month, day, hour and minute.
                        // `first` walks back to the head of THIS batch: a ≥5 min gap ends it
                        // (matches replyStart above), so an appended later batch keeps its own time.
                        var first = index
                        while (first > 0 && theirs(shownMessages.getOrNull(first - 1)) &&
                            !gapAtLeast(shownMessages.getOrNull(first - 1), shownMessages[first])
                        ) first--
                        Text(
                            formatPhoneClock(shownMessages[first].createdAtMillis),
                            fontSize = 12.sp,
                            color = Wx.fg2,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 56.dp, top = 2.dp),
                        )
                    }
                }
                if (generating) {
                    // 微信式「输入中」：对方侧头像 + 气泡里的三个跳动小点，替代居中小字。
                    item(key = "typing") { WechatTypingRow(data = data, chat = chat) }
                }
            }
            // 窗口内的报错条：聊天窗口是盖在微信页根 Scaffold 之上的推入层，根层的
            // snackbar 在窗口里看不见（发红包被拦、金额拆不开等报错画了却「没反应」）。
            // 显示在消息区底部、输入栏上方；点任意处关闭。
            SnackbarHost(
                windowSnackbar,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
            ) { data ->
                Snackbar(data, modifier = Modifier.clickable { data.dismiss() })
            }
            if (showTopicCards) {
                ChatTopicCardsRow(
                    cards = visibleTopics,
                    onPick = { picked ->
                        viewModel.setDraft(chat.id, picked)
                        usedTopics = usedTopics + picked
                    },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        // 「AI 代写」中：与「待回复」条同位的忙碌条（按钮位是转圈，无可点动作）；转圈旁同样计时。
        if (chat.id in composingChats) {
            var composeSec by remember(chat.id) { mutableIntStateOf(0) }
            LaunchedEffect(chat.id in composingChats) {
                composeSec = 0
                while (true) {
                    delay(1000)
                    composeSec++
                }
            }
            WxNoticeBar(
                text = stringResource(R.string.wx_compose_running),
                busy = true,
                busyNote = stringResource(R.string.wx_typing_elapsed, composeSec),
                compact = true,
            )
        }
        // What the user sent since the last reply waits here until they ask for one (or the
        // story answers it): sending does not request anything by itself. Unsynced there is
        // nothing to answer with — the bar and its button stay hidden. ([pendingCount] itself
        // is computed above, where the auto-scroll effect keys on it.)
        val frozenSec = replyDurations[chat.id]
        if (pendingCount > 0 && synced) {
            // 生成中：文字换「对方正在输入…」、按钮位换转圈——点没点上，一眼可见，也无法再点。
            // 转圈旁每秒 +1 的计时：一眼看出这轮请求跑了多久。秒数锚在 ViewModel 记下的
            // 开始时间上：退出窗口再进来接着走，不从 0 重数。
            val busySince = viewModel.busySince(chat.id)
            var elapsedSec by remember(chat.id, busySince) { mutableIntStateOf(1) }
            LaunchedEffect(generating, busySince) {
                if (generating) {
                    while (true) {
                        elapsedSec = ((android.os.SystemClock.elapsedRealtime() - busySince) / 1000L)
                            .toInt().coerceAtLeast(1)
                        delay(1000)
                    }
                }
            }
            WxNoticeBar(
                text = if (generating) {
                    stringResource(R.string.wx_typing_indicator)
                } else {
                    stringResource(R.string.wx_pending_bar, pendingCount)
                },
                actionText = if (!generating && !extras.autoReply) stringResource(R.string.wx_generate_reply) else null,
                onAction = if (!generating && !extras.autoReply) {
                    extras.generateReply ?: ({ viewModel.generateReply(chat.id) })
                } else null,
                busy = generating,
                busyNote = if (generating) stringResource(R.string.wx_typing_elapsed, elapsedSec) else null,
                // 生成中可「停止」：卡住的网络请求当场中止，busy 解除后可重新点生成。
                busyCancelText = if (generating) stringResource(R.string.wx_stop) else null,
                onCancel = if (generating) ({ viewModel.cancelReply(chat.id) }) else null,
                compact = true,
            )
        } else if (frozenSec != null && synced && !wxSettings.autoHideReplyTimer) {
            // 定格耗时条（⋯ 菜单开关关着才有）：回复落地后不收起，定格显示这轮总耗时，
            // 用户在窗口里的第一次触碰碰掉——监听在根 Column 的 pointerInput 上。
            WxNoticeBar(
                text = stringResource(R.string.wx_reply_done_elapsed, frozenSec),
                compact = true,
            )
        }
        // Answering with a quote: the message being answered sits above the input until it is
        // sent or dropped. 引用回复两种会话都开（临时会话不再绑联系人身份）。
        messageById(quotingId)?.takeIf { !selecting }?.let { target ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Wx.bg1)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.wx_quote_bar, senderDisplayName(data, chat, target), quotedExcerpt(context, target)),
                    fontSize = 12.sp,
                    color = Wx.fg1,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { quotingId = null }) {
                    WxIcon(WxIcClose, contentDescription = stringResource(R.string.wx_cancel), tint = Wx.fg1)
                }
            }
        }
        extras.aboveInput?.invoke(this)
        if (selecting) {
            // 多选模式：输入条换成「删除」操作条，0 项置灰。
            Box(Modifier.fillMaxWidth().background(Wx.bg1)) {
                WxPrimaryButton(
                    stringResource(R.string.wx_msg_delete),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    enabled = selectedIds.isNotEmpty(),
                    destructive = true,
                ) { multiDeleteConfirm = true }
            }
        } else WxInputBar(
            value = input,
            onValueChange = { viewModel.setDraft(chat.id, it) },
            enabled = synced && extras.inputEnabled,
            placeholder = stringResource(
                when {
                    !synced -> R.string.wx_time_input_disabled
                    !extras.inputEnabled -> R.string.wx_hi_input_disabled
                    else -> R.string.wx_input_hint
                },
            ),
            sendLabel = stringResource(R.string.wx_send),
            onSend = {
                if (callInThisChat) {
                    // 草稿不清：挂断后还能接着发。
                    viewModel.reportError(context.getString(R.string.wx_call_chat_locked))
                } else {
                    val quoteTarget = messageById(quotingId)
                    val send = extras.sendText
                    if (send != null) {
                        send(input, quoteTarget)
                    } else {
                        viewModel.sendMessage(chat.id, input, quoteTarget, quoteTarget?.let { quotedExcerpt(context, it) }.orEmpty())
                    }
                    viewModel.setDraft(chat.id, "")
                    quotingId = null
                }
            },
            // 语音按钮：「我」也能发语音条——弹窗输入这段语音说的话，点开只看文字（没有可设置的音色）。
            onVoiceTap = { voiceComposeOpen = true },
            plusContent = if (extras.plusPanel) ({ close ->
                // 正版的「＋」宫格图标全是单色黑（彩色只出现在红包页等二级页面里）。
                // 重新生成只在末尾是一轮 AI 回复时才有：最后一条是用户自己发的（待回复），
                // 待回复条上的「生成回复」就是那个动作，不重复放。
                val lastReplyIds = remember(chat.messages) { WechatPromptKit.lastReplyIds(chat) }
                WxPlusPanel(
                    listOfNotNull(
                        WxPlusItem(
                            stringResource(R.string.wx_plus_redpacket), WxIcRedpacket, Wx.fg0,
                        ) { redpacketOpen = true },
                        WxPlusItem(
                            stringResource(R.string.wx_plus_transfer), WxIcTransfer, Wx.fg0,
                        ) { transferOpen = true },
                        // 位置（2026-12-29）：从已规划地点里选一个发给对方（分享，不动「我」的
                        // 位置）；对方 / 我发的位置气泡都能点回微信地图。
                        WxPlusItem(
                            stringResource(R.string.wx_plus_location), WxIcLocation, Wx.fg0,
                        ) {
                            close()
                            locationPickOpen = true
                        },
                        // 视频通话入口（§1.1）：仅私聊 + SINGLE 槽当前档位为生图版；群聊不加。
                        // 先弹开场白对话框：填了第一句由「我」先开口，留空则对方先开口。
                        (if (viewModel.videoCallAvailable(chat)) {
                            WxPlusItem(stringResource(R.string.wx_plus_video_call), WxIcCall, Wx.fg0) {
                                close()
                                callOpenDialog = true
                            }
                        } else null),
                        WxPlusItem(
                            stringResource(R.string.wx_plus_ai_compose), WxIcSparkle, Wx.fg0,
                        ) { composeOpen = true },
                        if (extras.regenerate) {
                            lastReplyIds.takeIf { it.isNotEmpty() }?.let {
                                WxPlusItem(stringResource(R.string.wx_plus_regenerate), WxIcRefresh, Wx.fg0) {
                                    close()
                                    extras.regenerateReply?.invoke(it) ?: viewModel.regenerateReply(chat.id, it)
                                }
                            }
                        } else null,
                    )
                )
            }) else null,
            onInputFocus = {
                inputFocused = true
                // 滑在前面的消息时点输入框：带动画滚回最后一条，不要瞬跳。
                if (listState.canScrollForward) {
                    val count = minOf(revealed, chat.messages.size)
                    scope.launch { listState.animateScrollToItem(if (generating) count else count - 1) }
                }
            },
        )
    }

    // 视频通话覆盖层（§3.4）：挂在窗口页内，与主 Column 同层（同一父 Box 里后组合的盖在上面）。
    if (dialingChatId == chat.id) {
        WechatVideoCallPage(
            state = VideoCallPageState.Dialing(chat.contactId),
            data = data,
            chat = chat,
            dataRoot = dataRoot,
            onOpenProfile = onOpenProfile,
            onCancel = { viewModel.cancelDial() },
        )
    }
    // 通话中/最小化浮层不在这里：已上移到 WechatScreen 根层（离开聊天窗口不挂断）。
    // 快照回看（§1.6）：点私聊里的「通话时长 mm:ss」记录行进入。
    snapshotCallId?.let { id ->
        data.videoCalls.firstOrNull { it.id == id }?.let { call ->
            WechatVideoCallPage(
                state = VideoCallPageState.Snapshot(call),
                data = data,
                chat = chat,
                dataRoot = dataRoot,
                onOpenProfile = onOpenProfile,
                onClose = { snapshotCallId = null },
            )
        }
    }

    // 联系人资料页是屏幕级推入层（WechatScreen 根层挂载，盖在窗口上）：⋯ 菜单走 onOpenProfile。

    if (groupInfo) {
        GroupEditDialog(
            initial = chat,
            data = data,
            onDismiss = { groupInfo = false },
            onSave = { viewModel.saveGroup(it); groupInfo = false },
            onDelete = {
                groupInfo = false
                viewModel.deleteChat(chat.id)
                onBack()
            },
        )
    }
    if (contextInfoOpen) {
        WxContextInfoDialog(
            title = stringResource(R.string.wx_ctxinfo_title_chat),
            subtitle = data.chatDisplayName(chat).ifBlank { stringResource(R.string.wx_chat_unnamed) },
            sections = wxChatContextInfoSections(data, wxSettings, chat),
            onDismiss = { contextInfoOpen = false },
        )
    }
    if (deleteChatConfirm) {
        WxDialog(
            onDismiss = { deleteChatConfirm = false },
            text = stringResource(R.string.wx_delete_chat_confirm, data.chatDisplayName(chat).ifBlank { stringResource(R.string.wx_chat_unnamed) }),
            confirmText = stringResource(R.string.wx_delete),
            onConfirm = {
                deleteChatConfirm = false
                viewModel.deleteChat(chat.id)
                onBack()
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }

    // 分支提醒条 ×：永久关闭 = 落库不再提醒（仍可从 ⋯「开启剧情分支」进入）；
    // 临时关闭 = 只记本次 App 运行期间，重启恢复；取消 = 点弹窗外 / 返回。
    if (branchHintCloseOpen) {
        WxDialog(
            onDismiss = { branchHintCloseOpen = false },
            title = stringResource(R.string.wx_branch_hint_close_title),
            text = stringResource(R.string.wx_branch_hint_close_text),
            confirmText = stringResource(R.string.wx_branch_close_forever),
            onConfirm = {
                branchHintCloseOpen = false
                viewModel.setBranchHintDismissed(chat.id)
            },
            dismissText = stringResource(R.string.wx_branch_close_temp),
            onDismissConfirm = {
                branchHintCloseOpen = false
                viewModel.tempDismissBranchHint(chat.id)
            },
        )
    }
    // 进行中横幅 ×：永久关闭 = 该分支横幅不再显示（⋯ 菜单仍可进入）；
    // 临时关闭 = 本次 App 运行期间不再显示。
    if (branchBannerCloseOpen) {
        WxDialog(
            onDismiss = { branchBannerCloseOpen = false },
            title = stringResource(R.string.wx_branch_banner_close_title),
            text = stringResource(R.string.wx_branch_banner_close_text),
            confirmText = stringResource(R.string.wx_branch_close_forever),
            onConfirm = {
                branchBannerCloseOpen = false
                val branchId = unmergedBranchId
                if (branchId != null) {
                    scope.launch {
                        runCatching { dismissWechatBranchBanner(graph.dataStore, branchId) }
                        graph.wechatBranchRevision.value += 1
                    }
                }
            },
            dismissText = stringResource(R.string.wx_branch_close_temp),
            onDismissConfirm = {
                branchBannerCloseOpen = false
                unmergedBranchId?.let(viewModel::tempDismissBranchBanner)
            },
        )
    }

    // TTS 情绪快捷调节：与设置页同一个五档滑块，改完立刻落档（下一次合成按新情绪，缓存按
    // 情绪区分）。私聊读写联系人档（ttsEmotion，null=跟随全局，动了即成联系人独立值，与
    // 联系人资料页是同一份）；群聊没有联系人档，维持读写 App 全局值。
    // 位置气泡点击的两类提示（2026-12-29）：地图未生成 → 先去生成；待规划 → 去地图规划
    // （⋯ 菜单「规划新地点」）。两个确认位都是「去地图」：裸开聊天窗上的地图层（会自动生成）。
    if (locationMapMissingOpen) {
        WxDialog(
            onDismiss = { locationMapMissingOpen = false },
            title = stringResource(R.string.wx_location_jump_missing_title),
            text = stringResource(R.string.wx_location_jump_missing_text),
            confirmText = stringResource(R.string.wx_location_jump_go_map),
            onConfirm = {
                locationMapMissingOpen = false
                onOpenChatMap()
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    if (locationUnplannedOpen != null) {
        WxDialog(
            onDismiss = { locationUnplannedOpen = null },
            title = stringResource(R.string.wx_location_jump_unplanned_title),
            text = stringResource(R.string.wx_location_jump_unplanned_text, locationUnplannedOpen.orEmpty()),
            confirmText = stringResource(R.string.wx_location_jump_go_map),
            onConfirm = {
                locationUnplannedOpen = null
                onOpenChatMap()
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    // ＋面板「位置」（2026-12-29）：已规划本地地点列表，点一条即发送（落 [定位] 消息，
    // 只分享、不动「我」的位置）。列表空 = 图上还没有已规划地点，提示先去地图生成 / 规划。
    if (locationPickOpen) {
        val pickable = data.map?.places.orEmpty()
            .filter { it.region.isBlank() && it.planned && it.name.isNotBlank() }
        WxDialog(
            onDismiss = { locationPickOpen = false },
            title = stringResource(R.string.wx_location_pick_title),
            content = {
                if (pickable.isEmpty()) {
                    Text(
                        stringResource(R.string.wx_location_pick_empty),
                        fontSize = 14.sp,
                        color = Wx.fg1,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    Column {
                        for (place in pickable) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        locationPickOpen = false
                                        viewModel.sendLocationMessage(chat.id, place)
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WxIcon(WxIcLocation, contentDescription = null, tint = Wx.brand, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(place.name, fontSize = 15.sp, color = Wx.fg0)
                                    if (place.description.isNotBlank()) {
                                        Text(
                                            place.description,
                                            fontSize = 12.sp,
                                            color = Wx.fg1,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmText = stringResource(R.string.wx_cancel),
            onConfirm = { locationPickOpen = false },
        )
    }

    // TTS 情绪快捷调节：与设置页同一个五档滑块，改完立刻落档（下一次合成按新情绪，缓存按
    // 情绪区分）。私聊读写联系人档（ttsEmotion，null=跟随全局，动了即成联系人独立值，与
    // 联系人资料页是同一份）；群聊没有联系人档，维持读写 App 全局值。
    if (ttsEmotionOpen && viewModel.canConfigureVoice()) {
        val menuContact = if (chat.type == WX_CHAT_SINGLE) data.contact(chat.contactId) else null
        WxDialog(
            onDismiss = { ttsEmotionOpen = false },
            title = stringResource(R.string.tts_emotion_header),
            text = stringResource(R.string.tts_emotion_desc),
            confirmText = stringResource(R.string.wx_ok),
            onConfirm = { ttsEmotionOpen = false },
            content = {
                TtsEmotionSlider(
                    emotion = menuContact?.ttsEmotion ?: ttsSettings.emotion,
                    onEmotionChange = { next ->
                        if (menuContact != null) {
                            viewModel.updateContact(menuContact.id) { it.copy(ttsEmotion = next) }
                        } else {
                            if (viewModel.canConfigureVoice()) graph.ttsRuntime.update { it.copy(emotion = next) }
                        }
                    },
                    activeColor = Wx.brand,
                    inactiveColor = Wx.fg1,
                    modifier = Modifier.padding(top = 12.dp),
                )
            },
        )
    }

    // VoxCPM2 语音参数快捷调节：只给滑块（不带说明长文），滑块自带当前值、默认角标与风险
    // 提示。私聊读写联系人档（ttsCfg / ttsTimesteps，与资料页同一份）；群聊维持全局。
    if (ttsVoiceParamsOpen && viewModel.canConfigureVoice()) {
        val menuContact = if (chat.type == WX_CHAT_SINGLE) data.contact(chat.contactId) else null
        WxDialog(
            onDismiss = { ttsVoiceParamsOpen = false },
            title = stringResource(R.string.wx_menu_tts_voice_params),
            confirmText = stringResource(R.string.wx_ok),
            onConfirm = { ttsVoiceParamsOpen = false },
            content = {
                TtsVoxCpm2Sliders(
                    cfgValue = menuContact?.ttsCfg ?: ttsSettings.cfgValue,
                    timesteps = menuContact?.ttsTimesteps ?: ttsSettings.inferenceTimesteps,
                    onCfgChange = { next ->
                        if (menuContact != null) {
                            viewModel.updateContact(menuContact.id) { it.copy(ttsCfg = next) }
                        } else {
                            if (viewModel.canConfigureVoice()) graph.ttsRuntime.update { it.copy(cfgValue = next) }
                        }
                    },
                    onTimestepsChange = { next ->
                        if (menuContact != null) {
                            viewModel.updateContact(menuContact.id) { it.copy(ttsTimesteps = next) }
                        } else {
                            if (viewModel.canConfigureVoice()) graph.ttsRuntime.update { it.copy(inferenceTimesteps = next) }
                        }
                    },
                    activeColor = Wx.brand,
                    inactiveColor = Wx.fg1,
                    modifier = Modifier.padding(top = 12.dp),
                )
            },
        )
    }

    // 群拼手气红包的领取详情：谁抢到了、各抢到多少，手气最佳标星；我的结果（抢到 / 手慢了）在最上面。
    packetDetailId?.let { pid ->
        chat.messages.firstOrNull { it.id == pid }?.let { packet ->
            val best = packet.claims.maxOfOrNull { it.cents } ?: 0L
            val myClaim = packet.claims.firstOrNull { it.contactId == WX_ME }
            val header = when {
                packet.senderId == WX_ME -> null
                myClaim != null -> stringResource(R.string.wx_redpacket_your_amount, WechatWalletOps.amountText(myClaim.cents))
                packet.shares.isNotEmpty() && packet.actionState == WX_ACTION_CLAIMED ->
                    stringResource(R.string.wx_redpacket_missed)
                else -> null
            }
            WxDialog(
                onDismiss = { packetDetailId = null },
                title = stringResource(R.string.wx_redpacket_detail_title),
                confirmText = stringResource(R.string.wx_ok),
                content = {
                    Column {
                        header?.let {
                            Text(it, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Wx.fg0)
                            Spacer(Modifier.height(10.dp))
                        }
                        if (packet.claims.isEmpty()) {
                            Text(stringResource(R.string.wx_redpacket_nobody), fontSize = 14.sp, color = Wx.fg1)
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                packet.claims.forEach { claim ->
                                    val name = claim.contactId.takeIf { it.isNotBlank() }
                                        ?.let { data.contact(it)?.displayName() } ?: claim.name
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(
                                            name + if (claim.cents == best) stringResource(R.string.wx_redpacket_best) else "",
                                            fontSize = 14.sp, color = Wx.fg0,
                                        )
                                        Text(
                                            stringResource(R.string.wx_redpacket_claim_amount, WechatWalletOps.amountText(claim.cents)),
                                            fontSize = 14.sp, color = Wx.fg1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            )
        }
    }

    // 「＋」面板的三个对话框。钱包已初始化时显示当前零钱（手发金额不足会在 VM 里拦截）。
    if (redpacketOpen) {
        val defaultNote = stringResource(R.string.wx_redpacket_note_default)
        var amount by rememberSaveable { mutableStateOf("") }
        var note by rememberSaveable { mutableStateOf(defaultNote) }
        // 群聊红包 = 拼手气：份数自己定，可以少于群人数，抢不到是常态（同正版）。
        val memberCount = remember(chat.id) { chat.memberIds.size }
        var countText by rememberSaveable { mutableStateOf("1") }
        val count = (countText.toIntOrNull() ?: 1).coerceIn(1, memberCount.coerceAtLeast(1))
        WxDialog(
            onDismiss = { redpacketOpen = false },
            title = stringResource(R.string.wx_redpacket_send_title),
            content = {
                Column {
                    WxTextField(
                        amount, { amount = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = stringResource(R.string.wx_redpacket_amount_hint),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    if (chat.type == WX_CHAT_GROUP) {
                        Spacer(Modifier.height(10.dp))
                        WxTextField(
                            countText, { countText = it.filter { ch -> ch.isDigit() } },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = stringResource(R.string.wx_redpacket_count_hint, memberCount),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    WxTextField(note, { note = it }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    BalanceHint(data)
                }
            },
            confirmText = stringResource(R.string.wx_redpacket_send),
            onConfirm = {
                viewModel.sendRedpacket(chat.id, amount, note, count)
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    if (transferOpen) {
        var amount by rememberSaveable { mutableStateOf("") }
        var note by rememberSaveable { mutableStateOf("") }
        var recipientId by rememberSaveable { mutableStateOf("") }
        var pickingRecipient by rememberSaveable { mutableStateOf(false) }
        // 群聊要选收款人（单聊默认转给对方，targetName 留空）。
        val members = remember(chat.id, data) {
            if (chat.type == WX_CHAT_GROUP) {
                chat.memberIds.mapNotNull { data.groupMember(it) }.filter { it.id != WX_ME }
            } else {
                emptyList()
            }
        }
        val recipient = members.firstOrNull { it.id == recipientId }
        if (pickingRecipient) {
            WxActionSheet(
                onDismiss = { pickingRecipient = false },
                items = members.map { WxActionSheetItem(label = it.displayName()) },
                cancelText = stringResource(R.string.wx_cancel),
                onSelectItem = { index ->
                    recipientId = members.getOrNull(index)?.id.orEmpty()
                    pickingRecipient = false
                },
            )
        }
        WxDialog(
            onDismiss = { transferOpen = false },
            title = stringResource(R.string.wx_transfer_send_title),
            content = {
                Column {
                    if (chat.type == WX_CHAT_GROUP) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Wx.bg1, RoundedCornerShape(4.dp))
                                .clickable { pickingRecipient = true }
                                .padding(horizontal = 10.dp, vertical = 12.dp),
                        ) {
                            Text(
                                recipient?.displayName()
                                    ?: stringResource(R.string.wx_transfer_pick_recipient),
                                fontSize = 17.sp,
                                color = if (recipient == null) Wx.fg2 else Wx.fg0,
                                modifier = Modifier.weight(1f),
                            )
                            Text("›", fontSize = 17.sp, color = Wx.fg2)
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    WxTextField(
                        amount, { amount = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = stringResource(R.string.wx_transfer_amount_hint),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    Spacer(Modifier.height(10.dp))
                    WxTextField(
                        note, { note = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = stringResource(R.string.wx_transfer_note_hint),
                        singleLine = true,
                    )
                    BalanceHint(data)
                }
            },
            confirmText = stringResource(R.string.wx_transfer_send),
            confirmEnabled = amount.isNotBlank() && (chat.type != WX_CHAT_GROUP || recipientId.isNotBlank()),
            onConfirm = { viewModel.sendTransfer(chat.id, amount, note, recipient?.displayName().orEmpty()) },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    if (composeOpen) {
        var instruction by rememberSaveable { mutableStateOf("") }
        WxDialog(
            onDismiss = { composeOpen = false },
            title = stringResource(R.string.wx_compose_title),
            content = {
                Column {
                    WxTextField(
                        instruction, { instruction = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = stringResource(R.string.wx_compose_hint),
                        minLines = 4,
                        maxLines = 8,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.wx_compose_note),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = Wx.fg2,
                    )
                }
            },
            confirmText = stringResource(R.string.wx_compose_run),
            confirmEnabled = instruction.isNotBlank(),
            onConfirm = { viewModel.composeForMe(chat.id, instruction) },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    if (voiceComposeOpen) {
        var voiceText by rememberSaveable(chat.id) { mutableStateOf("") }
        WxDialog(
            onDismiss = { voiceComposeOpen = false },
            title = stringResource(R.string.wx_voice_compose_title),
            text = stringResource(R.string.wx_voice_compose_hint),
            content = {
                Column {
                    WxTextField(
                        voiceText, { voiceText = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = stringResource(R.string.wx_voice_compose_placeholder),
                        minLines = 3,
                        maxLines = 8,
                    )
                    if (voiceText.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            // 时长按字数估（与联系人的语音条同一口径），对话框里先告诉用户会显示成多长。
                            stringResource(
                                R.string.wx_voice_compose_duration,
                                WechatReplyAssembler.voiceDurationSec(voiceText.trim()),
                            ),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = Wx.fg2,
                        )
                    }
                }
            },
            confirmText = stringResource(R.string.wx_send),
            confirmEnabled = voiceText.isNotBlank() && synced && !callInThisChat && extras.inputEnabled,
            onConfirm = {
                val send = extras.sendVoice
                if (send != null) send(voiceText.trim()) else viewModel.sendVoiceMessage(chat.id, voiceText)
                voiceComposeOpen = false
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    if (callOpenDialog) {
        var openingLine by rememberSaveable(chat.id) { mutableStateOf("") }
        WxDialog(
            onDismiss = { callOpenDialog = false },
            title = stringResource(R.string.wx_call_open_title),
            text = stringResource(R.string.wx_call_open_hint),
            content = {
                WxTextField(
                    openingLine, { openingLine = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = stringResource(R.string.wx_call_open_placeholder),
                    minLines = 2,
                    maxLines = 5,
                )
            },
            // 留空 = 直接拨打（接通后对方先开口，和以前一样）；填了第一句 = 由「我」先开口。
            dismissText = stringResource(R.string.wx_cancel),
            middleText = stringResource(R.string.wx_call_open_direct),
            onMiddle = {
                callOpenDialog = false
                viewModel.startVideoCall(chat.id)
            },
            confirmText = stringResource(R.string.wx_call_open_with_text),
            confirmEnabled = openingLine.isNotBlank(),
            onConfirm = { viewModel.startVideoCall(chat.id, openingLine) },
        )
    }

    // What the message menu started: the edit dialog, or the delete confirmation. Resolved from
    // the id against the current document, so a stale id (message already gone) shows nothing.
    messageById(editingId)?.let { target ->
        var text by remember(target.id) { mutableStateOf(target.text) }
        // 文本 / 语音消息多一个选填的内心栏：填什么存什么，清空即删掉内心。
        var inner by remember(target.id) { mutableStateOf(target.inner) }
        WxDialog(
            onDismiss = { editingId = null },
            title = stringResource(R.string.wx_msg_edit_title),
            content = {
                androidx.compose.foundation.layout.Column {
                    WxTextField(
                        text, { text = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2, maxLines = 6,
                    )
                    if (target.type == WX_MSG_TEXT || target.type == WX_MSG_VOICE) {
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
                viewModel.editMessage(
                    chat.id, target.id, text,
                    if (target.type == WX_MSG_TEXT || target.type == WX_MSG_VOICE) inner else null,
                )
                editingId = null
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    messageById(deletingId)?.let { target ->
        WxDialog(
            onDismiss = { deletingId = null },
            text = stringResource(R.string.wx_msg_delete_confirm),
            confirmText = stringResource(R.string.wx_msg_delete),
            onConfirm = {
                viewModel.deleteMessage(chat.id, target.id)
                deletingId = null
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }

    if (multiDeleteConfirm) {
        WxDialog(
            onDismiss = { multiDeleteConfirm = false },
            text = stringResource(R.string.wx_multi_delete_confirm, selectedIds.size),
            confirmText = stringResource(R.string.wx_msg_delete),
            onConfirm = {
                // 逐条走 deleteMessage：导入来的消息同步从 storyImports 记录里移除，不会导回。
                selectedIds.forEach { viewModel.deleteMessage(chat.id, it) }
                multiDeleteConfirm = false
                exitSelecting()
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }

    lightboxRecord?.let { record ->
        app.tellev.feature.chat.MediaLightbox(
            record = record,
            dataRoot = dataRoot,
            defaultSound = false,
            onDismiss = { lightboxRecord = null },
        )
    }
}

/** The shared clock as the window header shows it: 年-月-日 时:分. */
internal fun formatPhoneClock(millis: Long): String =
    app.tellev.core.wechat.WechatTimeFormat.fmt(millis, "u-MM-dd HH:mm")

/** The chat window header's clock, with the weekday computed from the same millis: 2026-12-28 15:30 周一. */
internal fun formatPhoneClockWithWeekday(millis: Long): String =
    app.tellev.core.wechat.WechatTimeFormat.phoneClockWithWeekday(millis)

/**
 * Takes a long-press — no ripple, taps still go to the bubble's own controls.
 * 气泡内的 clickable（点图、点语音、展开内心，enabled = false 也一样）在 Main pass 先拿到 down/up 并
 * 消费掉，外层的 combinedClickable 等不到未消费的 down，所以手写检测：down 照收，超时靠 withTimeoutOrNull
 * 计时——手指不动时 Press 与 Release 之间没有任何事件，按「事件到达」计时的写法永远不会触发；
 * 等待期间列表滚动接管（move 被消费）即取消；长按触发后吃掉剩余的 up，气泡内不再当成一次点击。
 */
private fun Modifier.messageLongPress(onLongPress: (androidx.compose.ui.geometry.Offset) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // Final pass：气泡内 clickable 和列表滚动在这一轮有没有接管，这时都已见分晓。
        // null = 等到超时，是长按；非 null = 已抬起或被滚动接管。
        val timedOut = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (event.type == PointerEventType.Release) break
                // Press 在 Final pass 会再派发一次且已被气泡内 clickable 消费，不算接管。
                if (event.type != PointerEventType.Press && change.isConsumed) break // 列表滚动接管了这次手势
            }
        } == null
        if (!timedOut) return@awaitEachGesture
        down.consume()
        onLongPress(down.position)
        // 长按已开菜单：这次手势剩下的事件（尤其 up）在 Initial pass 先吃掉，气泡内的
        // clickable 就不会再把它当成一次点击。
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach { it.consume() }
            if (event.changes.all { !it.pressed }) break
        }
    }
}

/** How a message without text (a picture, a transfer…) is cited: its kind or its place. */
private fun quotedExcerpt(context: android.content.Context, message: WxMessage): String = when (message.type) {
    WX_MSG_IMAGE -> context.getString(R.string.wx_preview_image)
    WX_MSG_VIDEO -> context.getString(R.string.wx_preview_video)
    WX_MSG_VOICE -> message.text.ifBlank { context.getString(R.string.wx_preview_voice) }
    WX_MSG_REDPACKET -> message.note.ifBlank { context.getString(R.string.wx_preview_redpacket) }
    WX_MSG_TRANSFER -> message.note.ifBlank { context.getString(R.string.wx_preview_transfer) }
    WX_MSG_LOCATION -> listOf(message.targetName, message.note).filter { it.isNotBlank() }.joinToString(" ")
    else -> message.text
}

/** 红包 / 转账对话框底部的一行零钱提示：未初始化提示先去建账（发送会被拦），已初始化显示当前余额。 */
@Composable
private fun BalanceHint(data: WechatData) {
    Spacer(Modifier.height(10.dp))
    Text(
        if (data.wallet == null) {
            stringResource(R.string.wx_wallet_not_initialized)
        } else {
            stringResource(
                R.string.wx_wallet_balance_short,
                WechatWalletOps.format(WechatWalletOps.balanceCents(data) ?: 0L),
            )
        },
        fontSize = 12.sp,
        color = Wx.fg2,
    )
}

@Composable
private fun WechatMessageRow(
    data: WechatData,
    chat: WxChat,
    message: WxMessage,
    dataRoot: File,
    sessionCharacterId: String?,
    /** 内心描写展开与否，及点气泡切换（文本 / 语音气泡带内心时生效）。 */
    innerOpen: Boolean = false,
    onToggleInner: () -> Unit = {},
    onMediaClick: (MediaRecord) -> Unit,
    onRetryMedia: () -> Unit,
    onClaimRedpacket: () -> Unit,
    /** 点我发的群拼手气红包：打开领取详情。 */
    onPacketDetail: (WxMessage) -> Unit = {},
    /** 点带 callId 的通话记录行（「通话时长 mm:ss」）：打开快照页。 */
    onCallRecordClick: (WxMessage) -> Unit = {},
    /** 点位置气泡（2026-12-29）：解析后跳微信地图（或弹未生成 / 待规划提示）。 */
    onLocationTap: (WxMessage) -> Unit = {},
    onAnswerTransfer: (accept: Boolean) -> Unit,
    onJumpToQuote: (quoteText: String, quoteSenderName: String) -> Unit,
    onAvatarTap: (WxMessage) -> Unit = {},
    menuOpen: Boolean,
    onOpenMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onQuote: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    selecting: Boolean = false,
    selected: Boolean = false,
    /** 引用只对能接收 `[引用]` 的会话开放（陌生人默认关）。 */
    quoteEnabled: Boolean = true,
    onToggleSelect: () -> Unit = {},
    onEnterSelecting: () -> Unit = {},
) {
    when (message.type) {
        // 带 callId 的系统记录（通话时长）可点开快照：做成带图标和「查看通话 ›」的卡片，
        // 一眼看出能点；未接来电等不带 callId，仍是不可点的灰字。
        WX_MSG_SYSTEM -> if (message.callId != null) {
            WxCallRecordNotice(text = message.text, onClick = { onCallRecordClick(message) })
        } else {
            WxSystemNotice(message.text)
        }
        else -> {
            val mine = message.senderId == WX_ME
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
            ) {
                // 多选时勾选框在头像的对侧：自己的在气泡左，对方的在气泡右。
                if (mine && selecting) {
                    WxSelectCircle(selected = selected)
                    Spacer(Modifier.width(10.dp))
                }
                if (!mine) {
                    // 点联系人头像进资料页（私聊/群聊一致）。
                    Box(
                        Modifier.clickable(
                            enabled = !selecting && message.senderId != WX_ME && message.senderId.isNotBlank(),
                        ) { onAvatarTap(message) },
                    ) {
                        WxMessageAvatar(data, chat, message)
                    }
                    Spacer(Modifier.width(8.dp))
                }
                // 气泡所在列的 bounds 与长按按压点（窗口坐标），菜单贴着手指按压点显示。
                var columnBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
                var menuAnchor by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
                val pressRadiusPx = with(androidx.compose.ui.platform.LocalDensity.current) { 24.dp.toPx() }
                Column(
                    modifier = Modifier
                        .onGloballyPositioned { columnBounds = it.boundsInRoot() }
                        .then(
                            if (selecting) Modifier.clickable { onToggleSelect() }
                            else Modifier.messageLongPress { press ->
                                val bounds = columnBounds
                                val x = (bounds?.left ?: 0f) + press.x
                                val y = (bounds?.top ?: 0f) + press.y
                                menuAnchor = androidx.compose.ui.geometry.Rect(
                                    left = x - pressRadiusPx, top = y,
                                    right = x + pressRadiusPx, bottom = y,
                                )
                                onOpenMenu()
                            }
                        ),
                    horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
                ) {
                    // Group chat shows the sender nickname above the bubble.
                    if (chat.type == WX_CHAT_GROUP && !mine) {
                        Text(
                            senderDisplayName(data, chat, message),
                            fontSize = 12.sp,
                            color = Wx.fg1,
                        )
                    }
                    Box {
                        when (message.type) {
                            WX_MSG_IMAGE, WX_MSG_VIDEO -> WechatMediaBubble(message, dataRoot, onMediaClick, onRetryMedia, interactive = !selecting)
                            WX_MSG_VOICE -> WxVoiceBubble(
                                message = message,
                                mine = mine,
                                interactive = !selecting,
                                voiceSettings = if (mine) null else
                                    data.contact(message.senderId)?.peerVoiceSettings()
                                        ?: if (chat.type == WX_CHAT_SINGLE) data.peerOf(chat)?.voice else null,
                                innerOpen = innerOpen,
                                onToggleInner = onToggleInner,
                            )
                            WX_MSG_REDPACKET -> WxRedpacketBubble(message, mine, onClaimRedpacket, interactive = !selecting, onDetail = { onPacketDetail(message) })
                            WX_MSG_TRANSFER -> WxTransferBubble(message, mine, onAnswerTransfer, interactive = !selecting)
                            WX_MSG_LOCATION -> WxLocationBubble(message, mine, interactive = !selecting, onTap = { onLocationTap(message) })
                            WX_MSG_QUOTE -> WxQuoteBubble(data, message, mine, interactive = !selecting) {
                                onJumpToQuote(message.quoteText, message.quoteSenderName)
                            }
                            else -> WechatTextBubble(message.text, message.inner, mine, innerOpen, onToggleInner, interactive = !selecting)
                        }
                        // 菜单打开期间气泡加深（微信的选中态）。
                        if (menuOpen && !selecting) {
                            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.15f)))
                        }
                    }
                    // The menu the long-press opens: WeChat's own dark bubble bar.
                    WxBubbleMenu(
                        expanded = menuOpen && !selecting,
                        anchor = menuAnchor,
                        mine = mine,
                        onDismiss = onDismissMenu,
                    ) {
                        if (quoteEnabled) {
                                    WxBubbleMenuItem(stringResource(R.string.wx_msg_quote), onClick = onQuote)
                                }
                        // Only what says something can be reworded.
                        if (message.type == WX_MSG_TEXT || message.type == WX_MSG_VOICE || message.type == WX_MSG_QUOTE) {
                            WxBubbleMenuItem(stringResource(R.string.wx_msg_edit), onClick = onEdit)
                        }
                        WxBubbleMenuItem(stringResource(R.string.wx_msg_multiselect), onClick = onEnterSelecting)
                        WxBubbleMenuItem(stringResource(R.string.wx_msg_delete), dangerous = true, onClick = onDelete)
                    }
                }
                if (mine && !selecting) {
                    Spacer(Modifier.width(8.dp))
                    // 「我」这一侧的头像：绑定的角色卡图，否则品牌绿底首字。
                    WxMeAvatar(data = data, sessionCharacterId = sessionCharacterId, size = WxDim.AVATAR_MESSAGE.dp)
                }
                // 多选时头像换成勾选框放对侧：对方的在气泡右。
                if (!mine && selecting) {
                    Spacer(Modifier.width(10.dp))
                    WxSelectCircle(selected = selected)
                }
            }
        }
    }
}

/**
 * 视频通话记录行（「通话时长 mm:ss」）：居中胶囊卡片，视频通话图标 + 时长 +
 * 「查看通话 ›」，整卡可点进快照回看。和普通系统灰字区分开，明确可点。
 */
@Composable
private fun WxCallRecordNotice(text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
    ) {
        val shape = RoundedCornerShape(8.dp)
        Row(
            Modifier
                .clip(shape)
                .background(Wx.bg2)
                .border(1.dp, Wx.line, shape)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WxIcon(WxIcCall, contentDescription = null, tint = Wx.link, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(text, fontSize = 13.sp, color = Wx.fg0)
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.wx_call_view) + " ›",
                fontSize = 12.sp,
                color = Wx.link,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/** System notice ("你领取了…的红包"): plain grey text, centred, the same on both sides. */
@Composable
private fun WxSystemNotice(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            text,
            fontSize = 12.sp,
            color = Wx.fg1,
            textAlign = TextAlign.Center,
        )
    }
}

private fun senderDisplayName(data: WechatData, chat: WxChat, message: WxMessage): String =
    when {
        message.senderId == WX_ME -> data.userInfo.nickname
        message.senderId.isNotBlank() -> data.contact(message.senderId)?.displayName()
            ?: message.senderName.ifBlank {
                data.peerOf(chat)?.takeIf { it.id == message.senderId }?.name.orEmpty()
            }
        else -> message.senderName.ifBlank { "?" }
    }

@Composable
private fun WxMessageAvatar(data: WechatData, chat: WxChat, message: WxMessage) {
    // 语音条旁的头像亮光环（§8.2）：这句语音正在播放时呼吸——点了哪句、谁在说一眼可见。
    // 合成中不亮（头像是对话的人，不是正在响的喇叭）；不做自动连播，光环跟着手点的那句走。
    val graph = LocalTellevGraph.current
    val ttsPlayback by graph.ttsPlayer.state.collectAsState()
    val glow = if (ttsPlayback.key == "wx-voice-${message.id}" && ttsPlayback.phase == TtsPlayPhase.PLAYING) {
        WxAvatarGlow.Speaking
    } else {
        WxAvatarGlow.None
    }
    // 陌生人会话的头像是附近人档案的；群聊成员可能是附近的人（活动群，2026-12-25 拍板 #9
// 不转正直接进群）——按 id 先查附近人档案，查不到再走联系人头像。2026-12-26：此前只查
// 联系人，活动群里附近成员的头像全是「?」。
    val nearbyPerson = if (chat.type == WX_CHAT_SINGLE) data.nearbyPersonOfChat(chat) else null
    val nearbyMember = if (chat.type == WX_CHAT_GROUP && message.senderId.isNotBlank()) {
        data.nearbyPeople.firstOrNull { it.id == message.senderId }
    } else {
        null
    }
    WxAvatarRing(glow = glow, size = WxDim.AVATAR_MESSAGE.dp) {
        when {
            nearbyPerson != null -> WxAvatar(
                file = rememberNearbyAvatarFile(nearbyPerson),
                name = nearbyPerson.name,
                size = WxDim.AVATAR_MESSAGE.dp,
            )
            nearbyMember != null -> WxAvatar(
                file = rememberNearbyAvatarFile(nearbyMember),
                name = nearbyMember.name,
                size = WxDim.AVATAR_MESSAGE.dp,
            )
            else -> WxContactAvatar(data = data, contactId = message.senderId, size = WxDim.AVATAR_MESSAGE.dp)
        }
    }
}

/** 气泡正文的最大宽：屏宽（减去两侧头像与间距）× 72%。 */
@Composable
private fun bubbleMaxWidth(): androidx.compose.ui.unit.Dp {
    val screenWidth = LocalConfiguration.current.screenWidthDp
    return ((screenWidth - 24).dp) * 0.72f
}

/**
 * 气泡内文内边距：正文 12dp，尾巴一侧再加 6dp（尾巴贴在主体外，12dp 的 padding 落在
 * 整个气泡上，尾巴侧实际只剩 6dp）。
 */
private fun bubbleInset(mine: Boolean, horizontal: androidx.compose.ui.unit.Dp, vertical: androidx.compose.ui.unit.Dp) =
    androidx.compose.foundation.layout.PaddingValues(
        start = horizontal + (if (!mine) WxDim.BUBBLE_TAIL.dp else 0.dp),
        top = vertical,
        end = horizontal + (if (mine) WxDim.BUBBLE_TAIL.dp else 0.dp),
        bottom = vertical,
    )

/** 纯 emoji（无文字数字、不超过 4 个）：按正版习惯放大字号、收紧内边距。 */
private fun isEmojiOnly(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.length > 8) return false
    return trimmed.all { !it.isLetterOrDigit() }
}

/**
 * 文本气泡。带内心描写（[inner] 非空）时默认只显示说出口的话，下面一行灰色「内心」折叠标记；
 * 点气泡展开——虚线之下是没说出口的那句话（淡色斜体），再点收起。长按菜单、多选不受影响。
 * [interactive] 为 false（多选模式）时不挂折叠点击：enabled=false 的 clickable 照样吃 down
 * 事件，外层负责勾选的 clickable 就收不到。
 */
@Composable
internal fun WechatTextBubble(text: String, inner: String, mine: Boolean, expanded: Boolean, onToggleInner: () -> Unit, interactive: Boolean = true, alpha: Float = 1f) {
    val emojiOnly = inner.isBlank() && isEmojiOnly(text)
    val hasInner = inner.isNotBlank()
    Box(
        modifier = Modifier
            .widthIn(max = bubbleMaxWidth())
            .then(if (hasInner && interactive) Modifier.clickable(onClick = onToggleInner) else Modifier)
            .background((if (mine) Wx.bubbleMine else Wx.bg2).copy(alpha = alpha), remember(mine) { wxBubbleShape(mine) })
            .padding(bubbleInset(mine, 12.dp, if (emojiOnly) 5.dp else 9.dp)),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(Modifier.animateContentSize(animationSpec = tween(180))) {
            Text(
                text,
                fontSize = if (emojiOnly) 28.sp else WxDim.BUBBLE_TEXT.sp,
                lineHeight = if (emojiOnly) 32.sp else 22.sp,
                color = Wx.fg0,
                style = androidx.compose.ui.text.TextStyle(
                    platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                ),
            )
            if (hasInner) {
                val ink = Wx.fg0.copy(alpha = 0.45f)
                if (expanded) {
                    Spacer(Modifier.height(6.dp))
                    WxDashedDivider(ink.copy(alpha = 0.5f))
                    Spacer(Modifier.height(6.dp))
                    Text(
                        inner,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        fontStyle = FontStyle.Italic,
                        color = Wx.fg0.copy(alpha = 0.6f),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(stringResource(R.string.wx_inner_collapse), fontSize = 11.sp, color = ink)
                } else {
                    Spacer(Modifier.height(5.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WxIcon(WxIcInner, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.wx_inner_label), fontSize = 12.sp, color = ink)
                    }
                }
            }
        }
    }
}

/** 1dp 虚线：内心描写展开态与说出口的话之间的分隔。 */
@Composable
private fun WxDashedDivider(color: Color) {
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(1.dp)) {
        drawLine(
            color = color,
            start = androidx.compose.ui.geometry.Offset(0f, size.height / 2),
            end = androidx.compose.ui.geometry.Offset(size.width, size.height / 2),
            strokeWidth = size.height,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                floatArrayOf(3.dp.toPx(), 3.dp.toPx()),
            ),
        )
    }
}

/** 对方侧头像：单聊用联系人头像，群聊用群盒子（群成员谁在打字模型没说，不指名）。 */
@Composable
private fun WechatTypingRow(data: WechatData, chat: WxChat) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (chat.type == WX_CHAT_GROUP) {
            // 「对方正在输入…」 = 本轮回复确实在生成（§8.2）：头像亮思考弧。
            WxAvatarRing(glow = WxAvatarGlow.Thinking, size = WxDim.AVATAR_MESSAGE.dp) {
                WxAvatarBox(data = data, chat = chat, size = WxDim.AVATAR_MESSAGE.dp)
            }
        } else {
            val nearbyPerson = data.nearbyPersonOfChat(chat)
            WxAvatarRing(glow = WxAvatarGlow.Thinking, size = WxDim.AVATAR_MESSAGE.dp) {
                if (nearbyPerson != null) {
                    WxAvatar(
                        file = rememberNearbyAvatarFile(nearbyPerson),
                        name = nearbyPerson.name,
                        size = WxDim.AVATAR_MESSAGE.dp,
                    )
                } else {
                    WxContactAvatar(data = data, contactId = chat.contactId, size = WxDim.AVATAR_MESSAGE.dp)
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .background(Wx.bg2, remember { wxBubbleShape(mine = false) })
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                val wave = rememberInfiniteTransition(label = "typing")
                val progress by wave.animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing)),
                    label = "typing-wave",
                )
                for (dot in 0..2) {
                    // 一条 0→1 的波扫过三个点：点 i 在波峰处最实，其余半透明。
                    val phase = (progress * 3f - dot).coerceIn(0f, 1f)
                    val alpha = 0.3f + 0.7f * (1f - kotlin.math.abs(phase * 2f - 1f))
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Wx.fg2.copy(alpha = alpha))
                    )
                }
            }
        }
    }
}

@Composable
private fun WechatMediaBubble(
    message: WxMessage,
    dataRoot: File,
    onMediaClick: (MediaRecord) -> Unit,
    onRetryMedia: () -> Unit,
    /** 多选模式下为 false：位内不挂点击，整行只负责勾选。 */
    interactive: Boolean = true,
) {
    // 宽度固定 180dp，高度按图片真实比例自适应（读不出比例时退回原来的 180×140）。
    val width = 180.dp
    val height = 140.dp
    // 文字气泡的可见主体比布局列缩进一个尾巴的宽度（尾巴凸向头像），图片贴列边就显得偏左；
    // 尾巴一侧补同样的缩进，图片外缘与白气泡的外缘对齐。
    val mine = message.senderId == WX_ME
    val alignWithBubbles = Modifier.padding(
        start = if (!mine) WxDim.BUBBLE_TAIL.dp else 0.dp,
        end = if (mine) WxDim.BUBBLE_TAIL.dp else 0.dp,
    )
    // 简述板分割线下方显示的原始提示词：[image]…[/image] 标签里的内容。
    val prompt = remember(message.text) { WechatPromptKit.mediaPrompt(message.text) }
    Box(alignWithBubbles) {
        when (message.mediaStatus) {
            WX_MEDIA_DONE -> {
                val file = remember(message.mediaPath) { File(dataRoot, message.mediaPath) }
                if (message.type == WX_MSG_VIDEO) {
                    // 视频是封面 + ▶，封面不随比例变高。
                    WxMediaSlot(width, height, message.declare, onOpen = { onMediaClick(message.toMediaRecord()) }, interactive = interactive) {
                    val poster = message.posterPath.takeIf { it.isNotBlank() }?.let { File(dataRoot, it) }
                    if (poster != null && poster.isFile) {
                        SubcomposeAsyncImage(
                            model = poster,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(Modifier.fillMaxSize().background(Wx.videoPosterBg))
                    }
                    Text(
                        "▶",
                        color = Color.White,
                        fontSize = 32.sp,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            } else {
                WxMediaSlot(
                    width, height, message.declare,
                    onOpen = { onMediaClick(message.toMediaRecord()) },
                    adaptTo = file,
                    prompt = prompt,
                    interactive = interactive,
                ) {
                    SubcomposeAsyncImage(
                        model = file,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        // 媒体库里物理删掉了：引用还在，但只显示占位，不给重试（重试会重新生成，等于没删）。
        WX_MEDIA_DELETED -> Box(
            modifier = Modifier.size(width, height).wxMediaFrame().background(Wx.bg1),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                WxIcon(WxIcDelete, contentDescription = null, tint = Wx.fg2, modifier = Modifier.size(24.dp))
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(
                        if (message.type == WX_MSG_VIDEO) R.string.wx_media_deleted_video
                        else R.string.wx_media_deleted_image,
                    ),
                    fontSize = 11.sp,
                    color = Wx.fg2,
                )
            }
        }
        // 图没生成出来，简述还能告诉用户这本该是一张什么图（角标原地看）。
        WX_MEDIA_ERROR -> WxMediaSlot(width, height, message.declare, onOpen = onRetryMedia, prompt = prompt, interactive = interactive) {
            Column(
                modifier = Modifier.fillMaxSize().background(Wx.bg1).padding(8.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                WxIcon(WxIcRefresh, contentDescription = null, tint = Wx.fg1)
                Text(
                    stringResource(R.string.wx_media_failed),
                    fontSize = 12.sp,
                    color = Wx.fg1,
                )
            }
        }
        else -> Box(
            modifier = Modifier.size(width, height).wxMediaFrame().background(Wx.bg1),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = if (message.mediaStatus == WX_MEDIA_GENERATING) Wx.brand else Wx.fg2,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(
                        if (message.mediaStatus == WX_MEDIA_GENERATING) R.string.wx_media_generating
                        else R.string.wx_media_queued
                    ),
                    fontSize = 11.sp,
                    color = Wx.fg1,
                )
            }
        }
        }
    }
}

// ----------------------------------------------------------------------
// Typed bubbles: voice, red packet, transfer, location, quote
// ----------------------------------------------------------------------

/** The text bubble's shape, for the bubbles composed of several parts. */
@Composable
private fun WxBubble(mine: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .widthIn(max = bubbleMaxWidth())
            .background(if (mine) Wx.bubbleMine else Wx.bg2, remember(mine) { wxBubbleShape(mine) })
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(bubbleInset(mine, 12.dp, 9.dp)),
        content = content,
    )
}

/**
 * Voice message. Tapping reveals the transcript (sticky: once shown it stays) and — when the
 * sender contact has a bound voice and TTS is enabled + connected — synthesizes/plays the line
 * with that voice. The sound-wave icon turns into a spinner while synthesizing and animates
 * while playing; tapping again replays. A withheld thought (`[内心]`) rides the message apart
 * from the spoken transcript: it is never sent to TTS, and once the transcript is revealed it
 * sits below as the same collapsible 「内心」 row the text bubble uses.
 */
@Composable
private fun WxVoiceBubble(
    message: WxMessage,
    mine: Boolean,
    interactive: Boolean = true,
    /** 对端音色；null = 无播放入口（点开看文字）——陌生人本期没有默认音色。 */
    voiceSettings: PeerVoiceSettings? = null,
    innerOpen: Boolean = false,
    onToggleInner: () -> Unit = {},
) {
    val graph = LocalTellevGraph.current
    val context = LocalContext.current
    val ttsSettings by graph.ttsRuntime.settings.collectAsState()
    val ttsPlayback by graph.ttsPlayer.state.collectAsState()
    val ttsSynthesis by graph.ttsRuntime.synthesisState.collectAsState()
    val cacheRevision by graph.ttsRuntime.cacheRevision.collectAsState()
    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
    // The bar's width encodes the duration. The revealed transcript sits below it and widens
    // the bubble up to the text limit — wrapping inside the bar's width turned it into a
    // narrow column with the icon drawn over the first line. The bar itself keeps its fixed
    // width (a fillMaxWidth row here would stretch the whole bubble to the limit).
    val barWidth = (60 + 6 * message.durationSec).dp.coerceIn(60.dp, 160.dp)
    val key = "wx-voice-${message.id}"
    // 转圈：当前正在调接口合成的（后台预生成或手动点播）+ 用户点了还在排队的；
    // 后台预生成但尚未轮到的不转圈，显示待生成图标。
    val synthesizing = ttsSynthesis.isSpinning(key) ||
        (ttsPlayback.key == key && ttsPlayback.phase == TtsPlayPhase.SYNTHESIZING)
    val playing = ttsPlayback.key == key && ttsPlayback.phase == TtsPlayPhase.PLAYING
    // Parser-stored messages already keep the thought in [WxMessage.inner]; older raw lines
    // may still carry the marker in the transcript, so split that form on the way out too.
    val (spoken, inlineInner) = remember(message.text) { WechatReplyParser.splitInnerThought(message.text) }
    val inner = listOf(message.inner, inlineInner).filter { it.isNotBlank() }.joinToString("\n")
    val speakText = remember(spoken) { TtsTextCleaner.speechText(spoken) }
    val voiceCaller = LocalWechatVoiceCaller.current
    val mayUseVoice = LocalWechatVoiceAccess.current
    val playableVoice = voiceSettings?.voice.orEmpty().takeIf {
        !mine && interactive && it.isNotBlank() && mayUseVoice() && ttsSettings.isReady()
    }
    // 已生成进缓存（可立即播放）还是还在等合成：静态图标区分两种状态。
    val ready = remember(
        cacheRevision, ttsSettings, playableVoice, spoken,
        voiceSettings?.cfg, voiceSettings?.timesteps, voiceSettings?.emotion,
    ) {
        playableVoice != null && graph.ttsRuntime.isCached(
            context = voiceCaller,
            voice = playableVoice,
            rawText = spoken,
            cfgValue = voiceSettings?.cfg,
            inferenceTimesteps = voiceSettings?.timesteps,
            emotionOverride = voiceSettings?.emotion,
        )
    }
    val pending = playableVoice != null && !ready
    Column(
        modifier = Modifier
            .widthIn(min = barWidth, max = bubbleMaxWidth())
            .background(if (mine) Wx.bubbleMine else Wx.bg2, remember(mine) { wxBubbleShape(mine) })
            .then(
                if (interactive) Modifier.clickable {
                    expanded = true
                    // 微信的逻辑：正在播（或正在合成）时再点一下是停止，不是暂停；下次点从头播。
                    if (ttsPlayback.key == key && ttsPlayback.phase != TtsPlayPhase.IDLE) {
                        graph.ttsPlayer.stop()
                    } else if (playableVoice != null) {
                        if (speakText.isBlank()) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.tts_error_empty_text),
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else {
                            // 传口语正文（剥掉 [内心]）：括号剥不剥由 TtsRuntime 按当前 provider 决定
                            // （VoxCPM2 保留指令）。联系人语音设置里保存的情绪 / cfg / steps 覆盖 App
                            // 全局值（null = 跟随全局）。
                            graph.ttsPlayer.play(
                                key = key,
                                synthesize = {
                                    check(mayUseVoice())
                                    graph.ttsRuntime.synthesizeInteractive(
                                        context = voiceCaller,
                                        key = key,
                                        voice = playableVoice,
                                        rawText = spoken,
                                        cfgValue = voiceSettings?.cfg,
                                        inferenceTimesteps = voiceSettings?.timesteps,
                                        emotionOverride = voiceSettings?.emotion,
                                    )
                                },
                                onError = { error ->
                                    Toast.makeText(context, ttsErrorMessage(context, error), Toast.LENGTH_SHORT).show()
                                },
                            )
                        }
                    }
                } else Modifier,
            )
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
            modifier = Modifier
                .width(barWidth)
                .align(if (mine) Alignment.End else Alignment.Start),
        ) {
            if (mine) {
                Text("${message.durationSec}″", fontSize = 17.sp, color = Wx.fg0)
                Spacer(Modifier.width(4.dp))
            }
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                when {
                    synthesizing -> CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Wx.fg0,
                    )
                    playing -> TtsWaveBars(color = Wx.fg0, modifier = Modifier.size(20.dp))
                    else -> if (pending) {
                        WxIcon(
                            WxIcVoicePending,
                            contentDescription = null,
                            tint = Wx.fg0.copy(alpha = 0.6f),
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        WxIcon(
                            WxIcVoice,
                            contentDescription = null,
                            tint = Wx.fg0,
                            // 「我」的声波图标镜像翻转，指向气泡内侧。
                            modifier = Modifier
                                .size(20.dp)
                                .graphicsLayer(scaleX = if (mine) -1f else 1f),
                        )
                    }
                }
            }
            if (!mine) {
                Spacer(Modifier.width(4.dp))
                Text("${message.durationSec}″", fontSize = 17.sp, color = Wx.fg0)
            }
        }
        if (expanded && spoken.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(spoken, fontSize = 14.sp, lineHeight = 20.sp, color = Wx.fg0)
        }
        if (expanded && inner.isNotBlank()) {
            val ink = Wx.fg0.copy(alpha = 0.45f)
            // 「内心」行占满气泡宽度、整行可点（2026-12-25 五期；文本气泡本来就是整行）。
            val toggle = if (interactive) {
                Modifier.fillMaxWidth().clickable(onClick = onToggleInner).padding(vertical = 2.dp)
            } else {
                Modifier.fillMaxWidth().padding(vertical = 2.dp)
            }
            if (innerOpen) {
                Spacer(Modifier.height(4.dp))
                WxDashedDivider(ink.copy(alpha = 0.5f))
                Spacer(Modifier.height(6.dp))
                Column(toggle) {
                    Text(
                        inner,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        fontStyle = FontStyle.Italic,
                        color = Wx.fg0.copy(alpha = 0.6f),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(stringResource(R.string.wx_inner_collapse), fontSize = 11.sp, color = ink)
                }
            } else {
                Spacer(Modifier.height(5.dp))
                Row(toggle, verticalAlignment = Alignment.CenterVertically) {
                    WxIcon(WxIcInner, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.wx_inner_label), fontSize = 12.sp, color = ink)
                }
            }
        }
    }
}

/** Red packet: orange envelope, washed-out paper tones once it has been claimed. The amount only shows after it has been opened. */
@Composable
private fun WxRedpacketBubble(message: WxMessage, mine: Boolean, onClaim: () -> Unit, onDetail: () -> Unit, interactive: Boolean = true) {
    val isShare = message.shares.isNotEmpty()
    val full = isShare && message.claims.size >= message.shares.size
    val fullyClaimed = message.actionState == WX_ACTION_CLAIMED
    // 状态读真值：整额红包看 actionState（对方 [领取红包] 动作行或我的领取写入），
    // 拼手气（不限谁发）看已领份数。
    val claimed = if (isShare) full else fullyClaimed
    val iGotOne = message.claims.any { it.contactId == WX_ME }
    // 可点：我发的拼手气点开看谁抢了；对方发的拼手气点开抢一份（抢完了看详情）；
    // 对方发的整额没领的才能点；我发的整额不可点。
    val clickable = when {
        mine -> isShare
        isShare -> true
        else -> !fullyClaimed
    }
    // 领取前后整只信封换色：未拆是亮橙红，拆开（领完 / 我抢到过一份 / 对方领了）变浅米橙纸色。
    val gradient = if (claimed || (!mine && isShare && iGotOne)) {
        Brush.horizontalGradient(listOf(Wx.redpacketOpenedTop, Wx.redpacketOpenedBottom))
    } else {
        Brush.horizontalGradient(listOf(Wx.redpacketTop, Wx.redpacketBottom))
    }
    Column(
        modifier = Modifier
            .width(200.dp)
            .shadow(1.dp, RoundedCornerShape(WxDim.BUTTON_CORNER.dp))
            .background(gradient, RoundedCornerShape(WxDim.BUTTON_CORNER.dp))
            // 多选模式下不挂点击（enabled=false 也吃 down 事件），整行只负责勾选。
            .then(
                if (clickable && interactive) Modifier.clickable {
                    when {
                        mine -> onDetail()
                        isShare -> {
                            onClaim()
                            onDetail()
                        }
                        else -> onClaim()
                    }
                } else Modifier,
            )
            .padding(14.dp),
    ) {
        Text(
            message.note.ifBlank { stringResource(R.string.wx_redpacket_default_note) },
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(22.dp))
        Text(
            when {
                // 群拼手气（不限谁发）：几人抢到几份，领完标注。
                isShare ->
                    if (full) stringResource(R.string.wx_redpacket_group_done)
                    else stringResource(R.string.wx_redpacket_group_count, message.claims.size, message.shares.size)
                mine -> if (claimed) stringResource(R.string.wx_redpacket_opened_amount, message.amount.ifBlank { "?" })
                    else stringResource(R.string.wx_redpacket_pending)
                claimed -> stringResource(R.string.wx_redpacket_opened_amount, message.amount.ifBlank { "?" })
                else -> stringResource(R.string.wx_redpacket_open)
            },
            color = Color.White,
            fontSize = 12.sp,
        )
    }
}

/** Transfer: yellow card with the amount. The recipient accepts or returns it once. */
@Composable
private fun WxTransferBubble(message: WxMessage, mine: Boolean, onAnswer: (Boolean) -> Unit, interactive: Boolean = true) {
    Column(
        modifier = Modifier
            .width(230.dp)
            .shadow(1.dp, RoundedCornerShape(WxDim.BUTTON_CORNER.dp))
            .background(Wx.transferBg, RoundedCornerShape(WxDim.BUTTON_CORNER.dp))
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .padding(top = 1.dp)
                    .size(34.dp)
                    .background(Wx.transferCoin, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("¥", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("¥${message.amount.ifBlank { "?" }}", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Wx.fg0)
                Text(
                    if (message.targetName.isBlank()) stringResource(R.string.wx_transfer_to_you)
                    else stringResource(R.string.wx_transfer_to, message.targetName),
                    fontSize = 11.sp,
                    color = Wx.transferInk,
                )
                if (message.note.isNotBlank()) {
                    Text(message.note, fontSize = 11.sp, color = Wx.transferInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        // Only a transfer made out to the user waits for an answer: one the user sent, or one
        // addressed to somebody else in a group, is simply shown.
        if (!mine && message.targetName.isBlank() && message.actionState.isEmpty() && interactive) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.transferDivider))
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.wx_transfer_return),
                    fontSize = 13.sp,
                    color = Wx.transferInk,
                    modifier = Modifier.clickable { onAnswer(false) },
                )
                Text(
                    stringResource(R.string.wx_transfer_accept),
                    fontSize = 13.sp,
                    color = Wx.transferInk,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { onAnswer(true) },
                )
            }
        } else if (message.actionState == WX_ACTION_ACCEPTED || message.actionState == WX_ACTION_RETURNED) {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(if (message.actionState == WX_ACTION_ACCEPTED) R.string.wx_transfer_accepted else R.string.wx_transfer_returned),
                fontSize = 13.sp,
                color = Wx.transferInk,
            )
        }
    }
}

/**
 * Shared location: place and address. 点击跳微信地图（2026-12-29，不再跳外部地图 app）：
 * [onTap] 由窗口做解析分流（可跳聚焦 / 未生成 / 待规划）。
 */
@Composable
private fun WxLocationBubble(message: WxMessage, mine: Boolean, interactive: Boolean = true, onTap: () -> Unit = {}) {
    // 自己发的绿底气泡：字一律走白色系（2026-12-29 用户口径：暗色下 fg0/fg1 的灰白压在绿底
    // 上显得脏也看不清）——标题纯白、描述 78%、「点击查看地图」62%，图标同改白（绿底配品牌
    // 绿图标会隐形）。对方的白/深灰气泡维持正常前景色。
    val titleColor = if (mine) Color.White else Wx.fg0
    val noteColor = if (mine) Color.White.copy(alpha = 0.78f) else Wx.fg1
    val hintColor = if (mine) Color.White.copy(alpha = 0.62f) else Wx.fg1
    WxBubble(
        mine,
        modifier = Modifier.width(230.dp),
        onClick = if (!interactive) null else onTap,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WxIcon(
                WxIcLocation,
                contentDescription = null,
                tint = if (mine) Color.White else Wx.brand,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    message.targetName.ifBlank { message.note },
                    fontSize = 17.sp,
                    lineHeight = 24.sp,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (message.targetName.isNotBlank() && message.note.isNotBlank()) {
                    Text(message.note, fontSize = 12.sp, color = noteColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.wx_location_view), fontSize = 11.sp, color = hintColor)
    }
}

/** Reply to an earlier message: the quoted line on top, the answer right below it. */
@Composable
private fun WxQuoteBubble(data: WechatData, message: WxMessage, mine: Boolean, interactive: Boolean = true, onJump: () -> Unit) {
    val quotedName = message.quoteSenderName.ifBlank {
        when {
            message.quoteSenderId == WX_ME -> data.userInfo.nickname
            message.quoteSenderId.isNotBlank() -> data.contact(message.quoteSenderId)?.displayName() ?: "?"
            else -> "?"
        }
    }
    // Both parts take the width of the wider one, so the header sits flush on the reply.
    Column(
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
        modifier = Modifier.widthIn(max = bubbleMaxWidth()).width(IntrinsicSize.Max),
    ) {
        val hasQuote = message.quoteText.isNotBlank()
        if (hasQuote) {
            Text(
                "$quotedName: ${message.quoteText}",
                fontSize = 12.sp,
                color = Wx.fg1,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Wx.bg1, RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                    .then(if (interactive) Modifier.clickable(onClick = onJump) else Modifier)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        Text(
            message.text,
            fontSize = WxDim.BUBBLE_TEXT.sp,
            lineHeight = 22.sp,
            color = Wx.fg0,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (mine) Wx.bubbleMine else Wx.bg2,
                    remember(mine, hasQuote) { quoteTailShape(mine, hasQuote) },
                )
                .padding(bubbleInset(mine, 12.dp, 9.dp)),
        )
    }
}

/**
 * 分支横幅右侧的胶囊按钮（2026-12-28）：原来只是一行品牌色文字，「去创建」「查看」看不出可点；
 * 改成品牌色实底白字小胶囊，一眼知道能点。整条横幅也可点，胶囊自己消费点击走同一动作。
 */
@Composable
private fun BranchBannerAction(text: String, onClick: () -> Unit) {
    Text(
        text = text,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        modifier = Modifier
            .padding(start = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Wx.brand)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/**
 * 横幅末尾的关闭 ×：只关横幅本身——子级 clickable 消费掉点击，不会触发横幅的「查看 / 去创建」。
 * 24dp 圆形触摸区里居中 14dp 图标 → 四周留边等宽；左侧 8dp 与「查看 / 去创建」按钮分隔。
 * （2026-12-28 修：之前把 WxIcon 默认的 size(24.dp) 覆盖成只带 padding，Canvas 0×0
 * 图标整个隐形，只剩一块看不见的可点区域。）
 */
@Composable
private fun IconClose(tint: Color, onDismiss: () -> Unit) {
    Box(
        modifier = Modifier
            .padding(start = 8.dp)
            .size(24.dp)
            .clip(CircleShape)
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        WxIcon(
            WxIcClose,
            tint = tint,
            contentDescription = stringResource(R.string.wx_cancel),
            modifier = Modifier.size(14.dp),
        )
    }
}

/** 引用气泡的尾巴：上半截被引用条压住，只有下半截是圆角；mine 时右侧带尾巴。 */
private fun quoteTailShape(mine: Boolean, hasQuote: Boolean): androidx.compose.ui.graphics.Shape =
    if (hasQuote) {
        androidx.compose.foundation.shape.RoundedCornerShape(
            topStart = 0.dp, topEnd = 0.dp, bottomStart = WxDim.BUBBLE_CORNER.dp, bottomEnd = WxDim.BUBBLE_CORNER.dp,
        )
    } else {
        wxBubbleShape(mine)
    }

/** Synthesize a lightbox record from a phone message (same viewer as the chat floors). */
private fun WxMessage.toMediaRecord(): MediaRecord = MediaRecord(
    id = id,
    sessionId = "",
    messageId = id,
    occurrence = 0,
    promptHash = "",
    // The viewer shows and copies the prompt itself, not the tag around it.
    rawPrompt = WechatPromptKit.mediaPrompt(text).ifBlank { text },
    status = app.tellev.core.media.MediaGenStatus.DONE,
    relativePath = mediaPath,
    mediaType = if (type == WX_MSG_VIDEO) app.tellev.core.media.MEDIA_TYPE_VIDEO else app.tellev.core.media.MEDIA_TYPE_IMAGE,
    format = mediaFormat,
    posterPath = posterPath.takeIf { it.isNotBlank() },
    // 简述在气泡的图片位上原地看（「简述」角标），大图查看器里不再重复。
    declare = null,
)
