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
    fun `new presets default to one style entry`() {
        val preset = MediaGenPreset(name = "fresh")
        assertEquals(1, preset.styles.size)
        assertNotNull(preset.styles.single())
    }
}
