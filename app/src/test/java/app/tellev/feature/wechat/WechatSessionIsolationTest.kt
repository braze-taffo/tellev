package app.tellev.feature.wechat

import androidx.lifecycle.ViewModelStore
import app.tellev.feature.clearAndJoin
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.media.MediaGenPreset
import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.model.*
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.provider.*
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDirectoryLayout
import app.tellev.core.wechat.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
class WechatSessionIsolationTest {
    private val root = Files.createTempDirectory("tellev-wx-session")
    private val layout = StDirectoryLayout.fromRoot(root)
    private val disk = FileStDataStore(layout)
    private val ext = ExtensionSettingsStore(layout.extensions)
    private val store = WechatStore(layout)
    private val settings = WechatSettingsStore(ext)
    private val media = MediaGenSettingsStore(ext)
    private val secrets = object : SecretStore {
        override suspend fun readSecret(id: String): String? = null
        override suspend fun putSecret(id: String, value: String) = Unit
        override suspend fun deleteSecret(id: String) = Unit
        override suspend fun listSecretIds() = emptyList<String>()
    }
    private var requests = 0
    private val registry = ProviderRegistry(listOf(object : ProviderAdapter {
        override val id = ProviderCatalog.COMFYUI
        override val displayName = "fake"
        override val capabilities = setOf(ProviderCapability.Images)
        override suspend fun checkStatus(config: ProviderConfig) = ProviderStatus(true, "test")
        override suspend fun listModels(config: ProviderConfig) = emptyList<ProviderModel>()
        override fun streamGenerate(config: ProviderConfig, request: GenerateRequest) =
            flowOf(GenerateChunk.Completed("eA==", "ok")).also { requests++ }
    }))
    private val comms = WechatComms(
        disk, registry, secrets, settings, store,
        MediaGenerationRunner(disk, registry, secrets, media), media,
    )

    @After fun clean() { root.toFile().deleteRecursively() }

    @Test fun `disabled auto generation covers chat pictures and moments`() = runBlocking {
        disk.bootstrap()
        media.save(MediaGenSettings(presets = listOf(MediaGenPreset("test", enabled = false, workflowJson = "{}"))))
        store.write("s1", WechatData(
            chats = listOf(WxChat("c", WX_CHAT_SINGLE, messages = listOf(
                WxMessage("m", "peer", type = WX_MSG_IMAGE, text = "[image]cloud[/image]"),
            ))),
            moments = listOf(WxMomentPost("post", 1, "peer", images = listOf(WxMomentImage("i", "lake")))),
        ))
        comms.generateMedia("s1", "c", "m")
        comms.generateMomentMedia("s1", "post", "i")
        assertEquals(0, requests)
        val data = store.read("s1")
        assertEquals(WX_MEDIA_ERROR, data.chats.single().messages.single().mediaStatus)
        assertEquals(WX_MEDIA_ERROR, data.moments.single().images.single().status)
    }

    @Test fun aFailedStreamCannotInitializeAWalletWithPartialText() = runBlocking {
        disk.bootstrap()
        settings.save(WechatSettings(apiMode = WX_API_CUSTOM, customBaseUrl = "https://one.invalid"))
        store.write("s1", WechatData(nowMillis = 1_790_000_000_000L))
        val adapter = object : ProviderAdapter {
            override val id = ProviderCatalog.OPENAI_COMPATIBLE
            override val displayName = "test"
            override val capabilities = setOf(ProviderCapability.Chat)
            override suspend fun checkStatus(config: ProviderConfig) = ProviderStatus(true, "test")
            override suspend fun listModels(config: ProviderConfig) = emptyList<ProviderModel>()
            override fun streamGenerate(config: ProviderConfig, request: GenerateRequest) =
                flowOf(GenerateChunk.Completed("""{"balance":"50"}"""),
                    GenerateChunk.Failed(TellevError("interrupted", "stream closed"))).also { requests++ }
        }
        val testRegistry = ProviderRegistry(listOf(adapter))
        val client = WechatComms(disk, testRegistry, secrets, settings, store,
            MediaGenerationRunner(disk, testRegistry, secrets, media), media)
        assertFalse(client.initializeWallet("s1").ok)
        assertEquals(1, requests)
        assertNull(store.read("s1").wallet)
    }

    @Test fun anAbsolutePathCannotSendTheProfileToAnotherOrigin() = runBlocking {
        val profile = WxCustomApiProfile("a", "a", baseUrl = "https://one.invalid",
            chatPath = "https://two.invalid/chat/completions")
        val config = WechatSettings(apiMode = WX_API_CUSTOM, customApiProfiles = listOf(profile))
        assertNull(comms.resolveProviderConfig(config))
        val edited = comms.customApiConfig(profile.baseUrl, "test", "test", profile.chatPath, profile.chatPath)
        assertFalse(comms.testCustomApi(edited).available)
        assertTrue(comms.fetchCustomModels(edited).isFailure)
        assertEquals(0, requests)
    }

    @Test fun upgradedPhoneHonorsPresetAndSpeechGrants() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val models = ViewModelStore()
        Dispatchers.setMain(main)
        try {
            disk.bootstrap()
            val raw = """{"temperature":0.67,"order":[],"test":"phone-only"}"""
            settings.save(WechatSettings(presetModePresetName = "phone-only", presetModePresetJson = raw))
            val grants = java.util.concurrent.ConcurrentHashMap.newKeySet<PluginPermission>()
            grants += PluginPermission.SETTINGS_MANAGE
            suspend fun loadPhone(): WechatViewModel {
                val vm = withContext(main) {
                    WechatViewModel(disk, comms, settings, store, secrets, may = grants::contains)
                        .also { models.put("phone", it) }
                }
                withTimeout(5000) { vm.settings.first { it.presetModePresetJson == raw } }
                return vm
            }
            val denied = loadPhone()
            assertFalse(denied.canUseVoice())
            grants += PluginPermission.MEDIA
            assertFalse(denied.canUseVoice())
            grants += PluginPermission.NETWORK
            assertTrue(denied.canUseVoice())
            assertTrue(denied.canConfigureVoice())
            grants -= PluginPermission.NETWORK
            assertFalse(denied.canConfigureVoice())
            withContext(main) { models.clearAndJoin() }
            assertFalse(settings.loadForEdit().presetModeLibraryMigrated)
            assertTrue(disk.listPresets().none { it.id == "phone-only" })
            grants += PluginPermission.PRESET_WRITE
            val allowed = loadPhone()
            withTimeout(5000) { allowed.settings.first { it.presetModeLibraryMigrated } }
            assertEquals(raw, settings.loadForEdit().presetModePresetJson)
            assertEquals(1, disk.listPresets().count { it.id == "phone-only" })
            assertEquals(0, requests)
        } finally {
            withContext(main) { models.clearAndJoin() }
            Dispatchers.resetMain()
            main.close()
        }
    }

    @Test fun `keeping the WeChat info silences the persona prompt on the next visit`() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val models = ViewModelStore()
        Dispatchers.setMain(main)
        try {
            disk.bootstrap()
            disk.saveCharacter(CharacterCard("a", "Alice"))
            val session = ChatSession("s1", "test", "a", null, listOf(
                ChatMessage("m1", MessageRole.Character, "Alice", "<CurrentDateTime>2026-12-01 12:00</CurrentDateTime>", 1L),
            ))
            disk.saveChatSession(session)
            store.write("s1", WechatData(
                userInfo = WxUserInfo(nickname = "微信昵称", description = "微信描述"),
            ))
            val persona = Persona(id = "p1", name = "正文身份", description = "正文描述")
            val vm = withContext(main) {
                WechatViewModel(disk, comms, settings, store, secrets).also { models.put("wx", it); it.bindTo(session, persona) }
            }
            withTimeout(5000) { vm.data.first { it.userInfo.nickname == "微信昵称" } }
            withContext(main) { vm.onMePageEntered() }
            assertNotNull(vm.personaMismatch.value)

            withContext(main) { vm.keepChatPersona() }
            withTimeout(5000) { vm.data.first { it.personaMismatchDismissal?.personaId == "p1" } }
            assertEquals("p1", store.read("s1").personaMismatchDismissal?.personaId)

            // 再次进入「我」页：同一不一致不再提示。
            withContext(main) { vm.onMePageEntered() }
            assertNull(vm.personaMismatch.value)

            // 模拟重新打开页面 / 应用：新 ViewModel 读同一份存档，也不再提示。
            val fresh = withContext(main) {
                WechatViewModel(disk, comms, settings, store, secrets).also { models.put("wx2", it); it.bindTo(session, persona) }
            }
            withTimeout(5000) { fresh.data.first { it.personaMismatchDismissal?.personaId == "p1" } }
            withContext(main) { fresh.onMePageEntered() }
            assertNull(fresh.personaMismatch.value)

            // 正文换人：重新询问。
            withContext(main) { fresh.bindTo(session, Persona(id = "p2", name = "另一个人", description = "描述")) }
            assertNotNull(fresh.personaMismatch.value)
        } finally {
            withContext(main) { models.clearAndJoin() }
            Dispatchers.resetMain()
            main.close()
        }
    }

    @Test fun `a pending sync cannot change the next phone clock`() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val models = ViewModelStore()
        Dispatchers.setMain(main)
        try {
            disk.bootstrap()
            disk.saveCharacter(CharacterCard("a", "Alice"))
            fun session(id: String, date: String) = ChatSession(id, "test", "a", null, listOf(
                ChatMessage("m$id", MessageRole.Character, "Alice", "<CurrentDateTime>$date 12:00</CurrentDateTime>", 1L),
            ))
            val a = session("s1", "2026-12-01")
            val b = session("s2", "2026-12-09")
            disk.saveChatSession(a)
            disk.saveChatSession(b)
            val vm = withContext(main) {
                WechatViewModel(disk, comms, settings, store, secrets).also { models.put("wx", it); it.bindTo(a) }
            }
            val oldTime = withTimeout(5000) { vm.data.first { it.timeSynced }.nowMillis }
            withContext(main) {
                vm.onStoryChanged(a)
                vm.setDraft("same-chat", "session A draft")
                vm.requestOpenChat("same-chat")
                assertTrue(vm.drafts.value.isNotEmpty())
                vm.bindTo(b)
                assertTrue(vm.drafts.value.isEmpty())
                assertNull(vm.openChatRequest.value)
                vm.onStoryChanged(b)
            }
            val expected = withTimeout(5000) { vm.data.first { it.timeSynced && it.nowMillis != oldTime }.nowMillis }
            delay(1200) // past the 800 ms story debounce
            assertEquals(expected, store.read("s2").nowMillis)
            assertEquals(expected, vm.data.value.nowMillis)
            assertEquals(oldTime, store.read("s1").nowMillis)
        } finally {
            withContext(main) { models.clearAndJoin() }
            Dispatchers.resetMain()
            main.close()
        }
    }
}
