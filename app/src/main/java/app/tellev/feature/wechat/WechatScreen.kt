package app.tellev.feature.wechat

import app.tellev.feature.wechat.map.WechatMapPage
import app.tellev.core.wechat.nearbyPersonOfChat
import app.tellev.feature.wechat.nearby.WechatNearbyPage
import app.tellev.feature.wechat.nearby.WxPersonMomentsPage
import app.tellev.feature.wechat.nearby.rememberNearbyAvatarFile
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.media.MediaRecord
import app.tellev.core.wechat.WX_CHAT_GROUP
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WX_CALL_DAYNIGHT_DAY
import app.tellev.core.wechat.WX_CALL_DAYNIGHT_NIGHT
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_LOCATION
import app.tellev.core.wechat.WX_MSG_QUOTE
import app.tellev.core.wechat.WX_MSG_REDPACKET
import app.tellev.core.wechat.WX_MSG_SYSTEM
import app.tellev.core.wechat.WX_MSG_TRANSFER
import app.tellev.core.wechat.WX_MSG_VOICE
import app.tellev.core.wechat.WX_MSG_TEXT
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WechatComms
import app.tellev.core.wechat.WechatData
import app.tellev.ui.theme.ThemeAccent
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.CallDayPart
import app.tellev.core.wechat.normalizeCallDayNight
import app.tellev.core.wechat.WxChat
import java.io.File
import java.util.Locale

/**
 * Root of the WeChat phone experience: a full-screen WeChat-like client with its own bottom
 * tab bar (微信 / 通讯录 / 发现 / 我). Reached as a first-class destination from the app's
 * bottom navigation; system back leaves the phone.
 */
@Composable
fun WechatScreen(
    viewModel: WechatViewModel,
    themeAccent: ThemeAccent,
    onOpenAppSettings: () -> Unit = {},
    initialRoute: String = "wechat",
    initialChatId: String? = null,
    /** 离开微信（无会话遮罩的返回键）：由宿主关闭覆盖层。 */
    onExit: () -> Unit = {},
    /**
     * 偶遇 / 「去现场」的开场文本出口（设计纪要 §6 / §9）：地图页与附近动态 tab 生成完
     * 开场回调这里，宿主关微信层、切到正文聊天并预填输入框。
     */
    onStoryInput: (String) -> Unit = {},
    /** 剧情分支融入正文：向指定主线会话末尾追加旁白楼（由 ChatViewModel 实现，刷新已打开会话）。 */
    onAppendMainFloor: suspend (String, app.tellev.core.model.ChatMessage) -> app.tellev.core.model.ChatSession? = { _, _ -> null },
    /** 剧情分支撤销合并：从指定主线会话删除旁白楼。 */
    onRemoveMainFloor: suspend (String, String) -> app.tellev.core.model.ChatSession? = { _, _ -> null },
    /** 剧情分支窗口控制器表（持有在根层，离开微信覆盖层后生成仍在后台继续）。 */
    branchControllers: MutableMap<String, StoryBranchController> = mutableMapOf(),
) {
    // The phone skins itself: follow-app uses the app accent's brand color (light/dark tracks
    // the app mode), classic/night are the stock light/dark WeChat looks. WxSystemBars paints
    // the real system bars in the WeChat palette and restores the app colors on exit.
    val appBackground = androidx.compose.material3.MaterialTheme.colorScheme.background
    val appNavBar = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow
    val appDark = appBackground.luminance() < 0.5f
    val settings by viewModel.settings.collectAsState()
    val palette = resolveWxPalette(settings.wxTheme, appDark, themeAccent)
    WxSystemBars(
        palette = palette,
        restoreStatusBar = appBackground,
        restoreNavBar = appNavBar,
        restoreDark = appDark,
    )
    androidx.compose.runtime.CompositionLocalProvider(
        LocalWxPalette provides palette,
        LocalWechatVoiceCaller provides viewModel.voiceCaller,
        LocalWechatVoiceAccess provides viewModel::canUseVoice,
        // 2026-12-27 微信覆盖层在 Scaffold 之外，继承的 DefaultContentColor 是默认黑色：
        // 微信夜间模式下正文气泡等未显式设色的文本（剧情分支窗口的 ChatBubble）黑字压深底。
        // 内容色统一跟微信调色板走，明暗始终与页面一致。
        LocalContentColor provides palette.fg0,
    ) {
        androidx.compose.material3.MaterialTheme(colorScheme = palette.toMaterialScheme()) {
            WechatScreenContent(
                viewModel,
                onOpenAppSettings,
                onExit,
                initialRoute,
                initialChatId,
                onStoryInput,
                onAppendMainFloor,
                onRemoveMainFloor,
                branchControllers,
            )
        }
    }
}

// Audio bubbles may run inside a delegated panel. Check the originating caller at play time.
internal val LocalWechatVoiceCaller = androidx.compose.runtime.staticCompositionLocalOf<app.tellev.core.plugin.PluginCallContext?> { null }
internal val LocalWechatVoiceAccess = androidx.compose.runtime.staticCompositionLocalOf<() -> Boolean> { { false } }

@Composable
private fun WechatScreenContent(
    viewModel: WechatViewModel,
    onOpenAppSettings: () -> Unit,
    onExit: () -> Unit,
    initialRoute: String,
    initialChatId: String?,
    onStoryInput: (String) -> Unit,
    onAppendMainFloor: suspend (String, app.tellev.core.model.ChatMessage) -> app.tellev.core.model.ChatSession?,
    onRemoveMainFloor: suspend (String, String) -> app.tellev.core.model.ChatSession?,
    branchControllers: MutableMap<String, StoryBranchController>,
) {
    // App 级「使用微信」总开关：关闭时整页遮罩（不透明——功能关了底下没有内容可透），
    // 正文上下文也不注入任何微信内容。
    val enabled by viewModel.enabled.collectAsState()
    val settings by viewModel.settings.collectAsState()
    if (!enabled) {
        WxBlockMask(
            message = stringResource(R.string.wx_mask_disabled),
            actionLabel = stringResource(R.string.wx_mask_go_settings),
            onAction = onOpenAppSettings,
        )
        return
    }
    // 没有打开任何正文对话：微信里没有可用的手机。只渲染半透明遮罩（不渲染微信
    // 自己的顶栏/底栏/列表），底下透出宿主的 app 页面；打开对话后原样回来。
    val sessionId by viewModel.sessionId.collectAsState()
    if (sessionId == null) {
        WxNoSessionScrim(
            message = stringResource(R.string.wx_mask_no_chat),
            onExit = onExit,
            modifier = Modifier.fillMaxSize(),
        )
        return
    }
    // 生成类操作的完成/失败弹窗（如 AI 联系人）：宿主在微信根，任何子页都能看到；
    // 不在微信 tab 时留存在 ViewModel，重新进入立刻弹出。
    val pendingDialog by viewModel.pendingDialog.collectAsState()
    pendingDialog?.let { dialog ->
        WxDialog(
            onDismiss = { viewModel.consumePendingDialog() },
            title = dialog.title,
            text = dialog.message,
            confirmText = stringResource(R.string.wx_ok),
            onConfirm = { viewModel.consumePendingDialog() },
        )
    }
    val data by viewModel.data.collectAsState()
    val busyChats by viewModel.busyChats.collectAsState()
    val activeCall by viewModel.videoCall.collectAsState()
    val callBusyChatId by viewModel.videoCallBusyChatId.collectAsState()
    val callFrameBusy by viewModel.videoCallFrameBusy.collectAsState()
    val callXrayBusy by viewModel.videoCallXrayBusy.collectAsState()
    val callPropFxQueue by viewModel.callPropFxQueue.collectAsState()
    val callReplyDurations by viewModel.callReplyDurations.collectAsState()
    val graph = LocalTellevGraph.current
    val dataRoot = remember(graph) { graph.dataStore.layout.root.toFile() }
    val error by viewModel.error.collectAsState()
    val timeSync by viewModel.timeSync.collectAsState()
    // 正文时间落后确认（M6 2026-12-25）：进微信 / 回前台 / 正文停稳后扫到落后 ≥ 1 分钟时弹一次。
    val timeBehind by viewModel.timeBehindPrompt.collectAsState()

    var tab by rememberSaveable { mutableIntStateOf(if (initialRoute == "wechat/wallet") 3 else 0) }
    // 「我」tab 的子页（设置各页 / 资料编辑）：状态提在屏幕级，打开时外层顶栏让位
    // （见下方 topBar）、pager 暂停左右滑——子页于是盖住整个内容区，不再叠着「我」标题。
    val meSubPage = rememberSaveable { mutableStateOf(if (initialRoute == "wechat/wallet") "wallet" else "") }
    var openChatId by rememberSaveable { mutableStateOf(initialChatId) }
    var showMoments by rememberSaveable { mutableStateOf(false) }
    // 发现 · 媒体库：与朋友圈同级的全屏推入层，back 先关它。
    var showMediaLibrary by rememberSaveable { mutableStateOf(initialRoute == "wechat/media") }
    // 发现 · 地图 / 附近的人：模块推入层叠在聊天窗口下面（2026-12-28 改序）：附近在最下、
    // 地图叠在附近之上、聊天窗口再叠在地图/附近之上。附近「看位置」跳地图时不再先关附近页，
    // 返回天然退回附近；模块里「发消息」打开的聊天关掉后回到模块页。
    var showMap by rememberSaveable { mutableStateOf(false) }
    var showNearby by rememberSaveable { mutableStateOf(false) }
    // 附近卡片地点行「看位置」跳入地图的聚焦目标（+nonce：同人再点也能重新触发飞行）。
    var mapFocusPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var mapFocusNonce by rememberSaveable { mutableIntStateOf(0) }
    // 聊天位置气泡跳地图（2026-12-29）：地图的第二份推层叠在聊天窗口之上（模块层的地图在
    // 聊天下面，从聊天里开会被盖住）；聚焦目标 = 地点名 + 发送者头像 key + 浮条文案，
    // nonce 与 onFocusConsumed 与模块地图同一套口径。返回键 / 关闭都天然回到聊天窗口。
    var showChatMap by rememberSaveable { mutableStateOf(false) }
    var chatMapFocusPlace by rememberSaveable { mutableStateOf<String?>(null) }
    var chatMapFocusKey by rememberSaveable { mutableStateOf<String?>(null) }
    var chatMapFocusLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var chatMapFocusNonce by rememberSaveable { mutableIntStateOf(0) }
    var showTimeDialog by rememberSaveable { mutableStateOf(false) }
    // 攻略总览 / 单联系人攻略页：屏幕级推入层（盖住 tab，back 逐层退）。
    var crushOverview by rememberSaveable { mutableStateOf(false) }
    var crushContactId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastCrushContactId by rememberSaveable { mutableStateOf<String?>(null) }
    // 详情页 ⋯ 的上下文预览（推在详情层之上）与总览 ⋯ 的攻略分析设置。
    var crushPreview by rememberSaveable { mutableStateOf(false) }
    var crushPreviewLoading by rememberSaveable { mutableStateOf(false) }
    var crushPreviewData by remember { mutableStateOf<WechatComms.RelationshipPreview?>(null) }
    var crushSettings by rememberSaveable { mutableStateOf(false) }
    // 联系人资料页：屏幕级推入层（通讯录点头像 / 长按、聊天窗口 ⋯、顶栏「＋」新建），盖住 tab 与聊天窗口。
    var profileContactId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastProfileContactId by rememberSaveable { mutableStateOf<String?>(null) }
    // 联系人的「TA 的朋友圈」（V2 §7.3 / §13.5）：资料页 cell 推的根层状态位。
    var contactMomentsId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastContactMomentsId by rememberSaveable { mutableStateOf<String?>(null) }
    // 剧情分支：创建页（挂靠对象 kind/id）、分支列表页（发现入口）、分支窗口（按 branchId 加载）。
    var branchCreateKind by rememberSaveable { mutableStateOf("") }
    var branchCreateId by rememberSaveable { mutableStateOf("") }
    var lastBranchCreateTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showBranchList by rememberSaveable { mutableStateOf(false) }
    var branchWindowId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastBranchWindowId by rememberSaveable { mutableStateOf<String?>(null) }
    // 分支上下文面板的开合提到屏幕级：面板「前往设置」往返要经过一次「分支层销毁再重建」，
    // 面板开着的状态必须活过这次销毁，回来才直接落在原来的上下文设置上（2026-12-26）。
    var branchCreateShowCtx by rememberSaveable { mutableStateOf(false) }
    var branchListShowCtx by rememberSaveable { mutableStateOf(false) }
    // 「前往设置」的往返现场：分支层盖在手机之上、设置子页在「我」tab 里，跳过去只能先把
    // 分支层收起来——这里记下跳之前的 tab / 聊天窗口 / 分支层，设置子页关掉时整场恢复。
    // settingsReturnTab < 0 表示没有待恢复的往返。
    var settingsReturnTab by rememberSaveable { mutableIntStateOf(-1) }
    var settingsReturnChatId by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsReturnBranchId by rememberSaveable { mutableStateOf("") }
    var settingsReturnBranchList by rememberSaveable { mutableStateOf(false) }
    // 模块层也要一起收/恢复（2026-12-28）：从附近/地图里打开的分支页跳「前往设置」时，
    // 不收这两层的话设置子页会被仍在最上面的附近/地图盖住。
    var settingsReturnNearby by rememberSaveable { mutableStateOf(false) }
    var settingsReturnMap by rememberSaveable { mutableStateOf(false) }
    // 聊天窗上的地图层同样一起收/恢复（2026-12-29）：分支层「前往设置」时它在最上面。
    var settingsReturnChatMap by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val skippedNotice by viewModel.skippedNotice.collectAsState()
    // 剧情分支活动态（任意分支正在生成 / 有后台完成未读）：发现页入口红点 + 发现 tab 红点。
    val branchActivityStates = branchControllers.values.toList().map { it.state.collectAsState().value }
    val branchHasActivity = branchActivityStates.any { it.isGenerating || it.unread }

    // One notice at a time: a new one replaces what is showing instead of queuing behind it
    // (a sticky one below would otherwise hold every later message back).
    // 聊天窗口开着时这里的 snackbar 会被窗口推入层盖住：错误交给窗口层的 SnackbarHost
    // 显示并消费（WechatChatWindow），此处直接让路——两边抢同一个错误流，先消费方会把
    // 另一方还没显示的协程取消掉，表现就是「报错时有时无」。
    LaunchedEffect(error, openChatId, showNearby) {
        error?.let {
            // 全屏模块页（聊天窗口 / 附近的人）有自己的错误条：这里让路，否则 snackbar 被推入层盖住。
            if (openChatId != null || showNearby) return@LaunchedEffect
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(it)
            viewModel.consumeError()
        }
    }

    // What the phone skipped stays until tapped: a line the user has to read to know what
    // was lost is not served by vanishing after a few seconds.
    LaunchedEffect(skippedNotice) {
        skippedNotice?.let {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(it, duration = SnackbarDuration.Indefinite)
            viewModel.consumeSkippedNotice()
        }
    }

    // Coming to the phone: read whatever the story added or changed meanwhile.
    LaunchedEffect(Unit) { viewModel.resyncStory() }

    // Manual clock entry, reachable from the chat list's time row and the window's subtitle.
    WechatTimeDialog(
        visible = showTimeDialog,
        initialMillis = timeSync.clockMillis,
        onDismiss = { showTimeDialog = false },
        onConfirm = { millis ->
            viewModel.setTimeManually(millis)
            showTimeDialog = false
        },
    )

    // 正文时间落后确认（M6 2026-12-25）：正文最近一楼的时间早于微信时间 ≥ 1 分钟。
    timeBehind?.let { pair ->
        WxDialog(
            onDismiss = { viewModel.dismissTimeBehind() },
            title = stringResource(R.string.wx_time_behind_title),
            text = stringResource(
                R.string.wx_time_behind_text,
                formatPhoneClock(pair.first),
                formatPhoneClock(pair.second),
            ),
            confirmText = stringResource(R.string.wx_time_behind_fix),
            onConfirm = { viewModel.acceptTimeBehind() },
            dismissText = stringResource(R.string.wx_cancel),
            onDismissConfirm = { viewModel.dismissTimeBehind() },
        )
    }

    val chat = openChatId?.let { id -> data.chat(id) }
    // 窗口开没开以这里为准，同步给 VM：VM 据此决定新到的消息算已读还是未读。进窗口的
    // 路径有好几条（列表、顶栏「+」发消息、通讯录资料页、全局横幅），以前各调各的
    // openChat，漏调的那几条让 VM 以为窗口关着——窗口里生成的回复全记成未读。
    LaunchedEffect(openChatId) {
        val id = openChatId
        if (id == null) viewModel.closeChat() else viewModel.openChat(id)
    }
    // 返回键优先级 = 叠层顺序的逆序（后组合的 BackHandler 优先）：这里的声明顺序跟下方
    // 推入层的组合顺序（从下到上）对齐——模块层（附近 → 地图）在最下、聊天窗口叠在模块层上、
    // 朋友圈/媒体库再往上、剧情分支与攻略再往上（2026-12-28 叠层改序后同步重排）。
    // 模块页/资料页等页面内部还会注册更靠后的条件返回键，天然优先于这里的各层关闭键。
    BackHandler(enabled = showNearby) { showNearby = false }
    BackHandler(enabled = showMap) { showMap = false }
    // The chat window is in-page state, not a nav destination: system back closes it first.
    // Leaving it means what arrives next is unread again.
    BackHandler(enabled = chat != null) { openChatId = null }
    // 聊天窗上的地图推层（2026-12-29）：声明在聊天关闭键之后——两层同时开着时 back 先收地图、
    // 再按才关聊天，正好是「从地图返回回到聊天框」。
    BackHandler(enabled = showChatMap) { showChatMap = false }
    // 朋友圈：全屏接管（盖住顶栏和 tab 栏），back 先关它。
    BackHandler(enabled = showMoments) { showMoments = false }
    // 媒体库；页面内部的预览/选择层自己再注册更靠后的 BackHandler，先关内层。
    BackHandler(enabled = showMediaLibrary) { showMediaLibrary = false }
    // 剧情分支各层（组合在朋友圈/媒体库之上，内层页面 BackHandler 更靠后优先）。
    BackHandler(enabled = branchCreateId.isNotBlank()) { branchCreateId = ""; branchCreateShowCtx = false }
    BackHandler(enabled = showBranchList) { showBranchList = false; branchListShowCtx = false }
    BackHandler(enabled = branchWindowId != null) { branchWindowId = null }
    // 攻略各层组合在资料页之上：资料页打开攻略时已让出返回键。链：预览 → 详情 → 总览；
    // 设置页最优先关闭。
    BackHandler(enabled = crushContactId != null) { crushContactId = null }
    BackHandler(enabled = crushPreview) { crushPreview = false }
    BackHandler(enabled = crushOverview && crushContactId == null) { crushOverview = false }
    BackHandler(enabled = crushSettings) { crushSettings = false }

    // 预览子页打开时加载一次（与正式请求同一条拼装路径，不发请求）。
    LaunchedEffect(crushPreview) {
        if (!crushPreview) return@LaunchedEffect
        val id = crushContactId ?: lastCrushContactId
        if (id == null) {
            crushPreview = false
            return@LaunchedEffect
        }
        crushPreviewLoading = true
        crushPreviewData = null
        viewModel.loadRelationshipPreview(id) { result ->
            crushPreviewData = result
            crushPreviewLoading = false
        }
    }
    // 全局横幅点了朋友圈动态：跳进微信并直接打开朋友圈子页。
    val openMomentsRequest by viewModel.openMomentsRequest.collectAsState()
    LaunchedEffect(openMomentsRequest) {
        if (openMomentsRequest > 0) {
            showMoments = true
            viewModel.consumeOpenMomentsRequest()
        }
    }
    // 全局横幅点了某聊天的消息：跳进微信并直接打开那个窗口（清未读走下面的 openChatId 同步）。
    val openChatRequest by viewModel.openChatRequest.collectAsState()
    LaunchedEffect(openChatRequest) {
        val id = openChatRequest ?: return@LaunchedEffect
        openChatId = id
        viewModel.consumeOpenChatRequest()
    }
    // 模块推入层（附近动态「发消息」/ 活动「进群」）请求跳到某个聊天：只打开聊天窗口。
    // 2026-12-28 叠层改序后聊天窗口在根层盖在模块页上面，关掉聊天天然回到模块页
    // （以前得先关掉模块层、再把 tab 拨回聊天列表，来源页就丢了）。
    val openChatFromModule: (String) -> Unit = { chatId ->
        openChatId = chatId
    }

    // 推入层在 Scaffold 之上：进窗口 / 朋友圈从右滑入，退出滑回（WxSlideOver）。
    // 退场动画期间目标已清空，用最后一次的非空值把页面撑住滑完。
    var lastChatId by rememberSaveable { mutableStateOf<String?>(null) }
    if (chat != null) lastChatId = chat.id

    Box(Modifier.fillMaxSize()) {
        Scaffold(
        containerColor = Wx.bg0,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        // Tapping the notice anywhere dismisses it (the sticky ones have no button of their own).
        snackbarHost = {
            SnackbarHost(snackbar) { data ->
                Snackbar(data, modifier = Modifier.clickable { data.dismiss() })
            }
        },
        topBar = {
            // 「我」的子页推入时顶栏整个让位：子页自己的 WxTopBar 直接顶到状态栏下。
            if (!(tab == 3 && meSubPage.value.isNotEmpty())) {
            // 正版样式：微信页标题带全量未读数（小一号灰字），其余页只有标题。
            // 未读 / 红点只算主列表：陌生人临时会话不挂主列表角标（§5）。
            val chatUnread = data.mainChats.sumOf { it.unread }
            val title = stringResource(
                when (tab) {
                    0 -> R.string.wx_tab_chats
                    1 -> R.string.wx_tab_contacts
                    2 -> R.string.wx_tab_discover
                    else -> R.string.wx_tab_me
                },
            )
            val titleAnnotated = if (tab == 0 && chatUnread > 0) {
                androidx.compose.ui.text.buildAnnotatedString {
                    append(title)
                    withStyle(
                        androidx.compose.ui.text.SpanStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                            color = Wx.fg1,
                        ),
                    ) { append("($chatUnread)") }
                }
            } else {
                null
            }
            WxTopBar(
                title = title,
                titleAnnotated = titleAnnotated,
                actions = {
                    when (tab) {
                        0 -> WechatChatListMenu(
                            viewModel, data,
                            onOpenChat = { openChatId = it },
                            onOpenProfile = { profileContactId = it },
                        )
                        1 -> WechatChatListMenu(
                            viewModel, data,
                            onOpenChat = { openChatId = it },
                            onOpenProfile = { profileContactId = it },
                        )
                        else -> Unit
                    }
                },
            )
            }
        },
        bottomBar = {
            WxTabBar(
                items = listOf(
                    WxTabSpec(stringResource(R.string.wx_tab_chats), WxIcChats, WxIcChatsFilled),
                    WxTabSpec(stringResource(R.string.wx_tab_contacts), WxIcContacts, WxIcContactsFilled),
                    WxTabSpec(stringResource(R.string.wx_tab_discover), WxIcDiscover, WxIcDiscoverFilled),
                    WxTabSpec(stringResource(R.string.wx_tab_me), WxIcMe, WxIcMeFilled),
                ),
                selected = tab,
                onSelect = { tab = it },
                badge = { index ->
                    when (index) {
                        0 -> data.mainChats.sumOf { it.unread }
                        // 发现（2026-12-28 单源化）：动态未读数；无数字红点 = 发现页任一入口行有灯
                        // （附近的人 / 地图待规划地名 / 剧情分支）。灯亮必有出处，内容消费后自然灭。
                        2 -> maxOf(data.momentsUnread, if (wxDiscoverDotState(data, branchHasActivity).any) 1 else 0)
                        else -> 0
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            // 左右滑动切换 tab（正版微信没有、这里按需求加）：pager 与 tab 双向同步。
            val pagerState = androidx.compose.foundation.pager.rememberPagerState(
                initialPage = tab,
                pageCount = { 4 },
            )
            LaunchedEffect(tab) {
                if (pagerState.targetPage != tab || pagerState.currentPage != tab) {
                    pagerState.animateScrollToPage(tab)
                }
            }
            LaunchedEffect(pagerState) {
                androidx.compose.runtime.snapshotFlow { pagerState.settledPage }.collect { page ->
                    if (page != tab) tab = page
                }
            }
            // 底部「发现」灯不再需要「切 tab 清零」：灯由发现页各入口的内容现算，
            // 内容消费后自然灭（2026-12-28 删掉 discoverDot 事件灯）。
            androidx.compose.foundation.pager.HorizontalPager(
                state = pagerState,
                // 「我」的子页开着时暂停手势切页：滑走会丢掉子页状态。
                userScrollEnabled = meSubPage.value.isEmpty(),
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                when (page) {
                    0 -> WechatChatListPage(viewModel, data, onOpen = { openChatId = it }, onSetTime = { showTimeDialog = true })
                    1 -> WechatContactsPage(
                        viewModel = viewModel,
                        data = data,
                        onOpen = { openChatId = it },
                        onOpenOverview = { crushOverview = true },
                        onOpenRelationship = { crushContactId = it },
                        onOpenProfile = { profileContactId = it },
                    )
                    2 -> WechatDiscoverPage(
                        viewModel,
                        onOpenMoments = { showMoments = true },
                        onOpenMediaLibrary = { showMediaLibrary = true },
                        onOpenMap = { showMap = true },
                        onOpenNearby = { showNearby = true },
                        onOpenStoryBranch = {
                            branchListShowCtx = false
                            showBranchList = true
                        },
                        branchActivity = branchHasActivity,
                    )
                    else -> WechatMePage(viewModel, meSubPage)
                }
            }
            // A message that arrived in another window while the user is here: a banner at the
            // top, like WeChat's own in-app notice. Tap to open that chat.
            val notice by viewModel.notice.collectAsState()
            notice?.let { current ->
                NewMessageBanner(
                    notice = current,
                    data = data,
                    onDismiss = { viewModel.dismissNotice() },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    onClick = {
                        viewModel.dismissNotice()
                        openChatId = current.chatId
                    },
                )
            }
            // 朋友圈生成成功：页内也走全局横幅样式（点它回朋友圈子页）。
            val momentsNotice by viewModel.globalNotices.collectAsState()
            momentsNotice.filter { it.key == WechatViewModel.MOMENTS_NOTICE_KEY }.forEach { current ->
                WxBanner(
                    token = current.seq,
                    avatar = {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(WxDim.AVATAR_CORNER.dp))
                                .background(Wx.moments),
                            contentAlignment = Alignment.Center,
                        ) {
                            WxIcon(WxIcMoments, Color.White, modifier = Modifier.size(22.dp))
                        }
                    },
                    title = current.title,
                    preview = current.preview,
                    badge = current.count,
                    onDismiss = { viewModel.dismissGlobalNotice(current.seq) },
                    onClick = {
                        viewModel.dismissGlobalNotice(current.seq)
                        viewModel.requestOpenMoments()
                        showMoments = true
                    },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            // 附近的人刷新有变化（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §5.7）：页内横幅（点它进
            // 附近的人页）。用户正停在附近的人页时不弹——汇总条已在眼前；全局宿主照常兜底。
            if (!showNearby) {
                momentsNotice.filter { it.key == WechatViewModel.NEARBY_REFRESH_NOTICE_KEY }.forEach { current ->
                    WxBanner(
                        token = current.seq,
                        avatar = {
                            Box(
                                Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(WxDim.AVATAR_CORNER.dp))
                                    .background(Wx.brand.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                WxIcon(WxIcNearby, Wx.brand, modifier = Modifier.size(22.dp))
                            }
                        },
                        title = current.title,
                        preview = current.preview,
                        badge = current.count,
                        onDismiss = { viewModel.dismissGlobalNotice(current.seq) },
                        onClick = {
                            viewModel.dismissGlobalNotice(current.seq)
                            showNearby = true
                        },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
        // 叠层顺序（2026-12-28 改序，从下到上）：模块层（附近 → 地图）→ 聊天窗口 → 朋友圈
        // → 媒体库 → 剧情分支 → …。要点：
        //   ① 附近卡片「看位置」不再先关附近页——地图叠在它上面，返回直接退回附近（页签 /
        //      筛选 / 滚动都还活着）；「去地图」同理。
        //   ② 从模块页「发消息」打开的聊天窗口盖在模块页之上，关掉聊天回到来源模块页。
        //   ③ 聊天里点朋友圈通知仍是朋友圈盖在聊天上；资料页 / 攻略 / 通话照旧在最上。
        // 与上方 BackHandler 的声明顺序保持一致（后组合的返回键优先）。
        WxSlideOver(visible = showNearby) {
            WechatNearbyPage(
                viewModel,
                onBack = { showNearby = false },
                // 聊天窗口盖住本页时（本页还活着、在下面）让出返回键与错误流。
                chatOpen = openChatId != null,
                onStoryInput = onStoryInput,
                onOpenChat = openChatFromModule,
                onOpenStoryBranch = { kind, id ->
                    branchCreateKind = kind
                    branchCreateId = id
                },
                onOpenBranchWindow = { branchWindowId = it },
                onOpenLocation = { personId ->
                    mapFocusPersonId = personId
                    mapFocusNonce++
                    showMap = true
                },
                // 地图还没生成时附近页三按钮的统一提醒 → 「去地图」在地图上叠开，生成一次。
                onOpenMap = { showMap = true },
                // 活动参与人里的纯好友联系人：资料页是屏幕级推层，盖在附近页上（本层不用收）。
                onOpenContactProfile = { profileContactId = it },
                // 附近/临时会话里的位置气泡点击（2026-12-30）：与正式聊天同一套接线——
                // 已规划地点带聚焦跳本层之上的地图，未生成 / 待规划走裸开地图。
                onOpenLocationInMap = { placeName, label, personKey ->
                    chatMapFocusPlace = placeName
                    chatMapFocusKey = personKey
                    chatMapFocusLabel = label
                    chatMapFocusNonce++
                    showChatMap = true
                },
                onOpenChatMap = { showChatMap = true },
            )
        }
        // 地图：叠在附近页之上（同上）。
        WxSlideOver(visible = showMap) {
            WechatMapPage(
                viewModel,
                onBack = { showMap = false },
                onEncounterOpening = onStoryInput,
                onOpenChat = openChatFromModule,
                onOpenProfile = { profileContactId = it },
                onOpenStoryBranch = { kind, id ->
                    branchCreateKind = kind
                    branchCreateId = id
                },
                onOpenBranchWindow = { branchWindowId = it },
                // 地图里内嵌的附近页「看位置」：关掉内嵌页、本图聚焦这个人（2026-12-28）。
                onFocusPerson = { personId ->
                    mapFocusPersonId = personId
                    mapFocusNonce++
                },
                // 聊天窗口盖在本图上时，内嵌附近页让出返回键/错误流。
                chatOpen = openChatId != null,
                focusPersonId = mapFocusPersonId,
                focusNonce = mapFocusNonce,
                // 地图消费过一次聚焦就清掉：「跳转那次有效」，之后从任何入口进图都不再定点。
                onFocusConsumed = { mapFocusPersonId = null },
            )
        }
        // 聊天窗口：盖在模块层之上，关掉后回到打开它的页面（模块页或 tab 本体）。
        WxSlideOver(visible = chat != null) {
            val shown = chat ?: lastChatId?.let { id -> data.chat(id) }
            if (shown != null) {
                WechatChatWindow(
                    viewModel = viewModel,
                    data = data,
                    chat = shown,
                    generating = shown.id in busyChats,
                    onBack = { openChatId = null },
                    onSetTime = { showTimeDialog = true },
                    onOpenProfile = { profileContactId = it },
                    onOpenRelationship = { crushContactId = it },
                    onOpenStoryBranch = { kind, id ->
                        branchCreateKind = kind
                        branchCreateId = id
                        branchCreateShowCtx = false
                    },
                    onOpenBranchWindow = { branchWindowId = it },
                    // 位置气泡点击（2026-12-29）：已规划地点 → 带聚焦跳本层之上的地图；其余
                    // 情况（地图未生成 / 待规划）窗口自己弹提示，确认后走 onOpenChatMap 裸开地图。
                    onOpenLocationInMap = { placeName, label, personKey ->
                        chatMapFocusPlace = placeName
                        chatMapFocusKey = personKey
                        chatMapFocusLabel = label
                        chatMapFocusNonce++
                        showChatMap = true
                    },
                    onOpenChatMap = { showChatMap = true },
                )
            }
        }
        // 聊天窗上的地图（2026-12-29）：盖在聊天窗口之上、朋友圈 / 媒体库 / 分支 / 资料页之下
        // （从这层「发消息」等出口先把本层收掉，聊天层在下面，关掉地图天然回聊天）。
        // 与模块层地图互斥开关：两份实例不同时可见，共享 viewModel 状态没有冲突。
        WxSlideOver(visible = showChatMap) {
            WechatMapPage(
                viewModel,
                onBack = { showChatMap = false },
                onEncounterOpening = onStoryInput,
                // 地图里「发消息」：先收本层再开聊天——聊天层在本层下面，不收会被盖住。
                onOpenChat = { chatId ->
                    showChatMap = false
                    openChatFromModule(chatId)
                },
                onOpenProfile = { profileContactId = it },
                onOpenStoryBranch = { kind, id ->
                    branchCreateKind = kind
                    branchCreateId = id
                },
                onOpenBranchWindow = { branchWindowId = it },
                // 内嵌附近页「看位置」：关掉内嵌页、本图聚焦这个人（2026-12-28）。
                onFocusPerson = { personId ->
                    mapFocusPersonId = personId
                    mapFocusNonce++
                },
                focusPlaceName = chatMapFocusPlace,
                focusPersonKey = chatMapFocusKey,
                focusLabel = chatMapFocusLabel,
                focusNonce = chatMapFocusNonce,
                // 聚焦消费过就清掉：下次裸开地图不再定点到上一次的地点。
                onFocusConsumed = { chatMapFocusPlace = null },
            )
        }
        WxSlideOver(visible = showMoments) {
            WechatMomentsPage(viewModel, data, onBack = { showMoments = false })
        }
        // 媒体库：同上，全屏推入层。
        WxSlideOver(visible = showMediaLibrary) {
            val gallerySession by viewModel.sessionId.collectAsState()
            val close = { showMediaLibrary = false }
            app.tellev.feature.plugins.GalleryModule("wechat/media", gallerySession, "all", close) { album, delete ->
                WechatMediaLibraryPage(viewModel, data, album, delete, onBack = close)
            }
        }
        // 剧情分支：创建页 / 列表页 / 窗口（各自全屏推入层，盖在聊天窗口与模块页之上）。
        // 上下文设置里「前往设置」的出口：设置子页在「我」tab 里，只能先收起分支层（以及
        // 它盖着的聊天窗口 / 模块层）过去——跳之前把现场记进 settingsReturn*，回程整场恢复
        // （下方 LaunchedEffect），分支页重建时上下文面板（branch*ShowCtx）还开着，仍落在原面板。
        val openWechatSettings: (String) -> Unit = { page ->
            settingsReturnTab = tab
            settingsReturnChatId = openChatId
            settingsReturnBranchId = branchCreateId
            settingsReturnBranchList = showBranchList
            // 2026-12-28：模块层也要收——否则设置子页被仍开在最上面的附近/地图盖住。
            settingsReturnNearby = showNearby
            settingsReturnMap = showMap
            settingsReturnChatMap = showChatMap
            branchCreateId = ""
            showBranchList = false
            openChatId = null
            showNearby = false
            showMap = false
            showChatMap = false
            tab = 3
            meSubPage.value = page
        }
        // 「前往设置」的回程：设置子页一关（meSubPage 清空）且有待恢复现场，就切回原 tab、
        // 复原聊天窗口、模块层与分支层——上下文面板状态一路没动，重建的分支页直接落在原面板上。
        LaunchedEffect(meSubPage.value) {
            if (meSubPage.value.isEmpty() && settingsReturnTab >= 0) {
                tab = settingsReturnTab
                openChatId = settingsReturnChatId
                // 先模块层（附近 → 地图），再分支层：组合顺序保证分支仍盖在模块页上面。
                showNearby = settingsReturnNearby
                showMap = settingsReturnMap
                showChatMap = settingsReturnChatMap
                branchCreateId = settingsReturnBranchId
                showBranchList = settingsReturnBranchList
                settingsReturnTab = -1
                settingsReturnChatId = null
                settingsReturnBranchId = ""
                settingsReturnBranchList = false
                settingsReturnNearby = false
                settingsReturnMap = false
                settingsReturnChatMap = false
            }
        }
        if (branchCreateId.isNotBlank()) lastBranchCreateTarget = branchCreateKind to branchCreateId
        WxSlideOver(visible = branchCreateId.isNotBlank()) {
            val target = (if (branchCreateId.isNotBlank()) branchCreateKind to branchCreateId else null)
                ?: lastBranchCreateTarget
            if (target != null && target.second.isNotBlank()) {
                WxStoryBranchCreatePage(
                    viewModel = viewModel,
                    protagonistKind = target.first,
                    protagonistId = target.second,
                    onBack = {
                        branchCreateId = ""
                        branchCreateShowCtx = false
                    },
                    onCreated = { branchId ->
                        branchCreateId = ""
                        branchCreateShowCtx = false
                        branchWindowId = branchId
                    },
                    onOpenSettings = openWechatSettings,
                    showCtx = branchCreateShowCtx,
                    onShowCtx = { branchCreateShowCtx = it },
                )
            }
        }
        WxSlideOver(visible = showBranchList) {
            WxStoryBranchListPage(
                viewModel = viewModel,
                onBack = {
                    showBranchList = false
                    branchListShowCtx = false
                },
                onOpenBranch = { branchId -> branchWindowId = branchId },
                controllers = branchControllers,
                onBranchDeleted = { branchId ->
                    branchControllers.remove(branchId)?.let { runCatching { it.dispose() } }
                },
                onOpenSettings = openWechatSettings,
                showCtx = branchListShowCtx,
                onShowCtx = { branchListShowCtx = it },
            )
        }
        if (branchWindowId != null) lastBranchWindowId = branchWindowId
        WxSlideOver(visible = branchWindowId != null, swipeBack = { branchWindowId = null }) {
            val shownBranchId = branchWindowId ?: lastBranchWindowId
            if (!shownBranchId.isNullOrBlank()) {
                val controller = branchControllers.getOrPut(shownBranchId) {
                    StoryBranchController(
                        branchId = shownBranchId,
                        dataStore = graph.dataStore,
                        providerRegistry = graph.providerRegistry,
                        promptEngine = graph.promptEngine,
                        extensionHost = graph.extensionHost,
                        secretStore = graph.secretStore,
                        wechatData = { viewModel.data.value },
                        wechatSettings = { viewModel.settings.value },
                        runWechatTask = { payload, task ->
                            viewModel.comms.runModuleTask(viewModel.sessionId.value.orEmpty(), payload, task)
                        },
                        appendMainFloor = { sessionId, message -> onAppendMainFloor(sessionId, message) },
                        removeMainFloor = { sessionId, messageId -> onRemoveMainFloor(sessionId, messageId) },
                        // 分支落盘/合并/撤销 → 推进修订号，正文聊天页据此刷新常驻横幅。
                        onBranchChanged = { graph.wechatBranchRevision.value += 1 },
                        // 分支楼层的 <location> 声明 → 地图（2026-12-28）：窗口里写的位置
                        // 与地图 / 附近页实时一致，新生地名同样亮「规划新地点」红点。
                        onStoryFloors = { baseSessionId, messages, allowedContacts, allowedNearby ->
                            viewModel.onBranchStoryFloors(baseSessionId, messages, allowedContacts, allowedNearby)
                        },
                    )
                }
                LaunchedEffect(controller) { controller.load() }
                WxStoryBranchWindow(
                    viewModel = viewModel,
                    controller = controller,
                    onBack = { branchWindowId = null },
                )
            }
        }
        // 视频通话全屏页：排在聊天窗口/朋友圈/媒体库之上、资料页之下——通话页里点头像
        // 打开的资料页要能盖住通话页；最小化小窗留在最后单独组合（浮在资料页之上）。
        activeCall?.let { call ->
            if (!call.minimized) {
                WechatVideoCallPage(
                    state = VideoCallPageState.InCall(
                        callId = call.callId,
                        contactId = call.contactId,
                        startedElapsed = call.startedElapsed,
                        endedNotice = call.endedNotice,
                        summary = call.summary,
                        topicCards = call.topicCards,
                        muted = call.muted,
                        camRear = call.camRear,
                        covered = call.covered,
                        xrayOn = call.xrayOn,
                    ),
                    data = data,
                    chat = data.chat(call.chatId),
                    dataRoot = dataRoot,
                    generating = callBusyChatId == call.chatId,
                    frameBusy = callFrameBusy,
                    xrayBusy = callXrayBusy,
                    propFxQueue = callPropFxQueue,
                    onConsumePropFx = { viewModel.consumeCallPropFx(it) },
                    settings = settings,
                    onSaveSettings = { viewModel.saveSettings(it) },
                    onSend = { viewModel.sendCallMessage(it) },
                    onCallAction = { viewModel.sendCallAction(it) },
                    onGenerateReply = { viewModel.generateCallReply() },
                    onCancelReply = { viewModel.cancelCallRound() },
                    callReplyDurationSec = callReplyDurations[call.callId],
                    onDismissCallReplyDuration = { viewModel.dismissCallReplyDuration(call.callId) },
                    onHangUp = { viewModel.hangUpVideoCall() },
                    onMinimize = { viewModel.minimizeVideoCall() },
                    onToggleMute = { viewModel.setCallMuted(it) },
                    onRearCamera = { rear, target -> viewModel.setCallCameraRear(rear, target) },
                    onScreenshot = { viewModel.sendCallScreenshot() },
                    onToggleCover = { viewModel.setCallCovered(it) },
                    onSendProp = { id, count -> viewModel.sendCallProp(id, count) },
                    onToggleXrayOn = { viewModel.toggleCallXray() },
                    onSaveCallBackground = { bytes, ext -> viewModel.saveCallBackground(call.contactId, bytes, ext) },
                    onClearCallBackground = { viewModel.clearCallBackground(call.contactId) },
                    onEditMessage = { id, text, inner -> viewModel.editMessage(call.chatId, id, text, inner) },
                    onDeleteMessage = { viewModel.deleteMessage(call.chatId, it) },
                    onOpenProfile = { profileContactId = it },
                )
            }
        }
        // 联系人资料页：推在攻略各层之前——资料页里的「攻略进度」打开的攻略页盖在资料页上，
        // back 退回资料页时未保存的草稿还在。退场动画期间用最后一次的非空 id 撑住滑完。

        if (profileContactId != null) lastProfileContactId = profileContactId
        WxSlideOver(visible = profileContactId != null) {
            val shownContactId = profileContactId ?: lastProfileContactId
            if (shownContactId != null) {
                WechatContactProfilePage(
                    viewModel = viewModel,
                    data = data,
                    contactId = shownContactId,
                    onBack = { profileContactId = null },
                    onOpenChat = { openChatId = it },
                    onOpenRelationship = { crushContactId = it },
                    onOpenMoments = { contactMomentsId = it },
                    // 攻略各层盖在资料页上时，back 先给它们（根层的 BackHandler 组合在更早，资料页的会抢）。
                    backEnabled = crushContactId == null && !crushPreview && !crushSettings,
                )
            }
        }
        // 联系人的「TA 的朋友圈」：盖在资料页上（照资料页的推层模式；退场动画用最后一次 id 撑住）。
        // V3 §5.1：与附近的人共用同一个个人页（contactId 模式读主流），带滑返手势。
        if (contactMomentsId != null) lastContactMomentsId = contactMomentsId
        WxSlideOver(visible = contactMomentsId != null, swipeBack = { contactMomentsId = null }) {
            // 本页自己的返回键（2026-12-28 补）：此前没注册，系统返回会落到下面资料页的
            // BackHandler 上——资料页被悄悄关掉、本页悬空，再按一次直接退出微信。
            // 页内注册晚于资料页，天然优先；评论层再晚于它（WxPersonMomentsPage 里注册）。
            BackHandler { contactMomentsId = null }
            val shownMomentsId = contactMomentsId ?: lastContactMomentsId
            if (shownMomentsId != null) {
                WxPersonMomentsPage(
                    viewModel = viewModel,
                    data = data,
                    contactId = shownMomentsId,
                    onBack = { contactMomentsId = null },
                )
            }
        }
        // 攻略总览 → 单联系人详情：两层各自滑入滑出；详情后组合盖在上面。
        WxSlideOver(visible = crushOverview && crushContactId == null) {
            WechatCrushOverviewPage(
                viewModel = viewModel,
                data = data,
                onBack = { crushOverview = false },
                onOpen = { crushContactId = it },
                onOpenSettings = { crushSettings = true },
            )
        }
        // 攻略分析设置：从总览 ⋯ 进入，组合在总览层之后（盖住它）。
        WxSlideOver(visible = crushSettings) {
            WechatRelSettingsPage(
                viewModel = viewModel,
                settings = settings,
                onBack = { crushSettings = false },
            )
        }
        // 退场动画期间目标已清空，用最后一次的非空 id 把页面撑住滑完（照聊天窗口的写法）。
        if (crushContactId != null) lastCrushContactId = crushContactId
        WxSlideOver(visible = crushContactId != null) {
            val shownContact = (crushContactId ?: lastCrushContactId)?.let { data.contact(it) }
            if (shownContact != null) {
                WechatCrushPage(
                    viewModel = viewModel,
                    data = data,
                    contact = shownContact,
                    onBack = { crushContactId = null },
                    onOpenPreview = { crushPreview = true },
                )
            }
        }
        // 上下文预览：推在详情层之后（盖住详情），back 先关预览再关详情。
        WxSlideOver(visible = crushPreview) {
            val shownContact = (crushContactId ?: lastCrushContactId)
            WechatRelPreviewPage(
                contactName = shownContact?.let { data.contact(it) }?.displayName().orEmpty(),
                loading = crushPreviewLoading,
                preview = crushPreviewData,
                onBack = { crushPreview = false },
            )
        }
        // 视频通话最小化悬浮小窗：留在最上层（盖住 tab/聊天/资料页等所有微信页面），
        // 点它回全屏；离开聊天窗口不挂断。
        activeCall?.let { call ->
            if (call.minimized) {
                // 小窗缩略图与全屏页同款昼夜滤镜（§8.4）：auto 按微信时间，固定值照设置。
                val miniDayPart = when (normalizeCallDayNight(settings.callDayNight)) {
                    WX_CALL_DAYNIGHT_DAY -> CallDayPart.DAY
                    WX_CALL_DAYNIGHT_NIGHT -> CallDayPart.NIGHT
                    else -> WechatTimeFormat.callDayPart(data.nowMillis)
                }
                WechatMinimizedCall(
                    call = call,
                    data = data,
                    dataRoot = dataRoot,
                    dayPart = miniDayPart,
                    onExpand = { viewModel.expandVideoCall() },
                    onHangUp = { viewModel.hangUpVideoCall() },
                    onReplySeen = { viewModel.clearCallReplyNotice() },
                )
            }
        }
    }
}

/**
 * 无会话遮罩：微信底色 95% 不透明的 scrim 盖住整页，此时不渲染任何微信 UI，底下仅
 * 隐约透出宿主的 app 页面；点击遮罩任意位置或左上角返回键离开微信，居中是提示说明。
 */
@Composable
private fun WxNoSessionScrim(message: String, onExit: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier) {
        Box(
            Modifier
                .matchParentSize()
                .background(Wx.bg0.copy(alpha = 0.95f))
                .clickable(onClick = onExit),
        )
        Box(
            Modifier
                .statusBarsPadding()
                .padding(start = 4.dp, top = 4.dp)
                .size(44.dp)
                .clickable(onClick = onExit),
            contentAlignment = Alignment.Center,
        ) {
            WxIcon(
                WxIcBack,
                tint = Wx.fg0,
                modifier = Modifier.size(24.dp),
                contentDescription = stringResource(R.string.wx_mask_back),
            )
        }
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            WxIcon(WxIcChats, Wx.fg1, modifier = Modifier.size(56.dp))
            Spacer(Modifier.height(16.dp))
            Text(
                message,
                fontSize = 15.sp,
                color = Wx.fg1,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
        }
    }
}

/**
 * In-app notice for a message that arrived in a window the user is not looking at. Goes away
 * on its own after a few seconds, or when tapped (which opens that window).
 */
@Composable
private fun NewMessageBanner(
    notice: WechatViewModel.NewMessageNotice,
    data: WechatData,
    onDismiss: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    WxBanner(
        token = notice.seq,
        avatar = {
            val contact = data.chat(notice.chatId)?.takeIf { it.type == WX_CHAT_SINGLE }?.contactId
            if (contact != null) {
                WxContactAvatar(data = data, contactId = contact, size = 36.dp)
            } else {
                data.chat(notice.chatId)?.let { WxAvatarBox(data = data, chat = it, size = 36.dp) }
            }
        },
        title = notice.title,
        preview = notice.preview,
        badge = data.chat(notice.chatId)?.unread?.coerceAtLeast(1) ?: 1,
        onDismiss = onDismiss,
        onClick = onClick,
        modifier = modifier,
    )
}

// ----------------------------------------------------------------------
// Chat list page
// ----------------------------------------------------------------------

@Composable
internal fun WechatChatListPage(
    viewModel: WechatViewModel,
    data: WechatData,
    onOpen: (String) -> Unit,
    onSetTime: () -> Unit = {},
) {
    val timeSync by viewModel.timeSync.collectAsState()
    // 点聊天列表头像看大图：复用聊天图片的全屏查看器。
    val graph = LocalTellevGraph.current
    val dataRoot = remember(graph) { graph.dataStore.layout.root.toFile() }
    var lightboxRecord by remember { mutableStateOf<MediaRecord?>(null) }
    lightboxRecord?.let { record ->
        app.tellev.feature.chat.MediaLightbox(
            record = record,
            dataRoot = dataRoot,
            defaultSound = false,
            onDismiss = { lightboxRecord = null },
        )
    }
    val yesterday = stringResource(R.string.wx_time_yesterday)
    val locale = Locale.getDefault()
    // 「现在」一律用手机的共享时钟；未同步时回退系统时间。
    val nowMillis = timeSync.clockMillis.takeIf { app.tellev.core.wechat.wxTimeKnown(it) } ?: System.currentTimeMillis()
    val chats = data.mainChats.sortedWith(
        compareByDescending<WxChat> { it.pinned }
            .thenByDescending { it.messages.lastOrNull()?.createdAtMillis ?: 0L },
    )
    if (chats.isEmpty()) {
        Column(Modifier.fillMaxSize().background(Wx.bg0)) {
            WechatClockHeader(timeSync, viewModel, onSetTime, data.contacts.isNotEmpty(), Modifier.padding(vertical = 6.dp))
            EmptyHint(stringResource(R.string.wx_empty_chats))
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().background(Wx.bg0)) {
        item(key = "phone-clock") {
            WechatClockHeader(timeSync, viewModel, onSetTime, data.contacts.isNotEmpty(), Modifier.padding(vertical = 6.dp))
        }
        itemsIndexed(chats, key = { _, chat -> chat.id }) { index, chat ->
            WechatChatRow(
                data, chat, locale, yesterday, nowMillis,
                onAvatarClick = {
                    // 单聊头像点开看大图；群头像是九宫格没有单张图，点了照旧进聊天。
                    if (chat.type == WX_CHAT_SINGLE) {
                        data.contact(chat.contactId)?.let { contact ->
                            wxAvatarMediaRecord(contact)?.let { lightboxRecord = it }
                        }
                    } else {
                        onOpen(chat.id)
                    }
                },
                // 长按列表行弹深色小菜单「删除」，二次确认后删整段聊天记录（联系人保留）。
                onDelete = { viewModel.deleteChat(chat.id) },
            ) { onOpen(chat.id) }
            // 分割线从头像右缘（64dp）开始，只在行与行之间（最后一行不画）
            if (index != chats.lastIndex) {
                Box(
                    Modifier
                        .padding(start = 64.dp)
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(Wx.line),
                )
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun WechatChatRow(
    data: WechatData,
    chat: WxChat,
    locale: Locale,
    yesterdayLabel: String,
    nowMillis: Long,
    onAvatarClick: () -> Unit = {},
    onDelete: () -> Unit = {},
    onClick: () -> Unit,
) {
    val name = data.chatDisplayName(chat).ifBlank { stringResource(R.string.wx_chat_unnamed) }
    val last = chat.messages.lastOrNull()
    val preview = when (last?.type) {
        WX_MSG_IMAGE -> stringResource(R.string.wx_preview_image)
        WX_MSG_VIDEO -> stringResource(R.string.wx_preview_video)
        WX_MSG_VOICE -> stringResource(R.string.wx_preview_voice)
        WX_MSG_REDPACKET -> stringResource(R.string.wx_preview_redpacket)
        WX_MSG_TRANSFER -> stringResource(R.string.wx_preview_transfer)
        WX_MSG_LOCATION -> stringResource(R.string.wx_preview_location)
        // A quote replies with ordinary text: show that, with a marker in front.
        WX_MSG_QUOTE -> stringResource(R.string.wx_preview_quote) + last.text
        WX_MSG_SYSTEM -> last.text
        WX_MSG_TEXT, null -> last?.text?.takeIf { it.isNotBlank() } ?: stringResource(R.string.wx_preview_none)
        else -> last.text
    }
    val senderPrefix = if (chat.type == WX_CHAT_GROUP && last != null && last.type in listOf(WX_MSG_TEXT, WX_MSG_QUOTE, WX_MSG_VOICE)) {
        val sender = if (last.senderId == "me") {
            data.userInfo.nickname
        } else {
            data.contact(last.senderId)?.displayName() ?: last.senderName
        }
        sender.ifBlank { "" }.let { if (it.isBlank()) "" else "$it: " }
    } else {
        ""
    }
    // 按压态：整行灰底（正版的按压反馈），不用 ripple 叠加。
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // 长按弹「删除」小菜单（与通讯录行长按同一套）：菜单贴着手指按压点出现。
    var menuOpen by remember { mutableStateOf(false) }
    var deleteConfirm by remember { mutableStateOf(false) }
    var rowBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var pressX by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { rowBounds = it.boundsInRoot() }
            .heightIn(min = WxDim.CHAT_ROW_HEIGHT.dp)
            .background(
                when {
                    pressed -> Wx.active
                    chat.pinned -> Wx.pinned
                    else -> Wx.bg2
                },
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    pressX = down.position.x
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.all { !it.pressed }) break
                    }
                }
            }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = { menuOpen = true },
            )
            .padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 未读徽标压在头像右上角，带白描边、微微探出角外（真微信的位置）。
        // 头像自己吃掉点击（看大图），整行的点击进聊天互不打架。
        Box(Modifier.clickable(onClick = onAvatarClick)) {
            WxAvatarBox(data = data, chat = chat, size = WxDim.AVATAR_LIST.dp)
            if (chat.unread > 0) {
                Box(modifier = Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp)) {
                    WxBadge(chat.unread, ring = true)
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name,
                fontSize = 17.sp,
                lineHeight = 22.sp,
                color = Wx.fg0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                senderPrefix + preview,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = Wx.fg1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                WechatTimeFormat.listTime(last?.createdAtMillis ?: 0L, nowMillis, locale, yesterdayLabel),
                fontSize = 12.sp,
                color = Wx.fg2,
            )
            // Sent but not answered yet: the user has to ask for the reply (or wait for the story).
            // 视频通话消息全不计入私聊待回复。
            val pending = app.tellev.core.wechat.WechatPromptKit.latestPrivateUserMessages(chat).size
            if (pending > 0) {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.wx_pending_marker, pending), fontSize = 11.sp, color = Wx.orange)
            }
        }
        // 菜单锚点取手指按下点附近的一小段（整行 bounds 的上下高度不变），贴在指尖上方。
        WxBubbleMenu(
            expanded = menuOpen,
            anchor = rowBounds?.let {
                with(density) {
                    androidx.compose.ui.geometry.Rect(
                        it.left + pressX - 12.dp.toPx(), it.top, it.left + pressX + 12.dp.toPx(), it.bottom,
                    )
                }
            },
            mine = false,
            onDismiss = { menuOpen = false },
        ) {
            WxBubbleMenuItem(stringResource(R.string.wx_delete), dangerous = true) {
                menuOpen = false
                deleteConfirm = true
            }
        }
    }
    if (deleteConfirm) {
        WxDialog(
            onDismiss = { deleteConfirm = false },
            text = stringResource(
                R.string.wx_delete_chat_confirm,
                name,
            ),
            confirmText = stringResource(R.string.wx_delete),
            onConfirm = {
                deleteConfirm = false
                onDelete()
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }
}

@Composable
internal fun EmptyHint(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = Wx.fg1, fontSize = 14.sp)
    }
}

// ----------------------------------------------------------------------
// The phone's clock: what the top of the page shows per sync state
// ----------------------------------------------------------------------

/**
 * The clock header of the phone, per [WechatViewModel.TimeSync]: the synced time (a tap
 * sets it by hand), or the loud banner that asks for a story round — and offers the ways
 * out (manual setting, AI inference, resync) — when the story has not dated the phone (S0)
 * or its newest floor carries no time tag (S1). An empty phone has no contact generation
 * behind it yet, and the banner says that first ([hasContacts]) — the buttons stay anyway:
 * the clock is the one thing a story-less phone can still be given.
 */
@Composable
internal fun WechatClockHeader(
    timeSync: WechatViewModel.TimeSync,
    viewModel: WechatViewModel,
    onSetTime: () -> Unit,
    hasContacts: Boolean = true,
    modifier: Modifier = Modifier,
) {
    when (timeSync.state) {
        WechatViewModel.TimeSyncState.SYNCED -> Text(
            stringResource(R.string.wx_chat_time_label, formatPhoneClock(timeSync.clockMillis)),
            fontSize = 12.sp,
            color = Wx.fg2,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = modifier
                .fillMaxWidth()
                .background(Wx.bg0)
                .clickable(onClick = onSetTime)
                .padding(vertical = 6.dp),
        )
        else -> {
            val aiBusy by viewModel.aiTimeBusy.collectAsState()
            WechatTimeBanner(
                stale = timeSync.state == WechatViewModel.TimeSyncState.STALE,
                clockText = if (app.tellev.core.wechat.wxTimeKnown(timeSync.clockMillis)) formatPhoneClock(timeSync.clockMillis) else "",
                hasContacts = hasContacts,
                busy = aiBusy,
                onSetTime = onSetTime,
                onInferTime = { viewModel.inferTime() },
                onResync = { viewModel.resyncStory() },
                modifier = modifier,
            )
        }
    }
}

/**
 * The orange banner: what is off about the phone's time, then the ways out — 手动设置时间
 * (primary), AI生成时间 (asks the model to date the story from its world books and floors)
 * and 重新同步. Shown only when the newest floor carries no dating at all — a floor dated by
 * wechat/moments blocks alone is synced quietly (the clock rule already takes the newest of
 * the three tags). Without contacts the text points at contact generation first; the buttons
 * stay: dating the phone by hand also writes the tag back into the story, so contacts can
 * come after. [busy] (AI inference running) swaps the buttons for a spinner.
 */
@Composable
internal fun WechatTimeBanner(
    stale: Boolean,
    clockText: String,
    hasContacts: Boolean,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    onSetTime: () -> Unit,
    onInferTime: () -> Unit,
    onResync: () -> Unit,
) {
    WxNoticeBar(
        text = when {
            !hasContacts -> stringResource(R.string.wx_time_unsynced_no_contacts)
            stale -> stringResource(R.string.wx_time_stale_banner, clockText)
            else -> stringResource(R.string.wx_time_unsynced_banner)
        },
        modifier = modifier,
        actionText = stringResource(R.string.wx_time_set_manually),
        onAction = onSetTime,
        secondaryText = stringResource(R.string.wx_time_ai_action),
        onSecondary = onInferTime,
        tertiaryText = stringResource(R.string.wx_time_resync),
        onTertiary = onResync,
        busy = busy,
    )
}

/**
 * Manual clock entry (the banner's / time row's dialog), picker-driven: a date row and a
 * time row, each opening the Material picker — no typing, no format errors. The story's
 * next dated floor wins over a hand-set time and may move the clock backwards; the set time
 * is also written back as the story's last AI floor's tag (the note says so).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WechatTimeDialog(
    visible: Boolean,
    initialMillis: Long,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
) {
    if (!visible) return
    // 从当前手机时钟（没有就是现实此刻）出发：控件只改它，不再手打格式。
    val seed = remember { java.util.Calendar.getInstance().apply {
        if (app.tellev.core.wechat.wxTimeKnown(initialMillis)) timeInMillis = initialMillis
    } }
    var dateMillis by remember {
        mutableStateOf(utcDateMillis(seed.get(java.util.Calendar.YEAR), seed.get(java.util.Calendar.MONTH), seed.get(java.util.Calendar.DAY_OF_MONTH)))
    }
    var hour by remember { mutableStateOf(seed.get(java.util.Calendar.HOUR_OF_DAY)) }
    var minute by remember { mutableStateOf(seed.get(java.util.Calendar.MINUTE)) }
    var showDate by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }
    val dateText = remember(dateMillis) {
        val utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = dateMillis }
        String.format(java.util.Locale.US, "%04d-%02d-%02d",
            utc.get(java.util.Calendar.YEAR), utc.get(java.util.Calendar.MONTH) + 1, utc.get(java.util.Calendar.DAY_OF_MONTH))
    }
    val timeText = String.format(java.util.Locale.US, "%02d:%02d", hour, minute)

    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_time_dialog_title),
        content = {
            Column {
                TimePickRow(stringResource(R.string.wx_time_pick_date), dateText) { showDate = true }
                TimePickRow(stringResource(R.string.wx_time_pick_time), timeText) { showTime = true }
                Text(
                    stringResource(R.string.wx_time_dialog_note),
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = Wx.fg1,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmText = stringResource(R.string.wx_save),
        onConfirm = { onConfirm(localMillis(dateMillis, hour, minute)) },
        dismissText = stringResource(R.string.wx_cancel),
    )

    if (showDate) {
        val state = rememberDatePickerState(initialSelectedDateMillis = dateMillis, yearRange = 1..3000)
        androidx.compose.material3.DatePickerDialog(
            onDismissRequest = { showDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { dateMillis = it }
                    showDate = false
                }) { Text(stringResource(R.string.wx_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showDate = false }) { Text(stringResource(R.string.wx_cancel)) }
            },
        ) { androidx.compose.material3.DatePicker(state = state) }
    }
    if (showTime) {
        WxClockWheelDialog(
            title = stringResource(R.string.wx_time_pick_time),
            hour = hour,
            minute = minute,
            hourLabel = stringResource(R.string.wx_time_wheel_hour),
            minuteLabel = stringResource(R.string.wx_time_wheel_minute),
            done = stringResource(R.string.wx_save),
            cancel = stringResource(R.string.wx_cancel),
            onConfirm = { h, m ->
                hour = h
                minute = m
                showTime = false
            },
            onDismiss = { showTime = false },
        )
    }
}

/** 时间弹窗里的一行：标签 + 当前值，整行可点开对应的选择器。 */
@Composable
private fun TimePickRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
    ) {
        Text(label, fontSize = 15.sp, color = Wx.fg1, modifier = Modifier.weight(1f))
        Text(value, fontSize = 15.sp, color = Wx.fg0, fontWeight = FontWeight.Medium)
        Text(" ›", fontSize = 15.sp, color = Wx.fg2)
    }
}

/** 本地年月日 → Material DatePicker 的 UTC 午夜毫秒（它的选中值按 UTC 记）。 */
private fun utcDateMillis(year: Int, month: Int, day: Int): Long =
    java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(year, month, day, 12, 0, 0)
    }.timeInMillis

/** DatePicker 的 UTC 毫秒 + 时分 → 本地毫秒。 */
private fun localMillis(dateMillis: Long, hour: Int, minute: Int): Long {
    val utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = dateMillis }
    return java.util.Calendar.getInstance().apply {
        clear()
        set(
            utc.get(java.util.Calendar.YEAR), utc.get(java.util.Calendar.MONTH), utc.get(java.util.Calendar.DAY_OF_MONTH),
            hour, minute, 0,
        )
    }.timeInMillis
}

// ----------------------------------------------------------------------
// Shared avatar resolution
// ----------------------------------------------------------------------

/** Group avatar: the member grid; single: peer avatar (联系人 or 附近人). */
@Composable
internal fun WxAvatarBox(data: WechatData, chat: WxChat, size: androidx.compose.ui.unit.Dp) {
    if (chat.type == WX_CHAT_GROUP) {
        WxGroupAvatar(data = data, chat = chat, size = size)
    } else {
        val nearbyPerson = data.nearbyPersonOfChat(chat)
        if (nearbyPerson != null) {
            WxAvatar(file = rememberNearbyAvatarFile(nearbyPerson), name = nearbyPerson.name, size = size)
        } else {
            WxContactAvatar(data = data, contactId = chat.contactId, size = size)
        }
    }
}

@Composable
internal fun WxContactAvatar(data: WechatData, contactId: String, size: androidx.compose.ui.unit.Dp) {
    val contact = data.contact(contactId)
    val file = rememberWxAvatarFile(contact)
    WxAvatar(
        file = file,
        name = contact?.displayName().orEmpty().ifBlank { "?" },
        size = size,
    )
}
