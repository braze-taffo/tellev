package app.tellev

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.extension.VariableStore
import app.tellev.core.memory.MemoryService
import app.tellev.core.plugin.*
import app.tellev.core.plugin.builtin.LiveChatStateBridge
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.model.*
import app.tellev.core.provider.*
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDirectoryLayout
import app.tellev.core.wechat.*
import app.tellev.feature.wechat.WechatViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** Exercise real Android clocks, lifecycle cancellation and the journal with a local text provider. */
class WechatPhoneAndroidTest {
    private val requested = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private val completed = CompletableDeferred<Unit>()
    private val calls = AtomicInteger()
    private var reply = "[21:06] [文本]Alice: late reply"
    private val provider = object : ProviderAdapter {
        override val id = ProviderCatalog.OPENAI_COMPATIBLE
        override val displayName = "Phone test"
        override val capabilities = setOf(ProviderCapability.Chat)
        override suspend fun checkStatus(config: ProviderConfig) = ProviderStatus(true, "ok")
        override suspend fun listModels(config: ProviderConfig) = emptyList<ProviderModel>()
        override fun streamGenerate(config: ProviderConfig, request: GenerateRequest) = flow {
            calls.incrementAndGet()
            requested.complete(Unit)
            try {
                // A slow transport may finish after a switch. Its result must not be published.
                withContext(NonCancellable) { release.await() }
                emit(GenerateChunk.Completed(reply))
            } finally {
                completed.complete(Unit)
            }
        }
    }

    private val secrets = object : SecretStore {
        override suspend fun readSecret(id: String): String? = null
        override suspend fun putSecret(id: String, value: String) = Unit
        override suspend fun deleteSecret(id: String) = Unit
        override suspend fun listSecretIds() = emptyList<String>()
    }

    private fun session(id: String) = ChatSession(id, "Phone $id", "a", null, listOf(
        ChatMessage("m$id", MessageRole.Character, "Alice", "Welcome", 1L),
    ))

    private fun withPhone(block: suspend (WechatViewModel, WechatStore) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".mvuvalidation"))
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "phone-")
        val layout = StDirectoryLayout.fromRoot(root)
        val disk = FileStDataStore(layout)
        val ext = ExtensionSettingsStore(layout.extensions)
        val store = WechatStore(layout)
        val settings = WechatSettingsStore(ext)
        val media = MediaGenSettingsStore(ext)
        val registry = ProviderRegistry(listOf(provider))
        // Keep the local transport and the original isolation checks. UI commands now
        // require the same active providers as the app, in this test's own directory.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val plugins = root.resolve("plugins")
        val permissions = PluginPermissionStore(plugins.resolve("state"))
        val storage = PluginStorageManager(plugins.resolve("data"), permissions)
        val hub = PluginHub(
            permissions, PluginProfileStore(plugins.resolve("state")), storage,
            PluginResourceRegistry(plugins.resolve("resources"), permissions), scope,
        )
        val review = object : PluginGrantReview() {
            override suspend fun decide(proposals: List<GrantProposal>) =
                proposals.associate { it.manifest.id to it.permissions }
        }
        lateinit var manager: PluginManager
        manager = PluginManager(
            hub, PluginPackageInstaller(
                installedRoot = plugins.resolve("installed"), stagingRoot = plugins.resolve("staging"),
                permissionStore = permissions, storageManager = storage,
                officialPluginIdsProvider = { manager.officialPluginIds() },
            ), QuickJsPluginRuntimeFactory(), review,
        )
        val runner = MediaGenerationRunner(disk, registry, secrets, media)
        fun client(ctx: PluginCallContext? = null) = WechatComms(
            disk, registry, secrets, settings, store, runner, media, pluginHub = hub, upstream = ctx,
        )
        val active = LiveChatStateBridge()
        val comms = client()
        val models = ViewModelStore()
        val vm = withContext(Dispatchers.Main) {
            disk.bootstrap()
            disk.saveCharacter(CharacterCard("a", "Alice"))
            settings.save(WechatSettings(apiMode = WX_API_CUSTOM, customBaseUrl = "https://example.invalid",
                customModel = "test"))
            val clock = 1_800_000_000_000L
            for (id in listOf("s1", "s2")) {
                disk.saveChatSession(session(id))
                store.write(id, WechatData(
                    nowMillis = clock,
                    // A manually set clock on a current phone. A legacy seed would be reset
                    // on first story sync because the synthetic story contains no clock tag.
                    clockMigrated = true,
                    sessionSettings = WechatSessionSettings(),
                    wallet = WxWallet(openingCents = 1000L, sinceMillis = clock),
                    contacts = listOf(WxContact("a", "Alice")),
                    chats = listOf(WxChat("chat", WX_CHAT_SINGLE, contactId = "a")),
                ))
            }
            active.update { it.copy(session = session("s1")) }
            OfficialBuiltinPlugins.registerAll(
                manager, disk, secrets, registry, DefaultPromptEngine(), ext, VariableStore(scope, ext, "phone"),
                active, runner, media, MemoryService(disk, registry, secrets, hub), store, ::client,
            )
            manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(manager))
            WechatViewModel(disk, comms, settings, store, secrets).also {
                models.put("phone", it)
                it.bindTo(session("s1"))
            }
        }
        val job = vm.viewModelScope.coroutineContext.job
        try {
            withTimeout(25_000) {
                vm.data.first { it.timeSynced }
                block(vm, store)
            }
        } finally {
            release.complete(Unit)
            withContext(Dispatchers.Main) { models.clear() }
            job.join()
            scope.coroutineContext.job.cancelAndJoin()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun twoRapidPaymentsUseTheLatestBalanceAtTheSamePhoneTime() = withPhone { vm, store ->
        withContext(Dispatchers.Main) {
            vm.sendRedpacket("chat", "6", "first")
            vm.sendTransfer("chat", "6", "second", "")
        }
        vm.error.first { it != null }
        val data = store.read("s1")
        assertEquals(400L, WechatWalletOps.balanceCents(data))
        assertEquals(1, data.chats.single().messages.size)
        assertEquals(0, calls.get())
    }

    @Test fun cancellingAndHangingUpDoNotLeaveALiveCallOrDuplicateReceipt() = withPhone { vm, store ->
        withContext(Dispatchers.Main) {
            vm.startVideoCall("chat")
            assertEquals("chat", vm.dialingChatId.value)
            vm.cancelDial()
            assertNull(vm.dialingChatId.value)
            vm.startVideoCall("chat", "hello")
        }
        requested.await()
        val callId = requireNotNull(vm.videoCall.value).callId
        withContext(Dispatchers.Main) {
            vm.minimizeVideoCall()
            assertTrue(requireNotNull(vm.videoCall.value).minimized)
            vm.expandVideoCall()
            assertFalse(requireNotNull(vm.videoCall.value).minimized)
            vm.hangUpVideoCall()
            vm.hangUpVideoCall()
        }
        release.complete(Unit)
        completed.await()
        while (store.read("s1").videoCalls.single().endedAtMillis == 0L) delay(50)
        val data = store.read("s1")
        assertEquals(callId, data.videoCalls.single().id)
        val messages = data.chats.single().messages
        assertEquals(2, messages.size)
        assertTrue(messages.any { it.callId == callId && it.text == "hello" })
        assertFalse(messages.any { it.text.contains("late reply") })
        assertEquals(1, calls.get())
    }

    @Test fun callAdvancesTheVisibleClockWithoutChangingTheStorySyncStatus() = withPhone { vm, store ->
        val before = vm.timeSync.first { it.clockMillis > 0L }
        reply = "[21:06] [视频通话]Alice: Hi!\n<CurrentDateTime>2027-01-17 21:06</CurrentDateTime>"
        withContext(Dispatchers.Main) { vm.startVideoCall("chat", "hello") }
        requested.await()
        release.complete(Unit)
        val saved = vm.data.first { it.nowMillis > before.clockMillis }
        withContext(Dispatchers.Main) {
            assertEquals(before.state, vm.timeSync.value.state)
            assertEquals(saved.nowMillis, vm.timeSync.value.clockMillis)
            vm.hangUpVideoCall()
        }
        while (store.read("s1").videoCalls.single().endedAtMillis == 0L) delay(50)
        assertEquals(saved.nowMillis, store.read("s1").nowMillis)
        assertEquals(saved.nowMillis, vm.timeSync.value.clockMillis)
    }

    @Test fun switchingPhonesDuringAReplyCannotPopulateTheNextChatWithTheSameId() = withPhone { vm, store ->
        withContext(Dispatchers.Main) { vm.sendMessage("chat", "hello") }
        vm.data.first { it.chats.single().messages.isNotEmpty() }
        withContext(Dispatchers.Main) { vm.generateReply("chat") }
        requested.await()
        withContext(Dispatchers.Main) {
            vm.setDraft("chat", "old draft")
            vm.bindTo(session("s2"))
        }
        vm.data.first { it.timeSynced }
        release.complete(Unit)
        completed.await()
        assertEquals("s2", vm.sessionId.value)
        assertTrue(vm.busyChats.value.isEmpty())
        assertTrue(vm.drafts.value.isEmpty())
        assertTrue(vm.data.value.chats.single().messages.isEmpty())
        assertTrue(store.read("s2").chats.single().messages.isEmpty())
        assertEquals("hello", store.read("s1").chats.single().messages.single().text)
        assertEquals(1, calls.get())
    }
}
