package app.tellev.feature.wechat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.stopScroll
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.ChatSession
import app.tellev.core.model.ChatSessionSummary
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.ChatTextProcessing
import app.tellev.core.wechat.BranchPrefixOptions
import app.tellev.core.wechat.WX_BRANCH_PROTAGONIST_GROUP
import app.tellev.core.wechat.WX_BRANCH_PROTAGONIST_NEARBY
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WechatSettings
import app.tellev.core.wechat.WechatStoryBranchSummary
import app.tellev.core.wechat.WxModuleMaterials
import app.tellev.feature.chat.rememberChatPluginDisplay
import app.tellev.feature.plugins.rememberPluginSlots
import app.tellev.core.wechat.WxModuleTaskKinds
import app.tellev.core.wechat.branchChatForProtagonist
import app.tellev.core.wechat.branchChatsSnapshot
import app.tellev.core.wechat.branchRecentChatMessages
import app.tellev.core.wechat.createWechatBranch
import app.tellev.core.wechat.moduleTaskMaterials
import app.tellev.core.wechat.renderBranchProfileSnapshot
import app.tellev.core.wechat.selectBranchPrefix
import app.tellev.core.wechat.wechatBranchMeta
import app.tellev.core.wechat.WX_STORY_FILTER_ALL
import app.tellev.feature.chat.ChatBubble
import app.tellev.feature.chat.ChatInputBar
import app.tellev.feature.chat.ChatPanelSizes
import app.tellev.feature.chat.ChatScrollDeltas
import app.tellev.feature.chat.EditMessageCard
import app.tellev.feature.chat.MediaPreviewScreen
import app.tellev.feature.chat.StreamingBubble
import app.tellev.feature.chat.TavernMessageRuntime
import app.tellev.feature.chat.canRegenerateResponse
import app.tellev.feature.chat.parseTavernMessageSlashCommand
import app.tellev.feature.chat.visibleRegexDepths
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ======================================================================
// 创建页：选主线会话 / 锚点 / 带入材料预览 → 创建并开始
// ======================================================================

/**
 * 分支请求里固定必带的材料节（2026-12-26）：这些不走 branchContext 开关，列出来让用户
 * 知道请求里恒有什么；有对应设置页的给「前往设置」跳转（[openFixedSection]）。
 * [prefixContent] / [profileContent] 非空时附只读内容快照（默认折叠可展开，2026-12-26
 * 「会用到的上下文都要能看见」口径）；世界书与预设由正文引擎按会话激活，无法在这里
 * 枚举，只给说明 + 「前往设置」。聊天记录是可开关节，内容快照走编辑器的
 * [WxModuleContextEditor] sectionContents（见创建页接线）。
 */
private fun branchFixedSections(
    prefixContent: String? = null,
    profileContent: String? = null,
): List<WxFixedContextSection> = listOf(
    WxFixedContextSection(
        "prefix",
        R.string.wx_branch_ctx_fixed_prefix,
        R.string.wx_branch_ctx_fixed_prefix_desc,
        R.string.wx_branch_ctx_go_setting,
        contentText = prefixContent,
    ),
    WxFixedContextSection(
        "profile",
        R.string.wx_branch_ctx_fixed_profile,
        R.string.wx_branch_ctx_fixed_profile_desc,
        contentText = profileContent,
    ),
    WxFixedContextSection(
        "worldbook",
        R.string.wx_branch_ctx_fixed_worldbook,
        // 不给「前往设置」：分支世界书不读微信世界书设置（2026-12-26 复核），跳过去纯误导；
        // 真正的控制点（全局禁用 / 角色绑定）在正文侧世界书管理，见说明文案。
        R.string.wx_branch_ctx_fixed_worldbook_desc,
    ),
    WxFixedContextSection(
        "preset",
        R.string.wx_branch_ctx_fixed_preset,
        R.string.wx_branch_ctx_fixed_preset_desc,
    ),
)

/** 固定节的跳转目标：前缀过滤模式 → 剧情上下文设置（世界书不跳——微信世界书设置与分支无关）。 */
private fun openFixedSection(key: String, onOpenSettings: (String) -> Unit) {
    when (key) {
        "prefix" -> onOpenSettings("story")
    }
}

@Composable
internal fun WxStoryBranchCreatePage(
    viewModel: WechatViewModel,
    protagonistKind: String,
    protagonistId: String,
    onBack: () -> Unit,
    onCreated: (String) -> Unit,
    /** 上下文设置里「前往设置」的出口：转到「我」tab 的对应设置子页（worlds / story）。 */
    onOpenSettings: (String) -> Unit = {},
    /** 上下文面板开合提在屏幕级（WechatScreen）：「前往设置」往返要活过分支层重建。 */
    showCtx: Boolean = false,
    onShowCtx: (Boolean) -> Unit = {},
) {
    val data by viewModel.data.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val boundSessionId by viewModel.sessionId.collectAsState()
    val scope = rememberCoroutineScope()
    val graph = LocalTellevGraph.current

    var summaries by remember { mutableStateOf<List<ChatSessionSummary>>(emptyList()) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var baseSession by remember { mutableStateOf<ChatSession?>(null) }
    var anchorIndex by rememberSaveable { mutableIntStateOf(-1) }
    var useFilter by rememberSaveable { mutableStateOf(false) }
    val story = data.sessionSettings
    var filterFloors by rememberSaveable { mutableIntStateOf((story?.storyContextFloors ?: 10).coerceIn(1, 50)) }
    var creating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSessionPicker by remember { mutableStateOf(false) }

    BackHandler(enabled = !showCtx) { onBack() }

    LaunchedEffect(Unit) {
        val list = runCatching { viewModel.dataStore.listChatSessionSummaries() }.getOrDefault(emptyList())
        summaries = list
        val defaultId = boundSessionId?.takeIf { id -> list.any { it.id == id } } ?: list.firstOrNull()?.id
        if (selectedId == null) selectedId = defaultId
    }
    LaunchedEffect(selectedId) {
        val id = selectedId
        baseSession = if (id == null) null else runCatching { viewModel.dataStore.readChatSession(id) }.getOrNull()
        anchorIndex = baseSession?.messages?.lastIndex ?: -1
    }

    val profilePreview = remember(data, protagonistKind, protagonistId) {
        renderBranchProfileSnapshot(data, protagonistKind, protagonistId)
    }
    val isGroupTarget = protagonistKind == WX_BRANCH_PROTAGONIST_GROUP
    val chatFor = remember(data, protagonistKind, protagonistId) {
        branchChatForProtagonist(data, protagonistKind, protagonistId)
    }
    val recentChatCount = remember(data, chatFor, settings.branchContext) {
        branchRecentChatMessages(data, chatFor, settings.branchContext).size
    }
    // 只读内容快照（2026-12-26「会用到的上下文都要能看见」）：前缀楼层逐楼全文、档案快照
    // 全文、聊天记录块全文（群聊分支含「群成员与用户的私聊」）；世界书 / 预设由正文引擎
    // 按会话激活，无法在这里枚举，面板只给说明 + 「前往设置」。
    val ctx = LocalContext.current
    val userLabel = stringResource(R.string.wx_branch_ctx_floor_user)
    val aiLabel = stringResource(R.string.wx_branch_ctx_floor_ai)
    val prefixFloors = remember(baseSession, anchorIndex, useFilter, filterFloors, story) {
        val opts = BranchPrefixOptions(
            useStoryFilter = useFilter,
            storyFloors = filterFloors,
            storyFilter = story?.storyContextFilter ?: WX_STORY_FILTER_ALL,
            storyFilterTags = story?.storyContextFilterTags.orEmpty(),
        )
        selectBranchPrefix(baseSession?.messages.orEmpty(), anchorIndex, opts)
    }
    val prefixCount = prefixFloors.size
    val prefixPreview = remember(prefixFloors, userLabel, aiLabel) {
        prefixFloors.mapIndexed { index, msg ->
            val role = when (msg.role) {
                MessageRole.Character -> aiLabel
                else -> userLabel
            }
            ctx.getString(R.string.wx_branch_ctx_floor_fmt, index + 1, role, msg.content.trim())
        }.joinToString("\n\n")
    }
    val chatsPreview = remember(data, chatFor, settings, profilePreview) {
        branchChatsSnapshot(data, settings, chatFor, profilePreview.first).second
    }
    val anchorSnippet = baseSession?.messages?.getOrNull(anchorIndex)?.content?.trim()?.take(120).orEmpty()

    Box(Modifier.fillMaxSize().background(Wx.bg0)) {
        Column(Modifier.fillMaxSize()) {
            WxTopBar(title = stringResource(R.string.wx_branch_create_title), onBack = onBack)
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            ) {
                WxSectionTitle(stringResource(R.string.wx_branch_create_base))
                WxCellsGroup {
                    val current = summaries.firstOrNull { it.id == selectedId }
                    WxCell(
                        title = current?.displayTitle?.ifBlank { current.title } ?: "—",
                        desc = current?.let { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(it.modifiedAtMillis)) },
                        onClick = { showSessionPicker = true },
                    )
                }
                Spacer(Modifier.height(16.dp))
                WxSectionTitle(stringResource(R.string.wx_branch_create_anchor))
                WxCellsGroup {
                    Column(Modifier.fillMaxWidth().background(Wx.bg2).padding(16.dp)) {
                        val total = baseSession?.messages?.size ?: 0
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (anchorIndex >= 0) {
                                    stringResource(R.string.wx_branch_create_anchor_fmt, anchorIndex + 1, total)
                                } else {
                                    stringResource(R.string.wx_branch_create_anchor_empty)
                                },
                                fontSize = 16.sp,
                                color = Wx.fg0,
                                modifier = Modifier.weight(1f),
                            )
                            if (total > 0) {
                                WxTextButton("−", onClick = { anchorIndex = (anchorIndex - 1).coerceAtLeast(0) })
                                WxTextButton("+", onClick = { anchorIndex = (anchorIndex + 1).coerceAtMost(total - 1) })
                            }
                        }
                        if (anchorSnippet.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(anchorSnippet, fontSize = 13.sp, lineHeight = 18.sp, color = Wx.fg1)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                WxSectionTitle(stringResource(R.string.wx_branch_create_prefix, prefixCount))
                WxCellsGroup {
                    Column(Modifier.fillMaxWidth().background(Wx.bg2).padding(16.dp)) {
                        Text(
                            stringResource(R.string.wx_branch_create_prefix, prefixCount),
                            fontSize = 16.sp,
                            color = Wx.fg0,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.wx_branch_create_filter),
                                    fontSize = 15.sp,
                                    color = Wx.fg0,
                                )
                                Text(
                                    stringResource(R.string.wx_branch_create_filter_hint),
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = Wx.fg1,
                                )
                            }
                            Switch(checked = useFilter, onCheckedChange = { useFilter = it })
                        }
                        if (useFilter) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(R.string.wx_branch_create_filter_floors, filterFloors),
                                    fontSize = 15.sp,
                                    color = Wx.fg0,
                                    modifier = Modifier.weight(1f),
                                )
                                WxTextButton("−", onClick = { filterFloors = (filterFloors - 1).coerceAtLeast(1) })
                                WxTextButton("+", onClick = { filterFloors = (filterFloors + 1).coerceAtMost(50) })
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                WxSectionTitle(stringResource(R.string.wx_branch_create_materials))
                WxCellsGroup {
                    Column(Modifier.fillMaxWidth().background(Wx.bg2).padding(16.dp)) {
                        Text(
                            text = if (profilePreview.second.isNotBlank()) {
                                stringResource(
                                    if (isGroupTarget) R.string.wx_branch_create_group_profile else R.string.wx_branch_create_profile,
                                    profilePreview.first,
                                )
                            } else {
                                stringResource(
                                    if (isGroupTarget) R.string.wx_branch_create_group_profile_empty
                                    else R.string.wx_branch_create_profile_empty,
                                )
                            },
                            fontSize = 15.sp,
                            color = Wx.fg0,
                        )
                        if (profilePreview.second.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(profilePreview.second.take(160), fontSize = 12.sp, lineHeight = 16.sp, color = Wx.fg1)
                        }
                        Spacer(Modifier.height(8.dp))
                        val cfg = settings.branchContext
                        Text(
                            text = if (cfg.chats && recentChatCount > 0) {
                                stringResource(R.string.wx_branch_create_chats, recentChatCount, cfg.chatDays)
                            } else {
                                stringResource(R.string.wx_branch_create_chats_off)
                            },
                            fontSize = 15.sp,
                            color = Wx.fg0,
                        )
                        Spacer(Modifier.height(8.dp))
                        WxTextButton(
                            text = stringResource(R.string.wx_branch_ctx_entry),
                            onClick = { onShowCtx(true) },
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                // 创建提醒（2026-12-28）：分支位置直接落全局地图，拿主线人物开支线会冲位置 /
                // 时间——说明文字放在按钮前，不弹窗、不加开关。
                Text(
                    stringResource(R.string.wx_branch_create_location_hint),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = Wx.fg1,
                )
                Spacer(Modifier.height(12.dp))
            }
            // 「创建并开始」固定底部常驻（2026-12-28）：原先排在滚动内容最末尾，得滚完整页才
            // 看得到；现在配置照常滚动，按钮一直都在，创建失败的错误也落在按钮上方。
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Wx.bg1)
                    .navigationBarsPadding(),
            ) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.line))
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    error?.let { message ->
                        Text(message, fontSize = 14.sp, color = Wx.red)
                        Spacer(Modifier.height(8.dp))
                    }
                    WxPrimaryButton(
                        text = stringResource(R.string.wx_branch_create_start),
                        enabled = !creating && baseSession != null,
                        onClick = {
                            val base = baseSession ?: return@WxPrimaryButton
                            creating = true
                            error = null
                            val prefixOptions = BranchPrefixOptions(
                                useStoryFilter = useFilter,
                                storyFloors = filterFloors,
                                storyFilter = story?.storyContextFilter ?: WX_STORY_FILTER_ALL,
                                storyFilterTags = story?.storyContextFilterTags.orEmpty(),
                            )
                            scope.launch {
                                val result = runCatching {
                                    createWechatBranch(
                                        dataStore = viewModel.dataStore,
                                        data = data,
                                        settings = settings,
                                        base = base,
                                        anchorIndex = anchorIndex,
                                        protagonistKind = protagonistKind,
                                        protagonistId = protagonistId,
                                        prefixOptions = prefixOptions,
                                        createdAtMillis = data.nowMillis,
                                    )
                                }
                                creating = false
                                result.onSuccess { branch ->
                                    // 新分支未合并 → 正文侧立刻显示「聊天暂不注入正文」横幅。
                                    graph.wechatBranchRevision.value += 1
                                    onCreated(branch.id)
                                }
                                    .onFailure { e -> error = UiStrings.get(S.wx_branch_create_failed, e.message.orEmpty()) }
                            }
                        },
                    )
                }
            }
        }
        if (showCtx) {
            WxModuleContextSettingsPage(
                titleRes = R.string.wx_branch_ctx_title,
                hintRes = R.string.wx_branch_ctx_hint,
                ctx = settings.branchContext,
                onContext = { next -> viewModel.saveSettings(settings.copy(branchContext = next)) },
                includeKeys = setOf(WxModuleMaterials.CHATS),
                fixedSections = branchFixedSections(prefixPreview, profilePreview.second),
                onOpenFixed = { key -> openFixedSection(key, onOpenSettings) },
                descOverrides = mapOf(WxModuleMaterials.CHATS to R.string.wx_branch_ctx_desc_chats),
                sectionContents = mapOf(WxModuleMaterials.CHATS to chatsPreview),
                onDismiss = { onShowCtx(false) },
            )
        }
    }

    if (showSessionPicker) {
        WxDialog(
            onDismiss = { showSessionPicker = false },
            title = stringResource(R.string.wx_branch_create_base),
            content = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    summaries.forEach { summary ->
                        val selected = summary.id == selectedId
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedId = summary.id
                                    showSessionPicker = false
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    summary.displayTitle.ifBlank { summary.title },
                                    fontSize = 16.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) Wx.brand else Wx.fg0,
                                )
                                Text(
                                    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(summary.lastMessageAtMillis)),
                                    fontSize = 12.sp,
                                    color = Wx.fg1,
                                )
                            }
                        }
                    }
                }
            },
            dismissText = stringResource(R.string.wx_cancel),
            onDismissConfirm = { showSessionPicker = false },
        )
    }
}

// ======================================================================
// 分支列表页（发现页入口）：按挂靠角色分组、未合并在前；点击进窗口、长按删除
// ======================================================================

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WxStoryBranchListPage(
    viewModel: WechatViewModel,
    onBack: () -> Unit,
    onOpenBranch: (String) -> Unit,
    onBranchDeleted: (String) -> Unit = {},
    /** 分支窗口控制器表（后台流式/未读状态来源）；无控制器的分支只显示磁盘状态。 */
    controllers: Map<String, StoryBranchController> = emptyMap(),
    /** 上下文设置里「前往设置」的出口：转到「我」tab 的对应设置子页（worlds / story）。 */
    onOpenSettings: (String) -> Unit = {},
    /** 上下文面板开合提在屏幕级（WechatScreen）：「前往设置」往返要活过分支层重建。 */
    showCtx: Boolean = false,
    onShowCtx: (Boolean) -> Unit = {},
) {
    val settings by viewModel.settings.collectAsState()
    val sessionId by viewModel.sessionId.collectAsState()
    val scope = rememberCoroutineScope()
    var refreshKey by remember { mutableIntStateOf(0) }
    var branches by remember { mutableStateOf<List<ChatSession>>(emptyList()) }
    var pendingDelete by remember { mutableStateOf<ChatSession?>(null) }

    BackHandler(enabled = !showCtx && pendingDelete == null) { onBack() }

    LaunchedEffect(sessionId, refreshKey) {
        branches = runCatching { viewModel.dataStore.listWechatBranchSessions(sessionId) }.getOrDefault(emptyList())
    }

    // 分组：挂靠角色为组头；组内未合并（还有锚点后的楼层未并入）在前，其余按创建时间倒序。
    val groups: List<Pair<String, List<ChatSession>>> = remember(branches) {
        branches.groupBy { branch ->
            val meta = branch.wechatBranchMeta()
            "${meta?.protagonistKind ?: ""}|${meta?.protagonistId ?: ""}"
        }.toList().sortedWith(
            compareByDescending<Pair<String, List<ChatSession>>> { (_, list) ->
                list.any { branch ->
                    val meta = branch.wechatBranchMeta()
                    // 已结束的分支不再算「进行中」（2026-12-29），不参与置前排序。
                    meta != null && meta.endedAtMillis == 0L &&
                        WechatStoryBranchSummary.hasUnmergedFloors(branch, meta)
                }
            }.thenByDescending { (_, list) ->
                list.maxOfOrNull { it.wechatBranchMeta()?.createdAtMillis ?: 0L } ?: 0L
            },
        )
    }

    Box(Modifier.fillMaxSize().background(Wx.bg0)) {
        Column(Modifier.fillMaxSize()) {
            WxTopBar(
                title = stringResource(R.string.wx_branch_list_title),
                onBack = onBack,
                actions = {
                    WxTextButton(
                        text = stringResource(R.string.wx_branch_ctx_entry),
                        onClick = { onShowCtx(true) },
                        modifier = Modifier.padding(end = 8.dp),
                    )
                },
            )
            if (branches.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.wx_branch_list_empty),
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        color = Wx.fg1,
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    groups.forEach { (key, list) ->
                        val meta0 = list.firstOrNull()?.wechatBranchMeta()
                        item(key = "hdr-$key") {
                            WxSectionTitle(meta0?.protagonistName?.ifBlank { meta0.protagonistId }.orEmpty())
                        }
                        itemsIndexed(
                            items = list.sortedWith(
                                compareByDescending<ChatSession> { branch ->
                                    val meta = branch.wechatBranchMeta()
                                    meta != null && meta.endedAtMillis == 0L &&
                                        WechatStoryBranchSummary.hasUnmergedFloors(branch, meta)
                                }.thenByDescending { it.wechatBranchMeta()?.createdAtMillis ?: 0L },
                            ),
                            key = { _, branch -> branch.id },
                        ) { _, branch ->
                            val meta = branch.wechatBranchMeta()
                            val timeText = meta?.createdAtMillis?.takeIf { it != 0L }?.let {
                                app.tellev.core.wechat.WechatTimeFormat.fmt(it, "MM-dd HH:mm")
                            } ?: "—"
                            val desc = when {
                                meta != null && meta.endedAtMillis > 0 ->
                                    stringResource(R.string.wx_branch_list_desc_ended, timeText)
                                meta != null && meta.mergedUpToFloor >= 0 ->
                                    stringResource(R.string.wx_branch_list_desc_merged, timeText, meta.mergedUpToFloor + 1)
                                else -> stringResource(R.string.wx_branch_list_desc_unmerged, timeText)
                            }
                            val live = controllers[branch.id]?.state?.collectAsState()?.value
                            val statusText = when (live?.activityKind()) {
                                BranchActivityKind.THINKING -> stringResource(R.string.wx_branch_activity_thinking)
                                BranchActivityKind.STREAMING -> stringResource(R.string.wx_branch_activity_streaming)
                                BranchActivityKind.READY -> stringResource(R.string.wx_branch_activity_ready)
                                BranchActivityKind.FAILED -> stringResource(R.string.wx_branch_activity_failed)
                                null -> null
                            }
                            Box(
                                Modifier.combinedClickable(
                                    onClick = { onOpenBranch(branch.id) },
                                    onLongClick = { pendingDelete = branch },
                                ),
                            ) {
                                WxCell(
                                    title = meta?.protagonistName?.ifBlank { meta.protagonistId } ?: branch.title,
                                    desc = if (statusText != null) "$statusText · $desc" else desc,
                                    leading = { WxIconChip(WxIcNote, Wx.brand) },
                                    trailing = {
                                        if (live != null && (live.isGenerating || live.unread)) {
                                            WxBadge(1, dot = true)
                                        }
                                    },
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
        if (showCtx) {
            WxModuleContextSettingsPage(
                titleRes = R.string.wx_branch_ctx_title,
                hintRes = R.string.wx_branch_ctx_hint,
                ctx = settings.branchContext,
                onContext = { next -> viewModel.saveSettings(settings.copy(branchContext = next)) },
                includeKeys = setOf(WxModuleMaterials.CHATS),
                // 列表页没有「待建的分支」，只给口径说明不给内容快照（具体内容在创建页看）。
                fixedSections = branchFixedSections(),
                onOpenFixed = { key -> openFixedSection(key, onOpenSettings) },
                descOverrides = mapOf(WxModuleMaterials.CHATS to R.string.wx_branch_ctx_desc_chats),
                onDismiss = { onShowCtx(false) },
            )
        }
    }

    pendingDelete?.let { branch ->
        val name = branch.wechatBranchMeta()?.protagonistName.orEmpty()
        WxDialog(
            onDismiss = { pendingDelete = null },
            title = stringResource(R.string.wx_branch_delete_title),
            text = stringResource(R.string.wx_branch_delete_message, name),
            confirmText = stringResource(R.string.wx_branch_delete),
            onConfirm = {
                val id = branch.id
                pendingDelete = null
                scope.launch {
                    runCatching { viewModel.dataStore.deleteChatSession(id) }
                    onBranchDeleted(id)
                    refreshKey++
                }
            },
            destructive = true,
            dismissText = stringResource(R.string.wx_cancel),
            onDismissConfirm = { pendingDelete = null },
        )
    }
}

// ======================================================================
// 分支窗口：复用正文气泡/输入栏/流式组件；前缀只读；顶部「融入正文」
// ======================================================================

@Composable
internal fun WxStoryBranchWindow(
    viewModel: WechatViewModel,
    controller: StoryBranchController,
    onBack: () -> Unit,
) {
    val st by controller.state.collectAsState()
    val graph = LocalTellevGraph.current
    val dataRoot = remember(graph) { graph.dataStore.layout.root.toFile() }
    // 正文气泡的预设显示正则会把 <summary>/<comment>/<options> 等块转成 ```html 前端卡片，
    // TavernHtmlPanel 需要非空 RuntimeToken 才会真正渲染（token==null 直接 return）。
    // 分支窗口用稳定的合成 token + 只读的变量/上下文快照，让分支里的正文卡片跟正文一样显示。
    val runtimeToken = remember(controller) {
        app.tellev.core.extension.RuntimeToken(
            sessionId = controller.state.value.branchId,
            generation = 0L,
            source = "wechat_branch",
        )
    }
    // 分支窗口可见性：离开后后台生成完成/失败才亮未读红点；进入窗口即清除未读。
    DisposableEffect(controller) {
        controller.setWindowVisible(true)
        onDispose { controller.setWindowVisible(false) }
    }
    val scope = rememberCoroutineScope()
    // 输入栏用 TextFieldValue 草稿（与正文 ChatScreen 同款）：HTML 面板的 setInput/
    // triggerSlash 直接写 text，光标落在末尾。
    var draftValue by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var editingIndex by remember(controller) { mutableStateOf<Int?>(null) }
    var editText by remember(controller) { mutableStateOf("") }
    var mergeOpen by remember(controller) { mutableStateOf(false) }
    var undoConfirm by remember(controller) { mutableStateOf(false) }
    // 结束分支确认弹窗（2026-12-29）。
    var endConfirm by remember(controller) { mutableStateOf(false) }
    // 长按发送键：先确认再重新生成最近一次回复（与正文 ChatScreen 同口径）。
    var showRegenerateConfirm by remember(controller) { mutableStateOf(false) }
    var mergeToFloor by remember(controller) { mutableIntStateOf(-1) }
    var hadDraft by remember(controller) { mutableStateOf(false) }
    if (st.mergeDraft != null) hadDraft = true
    LaunchedEffect(st.mergeDraft) {
        if (st.mergeDraft == null && hadDraft) {
            mergeOpen = false
            hadDraft = false
        }
    }
    var editingRecap by remember(controller, st.mergeDraft) {
        mutableStateOf(st.mergeDraft?.recap.orEmpty())
    }
    val meta = st.meta
    val anchorIndex = meta?.anchorIndex ?: -1
    val messages = st.messages
    // 分支已结束（2026-12-29）：只读——不渲染输入栏 / 融入正文 / 撤销，楼层不可再动。
    val ended = meta != null && meta.endedAtMillis > 0
    val canMerge = !ended && meta != null && messages.lastIndex >= WechatStoryBranchSummary.nextMergeFrom(meta)
    val listState = rememberLazyListState()
    val depths = remember(messages) { visibleRegexDepths(messages) }
    val macroContext = remember(st.session, st.character, st.personaName, st.worldBooks) {
        val character = st.character
        val session = st.session
        if (character != null && session != null) {
            ChatTextProcessing.context(
                character = character,
                session = session,
                userName = st.personaName.ifBlank { "User" },
                persona = WechatPromptKit.presetModePersona(st.personaName.ifBlank { "User" }, ""),
                worldBooks = st.worldBooks,
            )
        } else {
            null
        }
    }

    // ── HTML 卡片滚动管线（与正文 ChatScreen 同款三件套）──
    // 旧实现只有一条「新楼落地就 animateScrollToItem 拽到底」，且 WebView 边界拖拽
    // 回传和高度锚定都没接：HTML/图片上滑不动、列表测量回填时跳动、上翻被拽回底部。
    val flingBehavior = androidx.compose.foundation.gestures.ScrollableDefaults.flingBehavior()
    var nativeTouch by remember(controller) { mutableStateOf(false) }
    val busy = rememberUpdatedState(nativeTouch || listState.isScrollInProgress)
    val sizes = remember(controller) { ChatPanelSizes { busy.value } }
    val messagePositions = rememberUpdatedState(remember(messages) {
        messages.mapIndexed { index, message -> message.id to index }.toMap()
    })
    val scrollDeltas = remember(controller) { ChatScrollDeltas() }
    val dragSignals = remember(controller) { Channel<Unit>(Channel.CONFLATED) }
    var flingJob by remember(controller) { mutableStateOf<Job?>(null) }
    val onHtmlBoundaryDrag: (Float) -> Unit = { delta -> scrollDeltas.add(delta); dragSignals.trySend(Unit) }
    LaunchedEffect(dragSignals, listState) {
        for (signal in dragSignals) {
            withFrameNanos { }
            val delta = scrollDeltas.drain()
            if (delta != 0f) listState.scrollBy(delta)
        }
    }
    LaunchedEffect(sizes, listState) {
        snapshotFlow { busy.value }.collect { scrolling ->
            if (!scrolling) {
                val anchor = listState.layoutInfo.visibleItemsInfo.firstOrNull()
                val offset = listState.firstVisibleItemScrollOffset
                if (sizes.flush() && anchor != null) {
                    // 请求同一个 keyed 锚点做下一帧测量，WebView 高度回填不挪列表。
                    val index = messagePositions.value[anchor.key] ?: anchor.index.coerceAtMost(
                        (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
                    listState.requestScrollToItem(index, offset)
                }
            }
        }
    }
    DisposableEffect(sizes, dragSignals) {
        onDispose { sizes.clear(); dragSignals.close(); flingJob?.cancel() }
    }
    // 跟读态：贴底自动跟最新楼层；用户上翻（onHtmlScrollStart / 手动滚动离开底部）即停。
    var followLatest by remember(controller) { mutableStateOf(true) }
    val onHtmlScrollStart: () -> Unit = {
        nativeTouch = true
        followLatest = false
        flingJob?.cancel()
        scope.launch { listState.stopScroll(androidx.compose.foundation.MutatePriority.UserInput) }

    }
    val onHtmlScrollEnd: () -> Unit = { nativeTouch = false }
    val onHtmlBoundaryFling: (Float) -> Unit = { velocity ->
        flingJob?.cancel()
        flingJob = scope.launch {
            val remaining = scrollDeltas.drain()
            if (remaining != 0f) listState.scrollBy(remaining)
            listState.scroll(androidx.compose.foundation.MutatePriority.UserInput) {
                with(flingBehavior) { performFling(velocity) }
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { !busy.value && !listState.canScrollForward }
            .collect { atEnd -> if (atEnd) followLatest = true }
    }
    // 高楼层（整卡 HTML）可能好几屏高：滚到楼层底部而不是顶部；用户拖动中不抢。
    LaunchedEffect(messages.size, st.isGenerating, st.streamingText, st.streamingReasoning) {
        if (followLatest && !busy.value && messages.isNotEmpty()) {
            val streaming = st.isGenerating && (st.streamingText.isNotEmpty() || st.streamingReasoning.isNotEmpty())
            val target = if (streaming) messages.size else messages.lastIndex
            listState.scrollToItem(target, Int.MAX_VALUE)
        }
    }

    // ── 媒体生图（分支控制器自挂管线）：气泡图卡 + 正文同款媒体预览弹层 ──
    // 插件 UI 面与正文聊天对齐：楼层气泡里的 slot 菜单 / 插件渲染展示也要可用。
    val slots = rememberPluginSlots(sessionId = st.branchId, characterId = st.character?.id)
    val pluginDisplay = rememberChatPluginDisplay(graph.pluginHub, st.branchId)
    val mediaRecords by controller.mediaRecords.collectAsState()
    val streamingMediaRecords by controller.streamingMediaRecords.collectAsState()
    val mediaTagRegexes by controller.mediaTagRegexes.collectAsState()
    val mediaDeclareTagNames by controller.mediaDeclareTagNames.collectAsState()
    val mediaRegeneratingIds by controller.mediaRegeneratingIds.collectAsState()
    val mediaVideoDefaultSound by controller.mediaVideoDefaultSound.collectAsState()
    val floorRegenBusy by controller.mediaFloorRegenBusy.collectAsState()
    val ctx = LocalContext.current
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current
    val mediaPreviewSnackbar = remember { androidx.compose.material3.SnackbarHostState() }
    var showMediaPreview by remember(controller) { mutableStateOf(false) }
    var mediaPreviewModel by remember(controller) { mutableStateOf<app.tellev.feature.chat.MediaPreviewModel?>(null) }
    var mediaPreviewTab by remember(controller) { mutableStateOf(0) }
    var mediaPreviewPendingOnly by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(
        showMediaPreview,
        messages,
        st.isGenerating,
        mediaRecords,
        streamingMediaRecords,
        mediaTagRegexes,
        mediaDeclareTagNames,
    ) {
        if (!showMediaPreview) return@LaunchedEffect
        kotlinx.coroutines.delay(150)
        controller.buildMediaPreview(messages, st.isGenerating) { mediaPreviewModel = it }
    }
    LaunchedEffect(controller) {
        controller.mediaFloorRegenEvents.collect { event ->
            val text = if (event.fail == 0) {
                ctx.getString(R.string.mediagen_floor_regen_done, event.floorIndex, event.ok)
            } else {
                ctx.getString(R.string.mediagen_floor_regen_partial, event.floorIndex, event.ok, event.fail)
            }
            mediaPreviewSnackbar.showSnackbar(text)
        }
    }

    // HTML 前端面板运行时：scroll/fling 管线 + 输入框草稿读写。request 只接
    // 「写输入框」类操作（选项栏点击 / /setinput）：其余保持拒绝——分支是只读
    // 快照设计，不接正文扩展宿主的会话写操作。
    fun branchRuntime(messageIndex: Int, messageId: String) = TavernMessageRuntime(
        token = runtimeToken,
        messageIndex = messageIndex,
        messageId = messageId,
        sizes = sizes,
        onScrollStart = onHtmlScrollStart,
        onScrollEnd = onHtmlScrollEnd,
        onBoundaryFling = onHtmlBoundaryFling,
        variablesJson = { controller.messageVariablesJson() },
        contextJson = { controller.messageContextJson() },
        contextFieldsJson = { controller.messageContextJson(it) },
        currentInput = { draftValue.text },
        request = { operation, payload, callback ->
            when (operation) {
                "setInput" -> {
                    val text = runCatching {
                        (kotlinx.serialization.json.Json.parseToJsonElement(payload)
                            as? kotlinx.serialization.json.JsonObject)
                            ?.get("text")?.jsonPrimitive?.content
                    }.getOrNull().orEmpty()
                    draftValue = TextFieldValue(text, TextRange(text.length))
                    callback(true, "{\"ok\":true}")
                }
                "triggerSlash" -> {
                    val script = runCatching {
                        (kotlinx.serialization.json.Json.parseToJsonElement(payload)
                            as? kotlinx.serialization.json.JsonObject)
                            ?.get("script")?.jsonPrimitive?.content
                    }.getOrNull().orEmpty()
                    val action = parseTavernMessageSlashCommand(script)
                    // 分支里 slash 只允许改输入框；发送/删楼等一律不执行。
                    action.setInputText?.let { draftValue = TextFieldValue(it, TextRange(it.length)) }
                    val handled = action.setInputText != null
                    callback(handled, if (handled) "{\"handled\":true,\"pipe\":\"\"}" else "{}")
                }
                else -> callback(false, "{}")
            }
        },
    )

    BackHandler(enabled = mergeOpen || editingIndex != null) {
        if (mergeOpen) mergeOpen = false else editingIndex = null
    }
    BackHandler(enabled = !mergeOpen && editingIndex == null) { onBack() }

    LaunchedEffect(mergeOpen, meta, messages.size) {
        if (mergeOpen && meta != null) {
            val from = WechatStoryBranchSummary.nextMergeFrom(meta)
            if (mergeToFloor < from || mergeToFloor > messages.lastIndex) {
                mergeToFloor = messages.lastIndex.coerceAtLeast(from)
            }
        }
    }

    // 2026-12-26：不再套 App 的 Material 配色。本页外壳是微信皮肤（Wx.bg0 等），
    // 正文组件若沿用 App 深/浅配色，会在「微信白色皮肤 + App 深色」这类组合下白底浅字、
    // 输入栏发黑（实测截图）。这里直接继承 WechatScreen 已提供的微信调色板 M3 方案。
    Column(
        Modifier
            .fillMaxSize()
            .background(Wx.bg0)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        WxTopBar(
            title = stringResource(R.string.wx_branch_window_title, meta?.protagonistName.orEmpty()),
            subtitle = when {
                meta == null -> null
                ended -> stringResource(R.string.wx_branch_status_ended)
                meta.mergedUpToFloor >= 0 -> stringResource(R.string.wx_branch_status_merged, meta.mergedUpToFloor + 1)
                else -> stringResource(R.string.wx_branch_status_unmerged)
            },
            onBack = {
                if (mergeOpen) {
                    mergeOpen = false
                } else {
                    onBack()
                }
            },
            actions = {
                if (meta != null && !st.mergeWriting) {
                    if (!mergeOpen && canMerge) {
                        WxTextButton(
                            text = stringResource(R.string.wx_branch_merge_entry),
                            onClick = { mergeOpen = true },
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    } else if (mergeOpen) {
                        WxTextButton(
                            text = stringResource(R.string.wx_cancel),
                            onClick = { mergeOpen = false },
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                    if (!mergeOpen && !ended && meta.mergeHistory.isNotEmpty()) {
                        WxTextButton(
                            text = stringResource(R.string.wx_branch_undo),
                            onClick = { undoConfirm = true },
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                    // 结束分支（2026-12-29）：进行中才可点；确认后落 endedAtMillis，窗口转只读。
                    if (!mergeOpen && !ended) {
                        WxTextButton(
                            text = stringResource(R.string.wx_branch_end_action),
                            onClick = { endConfirm = true },
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                }
            },
        )

        // 提示 / 报错条（点击清除）
        val banner = st.mergeNotice ?: st.mergeError ?: st.error
        if (banner != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (st.mergeNotice != null) controller.clearMergeNotice()
                        else if (st.mergeError != null) controller.clearMergeError()
                        else controller.clearError()
                    }
                    .background(Wx.bg1)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(banner, fontSize = 13.sp, color = if (st.error != null || st.mergeError != null) Wx.red else Wx.fg0)
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                st.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
                mergeOpen -> {
                    // 融入正文页：范围选择 → 生成总结 → 编辑回顾 → 写入正文
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                    ) {
                        val from = meta?.let { WechatStoryBranchSummary.nextMergeFrom(it) } ?: 0
                        val lastIndex = messages.lastIndex
                        val minTo = from.coerceAtMost(lastIndex)
                        val to = mergeToFloor.coerceIn(minTo, maxOf(minTo, lastIndex))
                        WxSectionTitle(stringResource(R.string.wx_branch_merge_title))
                        WxCellsGroup {
                            Column(Modifier.fillMaxWidth().background(Wx.bg2).padding(16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        stringResource(R.string.wx_branch_merge_range, from + 1, to + 1),
                                        fontSize = 15.sp,
                                        color = Wx.fg0,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (to > minTo) {
                                        WxTextButton("−", onClick = { mergeToFloor = to - 1 })
                                    }
                                    if (to < lastIndex) {
                                        WxTextButton("+", onClick = { mergeToFloor = to + 1 })
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                if (!st.mergeSummarizing && !st.mergeWriting) {
                                    WxPrimaryButton(
                                        text = if (st.mergeDraft == null) {
                                            stringResource(R.string.wx_branch_merge_generate)
                                        } else {
                                            stringResource(R.string.wx_branch_merge_regenerate)
                                        },
                                        enabled = lastIndex >= from,
                                        tonal = st.mergeDraft != null,
                                        onClick = {
                                            mergeToFloor = to
                                            controller.requestSummary(from, to)
                                        },
                                    )
                                } else {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            stringResource(
                                                if (st.mergeSummarizing) R.string.wx_branch_merge_working
                                                else R.string.wx_branch_merge_write,
                                            ),
                                            fontSize = 15.sp,
                                            color = Wx.fg1,
                                        )
                                    }
                                }
                            }
                        }
                        st.mergeDraft?.let { draft ->
                            Spacer(Modifier.height(16.dp))
                            if (draft.points.isNotEmpty()) {
                                WxSectionTitle(stringResource(R.string.wx_branch_merge_points_label))
                                WxCellsGroup {
                                    Column(Modifier.fillMaxWidth().background(Wx.bg2).padding(16.dp)) {
                                        draft.points.forEach { point ->
                                            Text("· $point", fontSize = 14.sp, lineHeight = 20.sp, color = Wx.fg0)
                                        }
                                    }
                                }
                                Spacer(Modifier.height(16.dp))
                            }
                            WxSectionTitle(stringResource(R.string.wx_branch_merge_recap_label))
                            WxTextField(
                                value = editingRecap,
                                onValueChange = { editingRecap = it },
                                minLines = 6,
                                maxLines = 16,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            // 预设「小总结」包裹标签（2026-12-29）：扫到了就亮出来让用户核对。
                            if (draft.summaryTag != null) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    stringResource(R.string.wx_branch_merge_tag_hint, draft.summaryTag),
                                    fontSize = 13.sp,
                                    color = Wx.fg1,
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            WxPrimaryButton(
                                text = stringResource(R.string.wx_branch_merge_write),
                                enabled = !st.mergeWriting && !st.mergeSummarizing,
                                onClick = { controller.writeMerge(editingRecap) },
                            )
                            Spacer(Modifier.height(8.dp))
                            WxTextButton(
                                text = stringResource(R.string.wx_cancel),
                                onClick = { mergeOpen = false },
                            )
                        }
                        if (!st.mergeSummarizing && st.mergeDraft == null && lastIndex < from) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                stringResource(R.string.wx_branch_merge_no_floors),
                                fontSize = 14.sp,
                                color = Wx.fg1,
                            )
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                        contentPadding = PaddingValues(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(messages, key = { _, msg -> msg.id }) { index, message ->
                            if (editingIndex == index) {
                                EditMessageCard(
                                    initialText = editText,
                                    onConfirm = { newText ->
                                        controller.editMessage(index, newText)
                                        editingIndex = null
                                    },
                                    onCancel = { editingIndex = null },
                                )
                            } else {
                                val readOnly = index <= anchorIndex || ended
                                ChatBubble(
                                    message = message,
                                    slots = slots,
                                    pluginDisplay = pluginDisplay,
                                    character = st.character,
                                    characterAvatar = null,
                                    dataRoot = dataRoot,
                                    preset = st.preset,
                                    userName = st.personaName.ifBlank { "User" },
                                    depth = depths.getOrElse(index) { 0 },
                                    htmlPanelMaxHeight = 420.dp,
                                    bubbleAlpha = 0.85f,
                                    chatFontSizeSp = 16,
                                    mediaRecords = mediaRecords.filter { it.messageId == message.id },
                                    onRegenerateMedia = { controller.regenerateMedia(it) },
                                    mediaTagRegexes = mediaTagRegexes,
                                    videoDefaultSound = mediaVideoDefaultSound,
                                    declareTagNames = mediaDeclareTagNames,
                                    regeneratingMediaIds = mediaRegeneratingIds,
                                    tavernRuntime = branchRuntime(index, message.id),
                                    onHtmlBoundaryDrag = onHtmlBoundaryDrag,
                                    onSwipeLeft = { controller.swipeMessage(index, 1) },
                                    onSwipeRight = { controller.swipeMessage(index, -1) },
                                    canRegenerate = !readOnly && !st.isGenerating && canRegenerateResponse(messages, index),
                                    onRegenerate = { controller.regenerateResponse(message.id) },
                                    onEdit = {
                                        editingIndex = index
                                        editText = message.content
                                    },
                                    onDelete = { controller.deleteMessage(index) },
                                    macroContext = macroContext,
                                    readOnly = readOnly,
                                )
                            }
                            if (index == anchorIndex && anchorIndex >= 0) {
                                Column(
                                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(
                                        stringResource(R.string.wx_branch_prefix_divider, anchorIndex + 1),
                                        fontSize = 12.sp,
                                        color = Wx.fg2,
                                    )
                                    Text(
                                        stringResource(R.string.wx_branch_prefix_readonly),
                                        fontSize = 11.sp,
                                        color = Wx.fg2,
                                    )
                                }
                            }
                        }
                        if (st.isGenerating && (st.streamingText.isNotEmpty() || st.streamingReasoning.isNotEmpty())) {
                            item(key = "streaming") {
                                StreamingBubble(
                                    text = st.streamingText,
                                    reasoning = st.streamingReasoning,
                                    characterName = st.character?.name ?: "",
                                    character = st.character,
                                    preset = st.preset,
                                    bubbleAlpha = 0.85f,
                                    chatFontSizeSp = 16,
                                    userName = st.personaName.ifBlank { "User" },
                                    availableMaxHeight = 420.dp,
                                    mediaRecords = streamingMediaRecords,
                                    onRegenerateMedia = { controller.regenerateMedia(it) },
                                    mediaTagRegexes = mediaTagRegexes,
                                    videoDefaultSound = mediaVideoDefaultSound,
                                    declareTagNames = mediaDeclareTagNames,
                                    tavernRuntime = branchRuntime(messages.size, "streaming").copy(
                                        allowContentUpdates = followLatest,
                                    ),
                                    onHtmlBoundaryDrag = onHtmlBoundaryDrag,
                                    macroContext = macroContext,
                                    dataRoot = dataRoot,
                                )
                            }
                        } else if (st.isGenerating) {
                            item(key = "loading-bubble") {
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (ended && !mergeOpen) {
            // 已结束：输入栏换成只读说明（楼层仍可翻看、图卡媒体预览照常）。
            Text(
                stringResource(R.string.wx_branch_ended_footer),
                fontSize = 13.sp,
                color = Wx.fg2,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Wx.bg1)
                    .padding(vertical = 12.dp),
            )
        } else if (!mergeOpen) {
            ChatInputBar(
                text = draftValue,
                onTextChange = { draftValue = it },
                isGenerating = st.isGenerating,
                attachments = emptyList(),
                bubbleAlpha = 0.9f,
                dataRoot = dataRoot,
                // 分支不支持聊天附件：加号菜单只留「媒体预览」（正文同款面板）。
                showImagePicker = false,
                onPickImage = {},
                onOpenMediaPreview = { showMediaPreview = true },
                onRemoveAttachment = {},
                onSend = {
                    val text = draftValue.text.trim()
                    if (text.isNotEmpty() && !st.isGenerating) {
                        controller.sendMessage(text)
                        draftValue = TextFieldValue()
                    }
                },
                onStop = { controller.stopGeneration() },
                onRegenerateLast = { showRegenerateConfirm = true },
            )
        }
    }

    if (showRegenerateConfirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showRegenerateConfirm = false },
            title = { Text(stringResource(R.string.chat_regen_last_title)) },
            text = { Text(stringResource(R.string.chat_regen_last_message)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    showRegenerateConfirm = false
                    controller.regenerateLatestReply()
                }) { Text(stringResource(R.string.chat_regenerate)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showRegenerateConfirm = false }) {
                    Text(stringResource(R.string.chat_cancel))
                }
            },
        )
    }
    if (endConfirm) {
        WxDialog(
            onDismiss = { endConfirm = false },
            title = stringResource(R.string.wx_branch_end_title),
            text = stringResource(R.string.wx_branch_end_message, meta?.protagonistName.orEmpty()),
            confirmText = stringResource(R.string.wx_branch_end_confirm),
            onConfirm = {
                endConfirm = false
                controller.endBranch()
            },
            dismissText = stringResource(R.string.wx_cancel),
            onDismissConfirm = { endConfirm = false },
        )
    }
    if (undoConfirm) {
        WxDialog(
            onDismiss = { undoConfirm = false },
            title = stringResource(R.string.wx_branch_undo_title),
            text = stringResource(R.string.wx_branch_undo_confirm),
            confirmText = stringResource(R.string.wx_branch_undo),
            onConfirm = {
                undoConfirm = false
                controller.undoLatestMerge()
            },
            destructive = true,
            dismissText = stringResource(R.string.wx_cancel),
            onDismissConfirm = { undoConfirm = false },
        )
    }
    if (showMediaPreview) {
        MediaPreviewScreen(
            model = mediaPreviewModel,
            tab = mediaPreviewTab,
            onTabChange = { mediaPreviewTab = it },
            pendingOnly = mediaPreviewPendingOnly,
            onPendingOnlyChange = { mediaPreviewPendingOnly = it },
            dataRoot = dataRoot,
            videoDefaultSound = mediaVideoDefaultSound,
            regeneratingIds = mediaRegeneratingIds,
            floorRegenBusy = floorRegenBusy,
            snackbarHostState = mediaPreviewSnackbar,
            onRetryPending = { item ->
                val accepted = controller.retryMediaPending(messages, st.isGenerating, item)
                if (!accepted) {
                    scope.launch {
                        mediaPreviewSnackbar.showSnackbar(ctx.getString(R.string.mediagen_retry_streaming))
                    }
                }
            },
            onRegenerateFloor = { floor ->
                controller.regenerateMediaFloor(floor.index, floor.messageId)
            },
            onCopyFloor = { floor ->
                controller.mediaFloorTagsText(st.session ?: return@MediaPreviewScreen, floor.messageId) { text ->
                    scope.launch {
                        if (text.isBlank()) {
                            mediaPreviewSnackbar.showSnackbar(ctx.getString(R.string.mediagen_floor_copy_empty))
                        } else {
                            clipboardManager.setText(AnnotatedString(text))
                            mediaPreviewSnackbar.showSnackbar(ctx.getString(R.string.mediagen_copied_floor))
                        }
                    }
                }
            },
            onClose = { showMediaPreview = false },
            sessionId = st.branchId,
            sessionMedia = mediaRecords.filter { it.sessionId == st.branchId },
        )
    }
}