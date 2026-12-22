package app.tellev.feature.chat

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import app.tellev.core.extension.ExtensionEvent
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionPermissionManager
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDataStore
import app.tellev.core.storage.StDirectoryLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.io.path.exists

/** 真实 JSONL 存储 + 真 ChatViewModel：批量删除 / 重命名 / 刷新列表的端到端行为。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatSessionManagementTest {
    @Test fun `batch delete of background sessions keeps the current session intact`() = runBlocking {
        val (root, main, disk, vm, models) = setup()
        try {
            withContext(main) { vm.selectCharacter("a") }
            waitUntil { vm.uiState.value.currentSession?.id == "s3" && !vm.uiState.value.isLoading }
            withContext(main) { vm.deleteSessions(listOf("s1", "s2")) }
            waitUntil { !vm.uiState.value.isLoading && vm.uiState.value.sessions.map { it.id } == listOf("s3") }
            assertEquals("s3", vm.uiState.value.currentSession?.id)
            assertEquals(1, vm.uiState.value.messages.size)
            assertFalse(disk.layout.chats.resolve("a/s1.jsonl").exists())
            assertFalse(disk.layout.chats.resolve("a/s2.jsonl").exists())
            assertTrue(disk.layout.chats.resolve("a/s3.jsonl").exists())
            withContext(main) { vm.deselectCharacter() }
            waitUntil { vm.uiState.value.currentSession == null }
            Unit
        } finally {
            cleanup(root, main, models, vm)
        }
    }

    @Test fun `batch delete containing the current session switches to the newest remainder`() = runBlocking {
        val (root, main, disk, vm, models) = setup()
        try {
            withContext(main) { vm.selectCharacter("a") }
            waitUntil { vm.uiState.value.currentSession?.id == "s3" && !vm.uiState.value.isLoading }
            val generationBefore = vm.uiState.value.runtimeGeneration
            withContext(main) { vm.deleteSessions(listOf("s3", "s1")) }
            waitUntil { !vm.uiState.value.isLoading && vm.uiState.value.currentSession?.id == "s2" }
            assertEquals(listOf("s2"), vm.uiState.value.sessions.map { it.id })
            assertTrue(vm.uiState.value.runtimeGeneration != generationBefore || generationBefore == -1L)
            assertFalse(disk.layout.chats.resolve("a/s3.jsonl").exists())
            assertFalse(disk.layout.chats.resolve("a/s1.jsonl").exists())
            withContext(main) { vm.deselectCharacter() }
            waitUntil { vm.uiState.value.currentSession == null }
            Unit
        } finally {
            cleanup(root, main, models, vm)
        }
    }

    @Test fun `deleting every session returns to the character picker`() = runBlocking {
        val (root, main, disk, vm, models) = setup()
        try {
            withContext(main) { vm.selectCharacter("a") }
            waitUntil { vm.uiState.value.currentSession?.id == "s3" && !vm.uiState.value.isLoading }
            withContext(main) { vm.deleteSessions(listOf("s1", "s2", "s3")) }
            waitUntil { !vm.uiState.value.isLoading && vm.uiState.value.currentSession == null }
            assertNull(vm.uiState.value.currentSession)
            assertNull(vm.uiState.value.selectedCharacter)
            // 最后一个会话删掉后空目录也可能被级联清掉
            val dir = disk.layout.chats.resolve("a")
            assertTrue(!Files.exists(dir) || Files.list(dir).count() == 0L)
            Unit
        } finally {
            cleanup(root, main, models, vm)
        }
    }

    @Test fun `renaming a background session writes the disk and updates the list`() = runBlocking {
        val (root, main, disk, vm, models) = setup()
        try {
            withContext(main) { vm.selectCharacter("a") }
            waitUntil { vm.uiState.value.currentSession?.id == "s3" && !vm.uiState.value.isLoading }
            withContext(main) { vm.renameSession("s1", "  新名字 ") }
            waitUntil { vm.uiState.value.sessions.firstOrNull { it.id == "s1" }?.title == "新名字" }
            assertEquals("新名字", disk.readChatSession("s1").title)
            withContext(main) { vm.deselectCharacter() }
            waitUntil { vm.uiState.value.currentSession == null }
            Unit
        } finally {
            cleanup(root, main, models, vm)
        }
    }

    @Test fun `renaming the current session updates both disk and ui state`() = runBlocking {
        val (root, main, disk, vm, models) = setup()
        try {
            withContext(main) { vm.selectCharacter("a") }
            waitUntil { vm.uiState.value.currentSession?.id == "s3" && !vm.uiState.value.isLoading }
            withContext(main) { vm.renameSession("s3", "改名") }
            // The current title is optimistic. The list is refreshed after the write receipt.
            waitUntil { vm.uiState.value.sessions.firstOrNull { it.id == "s3" }?.title == "改名" }
            assertEquals("改名", vm.uiState.value.currentSession?.title)
            assertEquals("改名", disk.readChatSession("s3").title)
            assertEquals(1, vm.uiState.value.messages.size)
            withContext(main) { vm.deselectCharacter() }
            waitUntil { vm.uiState.value.currentSession == null }
            Unit
        } finally {
            cleanup(root, main, models, vm)
        }
    }

    @Test fun `blank titles are ignored`() = runBlocking {
        val (root, main, disk, vm, models) = setup()
        try {
            withContext(main) { vm.selectCharacter("a") }
            waitUntil { vm.uiState.value.currentSession?.id == "s3" && !vm.uiState.value.isLoading }
            withContext(main) { vm.renameSession("s1", "   ") }
            waitUntil { !vm.uiState.value.isLoading }
            assertEquals("一", disk.readChatSession("s1").title)
            withContext(main) { vm.deselectCharacter() }
            waitUntil { vm.uiState.value.currentSession == null }
            Unit
        } finally {
            cleanup(root, main, models, vm)
        }
    }

    /** 三个会话（s1 s2 s3），s3 活动最新，选角色后即当前会话。 */
    private data class Setup(
        val root: java.nio.file.Path,
        val main: kotlinx.coroutines.ExecutorCoroutineDispatcher,
        val disk: FileStDataStore,
        val vm: ChatViewModel,
        val models: ViewModelStore,
    )

    private suspend fun setup(): Setup {
        val root = Files.createTempDirectory("tellev-session-mgmt-")
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val models = ViewModelStore()
        val disk = FileStDataStore(StDirectoryLayout.fromRoot(root))
        disk.bootstrap()
        disk.saveCharacter(CharacterCard("a", "Card A"))
        disk.saveChatSession(ChatSession("s1", "一", "a", null,
            listOf(ChatMessage("m1", MessageRole.Character, "角色", "one", 1_000L))))
        disk.saveChatSession(ChatSession("s2", "二", "a", null,
            listOf(ChatMessage("m2", MessageRole.Character, "角色", "two", 2_000L))))
        disk.saveChatSession(ChatSession("s3", "三", "a", null,
            listOf(ChatMessage("m3", MessageRole.Character, "角色", "three", 3_000L))))
        val vm = withContext(main) {
            ChatViewModel(disk, ProviderRegistry(emptyList()), object : PromptEngine {
                override fun build(request: PromptBuildRequest): PromptBuildResult = error("No model calls")
            }, TestSecrets(), HostProbe().api, ExtensionPermissionManager()).also { models.put("chat", it) }
        }
        waitUntil { !vm.uiState.value.isLoading }
        return Setup(root, main, disk, vm, models)
    }

    private suspend fun cleanup(
        root: java.nio.file.Path,
        main: kotlinx.coroutines.ExecutorCoroutineDispatcher,
        models: ViewModelStore,
        vm: ChatViewModel,
    ) {
        try {
            // clear() requests cancellation. Pending IO still has to resume on the test
            // main dispatcher before the next test can safely replace it.
            val job = vm.viewModelScope.coroutineContext.job
            withContext(main) { models.clear() }
            withTimeout(10_000) { job.join() }
        } finally {
            Dispatchers.resetMain()
            main.close()
            root.toFile().deleteRecursively()
        }
    }

    private suspend fun waitUntil(predicate: suspend () -> Boolean) = withTimeout(10_000) {
        while (!predicate()) delay(10)
    }

    private class TestSecrets : SecretStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun putSecret(id: String, value: String) { values[id] = value }
        override suspend fun readSecret(id: String): String? = values[id]
        override suspend fun deleteSecret(id: String) { values.remove(id) }
        override suspend fun listSecretIds(): List<String> = values.keys.toList()
    }

    private class HostProbe {
        private val events = kotlinx.coroutines.flow.MutableSharedFlow<ExtensionEvent>(extraBufferCapacity = 32)
        val api = Proxy.newProxyInstance(ExtensionHost::class.java.classLoader,
            arrayOf(ExtensionHost::class.java)) { _, method, args ->
            when (method.name) {
                "setLocalVariableBackend" -> Unit
                "setContextProvider", "setMessageVariableBackend", "unload" -> Unit
                "getEvents" -> events
                "emit", "reportHostEvent" -> {
                    events.tryEmit(args[0] as ExtensionEvent)
                    Unit
                }
                "snapshotExtensionSettings", "collectInjectedPrompts" -> JsonObject(emptyMap())
                "emitMutable" -> (args[0] as ExtensionEvent).payload
                else -> error("Unexpected host call in storage test: ${method.name}")
            }
        } as ExtensionHost
    }
}
