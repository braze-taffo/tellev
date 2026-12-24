package app.tellev.feature.chat

import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.StEventCatalog
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatSession
import app.tellev.core.model.ChatSessionSummary
import app.tellev.core.model.toSummary
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.storage.StDataStore
import app.tellev.feature.chat.ChatSessionInit.withCharacterGreetingSwipes
import app.tellev.feature.chat.ChatSessionInit.withRoutedGreeting
import app.tellev.core.plugin.builtin.ChatEditor
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Serializes character, session and preset transitions using the same lock as chat writes. */
internal class ChatSessionController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ChatUiState>,
    private val dataStore: StDataStore,
    private val sessionRuntime: ChatSessionRuntime,
    private val promptEngine: PromptEngine,
    private val extensionHost: ExtensionHost,
    private val tavern: ChatTavernBindings,
    private val memory: ChatMemoryActions,
    private val images: ChatImageActions,
    private val deleteRelatedData: suspend (String) -> Unit,
) {
    fun selectCharacter(characterId: String, editor: ChatEditor? = null) {
        scope.launch(editor ?: EmptyCoroutineContext) {
            sessionRuntime.sessionTransitions.withLock {
                uiState.update { it.copy(isLoading = true, error = null) }
                try {
                    tavern.retireSessionRuntime()
                    data class Selection(
                        val character: CharacterCard,
                        val session: ChatSession,
                        val allSessions: List<ChatSessionSummary>,
                        val disabledWorldIds: Set<String>,
                    )
                    val selection = withContext(Dispatchers.Default) {
                        val character = dataStore.readCharacter(characterId)
                        val sessions = dataStore.listChatSessionSummaries(characterId = characterId)

                        val session = if (sessions.isNotEmpty()) {
                            val loaded = dataStore.readChatSession(sessions.first().id)
                            loaded.withCharacterGreetingSwipes(character).withRoutedGreeting(
                                character, uiState.value.selectedPersona?.name ?: "User", promptEngine, uiState.value.selectedPreset, dataStore.readGlobalRegexScripts(),
                            ).let { upgraded ->
                                if (upgraded != loaded) dataStore.commitChatMutation(loaded, upgraded) else upgraded
                            }
                        } else {
                            ChatSessionInit.createSessionForCharacter(
                                character,
                                uiState.value.selectedPersona?.name ?: "User",
                                dataStore,
                                promptEngine, uiState.value.selectedPreset, dataStore.readGlobalRegexScripts(),
                            )
                        }
                        val allSessions = (listOf(session.toSummary()) + sessions.filterNot { it.id == session.id })
                            .sortedByDescending { it.lastMessageAtMillis }

                        val allWorldBooks = dataStore.listWorldBooks()
                        val embeddedId = StDataStore.embeddedCharacterBookId(characterId)
                        val ownWorldBookIds = buildSet {
                            add(embeddedId)
                            app.tellev.core.model.CharacterWorldBinding.linkedWorldBookNames(character).forEach { name ->
                                allWorldBooks
                                    .firstOrNull { it.name.equals(name, ignoreCase = true) || it.id == name }
                                    ?.let { add(it.id) }
                            }
                        }
                        val otherEmbeddedIds = allWorldBooks
                            .map { it.id }
                            .filter {
                                it.endsWith(StDataStore.EMBEDDED_CHARACTER_BOOK_SUFFIX) &&
                                    it !in ownWorldBookIds
                            }
                        val disabledWorldIds =
                            (dataStore.readDisabledWorldIds() + otherEmbeddedIds) - ownWorldBookIds
                        dataStore.saveDisabledWorldIds(disabledWorldIds)
                        Selection(character, session, allSessions, disabledWorldIds)
                    }
                    val character = selection.character
                    val session = selection.session
                    val token = sessionRuntime.activateSessionWrites(session)

                    uiState.update {
                        it.copy(
                            runtimeGeneration = token.generation,
                            selectedCharacter = character,
                            characterAvatarFile = ChatSessionAssets.characterCardFile(character.id, dataStore.layout),
                            currentSession = session,
                            messages = session.messages,
                            chatBackgroundFile = ChatSessionAssets.chatBackgroundFileFor(session, dataStore.layout),
                            sessions = selection.allSessions,
                            disabledWorldIds = selection.disabledWorldIds,
                            isLoading = false,
                            memoryStatus = null,
                            memoryRecords = emptyList(),
                        )
                    }
                    memory.refreshMemory(session.id)
                    memory.resumePendingMemory(session.id)

                    val scriptJob = tavern.loadCharacterScripts(character)
                    ChatTavernAdapter.emitCharacterSelected(extensionHost, character)
                    images.refreshGeneratedImages(session.id)
                    ChatTavernAdapter.emitChatChanged(extensionHost, session)
                    ChatTavernAdapter.emitRenderedEventsForMessages(extensionHost, session.messages)
                    runCatching { scriptJob.join() }
                } catch (e: Exception) {
                    uiState.update {
                        it.copy(
                            isLoading = false,
                            error = UiStrings.get(S.chatvm_load_character_failed, e.message),
                        )
                    }
                }
            }
        }
    }

    fun deselectCharacter() {
        scope.launch {
            sessionRuntime.sessionTransitions.withLock {
                try {
                    tavern.retireSessionRuntime()
                    clearToNoSession()
                    ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.CHAT_CHANGED, "")
                } catch (error: Exception) {
                    uiState.update { it.copy(error = UiStrings.get(S.chatvm_close_session_failed, error.message)) }
                }
            }
        }
    }

    fun createNewSession(editor: ChatEditor? = null) {
        scope.launch(editor ?: EmptyCoroutineContext) {
            sessionRuntime.sessionTransitions.withLock {
                val character = uiState.value.selectedCharacter ?: return@withLock
                uiState.update { it.copy(isLoading = true) }
                try {
                    tavern.retireSessionRuntime()
                    val newSession = ChatSessionInit.createSessionForCharacter(
                        character,
                        uiState.value.selectedPersona?.name ?: "User",
                        dataStore,
                        promptEngine, uiState.value.selectedPreset, dataStore.readGlobalRegexScripts(),
                    )
                    val token = sessionRuntime.activateSessionWrites(newSession)
                    val sessions = dataStore.listChatSessionSummaries(characterId = character.id)

                    uiState.update {
                        it.copy(
                            runtimeGeneration = token.generation,
                            currentSession = newSession,
                            messages = newSession.messages,
                            generatedImages = emptyList(),
                            chatBackgroundFile = null,
                            sessions = sessions,
                            memoryStatus = null,
                            memoryRecords = emptyList(),
                        )
                    }
                    memory.refreshMemory(newSession.id)
                    tavern.reloadCharacterTavernHelperScripts(character)
                    ChatTavernAdapter.emitChatChanged(extensionHost, newSession)
                    ChatTavernAdapter.emitRenderedEventsForMessages(extensionHost, newSession.messages)
                } catch (e: Exception) {
                    uiState.update {
                        it.copy(error = UiStrings.get(S.chatvm_create_session_failed, e.message))
                    }
                } finally {
                    uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    fun switchSession(sessionId: String, editor: ChatEditor? = null) {
        scope.launch(editor ?: EmptyCoroutineContext) {
            sessionRuntime.sessionTransitions.withLock {
                uiState.update { it.copy(isLoading = true) }
                try {
                    tavern.retireSessionRuntime()
                    val loaded = dataStore.readChatSession(sessionId)
                    val upgraded = withContext(Dispatchers.Default) { uiState.value.selectedCharacter?.let { character ->
                        loaded.withCharacterGreetingSwipes(character).withRoutedGreeting(
                            character, uiState.value.selectedPersona?.name ?: "User", promptEngine, uiState.value.selectedPreset, dataStore.readGlobalRegexScripts(),
                        )
                    } ?: loaded }
                    val session = if (upgraded != loaded) dataStore.commitChatMutation(loaded, upgraded) else loaded
                    val token = sessionRuntime.activateSessionWrites(session)
                    uiState.update {
                        it.copy(
                            runtimeGeneration = token.generation,
                            currentSession = session,
                            messages = session.messages,
                            chatBackgroundFile = ChatSessionAssets.chatBackgroundFileFor(session, dataStore.layout),
                            memoryStatus = null,
                            memoryRecords = emptyList(),
                        )
                    }
                    memory.refreshMemory(session.id)
                    uiState.value.selectedCharacter?.let { tavern.reloadCharacterTavernHelperScripts(it) }
                    images.refreshGeneratedImages(session.id)
                    ChatTavernAdapter.emitChatChanged(extensionHost, session)
                    ChatTavernAdapter.emitRenderedEventsForMessages(extensionHost, session.messages)
                } catch (e: Exception) {
                    uiState.update {
                        it.copy(error = UiStrings.get(S.chatvm_switch_session_failed, e.message))
                    }
                } finally {
                    uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    /** 会话面板打开时刷新列表；持锁防止一次先于重命名启动的刷新把旧标题写回。 */
    fun refreshSessions() {
        scope.launch {
            sessionRuntime.sessionTransitions.withLock {
                val character = uiState.value.selectedCharacter ?: return@withLock
                val refreshed = runCatching { dataStore.listChatSessionSummaries(characterId = character.id) }
                    .getOrNull() ?: return@withLock
                if (uiState.value.selectedCharacter?.id == character.id) {
                    uiState.update { it.copy(sessions = refreshed) }
                }
            }
        }
    }

    /** 重命名会话：当前会话走写入协调器，后台会话直接提交；标题空串忽略。 */
    fun renameSession(sessionId: String, title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        scope.launch {
            sessionRuntime.sessionTransitions.withLock {
                try {
                    val current = uiState.value.currentSession
                    if (current?.id == sessionId) {
                        sessionRuntime.persistSessionMutation(current, current.copy(title = trimmed)) { updated ->
                            uiState.update { if (it.currentSession?.id == updated.id) it.copy(currentSession = updated) else it }
                        }
                    } else {
                        val loaded = dataStore.readChatSession(sessionId)
                        dataStore.commitChatMutation(loaded, loaded.copy(title = trimmed))
                    }
                    uiState.update { state ->
                        state.copy(sessions = state.sessions.map {
                            if (it.id == sessionId) it.copy(title = trimmed) else it
                        })
                    }
                } catch (e: Exception) {
                    uiState.update { it.copy(error = UiStrings.get(S.chatvm_rename_session_failed, e.message)) }
                }
            }
        }
    }

    fun deleteSessions(sessionIds: Collection<String>, editor: ChatEditor? = null) {
        val ids = sessionIds.distinct()
        scope.launch(editor ?: EmptyCoroutineContext) {
            sessionRuntime.sessionTransitions.withLock {
                uiState.update { it.copy(isLoading = true) }
                val character = uiState.value.selectedCharacter
                val currentId = uiState.value.currentSession?.id
                val deletingCurrent = currentId != null && currentId in ids
                // 只停「归属于被删会话」的在途生图：当前会话删除时归属即当前；
                // 无条件停会误杀属于其他会话（切换前启动）的生成。
                try {
                    images.stopForDeletedSessions(ids)
                    if (deletingCurrent) {
                        tavern.retireSessionRuntime()
                    }
                    // 分三个桶记账：gone = 删除与级联都完成；failed = 文件还在、什么都没动；
                    // cleanupFailed = jsonl 已不在但删除半提交或级联抛错。
                    val gone = mutableListOf<String>()
                    val failed = mutableListOf<String>()
                    val cleanupFailed = mutableListOf<String>()
                    var lastError: Throwable? = null
                    for (id in ids) {
                        val deleteError = runCatching { dataStore.deleteChatSession(id) }.exceptionOrNull()
                        // journal 半提交可能抛错但文件已消失：以文件存在性为准。
                        val stillExists = if (deleteError == null) false
                        else runCatching { dataStore.chatSessionExists(id) }.getOrDefault(true)
                        if (stillExists) {
                            failed += id
                            lastError = deleteError
                            continue
                        }
                        // Media auto-generation records and files cascade with the chat;
                        // per-session data of other modules (the WeChat phone) cascades too.
                        val cascadeError = runCatching {
                            deleteRelatedData(id)
                        }.exceptionOrNull()
                        if (deleteError == null && cascadeError == null) gone += id
                        else {
                            cleanupFailed += id
                            lastError = cascadeError ?: deleteError
                        }
                    }
                    // 恢复当前会话的写入口——只看「当前会话还在不在」，与 gone 是否为空无关。
                    // 当前会话没删掉但写入环境在 retire 时被退役：不重新拉起的话之后每次写入都会抛
                    // 「会话写入环境尚未初始化」（ChatSessionRuntime 的 requireNotNull）。
                    if (deletingCurrent && currentId in failed) {
                        runCatching {
                            val current = uiState.value.currentSession
                            if (current != null && sessionRuntime.currentRuntimeToken(currentId) == null) {
                                val token = sessionRuntime.activateSessionWrites(current)
                                uiState.update { it.copy(runtimeGeneration = token.generation) }
                            }
                            // retire 时角色脚本已被卸载，恢复现场需要重新加载。
                            character?.let { tavern.reloadCharacterTavernHelperScripts(it) }
                        }
                    }
                    // 刷新列表 + 切换。失败时：当前会话已经删掉 → clearToNoSession + 专用文案；
                    // 否则只报文案、当前会话视图不动。
                    val listError = runCatching {
                        val remaining = character?.let { dataStore.listChatSessionSummaries(characterId = it.id) } ?: emptyList()
                        when {
                            !deletingCurrent || currentId in failed -> {
                                // 当前会话没删（或删的全是后台会话）：只刷新列表。
                                uiState.update { it.copy(sessions = remaining) }
                            }
                            remaining.isEmpty() -> {
                                clearToNoSession()
                                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.CHAT_CHANGED, "")
                            }
                            else -> {
                                val loadedNext = dataStore.readChatSession(remaining.first().id)
                                val upgradedNext = withContext(Dispatchers.Default) { character?.let {
                                    loadedNext.withCharacterGreetingSwipes(it).withRoutedGreeting(it,
                                        uiState.value.selectedPersona?.name ?: "User", promptEngine, uiState.value.selectedPreset, dataStore.readGlobalRegexScripts())
                                } ?: loadedNext }
                                val next = if (upgradedNext != loadedNext) dataStore.commitChatMutation(loadedNext, upgradedNext) else loadedNext
                                val token = sessionRuntime.activateSessionWrites(next)
                                uiState.update {
                                    it.copy(
                                        runtimeGeneration = token.generation,
                                        currentSession = next,
                                        messages = next.messages,
                                        chatBackgroundFile = ChatSessionAssets.chatBackgroundFileFor(next, dataStore.layout),
                                        sessions = remaining,
                                        generatedImages = emptyList(),
                                    )
                                }
                                character?.let { tavern.reloadCharacterTavernHelperScripts(it) }
                                runCatching {
                                    images.refreshGeneratedImages(next.id)
                                }
                                ChatTavernAdapter.emitChatChanged(extensionHost, next)
                                ChatTavernAdapter.emitRenderedEventsForMessages(extensionHost, next.messages)
                            }
                        }
                    }.exceptionOrNull()
                    // Clearing a deleted session cannot depend on which failure message wins.
                    if (listError != null && deletingCurrent && currentId !in failed) {
                        clearToNoSession()
                        ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.CHAT_CHANGED, "")
                    }
                    // 提示。ChatUiState 只有 error 一个提示通道（后到的会顶掉先到的），
                    // 所以只发一条，按严重程度取第一个命中的。
                    when {
                        failed.isNotEmpty() ->
                            uiState.update { it.copy(error = UiStrings.get(S.chatvm_delete_sessions_failed, failed.size, lastError?.message)) }
                        cleanupFailed.isNotEmpty() ->
                            uiState.update { it.copy(error = UiStrings.get(S.chatvm_deleted_cleanup_failed, lastError?.message)) }
                        listError != null ->
                            uiState.update { it.copy(error = UiStrings.get(S.chatvm_deleted_refresh_failed, listError.message)) }
                        gone.isNotEmpty() ->
                            uiState.update { it.copy(error = UiStrings.get(S.chat_sessions_deleted, gone.size)) }
                    }
                } finally {
                    uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    private fun clearToNoSession() {
        uiState.update {
            it.copy(
                selectedCharacter = null,
                characterAvatarFile = null,
                currentSession = null,
                chatBackgroundFile = null,
                messages = emptyList(),
                generatedImages = emptyList(),
                sessions = emptyList(),
            )
        }
    }

    fun selectPreset(presetId: String) {
        val preset = uiState.value.presets.firstOrNull { it.id == presetId } ?: return
        scope.launch {
            sessionRuntime.sessionTransitions.withLock {
                runCatching {
                    val sessionId = uiState.value.currentSession?.id
                    tavern.retireSessionRuntime()
                    dataStore.selectPreset(preset.category, preset.id)
                    val session = sessionId?.let { dataStore.readChatSession(it) }
                    session?.let { sessionRuntime.activateSessionWrites(it) }
                    uiState.update {
                        it.copy(
                            selectedPreset = preset,
                            currentSession = session,
                            messages = session?.messages ?: emptyList(),
                            runtimeGeneration = sessionRuntime.runtimeToken?.generation ?: -1,
                        )
                    }
                    uiState.value.selectedCharacter?.let { tavern.reloadCharacterTavernHelperScripts(it) }
                    ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.SETTINGS_UPDATED, "preset")
                }.onFailure { error ->
                    uiState.update { it.copy(error = UiStrings.get(S.chatvm_load_preset_failed, error.message)) }
                }
            }
        }
    }
}
