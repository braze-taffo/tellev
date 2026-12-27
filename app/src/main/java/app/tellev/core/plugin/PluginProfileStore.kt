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

/**
 * 单个插件配置方案（Profile，参考 DeepSeek Harness 的 Profile 组合概念）。
 *
 * - [enabledPlugins]: 启用的插件 ID 集合
 * - [globalConnections]: 全局服务连接映射（serviceName -> providerPluginId）
 * - [consumerConnections]: 按消费者定向绑定映射（consumerPluginId -> (serviceName -> providerPluginId)）
 *   例如：`tellev.chat-engine -> llm.generate -> tellev.provider.deepseek`
 *        `tellev.wechat      -> llm.generate -> tellev.provider.gemini`
 * - [pipelineOrderOverrides]: 高级用户可选的处理管线顺序覆盖（stage -> ordered pluginIds）
 */
@Serializable
data class PluginProfile(
    val id: String,
    val name: String,
    val description: String = "",
    val builtIn: Boolean = false,
    val enabledPlugins: Set<String> = emptySet(),
    val globalConnections: Map<String, String> = emptyMap(),
    val consumerConnections: Map<String, Map<String, String>> = emptyMap(),
    val pipelineOrderOverrides: Map<String, List<String>> = emptyMap(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    // Per-service fallback stack for automatic replacements. A null entry restores auto selection.
    val previousProviders: Map<String, List<String?>> = emptyMap(),
)

/**
 * 脱敏可导出的配置方案格式（绝不包含 API Key、聊天数据或敏感权限授权）。
 */
@Serializable
data class ExportedPluginProfile(
    val formatVersion: Int = 1,
    val hostVersion: String = PluginPlatformConstants.HOST_VERSION,
    val name: String,
    val description: String = "",
    val enabled: List<String>,
    val connections: Map<String, String>,
    val consumerConnections: Map<String, Map<String, String>> = emptyMap(),
    val pipelineOrderOverrides: Map<String, List<String>> = emptyMap(),
)

@Serializable
data class PersistedProfileState(
    val version: Int = 1,
    val activeProfileId: String = DEFAULT_PROFILE_ID,
    val profiles: Map<String, PluginProfile> = emptyMap(),
    val consecutiveBootFailures: Int = 0,
    val recoveryModeRequested: Boolean = false,
    val lastBootError: String? = null,
) {
    companion object {
        const val DEFAULT_PROFILE_ID = "official.standard"
    }
}

/**
 * 插件配置方案与服务连接持久化管理器。
 */
class PluginProfileStore(
    private val stateDir: Path,
    private val journalWriter: JournaledFileWriter = JournaledFileWriter(stateDir),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val filePath: Path = stateDir.resolve("profiles.json")
    private val _state = MutableStateFlow(PersistedProfileState())
    val state: StateFlow<PersistedProfileState> = _state.asStateFlow()

    internal var onChange: ((PluginProfile, PluginProfile) -> Unit)? = null

    private fun publish(next: PersistedProfileState) {
        val previous = activeProfile()
        _state.value = next
        val active = activeProfile()
        if (previous != active) onChange?.invoke(previous, active)
    }

    @Synchronized
    fun load(defaultProfile: PluginProfile): PersistedProfileState {
        Files.createDirectories(stateDir)
        journalWriter.recover()
        val loaded = if (Files.isRegularFile(filePath)) {
            runCatching {
                json.decodeFromString(PersistedProfileState.serializer(), filePath.readText())
            }.getOrNull()
        } else {
            null
        }
        val normalized = if (loaded == null || loaded.profiles.isEmpty()) {
            PersistedProfileState(
                version = 2,
                activeProfileId = defaultProfile.id,
                profiles = mapOf(defaultProfile.id to defaultProfile),
            )
        } else {
            val profiles = loaded.profiles.toMutableMap()
            if (defaultProfile.id !in profiles) {
                profiles[defaultProfile.id] = defaultProfile
            }
            val activeId = if (loaded.activeProfileId in profiles) loaded.activeProfileId else defaultProfile.id
            if (loaded.version < 2 && defaultProfile.builtIn) {
                val current = profiles.getValue(defaultProfile.id)
                val added = defaultProfile.enabledPlugins.filter { it.startsWith(MODULE_PREFIX) }
                // Keep existing grants, off switches, custom profiles and manual JS bindings intact.
                fun migrated(routes: Map<String, String>) = routes.mapValues { (service, provider) ->
                    if (service in setOf(PluginPlatformConstants.Services.SOCIAL_WECHAT_SYNC,
                            PluginPlatformConstants.Services.SOCIAL_WECHAT_STATUS) &&
                        provider == "tellev.wechat" && moduleId(service) in added
                    ) moduleId(service) else provider
                }
                val consumers = current.consumerConnections.mapValues { migrated(it.value) }.toMutableMap()
                // Controls now belong to the chat page. Keep an explicit page binding ahead of the old engine choice.
                val memory = consumers["tellev.chat-engine"].orEmpty().filterKeys {
                    it == PluginPlatformConstants.Services.MEMORY_STATUS || it == PluginPlatformConstants.Services.MEMORY_MANAGE
                }
                if (memory.isNotEmpty()) consumers["tellev.chat-ui"] = memory + consumers["tellev.chat-ui"].orEmpty()
                profiles[defaultProfile.id] = current.copy(
                    enabledPlugins = current.enabledPlugins + added,
                    globalConnections = migrated(current.globalConnections),
                    consumerConnections = consumers,
                )
            }
            loaded.copy(version = maxOf(2, loaded.version), activeProfileId = activeId, profiles = profiles)
        }
        if (normalized != loaded) persistLocked(normalized)
        publish(normalized)
        return normalized
    }

    fun activeProfile(): PluginProfile {
        val s = _state.value
        return s.profiles[s.activeProfileId]
            ?: s.profiles.values.firstOrNull()
            ?: PluginProfile(id = PersistedProfileState.DEFAULT_PROFILE_ID, name = "标准酒馆")
    }

    @Synchronized
    fun updateActiveProfile(transform: (PluginProfile) -> PluginProfile): PluginProfile {
        val current = _state.value
        val active = activeProfile()
        val updated = transform(active).copy(updatedAtMs = System.currentTimeMillis())
        val next = current.copy(profiles = current.profiles + (updated.id to updated))
        persistLocked(next)
        publish(next)
        return updated
    }

    @Synchronized
    fun setPluginEnabled(pluginId: String, enabled: Boolean): PluginProfile =
        updateActiveProfile { profile ->
            val nextSet = if (enabled) profile.enabledPlugins + pluginId else profile.enabledPlugins - pluginId
            val next = profile.copy(enabledPlugins = nextSet)
            if (enabled) next else next.restoreReplacedServices(pluginId)
        }

    internal fun applyServices(profileId: String, pluginId: String, services: Set<String>) =
        updateActiveProfile { current ->
            check(current.id == profileId)
            val profile = current.restoreReplacedServices(pluginId, keep = services)
            val previous = profile.previousProviders.toMutableMap()
            val connections = profile.globalConnections.toMutableMap()
            for (service in services) {
                if (connections[service] == pluginId) continue
                previous[service] = (previous[service].orEmpty() - pluginId) + connections[service]
                connections[service] = pluginId
            }
            profile.copy(globalConnections = connections, previousProviders = previous)
        }

    private fun PluginProfile.restoreReplacedServices(
        pluginId: String,
        keep: Set<String> = emptySet(),
    ): PluginProfile {
        if (previousProviders.isEmpty()) return this
        val history = previousProviders.toMutableMap()
        val connections = globalConnections.toMutableMap()
        for ((service, stack) in previousProviders) {
            if (service in keep) continue
            if (connections[service] != pluginId) {
                if (pluginId in stack) history[service] = stack - pluginId
                continue
            }
            val available = stack.filter { it == null || it in enabledPlugins }
            val fallback = available.lastOrNull()
            if (fallback == null) connections.remove(service) else connections[service] = fallback
            if (available.size <= 1) history.remove(service) else history[service] = available.dropLast(1)
        }
        return copy(globalConnections = connections, previousProviders = history)
    }

    @Synchronized
    fun setGlobalConnection(serviceName: String, providerPluginId: String?): PluginProfile =
        updateActiveProfile { profile ->
            val nextMap = profile.globalConnections.toMutableMap()
            if (providerPluginId.isNullOrBlank()) nextMap.remove(serviceName) else nextMap[serviceName] = providerPluginId
            profile.copy(globalConnections = nextMap, previousProviders = profile.previousProviders - serviceName)
        }

    @Synchronized
    fun setConsumerConnection(
        consumerPluginId: String,
        serviceName: String,
        providerPluginId: String?,
    ): PluginProfile = updateActiveProfile { profile ->
        val nextAll = profile.consumerConnections.toMutableMap()
        val perConsumer = nextAll[consumerPluginId]?.toMutableMap() ?: linkedMapOf()
        if (providerPluginId.isNullOrBlank()) {
            perConsumer.remove(serviceName)
        } else {
            perConsumer[serviceName] = providerPluginId
        }
        if (perConsumer.isEmpty()) {
            nextAll.remove(consumerPluginId)
        } else {
            nextAll[consumerPluginId] = perConsumer
        }
        profile.copy(consumerConnections = nextAll)
    }

    @Synchronized
    fun saveProfileAs(id: String, name: String, description: String = ""): PluginProfile {
        val current = _state.value
        val copy = activeProfile().copy(
            id = id,
            name = name,
            description = description,
            builtIn = false,
            updatedAtMs = System.currentTimeMillis(),
        )
        val next = current.copy(
            activeProfileId = id,
            profiles = current.profiles + (id to copy),
        )
        publish(next)
        persistLocked(next)
        return copy
    }

    @Synchronized
    fun switchProfile(profileId: String): PluginProfile? {
        val current = _state.value
        val target = current.profiles[profileId] ?: return null
        val next = current.copy(activeProfileId = profileId)
        publish(next)
        persistLocked(next)
        return target
    }

    @Synchronized
    fun deleteProfile(profileId: String): Boolean {
        val current = _state.value
        val target = current.profiles[profileId] ?: return false
        if (target.builtIn || profileId == PersistedProfileState.DEFAULT_PROFILE_ID) return false
        val remaining = current.profiles - profileId
        val nextActive = if (current.activeProfileId == profileId) {
            PersistedProfileState.DEFAULT_PROFILE_ID
        } else {
            current.activeProfileId
        }
        val next = current.copy(activeProfileId = nextActive, profiles = remaining)
        publish(next)
        persistLocked(next)
        return true
    }

    /**
     * 恢复官方默认配置：先将当前配置自动备份为时间戳文件供排查，再切换并重置为默认组合。
     * 绝不触碰任何聊天记录、角色卡或插件业务数据。
     */
    @Synchronized
    fun resetToDefaultWithBackup(officialDefault: PluginProfile): Path? {
        val backupPath = runCatching {
            if (Files.isRegularFile(filePath)) {
                val backup = stateDir.resolve("profiles.backup.${System.currentTimeMillis()}.json")
                Files.copy(filePath, backup)
                backup
            } else {
                null
            }
        }.getOrNull()

        val current = _state.value
        val nextProfiles = current.profiles.toMutableMap()
        nextProfiles[officialDefault.id] = officialDefault.copy(updatedAtMs = System.currentTimeMillis())
        val next = current.copy(
            activeProfileId = officialDefault.id,
            profiles = nextProfiles,
            consecutiveBootFailures = 0,
            recoveryModeRequested = false,
            lastBootError = null,
        )
        publish(next)
        persistLocked(next)
        return backupPath
    }

    @Synchronized
    fun recordBootFailure(error: String) {
        val current = _state.value
        val failures = current.consecutiveBootFailures + 1
        val next = current.copy(
            consecutiveBootFailures = failures,
            recoveryModeRequested = failures >= 2 || current.recoveryModeRequested,
            lastBootError = error,
        )
        publish(next)
        persistLocked(next)
    }

    @Synchronized
    fun markBootSuccess() {
        val current = _state.value
        if (current.consecutiveBootFailures == 0 && !current.recoveryModeRequested && current.lastBootError == null) {
            return
        }
        val next = current.copy(
            consecutiveBootFailures = 0,
            recoveryModeRequested = false,
            lastBootError = null,
        )
        publish(next)
        persistLocked(next)
    }

    @Synchronized
    fun setRecoveryModeRequested(requested: Boolean, reason: String? = null) {
        val current = _state.value
        val next = current.copy(
            recoveryModeRequested = requested,
            lastBootError = reason ?: current.lastBootError,
        )
        publish(next)
        persistLocked(next)
    }

    /** 导出脱敏配置 JSON（不含密钥、私人数据与敏感权限）。 */
    fun exportProfileJson(profileId: String = _state.value.activeProfileId): String {
        val profile = _state.value.profiles[profileId] ?: activeProfile()
        val exported = ExportedPluginProfile(
            name = profile.name,
            description = profile.description,
            enabled = profile.enabledPlugins.sorted(),
            connections = profile.globalConnections.toSortedMap(),
            consumerConnections = profile.consumerConnections.mapValues { it.value.toSortedMap() }.toSortedMap(),
            pipelineOrderOverrides = profile.pipelineOrderOverrides,
        )
        return json.encodeToString(ExportedPluginProfile.serializer(), exported)
    }

    @Synchronized
    fun importProfileJson(id: String, rawJson: String): PluginProfile {
        val exported = json.decodeFromString(ExportedPluginProfile.serializer(), rawJson)
        val profile = PluginProfile(
            id = id,
            name = exported.name.ifBlank { id },
            description = exported.description,
            builtIn = false,
            enabledPlugins = exported.enabled.toSet(),
            globalConnections = exported.connections,
            consumerConnections = exported.consumerConnections,
            pipelineOrderOverrides = exported.pipelineOrderOverrides,
        )
        val current = _state.value
        val next = current.copy(profiles = current.profiles + (id to profile))
        publish(next)
        persistLocked(next)
        return profile
    }

    private fun persistLocked(state: PersistedProfileState) {
        Files.createDirectories(stateDir)
        val raw = json.encodeToString(PersistedProfileState.serializer(), state)
        journalWriter.write(filePath, raw.toByteArray(Charsets.UTF_8))
    }
}
