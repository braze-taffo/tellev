package app.tellev.ui

import android.widget.Toast
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import app.tellev.core.guide.StartupGuide
import app.tellev.core.guide.decideStartupGuide
import app.tellev.core.guide.hasAnyUserData
import app.tellev.core.wechat.WechatStoryBridge
import app.tellev.feature.characters.CharacterDetailScreen
import app.tellev.feature.characters.CharactersListScreen
import app.tellev.feature.characters.CharactersViewModel
import app.tellev.feature.characters.CharactersViewModelFactory
import app.tellev.feature.creation.CreationEditorScreen
import app.tellev.feature.creation.CreationHomeScreen
import app.tellev.feature.creation.CreationViewModel
import app.tellev.feature.creation.CreationViewModelFactory
import app.tellev.feature.chat.ChatPickerLayoutSheet
import app.tellev.feature.chat.ChatScreen
import app.tellev.feature.chat.ChatViewModel
import app.tellev.feature.chat.ChatViewModelFactory
import app.tellev.feature.extensions.ExtensionsScreen
import app.tellev.feature.extensions.ExtensionsViewModel
import app.tellev.feature.extensions.ExtensionsViewModelFactory
import app.tellev.feature.wechat.WxGlobalBannerHost
import app.tellev.feature.wechat.WechatIncomingCallHost
import app.tellev.feature.wechat.WechatScreen
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.WechatViewModelFactory
import app.tellev.feature.guide.GuideOverlay
import app.tellev.feature.settings.SettingsScreen
import app.tellev.feature.settings.SettingsViewModel
import app.tellev.feature.settings.SettingsViewModelFactory
import app.tellev.feature.update.UpdateViewModel
import app.tellev.feature.update.UpdateViewModelFactory
import app.tellev.feature.world.WorldBookDetailScreen
import app.tellev.feature.world.WorldBookEntryEditScreen
import app.tellev.feature.world.WorldBooksListScreen
import app.tellev.feature.world.WorldViewModel
import app.tellev.feature.world.WorldViewModelFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private tailrec fun Context.hostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.hostActivity()
    else -> null
}

private enum class TellevTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val contentDescription: String = label,
) {
    Chat("chat", "聊天", Icons.Default.ChatBubble),
    Wechat("wechat", "微信", Icons.Default.Forum),
    Characters("characters", "角色", Icons.Default.People),
    World("world", "世界书", Icons.Default.Public),
    Extensions("extensions", "扩展", Icons.Default.Extension),
    Settings("settings", "设置", Icons.Default.Settings),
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
            extraActiveWorldBooks = { id, enabledBooks ->
                listOfNotNull(
                    graph.wechatStoryBridge.storyWorldBook(id, WechatStoryBridge.booksHaveImageRules(enabledBooks)),
                )
            },
            // 设置页媒体设置保存 → 聊天侧补扫最新楼层（错误模式自愈）。
            mediaSettingsChanges = graph.mediaSettingsChanges,
        ),
    )

    val charactersViewModel: CharactersViewModel = viewModel(
        factory = CharactersViewModelFactory(
            dataStore = graph.dataStore,
            importedCardSignal = graph.importedCardSignal,
        ),
    )

    val worldViewModel: WorldViewModel = viewModel(
        factory = WorldViewModelFactory(
            dataStore = graph.dataStore,
        ),
    )

    val creationViewModel: CreationViewModel = viewModel(
        factory = CreationViewModelFactory(
            root = LocalContext.current.filesDir.resolve("ai-creation"),
            store = graph.dataStore,
            secrets = graph.secretStore,
            providers = graph.providerRegistry,
        ),
    )

    val settingsViewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModelFactory(
            dataStore = graph.dataStore,
            providerRegistry = graph.providerRegistry,
            secretStore = graph.secretStore,
            appPreferences = graph.appPreferences,
            themeModeFlow = graph.themeModeFlow,
            themeAccentFlow = graph.themeAccentFlow,
            chatBubbleAlphaFlow = graph.chatBubbleAlphaFlow,
            chatFontSizeSpFlow = graph.chatFontSizeSpFlow,
            chatImmersiveFlow = graph.chatImmersiveFlow,
            interfaceStyleFlow = graph.interfaceStyleFlow,
        ),
    )

    val extensionsViewModel: ExtensionsViewModel = viewModel(
        factory = ExtensionsViewModelFactory(
            dataStore = graph.dataStore,
            extensionHost = graph.extensionHost,
            permissionManager = graph.permissionManager,
            settingsStore = graph.extensionSettingsStore,
            secretStore = graph.secretStore,
        ),
    )

    val wechatViewModel: WechatViewModel = viewModel(
        factory = WechatViewModelFactory(
            dataStore = graph.dataStore,
            comms = graph.wechatComms,
            settingsStore = graph.wechatSettingsStore,
            store = graph.wechatStore,
            secretStore = graph.secretStore,
            storyBridge = graph.wechatStoryBridge,
            // The phone's injection is counted in the story's world-book budget.
            storyWorldInfoBudget = { worldInfoBudgetFor(chatViewModel.uiState.value.selectedPreset?.maxContextTokens) },
            enabled = graph.wechatEnabledFlow,
            ttsRuntime = graph.ttsRuntime,
            ttsPlayer = graph.ttsPlayer,
        ),
    )

    val activityContext = LocalContext.current
    val packageInfo = remember(activityContext) {
        activityContext.packageManager.getPackageInfo(activityContext.packageName, 0)
    }
    val currentVersion = packageInfo.versionName ?: "0.0.0"
    var showPresetLimitUpgradeNotice by rememberSaveable { mutableStateOf(false) }
    var showQqGroupNotice by rememberSaveable { mutableStateOf(false) }
    var presetFocusRequest by rememberSaveable { mutableIntStateOf(0) }
    val updateViewModel: UpdateViewModel = viewModel(
        factory = UpdateViewModelFactory(
            appContext = activityContext.applicationContext,
            checker = graph.updateChecker,
            preferences = graph.appPreferences,
            currentVersion = currentVersion,
        ),
    )

    // Check GitHub for a newer release on every cold start (guarded to once
    // per process). A found update pops a dialog; the 关于 card on the
    // Settings tab keeps showing the persistent status.
    LaunchedEffect(Unit) {
        updateViewModel.checkOnLaunch()
    }
    LaunchedEffect(packageInfo.firstInstallTime, packageInfo.lastUpdateTime) {
        showPresetLimitUpgradeNotice = graph.appPreferences.shouldShowPresetLimitUpgradeNotice(
            firstInstallTime = packageInfo.firstInstallTime,
            lastUpdateTime = packageInfo.lastUpdateTime,
        )
    }
    LaunchedEffect(Unit) {
        showQqGroupNotice = graph.appPreferences.shouldShowQqGroupNotice()
    }
    // 首次打开指引：覆盖升级看「本次更新了什么」，全新安装看新手引导。
    // 判定放在 IO 上——那条「全新安装」分支要枚举磁盘目录。
    var startupGuide by rememberSaveable { mutableStateOf<StartupGuide?>(null) }
    var manualGuide by rememberSaveable { mutableStateOf<GuideKind?>(null) }
    LaunchedEffect(packageInfo.firstInstallTime, packageInfo.lastUpdateTime) {
        startupGuide = withContext(Dispatchers.IO) {
            decideStartupGuide(
                currentVersion = currentVersion,
                lastGuideVersion = graph.appPreferences.updateGuideShownVersion,
                onboardingShown = graph.appPreferences.onboardingShown,
                firstInstallTime = packageInfo.firstInstallTime,
                lastUpdateTime = packageInfo.lastUpdateTime,
                hasUserData = { hasAnyUserData(graph.dataStore.layout) },
            )
        }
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
        chatState.selectedPersona?.id,
        chatState.selectedPersona?.name,
        chatState.selectedPersona?.description,
    ) {
        wechatViewModel.bindTo(chatSession, chatState.selectedPersona)
    }
    // Floors added, regenerated or deleted in the story are read into the phone (debounced in
    // the view model: the session changes on every streamed token).
    LaunchedEffect(
        chatSession?.id,
        chatSession?.messages?.size,
        chatSession?.messages?.lastOrNull()?.id,
        // A regenerated last floor keeps its id and the count: only its text tells.
        chatSession?.messages?.lastOrNull()?.content?.hashCode(),
    ) {
        wechatViewModel.onStoryChanged(chatSession)
    }
    LaunchedEffect(Unit) {
        chatViewModel.onSessionDeleted = { wechatViewModel.deletePhone(it) }
        // 手动设置 / AI 生成的时间要写回正文楼层（横幅的判定读楼层）：通道在这接线。
        wechatViewModel.storyFloorRewriter = { sessionId, messageId, previousContent, content ->
            chatViewModel.rewriteFloorText(sessionId, messageId, previousContent, content)
        }
        // 微信相册里删正文媒体：让正文聊天页的内存媒体列表同步移除，不留旧图。
        wechatViewModel.storyMediaDeleter = chatViewModel::detachLibraryRecords
    }
    var showExitConfirmation by rememberSaveable { mutableStateOf(false) }
    // 长按底栏「聊天」弹出的选角网格布局设置层。
    var showChatPickerLayoutSheet by rememberSaveable { mutableStateOf(false) }
    val pageBackEnabled = !currentDestination?.route.isNullOrBlank() &&
        startupGuide == null && manualGuide == null &&
        !showPresetLimitUpgradeNotice && !showQqGroupNotice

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

    // 指引覆盖层的宿主：它是一个应用窗口内的全屏层，不是独立窗口——全屏 Dialog 的窗口
    // 几何会让底部按钮被切掉（见 GuideOverlay 的注释）。Box 里唯一需要留意的是顺序：
    // 覆盖层写在 Scaffold 之后才会盖在页面之上。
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
                Surface(
                    shape = RoundedCornerShape(
                        topStart = if (chatImmersive) 20.dp else 24.dp,
                        topEnd = if (chatImmersive) 20.dp else 24.dp,
                    ),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shadowElevation = 8.dp,
                ) {
                NavigationBar(
                    containerColor = Color.Transparent,
                    tonalElevation = 0.dp,
                    // 沉浸模式：压掉 NavigationBar 自带的底部 inset，改由外层
                    // navigationBarsPadding 撑出这段高度——Surface 背景随之画到
                    // 屏幕最下沿，手势条叠在底栏上而不是露出一截黑边。
                    windowInsets = if (chatImmersive) WindowInsets(0, 0, 0, 0) else NavigationBarDefaults.windowInsets,
                    modifier = if (chatImmersive) Modifier.navigationBarsPadding().height(64.dp) else Modifier,
                ) {
                    TellevTab.entries.forEach { tab ->
                        val tabLabelRes = when (tab) {
                            TellevTab.Chat -> R.string.nav_tab_chat
                            TellevTab.Wechat -> R.string.nav_tab_wechat
                            TellevTab.Characters -> R.string.nav_tab_characters
                            TellevTab.World -> R.string.nav_tab_world
                            TellevTab.Extensions -> R.string.nav_tab_extensions
                            TellevTab.Settings -> R.string.nav_tab_settings
                        }
                        NavigationBarItem(
                            // 微信 tab：覆盖层打开时点亮（底栏此时隐藏，回来时保持选中一致）。
                            selected = (tab == TellevTab.Wechat && wechatOpen) || currentTab == tab,
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            ),
                            onClick = {
                                if (tab == TellevTab.Wechat) wechatOpen = true else navigateToTab(tab.route)
                            },
                            modifier = if (tab == TellevTab.Chat) {
                                Modifier.chatLayoutShortcut(stringResource(R.string.chat_picker_layout_title)) {
                                    showChatPickerLayoutSheet = true
                                }
                            } else Modifier,
                            icon = {
                                Icon(
                                    tab.icon,
                                    contentDescription = stringResource(tabLabelRes),
                                    modifier = Modifier.size(if (chatImmersive) 22.dp else 24.dp),
                                )
                            },
                            label = {
                                Text(
                                    text = stringResource(tabLabelRes),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 11.sp,
                                )
                            },
                        )
                    }
                }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TellevTab.Chat.route,
            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding),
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
                    content(entry)
                }
            }

            // Chat tab - single screen
            appPage(TellevTab.Chat.route) {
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
                    onOpenSettings = { navigateToTab(TellevTab.Settings.route) },
                    onOpenPlugins = { navigateToTab(TellevTab.Extensions.route) },
                    onOpenProviderSettings = { navController.navigate("settings/providers") },
                )
            }

            // Characters tab with sub-navigation
            navigation(
                startDestination = "characters/list",
                route = TellevTab.Characters.route,
            ) {
                appPage("characters/list") {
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
                    val characterId = backStackEntry.arguments?.getString("characterId").orEmpty()
                    LaunchedEffect(characterId) {
                        if (characterId.isNotBlank()) charactersViewModel.selectCharacter(characterId)
                    }
                    CharacterDetailScreen(
                        viewModel = charactersViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
            }

            // World tab with sub-navigation
            navigation(
                startDestination = "world/list",
                route = TellevTab.World.route,
            ) {
                appPage("world/list") {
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

            // Extensions tab - single screen
            appPage("creation/home") {
                CreationHomeScreen(
                    viewModel = creationViewModel,
                    onBack = { navController.popBackStack() },
                    onOpenEditor = { navController.navigate("creation/editor") },
                )
            }
            appPage(
                route = "creation/edit/character/{cardId}",
                arguments = listOf(navArgument("cardId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val cardId = backStackEntry.arguments?.getString("cardId").orEmpty()
                LaunchedEffect(cardId) {
                    if (cardId.isNotBlank()) creationViewModel.startFromCharacter(cardId)
                }
                CreationEditorScreen(
                    viewModel = creationViewModel,
                    onBack = { navController.popBackStack() },
                    onSaved = { kind, _ ->
                        if (kind == app.tellev.feature.creation.CreationKind.Character) {
                            charactersViewModel.loadCharacters()
                        } else {
                            worldViewModel.loadBookSummaries()
                        }
                    },
                )
            }
            appPage(
                route = "creation/edit/world/{bookId}",
                arguments = listOf(navArgument("bookId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val bookId = backStackEntry.arguments?.getString("bookId").orEmpty()
                LaunchedEffect(bookId) {
                    if (bookId.isNotBlank()) creationViewModel.startFromWorldBook(bookId)
                }
                CreationEditorScreen(
                    viewModel = creationViewModel,
                    onBack = { navController.popBackStack() },
                    onSaved = { kind, _ ->
                        if (kind == app.tellev.feature.creation.CreationKind.Character) {
                            charactersViewModel.loadCharacters()
                        } else {
                            worldViewModel.loadBookSummaries()
                        }
                    },
                )
            }
            appPage(
                route = "creation/from-character/world/{cardId}",
                arguments = listOf(navArgument("cardId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val cardId = backStackEntry.arguments?.getString("cardId").orEmpty()
                LaunchedEffect(cardId) {
                    if (cardId.isNotBlank()) creationViewModel.startWorldBookFromCharacter(cardId)
                }
                CreationEditorScreen(
                    viewModel = creationViewModel,
                    onBack = { navController.popBackStack() },
                    onSaved = { kind, _ ->
                        if (kind == app.tellev.feature.creation.CreationKind.WorldBook) {
                            worldViewModel.loadBookSummaries()
                        }
                    },
                )
            }
            appPage("creation/editor") {
                CreationEditorScreen(
                    viewModel = creationViewModel,
                    onBack = { navController.popBackStack() },
                    onSaved = { kind, _ ->
                        if (kind == app.tellev.feature.creation.CreationKind.Character) {
                            charactersViewModel.loadCharacters()
                        } else {
                            worldViewModel.loadBookSummaries()
                        }
                    },
                )
            }

            // Extensions tab - single screen
            appPage(TellevTab.Extensions.route) {
                ExtensionsScreen(viewModel = extensionsViewModel)
            }

            // Settings tab - single screen
            appPage(TellevTab.Settings.route) {
                SettingsScreen(
                    viewModel = settingsViewModel,
                    updateViewModel = updateViewModel,
                    presetFocusRequest = presetFocusRequest,
                    onOpenGuide = { manualGuide = it },
                    onOpenProviderSettings = {
                        navController.navigate("settings/providers")
                    },
                    onOpenImageGenSettings = {
                        navController.navigate("settings/imagegen")
                    },
                    onOpenTtsSettings = {
                        navController.navigate("settings/tts")
                    },
                )
            }
            appPage("settings/tts") {
                SettingsScreen(
                    viewModel = settingsViewModel,
                    updateViewModel = updateViewModel,
                    onOpenProviderSettings = {},
                    ttsDetailsOnly = true,
                    onBack = { navController.popBackStack() },
                )
            }
            appPage("settings/imagegen") {
                SettingsScreen(
                    viewModel = settingsViewModel,
                    updateViewModel = updateViewModel,
                    onOpenProviderSettings = {},
                    imageGenDetailsOnly = true,
                    onBack = { navController.popBackStack() },
                )
            }
            appPage("settings/providers") {
                SettingsScreen(
                    viewModel = settingsViewModel,
                    updateViewModel = updateViewModel,
                    onOpenProviderSettings = {},
                    providerDetailsOnly = true,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }

    // 微信覆盖层：盖在 app 内容（含底栏位置）之上。back 先被子页（聊天窗口/朋友圈）
    // 的 BackHandler 吃掉，这里兜底关层。无会话时微信页的遮罩是半透明的，
    // 底下这个真实 app 页面就是透出来的内容。
    if (showChatPickerLayoutSheet) {
        ChatPickerLayoutSheet(onDismiss = { showChatPickerLayoutSheet = false })
    }
    if (wechatOpen) {
        BackHandler { wechatOpen = false }
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = wechatOpen,
        enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)),
        exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(180)),
    ) {
        val wechatThemeAccent by graph.themeAccentFlow.collectAsState()
        // 在微信期间新消息走页内横幅；离开后才走全局横幅。
        androidx.compose.runtime.DisposableEffect(Unit) {
            wechatViewModel.setTabActive(true)
            onDispose { wechatViewModel.setTabActive(false) }
        }
        WechatScreen(
            viewModel = wechatViewModel,
            themeAccent = wechatThemeAccent,
            onExit = { wechatOpen = false },
            onOpenAppSettings = {
                wechatOpen = false
                navigateToTab(TellevTab.Settings.route)
            },
        )
    }

    // 首次打开指引排在所有启动弹窗最前面：它是本版本发布的主角。看到它时
    // 下面几个通知与更新提示都让位，保证一次只弹一个。
    val guide = startupGuide
    if (guide != null) {
        GuideOverlay(
            kind = when (guide) {
                StartupGuide.Onboarding -> GuideKind.Onboarding
                StartupGuide.UpdateGuide -> GuideKind.Update
            },
            onDismiss = {
                if (guide == StartupGuide.Onboarding) {
                    graph.appPreferences.markOnboardingShown(currentVersion)
                } else {
                    graph.appPreferences.markUpdateGuideShown(currentVersion)
                }
                startupGuide = null
            },
        )
    }

    // 「设置 → 关于」里的重看入口。指引层只在这一层（Tab 栏之上）挂载：设置页的
    // 内容区盖不住底栏，所以那边只发请求，不自己渲染。
    manualGuide?.let { kind ->
        GuideOverlay(kind = kind, onDismiss = { manualGuide = null })
    }

    // 微信的全局顶部横幅（新单聊/群聊消息、朋友圈生成成功）：只在用户不在微信 tab
    // 时排队显示（队列由 ViewModel 控制），点横幅跳进微信对应位置。
    val wechatData by wechatViewModel.data.collectAsState()
    WxGlobalBannerHost(
        viewModel = wechatViewModel,
        data = wechatData,
        onNavigateToWechat = { wechatOpen = true },
    )
    // 微信视频来电（正文 `[视频来电]` 产生的待处理来电）：app 级全屏覆盖层，挂在根导航层
    // 才能盖住正文页等任何界面；接听后打开微信并进入该私聊的通话页（§1.4/§3.4）。
    WechatIncomingCallHost(
        viewModel = wechatViewModel,
        onOpenWechat = { wechatOpen = true },
    )
    }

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

    if (showPresetLimitUpgradeNotice && startupGuide == null) {
        fun closeNotice() {
            graph.appPreferences.markPresetLimitUpgradeNoticeHandled()
            showPresetLimitUpgradeNotice = false
        }
        AlertDialog(
            onDismissRequest = ::closeNotice,
            title = { Text(stringResource(R.string.nav_preset_limit_title)) },
            text = {
                Text(
                    stringResource(R.string.nav_preset_limit_message),
                )
            },
            dismissButton = {
                TextButton(onClick = ::closeNotice) { Text(stringResource(R.string.nav_later)) }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        closeNotice()
                        presetFocusRequest += 1
                        navigateToTab(TellevTab.Settings.route)
                    },
                ) { Text(stringResource(R.string.nav_go_to_preset_settings)) }
            },
        )
    }

    // Queued after the guide and the notices above so at most one dialog is up
    // at a time.
    if (showQqGroupNotice && !showPresetLimitUpgradeNotice && startupGuide == null) {
        val clipboard = LocalClipboardManager.current
        fun closeNotice() {
            graph.appPreferences.markQqGroupNoticeHandled()
            showQqGroupNotice = false
        }
        AlertDialog(
            onDismissRequest = ::closeNotice,
            title = { Text(stringResource(R.string.nav_qq_group_title)) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(
                        painter = painterResource(R.drawable.qq_group_qrcode),
                        contentDescription = stringResource(R.string.nav_qq_qrcode_desc),
                        modifier = Modifier
                            .size(216.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.nav_qq_group_name),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.nav_qq_group_number),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.nav_qq_group_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = ::closeNotice) { Text(stringResource(R.string.nav_got_it)) }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString("754350480"))
                        Toast.makeText(activityContext, activityContext.getString(R.string.nav_group_number_copied), Toast.LENGTH_SHORT).show()
                        closeNotice()
                    },
                ) { Text(stringResource(R.string.nav_copy_group_number)) }
            },
        )
    }

    // New-version dialog: queued after the notices above so only one dialog
    // shows at a time. Dismissal is per-version and per-process — the next
    // cold start re-checks and re-prompts until the user updates.
    val updateState by updateViewModel.uiState.collectAsState()
    var dismissedUpdateVersion by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingUpdate = updateState.pendingUpdate
    if (
        pendingUpdate != null &&
        dismissedUpdateVersion != pendingUpdate.version &&
        !showPresetLimitUpgradeNotice && !showQqGroupNotice && startupGuide == null
    ) {
        AlertDialog(
            onDismissRequest = { dismissedUpdateVersion = pendingUpdate.version },
            title = { Text(stringResource(R.string.nav_update_title)) },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.nav_update_message, pendingUpdate.tagName, currentVersion),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (pendingUpdate.apkSize > 0) {
                        val apkSizeText = "%.1f".format(pendingUpdate.apkSize / 1024f / 1024f)
                        Text(
                            text = stringResource(R.string.nav_update_apk_size, apkSizeText),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (pendingUpdate.releaseNotes.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = pendingUpdate.releaseNotes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { dismissedUpdateVersion = pendingUpdate.version }) {
                    Text(stringResource(R.string.nav_later))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        dismissedUpdateVersion = pendingUpdate.version
                        updateViewModel.downloadAndInstall()
                        Toast.makeText(activityContext, activityContext.getString(R.string.nav_update_download_started), Toast.LENGTH_SHORT).show()
                    },
                ) { Text(stringResource(R.string.nav_update_now)) }
            },
        )
    }
}

/**
 * NavigationBarItem consumes the down event as a selectable. Observe the initial pass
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
