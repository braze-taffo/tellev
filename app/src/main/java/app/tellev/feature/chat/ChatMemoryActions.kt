package app.tellev.feature.chat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.memory.MemoryMode
import app.tellev.core.memory.MemoryRecord
import app.tellev.core.memory.MemoryService
import app.tellev.core.memory.withMemoryMode
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val text = obj["text"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val kind = obj["kind"]?.jsonPrimitive?.contentOrNull ?: "fact"
        val subject = obj["subject"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val tags = (obj["tags"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
        val importance = obj["importance"]?.jsonPrimitive?.intOrNull ?: 3
        val active = obj["active"]?.jsonPrimitive?.booleanOrNull ?: true
        val manual = obj["manual"]?.jsonPrimitive?.booleanOrNull ?: false
        val createdAt = obj["createdAtMillis"]?.jsonPrimitive?.longOrNull ?: 0L
        MemoryRecord(
            id = id,
            kind = kind,
            text = text,
            subject = subject,
            tags = tags,
            importance = importance,
            active = active,
            manual = manual,
            createdAtMillis = createdAt,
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
                                callerPluginId = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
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
                } catch (e: Exception) {
                    uiState.update { it.copy(error = UiStrings.get(S.chatvm_save_memory_mode_failed, e.message)) }
                }
            }
        }
    }

    fun refreshMemory(sessionId: String? = null) {
        val id = sessionId ?: uiState.value.currentSession?.id ?: return
        scope.launch {
            if (pluginHub != null) {
                if (!pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_STATUS) &&
                    !pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_RETRIEVE)
                ) {
                    uiState.update { state ->
                        if (state.currentSession?.id != id) state else state.copy(
                            memoryRecords = emptyList(),
                            memoryNeedsRebuild = false,
                            memoryStatus = null,
                            memoryPluginEnabled = false,
                            memoryVectorEnabled = false,
                        )
                    }
                    return@launch
                }
                val statusJson = runCatching {
                    pluginHub.call(
                        callerPluginId = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
                        serviceName = PluginPlatformConstants.Services.MEMORY_STATUS,
                        params = buildJsonObject { put("sessionId", id) },
                        sessionId = id,
                    ).jsonObject
                }.getOrNull()
                if (statusJson != null) {
                    val records = parseMemoryRecordsFromJson(statusJson["records"] as? JsonArray).orEmpty()
                    uiState.update { state ->
                        if (state.currentSession?.id != id) state else state.copy(
                            memoryRecords = records,
                            memoryNeedsRebuild = statusJson["needsRebuild"]?.jsonPrimitive?.booleanOrNull == true,
                            memoryStatus = statusJson["status"]?.jsonPrimitive?.contentOrNull,
                            memoryPluginEnabled = statusJson["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                            memoryVectorEnabled = statusJson["vectorEnabled"]?.jsonPrimitive?.booleanOrNull == true,
                        )
                    }
                } else {
                    // 第三方记忆插件仅实现了 memory.retrieve/record 但未实现 memory.status
                    uiState.update { state ->
                        if (state.currentSession?.id != id) state else state.copy(
                            memoryPluginEnabled = true,
                            memoryVectorEnabled = false,
                        )
                    }
                }
                return@launch
            }
            val document = runCatching { memoryService.store.read(id) }.getOrNull()
            val settings = runCatching { memoryService.settings.read() }.getOrNull()
            uiState.update { state ->
                if (state.currentSession?.id != id) state else state.copy(
                    memoryRecords = document?.records.orEmpty(),
                    memoryNeedsRebuild = document?.needsRebuild == true,
                    memoryStatus = document?.error ?: document?.stage,
                    memoryPluginEnabled = settings?.enabled == true,
                    memoryVectorEnabled = settings?.vectorEnabled == true,
                )
            }
        }
    }

    fun rebuildMemory() {
        val id = uiState.value.currentSession?.id ?: return
        scope.launch {
            try {
                if (pluginHub != null) {
                    if (!pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_MANAGE)) return@launch
                    val res = pluginHub.call(
                        callerPluginId = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
                        serviceName = PluginPlatformConstants.Services.MEMORY_MANAGE,
                        params = buildJsonObject { put("action", "rebuild"); put("sessionId", id) },
                        sessionId = id,
                    ).jsonObject
                    res["status"]?.jsonPrimitive?.contentOrNull?.let { stage ->
                        uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                    }
                } else {
                    memoryService.processPending(id, flushIdle = true, rebuild = true) { stage ->
                        uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_rebuild_failed, e.message)) else it }
            } finally {
                refreshMemory(id)
            }
        }
    }

    fun retryMemory() {
        val id = uiState.value.currentSession?.id ?: return
        scope.launch {
            try {
                if (pluginHub != null) {
                    if (!pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_MANAGE)) return@launch
                    val res = pluginHub.call(
                        callerPluginId = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
                        serviceName = PluginPlatformConstants.Services.MEMORY_MANAGE,
                        params = buildJsonObject { put("action", "retry"); put("sessionId", id) },
                        sessionId = id,
                    ).jsonObject
                    res["status"]?.jsonPrimitive?.contentOrNull?.let { stage ->
                        uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                    }
                } else {
                    memoryService.processPending(id, force = true) { stage ->
                        uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_retry_failed, e.message)) else it }
            }
            refreshMemory(id)
        }
    }

    fun correctMemory(recordId: String, newText: String?) {
        val id = uiState.value.currentSession?.id ?: return
        scope.launch {
            try {
                if (pluginHub != null) {
                    if (!pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_MANAGE)) return@launch
                    pluginHub.call(
                        callerPluginId = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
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
                uiState.update { it.copy(error = UiStrings.get(S.chatvm_memory_correct_failed, e.message)) }
            }
        }
    }

    fun rebuildMemoryVectors() {
        val id = uiState.value.currentSession?.id ?: return
        scope.launch {
            try {
                if (pluginHub != null) {
                    if (!pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_MANAGE)) return@launch
                    val res = pluginHub.call(
                        callerPluginId = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
                        serviceName = PluginPlatformConstants.Services.MEMORY_MANAGE,
                        params = buildJsonObject { put("action", "rebuild_vectors"); put("sessionId", id) },
                        sessionId = id,
                    ).jsonObject
                    res["status"]?.jsonPrimitive?.contentOrNull?.let { stage ->
                        uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                    }
                } else {
                    memoryService.rebuildVectors(id) { stage ->
                        uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                    }
                }
                refreshMemory(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_vectors_failed, e.message)) else it }
            }
        }
    }

    fun resumePendingMemory(sessionId: String) {
        scope.launch {
            try {
                if (pluginHub != null) {
                    if (!pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_MANAGE)) return@launch
                    val res = pluginHub.call(
                        callerPluginId = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
                        serviceName = PluginPlatformConstants.Services.MEMORY_MANAGE,
                        params = buildJsonObject { put("action", "resume"); put("sessionId", sessionId) },
                        sessionId = sessionId,
                    ).jsonObject
                    res["status"]?.jsonPrimitive?.contentOrNull?.let { stage ->
                        uiState.update { if (it.currentSession?.id == sessionId) it.copy(memoryStatus = stage) else it }
                    }
                } else {
                    memoryService.processPending(sessionId, flushIdle = true) { stage ->
                        uiState.update { if (it.currentSession?.id == sessionId) it.copy(memoryStatus = stage) else it }
                    }
                }
                refreshMemory(sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                uiState.update { if (it.currentSession?.id == sessionId) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_resume_failed, e.message)) else it }
            }
        }
    }
}
