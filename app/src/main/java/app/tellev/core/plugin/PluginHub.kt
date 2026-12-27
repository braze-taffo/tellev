package app.tellev.core.plugin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.PipelineStages
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonArray
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

typealias ServiceRpcHandler = suspend (ctx: PluginCallContext, params: JsonObject) -> JsonElement
typealias ServiceStreamHandler = (ctx: PluginCallContext, params: JsonObject) -> Flow<PluginStreamChunk>
typealias PluginEventHandler = suspend (event: PluginEvent) -> Unit
typealias PipelineStageHandler = suspend (payload: JsonObject) -> JsonObject
typealias UiActionHandler = suspend (contributionId: String, payload: JsonObject) -> PluginUiActionResult

/**
 * 可逆副作用句柄（借鉴 DeepSeek Harness / Cordis 模型）。
 * 插件卸载、禁用或热重载时，所有已注册的服务、流、事件监听、管线、UI 插槽、内容归属与协程自动撤销。
 */
fun interface PluginDisposable {
    fun dispose()
}

/**
 * 单个插件专属的副作用作用域。
 */
class PluginScope(
    val pluginId: String,
    parentScope: CoroutineScope,
) {
    internal val hostEvents by lazy { PluginEventQueue(coroutineScope) }
    @Volatile internal var handlingNotification = false

    private val disposables = CopyOnWriteArrayList<PluginDisposable>()
    val coroutineScope: CoroutineScope = CoroutineScope(
        parentScope.coroutineContext + SupervisorJob(),
    )

    @Volatile
    var disposed: Boolean = false
        private set

    fun track(disposable: PluginDisposable): PluginDisposable {
        if (disposed) {
            disposable.dispose()
            return disposable
        }
        disposables.add(disposable)
        return PluginDisposable {
            disposables.remove(disposable)
            disposable.dispose()
        }
    }

    fun disposeAll() {
        if (disposed) return
        disposed = true
        val snapshot = disposables.toList()
        disposables.clear()
        for (item in snapshot) {
            runCatching { item.dispose() }
        }
        coroutineScope.cancel("Plugin $pluginId disposed")
    }
}

/**
 * Tellev 核心插件中枢（PluginHub）。
 *
 * 核心职责：
 * 1. 服务注册与自动/手动连接解析（无官方白名单，允许任意第三方自定义服务）。
 * 2. 统一通信：RPC（带取消、超时、权限与循环调用检查）、Pub/Sub 事件总线、Stream 流式数据、有序 Pipeline 处理管线。
 * 3. 通用内容归属注册表（ContentRegionRegistry），解决 `<wechat>`/`<moments>`/`[image]` 等跨插件区域冲突。
 * 4. 声明式 UI 插槽注册表（UiSlotRegistry）与应用内通知队列。
 * 5. 插件级可逆副作用清理与连续异常熔断计数。
 */
class PluginHub(
    val permissionStore: PluginPermissionStore,
    val profileStore: PluginProfileStore,
    val storageManager: PluginStorageManager,
    val resourceRegistry: PluginResourceRegistry,
    private val rootScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private data class ServiceEntry(
        val serviceName: String,
        val pluginId: String,
        val pluginName: String,
        val official: Boolean,
        val description: String,
        val rpcHandler: ServiceRpcHandler? = null,
        val streamHandler: ServiceStreamHandler? = null,
        val lazy: Boolean = false,
        val lazyStreaming: Boolean = false,
    ) {
        val supportsStreaming: Boolean get() = streamHandler != null || (lazy && lazyStreaming)
        val supportsRpc: Boolean get() = rpcHandler != null || lazy
    }

    private data class EventListenerEntry(
        val id: String,
        val pluginId: String,
        val eventName: String,
        val handler: PluginEventHandler,
    )

    private data class PipelineEntry(
        val id: String,
        val pluginId: String,
        val stage: String,
        val priority: Int,
        val handler: PipelineStageHandler,
    )

    private data class RegionEntry(
        val pluginId: String,
        val declaration: ContentRegionDeclaration,
        val openRegex: Regex,
        val closeRegex: Regex?,
    )

    internal val calls = ActivePluginCalls()
    private val capabilities = HostCapabilities(this)
    internal val windows = app.tellev.core.plugin.capabilities.PluginHostRequests(this)
    internal var nativeCheck: (String) -> Boolean = { false }
    /** Session-specific UI controllers are attached and released with their owner. */
    internal val liveModules = LiveModules(this)
    internal var chatImages: app.tellev.core.plugin.capabilities.ChatImages? = null
    internal val activation = PluginActivation()
    internal var enabledCheck: ((String) -> Boolean)? = null

    fun isPluginEnabled(id: String): Boolean =
        id == PluginPermissionStore.HOST_SYSTEM_CALLER ||
            (!isDegraded(id) && (enabledCheck?.invoke(id) ?: (id in profileStore.activeProfile().enabledPlugins)))

    internal fun registerHostCapability(
        serviceName: String, permissions: (JsonObject) -> Set<PluginPermission>, handler: ServiceRpcHandler,
    ) = capabilities.register(serviceName, permissions, handler)

    internal fun registerStreamingCapability(
        serviceName: String, permissions: (JsonObject) -> Set<PluginPermission>,
        handler: ServiceRpcHandler, stream: ServiceStreamHandler,
    ) = capabilities.register(serviceName, permissions, handler, stream)

    private val pluginScopes = ConcurrentHashMap<String, PluginScope>()
    private val manifests = ConcurrentHashMap<String, PluginManifest>()
    private val servicesByName = ConcurrentHashMap<String, CopyOnWriteArrayList<ServiceEntry>>()
    private val eventListeners = ConcurrentHashMap<String, CopyOnWriteArrayList<EventListenerEntry>>()
    private val pipelinesByStage = ConcurrentHashMap<String, CopyOnWriteArrayList<PipelineEntry>>()
    private val uiContributions = CopyOnWriteArrayList<RegisteredUiContribution>()
    private val uiActionHandlers = ConcurrentHashMap<String, UiActionHandler>()
    private val contentRegions = CopyOnWriteArrayList<RegionEntry>()
    private val violationCounts = ConcurrentHashMap<String, Int>()
    private val degradedPlugins = ConcurrentHashMap<String, Boolean>()

    /** 按需激活回调：当调用指向处于 ENABLED 懒加载态的插件服务或 UI 动作时由 PluginManager 实时唤醒。 */
    @Volatile
    var onEnsurePluginActivated: (suspend (pluginId: String) -> Unit)? = null

    /** 自定义敏感服务调用所需的隐含权限映射（保障基本安全，又不限制第三方自由定义新服务）。 */
    private val serviceRequiredPermissions: Map<String, PluginPermission> = mapOf(
        Services.WORLDBOOK_LIST to PluginPermission.WORLDBOOK_READ,
        Services.PRESET_LIST to PluginPermission.PRESET_READ,
        Services.THEME_CURRENT to PluginPermission.SETTINGS_READ,
        Services.VARIABLES_GET to PluginPermission.CHAT_READ,
        Services.VARIABLES_SET to PluginPermission.CHAT_WRITE,
        Services.SOCIAL_WECHAT_STATUS to PluginPermission.WECHAT_READ,
        Services.SOCIAL_WECHAT_SYNC to PluginPermission.WECHAT_WRITE,
        Services.SETTINGS_READ to PluginPermission.SETTINGS_READ,
        Services.SETTINGS_WRITE to PluginPermission.SETTINGS_WRITE,
        Services.CREATION_GENERATE to PluginPermission.LLM_INVOKE,
        PluginPlatformConstants.Services.CHARACTER_CURRENT to PluginPermission.CHARACTER_READ,
        PluginPlatformConstants.Services.CHARACTER_LIST to PluginPermission.CHARACTER_READ,
        PluginPlatformConstants.Services.CHAT_HISTORY to PluginPermission.CHAT_READ,
        PluginPlatformConstants.Services.CHAT_SESSION_CURRENT to PluginPermission.CHAT_READ,
        PluginPlatformConstants.Services.CHAT_SEND to PluginPermission.CHAT_WRITE,
        PluginPlatformConstants.Services.LLM_GENERATE to PluginPermission.LLM_INVOKE,
        PluginPlatformConstants.Services.IMAGE_GENERATE to PluginPermission.MEDIA,
        PluginPlatformConstants.Services.MEDIA_GENERATE to PluginPermission.MEDIA,
        PluginPlatformConstants.Services.MEMORY_RETRIEVE to PluginPermission.CHAT_READ,
        PluginPlatformConstants.Services.MEMORY_RECORD to PluginPermission.CHAT_WRITE,
        PluginPlatformConstants.Services.MEMORY_STATUS to PluginPermission.CHAT_READ,
        PluginPlatformConstants.Services.MEMORY_MANAGE to PluginPermission.CHAT_WRITE,
        Services.QUICK_REPLY_LIST to PluginPermission.CHAT_READ,
        Services.QUICK_REPLY_EXECUTE to PluginPermission.CHAT_READ,
        Services.QUICK_REPLY_SAVE to PluginPermission.CHAT_WRITE,
    )

    /** 敏感事件在 EVENTS 之外还必须满足的内容访问权限，防止仅凭 EVENTS 权限读取完整正文聊天内容。 */
    private val eventRequiredPermissions = Events.chat.associateWith { PluginPermission.CHAT_READ } +
        Events.phone.associateWith { PluginPermission.WECHAT_READ } +
        mapOf(Events.CHARACTER_CHANGED to PluginPermission.CHARACTER_READ,
            Events.MEDIA_LIBRARY_CHANGED to PluginPermission.MEDIA, Events.AUDIO_TTS_CHANGED to PluginPermission.MEDIA)

    private val _servicesSnapshot = MutableStateFlow<List<RegisteredServiceInfo>>(emptyList())
    val servicesSnapshot: StateFlow<List<RegisteredServiceInfo>> = _servicesSnapshot.asStateFlow()

    private val _uiContributionsSnapshot = MutableStateFlow<List<RegisteredUiContribution>>(emptyList())
    val uiContributionsSnapshot: StateFlow<List<RegisteredUiContribution>> = _uiContributionsSnapshot.asStateFlow()

    private val _events = MutableSharedFlow<PluginEvent>(extraBufferCapacity = 128, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<PluginEvent> = _events.asSharedFlow()

    private val _notifications = MutableSharedFlow<PluginNotification>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notifications: SharedFlow<PluginNotification> = _notifications.asSharedFlow()

    init {
        app.tellev.core.plugin.capabilities.registerResourceCapability(this)
        storageManager.onConfigChanged = { id ->
            if (pipelinesByStage[PipelineStages.MESSAGE_RENDER].orEmpty().any { it.pluginId == id }) invalidateRender()
            postConfigChange(id, "config")
        }
        profileStore.onChange = { old, new ->
            calls.profileChanged(old.id != new.id, old.enabledPlugins - new.enabledPlugins)
            if (old.id != new.id || old.pipelineOrderOverrides != new.pipelineOrderOverrides) invalidateRender()
            if (old.globalConnections != new.globalConnections || old.consumerConnections != new.consumerConnections ||
                old.pipelineOrderOverrides != new.pipelineOrderOverrides || old.id != new.id
            ) postConfigChange(PluginPermissionStore.HOST_SYSTEM_CALLER, "connections")
        }
        permissionStore.addChangeListener { changedPluginId, permission, granted ->
            if (!granted) calls.invalidate(changedPluginId, disabled = false)
            if (permission == PluginPermission.CHAT_READ || permission == PluginPermission.CHAT_WRITE) invalidateRender()
            if (!granted && (permission == PluginPermission.MEDIA || permission == PluginPermission.FILES ||
                    permission == PluginPermission.WECHAT_READ)
            ) resourceRegistry.revokeAllForPlugin(changedPluginId)
            // UI eligibility includes data permissions, even when all replacement grants are unchanged.
            publishServicesSnapshot()
            if (permission == PluginPermission.SERVICE_REPLACE || permission == PluginPermission.UI_REGISTER) {
                publishUiSnapshot()
            }
        }
    }

    fun registerManifest(manifest: PluginManifest) {
        manifests[manifest.id] = manifest
    }

    fun unregisterManifest(pluginId: String) {
        manifests.remove(pluginId)
    }

    fun scopeFor(pluginId: String): PluginScope {
        return pluginScopes.compute(pluginId) { _, existing ->
            if (existing != null && !existing.disposed) existing else PluginScope(pluginId, rootScope)
        }!!
    }

    /**
     * 原子撤销一个插件在运行期间注册的全部服务、流、事件、管线、UI 贡献、内容归属、资源句柄与协程任务。
     */
    fun disposePlugin(pluginId: String) {
        calls.invalidate(pluginId, disabled = true)
        pluginScopes.remove(pluginId)?.disposeAll()
        uiActionHandlers.remove(pluginId)
        resourceRegistry.revokeAllForPlugin(pluginId)
        violationCounts.remove(pluginId)
        degradedPlugins.remove(pluginId)
        publishServicesSnapshot()
        publishUiSnapshot()
    }

    // ───────────────────────────── 服务注册与发现 ─────────────────────────────

    /**
     * 为处于 `ON_DEMAND` 懒加载态的启用插件登记服务占位：
     * 启动时不创建 QuickJS 运行环境，仅在首次实际被 `call`/`stream` 调用时唤醒加载真实处理函数。
     */
    fun registerLazyServiceStub(
        pluginId: String,
        serviceName: String,
        streaming: Boolean = false,
        description: String = "",
    ): PluginDisposable {
        require(!serviceName.startsWith("host.")) { "Reserved host capability: $serviceName" }
        val manifest = manifests[pluginId]
        val entry = ServiceEntry(
            serviceName = serviceName,
            pluginId = pluginId,
            pluginName = manifest?.name ?: pluginId,
            official = manifest?.official == true,
            description = description,
            lazy = true,
            lazyStreaming = streaming,
        )
        val list = servicesByName.computeIfAbsent(serviceName) { CopyOnWriteArrayList() }
        // 若已有真实处理函数，不覆盖
        if (list.any { it.pluginId == pluginId && !it.lazy }) {
            return PluginDisposable {}
        }
        list.removeIf { it.pluginId == pluginId && it.lazy }
        list.add(entry)
        publishServicesSnapshot()
        return scopeFor(pluginId).track {
            list.remove(entry)
            if (list.isEmpty()) servicesByName.remove(serviceName, list)
            publishServicesSnapshot()
        }
    }

    fun provideService(
        pluginId: String,
        serviceName: String,
        description: String = "",
        handler: ServiceRpcHandler,
    ): PluginDisposable {
        require(!serviceName.startsWith("host.")) { "Reserved host capability: $serviceName" }
        val manifest = manifests[pluginId]
        val entry = ServiceEntry(
            serviceName = serviceName,
            pluginId = pluginId,
            pluginName = manifest?.name ?: pluginId,
            official = manifest?.official == true,
            description = description,
            rpcHandler = handler,
        )
        val list = servicesByName.computeIfAbsent(serviceName) { CopyOnWriteArrayList() }
        // 防止同一插件重复注册同名 RPC 服务，并清除懒加载占位
        list.removeIf { it.pluginId == pluginId && (it.rpcHandler != null || it.lazy) }
        list.add(entry)
        publishServicesSnapshot()
        return scopeFor(pluginId).track {
            list.remove(entry)
            if (list.isEmpty()) servicesByName.remove(serviceName, list)
            publishServicesSnapshot()
        }
    }

    fun provideStreamService(
        pluginId: String,
        serviceName: String,
        description: String = "",
        handler: ServiceStreamHandler,
    ): PluginDisposable {
        require(!serviceName.startsWith("host.")) { "Reserved host capability: $serviceName" }
        val manifest = manifests[pluginId]
        val entry = ServiceEntry(
            serviceName = serviceName,
            pluginId = pluginId,
            pluginName = manifest?.name ?: pluginId,
            official = manifest?.official == true,
            description = description,
            streamHandler = handler,
        )
        val list = servicesByName.computeIfAbsent(serviceName) { CopyOnWriteArrayList() }
        list.removeIf { it.pluginId == pluginId && (it.streamHandler != null || it.lazy) }
        list.add(entry)
        publishServicesSnapshot()
        return scopeFor(pluginId).track {
            list.remove(entry)
            if (list.isEmpty()) servicesByName.remove(serviceName, list)
            publishServicesSnapshot()
        }
    }

    private fun ServiceEntry.info(): RegisteredServiceInfo {
        val missing = providerPermissions(pluginId, serviceName).filterNot { permissionStore.isGranted(pluginId, it) }
        return RegisteredServiceInfo(
            serviceName, pluginId, pluginName, official, supportsStreaming,
            eligible = missing.isEmpty() && !isDegraded(pluginId) && supportsService(pluginId, serviceName),
            description = description,
            missingPermissions = missing,
        )
    }

    fun listProviders(serviceName: String): List<RegisteredServiceInfo> =
        servicesByName[serviceName].orEmpty().map { it.info() }

    fun listAllServices(): List<RegisteredServiceInfo> = _servicesSnapshot.value

    fun hasService(serviceName: String): Boolean =
        capabilities.has(serviceName) || eligibleCandidates(serviceName, requireStreaming = false).isNotEmpty()

    private fun supportsService(pluginId: String, serviceName: String): Boolean =
        !serviceName.startsWith("host.") && (serviceName !in PAGE_SERVICES ||
            nativeCheck(pluginId) || !manifests[pluginId]?.ui.isNullOrBlank())

    private fun providerPermissions(pluginId: String, serviceName: String): Set<PluginPermission> =
        (if (nativeCheck(pluginId)) nativeGrants else standardGrants)[serviceName].orEmpty()

    /** Source labels are for display and default ordering. They never establish authority. */
    fun canProvideService(pluginId: String, serviceName: String): Boolean {
        if (pluginId == PluginPermissionStore.HOST_SYSTEM_CALLER) return !serviceName.startsWith("host.")
        return supportsService(pluginId, serviceName) &&
            providerPermissions(pluginId, serviceName).all { permissionStore.isGranted(pluginId, it) }
    }

    private fun requireProvider(pluginId: String, serviceName: String) {
        if (canProvideService(pluginId, serviceName)) return
        providerPermissions(pluginId, serviceName).forEach { permissionStore.requirePermission(pluginId, it) }
        throw PluginServiceNotFoundException(serviceName, pluginId)
    }

    private fun eligibleCandidates(serviceName: String, requireStreaming: Boolean): List<ServiceEntry> {
        return servicesByName[serviceName].orEmpty().filter {
            (!requireStreaming || it.supportsStreaming) &&
                degradedPlugins[it.pluginId] != true &&
                canProvideService(it.pluginId, serviceName)
        }
    }

    /**
     * 解析最终服务提供者插件 ID：
     * 1. 按消费者定向手动绑定（`profile.consumerConnections[consumer][service]`）
     * 2. 全局手动绑定（`profile.globalConnections[service]`）
     * 3. 自动连接：优先选择未熔断且已具备 `service.replace`（若为核心替换服务）的提供者。
     */
    fun resolveProviderId(
        serviceName: String,
        consumerPluginId: String = PluginPermissionStore.HOST_SYSTEM_CALLER,
        requireStreaming: Boolean = false,
    ): String? {
        val candidates = eligibleCandidates(serviceName, requireStreaming)
        if (candidates.isEmpty()) return null
        val profile = profileStore.activeProfile()

        if (serviceName in STRICT_BINDINGS) {
            val selected = profile.consumerConnections[consumerPluginId]?.get(serviceName)
                ?: profile.globalConnections[serviceName]
            if (selected != null) return selected.takeIf { id -> candidates.any { it.pluginId == id } }
        }

        val consumerTarget = profile.consumerConnections[consumerPluginId]?.get(serviceName)
        if (consumerTarget != null && candidates.any { it.pluginId == consumerTarget }) {
            return consumerTarget
        }

        val globalTarget = profile.globalConnections[serviceName]
        if (globalTarget != null && candidates.any { it.pluginId == globalTarget }) {
            return globalTarget
        }

        // An unavailable UI binding may recover to the original page, never an unrelated UI.
        if ((serviceName in MODULE_PAGES || serviceName == Services.PROMPT_BUILD) && (consumerTarget != null || globalTarget != null)) {
            return candidates.firstOrNull { it.official }?.pluginId
        }

        // 若用户将某非官方插件设为活跃提供者，前面已命中；否则自动连接默认提供者
        return candidates.firstOrNull { it.official }?.pluginId ?: candidates.first().pluginId
    }

    // ───────────────────────────── RPC & Stream ─────────────────────────────

    internal fun binding(service: String, consumer: String): String? {
        val profile = profileStore.activeProfile()
        return profile.consumerConnections[consumer]?.get(service) ?: profile.globalConnections[service]
    }

    internal fun externalModel(consumer: String): Boolean {
        val target = binding(Services.LLM_GENERATE, consumer) ?: return false
        return !nativeCheck(target) && resolveProviderId(Services.LLM_GENERATE, consumer, requireStreaming = true) == target
    }

    private fun operationPermissions(caller: String, service: String, params: JsonObject): Set<PluginPermission> {
        val required = domainPermissions(service, params)
        return if (PluginPermission.LLM_INVOKE in required && externalModel(caller)) required - PluginPermission.NETWORK
        else required
    }

    private fun checkCaller(caller: String, chain: List<String>, service: String, params: JsonObject) {
        // Runtime disposal is asynchronous. A previously issued call must not regain
        // authority through a still-running downstream provider after the caller is off.
        if (enabledCheck != null) {
            for (id in chain + caller) {
                if (manifests.containsKey(id) && !isPluginEnabled(id)) throw PluginException("PLUGIN_DISABLED", id)
            }
        }
        permissionStore.requirePermission(caller, PluginPermission.SERVICE_CALL)
        fun requireAll(permission: PluginPermission) =
            permissionStore.requireCallChainPermission(caller, chain, permission)
        // Managing a provider authorizes discovery only, never generation.
        if (service == Services.LLM_MODELS) {
            for (id in (chain + caller).distinct()) {
                if (!permissionStore.isGranted(id, PluginPermission.PROVIDER_MANAGE)) {
                    permissionStore.requirePermission(id, PluginPermission.LLM_INVOKE)
                }
            }
        } else serviceRequiredPermissions[service]?.let(::requireAll)
        operationPermissions(caller, service, params).forEach(::requireAll)
        when (service) {
            Services.COMPAT_ST, Services.COMPAT_TAVERN_HELPER -> {
                if (caller != PluginPermissionStore.HOST_SYSTEM_CALLER || chain.isNotEmpty()) {
                    // A caller may execute an ST command with explicit authority. Loading,
                    // lifecycle dispatch and access to runtime handles stay with the host.
                    if (service != Services.COMPAT_ST || params.keys != setOf("action", "script") ||
                        params["action"] != JsonPrimitive("script") || (params["script"] as? JsonPrimitive)?.isString != true
                    ) throw PluginPermissionDeniedException(caller, PluginPermission.SERVICE_CALL, "Host-only service: $service")
                    requireAll(PluginPermission.COMPAT_INVOKE)
                    scriptPermissions.forEach(::requireAll)
                }
            }
            Services.COMPAT_MVU, Services.COMPAT_EJS -> {
                templatePermissions.forEach(::requireAll)
            }
            Services.SOCIAL_WECHAT_SYNC -> {
                requireAll(PluginPermission.WECHAT_READ)
                requireAll(PluginPermission.CHAT_READ)
            }
            Services.QUICK_REPLY_EXECUTE -> if (params["applyToDraft"] == JsonPrimitive(true)) {
                requireAll(PluginPermission.CHAT_WRITE)
            }
            Services.MEMORY_RECORD, Services.MEMORY_MANAGE -> requireAll(PluginPermission.CHAT_READ)
            Services.CHAT_ENGINE -> requireAll(chatPermission(params))
            Services.PROMPT_BUILD -> {
                requireAll(PluginPermission.PROMPT_MODIFY)
                // Host lookups can reveal the stored persona, card, books and chat history.
                if (params["messages"] !is JsonArray) requireAll(PluginPermission.CHAT_READ)
                if (params["character"] !is JsonObject || "characterId" in params) {
                    requireAll(PluginPermission.CHARACTER_READ)
                }
            }
        }
    }

    private fun chatPermission(params: JsonObject): PluginPermission {
        val action = (params["action"] as? JsonPrimitive)?.content?.trim()?.lowercase()
        return when (action) {
            null, "status" -> PluginPermission.CHAT_READ
            else -> PluginPermission.CHAT_WRITE
        }
    }

    private fun checkTarget(caller: String, service: String, provider: String, params: JsonObject) {
        if (service in STRICT_BINDINGS) {
            val selected = binding(service, caller)
            if (selected != null && selected != provider) {
                // Switching a script runtime must release its previous instance without resending source.
                val release = caller == PluginPermissionStore.HOST_SYSTEM_CALLER &&
                    (service == Services.COMPAT_ST || service == Services.COMPAT_TAVERN_HELPER) &&
                    params.keys == setOf("action", "extensionId") &&
                    (params["action"] as? JsonPrimitive)?.content == "unload" &&
                    (params["extensionId"] as? JsonPrimitive)?.isString == true
                if (!release) throw PluginServiceNotFoundException(service, caller)
            }
        }
        modulePermissions[service]?.forEach { permissionStore.requirePermission(provider, it) }
        operationPermissions(caller, service, params).forEach { permissionStore.requirePermission(provider, it) }
        if (isDegraded(provider)) throw PluginServiceNotFoundException(service, caller)
        when (service) {
            Services.CHAT_ENGINE -> {
                permissionStore.requirePermission(provider, PluginPermission.CHAT_READ)
                permissionStore.requirePermission(provider, chatPermission(params))
            }
            Services.QUICK_REPLY_EXECUTE -> if (params["applyToDraft"] == JsonPrimitive(true)) {
                permissionStore.requirePermission(provider, PluginPermission.CHAT_WRITE)
            }
            Services.PROMPT_BUILD -> {
                permissionStore.requirePermission(provider, PluginPermission.PROMPT_MODIFY)
                if ("worldBooks" in params) permissionStore.requirePermission(provider, PluginPermission.WORLDBOOK_READ)
                if ("presetData" in params) permissionStore.requirePermission(provider, PluginPermission.PRESET_READ)
            }
            Services.LLM_GENERATE -> if (nativeCheck(provider)) {
                permissionStore.requirePermission(provider, PluginPermission.NETWORK)
                permissionStore.requirePermission(provider, PluginPermission.LLM_INVOKE)
            }
        }
    }

    internal fun checkNativePrompt(caller: String, provider: String, chain: List<String>): Boolean {
        if (manifests[caller] == null) return false
        checkCaller(caller, chain, Services.PROMPT_BUILD, JsonObject(emptyMap()))
        checkTarget(caller, Services.PROMPT_BUILD, provider, JsonObject(emptyMap()))
        if (eligibleCandidates(Services.PROMPT_BUILD, false).none { it.pluginId == provider }) {
            throw PluginServiceNotFoundException(Services.PROMPT_BUILD, caller)
        }
        for (permission in listOf(PluginPermission.CHARACTER_READ, PluginPermission.CHAT_READ, PluginPermission.PROMPT_MODIFY)) {
            permissionStore.requirePermission(provider, permission)
        }
        return true
    }

    /** Keep synchronous Compose gestures synchronous only for the selected, authorized implementation. */
    internal fun useNative(caller: String, service: String, params: JsonObject, chain: List<String> = emptyList()): Boolean {
        val selected = resolveProviderId(service, caller) ?: throw PluginServiceNotFoundException(service, caller)
        checkCaller(caller, chain, service, params)
        checkTarget(caller, service, selected, params)
        return nativeCheck(selected)
    }

    /** Native fast paths must satisfy the same checks as a dispatched service. */
    internal fun requireNativeRoute(
        caller: String, service: String, provider: String, chain: List<String> = emptyList(),
    ) {
        val params = JsonObject(emptyMap())
        checkCaller(caller, chain, service, params)
        checkTarget(caller, service, provider, params)
        if (eligibleCandidates(service, service == Services.LLM_GENERATE).none { it.pluginId == provider }) {
            throw PluginServiceNotFoundException(service, caller)
        }
    }

    private suspend fun <T : Any> timed(provider: String, service: String, timeoutMs: Long, block: suspend () -> T): T {
        // Only convert our own timeout. Parent cancellation must still propagate.
        return withTimeoutOrNull(timeoutMs) { block() } ?: run {
            recordViolation(provider)
            throw PluginTimeoutException(service, timeoutMs)
        }
    }

    suspend fun call(
        callerPluginId: String,
        serviceName: String,
        params: JsonObject = JsonObject(emptyMap()),
        sessionId: String? = null,
        callChain: List<String> = emptyList(),
        callerChain: List<String> = emptyList(),
        timeoutMs: Long? = null,
        explicitProviderPluginId: String? = null,
        onProgress: ((String) -> Unit)? = null,
    ): JsonElement {
        checkCaller(callerPluginId, callerChain, serviceName, params)
        val requestedSession = if (serviceName in sessionBoundQueries) (params["sessionId"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        else null
        if (requestedSession != null && sessionId != null && sessionId != requestedSession) {
            throw PluginException("STALE_SESSION", "sessionId")
        }
        val batch = PluginRpcTimeout.isMemoryBatch(serviceName, params)
        val limit = timeoutMs ?: PluginRpcTimeout.deadline(serviceName, params)
        if (serviceName.startsWith("host.")) {
            if (explicitProviderPluginId != null) throw PluginServiceNotFoundException(serviceName, callerPluginId)
            return capabilities.call(callerPluginId, serviceName, params, sessionId, callChain, callerChain, limit)
        }

        val originalBinding = binding(serviceName, callerPluginId)
        val providerId = explicitProviderPluginId
            ?: resolveProviderId(serviceName, callerPluginId, requireStreaming = false)
            ?: throw PluginServiceNotFoundException(serviceName, callerPluginId)

        checkTarget(callerPluginId, serviceName, providerId, params)
        val hopKey = "$providerId:$serviceName"
        if (hopKey in callChain) {
            throw PluginCircularDependencyException(callChain + hopKey)
        }

        var entry = servicesByName[serviceName]?.firstOrNull {
            it.pluginId == providerId && it.supportsRpc
        } ?: throw PluginServiceNotFoundException(serviceName, callerPluginId)

        requireProvider(providerId, serviceName)

        if (entry.lazy || activation.loading(providerId)) {
            activation.await(providerId, callerPluginId, callerChain) { onEnsurePluginActivated?.invoke(providerId) }
            checkCaller(callerPluginId, callerChain, serviceName, params)
            checkTarget(callerPluginId, serviceName, providerId, params)
            entry = eligibleCandidates(serviceName, false).firstOrNull {
                it.pluginId == providerId && it.rpcHandler != null
            } ?: throw PluginServiceNotFoundException(serviceName, callerPluginId)
        }

        val nextCallerChain = if (callerPluginId == PluginPermissionStore.HOST_SYSTEM_CALLER) {
            callerChain
        } else {
            (callerChain + callerPluginId).distinct()
        }
        suspend fun invoke(progress: ((String) -> Unit)?): JsonElement {
            val ctx = PluginCallContext(
                callerPluginId = callerPluginId,
                serviceName = serviceName,
                sessionId = sessionId ?: requestedSession,
                callChain = callChain + hopKey,
                callerChain = nextCallerChain,
                timeoutMs = limit,
                reportProgress = progress,
            )
            fun recheck() {
                checkCaller(callerPluginId, callerChain, serviceName, params)
                checkTarget(callerPluginId, serviceName, providerId, params)
                if (serviceName in remoteLookups && nativeCheck(providerId)) {
                    permissionStore.requireCallChainPermission(callerPluginId, callerChain, PluginPermission.NETWORK)
                }
                if (binding(serviceName, callerPluginId) != originalBinding || !canProvideService(providerId, serviceName)) {
                    throw PluginServiceNotFoundException(serviceName, callerPluginId)
                }
            }
            return calls.protect(nextCallerChain + providerId, ::recheck) {
                liveModules.dispatch(providerId, ctx, params, ::recheck, entry.rpcHandler!!)
            }
        }

        return try {
            if (batch && timeoutMs == null) {
                PluginRpcTimeout.watchProgress(limit, onProgress, onTimeout = {
                    recordViolation(providerId)
                    throw PluginTimeoutException(serviceName, limit)
                }, work = ::invoke)
            } else {
                // Explicit deadlines are absolute, even if the provider reports progress.
                timed(providerId, serviceName, limit) { invoke(if (batch) onProgress else null) }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (pe: PluginException) {
            throw pe
        } catch (e: Throwable) {
            recordViolation(providerId)
            throw PluginException("SERVICE_ERROR", "服务 '$serviceName' ($providerId) 执行失败: ${e.message}", e)
        }
    }

    private fun unavailable(service: String, caller: String): Nothing {
        // Preserve the actionable permission error when the selected implementation
        // exists but cannot perform the requested IO, without switching providers.
        val selected = binding(service, caller) ?: servicesByName[service]?.map { it.pluginId }?.distinct()?.singleOrNull()
        if (selected != null && nativeCheck(selected) && servicesByName[service]?.any { it.pluginId == selected } == true) {
            nativeAccess[service].orEmpty().forEach { permissionStore.requirePermission(selected, it) }
        }
        throw PluginServiceNotFoundException(service, caller)
    }

    fun stream(
        callerPluginId: String,
        serviceName: String,
        params: JsonObject = JsonObject(emptyMap()),
        sessionId: String? = null,
        callChain: List<String> = emptyList(),
        callerChain: List<String> = emptyList(),
        timeoutMs: Long = 120_000L,
        explicitProviderPluginId: String? = null,
        generationRequest: GenerateRequest? = null,
    ): Flow<PluginStreamChunk> {
        checkCaller(callerPluginId, callerChain, serviceName, params)
        if (serviceName.startsWith("host.")) {
            if (explicitProviderPluginId != null) throw PluginServiceNotFoundException(serviceName, callerPluginId)
            return capabilities.stream(callerPluginId, serviceName, params, sessionId, callChain, callerChain, timeoutMs)
        }

        val originalBinding = binding(serviceName, callerPluginId)
        val providerId = explicitProviderPluginId
            ?: resolveProviderId(serviceName, callerPluginId, requireStreaming = true)
            ?: unavailable(serviceName, callerPluginId)

        checkTarget(callerPluginId, serviceName, providerId, params)
        val hopKey = "$providerId:$serviceName"
        if (hopKey in callChain) {
            throw PluginCircularDependencyException(callChain + hopKey)
        }

        val entry = servicesByName[serviceName]?.firstOrNull {
            it.pluginId == providerId && it.supportsStreaming
        } ?: throw PluginServiceNotFoundException(serviceName, callerPluginId)

        requireProvider(providerId, serviceName)

        val nextCallerChain = if (callerPluginId == PluginPermissionStore.HOST_SYSTEM_CALLER) {
            callerChain
        } else {
            (callerChain + callerPluginId).distinct()
        }
        val ctx = PluginCallContext(
            callerPluginId = callerPluginId,
            serviceName = serviceName,
            sessionId = sessionId,
            callChain = callChain + hopKey,
            callerChain = nextCallerChain,
            timeoutMs = timeoutMs,
            generationRequest = generationRequest,
        )
        return flow {
            timed(providerId, serviceName, timeoutMs) {
                if (entry.lazy || activation.loading(providerId)) {
                    activation.await(providerId, callerPluginId, callerChain) { onEnsurePluginActivated?.invoke(providerId) }
                }
                checkCaller(callerPluginId, callerChain, serviceName, params)
                checkTarget(callerPluginId, serviceName, providerId, params)
                val live = eligibleCandidates(serviceName, true).firstOrNull {
                    it.pluginId == providerId && it.streamHandler != null
                } ?: throw PluginServiceNotFoundException(serviceName, callerPluginId)
                fun verify() {
                    checkCaller(callerPluginId, callerChain, serviceName, params)
                    checkTarget(callerPluginId, serviceName, providerId, params)
                    if (binding(serviceName, callerPluginId) != originalBinding || !canProvideService(providerId, serviceName)) {
                        throw PluginServiceNotFoundException(serviceName, callerPluginId)
                    }
                }
                calls.protect(nextCallerChain + providerId, ::verify) {
                    live.streamHandler!!.invoke(ctx, params).collect {
                        verify()
                        emit(it)
                    }
                }
            }
        }
    }

    // ───────────────────────────── 事件总线 Pub/Sub ─────────────────────────────

    /**
     * 校验指定插件当前是否有权接收 [eventName] 事件。
     * 除 `events` 基础权限外，携带完整正文聊天内容的事件（如 `chat.message.saved`）必须同时持有 `chat.read` 权限；
     * 权限一旦撤销，既有监听立即停止接收事件。
     */
    fun canReceiveEvent(pluginId: String, eventName: String): Boolean {
        if (pluginId == PluginPermissionStore.HOST_SYSTEM_CALLER) return true
        if (isDegraded(pluginId) || !permissionStore.isGranted(pluginId, PluginPermission.EVENTS)) return false
        if (enabledCheck != null && manifests.containsKey(pluginId) && !isPluginEnabled(pluginId)) return false
        val extraPerm = eventRequiredPermissions[eventName]
        if (extraPerm != null && !permissionStore.isGranted(pluginId, extraPerm)) return false
        return true
    }

    fun on(
        pluginId: String,
        eventName: String,
        listenerId: String = "${pluginId}:${eventName}:${System.nanoTime()}",
        handler: PluginEventHandler,
    ): PluginDisposable {
        requireDeclared(pluginId, PluginPermission.EVENTS)
        val list = eventListeners.computeIfAbsent(eventName) { CopyOnWriteArrayList() }
        // 避免同 listenerId 重复注册
        list.removeIf { it.pluginId == pluginId && it.id == listenerId }
        val entry = EventListenerEntry(listenerId, pluginId, eventName, handler)
        list.add(entry)
        return scopeFor(pluginId).track {
            list.remove(entry)
            if (list.isEmpty()) eventListeners.remove(eventName, list)
        }
    }

    suspend fun emit(
        sourcePluginId: String,
        eventName: String,
        payload: JsonObject = JsonObject(emptyMap()),
        sessionId: String? = null,
    ) {
        if (sourcePluginId != PluginPermissionStore.HOST_SYSTEM_CALLER) {
            permissionStore.requirePermission(sourcePluginId, PluginPermission.EVENTS)
            // Plugins can publish custom events and config changes, never impersonate a host fact.
            if (eventName.isBlank() || eventName == "*" || eventName in Events.hostOnly) {
                throw PluginException("RESERVED_EVENT", eventName)
            }
        }
        val event = PluginEvent(
            name = eventName,
            sourcePluginId = sourcePluginId,
            sessionId = sessionId,
            payload = payload,
        )
        for (listener in publish(event)) deliver(listener, event)
    }

    internal fun postConfigChange(pluginId: String, key: String) {
        postHostEvent(Events.CONFIG_CHANGED, buildJsonObject {
            put("pluginId", pluginId)
            put("key", key)
        })
    }

    /** Enqueue facts in commit order. A plugin callback must never block a chat write or the model stream. */
    internal fun postHostEvent(eventName: String, payload: JsonObject, sessionId: String? = null) {
        postHostEvents(listOf(hostEvent(eventName, payload, sessionId)))
    }

    internal fun postHostEvents(events: List<PluginEvent>) {
        val byPlugin = mutableMapOf<String, MutableList<Pair<EventListenerEntry, PluginEvent>>>()
        for (event in events) {
            for (listener in publish(event)) {
                byPlugin.getOrPut(listener.pluginId) { mutableListOf() }.add(listener to event)
            }
        }
        val deltaSession = events.singleOrNull()?.takeIf { it.name == Events.GENERATION_DELTA }?.sessionId
        for ((id, batch) in byPlugin) {
            val scope = pluginScopes[id]?.takeUnless { it.disposed } ?: continue
            scope.hostEvents.enqueue(deltaSession) {
                for ((listener, event) in batch) {
                    currentCoroutineContext().ensureActive()
                    scope.handlingNotification = event.name == Events.UI_NOTIFICATION
                    try {
                        deliver(listener, event)
                    } finally {
                        scope.handlingNotification = false
                    }
                }
            }
        }
    }

    private fun publish(event: PluginEvent): List<EventListenerEntry> {
        _events.tryEmit(event)
        return (eventListeners[event.name].orEmpty() + eventListeners["*"].orEmpty())
            .filter { canReceiveEvent(it.pluginId, event.name) }
    }

    private suspend fun deliver(listener: EventListenerEntry, event: PluginEvent) {
        if (!canReceiveEvent(listener.pluginId, event.name) ||
            listener !in eventListeners[listener.eventName].orEmpty()
        ) return
        try {
            calls.protect(listOf(listener.pluginId), {
                if (!canReceiveEvent(listener.pluginId, event.name)) throw PluginException("ACCESS_CHANGED", event.name)
            }) { listener.handler.invoke(event) }
        } catch (error: Throwable) {
            // A handler's own timeout must not stop the queue or cancel another plugin.
            currentCoroutineContext().ensureActive()
            if ((error as? PluginException)?.code != "ACCESS_CHANGED") recordViolation(listener.pluginId)
        }
    }

    // ───────────────────────────── 处理管线 Pipeline ─────────────────────────────

    private val _renderRevision = MutableStateFlow(0L)
    val renderRevision: StateFlow<Long> = _renderRevision.asStateFlow()

    private fun invalidateRender() {
        _renderRevision.update { it + 1 }
    }

    private fun pipelinePermissions(stage: String) = when {
        isMessagePipeline(stage) -> listOf(PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE)
        stage.startsWith("prompt.") -> listOf(PluginPermission.PROMPT_MODIFY)
        else -> emptyList()
    }

    // Declared subscriptions may stay dormant while the user decides. No payload is
    // delivered until every required permission is granted, even after a restart.
    private fun requireDeclared(pluginId: String, permission: PluginPermission) {
        if (permission !in manifests[pluginId]?.permissions.orEmpty()) {
            permissionStore.requirePermission(pluginId, permission)
        }
    }

    private fun canRun(step: PipelineEntry): Boolean =
        !isDegraded(step.pluginId) && (enabledCheck == null || !manifests.containsKey(step.pluginId) || isPluginEnabled(step.pluginId)) &&
            pipelinePermissions(step.stage).all { permissionStore.isGranted(step.pluginId, it) }

    fun registerPipeline(
        pluginId: String,
        stage: String,
        priority: Int = 100,
        id: String = "$pluginId:$stage",
        handler: PipelineStageHandler,
    ): PluginDisposable {
        pipelinePermissions(stage).forEach { requireDeclared(pluginId, it) }
        val list = pipelinesByStage.computeIfAbsent(stage) { CopyOnWriteArrayList() }
        list.removeIf { it.pluginId == pluginId && it.id == id }
        val entry = PipelineEntry(id, pluginId, stage, priority, handler)
        list.add(entry)
        if (stage == PipelineStages.MESSAGE_RENDER) invalidateRender()
        return scopeFor(pluginId).track {
            list.remove(entry)
            if (list.isEmpty()) pipelinesByStage.remove(stage, list)
            if (stage == PipelineStages.MESSAGE_RENDER) invalidateRender()
        }
    }

    fun hasPipelineHandlers(stage: String): Boolean =
        pipelinesByStage[stage].orEmpty().any(::canRun)

    suspend fun runPipeline(stage: String, initialPayload: JsonObject): JsonObject {
        val entries = pipelinesByStage[stage].orEmpty().filter(::canRun)
        if (entries.isEmpty()) return initialPayload

        val orderOverride = profileStore.activeProfile().pipelineOrderOverrides[stage]
        val ordered = if (!orderOverride.isNullOrEmpty()) {
            val rank = orderOverride.withIndex().associate { it.value to it.index }
            entries.sortedWith(
                compareBy<PipelineEntry> { rank[it.pluginId] ?: Int.MAX_VALUE }
                    .thenBy { it.priority }
                    .thenBy { it.pluginId },
            )
        } else {
            entries.sortedWith(compareBy<PipelineEntry> { it.priority }.thenBy { it.pluginId })
        }

        var current = initialPayload
        for (step in ordered) {
            fun verify() {
                if (!canRun(step) || step !in pipelinesByStage[stage].orEmpty()) {
                    throw PluginException("ACCESS_CHANGED", stage)
                }
            }
            try {
                val timeout = if (isMessagePipeline(stage)) 3_000L else 15_000L
                val result = calls.protect(listOf(step.pluginId), ::verify) {
                    withTimeoutOrNull(timeout) { step.handler.invoke(current) }
                        ?: throw PluginTimeoutException(stage, timeout)
                }
                current = pipelineResult(stage, current, result)
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                if ((error as? PluginException)?.code != "ACCESS_CHANGED") recordViolation(step.pluginId)
            }
        }
        return current
    }

    // ───────────────────────────── UI 插槽与通知 ─────────────────────────────

    fun registerUiContribution(
        pluginId: String,
        contribution: UiSlotContribution,
    ): PluginDisposable {
        requireDeclared(pluginId, PluginPermission.UI_REGISTER)
        val manifest = manifests[pluginId]
        val item = RegisteredUiContribution(
            pluginId = pluginId,
            pluginName = manifest?.name ?: pluginId,
            contribution = contribution,
        )
        uiContributions.removeIf { it.pluginId == pluginId && it.contribution.id == contribution.id }
        uiContributions.add(item)
        publishUiSnapshot()
        return scopeFor(pluginId).track {
            uiContributions.remove(item)
            publishUiSnapshot()
        }
    }

    fun registerUiActionHandler(pluginId: String, handler: UiActionHandler): PluginDisposable {
        uiActionHandlers[pluginId] = handler
        return scopeFor(pluginId).track {
            uiActionHandlers.remove(pluginId, handler)
        }
    }

    suspend fun invokeUiContribution(
        pluginId: String,
        contributionId: String,
        payload: JsonObject = JsonObject(emptyMap()),
    ): PluginUiActionResult {
        if (pluginId != PluginPermissionStore.HOST_SYSTEM_CALLER &&
            !permissionStore.isGranted(pluginId, PluginPermission.UI_REGISTER)
        ) {
            throw PluginPermissionDeniedException(pluginId, PluginPermission.UI_REGISTER)
        }
        var handler = uiActionHandlers[pluginId]
        if (handler == null || activation.loading(pluginId)) {
            // 支持 ON_DEMAND 插件在用户首次点击 UI 插槽按钮时按需激活
            onEnsurePluginActivated?.invoke(pluginId)
            handler = uiActionHandlers[pluginId]
        }
        if (handler == null) return PluginUiActionResult(handled = false)
        return try {
            handler.invoke(contributionId, payload)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            recordViolation(pluginId)
            PluginUiActionResult(handled = true, toast = UiStrings.get(S.plugins_recovery_action_failed, e.message.orEmpty()))
        }
    }

    fun uiContributionsForSlot(slot: String): List<RegisteredUiContribution> =
        uiContributions
            .filter {
                it.contribution.slot == slot &&
                    degradedPlugins[it.pluginId] != true &&
                    (it.pluginId == PluginPermissionStore.HOST_SYSTEM_CALLER ||
                        permissionStore.isGranted(it.pluginId, PluginPermission.UI_REGISTER))
            }
            .sortedWith(compareBy<RegisteredUiContribution> { it.contribution.order }.thenBy { it.pluginId })

    fun postNotification(notification: PluginNotification) {
        if (isDegraded(notification.pluginId) ||
            !permissionStore.isGranted(notification.pluginId, PluginPermission.UI_REGISTER)
        ) return
        // A wildcard listener that notifies for each event must not trigger itself forever.
        if (pluginScopes[notification.pluginId]?.handlingNotification == true) return
        _notifications.tryEmit(notification)
        // The banner is for the user. Even events-only listeners must not learn its text or session.
        postHostEvent(PluginPlatformConstants.Events.UI_NOTIFICATION, buildJsonObject {
            put("pluginId", notification.pluginId)
            put("id", notification.id)
        })
    }

    // ───────────────────────────── 内容归属区域 ─────────────────────────────

    fun claimContentRegion(
        pluginId: String,
        declaration: ContentRegionDeclaration,
    ): PluginDisposable {
        val openPattern = declaration.openPattern.ifBlank {
            "<${Regex.escape(declaration.tag)}(?:\\s[^>]*)?>"
        }
        val closePattern = declaration.closePattern.ifBlank {
            if (declaration.tag.isNotBlank()) "</${Regex.escape(declaration.tag)}>" else ""
        }
        val entry = RegionEntry(
            pluginId = pluginId,
            declaration = declaration,
            openRegex = Regex(openPattern, setOf(RegexOption.IGNORE_CASE)),
            closeRegex = closePattern.takeIf { it.isNotBlank() }?.let { Regex(it, setOf(RegexOption.IGNORE_CASE)) },
        )
        contentRegions.removeIf { it.pluginId == pluginId && it.declaration.id == declaration.id }
        contentRegions.add(entry)
        return scopeFor(pluginId).track {
            contentRegions.remove(entry)
        }
    }

    /**
     * 扫描文本中被插件声明占有的内容区间。
     * 用于通用排除规则（例如：正文生图插件自动跳过微信插件占有的 `<wechat>` / `<moments>` 区域，
     * 或 RPG 插件占有的 `<inventory>` 区域，无需互相硬编码解析器）。
     */
    fun findContentRegions(
        text: String,
        exclusiveOnly: Boolean = true,
        excludingPluginId: String? = null,
    ): List<ContentRegionMatch> {
        if (text.isEmpty() || contentRegions.isEmpty()) return emptyList()
        val matches = mutableListOf<ContentRegionMatch>()
        val active = contentRegions
            .filter { (!exclusiveOnly || it.declaration.exclusive) && it.pluginId != excludingPluginId }
            .sortedByDescending { it.declaration.priority }

        for (entry in active) {
            var cursor = 0
            while (cursor < text.length) {
                val open = entry.openRegex.find(text, cursor) ?: break
                val start = open.range.first
                val close = entry.closeRegex?.find(text, open.range.last + 1)
                val endInclusive = close?.range?.last ?: (text.length - 1)
                matches += ContentRegionMatch(
                    pluginId = entry.pluginId,
                    regionId = entry.declaration.id,
                    tag = entry.declaration.tag,
                    exclusive = entry.declaration.exclusive,
                    priority = entry.declaration.priority,
                    range = start..endInclusive,
                )
                cursor = endInclusive + 1
            }
        }
        return matches.sortedBy { it.range.first }
    }

    // ───────────────────────────── 依赖图与环路检测 ─────────────────────────────

    /**
     * 检测给定插件清单集合中的服务依赖循环（A 依赖 B 的服务，B 依赖 A 的服务）。
     */
    fun detectDependencyCycles(activeManifests: Collection<PluginManifest>): List<List<String>> {
        val providerByService = mutableMapOf<String, MutableList<String>>()
        for (m in activeManifests) {
            for (svc in m.resolvedServices()) {
                providerByService.computeIfAbsent(svc.name) { mutableListOf() }.add(m.id)
            }
        }
        val adj = mutableMapOf<String, Set<String>>()
        for (m in activeManifests) {
            val deps = m.requires.flatMap { svc ->
                val resolved = resolveProviderId(svc, m.id)
                when {
                    resolved != null -> listOf(resolved)
                    else -> providerByService[svc].orEmpty()
                }
            }.filter { it != m.id }.toSet()
            adj[m.id] = deps
        }

        val visited = mutableSetOf<String>()
        val inStack = mutableSetOf<String>()
        val stack = mutableListOf<String>()
        val cycles = mutableListOf<List<String>>()

        fun dfs(node: String) {
            visited += node
            inStack += node
            stack += node
            for (next in adj[node].orEmpty()) {
                if (next !in visited) {
                    dfs(next)
                } else if (next in inStack) {
                    val idx = stack.indexOf(next)
                    if (idx >= 0) cycles += (stack.subList(idx, stack.size) + next)
                }
            }
            stack.removeAt(stack.lastIndex)
            inStack -= node
        }

        for (m in activeManifests) {
            if (m.id !in visited) dfs(m.id)
        }
        return cycles
    }

    fun getViolationCount(pluginId: String): Int = violationCounts[pluginId] ?: 0
    fun isDegraded(pluginId: String): Boolean = degradedPlugins[pluginId] == true

    fun resetDegraded(pluginId: String) {
        violationCounts.remove(pluginId)
        if (degradedPlugins.remove(pluginId) != null) {
            publishServicesSnapshot()
            publishUiSnapshot()
            invalidateRender()
        }
    }

    private fun recordViolation(pluginId: String) {
        if (pluginId == PluginPermissionStore.HOST_SYSTEM_CALLER) return
        val count = violationCounts.merge(pluginId, 1) { old, inc -> old + inc } ?: 1
        if (count >= MAX_CONSECUTIVE_VIOLATIONS) {
            if (degradedPlugins.put(pluginId, true) == true) return
            publishServicesSnapshot()
            publishUiSnapshot()
            invalidateRender()
        }
    }

    private fun publishServicesSnapshot() {
        _servicesSnapshot.value = servicesByName.values.flatten().map { it.info() }
            .sortedWith(compareBy<RegisteredServiceInfo> { it.serviceName }.thenBy { it.pluginId })
    }

    private fun publishUiSnapshot() {
        _uiContributionsSnapshot.value = uiContributions.filter {
            !isDegraded(it.pluginId) && permissionStore.isGranted(it.pluginId, PluginPermission.UI_REGISTER)
        }.sortedWith(compareBy<RegisteredUiContribution> { it.contribution.order }.thenBy { it.pluginId })
    }

    companion object {
        const val MAX_CONSECUTIVE_VIOLATIONS = 5

        private val MODULE_PAGES = setOf(
            Services.APP_GUIDE_UI,
            Services.WECHAT_BANNER_UI, Services.WECHAT_INCOMING_UI,
            Services.SETTINGS_UI, Services.CREATION_UI, Services.WECHAT_UI, Services.CHARACTER_UI,
            Services.WORLDBOOK_UI, Services.EXTENSIONS_UI, Services.CHAT_PICKER_UI, Services.MEDIA_LIBRARY_UI, Services.LOG_UI,
        )
        val PAGE_SERVICES = MODULE_PAGES + setOf(Services.APP_HOME, Services.CHAT_UI)
        private val templatePermissions = setOf(
            PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE, PluginPermission.CHARACTER_READ, PluginPermission.PROMPT_MODIFY,
        )
        private val scriptPermissions = templatePermissions + PluginPermission.STORAGE
        private val sessionBoundQueries = setOf(
            Services.CHAT_TEXT,
            Services.CHAT_HISTORY, Services.CHAT_SESSION_CURRENT, Services.CHARACTER_CURRENT,
            Services.MEMORY_RECORD, Services.MEMORY_STATUS, Services.MEMORY_MANAGE,
            Services.MEMORY_RETRIEVE, Services.MEMORY_EMBED,
        )
        private val remoteLookups = setOf(Services.MEDIA_CONNECT, Services.LLM_MODELS, Services.MEMORY_EMBED)
        // These implementations actually perform storage or network IO. An offline
        // renderer never receives either permission merely by implementing the same service.
        private val nativeAccess = mapOf(
            Services.CHAT_TEXT to setOf(PluginPermission.STORAGE),
            Services.APP_STARTUP to setOf(PluginPermission.STORAGE, PluginPermission.SETTINGS_READ, PluginPermission.SERVICE_CALL),
            Services.APP_GUIDE_UI to setOf(PluginPermission.STORAGE, PluginPermission.SETTINGS_READ),
            Services.APP_UPDATE_CHECK to setOf(PluginPermission.NETWORK, PluginPermission.SERVICE_CALL),
            Services.WECHAT_INCOMING_UI to setOf(PluginPermission.MEDIA, PluginPermission.SERVICE_CALL),
            Services.WECHAT_BANNER_UI to setOf(PluginPermission.MEDIA),
            Services.CHARACTER_UI to setOf(PluginPermission.CHARACTER_READ, PluginPermission.CHARACTER_WRITE, PluginPermission.STORAGE),
            Services.WORLDBOOK_UI to setOf(PluginPermission.WORLDBOOK_READ, PluginPermission.WORLDBOOK_WRITE, PluginPermission.STORAGE),
            Services.CHAT_PICKER_UI to setOf(PluginPermission.CHARACTER_READ, PluginPermission.STORAGE,
                PluginPermission.SETTINGS_READ, PluginPermission.SERVICE_CALL, PluginPermission.CHAT_WRITE),
            Services.EXTENSIONS_UI to extensionGrants + PluginPermission.SERVICE_CALL,
            Services.MEDIA_LIBRARY_UI to setOf(PluginPermission.MEDIA, PluginPermission.CHAT_READ,
                PluginPermission.SERVICE_CALL, PluginPermission.STORAGE),
            Services.LOG_UI to setOf(PluginPermission.SETTINGS_MANAGE, PluginPermission.STORAGE),
            Services.SETTINGS_UI to setOf(PluginPermission.STORAGE, PluginPermission.SERVICE_CALL),
            Services.CREATION_UI to setOf(PluginPermission.STORAGE, PluginPermission.CREATION_READ, PluginPermission.SERVICE_CALL),
            Services.WECHAT_UI to setOf(PluginPermission.WECHAT_READ, PluginPermission.WECHAT_WRITE,
                PluginPermission.STORAGE, PluginPermission.CHAT_READ, PluginPermission.CHARACTER_READ, PluginPermission.SERVICE_CALL),
            // The native editor reads the card and directly edits existing messages and sessions.
            Services.CHAT_UI to setOf(PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE,
                PluginPermission.CHARACTER_READ, PluginPermission.STORAGE, PluginPermission.SERVICE_CALL),
            Services.MEDIA_LIBRARY to setOf(PluginPermission.STORAGE),
            Services.AUDIO_TTS to setOf(PluginPermission.NETWORK, PluginPermission.STORAGE, PluginPermission.MEDIA),
            Services.IMAGE_GENERATE to setOf(PluginPermission.NETWORK, PluginPermission.STORAGE),
            Services.MEDIA_GENERATE to setOf(PluginPermission.NETWORK, PluginPermission.STORAGE),
            Services.CREATION_GENERATE to setOf(PluginPermission.LLM_INVOKE, PluginPermission.NETWORK, PluginPermission.SERVICE_CALL),
            Services.LLM_GENERATE to setOf(PluginPermission.NETWORK, PluginPermission.LLM_INVOKE),
            Services.MEDIA_CONNECT to setOf(PluginPermission.NETWORK, PluginPermission.STORAGE),
            Services.MEMORY_EMBED to setOf(PluginPermission.NETWORK, PluginPermission.STORAGE),
            Services.LLM_MODELS to setOf(PluginPermission.NETWORK, PluginPermission.LLM_INVOKE),
            Services.SOCIAL_WECHAT_STATUS to setOf(PluginPermission.STORAGE),
            Services.SOCIAL_WECHAT_SYNC to setOf(PluginPermission.STORAGE),
            Services.WECHAT_STORY to setOf(PluginPermission.STORAGE),
        ) + phoneCommandServices.associateWith { setOf(PluginPermission.STORAGE, PluginPermission.SERVICE_CALL) }
        private val modulePermissions = mapOf(
            Services.APP_STARTUP to setOf(PluginPermission.SETTINGS_READ),
            Services.APP_UPDATE_CHECK to setOf(PluginPermission.NETWORK),
            Services.EXTENSIONS_MANAGE to setOf(PluginPermission.SETTINGS_MANAGE, PluginPermission.STORAGE),
            Services.WECHAT_BANNER_UI to setOf(PluginPermission.WECHAT_READ),
            Services.WECHAT_INCOMING_UI to setOf(PluginPermission.WECHAT_READ),
            Services.APP_TABS to setOf(PluginPermission.UI_REGISTER),
            Services.CARD_LAYOUT to setOf(PluginPermission.UI_REGISTER),
            Services.CHAT_TEXT to textPermissions,
            Services.CHAT_GESTURE to setOf(PluginPermission.UI_REGISTER, PluginPermission.CHAT_READ),
            Services.WECHAT_STORY to setOf(PluginPermission.WECHAT_READ, PluginPermission.CHAT_READ, PluginPermission.PROMPT_MODIFY),
            Services.WECHAT_WALLET to setOf(PluginPermission.WECHAT_READ),
            Services.WECHAT_CLOCK to setOf(PluginPermission.WECHAT_READ, PluginPermission.CHAT_READ),
            Services.WECHAT_AVATAR to setOf(PluginPermission.WECHAT_READ, PluginPermission.MEDIA),
            Services.WECHAT_RELATIONSHIP to setOf(PluginPermission.WECHAT_READ),
            Services.WECHAT_CALL to setOf(PluginPermission.WECHAT_READ),
            Services.WECHAT_PROXY to setOf(PluginPermission.WECHAT_READ, PluginPermission.WECHAT_WRITE),
            Services.WECHAT_CHAT to setOf(PluginPermission.WECHAT_READ, PluginPermission.WECHAT_WRITE),
            Services.MEDIA_LIBRARY to setOf(PluginPermission.MEDIA),
            Services.AUDIO_TTS to setOf(PluginPermission.MEDIA),
            Services.QUICK_REPLY_LIST to setOf(PluginPermission.STORAGE),
            Services.QUICK_REPLY_SAVE to setOf(PluginPermission.STORAGE),
            Services.QUICK_REPLY_EXECUTE to setOf(PluginPermission.STORAGE),
            Services.MEDIA_CONNECT to setOf(PluginPermission.MEDIA_MANAGE, PluginPermission.PROVIDER_MANAGE),
            Services.MEMORY_EMBED to setOf(PluginPermission.CHAT_READ, PluginPermission.LLM_INVOKE),
            Services.MEMORY_RECORD to setOf(PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE, PluginPermission.STORAGE),
            Services.MEMORY_RETRIEVE to setOf(PluginPermission.CHAT_READ, PluginPermission.STORAGE),
            Services.MEMORY_STATUS to setOf(PluginPermission.CHAT_READ, PluginPermission.STORAGE),
            Services.MEMORY_MANAGE to setOf(PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE, PluginPermission.STORAGE),
            Services.CHARACTER_CURRENT to setOf(PluginPermission.CHARACTER_READ),
            Services.CHARACTER_LIST to setOf(PluginPermission.CHARACTER_READ),
            Services.CHAT_SESSION_CURRENT to setOf(PluginPermission.CHAT_READ),
            Services.CHAT_HISTORY to setOf(PluginPermission.CHAT_READ),
            Services.CHAT_SEND to setOf(PluginPermission.CHAT_WRITE),
            Services.WORLDBOOK_LIST to setOf(PluginPermission.WORLDBOOK_READ),
            Services.PRESET_LIST to setOf(PluginPermission.PRESET_READ),
            Services.THEME_CURRENT to setOf(PluginPermission.SETTINGS_READ),
            Services.VARIABLES_GET to setOf(PluginPermission.CHAT_READ),
            Services.VARIABLES_SET to setOf(PluginPermission.CHAT_WRITE),
            Services.SOCIAL_WECHAT_STATUS to setOf(PluginPermission.WECHAT_READ),
            Services.SOCIAL_WECHAT_SYNC to setOf(PluginPermission.WECHAT_READ, PluginPermission.WECHAT_WRITE, PluginPermission.CHAT_READ),
            Services.IMAGE_GENERATE to setOf(PluginPermission.MEDIA),
            Services.MEDIA_GENERATE to setOf(PluginPermission.MEDIA),
            Services.COMPAT_ST to scriptPermissions,
            Services.COMPAT_TAVERN_HELPER to scriptPermissions,
            Services.COMPAT_EJS to templatePermissions,
            Services.COMPAT_MVU to templatePermissions,
            Services.SETTINGS_READ to setOf(PluginPermission.SETTINGS_READ),
            Services.SETTINGS_WRITE to setOf(PluginPermission.SETTINGS_WRITE),
        )
        private val STRICT_BINDINGS = modulePermissions.keys + setOf(
            Services.CHAT_ENGINE, Services.LLM_GENERATE, Services.LLM_MODELS, Services.CREATION_GENERATE,
        )

        /** 核心业务服务的每个提供者都需要用户授予 service.replace。 */
        val CORE_REPLACEABLE_SERVICES: Set<String> = PAGE_SERVICES + STRICT_BINDINGS + Services.PROMPT_BUILD

        // Eligibility is queried on every dispatch. Compute the immutable sets once and use
        // the same data for service selection and the user-facing connection directory.
        private val standardGrants = CORE_REPLACEABLE_SERVICES.associateWith { service ->
            buildSet {
                addAll(modulePermissions[service].orEmpty())
                if (service in PAGE_SERVICES) add(PluginPermission.UI_REGISTER)
                add(PluginPermission.SERVICE_REPLACE)
            }
        }
        internal fun requiredProviderGrants(service: String): Set<PluginPermission> =
            standardGrants[service].orEmpty()

        private val nativeGrants = standardGrants.mapValues { (service, grants) ->
            grants + nativeAccess[service].orEmpty()
        }
    }
}
