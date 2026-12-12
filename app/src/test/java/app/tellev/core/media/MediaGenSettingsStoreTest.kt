package app.tellev.core.media

import app.tellev.core.extension.ExtensionSettingsStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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

    @Test fun unavailableKeyDisablesGenerationWithoutOverwritingSettings() = runBlocking {
        val root = Files.createTempDirectory("tellev-media-key")
        try {
            val secrets = Secrets()
            val store = MediaGenSettingsStore(ExtensionSettingsStore(root), secrets)
            val saved = MediaGenSettings(enabled = true, presets = listOf(MediaGenPreset(name = "test", comfyAuth = "dummy")))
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
            comfyUrl = "http://10.0.2.2:8188",
            comfyListCache = ComfyListCache(
                url = "http://10.0.2.2:8188",
                checkpoints = listOf("a.safetensors"),
                samplers = listOf("euler"),
                schedulers = listOf("karras"),
                loras = listOf("add_detail"),
                upscaleModels = listOf("4x-UltraSharp"),
            ),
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
        assertEquals("http://x:8188", loaded.comfyUrl)
        assertEquals("old", loaded.presets.single().name)
        assertTrue(loaded.presets.single().styles.isEmpty())
        assertNull(loaded.comfyListCache)
    }

    @Test
    fun `new presets default to one style entry`() {
        val preset = MediaGenPreset(name = "fresh")
        assertEquals(1, preset.styles.size)
        assertNotNull(preset.styles.single())
    }
}
