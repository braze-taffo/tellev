package app.tellev

import android.content.Context
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.extension.ExtensionPermissionManager
import app.tellev.core.extension.VirtualApiRouter
import app.tellev.core.extension.VariableStore
import app.tellev.core.extension.EjsTemplateSettings
import app.tellev.core.extension.WebViewJsExtensionHost
import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.media.migrateLegacyComfyImageConfig
import app.tellev.core.memory.MemoryService
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.postMessageChanges
import app.tellev.core.plugin.postSessionsDeleted
import app.tellev.core.plugin.PluginManager
import app.tellev.core.plugin.PluginPackageInstaller
import app.tellev.core.plugin.PluginPermissionStore
import app.tellev.core.plugin.PluginProfileStore
import app.tellev.core.plugin.PluginResourceRegistry
import app.tellev.core.plugin.PluginStorageManager
import app.tellev.core.plugin.PluginUiNavigator
import app.tellev.core.plugin.QuickJsPluginRuntimeFactory
import app.tellev.core.plugin.builtin.LiveChatStateBridge
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import app.tellev.core.plugin.capabilities.phoneFor
import kotlinx.serialization.json.JsonObject
import app.tellev.core.wechat.WechatComms
import app.tellev.core.wechat.WechatSettingsStore
import app.tellev.core.wechat.WechatStore
import app.tellev.core.wechat.WechatStoryBridge
import app.tellev.feature.chat.AndroidMediaPosterExtractor
import app.tellev.core.prompt.DefaultMacroEngine
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.prompt.MacroEngine
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.provider.AnthropicAdapter
import app.tellev.core.provider.AzureAdapter
import app.tellev.core.provider.ComfyUiAdapter
import app.tellev.core.provider.GeminiAdapter
import app.tellev.core.provider.GoogleTranslateAdapter
import app.tellev.core.provider.HordeAdapter
import app.tellev.core.provider.KoboldAdapter
import app.tellev.core.provider.KoboldCppAdapter
import app.tellev.core.provider.LlamaCppAdapter
import app.tellev.core.provider.NovelAiAdapter
import app.tellev.core.provider.NovelAiImageAdapter
import app.tellev.core.provider.OllamaAdapter
import app.tellev.core.provider.OpenAiCompatibleAdapter
import app.tellev.core.provider.OpenAiImageAdapter
import app.tellev.core.provider.OpenAiSpeechAdapter
import app.tellev.core.provider.OpenRouterAdapter
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.StableDiffusionAdapter
import app.tellev.core.provider.TextGenAdapter
import app.tellev.core.security.AndroidKeystoreSecretStore
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.AppPreferences
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDataStore
import app.tellev.core.storage.StDirectoryLayout
import app.tellev.core.tts.IndexTtsClient
import app.tellev.core.tts.TtsAudioPlayer
import app.tellev.core.tts.TtsCache
import app.tellev.core.tts.TtsRuntime
import app.tellev.core.tts.TtsSettingsStore
import app.tellev.core.update.UpdateChecker
import app.tellev.ui.theme.parseThemeAccent
import app.tellev.ui.theme.parseThemeMode
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class TellevGraph private constructor(
    val dataStore: StDataStore,
    val providerRegistry: ProviderRegistry,
    val secretStore: SecretStore,
    val promptEngine: PromptEngine,
    val macroEngine: MacroEngine,
    val extensionHost: ExtensionHost,
    val permissionManager: ExtensionPermissionManager,
    val apiRouter: VirtualApiRouter,
    val extensionSettingsStore: ExtensionSettingsStore,
    val appPreferences: AppPreferences,
    val updateChecker: UpdateChecker,
    val liveChatState: LiveChatStateBridge,
    val pluginHub: PluginHub,
    val pluginManager: PluginManager,
    val sharedMediaSettingsStore: MediaGenSettingsStore,
    val sharedMediaRunner: MediaGenerationRunner,
    val sharedMemoryService: MemoryService,
    val pluginPageRequests: MutableSharedFlow<Triple<String, String, JsonObject>>,
    val ttsCache: TtsCache,
) {
    internal val releases = app.tellev.feature.plugins.ReleaseOffers()
    val importedCardSignal = MutableStateFlow(0L)

    /**
     * 剧情分支状态修订号（2026-12-27）：分支创建 / 生成落盘 / 合并 / 撤销 / 删除时递增。
     * 正文聊天页据此重读分支清单——未合并分支的常驻横幅与「聊天暂不注入正文」提示靠它
     * 在后台生成完成后也能刷新（不依赖进出微信层）。
     */
    val wechatBranchRevision = MutableStateFlow(0L)

    /**
     * 微信 → 正文的外部输入预填（设计纪要 §6 / §9 偶遇与「去现场」）：微信侧生成完开场
     * 文本写进来，TellevRoot 关微信覆盖层并切到聊天 tab，ChatScreen 收流写进输入框后
     * 置 null（用户可改可发）。单值即可——同时只会有一场偶遇。
     */
    val wechatEncounterOpening = MutableStateFlow<String?>(null)

    /**
     * Media-gen settings saved from the settings screen (the only emitter — runner-side
     * cursor/preset writes go straight to the store and don't emit). The chat ViewModel
     * collects it to rescan the latest floor when the generation gate flips (master switch
     * on, image↔video), healing a floor finalized under the wrong mode.
     */
    val mediaSettingsChanges = MutableSharedFlow<MediaGenSettings>(extraBufferCapacity = 1)

    // WeChat phone module: settings store, per-session document store, and the
    // comms engine (built lazily since it owns its own MediaGenerationRunner).
    val wechatSettingsStore by lazy { WechatSettingsStore(extensionSettingsStore) }
    val wechatStore by lazy { WechatStore(dataStore.layout) }
    internal val gallery by lazy {
        app.tellev.core.plugin.capabilities.Gallery(pluginHub, dataStore, wechatStore) { liveChatState.current().session }
    }
    val wechatStoryBridge by lazy {
        WechatStoryBridge(
            wechatStore,
            wechatSettingsStore,
            stDataStore = dataStore,
            enabled = {
                appPreferences.wechatEnabled && app.tellev.core.plugin.capabilities.canShareWechatStory(pluginHub)
            },
        )
    }
    val wechatComms by lazy {
        WechatComms(
            dataStore = dataStore,
            providerRegistry = providerRegistry,
            secretStore = secretStore,
            settingsStore = wechatSettingsStore,
            store = wechatStore,
            mediaRunner = MediaGenerationRunner(
                dataStore,
                providerRegistry,
                secretStore,
                MediaGenSettingsStore(extensionSettingsStore),
                AndroidMediaPosterExtractor,
            ),
            mediaSettingsStore = MediaGenSettingsStore(extensionSettingsStore),
            promptEngine = promptEngine,
            enabled = { appPreferences.wechatEnabled },
        )
    }

    /**
     * TTS 语音（本地 IndexTTS-2.5，OpenAI 兼容音频接口）：设置存储、客户端、落盘缓存与
     * 单例播放器。runtime 第一次被设置页 / 微信语音入口读取时在后台载入设置。
     */
    val ttsSettingsStore by lazy { TtsSettingsStore(extensionSettingsStore, secretStore) }
    val ttsRuntime by lazy {
        TtsRuntime(
            store = ttsSettingsStore,
            client = IndexTtsClient(
                OkHttpClient.Builder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .readTimeout(130, TimeUnit.SECONDS)
                    .callTimeout(150, TimeUnit.SECONDS)
                    .addInterceptor(
                        app.tellev.core.provider.ProviderCallLog.interceptorFor(
                            app.tellev.core.provider.ProviderCallLog.Kind.TTS,
                        ),
                    )
                    .build(),
            ),
            cache = ttsCache,
            hub = pluginHub,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
    }
    val ttsPlayer by lazy { TtsAudioPlayer() }

    /**
     * 「使用微信」总开关的运行时镜像（同 themeModeFlow 的模式）：设置页开关写
     * [setWechatEnabled]，微信 ViewModel 与微信页面收集它即时生效。
     */
    val wechatEnabledFlow = MutableStateFlow(appPreferences.wechatEnabled)

    /** Persist the WeChat master switch and push it to every reader. */
    fun setWechatEnabled(value: Boolean) {
        appPreferences.wechatEnabled = value
        wechatEnabledFlow.value = value
    }

    /**
     * Current theme preference, mirrored into a StateFlow so MainActivity
     * can recompose TellevTheme without reaching into SettingsViewModel.
     * Seeded from AppPreferences and updated by SettingsViewModel.setThemeMode.
     */
    val themeModeFlow = MutableStateFlow(parseThemeMode(appPreferences.themeModeName))

    /**
     * Current accent palette preference, mirrored the same way as
     * [themeModeFlow] and updated by SettingsViewModel.setThemeAccent.
     */
    val themeAccentFlow = MutableStateFlow(parseThemeAccent(appPreferences.themeAccentName))

    /**
     * Chat bubble opacity preference, mirrored the same way as
     * [themeModeFlow] and updated by SettingsViewModel.setChatBubbleAlpha
     * so ChatScreen recomposes without reaching into SettingsViewModel.
     */
    val chatBubbleAlphaFlow = MutableStateFlow(appPreferences.chatBubbleAlpha)
    val interfaceStyleFlow = MutableStateFlow(app.tellev.ui.theme.parseInterfaceStyle(appPreferences.interfaceStyleName))
    val chatFontSizeSpFlow = MutableStateFlow(appPreferences.chatFontSizeSp)
    val chatImmersiveFlow = MutableStateFlow(appPreferences.chatImmersive)

    /**
     * 沉浸模式里双击退出（手动唤出三栏）的钉住态，仅内存不落盘：双击退出后切页 /
     * 退出会话再进，三栏不会被滚动重新收起；双击再收起时清掉。双击本身还会经
     * [setChatImmersive] 把结果写穿到 [chatImmersiveFlow]（落盘）；滚到底部的
     * 「临时恢复显示」两者都不写，仍是纯临时的。
     */
    val chatBarsPinnedFlow = MutableStateFlow(false)

    /**
     * 聊天页选角网格的布局/排序/置顶（长按底栏「聊天」弹出的快捷设置）：
     * 同样是 AppPreferences 的运行时镜像，选角页与设置 sheet 各收集一份，
     * 改动即时生效。
     */
    val chatPickerColumnsFlow = MutableStateFlow(appPreferences.chatPickerColumns)
    val chatPickerSortFlow = MutableStateFlow(app.tellev.feature.chat.parseChatPickerSort(appPreferences.chatPickerSortName))
    val chatPickerPinnedFlow = MutableStateFlow(appPreferences.chatPickerPinnedIds)

    /**
     * 双击三栏 = 沉浸模式开关本身（聊天页把这次双击写穿到外观设置，见 ChatScreen）：
     * 落盘 + 更新 app 级流，设置页开关与下次启动的初始布局都跟着这次双击走。
     * 滚到底部的「临时恢复显示」不走这里，不落盘。
     */
    fun setChatImmersive(enabled: Boolean) {
        appPreferences.chatImmersive = enabled
        chatImmersiveFlow.value = enabled
    }

    /** Persist the picker layout (any omitted dimension keeps its current value). */
    fun setChatPickerLayout(
        columns: Int = chatPickerColumnsFlow.value,
        sort: app.tellev.feature.chat.ChatPickerSort = chatPickerSortFlow.value,
    ) {
        appPreferences.chatPickerColumns = columns
        appPreferences.chatPickerSortName = sort.name
        chatPickerColumnsFlow.value = columns
        chatPickerSortFlow.value = sort
    }

    /** Persist the pinned character ids shown first on the picker grid. */
    fun setChatPickerPinned(ids: Set<String>) {
        appPreferences.chatPickerPinnedIds = ids
        chatPickerPinnedFlow.value = ids
    }

    /**
     * Persist updated compat-module settings and push them to every
     * loaded extension WebView and to the [PromptEngine] so the change
     * takes effect immediately without an extension reload.
     *
     * Callers should call this from a coroutine scope (the methods are
     * suspend).
     */
    suspend fun applyEjsTemplateSettings(settings: EjsTemplateSettings) {
        extensionSettingsStore.compat.save(ejs = settings)
    }

    companion object {
        fun create(context: Context): TellevGraph {
            app.tellev.feature.chat.MessageRenderProcess.configure(context)
            val root = context.filesDir.toPath().resolve("st-data")
            val layout = StDirectoryLayout.fromRoot(root)

            val macroEngine = DefaultMacroEngine()
            var pluginHubRef: PluginHub? = null
            val templatePlugins = app.tellev.core.plugin.builtin.TemplateCompatPlugins(
                app.tellev.core.prompt.WebViewTemplateEvaluator(context),
            ) { pluginHubRef }
            val rawPromptEngine = DefaultPromptEngine(
                macroEngine,
                app.tellev.core.prompt.DefaultPromptTemplateProcessor(
                    javascriptEvaluator = templatePlugins,
                    pluginEnabled = { templatePlugins.ejsEnabled() },
                ),
            )
            val liveChatState = LiveChatStateBridge()
            val promptEngine: PromptEngine = PluginAwarePromptEngine(
                delegate = rawPromptEngine,
                sessionIdProvider = { liveChatState.current().session?.id },
                hubProvider = { pluginHubRef },
            )
            // One shared client for every provider HTTP call (chat streaming,
            // image generation, TTS, translation) with uniform 5-minute
            // timeouts: reasoning models can stay silent between SSE bytes
            // for minutes, and OkHttp's default 10s read timeout kills those
            // streams mid-generation.
            // ProviderCallLog 落盘路径：filesDir/logs/provider-log.txt（512KB 自动截断）；
            // 最近 50 条完整日志持久化到 filesDir/logs/run-log.json，重启后仍可查看。
            // 偏好只存"记录请求/回复全文"开关；正文随日志存本地，开关关闭时不采集。
            app.tellev.core.provider.ProviderCallLog.install(
                File(context.filesDir, "logs/provider-log.txt"),
                context.getSharedPreferences("provider-log", Context.MODE_PRIVATE),
                File(context.filesDir, "logs/run-log.json"),
            )
            fun providerHttp(kind: app.tellev.core.provider.ProviderCallLog.Kind? = null): OkHttpClient {
                val builder = OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.MINUTES)
                    .writeTimeout(5, TimeUnit.MINUTES)
                    .readTimeout(5, TimeUnit.MINUTES)
                    .callTimeout(0, TimeUnit.MILLISECONDS)
                // 运行日志按类型挂拦截器：对话/文本模型 API、ComfyUI、TTS。
                // 其余媒体请求（SD、NAI 图、OpenAI 图/语音、谷歌翻译）不上拦截器。
                if (kind != null) builder.addInterceptor(app.tellev.core.provider.ProviderCallLog.interceptorFor(kind))
                return builder.build()
            }
            val providerClient = providerHttp(app.tellev.core.provider.ProviderCallLog.Kind.API)
            val mediaClient = providerHttp(null)
            val comfyClient = providerHttp(app.tellev.core.provider.ProviderCallLog.Kind.COMFYUI)

            // 视觉附件以文件形式存于数据根下，适配器在构建请求时读回并编码为 base64。
            // 与删除侧的校验对齐：只允许读取 user/images 下的聊天图片。
            val resolveAttachmentBytes: (app.tellev.core.model.Attachment) -> ByteArray? = { attachment ->
                val relative = attachment.relativePath
                if (relative.isBlank()) {
                    null
                } else {
                    val resolved = layout.root.resolve(relative).normalize()
                    if (resolved.startsWith(layout.userImages) && java.nio.file.Files.isRegularFile(resolved)) {
                        runCatching { java.nio.file.Files.readAllBytes(resolved) }.getOrNull()
                    } else {
                        null
                    }
                }
            }

            val providerRegistry = ProviderRegistry(
                adapters = listOf(
                    OpenAiCompatibleAdapter(client = providerClient, resolveAttachmentBytes = resolveAttachmentBytes),
                    OpenAiCompatibleAdapter(
                        client = providerClient,
                        resolveAttachmentBytes = resolveAttachmentBytes,
                        providerId = ProviderCatalog.DEEPSEEK,
                        providerDisplayName = "DeepSeek",
                        defaultModel = "deepseek-v4-flash",
                        modelsPath = "/models",
                        chatCompletionsPath = "/chat/completions",
                    ),
                    OpenAiCompatibleAdapter(
                        client = providerClient,
                        resolveAttachmentBytes = resolveAttachmentBytes,
                        providerId = ProviderCatalog.TELLEVCLICK,
                        providerDisplayName = "tellevclick",
                        modelsPath = "/models",
                        chatCompletionsPath = "/chat/completions",
                    ),
                    OpenAiCompatibleAdapter(
                        client = providerClient,
                        resolveAttachmentBytes = resolveAttachmentBytes,
                        providerId = ProviderCatalog.VOLCENGINE_CODING_PLAN,
                        providerDisplayName = "火山引擎 Coding Plan",
                        modelsPath = "/models",
                        chatCompletionsPath = "/chat/completions",
                        supportsModelListing = false,
                    ),
                    AnthropicAdapter(client = providerClient, resolveAttachmentBytes = resolveAttachmentBytes),
                    GeminiAdapter(client = providerClient, resolveAttachmentBytes = resolveAttachmentBytes),
                    OpenRouterAdapter(client = providerClient, resolveAttachmentBytes = resolveAttachmentBytes),
                    OllamaAdapter(client = providerClient),
                    KoboldAdapter(client = providerClient),
                    KoboldCppAdapter(client = providerClient),
                    NovelAiAdapter(client = providerClient),
                    TextGenAdapter(client = providerClient),
                    AzureAdapter(client = providerClient),
                    HordeAdapter(client = providerClient),
                    LlamaCppAdapter(client = providerClient),
                    // 媒体与辅助类适配器：除 ComfyUI 外请求不进运行日志（见 providerHttp 的注释）。
                    StableDiffusionAdapter(client = mediaClient),
                    ComfyUiAdapter(client = comfyClient),
                    NovelAiImageAdapter(client = mediaClient),
                    OpenAiImageAdapter(client = mediaClient),
                    OpenAiSpeechAdapter(client = mediaClient),
                    GoogleTranslateAdapter(client = mediaClient),
                ),
            )

            val dataStore = FileStDataStore(layout, onCharacterChatsDeleted = { ids ->
                pluginHubRef?.postSessionsDeleted(ids)
            })
            val secretStore = AndroidKeystoreSecretStore(context)

            // Update checker: short timeouts so a dead mirror is abandoned
            // quickly before falling back to the next one.
            val appPreferences = AppPreferences(context)
            val updateChecker = UpdateChecker(
                OkHttpClient.Builder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build(),
            )

            // ── Extension layer assembly ───────────────────────────────
            // The WebView JS extension host, virtual API router, settings
            // store, and permission manager were previously dead code:
            // constructed nowhere and unreachable from the UI.  Wire them
            // up here so the 酒馆助手 compatibility layer is actually live.
            // 扩展作用域的兜底处理器：脚本侧任意未捕获失败只记录，不再击穿进程。
            val extensionScope = CoroutineScope(
                SupervisorJob() + Dispatchers.Default +
                    CoroutineExceptionHandler { _, failure ->
                        android.util.Log.w("tellev-ext", "Uncaught failure in extension scope", failure)
                    },
            )
            val extensionSettingsStore = ExtensionSettingsStore(layout.extensions)
            val permissionManager = ExtensionPermissionManager(
                persistenceDir = layout.extensions.resolve("_permissions"),
            )
            val apiRouter = VirtualApiRouter(dataStore, providerRegistry, secretStore, extensionSettingsStore,
                hubProvider = { pluginHubRef },
                onMessagesCommitted = { id, before, after -> pluginHubRef?.postMessageChanges(id, before, after) },
            )
            val variableStore = VariableStore(
                scope = extensionScope,
                settingsStore = extensionSettingsStore,
                settingsKey = WebViewJsExtensionHost.TAVERN_HELPER_VARS_KEY,
            )
            (macroEngine as? DefaultMacroEngine)?.variableStore = variableStore
            val rawExtensionHost = WebViewJsExtensionHost(
                context = context,
                scope = extensionScope,
                apiRouter = apiRouter,
                settingsStore = extensionSettingsStore,
                permissionManager = permissionManager,
                macroEngine = macroEngine,
                variableStore = variableStore,
            )
            extensionSettingsStore.compat.onApplied = { settings ->
                rawPromptEngine.updateEjsSettings(settings.ejs)
                rawExtensionHost.updateCompatModuleSettings(settings.ejs, settings.helper)
            }
            // Load persisted extension runtime state even when the user only
            // uses native prompt templates and never loads a JavaScript module.
            // Previously global variables were loaded lazily by the WebView
            // host, so {{getglobalvar::...}} started empty in that scenario.
            extensionScope.launch {
                variableStore.initialize()
                permissionManager.load()
            }

            // Load persisted EJS template settings so the prompt engine
            // respects the user's configuration from the first build call.
            extensionScope.launch {
                extensionSettingsStore.compat.snapshot()
            }

            // ── Tellev Next-Gen Plugin Platform (Everything is a Plugin) ──
            val sharedMediaSettingsStore = MediaGenSettingsStore(extensionSettingsStore, secretStore)
            val sharedMediaRunner = MediaGenerationRunner(
                dataStore = dataStore,
                providerRegistry = providerRegistry,
                secretStore = secretStore,
                settingsStore = sharedMediaSettingsStore,
                posterExtractor = AndroidMediaPosterExtractor,
            )
            val pluginPageRequests = MutableSharedFlow<Triple<String, String, JsonObject>>(extraBufferCapacity = 8)

            val pluginsRoot = layout.root.resolve("plugins")
            val pluginPermissions = PluginPermissionStore(pluginsRoot.resolve("_state"))
            val pluginProfiles = PluginProfileStore(pluginsRoot.resolve("_state"))
            val pluginStorage = PluginStorageManager(pluginsRoot.resolve("_data"), pluginPermissions)
            val pluginResources = PluginResourceRegistry(pluginsRoot.resolve("_resources"), pluginPermissions)
            val pluginHub = PluginHub(
                permissionStore = pluginPermissions,
                profileStore = pluginProfiles,
                storageManager = pluginStorage,
                resourceRegistry = pluginResources,
                rootScope = extensionScope,
            )
            pluginHubRef = pluginHub
            val extensionHost = app.tellev.core.plugin.builtin.StCompatPlugins(
                rawExtensionHost, pluginHub, extensionScope,
            )
            val sharedMemoryService = MemoryService(dataStore, providerRegistry, secretStore, pluginHub)

            lateinit var pluginManager: PluginManager
            val pluginInstaller = PluginPackageInstaller(
                installedRoot = pluginsRoot.resolve("installed"),
                stagingRoot = pluginsRoot.resolve("_staging"),
                permissionStore = pluginPermissions,
                storageManager = pluginStorage,
                officialPluginIdsProvider = { pluginManager.officialPluginIds() },
            )
            pluginManager = PluginManager(
                hub = pluginHub,
                installer = pluginInstaller,
                jsRuntimeFactory = QuickJsPluginRuntimeFactory(),
                uiNavigator = PluginUiNavigator { pid, page, params ->
                    pluginPageRequests.tryEmit(Triple(pid, page, params))
                },
                logger = { level, pid, msg ->
                    when (level) {
                        "error" -> android.util.Log.e("tellev-plugin", "[$pid] $msg")
                        "warn" -> android.util.Log.w("tellev-plugin", "[$pid] $msg")
                        else -> android.util.Log.i("tellev-plugin", "[$pid] $msg")
                    }
                },
            )

            // One-time: fold the legacy single-workflow ComfyUI image config into the default
            // media preset (the ComfyUI settings tab is now backed by media presets).
            extensionScope.launch {
                runCatching {
                    migrateLegacyComfyImageConfig(
                        secretStore,
                        sharedMediaSettingsStore,
                    )
                }
            }

            val graph = TellevGraph(
                ttsCache = TtsCache(File(context.cacheDir, "tts-cache")),
                dataStore = dataStore,
                providerRegistry = providerRegistry,
                secretStore = secretStore,
                promptEngine = promptEngine,
                macroEngine = macroEngine,
                extensionHost = extensionHost,
                permissionManager = permissionManager,
                apiRouter = apiRouter,
                extensionSettingsStore = extensionSettingsStore,
                appPreferences = appPreferences,
                updateChecker = updateChecker,
                liveChatState = liveChatState,
                pluginHub = pluginHub,
                pluginManager = pluginManager,
                sharedMediaSettingsStore = sharedMediaSettingsStore,
                sharedMediaRunner = sharedMediaRunner,
                sharedMemoryService = sharedMemoryService,
                pluginPageRequests = pluginPageRequests,
            )

            OfficialBuiltinPlugins.registerAll(
                manager = pluginManager,
                dataStore = dataStore,
                secretStore = secretStore,
                providerRegistry = providerRegistry,
                rawPromptEngine = rawPromptEngine,
                extensionSettingsStore = extensionSettingsStore,
                variableStore = variableStore,
                liveChatState = liveChatState,
                sharedMediaRunner = sharedMediaRunner,
                sharedMediaSettingsStore = sharedMediaSettingsStore,
                memoryService = sharedMemoryService,
                wechatStore = graph.wechatStore,
                phoneClient = graph::phoneFor,
                phoneEnabled = { graph.wechatEnabledFlow.value },
                themeStateProvider = { graph.themeModeFlow.value.name to graph.themeAccentFlow.value.name },
            )

            pluginManager.registerBuiltinNative(app.tellev.feature.settings.settingsPlugin(graph))
            app.tellev.feature.settings.registerSettingsCapabilities(graph, context.applicationContext)
            app.tellev.core.plugin.capabilities.registerLibraryCapabilities(graph, context.applicationContext)
            app.tellev.core.plugin.capabilities.registerSocialCapabilities(graph)
            app.tellev.feature.extensions.registerExtensionCapabilities(graph, context.applicationContext)
            app.tellev.core.plugin.capabilities.registerGallery(graph)
            app.tellev.feature.plugins.registerBusinessPages(
                graph, app.tellev.core.i18n.AppLocale.wrap(context.applicationContext),
            )
            app.tellev.core.plugin.capabilities.registerAudioCapabilities(graph, extensionScope)
            app.tellev.core.plugin.capabilities.NetworkCapability().register(pluginHub)
            app.tellev.core.plugin.capabilities.registerCompatCapability(pluginHub, context.applicationContext)
            templatePlugins.register(pluginManager)
            extensionHost.register(pluginManager)

            extensionScope.launch {
                runCatching {
                    pluginManager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(pluginManager))
                }.onFailure { err ->
                    android.util.Log.e("tellev-plugin", "Plugin platform bootstrap failed", err)
                    pluginProfiles.recordBootFailure(err.message ?: "插件平台启动异常")
                    pluginManager.enterRecoveryMode("插件平台启动异常：${err.message}")
                }.also {
                    pluginManager.permissionReview.finish()
                }
            }

            return graph
        }
    }
}
