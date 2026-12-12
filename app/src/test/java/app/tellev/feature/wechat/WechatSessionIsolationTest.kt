package app.tellev.feature.wechat

import androidx.lifecycle.ViewModelStore
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.media.MediaGenPreset
import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.model.*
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
        media.save(MediaGenSettings(enabled = false, presets = listOf(MediaGenPreset("test", workflowJson = "{}"))))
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
                vm.bindTo(b)
                vm.onStoryChanged(b)
            }
            val expected = withTimeout(5000) { vm.data.first { it.timeSynced && it.nowMillis != oldTime }.nowMillis }
            delay(1200) // past the 800 ms story debounce
            assertEquals(expected, store.read("s2").nowMillis)
            assertEquals(expected, vm.data.value.nowMillis)
            assertEquals(oldTime, store.read("s1").nowMillis)
        } finally {
            withContext(main) { models.clear() }
            Dispatchers.resetMain()
            main.close()
        }
    }
}
