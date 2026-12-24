package app.tellev.core.media

import app.tellev.core.extension.ExtensionSettingsStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Round-trips [MediaGenSettingsStore], including the ComfyUI list cache and legacy fields. */
class MediaGenSettingsStoreTest {
    private class Secrets : app.tellev.core.security.SecretStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun putSecret(id: String, value: String) { values[id] = value }
        var available = true
        override suspend fun readSecret(id: String): String? {
            check(available)
            return values[id]
        }
        override suspend fun deleteSecret(id: String) { values.remove(id) }
        override suspend fun listSecretIds() = values.keys.toList()
    }

    @Test fun pluginOptionsMigrateLegacyProfilesAndOnlyEditTheSelectedOne() = runBlocking {
        val root = Files.createTempDirectory("media-plugin-options")
        try {
            val disk = app.tellev.core.storage.FileStDataStore(app.tellev.core.storage.StDirectoryLayout.fromRoot(root))
            disk.bootstrap()
            val ext = ExtensionSettingsStore(disk.layout.extensions)
            val secrets = Secrets()
            val store = MediaGenSettingsStore(ext, secrets)
            val changes = mutableListOf<MediaGenSettings>()
            val api = app.tellev.feature.settings.SettingsDataCapabilities(disk, secrets, store) { changes.add(it) }
            suspend fun update(key: String, value: String) = api.call(
                Json.parseToJsonElement("""{"action":"media.update","key":"$key","value":$value}""").jsonObject,
            ) {}
            val id = MediaGenSettingsStore.EXTENSION_ID
            val fixture = """{"settings":{"enabled":false,"mediaType":"video","cooldownMs":63000,
                "comfyUrl":"https://example.invalid","presets":[
                    {"name":"a","workflowJson":"workflow-A","comfyAuth":"dummy-a","future":{"n":2}},
                    {"name":"b","workflowJson":"workflow-B","comfyAuth":"dummy-b","future":{"n":3}}
                ],"activePresetName":"b","foreign":"untouched"}}"""
            ext.saveSettings(id, Json.parseToJsonElement(fixture).jsonObject)
            val response = update("enabled", "true")
            assertTrue("dummy-" !in response.toString() && "workflow-" !in response.toString())
            val migrated = store.loadForEdit()
            assertEquals(listOf(false, true), migrated.presets.map { it.enabled })
            assertEquals(listOf("dummy-a", "dummy-b"), migrated.presets.map { it.comfyAuth })
            assertEquals(listOf("workflow-A", "workflow-B"), migrated.presets.map { it.workflowJson })
            assertEquals(listOf(63000L, 63000L), migrated.presets.map { it.cooldownMs })
            assertEquals(listOf(MEDIA_TYPE_VIDEO, MEDIA_TYPE_VIDEO), migrated.presets.map { it.mediaType })
            update("activePresetName", "\"a\"")
            update("cooldownMs", "12")
            update("mediaType", "\"$MEDIA_TYPE_IMAGE\"")
            val changed = store.loadForEdit()
            assertEquals(migrated.presets.last(), changed.presets.last())
            assertEquals(migrated.presets.first().copy(cooldownMs = 12, mediaType = MEDIA_TYPE_IMAGE), changed.activePreset())
            assertEquals(changed, changes.last())
            val raw = ext.getSettings(id).getValue("settings").jsonObject
            assertTrue("comfyAuth" !in raw.toString() && "enabled" !in raw && "mediaType" !in raw)
            assertEquals("untouched", raw.getValue("foreign").jsonPrimitive.content)
            assertEquals(listOf("2", "3"), raw.getValue("presets").jsonArray.map {
                it.jsonObject.getValue("future").jsonObject.getValue("n").jsonPrimitive.content
            })
            assertTrue(runCatching { update("comfyUrl", "\"https://other.invalid\"") }.isFailure)
            assertEquals(4, changes.size)
            assertEquals(changed, store.loadForEdit())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test fun unavailableKeyDisablesGenerationWithoutOverwritingSettings() = runBlocking {
        val root = Files.createTempDirectory("tellev-media-key")
        try {
            val secrets = Secrets()
            val store = MediaGenSettingsStore(ExtensionSettingsStore(root), secrets)
            val saved = MediaGenSettings(presets = listOf(MediaGenPreset(name = "test", enabled = true, comfyAuth = "dummy")))
            store.save(saved)
            secrets.available = false
            assertTrue(!store.load().enabled)
            assertTrue(runCatching { store.loadForEdit() }.isFailure)
            secrets.available = true
            assertEquals(saved, store.loadForEdit())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test fun `legacy and new ComfyUI credentials never enter backups and survive rename until cleared`() = runBlocking {
        val root = Files.createTempDirectory("tellev-auth")
        val zip = Files.createTempFile("tellev-backup", ".zip")
        try {
            val layout = app.tellev.core.storage.StDirectoryLayout.fromRoot(root)
            val disk = app.tellev.core.storage.FileStDataStore(layout)
            disk.bootstrap()
            val ext = ExtensionSettingsStore(layout.extensions)
            val secrets = Secrets()
            val store = MediaGenSettingsStore(ext, secrets)
            val dummy = "test-user:fake-password"
            val legacy = """{"settings":{"presets":[{"name":"old","comfyAuth":"$dummy"}]}}"""
            ext.saveSettings(MediaGenSettingsStore.EXTENSION_ID, Json.parseToJsonElement(legacy).jsonObject)
            suspend fun checkBackup() {
                disk.exportBackup(zip, includeSecrets = false)
                java.util.zip.ZipFile(zip.toFile()).use { file ->
                    val entry = file.getEntry("extensions/media-auto-generation/settings.json")
                    assertTrue(dummy !in file.getInputStream(entry).bufferedReader().readText())
                }
            }
            checkBackup()
            val migrated = store.load()
            assertEquals(dummy, migrated.activePreset()?.comfyAuth)
            assertTrue(dummy !in ext.getSettings(MediaGenSettingsStore.EXTENSION_ID).toString())
            Files.walk(layout.extensions).use { paths ->
                paths.filter { it.fileName.toString().endsWith(".original") }.forEach {
                    assertTrue(dummy !in it.toFile().readText())
                }
            }
            store.save(migrated.withActivePresetRenamed("new"))
            val renamed = store.load()
            assertEquals("new", renamed.activePreset()?.name)
            assertEquals(dummy, renamed.activePreset()?.comfyAuth)
            assertTrue(comfyAuthHeaders(dummy).getValue("Authorization").startsWith("Basic "))
            checkBackup()
            store.save(renamed.copy(presets = listOf(renamed.activePreset()!!.copy(comfyAuth = ""))))
            assertTrue(secrets.listSecretIds().isEmpty())
            assertEquals("", store.load().activePreset()?.comfyAuth)
        } finally {
            Files.deleteIfExists(zip)
            root.toFile().deleteRecursively()
        }
    }


    @Test
    fun `comfy list cache round-trips`() = runBlocking {
        val root = Files.createTempDirectory("mediagen-store")
        val store = MediaGenSettingsStore(ExtensionSettingsStore(root.resolve("extensions")))
        val settings = MediaGenSettings(
            presets = listOf(
                MediaGenPreset(
                    name = "p",
                    comfyUrl = "http://10.0.2.2:8188",
                    comfyListCache = ComfyListCache(
                        url = "http://10.0.2.2:8188",
                        checkpoints = listOf("a.safetensors"),
                        samplers = listOf("euler"),
                        schedulers = listOf("karras"),
                        loras = listOf("add_detail"),
                        upscaleModels = listOf("4x-UltraSharp"),
                    ),
                ),
            ),
            activePresetName = "p",
        )
        store.save(settings)
        val loaded = store.load()
        assertEquals(settings.comfyListCache, loaded.comfyListCache)
        assertEquals("http://10.0.2.2:8188", loaded.comfyListCache?.url)
    }

    @Test
    fun `legacy negativePrompt field is ignored on load`() = runBlocking {
        val root = Files.createTempDirectory("mediagen-legacy")
        val extStore = ExtensionSettingsStore(root.resolve("extensions"))
        val store = MediaGenSettingsStore(extStore)
        val json = """
            {"settings": {
                "comfyUrl": "http://x:8188",
                "presets": [{"name": "old", "negativePrompt": "lowres", "styles": []}]
            }}
        """.trimIndent()
        // Write through the raw extension store to simulate pre-migration persisted data.
        extStore.saveSettings(
            "media-auto-generation",
            Json.parseToJsonElement(json).jsonObject,
        )
        val loaded = store.load()
        // 配置档升级：全局 comfyUrl 迁移进每个档，getter 委托激活档后语义不变。
        assertEquals("http://x:8188", loaded.comfyUrl)
        assertEquals("old", loaded.presets.single().name)
        assertEquals("http://x:8188", loaded.presets.single().comfyUrl)
        assertTrue(loaded.presets.single().styles.isEmpty())
        assertNull(loaded.comfyListCache)
    }

    @Test
    fun `legacy globals seed every preset once`() = runBlocking {
        val root = Files.createTempDirectory("mediagen-v1")
        val extStore = ExtensionSettingsStore(root.resolve("extensions"))
        val store = MediaGenSettingsStore(extStore)
        val json = """
            {"settings": {
                "enabled": false,
                "mediaType": "disabled",
                "cooldownMs": 60000,
                "comfyUrl": "http://old:8188",
                "characterTags": {"Lisa": "1girl"},
                "beautyPack": {"beauty:a": "legacy"},
                "presets": [
                    {"name": "a", "workflowJson": "{}"},
                    {"name": "b", "workflowJson": "", "comfyUrl": "http://kept:8188"}
                ],
                "activePresetName": "b"
            }}
        """.trimIndent()
        extStore.saveSettings(
            "media-auto-generation",
            Json.parseToJsonElement(json).jsonObject,
        )
        val loaded = store.load()
        assertEquals(listOf("a", "b"), loaded.presets.map { it.name })
        assertEquals("b", loaded.activePresetName)
        // 全局值压进每个档；档里已有的（b 的地址）不被覆盖。
        assertEquals("http://old:8188", loaded.presets[0].comfyUrl)
        assertEquals("http://kept:8188", loaded.presets[1].comfyUrl)
        assertEquals(false, loaded.presets[0].enabled)
        // 旧 disabled 媒体类型收敛为图片模式。
        assertEquals(MEDIA_TYPE_IMAGE, loaded.mediaType)
        assertEquals(60000L, loaded.cooldownMs)
        assertEquals(mapOf("Lisa" to "1girl"), loaded.characterTags)
        assertEquals(mapOf("beauty:a" to "legacy"), loaded.effectiveBeautyPack())
        // 迁移幂等：新形状文件（无全局键）直接按新模型解码，不再触碰档内字段。
        store.save(loaded.copy(presets = loaded.presets.map { it.copy(enabled = true) }))
        val reloaded = store.load()
        assertEquals(true, reloaded.enabled)
        assertEquals("http://old:8188", reloaded.presets[0].comfyUrl)
    }

    @Test
    fun switchingProfilesDoesNotMixCredentialsOrAcceptAStaleStyleAdvance() = runBlocking {
        val root = Files.createTempDirectory("media-independent")
        try {
            val ext = ExtensionSettingsStore(root.resolve("extensions"))
            val secrets = Secrets()
            val store = MediaGenSettingsStore(ext, secrets)
            val a = MediaGenPreset("a", comfyUrl = "https://one.invalid", comfyAuth = "test-one",
                enabled = false, characterTags = mapOf("Alice" to "one"))
            val b = MediaGenPreset("b", comfyUrl = "https://two.invalid", comfyAuth = "test-two",
                mediaType = MEDIA_TYPE_VIDEO, videoDefaultSound = true, cooldownMs = 12345L)
            val initial = MediaGenSettings(presets = listOf(a, b), activePresetName = "a")
            store.save(initial)
            assertEquals(initial, store.load())
            val selected = initial.copy(activePresetName = "b")
            store.save(selected)
            store.advanceStyle(a, a.copy(styleCursorUsed = 1))
            assertEquals(selected, store.load())
            val moved = b.copy(comfyUrl = "https://other.invalid", comfyAuth = "")
            store.save(selected.copy(presets = listOf(a, moved)))
            store.advanceStyle(b, b.copy(styleCursorUsed = 2))
            assertEquals(moved, store.load().activePreset())
            assertEquals(a, store.load().presets.first())
            val exported = ext.getSettings(MediaGenSettingsStore.EXTENSION_ID).toString()
            assertTrue("test-one" !in exported && "test-two" !in exported && "comfyAuth" !in exported)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `new presets default to one style entry`() {
        val preset = MediaGenPreset(name = "fresh")
        assertEquals(1, preset.styles.size)
        assertNotNull(preset.styles.single())
    }
}
