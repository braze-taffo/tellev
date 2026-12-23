package app.tellev.core.tts

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 双 provider 设置：conn 选择、情绪/指令括号开关、旧版扁平字段的迁移。 */
class TtsSettingsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun connFollowsSelectedProvider() {
        val settings = TtsSettings(
            provider = TTS_PROVIDER_VOXCPM2,
            local = TtsProviderConn(baseUrl = "http://127.0.0.1:8092", voices = listOf("a.wav"), connected = true),
            voxcpm2 = TtsProviderConn(baseUrl = "http://127.0.0.1:8093"),
        )
        assertEquals("http://127.0.0.1:8093", settings.conn().baseUrl)
        val updated = settings.withConn { it.copy(voices = listOf("b.wav"), connected = true) }
        assertEquals(listOf("b.wav"), updated.conn().voices)
        // 另一个 provider 的连接不受影响。
        assertEquals(listOf("a.wav"), updated.local.voices)
    }

    @Test
    fun emotionAndDirectiveFlagsAreIndexTtsOnly() {
        val local = TtsSettings(provider = TTS_PROVIDER_LOCAL)
        assertTrue(local.supportsEmotion())
        assertTrue(local.stripsToneDirectives())
        val vox = TtsSettings(provider = TTS_PROVIDER_VOXCPM2)
        assertFalse(vox.supportsEmotion())
        assertFalse(vox.stripsToneDirectives())
    }

    @Test
    fun readinessIsPerProvider() {
        val connected = TtsSettings(
            enabled = true,
            provider = TTS_PROVIDER_LOCAL,
            local = TtsProviderConn(
                baseUrl = "http://127.0.0.1:8092/",
                voices = listOf("a.wav"),
                connected = true,
                connectedBaseUrl = "http://127.0.0.1:8092",
            ),
            voxcpm2 = TtsProviderConn(baseUrl = "http://127.0.0.1:8093"),
        )
        assertTrue(connected.isReady())
        // 切到 VoxCPM2：还没连过，未就绪。
        assertFalse(connected.copy(provider = TTS_PROVIDER_VOXCPM2).isReady())
    }

    @Test
    fun legacyFlatSettingsMigrateIntoLocalConn() {
        val legacy = buildJsonObject {
            put("enabled", true)
            put("provider", TTS_PROVIDER_LOCAL)
            put("emotion", 0.3)
            put("previewText", "旧文本")
            put("baseUrl", "http://192.168.1.5:8092")
            put("connected", true)
            put("connectedBaseUrl", "http://192.168.1.5:8092")
            put("previewVoice", "软糯萝莉.wav")
            put("voices", Json.parseToJsonElement("""["软糯萝莉.wav", "01_冷冽低起伏/申鹤.wav"]"""))
        }
        val migrated = migrateLegacyTtsSettings(legacy)
        val settings = json.decodeFromJsonElement(TtsSettings.serializer(), migrated)
        assertEquals("http://192.168.1.5:8092", settings.local.baseUrl)
        assertTrue(settings.local.connected)
        assertEquals("软糯萝莉.wav", settings.local.previewVoice)
        assertEquals(listOf("软糯萝莉.wav", "01_冷冽低起伏/申鹤.wav"), settings.local.voices)
        assertEquals(0.3, settings.emotion, 0.0)
        assertEquals("旧文本", settings.previewText)
        assertEquals(TTS_DEFAULT_VOXCPM2_BASE_URL, settings.voxcpm2.baseUrl)
    }

    @Test
    fun newFormatSettingsPassThroughMigration() {
        val current = buildJsonObject {
            put("enabled", true)
            put("local", buildJsonObject { put("baseUrl", "http://127.0.0.1:8092") })
        }
        assertEquals(current, migrateLegacyTtsSettings(current))
        // 非 JSON 对象原样返回。
        assertTrue(migrateLegacyTtsSettings(JsonPrimitive("x")) is JsonPrimitive)
    }

    @Test
    fun voxcpm2KnobsDefaultAndRoundTrip() {
        // 旧存档没有这两个字段：读到服务端默认值（cfg 2.0 / timesteps 10），行为与旧版一致。
        val defaults = TtsSettings(provider = TTS_PROVIDER_VOXCPM2)
        assertEquals(TTS_DEFAULT_CFG, defaults.cfgValue, 0.0)
        assertEquals(TTS_DEFAULT_TIMESTEPS, defaults.inferenceTimesteps)
        // 序列化往返：改过的值原样落盘、原样读回。
        val json2 = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val changed = defaults.copy(cfgValue = 2.5, inferenceTimesteps = 12)
        val element = json2.encodeToJsonElement(TtsSettings.serializer(), changed)
        val restored = json2.decodeFromJsonElement(TtsSettings.serializer(), element)
        assertEquals(2.5, restored.cfgValue, 0.0)
        assertEquals(12, restored.inferenceTimesteps)
        assertTrue(changed.supportsVoxCpm2Params())
        assertFalse(defaults.copy(provider = TTS_PROVIDER_LOCAL).supportsVoxCpm2Params())
    }
}
