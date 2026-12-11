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
