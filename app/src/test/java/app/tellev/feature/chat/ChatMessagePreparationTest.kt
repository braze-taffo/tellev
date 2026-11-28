package app.tellev.feature.chat

import app.tellev.core.model.*
import app.tellev.core.prompt.*
import app.tellev.core.storage.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch

class ChatMessagePreparationTest {
    @Test fun `background edit preserves later variables and survives the originating UI scope`() = runBlocking {
        val root = Files.createTempDirectory("chat-edit-preparation")
        val disk = FileStDataStore(StDirectoryLayout.fromRoot(root))
        val runtime = ChatSessionRuntime(disk)
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            disk.bootstrap()
            val card = CharacterCard("c", "C", raw = buildJsonObject {
                put("extensions", buildJsonObject { put("regex_scripts", buildJsonArray { add(buildJsonObject {}) }) })
            })
            disk.saveChatSession(ChatSession("s", "S", card.id, null,
                listOf(ChatMessage("m", MessageRole.Character, "C", "old", 0))))
            val session = disk.readChatSession("s")
            val token = runtime.activateSessionWrites(session)
            val state = MutableStateFlow(ChatUiState(selectedCharacter = card, currentSession = session, messages = session.messages))
            val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
            val engine = object : PromptEngine {
                override fun build(request: PromptBuildRequest): PromptBuildResult = error("No provider")
                override fun processChatText(text: String, role: MessageRole, character: CharacterCard?,
                    preset: GenerationPreset?, context: MacroContext, expandMacros: Boolean, depth: Int,
                    isEdit: Boolean, includeNormal: Boolean): ProcessedChatText {
                    started.countDown()
                    release.await()
                    return ProcessedChatText("$text-processed", context.localVariables ?: JsonObject(emptyMap()))
                }
            }
            fun update(next: ChatSession) { state.value = state.value.copy(currentSession = next, messages = next.messages) }
            val actions = ChatMessageActions(runtime, engine) { state.value }
            actions.editMessage(0, "edited", state.value, uiScope, ::update, { errors.add(it) }, {},
                { _, _, _, _, _, _ -> error("Unexpected user edit") })
            withTimeout(5000) { while (started.count > 0) delay(10) }
            val backend = ChatTavernAdapter.createLocalVariableBackend({ state.value.currentSession }, runtime, ::update)
            backend.update { it["counter"] = JsonPrimitive(7) }
            val barrier = async { actions.awaitPreparations(); runtime.sessionWrites.flushWrites(token) }
            delay(50)
            assertFalse(barrier.isCompleted)
            uiScope.cancel()
            release.countDown()
            withTimeout(5000) { barrier.await() }
            assertTrue(errors.toString(), errors.isEmpty())
            val saved = disk.readChatSession("s")
            assertEquals("edited-processed", saved.messages.single().content)
            assertEquals(JsonPrimitive(7), saved.metadata["variables"]!!.jsonObject["counter"])
            assertTrue(errors.toString(), errors.isEmpty())
        } finally {
            release.countDown()
            uiScope.cancel()
            runtime.sessionWriteScope.cancel()
            root.toFile().deleteRecursively()
        }
    }
}
