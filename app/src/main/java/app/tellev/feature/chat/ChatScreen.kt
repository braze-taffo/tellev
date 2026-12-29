package app.tellev.feature.chat

import app.tellev.core.plugin.builtin.LibraryChoices
import app.tellev.feature.plugins.visibleTo
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import app.tellev.core.model.ChatSessionSummary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material.icons.filled.Menu
import app.tellev.ui.dsh.DshDrawer
import app.tellev.ui.theme.InterfaceStyle
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight.Companion.Bold
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.tellev.LocalTellevGraph
import androidx.compose.ui.text.input.TextFieldValue
import app.tellev.feature.plugins.rememberPluginSlots
import app.tellev.feature.plugins.Chips
import app.tellev.feature.plugins.Menu
import app.tellev.feature.plugins.Background
import app.tellev.core.plugin.PluginPlatformConstants.Slots
import app.tellev.R
import app.tellev.ui.CharacterAvatar
import app.tellev.core.extension.webViewRuntime
import app.tellev.core.model.Attachment
import app.tellev.core.memory.MemoryMode
import app.tellev.core.quickreply.QuickReplyConfig
import app.tellev.core.quickreply.QuickReplyInsert
import app.tellev.core.quickreply.QuickReplyNode
import app.tellev.core.plugin.builtin.QuickReplyPluginClient
import app.tellev.core.storage.GeneratedImage
import coil.compose.AsyncImage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    bottomBarReserve: Dp = 0.dp,
    bubbleAlpha: Float = 0.6f,
    chatFontSizeSp: Int = 16,
    modifier: Modifier = Modifier,
    interfaceStyle: InterfaceStyle = InterfaceStyle.Classic,
    immersive: Boolean = false,
    onBarsVisibleChange: (Boolean) -> Unit = {},
    onPickerLayout: () -> Unit = {},
    onOpenCharacters: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenPlugins: () -> Unit = {},
    onOpenProviderSettings: () -> Unit = {},
    /**
     * 外部预填正文输入框的通道（微信偶遇 / 「去现场」生成开场后跳回正文）：流里有值就
     * 写进输入框并消费掉。默认 null = 没有外部来源。
     */
    pendingInput: MutableStateFlow<String?>? = null,
) {
    val savedState by viewModel.uiState.collectAsState()
    val previews by viewModel.enginePreviews.collectAsState()
    val preview = savedState.currentSession?.id?.let(previews::get)
        ?.takeIf { !savedState.isGenerating && it.generation == savedState.runtimeGeneration }
    val state = if (preview == null) savedState else savedState.copy(
        isGenerating = true, streamingText = preview.text, streamingReasoning = preview.reasoning,
    )
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.error) {
        val error = state.error
        if (error != null) {
            snackbarHostState.showSnackbar(error)
            viewModel.clearError()
        }
    }

    // 重新生成的成败走 Snackbar：成功「已重新生成」，失败报原因（旧图保留在卡片上）。
    val ctx = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    LaunchedEffect(Unit) {
        viewModel.mediaRegenEvents.collect { event ->
            snackbarHostState.showSnackbar(
                if (event.success) ctx.getString(R.string.mediagen_regen_done)
                else ctx.getString(R.string.mediagen_regen_failed, event.errorMessage ?: "")
            )
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        modifier = modifier,
    ) { padding ->
        if (state.selectedCharacter == null) {
            app.tellev.feature.plugins.EmbeddedModule(
                app.tellev.core.plugin.PluginPlatformConstants.Services.CHAT_PICKER_UI, "chat/picker", onOpenPlugins,
            ) { picker ->
                // 选角网格的列数/排序/置顶是全局快捷偏好（长按底栏「聊天」弹层里改），
                // 从依赖图镜像流读取，改动即时生效。
                val graph = LocalTellevGraph.current
                val pickerColumns by graph.chatPickerColumnsFlow.collectAsState()
                val pickerSort by graph.chatPickerSortFlow.collectAsState()
                val pickerPinned by graph.chatPickerPinnedFlow.collectAsState()
                val updatePicker = app.tellev.feature.settings.rememberPickerUpdate(picker)
                CharacterPickerScreen(
                    actor = picker,
                    onLayout = onPickerLayout,
                    onOpenCharacters = onOpenCharacters,
                    characters = state.characters,
                    avatarFiles = state.characterAvatarFiles,
                    isLoading = state.isLoading,
                    onCharacterSelected = { viewModel.selectCharacter(it) },
                    columns = pickerColumns,
                    sort = pickerSort,
                    pinnedIds = pickerPinned,
                    onTogglePinned = { id ->
                        updatePicker("toggle", kotlinx.serialization.json.JsonPrimitive(id))
                    },
                    modifier = Modifier.padding(padding),
                )
            }
        } else {
            ChatContentScreen(
                state = state,
                viewModel = viewModel,
                bottomBarReserve = bottomBarReserve,
                bubbleAlpha = bubbleAlpha,
                chatFontSizeSp = chatFontSizeSp,
                useDsh = interfaceStyle == InterfaceStyle.Dsh,
                immersive = immersive,
                onBarsVisibleChange = onBarsVisibleChange,
                onOpenSettings = onOpenSettings,
                onOpenPlugins = onOpenPlugins,
                onOpenProviderSettings = onOpenProviderSettings,
                pageSnackbarHostState = snackbarHostState,
                pendingInput = pendingInput,
                modifier = Modifier.padding(padding),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatContentScreen(
    state: ChatUiState,
    viewModel: ChatViewModel,
    bottomBarReserve: Dp,
    bubbleAlpha: Float,
    chatFontSizeSp: Int,
    useDsh: Boolean,
    immersive: Boolean,
    onBarsVisibleChange: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlugins: () -> Unit,
    onOpenProviderSettings: () -> Unit,
    /** Page-level snackbar (the outer Scaffold's host); the preview dialog covers it. */
    pageSnackbarHostState: SnackbarHostState,
    /** 外部预填正文输入框的通道（微信偶遇 / 去现场；null = 没有外部来源）。 */
    pendingInput: MutableStateFlow<String?>? = null,
    modifier: Modifier = Modifier,
) {
    val mediaRecords by viewModel.mediaRecords.collectAsState()
    val streamingMediaRecords by viewModel.streamingMediaRecords.collectAsState()
    val mediaTagRegexes by viewModel.mediaTagRegexes.collectAsState()
    val mediaVideoDefaultSound by viewModel.mediaVideoDefaultSound.collectAsState()
    val mediaDeclareTagNames by viewModel.mediaDeclareTagNames.collectAsState()
    val mediaRegeneratingIds by viewModel.mediaRegeneratingIds.collectAsState()
    val floorRegenBusy by viewModel.mediaFloorRegenBusy.collectAsState()
    val ctx = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val globalVariables = viewModel.messageGlobalVariables()
    val renderMacroContext = remember(state.currentSession, state.selectedCharacter, state.selectedPersona,
        state.selectedPreset, state.providerConfig, globalVariables, state.globalRegexScripts) { viewModel.messageMacroContext(state) }
    val regexDepths = remember(state.messages) { visibleRegexDepths(state.messages) }
    val runtimeToken = viewModel.currentRuntimeToken(state.currentSession?.id)
    LaunchedEffect(state.currentSession?.id) { viewModel.refreshMemory() }
    // 微信剧情分支状态（2026-12-27）：未合并分支的常驻横幅 + 聊天清单弹层。
    // 分支创建/生成落盘/合并/删除都会推进 graph.wechatBranchRevision → 重读清单。
    val wechatBranches by viewModel.wechatBranches.collectAsState()
    val wechatBranchRevision by LocalTellevGraph.current.wechatBranchRevision.collectAsState()
    LaunchedEffect(state.currentSession?.id, wechatBranchRevision) {
        viewModel.refreshWechatBranches()
    }
    val listState = key(state.currentSession?.id) {
        // Start at the current end; do not compose old HTML cards at the top only
        // to destroy them immediately when the initial follow effect runs.
        rememberLazyListState(initialFirstVisibleItemIndex = state.messages.lastIndex.coerceAtLeast(0))
    }
    val flingBehavior = ScrollableDefaults.flingBehavior()
    var followLatest by remember(state.currentSession?.id) { mutableStateOf(true) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val pendingEngineSessions by viewModel.pendingEngineSessions.collectAsState()
    val awaitingEngine = state.currentSession?.id?.let { it in pendingEngineSessions } == true
    var draftValue by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    // 外部预填（微信偶遇 / 去现场的开场）：覆盖草稿一次，用完即清（可再改再发）。
    LaunchedEffect(pendingInput) {
        pendingInput?.collect { pending ->
            if (pending != null) {
                draftValue = pending.asChatDraft()
                pendingInput.value = null
            }
        }
    }
    var showSessionPanel by rememberSaveable { mutableStateOf(false) }
    var showBranchStatus by remember { mutableStateOf(false) }
    var sessionsPendingDelete by remember { mutableStateOf<List<ChatSessionSummary>>(emptyList()) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showMemoryDialog by remember(state.currentSession?.id) { mutableStateOf(false) }
    var showCharacterInterface by remember(state.currentSession?.id) { mutableStateOf(false) }
    LaunchedEffect(state.characterUiExtensionId) {
        if (state.characterUiExtensionId == null) showCharacterInterface = false
    }
    var editingMessageIndex by remember { mutableStateOf<Int?>(null) }
    var editTextField by remember { mutableStateOf("") }
    var pendingAttachments by rememberSaveable(stateSaver = ChatAttachmentStateSaver) { mutableStateOf(listOf<Attachment>()) }
    var showMediaPreview by remember(state.currentSession?.id) { mutableStateOf(false) }
    var mediaPreviewTab by remember(state.currentSession?.id) { mutableStateOf(0) }
    // 全屏媒体预览的状态在重开之间保持（过滤态）；模型由数据变化触发后台重建。
    var mediaPreviewPendingOnly by remember { mutableStateOf(false) }
    var mediaPreviewModel by remember { mutableStateOf<MediaPreviewModel?>(null) }
    val mediaPreviewSnackbar = remember { SnackbarHostState() }
    LaunchedEffect(
        showMediaPreview,
        state.messages,
        state.isGenerating,
        mediaRecords,
        streamingMediaRecords,
        mediaTagRegexes,
        mediaDeclareTagNames,
    ) {
        if (!showMediaPreview) return@LaunchedEffect
        kotlinx.coroutines.delay(150) // collapse rapid stream-tick rebuilds
        viewModel.buildMediaPreview(state.messages, state.isGenerating) { mediaPreviewModel = it }
    }
    // 整层重生成的汇总提示：预览开着走预览内的 Snackbar（对话框盖住了页面），关着走页面。
    LaunchedEffect(showMediaPreview) {
        viewModel.mediaFloorRegenEvents.collect { event ->
            val text = if (event.fail == 0) {
                ctx.getString(R.string.mediagen_floor_regen_done, event.floorIndex, event.ok)
            } else {
                ctx.getString(R.string.mediagen_floor_regen_partial, event.floorIndex, event.ok, event.fail)
            }
            (if (showMediaPreview) mediaPreviewSnackbar else pageSnackbarHostState).showSnackbar(text)
        }
    }
    var showQuickReplyMenu by remember { mutableStateOf(false) }
    var quickReplyMenuFolder by remember { mutableStateOf<QuickReplyNode?>(null) }
    var showQuickReplyEdit by remember { mutableStateOf(false) }
    var quickReplyPromptNode by remember { mutableStateOf<QuickReplyNode?>(null) }
    // 长按发送键：先确认再重新生成最近一次回复。
    var showRegenerateConfirm by remember(state.currentSession?.id, state.messages.lastOrNull()?.id) {
        mutableStateOf(false)
    }
    var showImageDialog by remember { mutableStateOf(false) }
    var showImageGallery by remember(state.currentSession?.id) { mutableStateOf(false) }
    // 画廊删空后必须复位标志：否则下次生成新图时对话框会凭空自动弹出。
    LaunchedEffect(state.generatedImages.isEmpty()) {
        if (state.generatedImages.isEmpty()) showImageGallery = false
    }
    var showImageDiagnostic by remember { mutableStateOf(false) }
    LaunchedEffect(state.imageGenDiagnostic) {
        if (state.imageGenDiagnostic != null) showImageDiagnostic = true
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    LaunchedEffect(useDsh) { if (!useDsh) drawerState.close() }
    // Registered below the page handler so Back closes the drawer first.
    BackHandler(enabled = useDsh && drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }
    fun closeDrawerThen(action: () -> Unit) {
        scope.launch { drawerState.close(); action() }
    }
    var nativeTouch by remember(state.currentSession?.id) { mutableStateOf(false) }
    var listTouch by remember(state.currentSession?.id) { mutableStateOf(false) }
    val busy = rememberUpdatedState(nativeTouch || listTouch || listState.isScrollInProgress)
    val sizes = remember(state.currentSession?.id) { ChatPanelSizes { busy.value } }
    val messagePositions = rememberUpdatedState(remember(state.messages) {
        state.messages.mapIndexed { index, message -> message.id to index }.toMap()
    })
    val scrollDeltas = remember(state.currentSession?.id) { ChatScrollDeltas() }
    val dragSignals = remember(state.currentSession?.id) { Channel<Unit>(Channel.CONFLATED) }
    var flingJob by remember(state.currentSession?.id) { mutableStateOf<Job?>(null) }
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
                    // Request the same keyed anchor for the next measure, without an animation.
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
    val onHtmlScrollStart: () -> Unit = {
        nativeTouch = true
        followLatest = false
        flingJob?.cancel()
        scope.launch { listState.stopScroll(MutatePriority.UserInput) }
    }
    val onHtmlScrollEnd: () -> Unit = { nativeTouch = false }
    val onHtmlBoundaryFling: (Float) -> Unit = { velocity ->
        flingJob?.cancel()
        flingJob = scope.launch {
            val remaining = scrollDeltas.drain()
            if (remaining != 0f) listState.scrollBy(remaining)
            listState.scroll(MutatePriority.UserInput) {
                with(flingBehavior) { performFling(velocity) }
            }
        }
    }
    val graph = LocalTellevGraph.current
    val slots = rememberPluginSlots(state.currentSession?.id, state.selectedCharacter?.id) { text ->
        if (viewModel.uiState.value.currentSession?.id == state.currentSession?.id) {
            draftValue = draftValue.insertPluginText(text)
        }
    }
    val pluginDisplay = rememberChatPluginDisplay(graph.pluginHub, state.currentSession?.id)
    // st-data 根：用于把消息里的图片附件相对路径解析成本地文件。
    val dataRoot = graph.dataStore.layout.root.toFile()

    // 快捷回复完全经由 PluginHub（quickreply.list / save / execute）获取与执行，不再绕过中枢直接读写 QuickReplyStore。
    val pluginServices by graph.pluginHub.servicesSnapshot.collectAsState()
    val pluginProfileState by graph.pluginHub.profileStore.state.collectAsState()
    val pluginPermissions by graph.pluginHub.permissionStore.state.collectAsState()
    val messageCompat = remember(pluginServices, pluginProfileState, pluginPermissions) {
        MessageCompatPolicy(
            st = app.tellev.core.plugin.builtin.StCompatPlugins.shouldUseNativeSt(graph.pluginHub),
            helper = app.tellev.core.plugin.builtin.StCompatPlugins.shouldUseNativeHelper(graph.pluginHub),
            nativeMvu = app.tellev.core.plugin.builtin.TemplateCompatPlugins.shouldUseNativeMvu(graph.pluginHub),
            mvuEnabled = app.tellev.core.plugin.builtin.TemplateCompatPlugins.mvuEnabled(graph.pluginHub),
        )
    }
    var quickReplyRefreshTick by remember { mutableIntStateOf(0) }
    var quickReplyAvailable by remember { mutableStateOf(false) }
    var quickReplyEditable by remember { mutableStateOf(false) }
    var quickReplyConfig by remember { mutableStateOf(QuickReplyConfig(enabled = false)) }

    LaunchedEffect(Unit) {
        graph.pluginHub.events.collect { ev ->
            if (ev.name == app.tellev.core.plugin.PluginPlatformConstants.Events.CONFIG_CHANGED) {
                val domain = ev.payload["domain"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                if (domain == null || domain == "quickreply") {
                    quickReplyRefreshTick += 1
                }
            }
        }
    }

    LaunchedEffect(pluginServices, pluginProfileState, state.currentSession?.id, quickReplyRefreshTick) {
        val loaded = QuickReplyPluginClient.load(graph.pluginHub, state.currentSession?.id)
        quickReplyAvailable = loaded.available
        quickReplyEditable = loaded.editable
        quickReplyConfig = loaded.config
    }

    DisposableEffect(Unit) {
        graph.liveChatState.update { prev ->
            prev.copy(
                openQuickReplyHandler = {
                    if (quickReplyAvailable) showQuickReplyMenu = true
                },
                insertDraftHandler = { text -> draftValue = QuickReplyInsert.insertToInput(draftValue.text, text).asChatDraft() },
            )
        }
        onDispose {
            graph.liveChatState.update { prev ->
                prev.copy(
                    openQuickReplyHandler = null,
                    insertDraftHandler = null,
                )
            }
        }
    }

    val pickImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val attachment = withContext(Dispatchers.IO) {
                        buildAttachmentFromUri(context, uri, dataRoot)
                    }
                    if (attachment != null) {
                        pendingAttachments = pendingAttachments + attachment
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 磁盘满/写入失败不再让异常逃逸到协程作用域导致崩溃。
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.chat_error_save_image, e.message),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    val backgroundPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        uri?.let {
            scope.launch {
                try {
                    val bytes = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(it)?.readBytes()
                    }
                    if (bytes != null) {
                        viewModel.setChatBackground(bytes)
                    }
                } catch (e: Exception) {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.chat_error_read_image, e.message),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { !busy.value && !listState.canScrollForward }
            .collect { atEnd -> if (atEnd) followLatest = true }
    }
    // A visible last item can still be many screens tall. Scroll to its bottom,
    // not its top, and never restart a token-level animation over a user's drag.
    LaunchedEffect(state.currentSession?.id, state.messages.size, state.streamingText, state.streamingReasoning) {
        if (followLatest && !busy.value) {
            val streaming = state.isGenerating && (state.streamingText.isNotEmpty() || state.streamingReasoning.isNotEmpty())
            val target = if (streaming) state.messages.size else state.messages.lastIndex
            if (target >= 0) listState.scrollToItem(target, Int.MAX_VALUE)
        }
    }

    // ime inset 是从窗口底部算起的，而根部 Scaffold 已经为底部导航栏预留了
    // bottomBarReserve；直接 imePadding 会把导航栏高度再垫一遍，输入栏与键盘
    // 之间出现一条导航栏高度的空白。这里只补超出导航栏的那部分。
    val density = LocalDensity.current
    val bottomBarReservePx = with(density) { bottomBarReserve.toPx() }
    val imeExtraPx = maxOf(WindowInsets.ime.getBottom(density) - bottomBarReservePx, 0f)
    val imeExtraPadding = with(density) { imeExtraPx.toDp() }

    // ── 沉浸模式：三栏（顶栏 / 底部导航栏 / 输入栏）显隐 ──
    // 状态机是唯一事实来源：顶部/输入栏直接读 barsVisible，底部导航栏由
    // onBarsVisibleChange 同步到 TellevRoot（转换发生在手势处理里，同步回调
    // 落在下一帧重组之前，三栏同帧联动，不会错帧）。
    // 双击退出的钉住态镜像在 app 级 chatBarsPinnedFlow：切页/退出会话再进时
    // 在新建的状态机上还原，否则一滚动就又被自动收起（等于悄悄回到沉浸模式）。
    val barsVisibility = remember(state.currentSession?.id) {
        ChatBarsVisibility().apply { if (graph.chatBarsPinnedFlow.value) restoreManualShow() }
    }
    var barsVisible by remember(state.currentSession?.id) { mutableStateOf(true) }
    val onBarsVisibleChangeState = rememberUpdatedState(onBarsVisibleChange)
    LaunchedEffect(barsVisibility) {
        barsVisibility.onTransition = { visible ->
            barsVisible = visible
            onBarsVisibleChangeState.value(visible)
        }
    }
    // 键盘弹出强制显示（关闭不改变状态）。
    val imeOpen = rememberUpdatedState(WindowInsets.ime.getBottom(density) > 0)
    LaunchedEffect(barsVisibility) {
        snapshotFlow { imeOpen.value }
            .collect { open -> barsVisibility.onImeChanged(open) }
    }
    // 脚本「选项」/ 快捷回复等把内容写进输入框时，三栏若收起则恢复显示——
    // 写入要让用户看得见、可编辑；键盘弹出的强制显示覆盖不到这条路径。
    LaunchedEffect(barsVisibility) {
        snapshotFlow { draftValue.text }
            .drop(1)
            .collect { text ->
                if (text.isNotEmpty() && !barsVisibility.visible) barsVisibility.reset(true)
            }
    }
    // 沉浸模式下的手势监听只对「非键盘弹出」时的用户拖动/点击生效。
    val barsGestureEnabled = rememberUpdatedState(immersive && !imeOpen.value)
    // 双击切换三栏 = 沉浸模式开关本身：切换后把结果写穿到外观设置（落盘 + app 级流），
    // 设置页开关与下次启动的初始布局都跟着这次双击走。滚到底部 / 键盘 / 输入框写入
    // 引发的「临时恢复显示」不走这里，不落盘。
    val toggleChatBars = {
        barsVisibility.onTap()
        graph.chatBarsPinnedFlow.value = barsVisibility.isManualShow
        graph.setChatImmersive(!barsVisibility.visible)
    }

    // 三栏显隐的滚动补偿：顶栏收起/展开会让列表顶边移动 56dp，内容在屏幕上跟着
    // 跳，用等量反向滚动把内容钉回原位。停在最底部时的显隐由 scrollToItem 钉底
    // 处理：显示时在三栏动画期间逐帧把最底部钉在视口底（否则最后一条消息会被
    // 滑入的输入栏盖住），隐藏时接受底部让出的空白。
    var lastBarsVisible by remember(state.currentSession?.id) { mutableStateOf(true) }
    LaunchedEffect(barsVisible) {
        if (barsVisible == lastBarsVisible) return@LaunchedEffect
        val showing = barsVisible
        lastBarsVisible = barsVisible
        val topBarPx = with(density) { 56.dp.toPx() }
        val lastIndex = state.messages.lastIndex.coerceAtLeast(0)
        if (showing && barsVisibility.settledAtBottom) {
            repeat(14) {
                if (listTouch) return@LaunchedEffect
                runCatching { listState.scrollToItem(lastIndex, Int.MAX_VALUE) }
                withFrameNanos { }
            }
        } else if (!listState.isScrollInProgress) {
            // 用户正在拖动/惯性中时不抢滚动权，让手势自己决定位置。
            listState.scrollBy(if (showing) topBarPx else -topBarPx)
        }
    }

    DshDrawer(
        enabled = useDsh,
        sessions = state.sessions,
        currentSessionId = state.currentSession?.id,
        onNewSession = { closeDrawerThen { viewModel.createNewSession() } },
        onOpenSession = { id ->
            closeDrawerThen {
                if (id != state.currentSession?.id) viewModel.switchSession(id)
            }
        },
        onDeleteSession = { session -> closeDrawerThen { sessionsPendingDelete = listOf(session) } },
        onManageSessions = { closeDrawerThen { showSessionPanel = true } },
        onOpenPlugins = { closeDrawerThen(onOpenPlugins) },
        onOpenSettings = { closeDrawerThen(onOpenSettings) },
        drawerState = drawerState,
        chatState = state,
    ) { state ->
    Column(modifier = modifier.fillMaxSize().padding(bottom = imeExtraPadding)) {
        AnimatedVisibility(
            visible = barsVisible,
            enter = expandVertically(expandFrom = Alignment.Top, animationSpec = tween(200)) + fadeIn(tween(200)),
            exit = shrinkVertically(shrinkTowards = Alignment.Top, animationSpec = tween(200)) + fadeOut(tween(200)),
        ) {
        Column {
        // 紧凑顶栏不能直接 Modifier.height(56)：TopAppBar 内部按「状态栏 inset +
        // 64dp」自排，外部压缩会把内容裁没。改为清零自身 inset，状态栏区域用
        // 同色条垫出，顶栏本体拿干净的高度。
        if (immersive) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .height(with(density) { WindowInsets.statusBars.getTop(density).toDp() }),
            )
        }
        val compactHeader = LocalConfiguration.current.screenWidthDp < 360 || density.fontScale > 1.2f
        val collapseNewSession = compactHeader || state.characterUiExtensionId != null
        TopAppBar(
            modifier = if (immersive) Modifier.height(56.dp) else Modifier,
            windowInsets = if (immersive) WindowInsets(0, 0, 0, 0) else TopAppBarDefaults.windowInsets,
            title = {
                val characterName = state.selectedCharacter?.name.orEmpty()
                val sessionName = state.currentSession?.title.orEmpty().trim()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!compactHeader) {
                        CharacterAvatar(file = state.characterAvatarFile, fallbackText = characterName,
                            modifier = Modifier.size(38.dp))
                    }
                    Column {
                        Text(
                            text = characterName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (sessionName.isNotBlank() && sessionName != characterName.trim() && density.fontScale <= 1.2f) {
                            Text(
                                text = sessionName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            },
            navigationIcon = {
                IconButton(onClick = { viewModel.deselectCharacter() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.chat_back))
                }
            },
            actions = {
                if (useDsh) {
                    IconButton(onClick = { scope.launch { drawerState.open() } }) {
                        Icon(Icons.Default.Menu, contentDescription = stringResource(R.string.chat_sessions))
                    }
                }
                if (state.characterUiExtensionId != null && !compactHeader) {
                    TextButton(onClick = { showCharacterInterface = true }) {
                        Text(stringResource(R.string.chat_card_interface))
                    }
                }
                if (!useDsh) {
                    IconButton(onClick = { showSessionPanel = true }) {
                        Icon(Icons.Outlined.Forum, contentDescription = stringResource(R.string.chat_sessions))
                    }
                }
                if (!collapseNewSession) {
                    IconButton(onClick = { viewModel.createNewSession() }) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.chat_new_session))
                    }
                }

                Box {
                    IconButton(onClick = { showMoreMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.chat_more_options))
                    }
                    DropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false },
                    ) {
                        if (collapseNewSession) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_new_session)) },
                                onClick = { showMoreMenu = false; viewModel.createNewSession() },
                            )
                        }
                        if (compactHeader && state.characterUiExtensionId != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_card_interface)) },
                                onClick = { showCharacterInterface = true; showMoreMenu = false },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_long_term_memory)) },
                            onClick = { viewModel.refreshMemory(); showMemoryDialog = true; showMoreMenu = false },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_chat_background)) },
                            onClick = {
                                backgroundPickerLauncher.launch("image/*")
                                showMoreMenu = false
                            },
                        )
                        slots.Menu(Slots.CHAT_BACKGROUND) { showMoreMenu = false }
                        if (state.chatBackgroundFile != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_clear_background)) },
                                onClick = {
                                    viewModel.clearChatBackground()
                                    showMoreMenu = false
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.qr_manage)) },
                            onClick = {
                                showQuickReplyEdit = true
                                showMoreMenu = false
                            },
                        )
                        val choices = LibraryChoices.presets.visibleTo("tellev.chat-ui", state.presets)
                        if (choices.isNotEmpty()) {
                            choices.forEach { preset ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = preset.name,
                                            fontWeight = if (preset.id == state.selectedPreset?.id) Bold else null,
                                        )
                                    },
                                    onClick = {
                                        viewModel.selectPreset(preset.id)
                                        showMoreMenu = false
                                    },
                                )
                            }
                        }
                        if (state.personas.isNotEmpty()) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(R.string.chat_switch_persona),
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                },
                                onClick = {},
                                enabled = false,
                            )
                            state.personas.forEach { persona ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = persona.name,
                                            fontWeight = if (persona.id == state.selectedPersona?.id) Bold else null,
                                        )
                                    },
                                    onClick = {
                                        viewModel.selectPersona(persona.id)
                                        showMoreMenu = false
                                    },
                                )
                            }
                        }
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                navigationIconContentColor = MaterialTheme.colorScheme.primary,
                actionIconContentColor = MaterialTheme.colorScheme.primary,
            ),
        )

        slots.Chips(Slots.CHAT_HEADER)

        // A failure can be much taller than the fixed toolbar title area.
        // Keep its summary in a separate row; the manager displays the full diagnostic.
        MemoryMode.of(state.currentSession)?.let { mode ->
            val status = if (state.memoryPluginEnabled) state.memoryStatus else stringResource(R.string.chat_memory_paused)
            Text(
                text = stringResource(R.string.chat_memory_label, memoryModeLabel(mode)) +
                    (status?.lineSequence()?.firstOrNull()?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clickable {
                    viewModel.refreshMemory()
                    showMemoryDialog = true
                }.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        }
        }

        // 顶栏收起后正文仍不进入状态栏区域：垫一条与顶栏同色的状态栏条，
        // 避免时间/电量图标压在消息文字上，也避免顶部出现色差。
        if (!barsVisible) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .height(with(density) { WindowInsets.statusBars.getTop(density).toDp() }),
            )
        }

        // 剧情分支常驻横幅（2026-12-27）：未合并分支存在时挂在状态栏下方。点条 / 「查看」
        // 打开分支状态弹窗；末尾 × 只关这条横幅（记住关闭，落进该分支元数据，微信窗口同源；
        // 新建的分支是新记录照常挂出）。分支清单（⋯ 菜单 / 弹窗）不受关闭影响。
        val unmergedBranches = wechatBranches.filter { it.unmerged && !it.ended && !it.bannerDismissed }
        if (unmergedBranches.isNotEmpty()) {
            val branchNames = unmergedBranches.joinToString("、") { it.name }
            val tellevGraph = LocalTellevGraph.current
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.tertiaryContainer)
                    .clickable { showBranchStatus = true }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.wx_branch_banner_msg, branchNames),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.wx_branch_banner_view),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(start = 8.dp),
                )
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.wx_cancel),
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier
                        .padding(start = 10.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            unmergedBranches.forEach { branch ->
                                viewModel.dismissBranchBanner(branch.branchId)
                            }
                            tellevGraph.wechatBranchRevision.value += 1
                        },
                )
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            // 键盘弹出会压小列表可视高度；加回被压掉的部分得到与键盘收起时
            // 一致的上限（用 px 相加，键盘动画期间逐帧严格相等），打字时
            // WebView 面板（含卡片插图）才不会等比跳缩重排。
            val panelViewportHeight = with(density) {
                (constraints.maxHeight + imeExtraPx).toDp()
            }
            // 沉浸模式三栏全收起时视口就是整个屏幕，卡片面板不再扣掉工具栏高度，
            // 竖图能接近整屏显示。
            val htmlPanelMaxHeight =
                when {
                    immersive && !barsVisible -> panelViewportHeight
                    panelViewportHeight > 112.dp -> panelViewportHeight - 112.dp
                    else -> panelViewportHeight
                }

            // Per-session background: full-bleed image with a surface-tinted
            // scrim so bubbles of both roles keep readable contrast.
            state.chatBackgroundFile?.let { file ->
                AsyncImage(
                    model = file,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f)),
                )
            }

            slots.Background()

            // 沉浸模式「到底」判定阈值：惯性减速常停在真正的底端之前几十像素，
            // 严格判底会漏触发；停点距底端该距离内即视为到达底部。
            val nearEndPx = with(density) { 48.dp.toPx() }

            // 逐帧采样滑回收起：列表滑离底部阈值后固定 300ms 且仍在阈值外，
            // 即收起三栏——不等惯性停稳（WebView 卡片接管触摸后经 View 层嵌套
            // 滚动驱动列表时，DragInteraction 不会发出、isScrollInProgress 被它
            // 握到惯性结束，停点判定要陪等整个惯性段）。0.3s 内滑回底部则不收。
            // 双击手动唤出的三栏只听双击；键盘弹出时不抢；流式跟随钉在底部不会触发。
            LaunchedEffect(barsVisibility) {
                var awaySince = Long.MAX_VALUE
                while (true) {
                    val frame = withFrameNanos { it }
                    val away = barsGestureEnabled.value && barsVisibility.visible &&
                        !barsVisibility.isManualShow && !listState.settledNearEnd(nearEndPx)
                    if (away) {
                        if (awaySince == Long.MAX_VALUE) awaySince = frame
                        if (frame - awaySince >= 300_000_000L) barsVisibility.onUserScrolledAway()
                    } else {
                        awaySince = Long.MAX_VALUE
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(state.currentSession?.id) {
                        // 双击切换三栏显隐：间隔超过系统双击窗口的单击不算数。
                        var lastTapAt = 0L
                        // 上一手势遗留的停点判定协程：钉底补偿的逐帧滚动会让它在
                        // 新手势中途醒来抢跑判定（消耗掉 dragging，真正停点反被丢），
                        // 新手势开始拖动时必须取消它。
                        var settleJob: kotlinx.coroutines.Job? = null
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            followLatest = false
                            listTouch = true
                            var dragged = false
                            var travelled = 0f
                            val slop = viewConfiguration.touchSlop
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    // 拖动（含长卡片内被 WebView 接管的触摸）→ 通知状态机；
                                    // 程序化滚动（流式跟随）不会进入这里。位移按手势累计，
                                    // 慢速拖动（单帧位移小于 slop）也能被识别。累计本身不限
                                    // 沉浸开关：非沉浸也要区分「真拖动」和「双击」，否则
                                    // 快速滚两下会被误判成双击、意外开启沉浸模式。
                                    event.changes.forEach { travelled += it.positionChange().getDistance() }
                                    if (!dragged && travelled > slop) {
                                        dragged = true
                                        settleJob?.cancel()
                                        settleJob = null
                                        if (barsGestureEnabled.value) barsVisibility.onDragStart(!listState.canScrollForward)
                                    }
                                    if (dragged && barsGestureEnabled.value) barsVisibility.onDragMove(!listState.canScrollForward)
                                } while (event.changes.any { it.pressed })
                                if (!dragged) {
                                    // 双击不要求已在沉浸模式：沉浸开关关闭时，双击就是把它
                                    // 打开的入口（写穿到设置）。键盘弹出时不抢。
                                    if (!imeOpen.value) {
                                        // 读取收尾事件在 Final pass 的消费情况：图片、按钮
                                        // 等子节点吃掉的点击不触发沉浸切换。
                                        val upEvent = awaitPointerEvent(PointerEventPass.Final)
                                        if (!upEvent.changes.any { it.isConsumed }) {
                                            val now = SystemClock.uptimeMillis()
                                            if (now - lastTapAt <= viewConfiguration.doubleTapTimeoutMillis) {
                                                lastTapAt = 0L
                                                toggleChatBars()
                                            } else {
                                                lastTapAt = now
                                            }
                                        }
                                    }
                                } else if (barsGestureEnabled.value) {
                                    // 等惯性滚动结束再判定停点是否在最底部。
                                    // awaitEachGesture 是受限挂起作用域，等待要放到
                                    // 子协程里做。
                                    settleJob = scope.launch {
                                        // 松手时「拖动」先结束、惯性下一拍才起跑，中间有一拍
                                        // 是停止状态：那一拍不算停点，隔一帧确认仍是停止
                                        // 才判定，否则惯性已经起跑就继续等它结束。
                                        do {
                                            snapshotFlow { listState.isScrollInProgress }.first { !it }
                                            withFrameNanos { }
                                        } while (listState.isScrollInProgress)
                                        // 停点判定放宽到距底端 nearEndPx 以内：惯性停在
                                        // 底端前几十像素也算「到底」，不再漏触发退出。
                                        barsVisibility.onDragSettled(listState.settledNearEnd(nearEndPx))
                                    }
                                }
                            } finally { listTouch = false }
                        }
                    }
                    .padding(horizontal = if (immersive) 2.dp else 12.dp),
                // 三栏收起时列表直抵屏幕下沿，末尾留白要含手势条高度，最后一条
                // 消息的操作按钮不被手势条压住；显示时保持现状。
                contentPadding = PaddingValues(
                    bottom = if (barsVisible) 16.dp else with(density) {
                        16.dp + WindowInsets.navigationBars.getBottom(density).toDp()
                    },
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(state.messages, key = { _, msg -> msg.id }) { index, message ->
                    if (editingMessageIndex == index) {
                        EditMessageCard(
                            initialText = editTextField,
                            onConfirm = { newText ->
                                viewModel.editMessage(index, newText)
                                editingMessageIndex = null
                            },
                            onCancel = { editingMessageIndex = null },
                        )
                    } else {
                        ChatBubble(
                            slots = slots,
                            pluginDisplay = pluginDisplay,
                            macroContext = renderMacroContext,
                            message = message,
                            mediaRecords = mediaRecords.filter { it.messageId == message.id },
                            onRegenerateMedia = { viewModel.regenerateMedia(it) },
                            mediaTagRegexes = mediaTagRegexes,
                            videoDefaultSound = mediaVideoDefaultSound,
                            declareTagNames = mediaDeclareTagNames,
                            regeneratingMediaIds = mediaRegeneratingIds,
                            character = state.selectedCharacter,
                            characterAvatar = state.characterAvatarFile,
                            dataRoot = dataRoot,
                            preset = state.selectedPreset,
                            userName = state.selectedPersona?.name ?: "User",
                            depth = regexDepths[index],
                            htmlPanelMaxHeight = htmlPanelMaxHeight,
                            bubbleAlpha = bubbleAlpha,
                            useDsh = useDsh,
                            chatFontSizeSp = chatFontSizeSp,
                            tavernRuntime = TavernMessageRuntime(
                                compat = messageCompat,
                                onScrollStart = onHtmlScrollStart,
                                onScrollEnd = onHtmlScrollEnd,
                                onBoundaryFling = onHtmlBoundaryFling,
                                token = runtimeToken,
                                messageIndex = index,
                                messageId = message.id,
                                sizes = sizes,
                                readVariables = { viewModel.tavernMessageScopedVariablesJson(runtimeToken, message.id, it) },
                                variablesJson = { viewModel.tavernMessageVariablesJson(runtimeToken) },
                                contextJson = { viewModel.tavernMessageContextJson(runtimeToken) },
                                contextFieldsJson = { viewModel.tavernMessageContextJson(runtimeToken, it) },
                                currentInput = { draftValue.text },
                                request = { operation, payload, callback ->
                                    viewModel.handleTavernMessageRequest(
                                        operation = operation,
                                        payloadJson = payload,
                                        onSetInput = { draftValue = it.asChatDraft() },
                                        callback = callback,
                                        token = runtimeToken,
                                    )
                                },
                                // Markdown 长文气泡整体是 WebView，宿主列表的双击判定
                                // 被它的触摸消费挡掉；文档侧转发的双击在这里并回状态机。
                                onDoubleTap = { if (!imeOpen.value) toggleChatBars() },
                            ),
                            onHtmlBoundaryDrag = onHtmlBoundaryDrag,
                            onSwipeLeft = { viewModel.swipeMessage(index, 1) },
                            onSwipeRight = { viewModel.swipeMessage(index, -1) },
                            canRegenerate = !state.isGenerating && !awaitingEngine && canRegenerateResponse(state.messages, index),
                            onRegenerate = { scope.launch(start = CoroutineStart.UNDISPATCHED) { viewModel.regenerateResponse(message.id) } },
                            onEdit = {
                                editingMessageIndex = index
                                editTextField = message.content
                            },
                            onDelete = { viewModel.deleteMessage(index) },
                        )
                    }
                }

                if (state.isGenerating && (state.streamingText.isNotEmpty() || state.streamingReasoning.isNotEmpty())) {
                    item(key = "streaming") {
                        StreamingBubble(
                            macroContext = renderMacroContext,
                            text = state.streamingText,
                            reasoning = state.streamingReasoning,
                            mediaRecords = streamingMediaRecords,
                            onRegenerateMedia = { viewModel.regenerateMedia(it) },
                            mediaTagRegexes = mediaTagRegexes,
                            videoDefaultSound = mediaVideoDefaultSound,
                            declareTagNames = mediaDeclareTagNames,
                            dataRoot = dataRoot,
                            characterName = state.selectedCharacter?.name ?: stringResource(R.string.chat_default_character_name),
                            character = state.selectedCharacter,
                            preset = state.selectedPreset,
                            bubbleAlpha = bubbleAlpha,
                            chatFontSizeSp = chatFontSizeSp,
                            userName = state.selectedPersona?.name ?: "User",
                            availableMaxHeight = htmlPanelMaxHeight,
                            tavernRuntime = TavernMessageRuntime(
                                compat = messageCompat,
                                allowContentUpdates = followLatest,
                                onScrollStart = onHtmlScrollStart,
                                onScrollEnd = onHtmlScrollEnd,
                                onBoundaryFling = onHtmlBoundaryFling,
                                token = runtimeToken,
                                messageIndex = state.messages.size,
                                messageId = "streaming",
                                sizes = sizes,
                                readVariables = { viewModel.tavernMessageScopedVariablesJson(runtimeToken, "streaming", it) },
                                variablesJson = { viewModel.tavernMessageVariablesJson(runtimeToken) },
                                contextJson = { viewModel.tavernMessageContextJson(runtimeToken) },
                                contextFieldsJson = { viewModel.tavernMessageContextJson(runtimeToken, it) },
                                currentInput = { draftValue.text },
                                request = { operation, payload, callback ->
                                    viewModel.handleTavernMessageRequest(operation, payload, { draftValue = it.asChatDraft() }, callback, runtimeToken)
                                },
                                onDoubleTap = { if (!imeOpen.value) toggleChatBars() },
                            ),
                            onHtmlBoundaryDrag = onHtmlBoundaryDrag,
                        )
                    }
                }

                if (state.isGenerating && state.streamingText.isEmpty() && state.streamingReasoning.isEmpty()) {
                    item(key = "loading") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        }
                    }
                }
            }
        }

        if (state.generatedImages.isNotEmpty() && barsVisible) {
            TextButton(onClick = { showImageGallery = true }) {
                Text(stringResource(R.string.chat_view_generated_images, state.generatedImages.size))
            }
        }
        if (showImageGallery && state.generatedImages.isNotEmpty()) {
            var imagePendingDelete by remember { mutableStateOf<GeneratedImage?>(null) }
            AlertDialog(
                onDismissRequest = { showImageGallery = false },
                title = { Text(stringResource(R.string.chat_generated_images_title)) },
                text = {
                    LazyColumn(modifier = Modifier.heightIn(max = 520.dp)) {
                        items(state.generatedImages.asReversed(), key = { it.id }) { image ->
                            Column {
                                image.attachments.forEach { attachment ->
                                    val file = dataRoot.resolve(attachment.relativePath)
                                    if (file.isFile) ChatBubbleImage(file)
                                }
                                var showPrompt by remember(image.id) { mutableStateOf(false) }
                                Row {
                                    TextButton(onClick = { showPrompt = !showPrompt }) {
                                        Text(if (showPrompt) stringResource(R.string.chat_hide_prompt) else stringResource(R.string.chat_view_image_prompt))
                                    }
                                    TextButton(onClick = { imagePendingDelete = image }) {
                                        Text(stringResource(R.string.chat_delete), color = MaterialTheme.colorScheme.error)
                                    }
                                }
                                if (showPrompt) SelectionContainer {
                                    Text(image.prompt, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showImageGallery = false }) { Text(stringResource(R.string.chat_close)) } },
            )
            imagePendingDelete?.let { image ->
                AlertDialog(
                    onDismissRequest = { imagePendingDelete = null },
                    title = { Text(stringResource(R.string.chat_delete_image_title)) },
                    text = { Text(stringResource(R.string.chat_delete_image_message)) },
                    confirmButton = {
                        TextButton(onClick = {
                            viewModel.deleteGeneratedImage(image.id)
                            imagePendingDelete = null
                        }) { Text(stringResource(R.string.chat_delete), color = MaterialTheme.colorScheme.error) }
                    },
                    dismissButton = {
                        TextButton(onClick = { imagePendingDelete = null }) { Text(stringResource(R.string.chat_cancel)) }
                    },
                )
            }
        }
        if (showBranchStatus) {
            // 剧情分支清单：各分支的主角名 + 合并状态（未合并分支的聊天暂不注入正文）。
            AlertDialog(
                onDismissRequest = { showBranchStatus = false },
                title = { Text(stringResource(R.string.wx_branch_banner_dialog_title)) },
                text = {
                    Column {
                        Text(
                            text = stringResource(R.string.wx_branch_banner_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        wechatBranches.forEach { branch ->
                            val statusText = when {
                                branch.ended -> stringResource(R.string.wx_branch_status_ended)
                                branch.unmergedFloors > 0 ->
                                    stringResource(R.string.wx_branch_banner_item_unmerged, branch.unmergedFloors)
                                branch.unmerged -> stringResource(R.string.wx_branch_banner_item_empty)
                                else -> stringResource(R.string.wx_branch_status_merged, branch.mergedUpToFloor + 1)
                            }
                            Text(
                                text = "${branch.name} · $statusText",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showBranchStatus = false }) {
                        Text(stringResource(R.string.chat_close))
                    }
                },
            )
        }
        if (showRegenerateConfirm) {
            AlertDialog(
                onDismissRequest = { showRegenerateConfirm = false },
                title = { Text(stringResource(R.string.chat_regen_last_title)) },
                text = { Text(stringResource(R.string.chat_regen_last_message)) },
                confirmButton = {
                    TextButton(onClick = {
                        showRegenerateConfirm = false
                        viewModel.regenerateLatestReply()
                    }) { Text(stringResource(R.string.chat_regenerate)) }
                },
                dismissButton = {
                    TextButton(onClick = { showRegenerateConfirm = false }) { Text(stringResource(R.string.chat_cancel)) }
                },
            )
        }
        if (sessionsPendingDelete.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { sessionsPendingDelete = emptyList() },
                title = { Text(stringResource(R.string.chat_delete_session)) },
                text = {
                    if (sessionsPendingDelete.size == 1) {
                        Text(stringResource(R.string.chat_delete_session_message, sessionsPendingDelete.first().title))
                    } else {
                        Text(stringResource(R.string.chat_delete_sessions_message, sessionsPendingDelete.size))
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        viewModel.deleteSessions(sessionsPendingDelete.map { it.id })
                        sessionsPendingDelete = emptyList()
                    }) { Text(stringResource(R.string.chat_delete), color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { sessionsPendingDelete = emptyList() }) { Text(stringResource(R.string.chat_cancel)) }
                },
            )
        }
        if (showSessionPanel) {
            ChatSessionSheet(
                sessions = state.sessions,
                currentSessionId = state.currentSession?.id,
                busy = state.isLoading,
                onOpenSession = { id ->
                    showSessionPanel = false
                    // 点击当前会话不触发切换：切换会停掉进行中的生成。
                    if (id != state.currentSession?.id) viewModel.switchSession(id)
                },
                onRenameSession = viewModel::renameSession,
                onDeleteSessions = { ids -> sessionsPendingDelete = state.sessions.filter { it.id in ids } },
                onNewSession = {
                    showSessionPanel = false
                    viewModel.createNewSession()
                },
                onRefresh = viewModel::refreshSessions,
                onDismiss = { showSessionPanel = false },
            )
        }
        if (state.imageGenError != null && state.imageGenDiagnostic == null) {
            AlertDialog(
                onDismissRequest = viewModel::clearImageError,
                title = { Text(stringResource(R.string.chat_image_gen_failed)) },
                text = { Text(state.imageGenError) },
                confirmButton = { TextButton(onClick = viewModel::clearImageError) { Text(stringResource(R.string.chat_close)) } },
            )
        }

        AnimatedVisibility(
            visible = barsVisible,
            enter = expandVertically(expandFrom = Alignment.Bottom, animationSpec = tween(200)) + fadeIn(tween(200)),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom, animationSpec = tween(200)) + fadeOut(tween(200)),
        ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            slots.Chips(Slots.CHAT_INPUT_TOP, trailingSlot = Slots.CHAT_INPUT_TOOLS,
                excludePluginIds = setOf("tellev.quick-reply"))
        ChatInputBar(
            compact = immersive,
            text = draftValue,
            onTextChange = { draftValue = it },
            isGenerating = state.isGenerating || awaitingEngine,
            attachments = pendingAttachments,
            bubbleAlpha = bubbleAlpha,
            dataRoot = dataRoot,
            imageGenAvailable = state.imageGenAvailable,
            isGeneratingImage = state.isGeneratingImage,
            imageGenStatus = state.imageGenStatus,
            onGenerateImage = { showImageDialog = true },
            onOpenMediaPreview = { showMediaPreview = true },
            onPickImage = {
                pickImageLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            },
            onRemoveAttachment = remove@{ id ->
                if (awaitingEngine) return@remove
                val removed = pendingAttachments.firstOrNull { it.id == id }
                pendingAttachments = pendingAttachments.filterNot { it.id == id }
                // 未发送的附件文件此刻已无任何引用，随移除一起清理，避免孤儿文件累积。
                if (removed != null && removed.relativePath.startsWith("user/images/")) {
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            val file = java.io.File(dataRoot, removed.relativePath)
                            val imagesRoot = java.io.File(dataRoot, "user/images")
                            if (file.canonicalFile.startsWith(imagesRoot.canonicalFile)) {
                                file.delete()
                            }
                        }
                    }
                }
            },
            onSend = {
                val draft = draftValue.text
                val attachments = pendingAttachments
                if (!awaitingEngine && (draft.isNotBlank() || attachments.isNotEmpty())) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        if (viewModel.sendMessage(draft.trim(), attachments)) {
                            if (draftValue.text == draft) {
                                draftValue = TextFieldValue()
                                keyboardController?.hide()
                            }
                            pendingAttachments = pendingAttachments - attachments.toSet()
                        }
                    }
                }
            },
            onStop = { viewModel.stopGeneration() },
            onRegenerateLast = {
                val session = state.currentSession?.id
                val message = state.messages.lastOrNull()?.id
                val actor = graph.pluginHub.resolveProviderId(app.tellev.core.plugin.PluginPlatformConstants.Services.CHAT_UI)
                if (actor != null && session != null && message != null) scope.launch {
                    try {
                        if (graph.pluginHub.confirmLongPress(actor, session, message) &&
                            viewModel.uiState.value.currentSession?.id == session &&
                            viewModel.uiState.value.messages.lastOrNull()?.id == message
                        ) showRegenerateConfirm = true
                    } catch (failure: app.tellev.core.plugin.PluginException) {
                        pageSnackbarHostState.showSnackbar(ctx.getString(R.string.plugins_recovery_action_failed, failure.code))
                    }
                }
            },
            onStopImage = { viewModel.stopImageGeneration() },
            useDsh = useDsh,
            onOpenModelSettings = onOpenProviderSettings,
            quickReplies = if (quickReplyAvailable && quickReplyConfig.enabled) quickReplyConfig.root else emptyList(),
            onQuickReplyTap = { node ->
                when {
                    node.isFolder -> {
                        quickReplyMenuFolder = node
                        showQuickReplyMenu = true
                    }
                    node.promptInput -> quickReplyPromptNode = node
                    else -> scope.launch {
                        val outcome = QuickReplyPluginClient.execute(
                            hub = graph.pluginHub,
                            node = node,
                            sessionId = state.currentSession?.id,
                        )
                        outcome.insertText?.let { draftValue = QuickReplyInsert.insertToInput(draftValue.text, it).asChatDraft() }
                        outcome.sendText?.let { viewModel.sendMessage(it, emptyList()) }
                        outcome.toast?.let {
                            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
        )
        }
        }

        if (showQuickReplyMenu) {
            // 点击了 folder chip 时直接落在该子菜单层。
            QuickReplyMenuSheet(
                root = quickReplyConfig.root,
                initialPath = listOfNotNull(quickReplyMenuFolder),
                onDismiss = {
                    showQuickReplyMenu = false
                    quickReplyMenuFolder = null
                },
                onInsert = { text -> draftValue = QuickReplyInsert.insertToInput(draftValue.text, text).asChatDraft() },
            )
        }
        if (showQuickReplyEdit && quickReplyEditable) {
            QuickReplyEditSheet(
                config = quickReplyConfig,
                onDismiss = { showQuickReplyEdit = false },
                onChange = { newConfig ->
                    quickReplyConfig = newConfig
                    scope.launch { QuickReplyPluginClient.save(graph.pluginHub, newConfig) }
                },
            )
        }
        quickReplyPromptNode?.let { node ->
            QuickReplyPromptDialog(
                node = node,
                onConfirm = { entered ->
                    val targetNode = node
                    quickReplyPromptNode = null
                    scope.launch {
                        val outcome = QuickReplyPluginClient.execute(
                            hub = graph.pluginHub,
                            node = targetNode,
                            userInput = entered,
                            sessionId = state.currentSession?.id,
                        )
                        outcome.insertText?.let { draftValue = QuickReplyInsert.insertToInput(draftValue.text, it).asChatDraft() }
                        outcome.sendText?.let { viewModel.sendMessage(it, emptyList()) }
                        outcome.toast?.let {
                            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onDismiss = { quickReplyPromptNode = null },
            )
        }

        if (showImageDialog) {
            ImageGenerationDialog(
                initialPrompt = draftValue.text,
                initialEngine = state.imageEngine,
                configuredEngines = state.configuredImageEngines,
                onShowDiagnostic = state.imageGenDiagnostic?.let { { showImageDiagnostic = true } },
                onGenerate = { prompt, negative, summarizeScene, engine ->
                    showImageDialog = false
                    keyboardController?.hide()
                    viewModel.generateImage(prompt, negative, summarizeScene, engine)
                },
                onDismiss = { showImageDialog = false },
            )
        }
        if (showMediaPreview) {
            MediaPreviewScreen(
                model = mediaPreviewModel,
                tab = mediaPreviewTab,
                onTabChange = { mediaPreviewTab = it },
                sessionId = state.currentSession?.id,
                sessionMedia = mediaRecords.filter { it.sessionId == state.currentSession?.id },
                pendingOnly = mediaPreviewPendingOnly,
                onPendingOnlyChange = { mediaPreviewPendingOnly = it },
                dataRoot = dataRoot,
                videoDefaultSound = mediaVideoDefaultSound,
                regeneratingIds = mediaRegeneratingIds,
                floorRegenBusy = floorRegenBusy,
                snackbarHostState = mediaPreviewSnackbar,
                onRetryPending = { item ->
                    val accepted = viewModel.retryMediaPending(state.messages, state.isGenerating, item)
                    if (!accepted) {
                        scope.launch {
                            mediaPreviewSnackbar.showSnackbar(
                                ctx.getString(R.string.mediagen_retry_streaming)
                            )
                        }
                    }
                },
                onRegenerateFloor = { floor ->
                    viewModel.regenerateMediaFloor(floor.index, floor.messageId)
                },
                onCopyFloor = { floor ->
                    val session = state.currentSession ?: return@MediaPreviewScreen
                    viewModel.mediaFloorTagsText(session, floor.messageId) { text ->
                        scope.launch {
                            if (text.isBlank()) {
                                mediaPreviewSnackbar.showSnackbar(
                                    ctx.getString(R.string.mediagen_floor_copy_empty)
                                )
                            } else {
                                clipboardManager.setText(AnnotatedString(text))
                                mediaPreviewSnackbar.showSnackbar(
                                    ctx.getString(R.string.mediagen_copied_floor)
                                )
                            }
                        }
                    }
                },
                onClose = { showMediaPreview = false },
            )
        }
        if (showImageDiagnostic && state.imageGenDiagnostic != null) {
            val sceneDiagnosticTitle = stringResource(R.string.chat_scene_diagnostic_title)
            AlertDialog(
                onDismissRequest = { showImageDiagnostic = false },
                title = { Text(sceneDiagnosticTitle) },
                text = {
                    SelectionContainer {
                        Text(state.imageGenDiagnostic,
                            modifier = Modifier.verticalScroll(rememberScrollState()))
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(sceneDiagnosticTitle, state.imageGenDiagnostic))
                    }) { Text(stringResource(R.string.chat_copy_diagnostic)) }
                },
                dismissButton = { TextButton(onClick = { showImageDiagnostic = false }) { Text(stringResource(R.string.chat_close)) } },
            )
        }
        if (showCharacterInterface) {
            val runtimeView = state.characterUiExtensionId?.let { id ->
                graph.extensionHost.webViewRuntime()?.webViewForUi(id)
            }
            if (runtimeView != null) {
                CharacterCardInterfaceDialog(runtimeView) { showCharacterInterface = false }
            }
        }
    }
    MemoryChatDialogs(state, viewModel, showMemoryDialog) { showMemoryDialog = false }
    } // DSH drawer content
}

/**
 * 列表是否停在距最底端 [extraPx] 以内：最后一个 item 已进入视口、且其末尾距
 * 视口底沿不超过阈值即算到底（惯性减速常停在严格底端之前，严格判底会漏触发）。
 * 列表本来就停在最底端时距离为 0，同样命中。
 */
private fun LazyListState.settledNearEnd(extraPx: Float): Boolean {
    val info = layoutInfo
    val items = info.visibleItemsInfo
    if (items.isEmpty() || items.last().index != info.totalItemsCount - 1) return false
    return items.last().offset + items.last().size - info.viewportEndOffset <= extraPx
}
