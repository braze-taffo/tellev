package app.tellev.ui

import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.capabilities.phoneFor
import app.tellev.core.plugin.capabilities.selectedPhone
import app.tellev.core.plugin.capabilities.storyBooksFor
import app.tellev.feature.plugins.LocalModuleNavigation
import app.tellev.feature.plugins.ModuleNavigation
import app.tellev.feature.plugins.rememberAppTabs
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import app.tellev.feature.plugins.ModulePage
import app.tellev.feature.plugins.LaunchSurface
import app.tellev.feature.plugins.ReleaseDialog
import app.tellev.feature.plugins.rememberLaunchState
import app.tellev.feature.plugins.checkForRelease
import app.tellev.feature.plugins.rememberModuleStores
import app.tellev.feature.settings.NativeSettingsPage
import app.tellev.feature.creation.NativeCreationPage
import android.widget.Toast
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentScope
import app.tellev.core.plugin.PluginPlatformConstants.Slots
import app.tellev.feature.plugins.Chips
import app.tellev.feature.plugins.Overlay
import app.tellev.feature.plugins.rememberPluginSlots
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubble
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable as navigationComposable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.guide.GuideKind
import app.tellev.core.prompt.worldInfoBudgetFor
import app.tellev.feature.characters.CharacterDetailScreen
import app.tellev.feature.characters.CharactersListScreen
import app.tellev.feature.characters.CharactersViewModel
import app.tellev.feature.characters.CharactersViewModelFactory
import app.tellev.feature.chat.ChatPickerLayoutSheet
import app.tellev.feature.chat.ChatScreen
import app.tellev.feature.chat.ChatViewModel
import app.tellev.feature.chat.ChatViewModelFactory
import app.tellev.feature.extensions.ExtensionsScreen
import app.tellev.feature.extensions.ExtensionsViewModel
import app.tellev.feature.extensions.ExtensionsViewModelFactory
import app.tellev.feature.wechat.PhoneBanner
import app.tellev.feature.wechat.PhoneIncomingCall
import app.tellev.feature.wechat.WechatScreen
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.WechatViewModelFactory
import app.tellev.feature.plugins.allowedHostRoute
import app.tellev.feature.update.UpdateViewModel
import app.tellev.feature.update.UpdateViewModelFactory
import app.tellev.feature.world.WorldBookDetailScreen
import app.tellev.feature.world.WorldBookEntryEditScreen
import app.tellev.feature.world.WorldBooksListScreen
import app.tellev.feature.world.WorldViewModel
import app.tellev.feature.world.WorldViewModelFactory

private tailrec fun Context.hostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.hostActivity()
    else -> null
}

private enum class TellevTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val outline: ImageVector,
    val contentDescription: String = label,
) {
    Chat("chat", "聊天", Icons.Default.ChatBubble, Icons.Outlined.ChatBubble),
    Wechat("wechat", "微信", Icons.Default.Forum, Icons.Outlined.Forum),
    Characters("characters", "角色", Icons.Default.People, Icons.Outlined.People),
    World("world", "世界书", Icons.Default.Public, Icons.Outlined.Public),
    Extensions("extensions", "扩展", Icons.Default.Extension, Icons.Outlined.Extension),
    Settings("settings", "设置", Icons.Default.Settings, Icons.Outlined.Settings),
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TellevRoot() {
    val graph = LocalTellevGraph.current
    val navController = rememberNavController()

    // Create ViewModels scoped to the activity (survive navigation)
    val chatViewModel: ChatViewModel = viewModel(
        factory = ChatViewModelFactory(
            dataStore = graph.dataStore,
            providerRegistry = graph.providerRegistry,
            promptEngine = graph.promptEngine,
            secretStore = graph.secretStore,
            extensionHost = graph.extensionHost,
            permissionManager = graph.permissionManager,
            externalChatWritePort = graph.apiRouter.externalChatWrites,
            // The WeChat phone's rules and state go into every story request as a world book;
            // a picture's wording follows the story's own books when they have image rules.
            extraActiveWorldBooks = graph::storyBooksFor,
            // 设置页媒体设置保存 → 聊天侧补扫最新楼层（错误模式自愈）。
            mediaSettingsChanges = graph.mediaSettingsChanges,
            pluginHub = graph.pluginHub,
            sharedMemoryService = graph.sharedMemoryService,
            liveChatState = graph.liveChatState,
        ),
    )

    @Composable
    fun charactersModule(): CharactersViewModel = viewModel(
        factory = CharactersViewModelFactory(
            dataStore = graph.dataStore,
            importedCardSignal = graph.importedCardSignal,
        ),
    )

    @Composable
    fun worldModule(): WorldViewModel = viewModel(
        factory = WorldViewModelFactory(
            dataStore = graph.dataStore,
        ),
    )

    val moduleStores = rememberModuleStores()
    var characterRevision by remember { mutableIntStateOf(0) }
    var worldRevision by remember { mutableIntStateOf(0) }
    androidx.compose.runtime.DisposableEffect(graph, chatViewModel) {
        val attachment = graph.gallery.attach(chatViewModel::detachLibraryRecords)
        onDispose { attachment.dispose() }
    }
    LaunchedEffect(graph, chatViewModel) {
        var last: List<app.tellev.core.media.MediaRecord>? = null
        chatViewModel.mediaRecords.collect { records ->
            if (last != null && last != records) graph.gallery.changed("story")
            last = records
        }
    }

    @Composable
    fun extensionsModule(): ExtensionsViewModel = viewModel(
        factory = ExtensionsViewModelFactory(
            dataStore = graph.dataStore,
            extensionHost = graph.extensionHost,
            hub = graph.pluginHub,
            settingsStore = graph.extensionSettingsStore,
            secretStore = graph.secretStore,
        ),
    )

    val pluginServicesSnapshot by graph.pluginHub.servicesSnapshot.collectAsState()
    val profileStateSnapshot by graph.pluginHub.profileStore.state.collectAsState()
    val pluginGrants by graph.pluginHub.permissionStore.state.collectAsState()
    val wechatProvider = remember(pluginServicesSnapshot, profileStateSnapshot, pluginGrants) {
        graph.pluginHub.resolveProviderId(Services.WECHAT_UI)
    }
    val wechatPluginActive = wechatProvider != null
    // The shared runtime follows the chosen and authorized page, including external WebViews.
    val phoneOwner = selectedPhone(graph.pluginHub)
    val wechatViewModel: WechatViewModel? = if (phoneOwner == null) null else viewModel(
        viewModelStoreOwner = moduleStores.owner("$phoneOwner:${profileStateSnapshot.activeProfileId}:${pluginGrants[phoneOwner]?.granted}"),
        factory = WechatViewModelFactory(
            dataStore = graph.dataStore,
            comms = graph.phoneFor(PluginCallContext(phoneOwner, Services.WECHAT_UI)),
            settingsStore = graph.wechatSettingsStore,
            store = graph.wechatStore,
            secretStore = graph.secretStore,
            storyBridge = graph.wechatStoryBridge,
            // The phone's injection is counted in the story's world-book budget.
            storyWorldInfoBudget = { worldInfoBudgetFor(chatViewModel.uiState.value.selectedPreset?.maxContextTokens) },
            enabled = graph.wechatEnabledFlow,
            may = { permission ->
                selectedPhone(graph.pluginHub) == phoneOwner &&
                    graph.pluginHub.permissionStore.isGranted(phoneOwner, permission)
            },
            ttsRuntime = graph.ttsRuntime,
            ttsPlayer = graph.ttsPlayer,
        ),
    )

    // 微信剧情分支窗口控制器：放在根层持有（不随微信覆盖层关闭销毁），退出到 app 里
    // 生成仍在后台继续并把结果落盘；整页退出时统一释放。
    // Snapshot 状态表：发现页红点 / 分支列表状态要观察控制器集合变化。
    val storyBranchControllers = remember {
        androidx.compose.runtime.mutableStateMapOf<String, app.tellev.feature.wechat.StoryBranchController>()
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            storyBranchControllers.values.forEach { runCatching { it.dispose() } }
            storyBranchControllers.clear()
        }
    }

    val activityContext = LocalContext.current
    val packageInfo = remember(activityContext) {
        activityContext.packageManager.getPackageInfo(activityContext.packageName, 0)
    }
    val currentVersion = packageInfo.versionName ?: "0.0.0"
    val recoveryRequired by graph.pluginManager.recoveryRequired.collectAsState()
    val launch = rememberLaunchState(currentVersion, recoveryRequired)
    var presetFocusRequest by rememberSaveable { mutableIntStateOf(0) }
    val updateViewModel: UpdateViewModel = viewModel(
        factory = UpdateViewModelFactory(
            appContext = activityContext.applicationContext,
            checker = graph.updateChecker,
            preferences = graph.appPreferences,
            currentVersion = currentVersion,
            lookup = { automatic -> graph.checkForRelease(currentVersion, automatic) },
        ),
    )

    // Check GitHub for a newer release on every cold start (guarded to once
    // per process). A found update pops a dialog; the 关于 card on the
    // Settings tab keeps showing the persistent status.
    LaunchedEffect(recoveryRequired) {
        if (!recoveryRequired) updateViewModel.checkOnLaunch()
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    // Determine which bottom tab is selected based on current destination
    val currentTab = TellevTab.entries.find { tab ->
        currentDestination?.hierarchy?.any { it.route?.startsWith(tab.route) == true } == true
    } ?: TellevTab.Chat

    // Hide bottom bar on detail/edit screens.
    val showBottomBar = isTopLevelScreen(currentDestination?.route)

    // 沉浸式聊天：开启后底栏压缩且背景贴到屏幕最下沿（手势条叠在底栏上，微信式），
    // 聊天页三栏也切换到紧凑尺寸并支持滚动收起。
    val chatImmersive by graph.chatImmersiveFlow.collectAsState()

    // 微信手机是覆盖层而不是导航目的地：整页盖在 app 内容之上，这样无会话遮罩的
    // 半透明 scrim 透出的是真实的 app 页面。底栏在覆盖层期间隐藏（微信有自己的 tab 栏）。
    var wechatOpen by rememberSaveable { mutableStateOf(false) }
    var phoneRoute by rememberSaveable { mutableStateOf("wechat") }
    LaunchedEffect(wechatOpen) { if (!wechatOpen) phoneRoute = "wechat" }
    val chatState by chatViewModel.uiState.collectAsState()

    // 聊天页三栏的显隐由 ChatScreen 内的状态机驱动，这里只镜像导航栏那份。
    var chatBarsVisible by remember { mutableStateOf(true) }
    LaunchedEffect(chatImmersive, wechatOpen, currentTab, chatState.selectedCharacter) {
        // 开关关闭 / 微信覆盖层打开 / 离开聊天页 / 退出对话回到选角页：回到显示。
        // 聊天页内部的三栏状态机会随会话清空自行复位，但那份镜像（本变量）不会
        // 收到回调（新状态机从显示态起步，没有转换），必须在导航层补上复位。
        if (!chatImmersive || wechatOpen || currentTab != TellevTab.Chat || chatState.selectedCharacter == null) {
            chatBarsVisible = true
        }
    }

    // The WeChat phone belongs to the conversation open in the chat tab: switching to or
    // starting a session there switches the phone's contacts and chats with it, and deleting
    // the session deletes its phone. The selected persona rides along so the phone's "我"
    // inherits the description of the persona this story is actually played with.
    val chatSession = chatState.currentSession

    // key 带上身份的名称/描述：改身份内容（id 不变）也要把新身份递给微信侧，
    // 否则「我」页的不一致询问拿到的还是改名前的旧对象，内容变更测不出来。
    LaunchedEffect(
        chatSession?.id,
        chatState.selectedCharacter?.id,
        chatState.selectedPersona?.id,
        chatState.selectedPersona?.name,
        chatState.selectedPersona?.description,
        wechatViewModel,
    ) {
        wechatViewModel?.bindTo(chatSession, chatState.selectedPersona)
    }
    if (wechatViewModel != null) {
        // Floors added, regenerated or deleted in the story are read into the phone (debounced
        // in the view model: the session changes on every streamed token).
        LaunchedEffect(chatSession?.id, chatSession?.messages, wechatViewModel) {
            wechatViewModel.onStoryChanged(chatSession)
        }
        // 手动设置 / AI 生成的时间要写回正文楼层（横幅的判定读楼层）：通道在这接线。
        LaunchedEffect(chatViewModel, wechatViewModel) {
            chatViewModel.onSessionDeleted = { wechatViewModel.deletePhone(it) }
            wechatViewModel.storyFloorRewriter = { sessionId, messageId, content ->
                chatViewModel.rewriteFloorText(sessionId, messageId, content)
            }
            // 微信相册里删正文媒体：让正文聊天页的内存媒体列表同步移除，不留旧图。
            wechatViewModel.storyMediaDeleter = { records -> chatViewModel.deleteMediaRecords(records) }
        }
    }
    LaunchedEffect(wechatPluginActive) {
        if (!wechatPluginActive && wechatOpen) {
            wechatOpen = false
        }
    }
    if (wechatViewModel != null) {
        app.tellev.feature.wechat.PhoneRuntimeEffects(wechatViewModel, graph.pluginHub)
        LaunchedEffect(wechatViewModel) {
            graph.pluginHub.events.collect { event ->
                if (event.name == app.tellev.core.plugin.PluginPlatformConstants.Events.WECHAT_CHANGED) {
                    event.sessionId?.let { wechatViewModel.refreshPhone(it) }
                }
            }
        }
    }

    // 独立插件页面状态 + 第三方主界面（app.home）覆盖控制
    var activePluginPage by remember { mutableStateOf<Triple<String, String, kotlinx.serialization.json.JsonObject>?>(null) }
    var altHomeDismissedToHostRoute by rememberSaveable { mutableStateOf(false) }
    val resolvedHomePluginId = remember(pluginServicesSnapshot, profileStateSnapshot, pluginGrants) {
        graph.pluginManager.activeHomePluginId()
    }
    val resolvedChatUiPluginId = remember(pluginServicesSnapshot, profileStateSnapshot, pluginGrants) {
        graph.pluginManager.activeChatUiPluginId()
    }

    LaunchedEffect(resolvedHomePluginId) {
        if (resolvedHomePluginId != null && !graph.pluginHub.nativeCheck(resolvedHomePluginId)) {
            altHomeDismissedToHostRoute = false
        }
    }

    LaunchedEffect(Unit) {
        graph.pluginPageRequests.collect { req ->
            activePluginPage = req
        }
    }
    var showExitConfirmation by rememberSaveable { mutableStateOf(false) }
    // 长按底栏「聊天」弹出的选角网格布局设置层。
    var showChatPickerLayoutSheet by rememberSaveable { mutableStateOf(false) }
    val pageBackEnabled = !currentDestination?.route.isNullOrBlank() && !launch.busy

    // 底部 tab 与「进设置」统一的导航选项。注意不能用裸 navigate 把 tab 级目的地
    // 压到栈顶（如从聊天页 ⚙️ / 微信遮罩「去设置」进设置页）：那样 tab 的
    // saveState/restoreState 会被污染，之后点 tab 时 navigate 报成功但栈顶不变，
    // 界面卡在原地。
    fun navigateToTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun returnToChatHome() {
        chatViewModel.deselectCharacter()
        navController.navigate(TellevTab.Chat.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val moduleHostRoute: (String) -> Unit = open@{ route ->
        if (!allowedHostRoute(route)) return@open
        activePluginPage = null
        val phone = route == "wechat" || route.startsWith("wechat/")
        if (phone && wechatPluginActive) {
            phoneRoute = route
            wechatOpen = true
            return@open
        }
        wechatOpen = false
        when (route) {
            "recovery" -> graph.pluginManager.enterRecoveryMode()
            GuideKind.Onboarding.assetDir -> launch.open(GuideKind.Onboarding)
            GuideKind.Update.assetDir -> launch.open(GuideKind.Update)
            "chat/picker/layout" -> showChatPickerLayoutSheet = true
            else -> {
                altHomeDismissedToHostRoute = true
                when {
                    phone || route == "plugins" -> navController.navigate("plugins")
                    "/" in route -> navController.navigate(route) { launchSingleTop = true }
                    else -> navigateToTab(route)
                }
            }
        }
    }
    val modulePluginPage: (String, String) -> Unit = { id, page ->
        activePluginPage = Triple(id, page, kotlinx.serialization.json.JsonObject(emptyMap()))
    }
    val closeModule: () -> Unit = { navController.popBackStack() }
    val tabs = rememberAppTabs(TellevTab.entries.map { it.route })
    CompositionLocalProvider(LocalModuleNavigation provides ModuleNavigation(moduleStores, moduleHostRoute, modulePluginPage)) {
    val appSlots = rememberPluginSlots()
    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            val navBarVisible = showBottomBar && !wechatOpen &&
                (!chatImmersive || currentTab != TellevTab.Chat || chatBarsVisible)
            AnimatedVisibility(
                visible = navBarVisible,
                enter = expandVertically(expandFrom = Alignment.Bottom, animationSpec = tween(200)) + fadeIn(tween(200)),
                exit = shrinkVertically(shrinkTowards = Alignment.Bottom, animationSpec = tween(200)) + fadeOut(tween(200)),
            ) {
                TabStrip(
                    count = tabs.size,
                    selectedIndex = tabs.indexOfFirst { it.provider == null && it.route == currentTab?.route },
                    compact = chatImmersive,
                    slots = { appSlots.Chips(Slots.APP_NAVIGATION) },
                ) { width ->
                    tabs.forEach { item ->
                        val tab = TellevTab.entries.find { it.route == item.route && item.provider == null }
                        if (tab == null) {
                            TabDestination(
                                label = item.label ?: stringResource(R.string.plugins_center_title),
                                icon = Icons.Outlined.Extension, width = width, selected = false, compact = chatImmersive,
                                onClick = {
                                    if (item.provider == null) navController.navigate("plugins")
                                    else modulePluginPage(item.provider, item.route)
                                },
                            )
                            return@forEach
                        }
                        val tabLabelRes = when (tab) {
                            TellevTab.Chat -> R.string.nav_tab_chat
                            TellevTab.Wechat -> R.string.nav_tab_wechat
                            TellevTab.Characters -> R.string.nav_tab_characters
                            TellevTab.World -> R.string.nav_tab_world
                            TellevTab.Extensions -> R.string.nav_tab_extensions
                            TellevTab.Settings -> R.string.nav_tab_settings
                        }
                        val selected = (tab == TellevTab.Wechat && wechatOpen) || currentTab == tab
                        TabDestination(
                            label = item.label ?: stringResource(tabLabelRes),
                            icon = if (selected) tab.icon else tab.outline,
                            width = width,
                            selected = selected,
                            compact = chatImmersive,
                            onClick = {
                                if (tab == TellevTab.Wechat) {
                                    if (wechatPluginActive) {
                                        wechatOpen = true
                                    } else {
                                        Toast.makeText(activityContext, activityContext.getString(R.string.plugins_wechat_disabled_toast), Toast.LENGTH_SHORT).show()
                                        navController.navigate("plugins")
                                    }
                                } else {
                                    navigateToTab(tab.route)
                                }
                            },
                            modifier = if (tab == TellevTab.Chat) {
                                Modifier.chatLayoutShortcut(stringResource(R.string.chat_picker_layout_title)) {
                                    showChatPickerLayoutSheet = true
                                }
                            } else Modifier,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TellevTab.Chat.route,
            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            fun NavGraphBuilder.appPage(
                route: String,
                arguments: List<NamedNavArgument> = emptyList(),
                content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
            ) {
                navigationComposable(route = route, arguments = arguments) { entry ->
                    // Own the page's back action before NavHost, while letting
                    // screen-specific handlers perform their cleanup first.
                    BackHandler(enabled = pageBackEnabled) {
                        when (appBackAction(entry.destination.route, chatState.selectedCharacter != null)) {
                            AppBackAction.CloseConversation -> chatViewModel.deselectCharacter()
                            AppBackAction.ChatHome -> returnToChatHome()
                            AppBackAction.Parent -> if (!navController.popBackStack()) returnToChatHome()
                            AppBackAction.ConfirmExit -> showExitConfirmation = true
                            AppBackAction.None -> Unit
                        }
                    }
                    val service = when (route.substringBefore('/')) {
                        "characters" -> Services.CHARACTER_UI
                        "world" -> Services.WORLDBOOK_UI
                        "extensions" -> Services.EXTENSIONS_UI
                        else -> null
                    }
                    if (service == null) content(entry) else {
                        val ids = arguments.mapNotNull { arg ->
                            entry.arguments?.getString(arg.name)?.let { arg.name to it }
                        }.toMap()
                        ModulePage(service, route.substringBefore("/{"), moduleStores, closeModule,
                            moduleHostRoute, modulePluginPage, arguments = ids) { owner ->
                            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { content(entry) }
                        }
                    }
                }
            }

            // Chat tab - 动态根据 chat.ui 服务连接路由至官方 ChatScreen 或第三方 WebView 聊天界面！
            appPage(TellevTab.Chat.route) {
                val activeChatUi = resolvedChatUiPluginId
                if (activeChatUi == null) {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = stringResource(R.string.plugins_chat_ui_missing),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(10.dp))
                            TextButton(onClick = { navController.navigate("plugins") }) {
                                Text(stringResource(R.string.plugins_chat_ui_goto_center))
                            }
                        }
                    }
                } else if (!graph.pluginHub.nativeCheck(activeChatUi)) {
                    val chatUiManifest = graph.pluginManager.getPluginManifest(activeChatUi)
                    app.tellev.feature.plugins.PluginWebViewPage(
                        pluginId = activeChatUi,
                        pagePath = chatUiManifest?.ui.orEmpty(),
                        pluginManager = graph.pluginManager,
                        isChatUiShell = true,
                        onClose = {},
                        onOpenHostRoute = moduleHostRoute,
                        onOpenPluginPage = { pid, page ->
                            activePluginPage = Triple(pid, page, kotlinx.serialization.json.JsonObject(emptyMap()))
                        },
                    )
                } else {
                    val bubbleAlpha by graph.chatBubbleAlphaFlow.collectAsState()
                    val interfaceStyle by graph.interfaceStyleFlow.collectAsState()
                    val chatFontSizeSp by graph.chatFontSizeSpFlow.collectAsState()
                    ChatScreen(
                        viewModel = chatViewModel,
                        bottomBarReserve = innerPadding.calculateBottomPadding(),
                        bubbleAlpha = bubbleAlpha,
                        chatFontSizeSp = chatFontSizeSp,
                        interfaceStyle = interfaceStyle,
                        immersive = chatImmersive,
                        onBarsVisibleChange = { chatBarsVisible = it },
                        onPickerLayout = { showChatPickerLayoutSheet = true },
                        onOpenCharacters = { navigateToTab(TellevTab.Characters.route) },
                        onOpenSettings = { navigateToTab(TellevTab.Settings.route) },
                        onOpenPlugins = { navigateToTab(TellevTab.Extensions.route) },
                        onOpenProviderSettings = { navController.navigate("settings/providers") },
                        pendingInput = graph.wechatEncounterOpening,
                    )
                }
            }

            // Characters tab with sub-navigation
            navigation(
                startDestination = "characters/list",
                route = TellevTab.Characters.route,
            ) {
                appPage("characters/list") {
                    val charactersViewModel = charactersModule()
                    LaunchedEffect(characterRevision) {
                        if (characterRevision != 0) charactersViewModel.loadCharacters()
                    }
                    CharactersListScreen(
                        viewModel = charactersViewModel,
                        onCreateWithAi = { navController.navigate("creation/home") },
                        onCreateClick = { navController.navigate("characters/create") },
                        onEditWithAi = { characterId ->
                            navController.navigate("creation/edit/character/$characterId")
                        },
                        onCreateWorldBookWithAi = { characterId ->
                            navController.navigate("creation/from-character/world/$characterId")
                        },
                        onCharacterClick = { characterId ->
                            charactersViewModel.selectCharacter(characterId)
                            navController.navigate("characters/detail/$characterId")
                        },
                    )
                }
                appPage("characters/create") {
                    val charactersViewModel = charactersModule()
                    CharacterDetailScreen(
                        viewModel = charactersViewModel,
                        onBack = { navController.popBackStack() },
                        isCreating = true,
                        onCreated = { characterId ->
                            navController.navigate("characters/detail/$characterId") {
                                popUpTo("characters/create") { inclusive = true }
                            }
                        },
                    )
                }
                appPage(
                    route = "characters/detail/{characterId}",
                    arguments = listOf(
                        navArgument("characterId") { type = NavType.StringType },
                    ),
                ) { backStackEntry ->
                    val charactersViewModel = charactersModule()
                    val characterId = backStackEntry.arguments?.getString("characterId").orEmpty()
                    LaunchedEffect(characterId) {
                        if (characterId.isNotBlank()) charactersViewModel.selectCharacter(characterId)
                    }
                    CharacterDetailScreen(
                        viewModel = charactersViewModel,
                        onBack = { navController.popBackStack() },
                        detailActions = { id -> rememberPluginSlots(characterId = id).Chips(Slots.CHARACTER_DETAIL) },
                    )
                }
            }

            // World tab with sub-navigation
            navigation(
                startDestination = "world/list",
                route = TellevTab.World.route,
            ) {
                appPage("world/list") {
                    val worldViewModel = worldModule()
                    LaunchedEffect(worldRevision) {
                        if (worldRevision != 0) worldViewModel.loadBookSummaries()
                    }
                    WorldBooksListScreen(
                        viewModel = worldViewModel,
                        onCreateWithAi = { navController.navigate("creation/home") },
                        onEditWithAi = { bookId ->
                            navController.navigate("creation/edit/world/$bookId")
                        },
                        onBookClick = { bookId ->
                            worldViewModel.selectBook(bookId)
                            navController.navigate("world/book/$bookId")
                        },
                    )
                }
                appPage(
                    route = "world/book/{bookId}",
                    arguments = listOf(
                        navArgument("bookId") { type = NavType.StringType },
                    ),
                ) { backStackEntry ->
                    val worldViewModel = worldModule()
                    val bookId = backStackEntry.arguments?.getString("bookId").orEmpty()
                    LaunchedEffect(bookId) {
                        if (bookId.isNotBlank()) worldViewModel.selectBook(bookId)
                    }
                    WorldBookDetailScreen(
                        viewModel = worldViewModel,
                        onBack = { navController.popBackStack() },
                        onEditEntry = { entryId ->
                            navController.navigate("world/book/$bookId/entry/$entryId")
                        },
                    )
                }
                appPage(
                    route = "world/book/{bookId}/entry/{entryId}",
                    arguments = listOf(
                        navArgument("bookId") { type = NavType.StringType },
                        navArgument("entryId") { type = NavType.StringType },
                    ),
                ) { backStackEntry ->
                    val worldViewModel = worldModule()
                    val bookId = backStackEntry.arguments?.getString("bookId").orEmpty()
                    val entryId = backStackEntry.arguments?.getString("entryId").orEmpty()
                    LaunchedEffect(bookId, entryId) {
                        if (bookId.isNotBlank() && entryId.isNotBlank()) {
                            worldViewModel.openEntry(bookId, entryId)
                        }
                    }
                    WorldBookEntryEditScreen(
                        viewModel = worldViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
            }

            for ((path, arg) in listOf(
                "creation/home" to null,
                "creation/editor" to null,
                "creation/edit/character" to "cardId",
                "creation/edit/world" to "bookId",
                "creation/from-character/world" to "cardId",
            )) {
                appPage(
                    route = if (arg == null) path else "$path/{$arg}",
                    arguments = if (arg == null) emptyList() else listOf(navArgument(arg) { type = NavType.StringType }),
                ) { entry ->
                    val sourceId = arg?.let { entry.arguments?.getString(it) }
                    ModulePage(Services.CREATION_UI, path, moduleStores, closeModule, moduleHostRoute, modulePluginPage, sourceId) { owner ->
                        NativeCreationPage(
                            owner, path, sourceId, closeModule, onOpenEditor = { navController.navigate("creation/editor") },
                            onSaved = { character ->
                                if (character) characterRevision++ else worldRevision++
                            },
                        )
                    }
                }
            }

            // Extensions tab - single screen
            appPage(TellevTab.Extensions.route) {
                ExtensionsScreen(
                    viewModel = extensionsModule(),
                    onOpenPluginCenter = { navController.navigate("plugins") },
                )
            }

            // Next-Gen Plugin Center
            appPage("plugins") {
                app.tellev.feature.plugins.PluginManagerScreen(
                    pluginManager = graph.pluginManager,
                    onBack = { navController.popBackStack() },
                    onOpenPluginPage = { pid, page ->
                        activePluginPage = Triple(pid, page, kotlinx.serialization.json.JsonObject(emptyMap()))
                    },
                    onEnterRecovery = {
                        graph.pluginManager.enterRecoveryMode("用户从插件中心主动进入安全恢复模式")
                    },
                )
            }
            for (path in listOf(TellevTab.Settings.route, "settings/imagegen", "settings/providers", "settings/tts")) {
                appPage(path) {
                    ModulePage(Services.SETTINGS_UI, path, moduleStores, closeModule, moduleHostRoute, modulePluginPage) { owner ->
                        NativeSettingsPage(
                            owner, path, updateViewModel, presetFocusRequest, onOpenGuide = launch::open,
                            onNavigate = { navController.navigate(it) }, onBack = closeModule,
                        )
                    }
                }
            }
        }
    }

    // 微信覆盖层：盖在 app 内容（含底栏位置）之上。back 先被子页（聊天窗口/朋友圈）
    // 的 BackHandler 吃掉，这里兜底关层。无会话时微信页的遮罩是半透明的，
    // 底下这个真实 app 页面就是透出来的内容。
    if (showChatPickerLayoutSheet) {
        val close = { showChatPickerLayoutSheet = false }
        app.tellev.feature.plugins.EmbeddedModule(Services.CHAT_PICKER_UI, "chat/picker/layout", close, dialog = true) {
            ChatPickerLayoutSheet(it, onDismiss = close)
        }
    }
    if (wechatOpen) {
        BackHandler { wechatOpen = false }
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = wechatOpen && wechatPluginActive,
        enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)),
        exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(180)),
    ) {
        val external = wechatProvider != null && !graph.pluginHub.nativeCheck(wechatProvider)
        val chatTarget = if (external) wechatViewModel?.openChatRequest?.collectAsState()?.value else null
        val moments = if (external) (wechatViewModel?.openMomentsRequest?.collectAsState()?.value ?: 0) > 0 else false
        val target = when {
            chatTarget != null -> "wechat/chat"
            moments -> "wechat/moments"
            else -> phoneRoute
        }
        androidx.compose.runtime.DisposableEffect(wechatViewModel, external) {
            wechatViewModel?.setTabActive(true)
            onDispose {
                wechatViewModel?.setTabActive(false)
                if (external) {
                    wechatViewModel?.consumeOpenChatRequest()
                    wechatViewModel?.consumeOpenMomentsRequest()
                }
            }
        }
        ModulePage(
            service = Services.WECHAT_UI, route = target, stores = moduleStores,
            arguments = if (chatTarget == null) emptyMap() else mapOf("chatId" to chatTarget),
            onClose = { wechatOpen = false },
            onHost = moduleHostRoute,
            onPlugin = { id, path ->
                wechatOpen = false
                activePluginPage = Triple(id, path, kotlinx.serialization.json.JsonObject(emptyMap()))
            },
        ) {
            if (wechatViewModel != null) {
                val wechatThemeAccent = app.tellev.ui.theme.LocalThemeAccent.current
                WechatScreen(
                    viewModel = wechatViewModel,
                    themeAccent = wechatThemeAccent,
                    initialRoute = target,
                    onExit = { wechatOpen = false },
                    onOpenAppSettings = {
                        wechatOpen = false
                        navigateToTab(TellevTab.Settings.route)
                    },
                    // 偶遇 / 去现场的开场：关微信层、切到聊天 tab、预填正文输入框（ChatScreen 收流消费）。
                    onStoryInput = { text ->
                        wechatOpen = false
                        graph.wechatEncounterOpening.value = text
                        navigateToTab(TellevTab.Chat.route)
                    },
                    onAppendMainFloor = { sessionId, message ->
                        chatViewModel.appendFloorToSession(sessionId, message)
                    },
                    onRemoveMainFloor = { sessionId, messageId ->
                        chatViewModel.removeFloorFromSession(sessionId, messageId)
                    },
                    branchControllers = storyBranchControllers,
                )
            }
        }
    }

    // 第三方主界面替换层（当 app.home 被切换为非 tellev.shell 插件且用户未切去宿主子路由时显示）
    val showThirdPartyHome = !recoveryRequired &&
        resolvedHomePluginId != null &&
        !graph.pluginHub.nativeCheck(resolvedHomePluginId) &&
        !altHomeDismissedToHostRoute &&
        !wechatOpen &&
        activePluginPage == null
    if (showThirdPartyHome) {
        val homeId = resolvedHomePluginId!!
        val homeManifest = graph.pluginManager.getPluginManifest(homeId)
        app.tellev.feature.plugins.PluginWebViewPage(
            pluginId = homeId,
            pagePath = homeManifest?.ui.orEmpty(),
            pluginManager = graph.pluginManager,
            isHomeShell = true,
            onClose = {},
            onOpenHostRoute = moduleHostRoute,
            onOpenPluginPage = { pid, page ->
                activePluginPage = Triple(pid, page, kotlinx.serialization.json.JsonObject(emptyMap()))
            },
        )
    }

    // 独立按需 WebView 插件页面覆盖层（离开即销毁释放 WebView，QuickJS 后台逻辑保持运行）
    activePluginPage?.let { (pid, page, params) ->
        app.tellev.feature.plugins.PluginWebViewPage(
            pluginId = pid,
            pagePath = page,
            params = params,
            pluginManager = graph.pluginManager,
            isHomeShell = false,
            onClose = { activePluginPage = null },
            onOpenHostRoute = moduleHostRoute,
            onOpenPluginPage = { targetPid, targetPage ->
                activePluginPage = Triple(targetPid, targetPage, kotlinx.serialization.json.JsonObject(emptyMap()))
            },
        )
    }

    if (!recoveryRequired && activePluginPage == null && currentDestination?.route != "plugins") {
        appSlots.Overlay(Modifier.align(androidx.compose.ui.Alignment.CenterEnd))
    }

    // Keep phone notifications above any selected home page or full-page plugin.
    val phoneEnabled by graph.wechatEnabledFlow.collectAsState()
    if (wechatViewModel != null && phoneEnabled && !recoveryRequired) {
        PhoneBanner(wechatViewModel) {
            activePluginPage = null
            wechatOpen = true
        }
    }

    // 全局插件应用内通知横幅（用于后台 QuickJS 插件触发通知并一键跳转独立页）
    app.tellev.feature.plugins.PluginGlobalNotificationHost(
        hub = graph.pluginHub,
        onOpenPluginPage = { pid, page, params ->
            activePluginPage = Triple(pid, page, params)
        },
    )

    app.tellev.feature.plugins.PluginWindowHost(
        updateViewModel, chatViewModel, recoveryRequired,
        activePhone = wechatViewModel,
        onNavigate = { route ->
            activePluginPage = null
            wechatOpen = false
            if (route == "plugins") navController.navigate(route) else navigateToTab(route)
        },
        onOpenGuide = launch::open,
        onSaved = { character ->
            if (character) characterRevision++ else worldRevision++
        },
    )

    if (!recoveryRequired) LaunchSurface(launch, currentVersion) {
        presetFocusRequest += 1
        altHomeDismissedToHostRoute = true
        navigateToTab(TellevTab.Settings.route)
    }

    // A call can cover an open plugin page, but recovery always takes precedence.
    if (wechatViewModel != null && phoneEnabled && !recoveryRequired) {
        PhoneIncomingCall(
            phone = wechatViewModel,
            open = {
                activePluginPage = null
                wechatOpen = true
            },
        )
    }

    // 极简原生安全恢复界面（最高优先级覆盖层，零业务插件依赖）
    if (recoveryRequired) {
        app.tellev.feature.plugins.RecoveryScreen(
            pluginManager = graph.pluginManager,
            onRecovered = {
                altHomeDismissedToHostRoute = false
            },
        )
    }

    }

    }

    if (!recoveryRequired) app.tellev.feature.extensions.ExtensionConsentHost()

    if (showExitConfirmation) {
        AlertDialog(
            onDismissRequest = { showExitConfirmation = false },
            title = { Text(stringResource(R.string.ui_exit_title)) },
            text = { Text(stringResource(R.string.ui_exit_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showExitConfirmation = false
                    activityContext.hostActivity()?.finish()
                }) { Text(stringResource(R.string.ui_exit_yes)) }
            },
            dismissButton = {
                TextButton(onClick = { showExitConfirmation = false }) {
                    Text(stringResource(R.string.ui_exit_no))
                }
            },
        )
    }

    if (!recoveryRequired && !launch.busy) ReleaseDialog(updateViewModel, currentVersion)
}

/**
 * The selectable tab consumes the down event as a selectable. Observe the initial pass
 * without stealing taps from it. Only a stationary hold consumes the final up event.
 */
private fun Modifier.chatLayoutShortcut(label: String, open: () -> Unit): Modifier =
    semantics { onLongClick(label) { open(); true } }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val movedOrReleased = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    var holding = true
                    while (holding) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                        holding = change != null && change.pressed && change.id == down.id &&
                            (change.position - down.position).getDistance() <= viewConfiguration.touchSlop
                    }
                    true
                }
                if (movedOrReleased != null) return@awaitEachGesture
                open()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
