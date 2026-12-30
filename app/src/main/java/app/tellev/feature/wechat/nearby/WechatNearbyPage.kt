package app.tellev.feature.wechat.nearby

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.wechat.NearbyChatStore
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WX_TIER_TEXT
import app.tellev.core.wechat.branchProtagonistTargets
import app.tellev.core.wechat.normalizeTier
import app.tellev.core.wechat.WechatGreetingOps
import app.tellev.core.wechat.WechatNearbyGenerator
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WechatRoutine
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxClockWheelDialog
import app.tellev.feature.wechat.WxActionSheet
import app.tellev.feature.wechat.WxActionSheetItem
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxCell
import app.tellev.feature.wechat.WxCellsGroup
import app.tellev.feature.wechat.WxDialog
import app.tellev.feature.wechat.WxSlideOver
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.WxTextField
import app.tellev.feature.wechat.WxIcon
import app.tellev.feature.wechat.WxIcDiscover
import app.tellev.feature.wechat.WxIcFolder
import app.tellev.feature.wechat.WxIcLike
import app.tellev.feature.wechat.WxIcMore
import app.tellev.feature.wechat.WxIcRefresh
import app.tellev.feature.wechat.WxIconData
import app.tellev.feature.wechat.WxTopBar
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.WxFixedContextSection
import app.tellev.feature.wechat.WxModuleContextSettingsPage
import app.tellev.feature.wechat.feed.WxLocalFeedTab
import app.tellev.feature.wechat.greeting.WxGreetingWindow
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * 附近的人页（M4；设计纪要 §15.4 / §16）：
 * 顶栏「换一批」；头部 = 当前位置 / 微信时段 / 人数统计；两段 tab（附近的人 | 附近动态）；
 * 「给你打过招呼」置顶区；圆角档案卡列表 + 点卡片看完整档案；创建入口与重新扫描世界书。
 * 打招呼推 WxGreetingWindow；档案面板 WxNearbyProfileSheet；转正后「发消息」进正式私聊。
 */
@Composable
internal fun WechatNearbyPage(
    viewModel: WechatViewModel,
    onBack: () -> Unit,
    /** 聊天窗口盖在本页上（本页在它下面还活着）：返回键与错误条都让给聊天窗口（2026-12-28）。 */
    chatOpen: Boolean = false,
    /** 「去现场」等开场文本出口：转交宿主关微信层、切正文并预填输入框（M7 接线）。 */
    onStoryInput: (String) -> Unit = {},
    /** 动态卡「发消息」/ 活动群入口：交给宿主打开聊天窗口——窗口盖在本页上面，关掉回本页。 */
    onOpenChat: (String) -> Unit = {},
    /** 敲门窗口 ⋯ 菜单「剧情分支」出口：转交宿主打开分支创建页（陌生人也能开分支）。 */
    onOpenStoryBranch: (String, String) -> Unit = { _, _ -> },
    /** 敲门窗口「剧情分支进行中」横幅「查看」出口：转交宿主打开指定分支窗口。 */
    onOpenBranchWindow: (String) -> Unit = {},
    /** 卡片地点行「看位置」：交给宿主打开微信地图并聚焦这个人。 */
    onOpenLocation: (String) -> Unit = {},
    /** 地图还没生成时弹窗里的「去地图」：交给宿主打开地图页生成一次。 */
    onOpenMap: () -> Unit = {},
    /** 活动参与人里的纯好友联系人：交给宿主打开联系人资料页（屏幕级推层，盖在本页上）。 */
    onOpenContactProfile: (String) -> Unit = {},
    /** 临时会话位置气泡点击 → 地图聚焦（2026-12-30）：交给宿主打开/定位地图。 */
    onOpenLocationInMap: (String, String, String?) -> Unit = { _, _, _ -> },
    /** 临时会话位置提示弹窗「去地图」→ 宿主裸开地图。 */
    onOpenChatMap: () -> Unit = {},
) {
    val module = viewModel.nearbyModule
    // 「刷新世界书陌生人」点按钮时先查世界书指纹（§2.5，suspend）用的协程域。
    val scope = rememberCoroutineScope()
    val data by viewModel.data.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val busy by module.busy.collectAsState()
    val worldbookDirty by module.worldbookDirty.collectAsState()
    // 动态页签的生成中状态（状态条右侧「刷新动态」按钮用，跨模块接线）。
    val feedBusy by viewModel.feedModule.busy.collectAsState()
    // 本页是全屏推入层：主界面的 snackbar 会被它盖住，错误在这里自己接（V3 反馈实测）。
    val error by viewModel.error.collectAsState()
    val snackbar = remember { SnackbarHostState() }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    // 两页签支持任意位置左右滑动切换（2026-12-26）：pager 与 tab 双向同步（同微信主界面的做法）。
    val pagerState = rememberPagerState(initialPage = tab, pageCount = { 2 })
    LaunchedEffect(tab) {
        if (pagerState.targetPage != tab || pagerState.currentPage != tab) {
            pagerState.animateScrollToPage(tab)
        }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            if (page != tab) tab = page
        }
    }
    // 轻划翻页（2026-12-28 用户反馈）：默认距离门槛是半屏，轻轻一划卡在甩速阈值边界上
    // 时过时不过；降到 0.25 —— 拖过四分之一屏就翻，更轻的甩动仍按甩速判定。顶部高亮跟手
    // 滑块保留原样（只是让失败的滑动更容易被看见而已）。
    val pagerFling = PagerDefaults.flingBehavior(
        state = pagerState,
        snapPositionalThreshold = 0.25f,
    )
    var greetingPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var profilePersonId by rememberSaveable { mutableStateOf<String?>(null) }
    // 统一朋友圈个人页：陌生人读 person.moments；转正者读主流（contactId 模式）。
    var momentsPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var momentsContactId by rememberSaveable { mutableStateOf<String?>(null) }
    var menuPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletePersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var renamePersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var tagPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var blockPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var refreshConfirm by rememberSaveable { mutableStateOf(false) }
    // 「刷新世界书陌生人」弹层（V4 §1.1：原来直接跑，现在先选时间再确认）。
    var worldbookDialog by rememberSaveable { mutableStateOf(false) }
    // 世界书没变化的先确认弹窗（§2.5）：指纹没变时提醒再扫大概率没新角色，可继续。
    var worldbookUnchangedDialog by rememberSaveable { mutableStateOf(false) }
    // 「只刷新心情」弹层（V5 §3.2：只有时间一行，可填 0）。
    var moodOnlyDialog by rememberSaveable { mutableStateOf(false) }
    // 随机路人 / 世界书 / 刷状态 在地图未生成时统一弹这个提醒（2026-12-27）：
    // 地图没初始化就先生成，别让用户先填完设置弹窗才在底部 Snackbar 吃到错。
    var noMapDialog by rememberSaveable { mutableStateOf(false) }
    // 右上角 ⋯ 菜单 + 两页上下文设置（2026-12-25 从「我」页迁来：生成新人 nearbyContext、
    // 刷新心情 refreshContext 各一页；世界书扫描不走开关，在生成页脚注里说明）。
    // 两页互斥，用单一可空状态而不是两个布尔——不可能同时开、编辑必然落对配置。
    var showMenu by rememberSaveable { mutableStateOf(false) }
    var contextPage by rememberSaveable { mutableStateOf<String?>(null) }
    // 标签筛选（V2 §9.2：列表顶部有标签时显示筛选 chips；空 = 不筛）。
    var selectedTag by rememberSaveable { mutableStateOf("") }
    // 分类过滤 chips（V5 §3.1：全部 / 新生成 / 我打过招呼 / 对方打过招呼 / 有新消息 / 已转正；与标签叠加生效）。
    var selectedCategory by rememberSaveable { mutableStateOf(NEARBY_CAT_ALL) }

    // 层叠返回：TA 的朋友圈在最上、档案面板在上、打招呼层在下；内层先关。
    // 聊天窗口盖在本页上时全部让路（2026-12-28 叠层改序：本页会留在聊天窗口下面）。
    BackHandler(enabled = !chatOpen && (momentsPersonId != null || momentsContactId != null)) {
        momentsPersonId = null
        momentsContactId = null
    }
    BackHandler(enabled = !chatOpen && profilePersonId != null) { profilePersonId = null }
    BackHandler(enabled = !chatOpen && greetingPersonId != null) { greetingPersonId = null }

    // 进页（V3 §1.1）：只做本地整理 + 世界书指纹比对（按钮闪烁提示），不自动发任何请求。
    // 进页不清任何红点：发现页附近行的灯由未读现算，逐个消费才灭（2026-12-28）。
    LaunchedEffect(Unit) {
        module.openNearby()
    }

    // 看过档案 / 打开打招呼会话即清「新」角标（其他新人的角标不受影响）。
    // V6 §5.4 + §5.6：档案面板**关掉时**才清该人的刷新变化标记——开着时保留，
    // 「看朋友圈（N 条新帖）」的红点才有东西可显示（点开即清会让计数永远看不见）。
    var lastProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(profilePersonId) {
        val openId = profilePersonId
        if (openId != null) {
            lastProfileId = openId
            module.markNearbyPersonSeen(openId)
        } else {
            lastProfileId?.let { module.markChangeSeen(it) }
            lastProfileId = null
        }
    }
    LaunchedEffect(greetingPersonId) {
        greetingPersonId?.let(module::markNearbyPersonSeen)
    }
    // V6 §5.4：打开该人的朋友圈页 → 只清该人的 newPosts（心情 / 地点标记留着）。
    LaunchedEffect(momentsPersonId, momentsContactId) {
        if (momentsPersonId != null || momentsContactId != null) {
            module.markMomentsSeen(personId = momentsPersonId, contactId = momentsContactId)
        }
    }

    // 页面开着时由本页消费错误流（WechatScreen 那边已让路）；聊天窗口盖在上面时也让路，
    // 否则两边抢同一个错误流，先消费的一方会把另一方还没显示的协程取消掉（2026-12-28）。
    LaunchedEffect(error, chatOpen) {
        if (chatOpen) return@LaunchedEffect
        error?.let {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(it)
            viewModel.consumeError()
        }
    }

    // V4 §2.3：作息回落只影响 UI 呈现——列表卡 / 档案面板显示回落后的地点与状态，
    // 提示词组装仍直读存档值（AI 推演要用真实存档）。null = 状态新鲜或没作息表，直读存档。
    fun effectiveOf(person: WxNearbyPerson): Pair<String, String>? =
        WechatRoutine.effectiveNearby(data, person, data.nowMillis)

    // 显示地点兜底（2026-12-28）：作息回落 → 档案地点 → 已关联联系人的 contactDefaults。
    // 提示词组装仍直读存档值，这里只影响 UI 呈现。
    fun displayPlaceOf(person: WxNearbyPerson): String =
        WechatRoutine.displayNearbyPlaceName(data, person, data.nowMillis)

    val localPeople = data.nearbyPeople.filter { it.region.isBlank() }
    // 两种红点分开：头像呼吸环 = 本批新人（isNew）；「回复」按钮上的数字角标 = 还没看过的对方消息。
    val unreadByPerson = localPeople.associate { it.id to WechatGreetingOps.unreadGreetingCount(data, it.id) }
    val conversationIds = NearbyChatStore.views(data)
        .filter { it.messages.isNotEmpty() }
        .mapTo(HashSet()) { it.personId }
    // 已创建过分支的主角集合（2026-12-28）：附近卡片 / 活动卡「分支」按钮的显隐依据——
    // 聊过且没建过才显示；分支在别处（聊天窗口 / 敲门窗口）建了也要算，靠 wechatBranchRevision 驱动重查。
    val graph = LocalTellevGraph.current
    val branchRevision by graph.wechatBranchRevision.collectAsState()
    val boundSessionId by viewModel.sessionId.collectAsState()
    var branchTargets by remember { mutableStateOf(emptySet<Pair<String, String>>()) }
    LaunchedEffect(boundSessionId, branchRevision) {
        val sid = boundSessionId ?: return@LaunchedEffect
        branchTargets = runCatching { graph.dataStore.listWechatBranchSessions(sid) }
            .getOrDefault(emptyList())
            .let(::branchProtagonistTargets)
    }
    val unreadKnocks = WechatGreetingOps.unreadKnockCount(data)
    // 谁在打招呼会话里还有没看过的敲门（打开会话即算已读）→「回复」按钮的呼吸光圈。
    fun knockUnseen(person: WxNearbyPerson): Boolean =
        NearbyChatStore.view(data, person.id)?.knockSeen == false
    fun lastChatAt(person: WxNearbyPerson): Long {
        val greeting = NearbyChatStore.view(data, person.id)
            ?.messages?.lastOrNull()?.createdAtMillis ?: 0L
        val formal = person.promotedContactId?.let { contactId ->
            data.chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == contactId }
                ?.messages?.lastOrNull()?.createdAtMillis ?: 0L
        } ?: 0L
        return maxOf(greeting, formal)
    }
    // 一条时间线：最近有消息的（含我发的）排最前；没聊过的按创建时间（新人先）。
    // 「给你打过招呼」不再无条件置顶，与所有人一起吃时间排序。
    fun recentFirst(a: WxNearbyPerson, b: WxNearbyPerson): Int {
        val byChat = lastChatAt(b).compareTo(lastChatAt(a))
        return if (byChat != 0) byChat else b.createdAtMillis.compareTo(a.createdAtMillis)
    }

    // 「全部」栏把有刷新变化（心情 / 地点 / 新帖）的人排最前（2026-12-26）：变化内部按
    // 标记时间倒序（最新变的在最上），其余人维持时间线；分类 chips 栏不重排（找特定人
    // 时位置要稳定）。「点开档案清标记」后自然归位。
    fun changeFirst(a: WxNearbyPerson, b: WxNearbyPerson): Int {
        val aChanged = a.changeMark != null
        val bChanged = b.changeMark != null
        if (aChanged != bChanged) return if (bChanged) 1 else -1
        if (aChanged) {
            val byMark = (b.changeMark?.atMillis ?: 0L).compareTo(a.changeMark?.atMillis ?: 0L)
            if (byMark != 0) return byMark
        }
        return recentFirst(a, b)
    }
    // 按 id 去重：存档里偶有同 id 两条（历史并发写入），LazyColumn 的 key 撞车会直接崩（2026-12-23 实炸）。
    val sortedPeople = localPeople.distinctBy { it.id }.sortedWith(
        if (selectedCategory == NEARBY_CAT_ALL) ::changeFirst else ::recentFirst,
    )
    val segment = WechatTimeFormat.nearbySegmentKey(data.nowMillis)
    // 已有标签（筛选 chips 的来源，V2 §9.2）。
    val allTags = localPeople.flatMap { it.tags }.distinct()

    fun openChatFor(person: WxNearbyPerson) {
        val contactId = person.promotedContactId ?: return
        viewModel.openSingleChat(contactId) { chatId -> onOpenChat(chatId) }
    }

    Box(Modifier.fillMaxSize().background(Wx.bg0)) {
        Column(Modifier.fillMaxSize()) {
            // 页签并进顶栏（2026-12-25）：标题不再单占一行，「附近的人」在整页只出现这一处。
            WxTopBar(
                title = "",
                center = { NearbyTopTabs(pagerState = pagerState, onSelect = { tab = it }) },
                onBack = onBack,
                actions = {
                    // 右上角 ⋯：生成新人 / 刷新心情两页上下文设置（2026-12-25 从「我」页迁来）。
                    Box {
                        WxIcon(
                            WxIcMore,
                            contentDescription = null,
                            tint = Wx.fg1,
                            modifier = Modifier
                                .size(44.dp)
                                .clickable { showMenu = true }
                                .padding(12.dp),
                        )
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_nearby_menu_ctx_gen)) },
                                onClick = {
                                    showMenu = false
                                    contextPage = "gen"
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_nearby_menu_ctx_refresh)) },
                                onClick = {
                                    showMenu = false
                                    contextPage = "refresh"
                                },
                            )
                            // 动态 / 活动群两组上下文（2026-12-25 拍板 #5/#10）。
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_nearby_menu_ctx_feed)) },
                                onClick = {
                                    showMenu = false
                                    contextPage = "feed"
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_nearby_menu_ctx_activity)) },
                                onClick = {
                                    showMenu = false
                                    contextPage = "activityGroup"
                                },
                            )
                            // 刷新串行开关（默认开）：先创建人再刷心情、同一时刻只跑一个请求。
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_nearby_menu_serial)) },
                                trailingIcon = { Switch(checked = settings.nearbySerialRefresh, onCheckedChange = null) },
                                onClick = {
                                    viewModel.saveSettings(settings.copy(nearbySerialRefresh = !settings.nearbySerialRefresh))
                                },
                            )
                        }
                    }
                },
            )
            if (busy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = Wx.brand,
                    trackColor = Wx.bg1,
                )
            }
            // 地点 / 时段压成一行条（2026-12-25）：分类计数只留在列表顶部的 chips；
            // 右侧槽位随页签换：附近的人 = 人数统计，附近动态 = 「刷新动态」按钮。
            NearbyLocationStrip(
                data = data,
                segmentKey = segment,
                people = localPeople,
                trailing = if (tab == 1) {
                    { FeedRefreshPill(busy = feedBusy, onRefresh = { viewModel.feedModule.refreshFeed() }) }
                } else {
                    null
                },
            )
            // 两页签支持任意位置左右滑动切换（2026-12-26，替代原 AnimatedContent 硬切）。
            // flingBehavior 见上方：距离门槛降到 0.25，轻划也稳定翻页（2026-12-28）。
            HorizontalPager(
                state = pagerState,
                flingBehavior = pagerFling,
                modifier = Modifier.fillMaxSize(),
            ) { shownTab ->
            if (shownTab == 1) {
                WxLocalFeedTab(
                    viewModel,
                    onEncounterOpening = onStoryInput,
                    onOpenChat = onOpenChat,
                    onOpenStoryBranch = onOpenStoryBranch,
                    onOpenBranchWindow = onOpenBranchWindow,
                    onOpenContactProfile = onOpenContactProfile,
                    branchTargets = branchTargets,
                    onOpenLocationInMap = onOpenLocationInMap,
                    onOpenChatMap = onOpenChatMap,
                )
            } else if (localPeople.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.wx_nearby_empty_guide),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Wx.fg1,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    // 底部留出悬浮刷新栏的高度：滑到底也能看全最后一张卡和「创建」入口。
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 分类 + 标签合并成一行可横滑的 chips（2026-12-25 改版）：分类只显示有人数的，
                    // 顺序「全部 → 有新消息 → 新生成 → 对方打过招呼 → 我打过招呼 → 已转正」；
                    // 原「点卡片查看完整档案」提示删掉（点卡 / 长按 / ⋯ 都能进档案，不再重复）。
                    item(key = "filters") {
                        NearbyFilterRow(
                            data = data,
                            people = sortedPeople,
                            selectedCategory = selectedCategory,
                            onSelectCategory = { selectedCategory = it },
                            tags = allTags,
                            selectedTag = selectedTag,
                            onSelectTag = { selectedTag = it },
                        )
                    }
                    val shownPeople = sortedPeople.filter {
                        nearbyInCategory(data, it, selectedCategory) &&
                            (selectedTag.isBlank() || selectedTag in it.tags)
                    }
                    // 刷新变化汇总条（V6 §5.5）：三项全 0 或已被点掉时不出现；点它只隐藏本条
                    // （不动卡片标记）。新人不进汇总条（已有扩散波 + 「新」标记）。
                    val changeSummary = WechatNearbyGenerator.nearbyChangeSummary(data)
                    if (changeSummary.any && !data.nearbyChangeBarDismissed) {
                        item(key = "change-summary") {
                            WxNearbyChangeSummaryBar(
                                text = WechatNearbyGenerator.changeSummaryText(changeSummary),
                                onClick = module::dismissChangeBar,
                            )
                        }
                    }
                    // 提示条只在有未读敲门时出现；点一下全部标已读（红点按最后一条消息实时算）。
                    if (unreadKnocks > 0) {
                        item(key = "greeted-header") {
                            WxNearbyGreetedHeader(count = unreadKnocks, onClick = module::dismissKnockBanner)
                        }
                    }
                    if (shownPeople.isEmpty()) {
                        item(key = "filter-empty") {
                            Text(
                                stringResource(R.string.wx_nearby_filter_empty),
                                fontSize = 13.sp,
                                color = Wx.fg2,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            )
                        }
                    }
                    items(shownPeople, key = { it.id }) { person ->
                        val effective = effectiveOf(person)
                        // 状态标签统一由 wxNearbyTagState 现算（新招呼 / 新回复 / 待回复 / 聊过 …）。
                        val tags = remember(person.id, data) { wxNearbyTagState(data, person) }
                        PersonRow(
                            person = person,
                            placeName = displayPlaceOf(person),
                            statusText = effective?.second,
                            tags = tags,
                            unreadMessages = unreadByPerson[person.id] ?: 0,
                            knockUnseen = knockUnseen(person),
                            hasConversation = person.id in conversationIds,
                            changeMark = person.changeMark,
                            onOpenProfile = { profilePersonId = person.id },
                            greetingPersonId = { greetingPersonId = it },
                            onOpenChat = { openChatFor(person) },
                            onOpenLocation = { onOpenLocation(person.id) },
                            menuPersonId = { menuPersonId = it },
                            onRemoveKeep = { module.dismissKeepTag(person.id) },
                        )
                    }
                }
            }
            }
        }
        // 底部悬浮刷新栏（2026-12-25 改版）：只在「附近的人」页签出现——动态页自带「刷新」，
        // 两层刷新并存会打架；busy 共用、生成中禁点，世界书视野变了按钮②仍呼吸闪烁。
        if (tab == 0) {
            NearbyRefreshBar(
                busy = busy,
                worldbookDirty = worldbookDirty,
                onRefreshRandom = {
                    if (!busy) {
                        if (data.map == null) {
                            noMapDialog = true
                        } else {
                            // 空池 = 没有未转正的本地面孔：不弹确认层，直接发一次生成请求（V3 §1.4）。
                            if (localPeople.none { it.promotedContactId == null }) {
                                module.firstBatch()
                            } else {
                                refreshConfirm = true
                            }
                        }
                    }
                },
                onRefreshWorldbook = {
                    if (!busy) {
                        if (data.map == null) {
                            noMapDialog = true
                        } else {
                            // §2.5：世界书自上次扫描后没变化 → 先弹确认（可继续），变过 / 没扫过直接进原弹窗。
                            scope.launch {
                                if (module.worldbookUnchanged()) worldbookUnchangedDialog = true else worldbookDialog = true
                            }
                        }
                    }
                },
                onRefreshMoodsOnly = {
                    if (!busy) {
                        if (data.map == null) noMapDialog = true else moodOnlyDialog = true
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    // 打招呼临时会话（M5 的窗口；层内再推一层 SlideOver，不碰 WechatScreen）。
    WxSlideOver(visible = greetingPersonId != null) {
        val personId = greetingPersonId
        if (personId != null) {
            WxGreetingWindow(
                viewModel, personId,
                onBack = { greetingPersonId = null },
                onOpenStoryBranch = onOpenStoryBranch,
                onOpenBranchWindow = onOpenBranchWindow,
                onOpenLocationInMap = onOpenLocationInMap,
                onOpenChatMap = onOpenChatMap,
            )
        }
    }

    // TA 的朋友圈（V3 §5.1 统一个人页：陌生人与转正者 / 联系人都开它，带滑返手势）。
    WxSlideOver(
        visible = momentsPersonId != null || momentsContactId != null,
        swipeBack = {
            momentsPersonId = null
            momentsContactId = null
        },
    ) {
        val shownPersonId = momentsPersonId
        val shownContactId = momentsContactId
        if (shownPersonId != null || shownContactId != null) {
            WxPersonMomentsPage(
                viewModel = viewModel,
                data = data,
                personId = shownPersonId,
                contactId = shownContactId,
                onBack = {
                    momentsPersonId = null
                    momentsContactId = null
                },
            )
        }
    }

    // 完整档案面板（盖在附近页 / 打招呼层之上）。
    profilePersonId?.let { personId ->
        val person = data.nearbyPeople.firstOrNull { it.id == personId }
        if (person != null) {
            val effective = effectiveOf(person)
            WxNearbyProfileSheet(
                person = person,
                placeName = displayPlaceOf(person),
                statusText = effective?.second,
                tags = wxNearbyTagState(data, person),
                knockReason = NearbyChatStore.view(data, person.id)?.knockReason.orEmpty(),
                knockFallback = NearbyChatStore.view(data, person.id)?.knockFallback == true,
                newPosts = person.changeMark?.newPosts ?: 0,
                onRemoveKeep = { module.dismissKeepTag(person.id) },
                onDismiss = { profilePersonId = null },
                onGreet = {
                    profilePersonId = null
                    greetingPersonId = person.id
                },
                onOpenChat = if (person.promotedContactId != null) {
                    {
                        profilePersonId = null
                        openChatFor(person)
                    }
                } else {
                    null
                },
                // 转正者入口读主流（V3 §4 / §5.1）；陌生人读 TA 的 moments。
                onOpenMoments = when {
                    person.promotedContactId != null -> {
                        {
                            profilePersonId = null
                            momentsContactId = person.promotedContactId
                        }
                    }
                    person.moments.isNotEmpty() -> {
                        {
                            profilePersonId = null
                            momentsPersonId = person.id
                        }
                    }
                    else -> null
                },
            )
        } else {
            LaunchedEffect(personId) { profilePersonId = null }
        }
    }

    if (menuPersonId != null) {
        val menuPerson = data.nearbyPeople.firstOrNull { it.id == menuPersonId }
        val promoted = menuPerson?.promotedContactId != null
        // 菜单按人动态拼（V3 §4）：转正者主入口「发消息」、隐藏拉黑与改名；其余保持 V2 菜单。
        val actions = buildList<Pair<String, () -> Unit>> {
            val id = menuPerson?.id.orEmpty()
            if (promoted) {
                add(stringResource(R.string.wx_map_send_message) to {
                    menuPerson?.let { openChatFor(it) }
                })
            }
            add(stringResource(R.string.wx_nearby_menu_view) to { profilePersonId = id })
            // 「看朋友圈」：陌生人（有帖子）读 TA 的 moments；转正者读主流（V3 §4 / §5.1）。
            if (promoted) {
                add(stringResource(R.string.wx_nearby_menu_moments) to { momentsContactId = menuPerson?.promotedContactId })
            } else if (menuPerson?.moments?.isNotEmpty() == true) {
                add(stringResource(R.string.wx_nearby_menu_moments) to { momentsPersonId = id })
            }
            if (!promoted) {
                add(stringResource(R.string.wx_nearby_menu_tag) to { tagPersonId = id })
                add(stringResource(R.string.wx_nearby_menu_rename) to { renamePersonId = id })
                add(stringResource(R.string.wx_nearby_menu_block) to { blockPersonId = id })
            }
            add(stringResource(R.string.wx_nearby_menu_delete) to { deletePersonId = id })
        }
        WxActionSheet(
            onDismiss = { menuPersonId = null },
            items = actions.map { WxActionSheetItem(label = it.first) },
            cancelText = stringResource(R.string.wx_nearby_cancel),
            onSelectItem = { index ->
                val action = actions.getOrNull(index)?.second
                menuPersonId = null
                action?.invoke()
            },
        )
    }

    if (deletePersonId != null) {
        val person = data.nearbyPeople.firstOrNull { it.id == deletePersonId }
        // 转正者已是联系人：不在这里删，提示去通讯录（V3 §4）。
        val promoted = person?.promotedContactId != null
        WxDialog(
            onDismiss = { deletePersonId = null },
            title = stringResource(R.string.wx_nearby_delete_title),
            text = person?.let {
                if (promoted) {
                    stringResource(R.string.wx_nearby_delete_is_contact)
                } else {
                    stringResource(R.string.wx_nearby_delete_text, it.name)
                }
            },
            confirmText = stringResource(if (promoted) R.string.wx_close else R.string.wx_nearby_delete_confirm),
            destructive = !promoted,
            dismissText = if (promoted) null else stringResource(R.string.wx_nearby_cancel),
            onConfirm = {
                if (!promoted) deletePersonId?.let(module::deleteNearbyPerson)
                deletePersonId = null
            },
        )
    }

    if (renamePersonId != null) {
        val person = data.nearbyPeople.firstOrNull { it.id == renamePersonId }
        var name by rememberSaveable(renamePersonId) { mutableStateOf(person?.name.orEmpty()) }
        WxDialog(
            onDismiss = { renamePersonId = null },
            title = stringResource(R.string.wx_nearby_rename_title),
            content = {
                WxTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = stringResource(R.string.wx_nearby_rename_hint),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmText = stringResource(R.string.wx_nearby_confirm),
            dismissText = stringResource(R.string.wx_nearby_cancel),
            confirmEnabled = name.isNotBlank() && name != person?.name,
            onConfirm = {
                val id = renamePersonId
                val trimmed = name.trim()
                if (id != null && trimmed.isNotEmpty()) module.renameNearbyPerson(id, trimmed)
                renamePersonId = null
            },
        )
    }

    if (tagPersonId != null) {
        val person = data.nearbyPeople.firstOrNull { it.id == tagPersonId }
        if (person != null) {
            NearbyTagDialog(
                person = person,
                existingTags = allTags,
                onDismiss = { tagPersonId = null },
                onSave = { tags ->
                    val id = tagPersonId
                    if (id != null) module.setPersonTags(id, tags)
                    tagPersonId = null
                },
            )
        } else {
            tagPersonId = null
        }
    }

    if (blockPersonId != null) {
        val person = data.nearbyPeople.firstOrNull { it.id == blockPersonId }
        WxDialog(
            onDismiss = { blockPersonId = null },
            title = stringResource(R.string.wx_nearby_block_title),
            text = person?.let { stringResource(R.string.wx_nearby_block_text, it.name) },
            confirmText = stringResource(R.string.wx_nearby_block_confirm),
            destructive = true,
            dismissText = stringResource(R.string.wx_nearby_cancel),
            onConfirm = {
                blockPersonId?.let(module::blockPerson)
                blockPersonId = null
            },
        )
    }

    if (refreshConfirm) {
        NearbyRefreshConfirmDialog(
            data = data,
            onDismiss = { refreshConfirm = false },
            onConfirm = { keptIds, elapsedMinutes, refreshMoodsToo ->
                val candidates = nearbyRefreshCandidates(data)
                val dropIds = candidates.filterNot { it.id in keptIds }.mapTo(HashSet()) { it.id }
                module.refreshRandom(dropIds, nearbyRefreshAutoKeepTags(candidates, keptIds), elapsedMinutes, refreshMoodsToo)
                refreshConfirm = false
            },
        )
    }

    // 世界书没变化先确认（§2.5）：确认「继续」才进原时间弹窗，取消什么都不发。
    if (worldbookUnchangedDialog) {
        WxDialog(
            onDismiss = { worldbookUnchangedDialog = false },
            title = stringResource(R.string.wx_nearby_worldbook_unchanged_title),
            text = stringResource(R.string.wx_nearby_worldbook_unchanged_body),
            confirmText = stringResource(R.string.wx_nearby_worldbook_unchanged_confirm),
            dismissText = stringResource(R.string.wx_nearby_cancel),
            onConfirm = {
                worldbookUnchangedDialog = false
                worldbookDialog = true
            },
        )
    }

    // 地图未生成：三个刷新按钮统一先弹这个，别让用户先填设置弹窗再吃 Snackbar 错。
    if (noMapDialog) {
        WxDialog(
            onDismiss = { noMapDialog = false },
            text = stringResource(R.string.wx_nearby_error_no_map),
            confirmText = stringResource(R.string.wx_map_go),
            onConfirm = {
                noMapDialog = false
                onOpenMap()
            },
            dismissText = stringResource(R.string.wx_nearby_cancel),
        )
    }

    // 文字版没有头像提示词，也没有配图：两个刷新弹窗的「同时重新生成头像」整块不给（2026-12-28）。
    val avatarRegenAvailable = normalizeTier(settings.contentTier) != WX_TIER_TEXT

    if (worldbookDialog) {
        NearbyWorldbookDialog(
            people = data.nearbyPeople.filter { it.avatarPrompt.isNotBlank() },
            allowAvatarRegen = avatarRegenAvailable,
            onDismiss = { worldbookDialog = false },
            onConfirm = { elapsedMinutes, refreshMoodsToo, regenIds, poses ->
                module.refreshWorldbooks(elapsedMinutes, refreshMoodsToo, regenIds, poses)
                worldbookDialog = false
            },
        )
    }

    if (moodOnlyDialog) {
        NearbyMoodOnlyDialog(
            people = data.nearbyPeople.filter { it.avatarPrompt.isNotBlank() },
            allowAvatarRegen = avatarRegenAvailable,
            onDismiss = { moodOnlyDialog = false },
            onConfirm = { elapsedMinutes, regenIds, poses ->
                module.refreshMoodsOnly(elapsedMinutes, regenIds, poses)
                moodOnlyDialog = false
            },
        )
    }

    // 上下文注入设置 ×4（2026-12-25）：全屏推入层，共用骨架见 WxModuleContextSettingsPage。
    // 生成新人编辑 nearbyContext；刷新心情编辑 refreshContext；动态编辑 feedContext（拍板 #5）；
    // 活动群编辑 activityGroupContext（拍板 #10）。节集一律从材料表派生（单一事实来源）。
    if (contextPage != null) {
        val settings by viewModel.settings.collectAsState()
        data class CtxPageSpec(
            val titleRes: Int,
            val hintRes: Int,
            val ctx: app.tellev.core.wechat.WxModuleContextSettings,
            val keys: Set<String>,
            val fixed: List<WxFixedContextSection>,
        )
        val kinds = app.tellev.core.wechat.WxModuleTaskKinds
        val spec = when (contextPage) {
            "refresh" -> CtxPageSpec(
                R.string.wx_nearby_ctx_refresh_title, R.string.wx_nearby_ctx_refresh_hint,
                settings.refreshContext,
                app.tellev.core.wechat.moduleTaskMaterials(kinds.MOOD_REFRESH),
                nearbyRefreshFixedSections(),
            )
            "feed" -> CtxPageSpec(
                R.string.wx_nearby_ctx_feed_title, R.string.wx_nearby_ctx_feed_hint,
                settings.feedContext,
                app.tellev.core.wechat.moduleTaskMaterials(kinds.FEED),
                feedFixedSections(),
            )
            "activityGroup" -> CtxPageSpec(
                R.string.wx_nearby_ctx_activity_title, R.string.wx_nearby_ctx_activity_hint,
                settings.activityGroupContext,
                app.tellev.core.wechat.moduleTaskMaterials(kinds.ACTIVITY_GROUP_OPENING),
                activityFixedSections(),
            )
            else -> CtxPageSpec(
                R.string.wx_nearby_ctx_gen_title, R.string.wx_nearby_ctx_gen_hint,
                settings.nearbyContext,
                app.tellev.core.wechat.moduleTaskMaterials(kinds.NEARBY_BATCH),
                nearbyGenFixedSections(),
            )
        }
        WxModuleContextSettingsPage(
            titleRes = spec.titleRes,
            hintRes = spec.hintRes,
            ctx = spec.ctx,
            onContext = { next ->
                viewModel.saveSettings(
                    viewModel.settings.value.let { s ->
                        when (contextPage) {
                            "refresh" -> s.copy(refreshContext = next)
                            "feed" -> s.copy(feedContext = next)
                            "activityGroup" -> s.copy(activityGroupContext = next)
                            else -> s.copy(nearbyContext = next)
                        }
                    },
                )
            },
            includeKeys = spec.keys,
            fixedSections = spec.fixed,
            onDismiss = { contextPage = null },
        )
    }

    // 错误条放在所有页内推入层之后（打招呼 / 档案 / 朋友圈之上），任何一层的报错都看得见。
    // 附近的人页签下有悬浮刷新栏，错误条要抬高一截，不被底栏压住。
    Box(Modifier.fillMaxSize()) {
        SnackbarHost(
            snackbar,
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (tab == 0) 92.dp else 0.dp),
        )
    }
}

/** 卡片回调胶水：地点名 / 近况（作息回落后的展示值）解析 + 回调上抛。 */
@Composable
private fun PersonRow(
    person: WxNearbyPerson,
    placeName: String,
    statusText: String?,
    tags: WxNearbyTagState,
    unreadMessages: Int,
    knockUnseen: Boolean,
    hasConversation: Boolean,
    changeMark: app.tellev.core.wechat.WxPersonChangeMark?,
    onOpenProfile: () -> Unit,
    greetingPersonId: (String) -> Unit,
    onOpenChat: () -> Unit,
    onOpenLocation: () -> Unit,
    menuPersonId: (String) -> Unit,
    onRemoveKeep: (() -> Unit)? = null,
) {
    WxNearbyPersonCard(
        person = person,
        placeName = placeName,
        statusText = statusText,
        greetedMe = person.greetedMe,
        unreadMessages = unreadMessages,
        knockUnseen = knockUnseen,
        hasConversation = hasConversation,
        changeMark = changeMark,
        tags = tags,
        onOpenProfile = onOpenProfile,
        onGreet = { greetingPersonId(person.id) },
        onMenu = { menuPersonId(person.id) },
        onOpenChat = onOpenChat,
        onOpenLocation = onOpenLocation,
        onRemoveKeep = onRemoveKeep,
    )
}

/**
 * 底部悬浮刷新栏（2026-12-25 改版，原顶部三个按钮下移）：文案精简成一行放单手拇指热区；
 * busy 时整体变淡不可点，世界书视野变了按钮②无限呼吸闪烁（点过之后无论结果如何都停）。
 * 只在「附近的人」页签使用（动态页自带「刷新」，两层刷新并存会打架）。
 */
@Composable
private fun NearbyRefreshBar(
    busy: Boolean,
    worldbookDirty: Boolean,
    onRefreshRandom: () -> Unit,
    onRefreshWorldbook: () -> Unit,
    onRefreshMoodsOnly: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "nearby-worldbook-blink")
    val blink by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.4f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "nearby-worldbook-alpha",
    )
    Row(
        modifier = modifier
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .background(Wx.bg2, RoundedCornerShape(18.dp))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        NearbyBarButton(
            icon = WxIcDiscover,
            text = stringResource(R.string.wx_nearby_short_random),
            enabled = !busy,
            onClick = onRefreshRandom,
            modifier = Modifier.weight(1f),
        )
        NearbyBarButton(
            icon = WxIcFolder,
            text = stringResource(R.string.wx_nearby_short_worldbook),
            enabled = !busy,
            onClick = onRefreshWorldbook,
            alpha = if (worldbookDirty) blink else 1f,
            modifier = Modifier.weight(1f),
        )
        NearbyBarButton(
            icon = WxIcLike,
            text = stringResource(R.string.wx_nearby_short_moods),
            enabled = !busy,
            onClick = onRefreshMoodsOnly,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun NearbyBarButton(
    icon: WxIconData,
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
) {
    Row(
        modifier = modifier
            .alpha(if (enabled) alpha else 0.5f)
            .background(Wx.brand.copy(alpha = if (enabled) 0.12f else 0.06f), RoundedCornerShape(13.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 9.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WxIcon(
            icon,
            contentDescription = null,
            tint = if (enabled) Wx.brand else Wx.fg2,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) Wx.brand else Wx.fg2,
            maxLines = 1,
        )
    }
}

/**
 * 地点 / 时段 / 人数压成一行条（2026-12-25 改版，替代原大绿卡）：
 * 分类计数全部让位给列表顶部的 chips，这里不再重复「新 N · 打招呼 N · 有新消息 N」。
 * [trailing] 有值时替换右侧人数（动态页签换成「刷新动态」按钮）。
 */
@Composable
private fun NearbyLocationStrip(
    data: app.tellev.core.wechat.WechatData,
    segmentKey: String,
    people: List<WxNearbyPerson>,
    trailing: (@Composable () -> Unit)? = null,
) {
    val map = data.map
    val place = map?.places?.firstOrNull { it.name == map.myPlace }
    val where = place?.displayName
        ?: map?.myFogRegion?.takeIf { it.isNotBlank() }
        ?: map?.worldName?.takeIf { it.isNotBlank() }
    val part = nearbyPartLabel(segmentKey)
    val left = listOfNotNull(where, part.takeIf { it.isNotBlank() }).joinToString(" · ")
    val female = people.count { it.gender == "女" }
    val male = people.count { it.gender == "男" }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .background(Wx.bg1, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            left.ifBlank { stringResource(R.string.wx_nearby_title) },
            fontSize = 13.sp,
            color = Wx.fg0,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        if (trailing != null) {
            trailing()
        } else {
            Text(
                if (female + male > 0) {
                    stringResource(R.string.wx_nearby_stats, people.size, female, male)
                } else {
                    stringResource(R.string.wx_nearby_stats_plain, people.size)
                },
                fontSize = 12.sp,
                color = Wx.fg1,
                maxLines = 1,
            )
        }
    }
}

/** 动态页签状态条右侧的「刷新动态」小胶囊（忙时变淡不可点）。 */
@Composable
private fun FeedRefreshPill(busy: Boolean, onRefresh: () -> Unit) {
    val enabled = !busy
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.5f)
            .background(Wx.brand.copy(alpha = 0.12f), RoundedCornerShape(13.dp))
            .clickable(enabled = enabled, onClick = onRefresh)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        WxIcon(
            WxIcRefresh,
            contentDescription = null,
            tint = Wx.brand,
            modifier = Modifier.size(13.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            stringResource(R.string.wx_feed_refresh_dynamic),
            fontSize = 12.sp,
            color = Wx.brand,
            maxLines = 1,
        )
    }
}

/**
 * 顶栏居中页签（附近的人 | 附近动态，2026-12-25 用户要求换成胶囊分段）：
 * 深底胶囊里两段，选中段实心品牌绿 + 白字，未选中段透明 + 灰字。
 * 2026-12-28 高亮改为跟手滑动：绿色滑块位置按 pager 实时进度（currentPage + offsetFraction）
 * 在两端之间插值——左右滑内容或点按切页时连续滑过去，不再瞬间换边；文字颜色随进度渐变。
 */
@Composable
private fun NearbyTopTabs(pagerState: PagerState, onSelect: (Int) -> Unit) {
    val labels = listOf(
        stringResource(R.string.wx_nearby_tab_people),
        stringResource(R.string.wx_nearby_tab_feed),
    )
    // 0f = 左段（附近的人），1f = 右段（附近动态）；滑动 / 点按动画期间连续变化。
    val progress = (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)
    // 字重只在停稳后换，避免滑块滑到一半时标签宽度变化导致指示块抖动。
    val settled = pagerState.settledPage
    val density = LocalDensity.current
    val shape = RoundedCornerShape(14.dp)
    // 两段文字的实测几何（相对 Row）：滑块按进度插值，兼容各语言标签宽度不同。
    var leftRect by remember { mutableStateOf<Rect?>(null) }
    var rightRect by remember { mutableStateOf<Rect?>(null) }
    Box(
        Modifier
            .background(Wx.bg1, RoundedCornerShape(17.dp))
            .padding(3.dp),
    ) {
        val l = leftRect
        val r = rightRect
        if (l != null && r != null) {
            val x = l.left + (r.left - l.left) * progress
            val width = l.width + (r.width - l.width) * progress
            Box(
                Modifier
                    .offset { IntOffset(x.roundToInt(), 0) }
                    .width(with(density) { width.toDp() })
                    .height(with(density) { l.height.toDp() })
                    .background(Wx.brand, shape),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            labels.forEachIndexed { index, label ->
                val local = if (index == 0) 1f - progress else progress
                Text(
                    label,
                    fontSize = 15.sp,
                    fontWeight = if (index == settled) FontWeight.SemiBold else FontWeight.Normal,
                    color = lerp(Wx.fg2, Color.White, local),
                    maxLines = 1,
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            val rect = coords.boundsInParent()
                            if (index == 0) leftRect = rect else rightRect = rect
                        }
                        .clickable { onSelect(index) }
                        .padding(horizontal = 13.dp, vertical = 5.dp),
                )
            }
        }
    }
}

/**
 * 一行筛选 chips（2026-12-25 改版，分类 + 我的标签合并）：分类只显示有人数的，按
 * 「聊过 → 新招呼 → 新生成 → 待回复 → 已转正」排，「全部」常驻第一；
 * 当前选中的分类即使刷成 0 也保留（否则列表突然空、用户找不到原因），切走后自动消失。
 * 整行可横滑，顺带修掉标签行不出头被硬截、掉行的老问题。
 */
@Composable
private fun NearbyFilterRow(
    data: app.tellev.core.wechat.WechatData,
    people: List<WxNearbyPerson>,
    selectedCategory: String,
    onSelectCategory: (String) -> Unit,
    tags: List<String>,
    selectedTag: String,
    onSelectTag: (String) -> Unit,
) {
    val counts = remember(data, people) { nearbyCategoryCounts(data, people) }
    val categories = listOf(
        NEARBY_CAT_CHATTED to R.string.wx_nearby_cat_chatted,
        NEARBY_CAT_NEW_GREETING to R.string.wx_nearby_cat_new_greeting,
        NEARBY_CAT_NEW to R.string.wx_nearby_cat_new,
        // 待回复排在已转正前（2026-12-28 用户口径）：新招呼看过没回的人落在这里。
        NEARBY_CAT_AWAITING to R.string.wx_nearby_tag_pending_reply,
        NEARBY_CAT_PROMOTED to R.string.wx_nearby_cat_promoted,
    )
    // 「聊过」chip 的红点：聊过的人里有谁发来新消息（卡片「N 条新回复」同源，转正好友也算）。
    // 没回过的人的未读归「新招呼」chip 自己的数字，不再在这里重复点亮（2026-12-28 修）。
    val unreadPeople = remember(data, people) {
        nearbyChattedNewReplyCount(data, people)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NearbyFilterChip(
            text = stringResource(R.string.wx_nearby_cat_all),
            active = selectedCategory == NEARBY_CAT_ALL,
            onClick = { onSelectCategory(NEARBY_CAT_ALL) },
        )
        categories.forEach { (cat, labelRes) ->
            val count = counts[cat] ?: 0
            if (count > 0 || cat == selectedCategory) {
                NearbyFilterChip(
                    text = stringResource(labelRes) + " $count",
                    active = cat == selectedCategory,
                    onClick = { onSelectCategory(if (selectedCategory == cat) NEARBY_CAT_ALL else cat) },
                    showDot = cat == NEARBY_CAT_CHATTED && unreadPeople > 0,
                )
            }
        }
        // 我的标签（V2 §9.2）接在同一行后面，竖线隔开分类；选中逻辑不变（再点取消）。
        if (tags.isNotEmpty()) {
            Box(
                Modifier
                    .width(1.dp)
                    .height(12.dp)
                    .background(Wx.line),
            )
            tags.forEach { tag ->
                NearbyFilterChip(
                    text = tag,
                    active = tag == selectedTag,
                    onClick = { onSelectTag(if (selectedTag == tag) "" else tag) },
                )
            }
        }
    }
}

@Composable
private fun NearbyFilterChip(text: String, active: Boolean, onClick: () -> Unit, showDot: Boolean = false) {
    Box {
        Text(
            text,
            fontSize = 12.sp,
            color = if (active) Color.White else Wx.brand,
            modifier = Modifier
                .background(
                    if (active) Wx.brand.copy(alpha = 0.85f) else Wx.brand.copy(alpha = 0.10f),
                    RoundedCornerShape(12.dp),
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
        if (showDot) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 3.dp, y = (-2).dp)
                    .size(7.dp)
                    .background(Color(0xFFFA5151), CircleShape),
            )
        }
    }
}

/**
 * 「刷新世界书陌生人」弹层（V4 §1.1）：原来点按钮直接跑，现在先一句说明 + 时间快进 + 复选 + 确认。
 * [people] = 可重新生成头像的附近的人（avatarPrompt 非空）：「同时刷新附近人状态」勾选时
 * 显示折叠的勾人区（§2.4），确认把勾选 id 一并交给模块。
 */
@Composable
private fun NearbyWorldbookDialog(
    people: List<WxNearbyPerson>,
    /** 文字版没有头像提示词，整个「同时重新生成头像」区不显示（2026-12-28）。 */
    allowAvatarRegen: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: (Long, Boolean, Set<String>, Map<String, String>) -> Unit,
) {
    var elapsedMinutes by rememberSaveable { mutableLongStateOf(WX_NEARBY_DEFAULT_ELAPSED_MINUTES) }
    var refreshMoodsToo by rememberSaveable { mutableStateOf(true) }
    val regenChecked = remember { mutableStateOf(emptySet<String>()) }
    var poses by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_nearby_refresh_worldbook),
        content = {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.wx_nearby_worldbook_text),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = Wx.fg1,
                )
                NearbyElapsedRow(elapsedMinutes, onChange = { elapsedMinutes = it })
                NearbyRefreshMoodsRow(refreshMoodsToo, onToggle = { refreshMoodsToo = !refreshMoodsToo })
                // 不刷心情就不重出图（该区根本不显示）：勾选区跟着心情复选走；文字版没有头像也整块不显示。
                if (refreshMoodsToo && allowAvatarRegen) {
                    NearbyAvatarRegenSection(
                        people = people,
                        checked = regenChecked.value,
                        onToggle = { id, checked ->
                            regenChecked.value = if (checked) regenChecked.value + id else regenChecked.value - id
                        },
                        onPoses = { poses = it },
                    )
                }
            }
        },
        confirmText = stringResource(R.string.wx_nearby_worldbook_confirm),
        dismissText = stringResource(R.string.wx_nearby_cancel),
        onConfirm = { onConfirm(elapsedMinutes, refreshMoodsToo, regenChecked.value, poses) },
    )
}

/** 「只刷新状态」弹层（V5 §3.2）：说明（含会刷什么）+ 时间一行（可填 0 = 不快进只刷）+ 折叠的头像重生成勾人区。 */
@Composable
private fun NearbyMoodOnlyDialog(
    people: List<WxNearbyPerson>,
    /** 文字版没有头像提示词，整个「同时重新生成头像」区不显示（2026-12-28）。 */
    allowAvatarRegen: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: (Long, Set<String>, Map<String, String>) -> Unit,
) {
    var elapsedMinutes by rememberSaveable { mutableLongStateOf(0L) }
    val regenChecked = remember { mutableStateOf(emptySet<String>()) }
    // 本次机位指示（personId → 镜头指示）：折叠区上抛，确认时随确认回调交给生成。
    var poses by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_nearby_refresh_moods),
        content = {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                // 说明（2026-12-27：原「这次会刷新什么？」下拉并进来，只留一段介绍）。
                Text(
                    stringResource(R.string.wx_nearby_refresh_moods_text),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = Wx.fg1,
                )
                Spacer(Modifier.height(8.dp))
                NearbyElapsedRow(elapsedMinutes, onChange = { elapsedMinutes = it })
                if (allowAvatarRegen) {
                    Spacer(Modifier.height(8.dp))
                    NearbyAvatarRegenSection(
                        people = people,
                        checked = regenChecked.value,
                        onToggle = { id, checked ->
                            regenChecked.value = if (checked) regenChecked.value + id else regenChecked.value - id
                        },
                        onPoses = { poses = it },
                    )
                }
            }
        },
        confirmText = stringResource(R.string.wx_nearby_confirm),
        dismissText = stringResource(R.string.wx_nearby_cancel),
        onConfirm = { onConfirm(elapsedMinutes, regenChecked.value, poses) },
    )
}

/**
 * 「同时重新生成头像」折叠区（§2.4）：默认收起，点标题展开；勾选的人刷新完成后
 * 用现有 avatarPrompt 强制重出图（旧头像保留到新图成功）。勾选状态不跨进程保存，remember 即可。
 * 每个勾中的人显示「本次镜头：xxx」（与「我」页 AI 生成头像同一套机位表），点一下换一个；
 * 机位指示经 [onPoses] 上抛，确认时随确认回调交给生成。
 */
@Composable
private fun NearbyAvatarRegenSection(
    people: List<WxNearbyPerson>,
    checked: Set<String>,
    onToggle: (String, Boolean) -> Unit,
    onPoses: (Map<String, String>) -> Unit = {},
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    // 本次机位（personId → AVATAR_POSES 下标）：首次勾选随机分配，点镜头文字避开当前值换一个。
    val poses = remember { mutableStateMapOf<String, Int>() }
    fun report() = onPoses(poses.mapValues { (_, i) -> WechatPromptKit.avatarPose(i).instruction })
    fun toggle(id: String, checkedNew: Boolean) {
        if (checkedNew && id !in poses) poses[id] = Random.nextInt(WechatPromptKit.AVATAR_POSES.size)
        if (!checkedNew) poses.remove(id)
        onToggle(id, checkedNew)
        report()
    }
    fun cycle(id: String) {
        val n = WechatPromptKit.AVATAR_POSES.size
        poses[id] = ((poses[id] ?: 0) + Random.nextInt(1, n)) % n
        report()
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
        ) {
            Text(stringResource(R.string.wx_nearby_avatar_regen), fontSize = 14.sp, color = Wx.fg0, modifier = Modifier.weight(1f))
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = Wx.fg1,
            )
        }
        if (expanded) {
            Text(stringResource(R.string.wx_nearby_avatar_regen_hint), fontSize = 12.sp, lineHeight = 17.sp, color = Wx.fg1)
            if (people.isEmpty()) {
                Text(stringResource(R.string.wx_nearby_avatar_regen_empty), fontSize = 13.sp, color = Wx.fg2)
            } else {
                Column(
                    Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                ) {
                    people.forEach { person ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { toggle(person.id, person.id !in checked) }
                                .padding(vertical = 2.dp),
                        ) {
                            Checkbox(checked = person.id in checked, onCheckedChange = { toggle(person.id, it) })
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(person.name, fontSize = 14.sp, color = Wx.fg0, maxLines = 1)
                                if (person.id in checked) {
                                    val pose = WechatPromptKit.avatarPose(poses[person.id] ?: 0)
                                    val poseLabel = when (pose.key) {
                                        "closeup_front" -> R.string.wx_avatar_pose_closeup_front
                                        "closeup_side" -> R.string.wx_avatar_pose_closeup_side
                                        "half_front" -> R.string.wx_avatar_pose_half_front
                                        else -> R.string.wx_avatar_pose_half_side
                                    }
                                    Text(
                                        stringResource(R.string.wx_avatar_pose_this, stringResource(poseLabel)),
                                        fontSize = 12.sp,
                                        color = Wx.brand,
                                        modifier = Modifier.clickable { cycle(person.id) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.wx_nearby_avatar_regen_count, checked.size), fontSize = 13.sp, color = Wx.fg1)
        }
    }
}

/** 弹窗里的「同时刷新附近人状态」复选行（V5 §3.2，默认勾；不勾 = 只建人不刷心情）。 */
@Composable
private fun NearbyRefreshMoodsRow(checked: Boolean, onToggle: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 2.dp),
    ) {
        Text(
            if (checked) "☑" else "☐",
            fontSize = 17.sp,
            color = if (checked) Wx.brand else Wx.fg2,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(R.string.wx_nearby_refresh_moods_too),
            fontSize = 13.sp,
            color = Wx.fg1,
        )
    }
}

/**
 * 「过去了多久」一行（V4 §1.1）：标签 + 当前值，点开复用 [WxClockWheelDialog] 的双列滚轮
 * （时 0–23 / 分 0–59，默认 1:00）。控件表达的是「过去了多久」（时长），不是钟点。
 */
@Composable
private fun NearbyElapsedRow(elapsedMinutes: Long, onChange: (Long) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.wx_nearby_elapsed_label),
            fontSize = 15.sp,
            color = Wx.fg1,
            modifier = Modifier.weight(1f),
        )
        Text(
            ctx.getString(R.string.wx_nearby_elapsed_value, elapsedMinutes / 60, elapsedMinutes % 60),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = Wx.brand,
            modifier = Modifier.clickable { picking = true },
        )
    }
    if (picking) {
        WxClockWheelDialog(
            title = stringResource(R.string.wx_nearby_elapsed_label),
            hour = (elapsedMinutes / 60).toInt().coerceIn(0, 23),
            minute = (elapsedMinutes % 60).toInt().coerceIn(0, 59),
            hourLabel = stringResource(R.string.wx_time_wheel_hour),
            minuteLabel = stringResource(R.string.wx_time_wheel_minute),
            done = stringResource(R.string.wx_nearby_confirm),
            cancel = stringResource(R.string.wx_nearby_cancel),
            onConfirm = { h, m -> onChange(h * 60L + m) },
            onDismiss = { picking = false },
        )
    }
}

/** 「打标签」弹层（V2 §9.2）：自由输入 + 从已有标签里选，可多个。 */
@Composable
private fun NearbyTagDialog(
    person: WxNearbyPerson,
    existingTags: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    val picked = rememberSaveable(person.id, person.tags) { mutableStateOf(person.tags.joinToString("\u0001")) }
    val selected = picked.value.split("\u0001").filter { it.isNotBlank() }.toSet()
    Column {
        WxDialog(
            onDismiss = onDismiss,
            title = stringResource(R.string.wx_nearby_tag_dialog_title, person.name),
            content = {
                Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WxTextField(
                            value = input,
                            onValueChange = { input = it },
                            placeholder = stringResource(R.string.wx_nearby_tag_hint),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        WxTextButton(
                            text = stringResource(R.string.wx_nearby_tag_add),
                            color = if (input.isNotBlank()) Wx.link else Wx.fg2,
                            onClick = {
                                val tag = input.trim()
                                if (tag.isNotEmpty() && tag !in selected) {
                                    picked.value = (selected + tag).joinToString("\u0001")
                                }
                                input = ""
                            },
                        )
                    }
                    if (existingTags.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            existingTags.take(4).forEach { tag ->
                                val active = tag in selected
                                Text(
                                    tag,
                                    fontSize = 12.sp,
                                    color = if (active) Color.White else Wx.brand,
                                    modifier = Modifier
                                        .background(if (active) Wx.brand else Wx.brand.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                                        .clickable {
                                            picked.value = (
                                                if (active) selected - tag else selected + tag
                                                ).joinToString("\u0001")
                                        }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            },
            confirmText = stringResource(R.string.wx_nearby_confirm),
            dismissText = stringResource(R.string.wx_nearby_cancel),
            onConfirm = { onSave(selected.toList()) },
        )
    }
}

/**
 * 换一批确认层（V2 §9.3）：列出所有「可刷」的随机陌生人（排除世界书角色、用户创建、已转正），
 * 勾选语义 = **保留**；默认只勾聊过天 / 有标签的人；「全部保留」全选 / 再点全不选；
 * 确认时没勾的人刷掉，勾着的空白新人自动打「保留」标签（下次默认继续勾）。
 * 层内加时间控件（V4 §1.1）+ 复选「同时刷新附近人状态」（V5 §3.2，默认勾），确认后世界快进对应时长。
 */
@Composable
private fun NearbyRefreshConfirmDialog(
    data: app.tellev.core.wechat.WechatData,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>, Long, Boolean) -> Unit,
) {
    // 可刷的人：本地、非世界书角色、非用户创建、未转正（纯函数供单测，UI 直接用同一份）。
    val candidates = remember(data.nearbyPeople) { nearbyRefreshCandidates(data) }
    val chatOf = remember(data.chats) { NearbyChatStore.views(data).associateBy { it.personId } }
    val kept = remember(candidates) {
        mutableStateListOf<String>().apply { addAll(nearbyRefreshDefaultKept(candidates)) }
    }
    var elapsedMinutes by rememberSaveable { mutableLongStateOf(WX_NEARBY_DEFAULT_ELAPSED_MINUTES) }
    var refreshMoodsToo by rememberSaveable { mutableStateOf(true) }
    val allKept = candidates.isNotEmpty() && kept.size == candidates.size
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_nearby_refresh_confirm_title),
        content = {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                // 说明（2026-12-26 用户要求：与世界书弹层对齐，换一批此前没有说明）。
                Text(
                    stringResource(R.string.wx_nearby_refresh_random_text),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = Wx.fg1,
                )
                Spacer(Modifier.height(8.dp))
                NearbyElapsedRow(elapsedMinutes, onChange = { elapsedMinutes = it })
                NearbyRefreshMoodsRow(refreshMoodsToo, onToggle = { refreshMoodsToo = !refreshMoodsToo })
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (candidates.isEmpty()) {
                            stringResource(R.string.wx_nearby_refresh_no_candidates)
                        } else {
                            stringResource(R.string.wx_nearby_refresh_keep_summary, kept.size, candidates.size)
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Wx.fg1,
                        modifier = Modifier.weight(1f),
                    )
                    if (candidates.isNotEmpty()) {
                        WxTextButton(
                            text = stringResource(R.string.wx_nearby_refresh_keep_all),
                            onClick = {
                                kept.clear()
                                if (!allKept) kept.addAll(candidates.map { it.id })
                            },
                        )
                    }
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    items(candidates, key = { it.id }) { person ->
                        val lines = chatOf[person.id]?.messages?.size ?: 0
                        NearbyRefreshRow(
                            person = person,
                            note = if (lines > 0) {
                                stringResource(R.string.wx_nearby_chatted_lines, lines)
                            } else {
                                stringResource(R.string.wx_nearby_never_chatted)
                            },
                            kept = person.id in kept,
                            onToggle = {
                                if (person.id in kept) kept.remove(person.id) else kept.add(person.id)
                            },
                        )
                    }
                }
            }
        },
        confirmText = stringResource(R.string.wx_nearby_refresh_confirm),
        dismissText = stringResource(R.string.wx_nearby_cancel),
        onConfirm = { onConfirm(kept.toSet(), elapsedMinutes, refreshMoodsToo) },
    )
}

/** 确认层里的一行：勾选框（勾 = 保留）+ 头像 + 名字 / 标签 + 聊过几条 · 签名（超出省略）。 */
@Composable
private fun NearbyRefreshRow(
    person: WxNearbyPerson,
    note: String,
    kept: Boolean,
    onToggle: () -> Unit,
) {
    val excerpt = person.profile.signature.ifBlank { person.profile.identity }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 5.dp),
    ) {
        Text(
            if (kept) "☑" else "☐",
            fontSize = 17.sp,
            color = if (kept) Wx.brand else Wx.fg2,
        )
        Spacer(Modifier.width(8.dp))
        WxAvatar(file = rememberNearbyAvatarFile(person), name = person.name, size = 40.dp, corner = 10.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    person.name,
                    fontSize = 15.sp,
                    color = Wx.fg0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                person.tags.take(2).forEach { tag ->
                    NearbyTag(text = tag, color = Wx.brand)
                }
            }
            Text(
                if (excerpt.isBlank()) note else "$note · $excerpt",
                fontSize = 12.sp,
                color = Wx.fg2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 附近四处上下文页的固定必带节（2026-12-26，参照剧情分支的上下文面板口径）：把任务
 * 输入、共用本组配置的隐藏调用、以及不走本页的扫描逐条列出来。没有开关，只有说明。
 */
private fun nearbyGenFixedSections(): List<WxFixedContextSection> = listOf(
    WxFixedContextSection(
        "genPlace",
        R.string.wx_nearby_ctx_fixed_place,
        R.string.wx_nearby_ctx_fixed_place_desc,
    ),
    WxFixedContextSection(
        "genMe",
        R.string.wx_nearby_ctx_fixed_me,
        R.string.wx_nearby_ctx_fixed_me_desc,
    ),
    WxFixedContextSection(
        "genConstraints",
        R.string.wx_nearby_ctx_fixed_constraints,
        R.string.wx_nearby_ctx_fixed_constraints_desc,
    ),
    WxFixedContextSection(
        "genVerdict",
        R.string.wx_nearby_ctx_fixed_verdict,
        R.string.wx_nearby_ctx_fixed_verdict_desc,
    ),
    WxFixedContextSection(
        "genScan",
        R.string.wx_nearby_ctx_fixed_scan,
        R.string.wx_nearby_ctx_fixed_scan_desc,
    ),
)

private fun nearbyRefreshFixedSections(): List<WxFixedContextSection> = listOf(
    WxFixedContextSection(
        "refreshList",
        R.string.wx_nearby_ctx_refresh_fixed_list,
        R.string.wx_nearby_ctx_refresh_fixed_list_desc,
    ),
    WxFixedContextSection(
        "refreshPlace",
        R.string.wx_nearby_ctx_refresh_fixed_place,
        R.string.wx_nearby_ctx_refresh_fixed_place_desc,
    ),
    WxFixedContextSection(
        "refreshAnchor",
        R.string.wx_nearby_ctx_refresh_fixed_anchor,
        R.string.wx_nearby_ctx_refresh_fixed_anchor_desc,
    ),
    WxFixedContextSection(
        "refreshScan",
        R.string.wx_nearby_ctx_fixed_scan,
        R.string.wx_nearby_ctx_fixed_scan_desc,
    ),
)

private fun feedFixedSections(): List<WxFixedContextSection> = listOf(
    WxFixedContextSection(
        "feedPeople",
        R.string.wx_nearby_ctx_feed_fixed_people,
        R.string.wx_nearby_ctx_feed_fixed_people_desc,
    ),
    WxFixedContextSection(
        "feedPlace",
        R.string.wx_nearby_ctx_feed_fixed_place,
        R.string.wx_nearby_ctx_feed_fixed_place_desc,
    ),
    WxFixedContextSection(
        "feedProtocol",
        R.string.wx_nearby_ctx_feed_fixed_protocol,
        R.string.wx_nearby_ctx_feed_fixed_protocol_desc,
    ),
)

private fun activityFixedSections(): List<WxFixedContextSection> = listOf(
    WxFixedContextSection(
        "activityInfo",
        R.string.wx_nearby_ctx_activity_fixed_info,
        R.string.wx_nearby_ctx_activity_fixed_info_desc,
    ),
    WxFixedContextSection(
        "activityMembers",
        R.string.wx_nearby_ctx_activity_fixed_members,
        R.string.wx_nearby_ctx_activity_fixed_members_desc,
    ),
    WxFixedContextSection(
        "activityScene",
        R.string.wx_nearby_ctx_activity_fixed_scene,
        R.string.wx_nearby_ctx_activity_fixed_scene_desc,
    ),
)