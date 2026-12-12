package app.tellev

import android.content.Context
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.extension.ExtensionPermissionManager
import app.tellev.core.extension.VirtualApiRouter
import app.tellev.core.extension.VariableStore
import app.tellev.core.extension.EjsTemplateSettings
import app.tellev.core.extension.TavernHelperSettings
import app.tellev.core.extension.WebViewJsExtensionHost
import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.media.migrateLegacyComfyImageConfig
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
) {
    val importedCardSignal = MutableStateFlow(0L)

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
    val wechatStoryBridge by lazy {
        WechatStoryBridge(
            wechatStore,
            wechatSettingsStore,
            enabled = { appPreferences.wechatEnabled },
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
                MediaGenSettingsStore(extensionSettingsStore, secretStore),
                AndroidMediaPosterExtractor,
            ),
            mediaSettingsStore = MediaGenSettingsStore(extensionSettingsStore, secretStore),
            enabled = { appPreferences.wechatEnabled },
        )
    }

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
     * Persist updated compat-module settings and push them to every
     * loaded extension WebView and to the [PromptEngine] so the change
     * takes effect immediately without an extension reload.
     *
     * Callers should call this from a coroutine scope (the methods are
     * suspend).
     */
    suspend fun applyEjsTemplateSettings(settings: EjsTemplateSettings) {
        extensionSettingsStore.saveEjsTemplateSettings(settings)
        (promptEngine as? DefaultPromptEngine)?.updateEjsSettings(settings)
        extensionHost.updateCompatModuleSettings(
            ejsSettings = settings,
            tavernHelperSettings = extensionSettingsStore.readTavernHelperSettings(),
        )
    }

    suspend fun applyTavernHelperSettings(settings: TavernHelperSettings) {
        extensionSettingsStore.saveTavernHelperSettings(settings)
        extensionHost.updateCompatModuleSettings(
            ejsSettings = extensionSettingsStore.readEjsTemplateSettings(),
            tavernHelperSettings = settings,
        )
    }
    companion object {
        fun create(context: Context): TellevGraph {
            app.tellev.feature.chat.MessageRenderProcess.configure(context)
            val root = context.filesDir.toPath().resolve("st-data")
            val layout = StDirectoryLayout.fromRoot(root)

            val macroEngine = DefaultMacroEngine()
            val templateEvaluator = app.tellev.core.prompt.WebViewTemplateEvaluator(context)
            val promptEngine = DefaultPromptEngine(macroEngine,
                app.tellev.core.prompt.DefaultPromptTemplateProcessor(javascriptEvaluator = templateEvaluator))
            // One shared client for every provider HTTP call (chat streaming,
            // image generation, TTS, translation) with uniform 5-minute
            // timeouts: reasoning models can stay silent between SSE bytes
            // for minutes, and OkHttp's default 10s read timeout kills those
            // streams mid-generation.
            // ProviderCallLog 落盘路径：filesDir/logs/provider-log.txt（512KB 自动截断）。
            // 偏好只存"记录请求/回复全文"开关；正文本身仅驻内存，不落盘。
            app.tellev.core.provider.ProviderCallLog.install(
                File(context.filesDir, "logs/provider-log.txt"),
                context.getSharedPreferences("provider-log", Context.MODE_PRIVATE),
            )
            fun providerHttp(logged: Boolean): OkHttpClient {
                val builder = OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.MINUTES)
                    .writeTimeout(5, TimeUnit.MINUTES)
                    .readTimeout(5, TimeUnit.MINUTES)
                    .callTimeout(0, TimeUnit.MILLISECONDS)
                // 运行日志只记录对话/文本模型调用（logcat tag tellev-provider + 内存环形缓冲）；
                // 图片/视频/语音/翻译等媒体请求走同一个超时配置但不上拦截器，
                // ComfyUI 之类的轮询和取图不会把运行日志刷满。
                if (logged) builder.addInterceptor(app.tellev.core.provider.ProviderCallLog.interceptor)
                return builder.build()
            }
            val providerClient = providerHttp(logged = true)
            val mediaClient = providerHttp(logged = false)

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
                    // 媒体与辅助类适配器：请求不进运行日志（见 providerHttp 的注释）。
                    StableDiffusionAdapter(client = mediaClient),
                    ComfyUiAdapter(client = mediaClient),
                    NovelAiImageAdapter(client = mediaClient),
                    OpenAiImageAdapter(client = mediaClient),
                    OpenAiSpeechAdapter(client = mediaClient),
                    GoogleTranslateAdapter(client = mediaClient),
                ),
            )

            val dataStore = FileStDataStore(layout)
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
            val apiRouter = VirtualApiRouter(dataStore, providerRegistry, secretStore, extensionSettingsStore)
            val variableStore = VariableStore(
                scope = extensionScope,
                settingsStore = extensionSettingsStore,
                settingsKey = WebViewJsExtensionHost.TAVERN_HELPER_VARS_KEY,
            )
            (macroEngine as? DefaultMacroEngine)?.variableStore = variableStore
            val extensionHost = WebViewJsExtensionHost(
                context = context,
                scope = extensionScope,
                apiRouter = apiRouter,
                settingsStore = extensionSettingsStore,
                permissionManager = permissionManager,
                macroEngine = macroEngine,
                variableStore = variableStore,
            )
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
                val ejsSettings = extensionSettingsStore.readEjsTemplateSettings()
                (promptEngine as? DefaultPromptEngine)?.updateEjsSettings(ejsSettings)
            }

            // One-time: fold the legacy single-workflow ComfyUI image config into the default
            // media preset (the ComfyUI settings tab is now backed by media presets).
            extensionScope.launch {
                runCatching {
                    migrateLegacyComfyImageConfig(
                        secretStore,
                        MediaGenSettingsStore(extensionSettingsStore, secretStore),
                    )
                }
            }

            return TellevGraph(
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
            )
        }
    }
}
