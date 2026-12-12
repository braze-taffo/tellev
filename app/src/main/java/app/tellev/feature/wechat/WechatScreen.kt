package app.tellev.feature.wechat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.WX_CHAT_GROUP
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_LOCATION
import app.tellev.core.wechat.WX_MSG_QUOTE
import app.tellev.core.wechat.WX_MSG_REDPACKET
import app.tellev.core.wechat.WX_MSG_SYSTEM
import app.tellev.core.wechat.WX_MSG_TRANSFER
import app.tellev.core.wechat.WX_MSG_VOICE
import app.tellev.core.wechat.WX_MSG_TEXT
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WechatData
import app.tellev.ui.theme.ThemeAccent
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WxChat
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
    /** 离开微信（无会话遮罩的返回键）：由宿主关闭覆盖层。 */
    onExit: () -> Unit = {},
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
    androidx.compose.runtime.CompositionLocalProvider(LocalWxPalette provides palette) {
        androidx.compose.material3.MaterialTheme(colorScheme = palette.toMaterialScheme()) {
            WechatScreenContent(viewModel, onOpenAppSettings, onExit)
        }
    }
}

@Composable
private fun WechatScreenContent(viewModel: WechatViewModel, onOpenAppSettings: () -> Unit, onExit: () -> Unit) {
    // App 级「使用微信」总开关：关闭时整页遮罩（不透明——功能关了底下没有内容可透），
    // 正文上下文也不注入任何微信内容。
    val enabled by viewModel.enabled.collectAsState()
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
    val busyChatId by viewModel.busyChatId.collectAsState()
    val error by viewModel.error.collectAsState()
    val timeSync by viewModel.timeSync.collectAsState()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    // 「我」tab 的子页（设置各页 / 资料编辑）：状态提在屏幕级，打开时外层顶栏让位
    // （见下方 topBar）、pager 暂停左右滑——子页于是盖住整个内容区，不再叠着「我」标题。
    val meSubPage = rememberSaveable { mutableStateOf("") }
    var openChatId by rememberSaveable { mutableStateOf<String?>(null) }
    var showMoments by rememberSaveable { mutableStateOf(false) }
    var showTimeDialog by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val skippedNotice by viewModel.skippedNotice.collectAsState()

    // One notice at a time: a new one replaces what is showing instead of queuing behind it
    // (a sticky one below would otherwise hold every later message back).
    LaunchedEffect(error) {
        error?.let {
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
        initialText = if (timeSync.clockMillis > 0L) formatPhoneClock(timeSync.clockMillis) else "",
        onDismiss = { showTimeDialog = false },
        onConfirm = { millis ->
            viewModel.setTimeManually(millis)
            showTimeDialog = false
        },
    )

    val chat = openChatId?.let { id -> data.chat(id) }
    // The chat window is in-page state, not a nav destination: system back closes it first.
    // Leaving it means what arrives next is unread again.
    BackHandler(enabled = chat != null) {
        viewModel.closeChat()
        openChatId = null
    }
    // 朋友圈与聊天窗口同级：全屏接管（盖住顶栏和 tab 栏），back 先关它。
    BackHandler(enabled = showMoments) { showMoments = false }
    // 全局横幅点了朋友圈动态：跳进微信并直接打开朋友圈子页。
    val openMomentsRequest by viewModel.openMomentsRequest.collectAsState()
    LaunchedEffect(openMomentsRequest) {
        if (openMomentsRequest > 0) {
            showMoments = true
            viewModel.consumeOpenMomentsRequest()
        }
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
            val chatUnread = data.chats.sumOf { it.unread }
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
                        0 -> WechatChatListMenu(viewModel, data, onOpenChat = { openChatId = it })
                        1 -> WechatChatListMenu(viewModel, data, onOpenChat = { openChatId = it })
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
                        0 -> data.chats.sumOf { it.unread }
                        2 -> data.momentsUnread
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
            androidx.compose.foundation.pager.HorizontalPager(
                state = pagerState,
                // 「我」的子页开着时暂停手势切页：滑走会丢掉子页状态。
                userScrollEnabled = meSubPage.value.isEmpty(),
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                when (page) {
                    0 -> WechatChatListPage(viewModel, data, onOpen = { openChatId = it }, onSetTime = { showTimeDialog = true })
                    1 -> WechatContactsPage(viewModel, data, onOpen = { openChatId = it })
                    2 -> WechatDiscoverPage(viewModel, onOpenMoments = { showMoments = true })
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
                        viewModel.openChat(current.chatId)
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
        }
    }
        // 聊天窗口 / 朋友圈：盖在 Scaffold 上的推入层。
        WxSlideOver(visible = chat != null) {
            val shown = chat ?: lastChatId?.let { id -> data.chat(id) }
            if (shown != null) {
                WechatChatWindow(
                    viewModel = viewModel,
                    data = data,
                    chat = shown,
                    generating = busyChatId == shown.id,
                    onBack = {
                        viewModel.closeChat()
                        openChatId = null
                    },
                    onSetTime = { showTimeDialog = true },
                    onOpenChat = { id ->
                        viewModel.openChat(id)
                        openChatId = id
                    },
                )
            }
        }
        WxSlideOver(visible = showMoments) {
            WechatMomentsPage(viewModel, data, onBack = { showMoments = false })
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
    var query by rememberSaveable { mutableStateOf("") }
    val yesterday = stringResource(R.string.wx_time_yesterday)
    val locale = Locale.getDefault()
    // 「现在」一律用手机的共享时钟；未同步时回退系统时间。
    val nowMillis = timeSync.clockMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
    val chats = data.chats
        .filter { query.isBlank() || data.chatDisplayName(it).contains(query.trim(), ignoreCase = true) }
        .sortedWith(
            compareByDescending<WxChat> { it.pinned }
                .thenByDescending { it.messages.lastOrNull()?.createdAtMillis ?: 0L },
        )
    if (chats.isEmpty() && query.isBlank()) {
        Column(Modifier.fillMaxSize().background(Wx.bg0)) {
            WxSearchBar(query, { query = it }, placeholder = stringResource(R.string.wx_search))
            WechatClockHeader(timeSync, viewModel, onSetTime, data.contacts.isNotEmpty(), Modifier.padding(vertical = 6.dp))
            EmptyHint(stringResource(R.string.wx_empty_chats))
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().background(Wx.bg0)) {
        item(key = "search") {
            WxSearchBar(query, { query = it }, placeholder = stringResource(R.string.wx_search))
        }
        item(key = "phone-clock") {
            WechatClockHeader(timeSync, viewModel, onSetTime, data.contacts.isNotEmpty(), Modifier.padding(vertical = 6.dp))
        }
        items(chats, key = { it.id }) { chat ->
            WechatChatRow(data, chat, locale, yesterday, nowMillis) {
                viewModel.openChat(chat.id)
                onOpen(chat.id)
            }
            // 分割线从头像右缘（64dp）开始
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

@Composable
private fun WechatChatRow(data: WechatData, chat: WxChat, locale: Locale, yesterdayLabel: String, nowMillis: Long, onClick: () -> Unit) {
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
        WX_MSG_TEXT, null -> last?.text ?: ""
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WxDim.CHAT_ROW_HEIGHT.dp)
            .background(
                when {
                    pressed -> Wx.active
                    chat.pinned -> Wx.pinned
                    else -> Wx.bg2
                },
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 未读徽标压在头像右上角，带白描边、微微探出角外（真微信的位置）。
        Box {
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
            val pending = app.tellev.core.wechat.WechatPromptKit.latestUserMessages(chat).size
            if (pending > 0) {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.wx_pending_marker, pending), fontSize = 11.sp, color = Wx.orange)
            }
        }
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
 * sets it by hand), or the loud banner that asks for a story round — or offers the same
 * manual setting — when the story has not dated the phone (S0) or its newest floor carries no
 * time tag (S1). An empty phone has no contact generation behind it yet, and the banner says
 * that first ([hasContacts]).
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
        else -> WechatTimeBanner(
            stale = timeSync.state == WechatViewModel.TimeSyncState.STALE,
            clockText = if (timeSync.clockMillis > 0L) formatPhoneClock(timeSync.clockMillis) else "",
            hasContacts = hasContacts,
            onSetTime = onSetTime,
            onResync = { viewModel.resyncStory() },
            modifier = modifier,
        )
    }
}

/**
 * The orange banner: what is off about the phone's time, then the two ways out. Shown only
 * when the newest floor carries no dating at all — a floor dated by wechat/moments blocks
 * alone is synced quietly (the clock rule already takes the newest of the three tags).
 * Without contacts there is nothing to chat about yet, so the banner points at contact
 * generation first (no manual-setting way out — the clock is not the missing piece).
 */
@Composable
internal fun WechatTimeBanner(
    stale: Boolean,
    clockText: String,
    hasContacts: Boolean,
    onSetTime: () -> Unit,
    onResync: () -> Unit,
    modifier: Modifier = Modifier,
) {
    WxNoticeBar(
        text = when {
            !hasContacts -> stringResource(R.string.wx_time_unsynced_no_contacts)
            stale -> stringResource(R.string.wx_time_stale_banner, clockText)
            else -> stringResource(R.string.wx_time_unsynced_banner)
        },
        modifier = modifier,
        actionText = if (hasContacts) stringResource(R.string.wx_time_set_manually) else null,
        onAction = if (hasContacts) onSetTime else null,
        secondaryText = stringResource(R.string.wx_time_resync),
        onSecondary = onResync,
    )
}

/**
 * Manual clock entry (the banner's / time row's dialog). The story's next dated floor wins
 * over a hand-set time and may move the clock backwards — the note in the dialog says so.
 */
@Composable
internal fun WechatTimeDialog(
    visible: Boolean,
    initialText: String,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
) {
    if (!visible) return
    var text by remember { mutableStateOf(initialText) }
    var invalid by remember { mutableStateOf(false) }
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_time_dialog_title),
        content = {
            Column {
                WxTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        invalid = false
                    },
                    singleLine = true,
                    placeholder = "2026-12-05 23:20",
                )
                if (invalid) {
                    Text(
                        stringResource(R.string.wx_time_dialog_invalid),
                        fontSize = 12.sp,
                        color = Wx.red,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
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
        onConfirm = {
            val millis = parseManualTime(text)
            if (millis != null) onConfirm(millis) else invalid = true
        },
        dismissText = stringResource(R.string.wx_cancel),
    )
}

/** `yyyy-MM-dd HH:mm` (also with `/`) → epoch millis; null when it is not a real time. */
internal fun parseManualTime(raw: String): Long? {
    val text = raw.trim()
    for (pattern in listOf("yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm")) {
        val format = java.text.SimpleDateFormat(pattern, Locale.getDefault()).apply { isLenient = false }
        val parsed = runCatching { format.parse(text) }.getOrNull() ?: continue
        // `parse` stops at the pattern's end: the formatted round trip must match exactly,
        // so trailing junk and sloppy one-digit fields are refused.
        if (format.format(parsed) == text) return parsed.time
    }
    return null
}

// ----------------------------------------------------------------------
// Shared avatar resolution
// ----------------------------------------------------------------------

/** Group avatar: the member grid; single: peer avatar. */
@Composable
internal fun WxAvatarBox(data: WechatData, chat: WxChat, size: androidx.compose.ui.unit.Dp) {
    if (chat.type == WX_CHAT_GROUP) {
        WxGroupAvatar(data = data, chat = chat, size = size)
    } else {
        WxContactAvatar(data = data, contactId = chat.contactId, size = size)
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
