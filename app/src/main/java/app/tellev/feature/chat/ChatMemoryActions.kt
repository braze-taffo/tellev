package app.tellev.feature.chat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.memory.MemoryMode
import app.tellev.core.memory.MemoryRecord
import app.tellev.core.memory.MemoryService
import app.tellev.core.memory.withMemoryMode
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants
import app.tellev.core.plugin.builtin.ChatEngineCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal fun parseMemoryRecordsFromJson(array: JsonArray?): List<MemoryRecord>? {
    if (array == null) return null
    return array.mapNotNull { elem ->
        val obj = elem as? JsonObject ?: return@mapNotNull null
        fun field(name: String) = obj[name] as? JsonPrimitive
        fun strings(name: String) = (obj[name] as? JsonArray)?.mapNotNull {
            (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content?.takeIf(String::isNotBlank)
        }
        val manual = field("manual")?.booleanOrNull == true
        // Older keyword-memory versions supplied only the single message ID.
        val sources = if (manual) emptyList() else strings("sourceIds")?.distinct()
            ?: listOfNotNull(field("sourceMessageId")?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank))
        MemoryRecord(
            id = field("id")?.contentOrNull ?: return@mapNotNull null,
            kind = field("kind")?.contentOrNull ?: "fact",
            text = field("text")?.contentOrNull ?: return@mapNotNull null,
            subject = field("subject")?.contentOrNull.orEmpty(),
            tags = strings("tags").orEmpty(),
            sourceIds = sources,
            importance = field("importance")?.intOrNull ?: 3,
            active = field("active")?.booleanOrNull ?: true,
            manual = manual,
            createdAtMillis = field("createdAtMillis")?.longOrNull ?: 0L,
        )
    }
}

/** Memory mode, maintenance and progress for the selected conversation (routed via PluginHub when present). */
internal class ChatMemoryActions(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ChatUiState>,
    private val sessionRuntime: ChatSessionRuntime,
    private val memoryService: MemoryService,
    private val pluginHub: PluginHub? = null,
) {
    private data class StatusRoute(val provider: String? = null, val retrievalOnly: Boolean = false)

    private fun PluginHub.statusRoute(): StatusRoute {
        val actor = ChatEngineCommand.CHAT_UI
        if (!isPluginEnabled(actor) || !permissionStore.isGranted(actor, PluginPermission.CHAT_READ) ||
            !permissionStore.isGranted(actor, PluginPermission.SERVICE_CALL)
        ) return StatusRoute()
        val service = PluginPlatformConstants.Services.MEMORY_STATUS
        val selected = resolveProviderId(service, actor)
        // Retrieval-only implementations have no status RPC. A denied or broken connection is different.
        val retrievalOnly = selected == null && binding(service, actor) == null && listProviders(service).isEmpty() &&
            resolveProviderId(PluginPlatformConstants.Services.MEMORY_RETRIEVE, actor) != null
        return StatusRoute(selected, retrievalOnly)
    }

    fun observeConnections() {
        val hub = pluginHub ?: return
        scope.launch {
            combine(hub.profileStore.state, hub.permissionStore.state, hub.servicesSnapshot) { _, _, _ ->
                hub.statusRoute()
            }.distinctUntilChanged().collect { refreshMemory() }
        }
    }

    /** First explicit choice wins; existing and new chats use the same path. */
    fun selectMemoryMode(mode: MemoryMode) {
        scope.launch {
            sessionRuntime.sessionTransitions.withLock {
                val session = uiState.value.currentSession ?: return@withLock
                if (MemoryMode.of(session) != null) return@withLock
                try {
                    val selected = session.withMemoryMode(mode)
                    sessionRuntime.persistSessionMutation(session, selected) { updated ->
                        uiState.update { state ->
                            if (state.currentSession?.id == updated.id) state.copy(currentSession = updated) else state
                        }
                    }
                    if (pluginHub != null) {
                        if (mode != MemoryMode.NONE && pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_MANAGE)) {
                            pluginHub.call(
                                callerPluginId = ChatEngineCommand.CHAT_UI,
                                serviceName = PluginPlatformConstants.Services.MEMORY_MANAGE,
                                params = buildJsonObject {
                                    put("action", "initialize")
                                    put("sessionId", session.id)
                                    put("mode", mode.name)
                                },
                                sessionId = session.id,
                            )
                        }
                    } else if (mode != MemoryMode.NONE) {
                        memoryService.initialize(uiState.value.currentSession ?: selected, mode)
                    }
                    refreshMemory(session.id)
                    resumePendingMemory(session.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    uiState.update { it.copy(error = UiStrings.get(S.chatvm_save_memory_mode_failed, e.message)) }
                }
            }
        }
    }

    fun refreshMemory(sessionId: String? = null, failure: String? = null) {
        val id = sessionId ?: uiState.value.currentSession?.id ?: return
        scope.launch {
            if (pluginHub != null) {
                val route = pluginHub.statusRoute()
                fun clear(message: String? = null) {
                    uiState.update { state ->
                        if (state.currentSession?.id != id) state else state.copy(
                            memoryRecords = emptyList(),
                            memoryNeedsRebuild = false,
                            memoryStatus = failure ?: message,
                            memoryPluginEnabled = route.retrievalOnly,
                            memoryVectorEnabled = false,
                        )
                    }
                }
                if (route.provider == null) {
                    clear()
                    return@launch
                }
                val statusJson = try {
                    pluginHub.call(
                        callerPluginId = ChatEngineCommand.CHAT_UI,
                        serviceName = PluginPlatformConstants.Services.MEMORY_STATUS,
                        params = buildJsonObject { put("sessionId", id) },
                        sessionId = id,
                        explicitProviderPluginId = route.provider,
                    ).jsonObject
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (pluginHub.statusRoute() == route) clear(failure.message)
                    return@launch
                }
                if (pluginHub.statusRoute() != route) return@launch
                val records = parseMemoryRecordsFromJson(statusJson["records"] as? JsonArray).orEmpty()
                uiState.update { state ->
                    if (state.currentSession?.id != id) state else state.copy(
                        memoryRecords = records,
                        memoryNeedsRebuild = statusJson["needsRebuild"]?.jsonPrimitive?.booleanOrNull == true,
                        memoryStatus = failure ?: statusJson["status"]?.jsonPrimitive?.contentOrNull,
                        memoryPluginEnabled = statusJson["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                        memoryVectorEnabled = statusJson["vectorEnabled"]?.jsonPrimitive?.booleanOrNull == true,
                    )
                }
                return@launch
            }
            val document = runCatching { memoryService.store.read(id) }.getOrNull()
            val settings = runCatching { memoryService.settings.read() }.getOrNull()
            uiState.update { state ->
                if (state.currentSession?.id != id) state else state.copy(
                    memoryRecords = document?.records.orEmpty(),
                    memoryNeedsRebuild = document?.needsRebuild == true,
                    memoryStatus = failure ?: document?.error ?: document?.stage,
                    memoryPluginEnabled = settings?.enabled == true,
                    memoryVectorEnabled = settings?.vectorEnabled == true,
                )
            }
        }
    }

    fun rebuildMemory() = maintain("rebuild", S.chatvm_memory_rebuild_failed) { id, progress ->
        memoryService.processPending(id, flushIdle = true, rebuild = true, progress = progress)
    }

    fun retryMemory() = maintain("retry", S.chatvm_memory_retry_failed) { id, progress ->
        memoryService.processPending(id, force = true, progress = progress)
    }

    fun rebuildMemoryVectors() = maintain("rebuild_vectors", S.chatvm_memory_vectors_failed) { id, progress ->
        memoryService.rebuildVectors(id, progress)
    }

    fun resumePendingMemory(sessionId: String) = maintain("resume", S.chatvm_memory_resume_failed, sessionId) { id, progress ->
        memoryService.processPending(id, flushIdle = true, progress = progress)
    }

    private fun maintain(
        action: String,
        failureKey: String,
        sessionId: String? = uiState.value.currentSession?.id,
        local: suspend (String, (String) -> Unit) -> Unit,
    ) {
        val id = sessionId ?: return
        scope.launch {
            val progress: (String) -> Unit = { stage ->
                uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
            }
            try {
                if (pluginHub == null) {
                    local(id, progress)
                } else {
                    if (!pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_MANAGE)) return@launch
                    val result = pluginHub.call(
                        callerPluginId = ChatEngineCommand.CHAT_UI,
                        serviceName = PluginPlatformConstants.Services.MEMORY_MANAGE,
                        params = buildJsonObject { put("action", action); put("sessionId", id) },
                        sessionId = id,
                        onProgress = progress,
                    ).jsonObject
                    result["status"]?.jsonPrimitive?.contentOrNull?.let(progress)
                }
                refreshMemory(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                // Recover records saved before the interruption without hiding the failure
                // behind the last intermediate stage returned by memory.status.
                refreshMemory(id, failure = UiStrings.get(failureKey, e.message))
            }
        }
    }

    fun correctMemory(recordId: String, newText: String?) {
        val id = uiState.value.currentSession?.id ?: return
        scope.launch {
            try {
                if (pluginHub != null) {
                    if (!pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_MANAGE)) return@launch
                    pluginHub.call(
                        callerPluginId = ChatEngineCommand.CHAT_UI,
                        serviceName = PluginPlatformConstants.Services.MEMORY_MANAGE,
                        params = buildJsonObject {
                            put("action", "correct")
                            put("sessionId", id)
                            put("recordId", recordId)
                            if (newText != null) put("text", newText)
                        },
                        sessionId = id,
                    )
                } else {
                    memoryService.correct(id, recordId, newText)
                }
                refreshMemory(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                uiState.update {
                    if (it.currentSession?.id == id) it.copy(error = UiStrings.get(S.chatvm_memory_correct_failed, e.message))
                    else it
                }
            }
        }
    }
}
