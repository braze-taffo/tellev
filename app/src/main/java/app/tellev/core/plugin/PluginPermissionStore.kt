package app.tellev.core.plugin

import app.tellev.core.storage.JournaledFileWriter
import kotlin.io.path.readText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

@Serializable
data class PluginPermissionRecord(
    val pluginId: String,
    val granted: Set<PluginPermission> = emptySet(),
    val denied: Set<PluginPermission> = emptySet(),
    val updatedAtMs: Long = 0L,
)

@Serializable
private data class PersistedPermissions(
    val version: Int = 1,
    val recovered: Boolean = false,
    val records: Map<String, PluginPermissionRecord> = emptyMap(),
)

/**
 * 统一插件权限管理器。
 *
 * 规则：
 * 1. 安装、启用与权限授予严格分离。
 * 2. 权限由清单、实际授权和操作共同决定，来源标记不授予权限。
 * 3. 用户可审阅推荐方案。未选择的敏感权限、升级新增权限默认拒绝。
 * 4. 首次读写前自动从磁盘加载既有记录，防止初始化顺序误覆盖已持久化授权。
 * 5. 权限变更即时生效，并同步触发所有撤销监听器以撤销相关授权资源句柄与运行时能力。
 */
class PluginPermissionStore(
    private val stateDir: Path,
    private val journalWriter: JournaledFileWriter = JournaledFileWriter(stateDir),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val filePath: Path = stateDir.resolve("permissions.json")
    private val ioLock = Any()
    private val records = ConcurrentHashMap<String, PluginPermissionRecord>()
    private val _state = MutableStateFlow<Map<String, PluginPermissionRecord>>(emptyMap())
    val state: StateFlow<Map<String, PluginPermissionRecord>> = _state.asStateFlow()

    @Volatile
    private var loaded: Boolean = false
    private var recovered = false

    private val revocationListeners = CopyOnWriteArrayList<(pluginId: String, permission: PluginPermission) -> Unit>()
    private val changeListeners = CopyOnWriteArrayList<(pluginId: String, permission: PluginPermission, granted: Boolean) -> Unit>()

    var onPermissionRevoked: ((pluginId: String, permission: PluginPermission) -> Unit)? = null

    fun addRevocationListener(listener: (pluginId: String, permission: PluginPermission) -> Unit) {
        revocationListeners.add(listener)
    }

    fun addChangeListener(listener: (pluginId: String, permission: PluginPermission, granted: Boolean) -> Unit) {
        changeListeners.add(listener)
    }

    fun load() {
        synchronized(ioLock) {
            loadLocked()
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(ioLock) {
            if (!loaded) {
                loadLocked()
            }
        }
    }

    private fun loadLocked() {
        Files.createDirectories(stateDir)
        journalWriter.recover()
        val persisted = if (Files.notExists(filePath)) {
            PersistedPermissions(recovered = Files.newDirectoryStream(stateDir, "permissions.corrupt-*.json").use { it.iterator().hasNext() })
        } else {
            val raw = filePath.readText()
            try {
                json.decodeFromString(PersistedPermissions.serializer(), raw).also { value ->
                    require(value.version == 1 && value.records.all { (id, record) ->
                        id == record.pluginId && record.granted.intersect(record.denied).isEmpty()
                    })
                }
            } catch (invalid: IllegalArgumentException) {
                // Keep the original bytes. A failed backup must prevent any further writes.
                Files.move(filePath, stateDir.resolve("permissions.corrupt-" + java.util.UUID.randomUUID() + ".json"))
                PersistedPermissions(recovered = true)
            }
        }
        recovered = persisted.recovered
        records.clear()
        records.putAll(persisted.records)
        publishSnapshot()
        loaded = true
    }

    internal fun unreviewed(manifest: PluginManifest): Set<PluginPermission> = synchronized(ioLock) {
        if (!loaded) loadLocked()
        if (recovered) return@synchronized emptySet()
        val known = records[manifest.id]
        manifest.permissions.toSet() - DEFAULT_LOW_RISK_PERMS - known?.granted.orEmpty() - known?.denied.orEmpty()
    }

    /** Only newly declared permissions can use this decision. Existing choices always win. */
    fun ensureInitialized(manifest: PluginManifest, approved: Set<PluginPermission> = emptySet()) =
        initializeAll(listOf(manifest), mapOf(manifest.id to approved))

    /** One review is a single durable choice, including when Android stops the app mid-startup. */
    internal fun initializeAll(manifests: List<PluginManifest>, approved: Map<String, Set<PluginPermission>>) {
        synchronized(ioLock) {
            if (!loaded) loadLocked()
            val next = records.toMutableMap()
            for (manifest in manifests) {
                val current = records[manifest.id]
                val declared = manifest.permissions.toSet()
                val known = current?.granted.orEmpty() + current?.denied.orEmpty()
                val selected = if (recovered) emptySet() else approved[manifest.id].orEmpty()
                val granted = current?.granted.orEmpty().intersect(declared) +
                    (declared - known).intersect(DEFAULT_LOW_RISK_PERMS + selected)
                val denied = declared - granted
                if (current != null && current.granted == granted && current.denied == denied) continue
                next[manifest.id] = PluginPermissionRecord(
                    pluginId = manifest.id, granted = granted, denied = denied, updatedAtMs = System.currentTimeMillis(),
                )
            }
            if (next != records) persistLocked(next)
        }
    }

    fun isGranted(pluginId: String, permission: PluginPermission): Boolean {
        if (pluginId == HOST_SYSTEM_CALLER) return true
        ensureLoaded()
        return records[pluginId]?.granted?.contains(permission) == true
    }

    fun requirePermission(pluginId: String, permission: PluginPermission) {
        if (!isGranted(pluginId, permission)) {
            throw PluginPermissionDeniedException(pluginId, permission)
        }
    }

    /**
     * 校验跨插件调用时的权限与能力委托，防止低权限插件通过调用其他插件间接绕过敏感权限。
     * [callerChain] 为真实的上游调用方插件 ID 链（不包含 `providerId:serviceName` 跳点字符串）。
     */
    fun requireCallChainPermission(
        callerPluginId: String,
        callerChain: List<String>,
        permission: PluginPermission,
    ) {
        requirePermission(callerPluginId, permission)
        for (ancestor in callerChain) {
            val ancestorPluginId = ancestor.substringBefore(':')
            if (ancestorPluginId.isNotBlank() &&
                ancestorPluginId != HOST_SYSTEM_CALLER &&
                !isGranted(ancestorPluginId, permission)
            ) {
                throw PluginPermissionDeniedException(
                    ancestorPluginId,
                    permission,
                    "调用链中的上游插件 $ancestorPluginId 未获得权限 ${permission.wireName}，禁止通过代理绕过权限控制",
                )
            }
        }
    }

    fun grant(pluginId: String, permission: PluginPermission) = grantAll(pluginId, listOf(permission))

    fun grantAll(pluginId: String, permissions: Collection<PluginPermission>) =
        grantSelected(mapOf(pluginId to permissions.toSet()))

    internal fun grantSelected(choices: Map<String, Set<PluginPermission>>) {
        synchronized(ioLock) {
            if (!loaded) loadLocked()
            val next = records.toMutableMap()
            for ((id, selected) in choices) {
                if (selected.isEmpty()) continue
                val current = records[id] ?: PluginPermissionRecord(id)
                next[id] = current.copy(
                    granted = current.granted + selected, denied = current.denied - selected,
                    updatedAtMs = System.currentTimeMillis(),
                )
            }
            if (next != records) persistLocked(next)
        }
        for ((id, selected) in choices) for (permission in selected) {
            for (listener in changeListeners) runCatching { listener(id, permission, true) }
        }
    }

    fun revoke(pluginId: String, permission: PluginPermission) {
        synchronized(ioLock) {
            if (!loaded) loadLocked()
            val current = records[pluginId] ?: PluginPermissionRecord(pluginId)
            records[pluginId] = current.copy(
                granted = current.granted - permission,
                denied = current.denied + permission,
                updatedAtMs = System.currentTimeMillis(),
            )
            persistLocked()
        }
        onPermissionRevoked?.invoke(pluginId, permission)
        for (listener in revocationListeners) {
            runCatching { listener(pluginId, permission) }
        }
        for (listener in changeListeners) {
            runCatching { listener(pluginId, permission, false) }
        }
    }

    fun getRecord(pluginId: String): PluginPermissionRecord {
        ensureLoaded()
        return records[pluginId] ?: PluginPermissionRecord(pluginId)
    }

    /** 卸载后清除授权，保留数据不代表同意下一次安装。 */
    fun removePlugin(pluginId: String) {
        synchronized(ioLock) {
            if (!loaded) loadLocked()
            records.remove(pluginId)
            persistLocked()
        }
    }

    private fun persistLocked(next: Map<String, PluginPermissionRecord> = records.toMap()) {
        Files.createDirectories(stateDir)
        val payload = json.encodeToString(
            PersistedPermissions.serializer(),
            PersistedPermissions(records = next, recovered = recovered),
        )
        journalWriter.write(filePath, payload.toByteArray(Charsets.UTF_8))
        records.putAll(next)
        publishSnapshot()
    }

    private fun publishSnapshot() {
        _state.value = records.toMap()
    }

    companion object {
        const val HOST_SYSTEM_CALLER = "__host__"

        private val DEFAULT_LOW_RISK_PERMS = setOf(
            PluginPermission.STORAGE,
            PluginPermission.EVENTS,
            PluginPermission.SERVICE_CALL,
            PluginPermission.UI_REGISTER,
        )
    }
}
