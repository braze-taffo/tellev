package app.tellev.core.plugin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.InputStream
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * 过渡期内置官方原生插件接口（与第三方 JS 插件共享同一 PluginManifest、PluginHub、权限与生命周期）。
 * 不存在官方私有业务通道；所有官方能力同样注册在 PluginHub，可随时被禁用或被第三方 JS 插件替换。
 */
interface BuiltinNativePlugin {
    val manifest: PluginManifest
    suspend fun activate(hub: PluginHub)
    suspend fun deactivate(hub: PluginHub) {}
}

/**
 * Tellev 插件生命周期编排与故障隔离总控器。
 *
 * 职责：
 * - 统一管理内置官方插件（原生过渡层 + 内置 JS 插件）与本地安装的第三方 JS 插件
 * - 启动时按当前活跃 Profile 激活启用插件，自动校验依赖与环路
 * - 启停、热重载、安装、卸载、Profile 切换、恢复默认配置
 * - 故障隔离：单个插件初始化失败不会击穿宿主；若全部插件关闭或 `app.home` 缺失/失败则进入原生故障恢复模式
 */
class PluginManager(
    val hub: PluginHub,
    val installer: PluginPackageInstaller,
    private val jsRuntimeFactory: PluginJsRuntimeFactory,
    val permissionReview: PluginGrantReview = PluginGrantReview(),
    private val uiNavigator: PluginUiNavigator = PluginUiNavigator { _, _, _ -> },
    private val logger: (level: String, pluginId: String, message: String) -> Unit = { _, _, _ -> },
) {
    private data class RegisteredPlugin(
        val manifest: PluginManifest,
        val sourceType: PluginSourceType,
        val nativePlugin: BuiltinNativePlugin? = null,
        val installDir: Path? = null,
        @Volatile var jsInstance: PluginJsInstance? = null,
        @Volatile var state: PluginState = PluginState.INSTALLED,
        @Volatile var lastError: String? = null,
        @Volatile var loadDurationMs: Long = 0L,
        val lifecycle: Mutex = Mutex(),
    )

    private val mutex = Mutex()
    private val registry = ConcurrentHashMap<String, RegisteredPlugin>()
    private val visiblePages = ConcurrentHashMap<String, Int>()

    private val _plugins = MutableStateFlow<List<PluginStatusSnapshot>>(emptyList())
    val plugins: StateFlow<List<PluginStatusSnapshot>> = _plugins.asStateFlow()

    private val _recoveryRequired = MutableStateFlow(false)
    val recoveryRequired: StateFlow<Boolean> = _recoveryRequired.asStateFlow()

    private val _recoveryReason = MutableStateFlow<String?>(null)
    val recoveryReason: StateFlow<String?> = _recoveryReason.asStateFlow()

    init {
        hub.nativeCheck = { id -> registry[id]?.sourceType == PluginSourceType.BUILTIN_NATIVE }
        hub.activation.loading = { id -> registry[id]?.state == PluginState.LOADED }
        hub.enabledCheck = { id ->
            isPluginEnabled(id) && when (registry[id]?.state) {
                PluginState.ENABLED, PluginState.LOADED, PluginState.RUNNING, PluginState.UI_VISIBLE -> true
                else -> false
            }
        }
        hub.onEnsurePluginActivated = { pid ->
            ensureActivated(pid)
        }
        hub.permissionStore.addChangeListener { _, perm, _ ->
            if (perm == PluginPermission.SERVICE_REPLACE || perm == PluginPermission.UI_REGISTER) {
                evaluateRecoveryConditionLocked()
                publishSnapshotsLocked()
            }
        }
    }

    @Volatile
    private var officialDefaultProfile: PluginProfile = PluginProfile(
        id = PersistedProfileState.DEFAULT_PROFILE_ID,
        name = "标准酒馆",
        description = "Tellev 官方默认插件组合",
        builtIn = true,
    )

    fun registerBuiltinNative(plugin: BuiltinNativePlugin) {
        val manifest = plugin.manifest.withServiceDeclarations()
        hub.registerManifest(manifest)
        // 注意：此处不提前写入权限文件，避免在 bootstrap() 加载磁盘 permissions.json 之前覆盖已持久化的第三方授权！
        registry[manifest.id] = RegisteredPlugin(
            manifest = manifest,
            sourceType = PluginSourceType.BUILTIN_NATIVE,
            nativePlugin = plugin,
            state = PluginState.INSTALLED,
        )
    }

    fun officialPluginIds(): Set<String> =
        registry.values.filter { it.manifest.official }.map { it.manifest.id }.toSet()

    /**
     * 启动插件平台：
     * 1. 加载磁盘权限（绝对先于任何初始化写入）、初始化内置插件默认权限、扫描第三方已安装插件、加载 Profile。
     * 2. 若上次连续启动崩溃，直接进入原生恢复模式。
     * 3. 按当前 Profile 启用列表应用插件：EAGER / BACKGROUND_EVENTS 立即激活，ON_DEMAND 第三方 JS 插件仅登记轻量占位，真正按需创建 QuickJS 运行环境。
     */
    suspend fun bootstrap(defaultProfile: PluginProfile) = mutex.withLock {
        officialDefaultProfile = defaultProfile
        hub.permissionStore.load()
        val persistedState = hub.profileStore.load(defaultProfile)
        val enabled = hub.profileStore.activeProfile().enabledPlugins
        val proposals = registry.values.map { it.manifest }.filter {
            it.id in enabled && it.id in defaultProfile.enabledPlugins
        }.mapNotNull { manifest ->
            val requested = hub.permissionStore.unreviewed(manifest)
            if (requested.isEmpty()) null else GrantProposal(manifest, requested)
        }.sortedBy { it.manifest.id }
        val selected = if (persistedState.recoveryModeRequested) emptyMap() else permissionReview.decide(proposals)
        hub.permissionStore.initializeAll(registry.values.map { it.manifest }, selected)

        // 扫描已安装的第三方 JS 插件
        for ((manifest, dir) in installer.scanInstalled()) {
            hub.registerManifest(manifest)
            hub.permissionStore.ensureInitialized(manifest)
            registry[manifest.id] = RegisteredPlugin(
                manifest = manifest,
                sourceType = PluginSourceType.THIRD_PARTY_JS,
                installDir = dir,
                state = PluginState.INSTALLED,
            )
        }

        if (persistedState.recoveryModeRequested) {
            _recoveryRequired.value = true
            _recoveryReason.value = persistedState.lastBootError ?: "检测到手动或异常触发的恢复模式"
            publishSnapshotsLocked()
            return@withLock
        }

        val active = hub.profileStore.activeProfile()
        applyProfileLocked(active)
        evaluateRecoveryConditionLocked()
        if (!_recoveryRequired.value) {
            hub.profileStore.markBootSuccess()
        }
        publishSnapshotsLocked()
    }

    /**
     * 本地安装第三方插件包（ZIP / `.tvplugin`），无需重新编译 APK。
     */
    suspend fun installZip(zipStream: InputStream, autoEnable: Boolean = false): PluginInstallResult = mutex.withLock {
        val result = installer.installFromZip(zipStream)
        registerInstalledResultLocked(result, autoEnable)
        result
    }

    internal suspend fun installMarket(item: MarketPlugin, bytes: ByteArray): PluginInstallResult = mutex.withLock {
        item.verify(bytes)
        val result = installer.installFromZip(bytes.inputStream(), item)
        registerInstalledResultLocked(result, autoEnable = true)
        result
    }

    suspend fun installDirectory(sourceDir: Path, autoEnable: Boolean = false): PluginInstallResult = mutex.withLock {
        val result = installer.installFromDirectory(sourceDir)
        registerInstalledResultLocked(result, autoEnable)
        result
    }

    internal suspend fun installFromMarket(
        item: MarketPlugin,
        bytes: ByteArray,
        confirm: suspend (PluginApplication) -> Boolean,
    ): PluginInstallResult? {
        item.verify(bytes)
        return installAndApply(bytes.inputStream(), item, confirm)
    }

    internal suspend fun installAndApply(
        input: InputStream,
        market: MarketPlugin? = null,
        confirm: suspend (PluginApplication) -> Boolean,
    ): PluginInstallResult? = installer.prepareZip(input, market).use { prepared ->
        val request = applicationFor(prepared.manifest)
        // Never hold the lifecycle mutex across a user decision.
        if (!confirm(request)) return null
        mutex.withLock {
            checkCurrent(request)
            withContext(NonCancellable) {
                val result = prepared.commit()
                registerInstalledResultLocked(result, autoEnable = true, application = request)
                result
            }
        }
    }

    /** The same consent flow repairs plugins installed before automatic application existed. */
    internal suspend fun applyInstalled(
        id: String,
        confirm: suspend (PluginApplication) -> Boolean,
    ): Boolean {
        val entry = registry[id] ?: throw PluginException("PLUGIN_NOT_FOUND", id)
        require(entry.sourceType == PluginSourceType.THIRD_PARTY_JS)
        val request = applicationFor(entry.manifest)
        if (!confirm(request)) return false
        mutex.withLock {
            checkCurrent(request)
            check(registry[id] === entry)
            withContext(NonCancellable) {
                applyReviewedLocked(entry, request)
            }
        }
        return true
    }

    private fun applicationFor(manifest: PluginManifest) =
        PluginApplication.review(manifest, registry[manifest.id]?.manifest, hub)

    private suspend fun checkCurrent(request: PluginApplication) {
        currentCoroutineContext().ensureActive()
        if (applicationFor(request.manifest) != request) {
            throw PluginException("STALE_REVIEW", request.manifest.id)
        }
    }

    private suspend fun applyReviewedLocked(entry: RegisteredPlugin, request: PluginApplication) {
        val id = entry.manifest.id
        try {
            hub.permissionStore.ensureInitialized(entry.manifest)
            hub.permissionStore.grantAll(id, request.missing)
            hub.resetDegraded(id)
            if (!isPluginEnabled(id)) hub.profileStore.setPluginEnabled(id, true)
            if (!entry.isActive()) enableEntryAccordingToLifecycleLocked(entry)
            // A failed activate(), missing handler or denied service must not displace a working provider.
            if (!entry.isActive() || request.replacements.any { service ->
                    hub.listProviders(service).none { it.pluginId == id && it.eligible }
                }
            ) {
                hub.profileStore.setPluginEnabled(id, false)
                if (entry.isActive()) {
                    deactivatePluginLocked(entry)
                    publishEnabled(id, false)
                }
                throw PluginException("PLUGIN_NOT_READY", id)
            }
            hub.profileStore.applyServices(request.profileId, id, request.replacements)
        } finally {
            evaluateRecoveryConditionLocked()
            publishSnapshotsLocked()
        }
    }

    private suspend fun registerInstalledResultLocked(
        result: PluginInstallResult,
        autoEnable: Boolean,
        application: PluginApplication? = null,
    ) {
        val id = result.manifest.id
        // 如果是升级，先干净停用旧实例
        registry[id]?.let { previous ->
            val active = previous.isActive()
            deactivatePluginLocked(previous)
            if (active) publishEnabled(id, false)
            if (!autoEnable) hub.profileStore.setPluginEnabled(id, false)
        }
        hub.registerManifest(result.manifest)
        val entry = RegisteredPlugin(
            manifest = result.manifest,
            sourceType = PluginSourceType.THIRD_PARTY_JS,
            installDir = result.installDir,
            state = PluginState.INSTALLED,
        )
        registry[id] = entry
        hub.postHostEvent(
            PluginPlatformConstants.Events.PLUGIN_INSTALLED,
            buildJsonObject {
                put("pluginId", id)
                put("version", result.manifest.version)
            },
        )
        if (application != null) {
            applyReviewedLocked(entry, application)
            return
        }
        if (autoEnable) {
            hub.profileStore.setPluginEnabled(id, true)
            enableEntryAccordingToLifecycleLocked(entry)
        }
        evaluateRecoveryConditionLocked()
        publishSnapshotsLocked()
    }

    suspend fun setPluginEnabled(pluginId: String, enabled: Boolean) = mutex.withLock {
        val entry = registry[pluginId] ?: throw PluginException("PLUGIN_NOT_FOUND", "插件不存在: $pluginId")
        val wasEnabled = entry.isActive()
        hub.profileStore.setPluginEnabled(pluginId, enabled)
        if (enabled) {
            hub.resetDegraded(pluginId)
            if (!wasEnabled) enableEntryAccordingToLifecycleLocked(entry)
        } else if (entry.state != PluginState.DISABLED) {
            deactivatePluginLocked(entry)
            if (wasEnabled) publishEnabled(pluginId, false)
        }
        evaluateRecoveryConditionLocked()
        publishSnapshotsLocked()
    }

    private fun RegisteredPlugin.isActive(): Boolean =
        state == PluginState.ENABLED || state == PluginState.LOADED || state == PluginState.RUNNING || state == PluginState.UI_VISIBLE

    private fun publishEnabled(id: String, enabled: Boolean) {
        hub.postHostEvent(
            if (enabled) PluginPlatformConstants.Events.PLUGIN_ENABLED else PluginPlatformConstants.Events.PLUGIN_DISABLED,
            buildJsonObject { put("pluginId", id) },
        )
    }

    /**
     * 按需唤醒处于 `ENABLED` 懒加载态的插件，真正创建其 QuickJS 实例并执行 `activate(ctx)`。
     * 已被激活（RUNNING / UI_VISIBLE）或未启用则直接返回。
     */
    suspend fun ensureActivated(pluginId: String) {
        val entry = registry[pluginId] ?: return
        // Never wait for a JS plugin's activate() while holding the manager-wide lock.
        // It may be waiting for a different plugin's first service invocation.
        entry.lifecycle.withLock {
            if (registry[pluginId] !== entry || !isPluginEnabled(pluginId)) return
            if (entry.state != PluginState.ENABLED) return
            activatePluginLocked(entry)
            evaluateRecoveryConditionLocked()
            publishSnapshotsLocked()
        }
    }

    suspend fun uninstallPlugin(pluginId: String, keepData: Boolean = true): Boolean = mutex.withLock {
        val entry = registry[pluginId] ?: return@withLock false
        if (entry.sourceType == PluginSourceType.BUILTIN_NATIVE) {
            throw PluginException("CANNOT_UNINSTALL_BUILTIN", "内置官方插件不可卸载，可通过开关禁用或使用其他插件替换")
        }
        val active = entry.isActive()
        deactivatePluginLocked(entry)
        if (active) publishEnabled(pluginId, false)
        hub.profileStore.setPluginEnabled(pluginId, false)
        registry.remove(pluginId)
        hub.unregisterManifest(pluginId)
        val removed = installer.uninstall(pluginId, keepData)
        hub.postHostEvent(
            PluginPlatformConstants.Events.PLUGIN_UNINSTALLED,
            buildJsonObject {
                put("pluginId", pluginId)
                put("keepData", keepData)
            },
        )
        evaluateRecoveryConditionLocked()
        publishSnapshotsLocked()
        removed
    }

    suspend fun switchProfile(profileId: String): PluginProfile? = mutex.withLock {
        val target = hub.profileStore.switchProfile(profileId) ?: return@withLock null
        applyProfileLocked(target)
        evaluateRecoveryConditionLocked()
        publishSnapshotsLocked()
        target
    }

    suspend fun resetToOfficialDefaults(): Path? = mutex.withLock {
        val backup = hub.profileStore.resetToDefaultWithBackup(officialDefaultProfile)
        applyProfileLocked(hub.profileStore.activeProfile())
        evaluateRecoveryConditionLocked()
        publishSnapshotsLocked()
        backup
    }

    internal suspend fun approveRecoverySelection(selection: Map<String, Set<PluginPermission>>) = mutex.withLock {
        val active = hub.profileStore.activeProfile()
        val choices = registry.values.filter {
            it.manifest.id in active.enabledPlugins && it.sourceType == PluginSourceType.BUILTIN_NATIVE
        }.associate { entry ->
            val id = entry.manifest.id
            id to (selection[id].orEmpty() intersect entry.manifest.permissions.toSet())
        }
        hub.permissionStore.grantSelected(choices)
        applyProfileLocked(active)
        evaluateRecoveryConditionLocked()
        publishSnapshotsLocked()
        exitRecoveryModeIfHealthy()
    }

    fun enterRecoveryMode(reason: String = "用户手动进入安全恢复模式") {
        hub.profileStore.setRecoveryModeRequested(true, reason)
        _recoveryReason.value = reason
        _recoveryRequired.value = true
    }

    fun exitRecoveryModeIfHealthy(): Boolean {
        val healthy = isHomeAvailable()
        if (healthy) {
            hub.profileStore.markBootSuccess()
            _recoveryRequired.value = false
            _recoveryReason.value = null
        }
        return healthy
    }

    fun getPluginInstallDir(pluginId: String): Path? = registry[pluginId]?.installDir

    fun getPluginManifest(pluginId: String): PluginManifest? = registry[pluginId]?.manifest

    fun isPluginEnabled(pluginId: String): Boolean =
        pluginId in hub.profileStore.activeProfile().enabledPlugins

    fun isPluginRunning(pluginId: String): Boolean {
        val state = registry[pluginId]?.state ?: return false
        return state == PluginState.RUNNING || state == PluginState.UI_VISIBLE
    }

    fun isJsRuntimeLoaded(pluginId: String): Boolean = registry[pluginId]?.jsInstance != null

    fun markUiVisible(pluginId: String, visible: Boolean) {
        val entry = registry[pluginId] ?: return
        val count = visiblePages.compute(pluginId) { _, old ->
            ((old ?: 0) + if (visible) 1 else -1).takeIf { it > 0 }
        } ?: 0
        if (entry.state == PluginState.RUNNING && count > 0) {
            entry.state = PluginState.UI_VISIBLE
            publishSnapshotsLocked()
        } else if (entry.state == PluginState.UI_VISIBLE && count == 0) {
            entry.state = PluginState.RUNNING
            publishSnapshotsLocked()
        }
    }

    /**
     * 解析当前生效的 `app.home` 提供者插件 ID（支持第三方插件完整替换主界面！）。
     */
    fun activeHomePluginId(): String? = hub.resolveProviderId(PluginPlatformConstants.Services.APP_HOME)

    /**
     * 解析当前生效的 `chat.ui` 提供者插件 ID（支持第三方插件完整替换聊天界面！）。
     */
    fun activeChatUiPluginId(): String? = hub.resolveProviderId(PluginPlatformConstants.Services.CHAT_UI)

    private fun isHomeAvailable(): Boolean {
        val homeId = activeHomePluginId() ?: return false
        val entry = registry[homeId] ?: return false
        return entry.state == PluginState.RUNNING ||
            entry.state == PluginState.UI_VISIBLE ||
            entry.state == PluginState.ENABLED
    }

    private suspend fun applyProfileLocked(profile: PluginProfile) {
        // 先停用不再启用的插件
        for (entry in registry.values) {
            if (entry.manifest.id !in profile.enabledPlugins &&
                entry.state != PluginState.DISABLED &&
                entry.state != PluginState.INSTALLED
            ) {
                val active = entry.isActive()
                deactivatePluginLocked(entry)
                if (active) publishEnabled(entry.manifest.id, false)
            }
        }
        // 按依赖拓扑优先顺序启用（基础无依赖先启，业务依赖后启）
        val toEnable = registry.values
            .filter { it.manifest.id in profile.enabledPlugins }
            .sortedWith(compareBy<RegisteredPlugin> { it.manifest.requires.size }.thenBy { !it.manifest.official }.thenBy { it.manifest.id })

        val cycles = hub.detectDependencyCycles(toEnable.map { it.manifest })
        val cycleMembers = cycles.flatten().toSet()

        for (entry in toEnable) {
            if (entry.manifest.id in cycleMembers) {
                entry.state = PluginState.FAILED
                entry.lastError = "检测到插件依赖循环: ${cycles.first { entry.manifest.id in it }.joinToString(" -> ")}"
                continue
            }
            if (!entry.isActive()) {
                enableEntryAccordingToLifecycleLocked(entry)
            }
        }
    }

    /**
     * 区分真正按需加载（ON_DEMAND）与立即激活（EAGER / BACKGROUND_EVENTS）：
     * - 原生内置过渡插件无 JS 引擎开销，直接激活；
     * - 第三方 JS 插件仅在声明 `eager`、`background_events`、监听事件（`listens` 非空）或无 `main` 脚本时立即激活；
     * - 普通 `on_demand` 第三方 JS 插件启动时保持 `ENABLED`（不创建 QuickJS 实例），仅登记静态 UI、内容区与懒服务占位，首次调用/点击时按需唤醒。
     */
    private fun shouldActivateEagerly(entry: RegisteredPlugin): Boolean {
        if (entry.sourceType == PluginSourceType.BUILTIN_NATIVE) return true
        val m = entry.manifest
        if (m.main == null) return true
        if (m.lifecycle == PluginLifecyclePolicy.EAGER || m.lifecycle == PluginLifecyclePolicy.BACKGROUND_EVENTS) {
            return true
        }
        if (m.listens.isNotEmpty()) return true
        return false
    }

    private suspend fun enableEntryAccordingToLifecycleLocked(entry: RegisteredPlugin) = entry.lifecycle.withLock {
        if (shouldActivateEagerly(entry)) {
            activatePluginLocked(entry)
        } else {
            prepareOnDemandLocked(entry)
        }
        if (entry.isActive()) publishEnabled(entry.manifest.id, true)
    }

    private fun prepareOnDemandLocked(entry: RegisteredPlugin) {
        val manifest = entry.manifest
        entry.lastError = null
        entry.state = PluginState.ENABLED
        entry.loadDurationMs = 0L

        if (manifest.uiContributions.isNotEmpty() &&
            PluginPermission.UI_REGISTER in manifest.permissions
        ) {
            for (ui in manifest.uiContributions) {
                hub.registerUiContribution(manifest.id, ui)
            }
        }
        for (region in manifest.contentRegions) {
            hub.claimContentRegion(manifest.id, region)
        }
        for (spec in manifest.resolvedServices()) {
            hub.registerLazyServiceStub(
                pluginId = manifest.id,
                serviceName = spec.name,
                streaming = spec.streaming || spec.name == PluginPlatformConstants.Services.LLM_GENERATE ||
                    spec.name == PluginPlatformConstants.Services.CREATION_GENERATE,
                description = spec.description,
            )
        }
    }

    private suspend fun activatePluginLocked(entry: RegisteredPlugin) {
        val manifest = entry.manifest
        val startedAt = System.currentTimeMillis()
        entry.lastError = null
        entry.state = PluginState.ENABLED

        try {
            // 1. 注册清单静态声明的 UI 贡献与内容归属区（遵守权限检查）
            if (manifest.uiContributions.isNotEmpty() &&
                PluginPermission.UI_REGISTER in manifest.permissions
            ) {
                for (ui in manifest.uiContributions) {
                    hub.registerUiContribution(manifest.id, ui)
                }
            }
            for (region in manifest.contentRegions) {
                hub.claimContentRegion(manifest.id, region)
            }

            // 2. 启动实际逻辑（原生过渡层或 QuickJS 沙箱）
            when (entry.sourceType) {
                PluginSourceType.BUILTIN_NATIVE -> {
                    entry.state = PluginState.LOADED
                    entry.nativePlugin?.activate(hub)
                }

                PluginSourceType.BUILTIN_JS, PluginSourceType.THIRD_PARTY_JS -> {
                    val dir = requireNotNull(entry.installDir) { "缺少 JS 插件安装目录: ${manifest.id}" }
                    entry.state = PluginState.LOADED
                    if (manifest.main != null) {
                        val js = jsRuntimeFactory.createInstance(
                            manifest = manifest,
                            installDir = dir,
                            hub = hub,
                            uiNavigator = uiNavigator,
                            logger = logger,
                        )
                        entry.jsInstance = js
                        js.activate()
                    }
                    // 若插件提供 app.home / chat.ui 等纯页面服务且未在 main.js 中手动 provide，则自动注册其 UI 页面声明为服务提供者
                    if (manifest.ui != null) {
                        for (spec in manifest.resolvedServices()) {
                            val alreadyProvided = hub.listProviders(spec.name).any { it.pluginId == manifest.id }
                            if (!alreadyProvided && spec.name in PluginHub.PAGE_SERVICES) {
                                hub.provideService(manifest.id, spec.name, spec.description) { _, _ ->
                                    buildJsonObject {
                                        put("pluginId", manifest.id)
                                        put("ui", manifest.ui)
                                        put("mode", "webview")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            entry.state = if (visiblePages.containsKey(manifest.id)) PluginState.UI_VISIBLE else PluginState.RUNNING
            entry.loadDurationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
        } catch (ce: CancellationException) {
            // The page or first caller can disappear while activate() is suspended.
            // Tear down partial handlers before the next caller can acquire this plugin.
            withContext(NonCancellable) {
                entry.state = PluginState.DISABLED
                runCatching { entry.jsInstance?.deactivate() }
                entry.jsInstance = null
                hub.disposePlugin(manifest.id)
                if (registry[manifest.id] === entry && isPluginEnabled(manifest.id) && !shouldActivateEagerly(entry)) {
                    prepareOnDemandLocked(entry)
                }
                publishSnapshotsLocked()
            }
            throw ce
        } catch (e: Throwable) {
            logger("error", manifest.id, "插件激活失败: ${e.message}")
            runCatching { entry.jsInstance?.deactivate() }
            entry.jsInstance = null
            hub.disposePlugin(manifest.id)
            entry.state = PluginState.FAILED
            entry.lastError = e.message ?: e::class.simpleName ?: "未知错误"
        }
    }

    private suspend fun deactivatePluginLocked(entry: RegisteredPlugin) = entry.lifecycle.withLock {
        val id = entry.manifest.id
        hub.calls.invalidate(id, disabled = true)
        runCatching { entry.nativePlugin?.deactivate(hub) }
        runCatching { entry.jsInstance?.deactivate() }
        entry.jsInstance = null
        hub.disposePlugin(id)
        entry.state = PluginState.DISABLED
        entry.lastError = null
    }

    private fun evaluateRecoveryConditionLocked() {
        val activeEnabled = hub.profileStore.activeProfile().enabledPlugins
        if (activeEnabled.isEmpty()) {
            _recoveryRequired.value = true
            _recoveryReason.value = "所有插件均已关闭，已进入原生安全恢复模式"
            return
        }
        if (!isHomeAvailable()) {
            val targetHome = hub.profileStore.activeProfile().globalConnections[PluginPlatformConstants.Services.APP_HOME]
            val err = targetHome?.let { registry[it]?.lastError }
            _recoveryRequired.value = true
            _recoveryReason.value = buildString {
                append("主界面插件未启用或加载失败")
                if (!targetHome.isNullOrBlank()) append("（目标: $targetHome）")
                if (!err.isNullOrBlank()) append("：$err")
            }
            return
        }
        // 不覆盖手动触发的恢复模式
        if (!hub.profileStore.state.value.recoveryModeRequested) {
            _recoveryRequired.value = false
            _recoveryReason.value = null
        }
    }

    private fun publishSnapshotsLocked() {
        val enabledIds = hub.profileStore.activeProfile().enabledPlugins
        val snapshots = registry.values
            .map { entry ->
                val manifest = entry.manifest
                val providedNow = hub.listAllServices()
                    .filter { it.pluginId == manifest.id }
                    .map { it.serviceName }
                    .distinct()
                val missingReq = manifest.requires.filter { !hub.hasService(it) }
                val missingOpt = manifest.optional.filter { !hub.hasService(it) }
                PluginStatusSnapshot(
                    id = manifest.id,
                    manifest = manifest,
                    sourceType = entry.sourceType,
                    state = entry.state,
                    enabled = manifest.id in enabledIds,
                    missingRequiredServices = missingReq,
                    missingOptionalServices = missingOpt,
                    activeProvidedServices = providedNow,
                    lastError = entry.lastError,
                    violationCount = hub.getViolationCount(manifest.id),
                    degraded = hub.isDegraded(manifest.id),
                    loadDurationMs = entry.loadDurationMs,
                    installDirPath = entry.installDir?.toString(),
                )
            }
            .sortedWith(compareBy<PluginStatusSnapshot> { !it.manifest.official }.thenBy { it.manifest.category }.thenBy { it.id })
        _plugins.value = snapshots
    }
}
