package app.tellev.feature.chat

import app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX
import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MediaGenPreset
import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.media.MediaTagScanner
import app.tellev.core.media.PromptStyleEntry
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.ProviderAdapter
import app.tellev.core.provider.ProviderCapability
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderModel
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.ProviderStatus
import app.tellev.core.model.TellevError
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDirectoryLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Exercises the media auto-generation trigger → queue → generate → persist pipeline in-JVM. */
class MediaGenerationCoordinatorTest {

    private class TestSecrets : SecretStore {
        private val values = ConcurrentHashMap<String, String>()
        override suspend fun putSecret(id: String, value: String) { values[id] = value }
        override suspend fun readSecret(id: String): String? = values[id]
        override suspend fun deleteSecret(id: String) { values.remove(id) }
        override suspend fun listSecretIds(): List<String> = values.keys.toList()
    }

    private class FakeComfyAdapter(private val outcome: GenerateChunk) : ProviderAdapter {
        override val id: String = ProviderCatalog.COMFYUI
        override val displayName = "ComfyUI"
        override val capabilities = setOf(ProviderCapability.Images)
        val requests = mutableListOf<Pair<ProviderConfig, GenerateRequest>>()
        override suspend fun checkStatus(config: ProviderConfig) = ProviderStatus(true, "test")
        override suspend fun listModels(config: ProviderConfig) = emptyList<ProviderModel>()
        override fun streamGenerate(config: ProviderConfig, request: GenerateRequest): kotlinx.coroutines.flow.Flow<GenerateChunk> =
            flowOf(outcome).also { requests += config to request }
    }

    private fun settings() = MediaGenSettings(
        enabled = true,
        mediaType = MEDIA_TYPE_IMAGE,
        comfyUrl = "http://127.0.0.1:8188",
        presets = listOf(
            MediaGenPreset(
                name = "p1",
                workflowJson = """{"9": {"inputs": {"text": "%prompt%"}, "class_type": "SaveImage"}}""",
                styles = listOf(PromptStyleEntry(name = "S1", prefix = "masterpiece", suffix = "detailed")),
                activeStyleIndex = 0,
            ),
        ),
        activePresetName = "p1",
        characterTags = mapOf("Lisa" to "1girl, chestnut hair"),
    )

    private fun message(content: String, id: String = "m1") = ChatMessage(
        id = id,
        role = MessageRole.Assistant,
        name = "Char",
        content = content,
        createdAtMillis = 1L,
    )

    private fun session(msg: ChatMessage) = ChatSession(
        id = "s1", title = "t", characterId = null, groupId = null, messages = listOf(msg),
    )

    private fun interrupted(msg: ChatMessage): ChatMessage {
        val json = Json.parseToJsonElement("""{"interrupted": true}""").jsonObject
        return msg.copy(metadata = json)
    }

    private fun waitUntil(timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > deadline) error("condition not met within ${timeoutMs}ms")
            Thread.sleep(50)
        }
    }

    private fun newCoordinator(
        root: java.nio.file.Path,
        adapter: ProviderAdapter,
        settings: MediaGenSettings? = null,
    ): MediaGenerationCoordinator {
        val store = FileStDataStore(StDirectoryLayout.fromRoot(root)).also { runBlocking { it.bootstrap() } }
        val extensionDir = root.resolve("extensions")
        val settingsStore = MediaGenSettingsStore(ExtensionSettingsStore(extensionDir))
        if (settings != null) runBlocking { settingsStore.save(settings) }
        return MediaGenerationCoordinator(
            dataStore = store,
            providerRegistry = ProviderRegistry(listOf(adapter)),
            secretStore = TestSecrets(),
            mediaStore = MediaGenerationStore(StDirectoryLayout.fromRoot(root)),
            settingsStore = settingsStore,
            scope = CoroutineScope(Dispatchers.Default),
        )
    }

    @Test
    fun `finalized message queues record, assembles prompt and persists done media`() {
        val root = Files.createTempDirectory("tellev-mediagen-ok-")
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val adapter = FakeComfyAdapter(
            GenerateChunk.Completed(Base64.getEncoder().encodeToString(pngBytes), "ok"),
        )
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")

        coordinator.onMessageFinalized(session(message("[image]Lisa smiles[/image]")), "m1")

        waitUntil { coordinator.mediaRecords.value.any { it.status == MediaGenStatus.DONE } }
        val record = coordinator.mediaRecords.value.single()
        assertEquals("s1:m1:0", record.id)
        assertEquals("user/images/", record.relativePath!!.substring(0, "user/images/".length))
        // Prompt pipeline: character tags injected, then style prefix/suffix assembled.
        assertEquals("masterpiece,Lisa, 1girl, chestnut hair smiles, detailed", record.finalPrompt)
        assertEquals("S1", record.prefixName)
        // The adapter received the comfy settings override and the final prompt.
        val (config, request) = adapter.requests.single()
        assertEquals("http://127.0.0.1:8188", config.baseUrl)
        assertEquals(record.finalPrompt, request.prompt.messages.single().content)
        val comfySettings = request.metadata["comfy_settings"]!!.jsonObject
        assertTrue(comfySettings["workflowJson"]!!.jsonPrimitive.content.contains("%prompt%"))
        // Persisted to disk.
        val persisted = MediaGenerationStore(StDirectoryLayout.fromRoot(root)).read("s1")
        assertEquals(1, persisted.size)
        assertEquals(MediaGenStatus.DONE, persisted[0].status)
    }

    @Test
    fun `rescan and cooldown do not duplicate records`() {
        val root = Files.createTempDirectory("tellev-mediagen-dup-")
        val adapter = FakeComfyAdapter(GenerateChunk.Completed(Base64.getEncoder().encodeToString(byteArrayOf(1)), "ok"))
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")

        val msg = message("[image]solo girl[/image]")
        coordinator.onMessageFinalized(session(msg), "m1")
        waitUntil { coordinator.mediaRecords.value.any { it.status == MediaGenStatus.DONE } }
        // Same message finalized again → existing slot skipped.
        coordinator.onMessageFinalized(session(msg), "m1")
        Thread.sleep(200)
        assertEquals(1, coordinator.mediaRecords.value.size)
        // A second message with the same prompt inside the cooldown window → hash cooldown skip.
        coordinator.onMessageFinalized(session(message("[image]solo girl[/image]", id = "m2")), "m2")
        Thread.sleep(300)
        assertEquals(1, coordinator.mediaRecords.value.size)
    }

    @Test
    fun `failed generation records error and blocks re-trigger with error card`() {
        val root = Files.createTempDirectory("tellev-mediagen-fail-")
        val adapter = FakeComfyAdapter(GenerateChunk.Failed(TellevError("boom", "comfy exploded")))
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")

        coordinator.onMessageFinalized(session(message("[image]a girl[/image]")), "m1")
        waitUntil { coordinator.mediaRecords.value.any { it.status == MediaGenStatus.ERROR } }
        assertEquals(1, adapter.requests.size)

        // A later message with the same prompt fails fast from the failure table (no new request).
        coordinator.onMessageFinalized(session(message("[image]a girl[/image]", id = "m2")), "m2")
        waitUntil { coordinator.mediaRecords.value.size == 2 }
        val fastFail = coordinator.mediaRecords.value.first { it.id == "s1:m2:0" }
        assertEquals(MediaGenStatus.ERROR, fastFail.status)
        assertEquals("comfy exploded", fastFail.error)
        assertEquals(1, adapter.requests.size)
    }

    @Test
    fun `interrupted messages are not scanned`() {
        val root = Files.createTempDirectory("tellev-mediagen-int-")
        val adapter = FakeComfyAdapter(GenerateChunk.Completed(Base64.getEncoder().encodeToString(byteArrayOf(1)), "ok"))
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")

        coordinator.onMessageFinalized(session(interrupted(message("[image]x[/image]"))), "m1")
        Thread.sleep(300)
        assertEquals(0, coordinator.mediaRecords.value.size)
        assertEquals(0, adapter.requests.size)
    }

    @Test
    fun `regenerate bypasses the failure table and re-enqueues`() {
        val root = Files.createTempDirectory("tellev-mediagen-retry-")
        val adapter = FakeComfyAdapter(GenerateChunk.Failed(TellevError("boom", "first fails")))
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")

        coordinator.onMessageFinalized(session(message("[image]retry girl[/image]")), "m1")
        waitUntil { coordinator.mediaRecords.value.any { it.status == MediaGenStatus.ERROR } }

        // A succeeding adapter: swap behavior via a second coordinator sharing the store is
        // heavier than needed — instead verify regenerate re-enqueues with a fresh request.
        coordinator.regenerate("s1:m1:0")
        waitUntil { adapter.requests.size == 2 }
        val record = coordinator.mediaRecords.value.single()
        assertEquals("retry girl", record.rawPrompt)
    }

    @Test
    fun `disabled settings never trigger`() {
        val root = Files.createTempDirectory("tellev-mediagen-off-")
        val adapter = FakeComfyAdapter(GenerateChunk.Completed(Base64.getEncoder().encodeToString(byteArrayOf(1)), "ok"))
        val coordinator = newCoordinator(root, adapter, settings().copy(enabled = false))
        coordinator.loadSession("s1")

        coordinator.onMessageFinalized(session(message("[image]x[/image]")), "m1")
        Thread.sleep(300)
        assertEquals(0, coordinator.mediaRecords.value.size)
    }

    @Test
    fun `declare and upscale model reach the adapter`() {
        val root = Files.createTempDirectory("tellev-mediagen-up-")
        val adapter = FakeComfyAdapter(GenerateChunk.Completed(Base64.getEncoder().encodeToString(byteArrayOf(1)), "ok"))
        val upscaled = settings().copy(
            presets = listOf(
                settings().presets[0].copy(
                    upscaleModel = "4x-ultrasharp",
                    workflowJson = """{"8": {"inputs": {"samples": ["3", 0]}, "class_type": "VAEDecode"},
                        "9": {"inputs": {"images": ["8", 0]}, "class_type": "SaveImage"}}""",
                ),
            ),
        )
        val coordinator = newCoordinator(root, adapter, upscaled)
        coordinator.loadSession("s1")

        val content = "[img_Declare]sunset over the sea[/img_Declare]\n[image]a sunset[/image]"
        coordinator.onMessageFinalized(session(message(content)), "m1")
        waitUntil { coordinator.mediaRecords.value.any { it.status == MediaGenStatus.DONE } }
        val record = coordinator.mediaRecords.value.first { it.status == MediaGenStatus.DONE }
        assertEquals("sunset over the sea", record.declare)
        val (_, request) = adapter.requests.single()
        val workflow = request.metadata["comfy_settings"]!!.jsonObject["workflowJson"]!!.jsonPrimitive.content
        assertTrue(workflow.contains("ImageUpscaleWithModel"))
        assertNotNull(record.prefixName)
        assertNull(record.error)
    }

    @Test
    fun `streaming trigger generates before finalize and lands on the floor`() {
        val root = Files.createTempDirectory("tellev-mediagen-stream-")
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val adapter = FakeComfyAdapter(
            GenerateChunk.Completed(Base64.getEncoder().encodeToString(pngBytes), "ok"),
        )
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")

        // Mid-stream tick: the paired tag is complete while the reply keeps streaming.
        coordinator.onStreamingText("s1", "story text\n[image]stream girl[/image]\nstill typing", isRegeneration = false)
        waitUntil { adapter.requests.size == 1 }

        // Provisional slot appears for the streaming bubble and completes in place.
        waitUntil { coordinator.streamingRecords.value.any { it.status == MediaGenStatus.DONE } }
        val provisional = coordinator.streamingRecords.value.single()
        assertEquals("streaming", provisional.messageId)
        assertEquals(0, provisional.occurrence)
        assertEquals("stream girl", provisional.rawPrompt)
        assertTrue(provisional.relativePath!!.startsWith("user/images/"))

        // No persisted record yet: it only lands when the floor finalizes (no duplicate trigger).
        assertTrue(coordinator.mediaRecords.value.isEmpty())
        val msg = message("story text\n[image]stream girl[/image]\nfull reply", id = "m1")
        coordinator.onMessageFinalized(session(msg), "m1")
        waitUntil { coordinator.mediaRecords.value.any { it.status == MediaGenStatus.DONE } }
        assertEquals(1, adapter.requests.size)
        // Handover: the provisional slot is gone once the persisted record exists.
        assertTrue(coordinator.streamingRecords.value.isEmpty())
        val record = coordinator.mediaRecords.value.single()
        assertEquals("s1:m1:0", record.id)
        assertEquals("stream girl", record.rawPrompt)
        // Persisted.
        assertEquals(1, MediaGenerationStore(StDirectoryLayout.fromRoot(root)).read("s1").size)
    }

    @Test
    fun `unclosed streaming tags do not trigger until finalized`() {
        val root = Files.createTempDirectory("tellev-mediagen-unclosed-")
        val adapter = FakeComfyAdapter(GenerateChunk.Completed(Base64.getEncoder().encodeToString(byteArrayOf(1)), "ok"))
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")

        // Half-open tag grows every tick mid-stream: only the finalized scan may act on it.
        coordinator.onStreamingText("s1", "draft [image]half prompt that keeps", isRegeneration = false)
        Thread.sleep(300)
        assertEquals(0, adapter.requests.size)

        coordinator.onMessageFinalized(session(message("draft [image]half prompt that keeps going", id = "m1")), "m1")
        waitUntil { coordinator.mediaRecords.value.any { it.status == MediaGenStatus.DONE } }
        assertEquals(1, adapter.requests.size)
    }

    @Test
    fun `streaming trigger is skipped for regeneration and disabled settings`() {
        val root = Files.createTempDirectory("tellev-mediagen-streamoff-")
        val adapter = FakeComfyAdapter(GenerateChunk.Completed(Base64.getEncoder().encodeToString(byteArrayOf(1)), "ok"))
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")

        coordinator.onStreamingText("s1", "[image]swiped girl[/image]", isRegeneration = true)
        Thread.sleep(300)
        assertEquals(0, adapter.requests.size)
    }


    /** Adapter whose outcomes follow a script (call N gets outcomes[N], the last one repeats). */
    private class ScriptedAdapter(private val outcomes: List<GenerateChunk>) : ProviderAdapter {
        override val id: String = ProviderCatalog.COMFYUI
        override val displayName = "Scripted"
        override val capabilities = setOf(ProviderCapability.Images)
        val requests = mutableListOf<Pair<ProviderConfig, GenerateRequest>>()
        private val calls = java.util.concurrent.atomic.AtomicInteger()
        override suspend fun checkStatus(config: ProviderConfig) = ProviderStatus(true, "test")
        override suspend fun listModels(config: ProviderConfig) = emptyList<ProviderModel>()
        override fun streamGenerate(config: ProviderConfig, request: GenerateRequest): kotlinx.coroutines.flow.Flow<GenerateChunk> {
            val index = calls.getAndIncrement()
            requests += config to request
            return flowOf(if (index < outcomes.size) outcomes[index] else outcomes.last())
        }
    }

    private fun pendingBare(
        messageId: String = "m1",
        occurrence: Int = 0,
        text: String = "[image]imported girl[/image]",
    ): MediaPreviewItem.Pending {
        val tag = MediaTagScanner.scanMediaTagsMulti(text, listOf(DEFAULT_MEDIA_TAG_REGEX))[occurrence]
        return MediaPreviewItem.Pending(
            recordId = null,
            messageId = messageId,
            occurrence = occurrence,
            promptHash = tag.promptHash,
            modifiedPrompt = tag.modifiedPrompt,
            rawPrompt = tag.rawPrompt,
            declare = null,
            mediaType = MEDIA_TYPE_IMAGE,
            kind = MediaPreviewItemKind.PENDING,
            error = null,
            seq = 1,
        )
    }

    @Test
    fun `bare dormant tag retry creates its slot record and generates`() {
        val root = Files.createTempDirectory("tellev-mediagen-bare-")
        val adapter = FakeComfyAdapter(
            GenerateChunk.Completed(Base64.getEncoder().encodeToString(byteArrayOf(9)), "ok"),
        )
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")

        // An imported floor that never went through the trigger: a bare tag, no record.
        coordinator.retryUnfulfilled(pendingBare())

        waitUntil { coordinator.mediaRecords.value.any { it.status == MediaGenStatus.DONE } }
        val record = coordinator.mediaRecords.value.single()
        assertEquals("s1:m1:0", record.id)
        assertEquals("imported girl", record.rawPrompt)
        assertEquals(1, adapter.requests.size)
        // The retry generates through the same style pipeline as an automatic trigger.
        assertEquals("masterpiece,imported girl, detailed", record.finalPrompt)
        // Double-tap while generating is a no-op (hash lock).
        coordinator.retryUnfulfilled(pendingBare())
        Thread.sleep(200)
        assertEquals(1, adapter.requests.size)
    }

    @Test
    fun `floor regeneration forces random seed, skips past failures and reports a summary`() {
        val root = Files.createTempDirectory("tellev-mediagen-floor-")
        val ok = GenerateChunk.Completed(Base64.getEncoder().encodeToString(byteArrayOf(1)), "ok")
        val boom = GenerateChunk.Failed(TellevError("boom", "regen fails once"))
        // Calls: two initial generations succeed, the first regen call fails, the second succeeds.
        val adapter = ScriptedAdapter(listOf(ok, ok, boom, ok))
        val fixedSeed = settings().let { s ->
            s.copy(presets = s.presets.map { p -> p.copy(seed = 42L, forceRandomSeed = false) })
        }
        val coordinator = newCoordinator(root, adapter, fixedSeed)
        coordinator.loadSession("s1")

        val content = "[image]aa[/image][image]bb[/image]"
        coordinator.onMessageFinalized(session(message(content)), "m1")
        waitUntil { coordinator.mediaRecords.value.count { it.status == MediaGenStatus.DONE } == 2 }
        assertEquals(2, adapter.requests.size)
        // Automatic triggers honor the preset's fixed seed.
        adapter.requests.forEach { (_, request) ->
            val comfy = request.metadata["comfy_settings"]!!.jsonObject
            assertEquals(42L, comfy["seed"]!!.jsonPrimitive.long)
        }

        coordinator.regenerateFloor(floorIndex = 0, messageId = "m1")
        waitUntil { adapter.requests.size == 4 }
        waitUntil { coordinator.floorRegenBusy.value.isEmpty() }
        // Floor regeneration forces the seed random per generation. The settings JSON omits
        // default-valued fields, so a forced random seed (-1) may be absent entirely.
        val regenSeeds = adapter.requests.drop(2).map { (_, request) ->
            request.metadata["comfy_settings"]!!.jsonObject["seed"]?.jsonPrimitive?.long ?: -1L
        }
        assertEquals(listOf(-1L, -1L), regenSeeds)
        // A failed regeneration keeps its record DONE (old image stays).
        assertTrue(coordinator.mediaRecords.value.all { it.status == MediaGenStatus.DONE })
        // Summary event: 1 success, 1 failure.
        val event = runBlocking {
            kotlinx.coroutines.withTimeoutOrNull(5_000) { coordinator.floorRegenEvents.first() }
        }
        assertEquals(MediaGenerationCoordinator.FloorRegenEvent(0, ok = 1, fail = 1), event)
    }

    @Test fun `no workflow leaves paired tags untouched in stream and final message`() = runBlocking {
        val root = Files.createTempDirectory("tellev-unconfigured")
        val adapter = FakeComfyAdapter(GenerateChunk.Completed("eA==", "ok"))
        val coordinator = newCoordinator(root, adapter)
        coordinator.loadSession("s1")
        val text = "[image]cloud[/image]"
        coordinator.onStreamingText("s1", text, false)
        coordinator.onMessageFinalized(session(message(text)), "m1").join()
        assertTrue(coordinator.mediaRecords.value.isEmpty())
        assertTrue(coordinator.streamingRecords.value.isEmpty())
        assertTrue(adapter.requests.isEmpty())
    }

    @Test fun `interrupted stream cannot hand off to a different session with the same prompt`() {
        val root = Files.createTempDirectory("tellev-media-switch")
        val adapter = FakeComfyAdapter(GenerateChunk.Completed("eA==", "ok"))
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")
        val text = "[image]cloud[/image]"
        coordinator.onStreamingText("s1", text, false)
        waitUntil { coordinator.streamingRecords.value.singleOrNull()?.status == MediaGenStatus.DONE }
        val old = coordinator.streamingRecords.value.single().relativePath!!
        coordinator.loadSession("s2")
        coordinator.onMessageFinalized(session(message(text)).copy(id = "s2"), "m1")
        waitUntil { coordinator.mediaRecords.value.singleOrNull()?.status == MediaGenStatus.DONE }
        val new = coordinator.mediaRecords.value.single()
        assertEquals("s2", new.sessionId)
        assertTrue(old != new.relativePath)
        assertEquals(2, adapter.requests.size)
        waitUntil { !Files.exists(root.resolve(old)) }
    }

    @Test fun `editing a tag in the same slot replaces its image`() {
        val root = Files.createTempDirectory("tellev-media-edit")
        val adapter = FakeComfyAdapter(GenerateChunk.Completed("eA==", "ok"))
        val coordinator = newCoordinator(root, adapter, settings())
        coordinator.loadSession("s1")
        for (word in listOf("cloud", "lake")) {
            coordinator.onMessageFinalized(session(message("[image]$word[/image]")), "m1")
            waitUntil { coordinator.mediaRecords.value.singleOrNull()?.let {
                it.status == MediaGenStatus.DONE && it.rawPrompt == word
            } == true }
        }
        assertEquals(2, adapter.requests.size)
        assertEquals("lake", MediaGenerationStore(StDirectoryLayout.fromRoot(root)).read("s1").single().rawPrompt)
    }

    @Test fun `a late job cannot recreate a deleted session or leave an orphan image`() = runBlocking {
        val root = Files.createTempDirectory("tellev-media-delete")
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val adapter = object : ProviderAdapter by FakeComfyAdapter(GenerateChunk.Completed("eA==", "ok")) {
            override fun streamGenerate(config: ProviderConfig, request: GenerateRequest) = kotlinx.coroutines.flow.flow {
                started.complete(Unit)
                resume.await()
                emit(GenerateChunk.Completed("eA==", "ok"))
            }
        }
        val coordinator = newCoordinator(root, adapter, settings())
        val layout = StDirectoryLayout.fromRoot(root)
        coordinator.loadSession("s1")
        coordinator.onMessageFinalized(session(message("[image]cloud[/image]")), "m1")
        waitUntil { started.isCompleted }
        coordinator.deleteSessionMedia("s1")
        coordinator.loadSession("s2")
        coordinator.onMessageFinalized(session(message("[image]lake[/image]")).copy(id = "s2"), "m1")
        resume.complete(Unit)
        // The second queued job completing is a barrier for all writes from the first.
        waitUntil { coordinator.mediaRecords.value.singleOrNull()?.status == MediaGenStatus.DONE }
        assertTrue(MediaGenerationStore(layout).read("s1").isEmpty())
        assertEquals(1, layout.userImages.toFile().listFiles()!!.count { it.name.startsWith("mag-") })
    }
}
