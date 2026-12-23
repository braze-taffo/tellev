package app.tellev.core.tts

import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 服务端错误体解析：统一形状取 error.message，逐级回退 detail / message / 原文。 */
class IndexTtsClientTest {
    private val client = IndexTtsClient(OkHttpClient())

    @Test
    fun parsesUnifiedErrorShapeMessage() {
        val body = """{"error":{"message":"音色不存在：x.wav，可用：a.wav","type":"invalid_request_error","param":null,"code":404},"detail":"not found"}"""
        assertEquals("音色不存在：x.wav，可用：a.wav", client.parseErrorDetail(body))
    }

    @Test
    fun fallsBackToDetailWhenNoErrorObject() {
        assertEquals("missing field", client.parseErrorDetail("""{"detail":"missing field"}"""))
        assertEquals("只有 message", client.parseErrorDetail("""{"message":"只有 message"}"""))
    }

    @Test
    fun fallsBackToRawTextWhenNotJson() {
        assertEquals("Internal Server Error", client.parseErrorDetail("Internal Server Error"))
        assertEquals("", client.parseErrorDetail("   "))
    }

    // ── 请求体：仅 input / voice / 按需 emotion / 按需 VoxCPM2 参数（不发 null，不发遗留字段） ──

    @Test
    fun speechPayloadKeepsCoreFieldsOnlyAndOmitsAbsentEmotion() {
        val withEmotion = speechPayload("你好", "软糯萝莉.wav", 0.6)
        assertEquals(
            setOf("input", "voice", "emotion"),
            withEmotion.keys,
        )
        assertEquals("你好", withEmotion["input"]?.jsonPrimitive?.content)
        assertEquals("软糯萝莉.wav", withEmotion["voice"]?.jsonPrimitive?.content)
        assertEquals(0.6, withEmotion["emotion"]!!.jsonPrimitive.double, 0.0)

        val withoutEmotion = speechPayload("(轻快)你好", "vox.wav", null)
        assertEquals(setOf("input", "voice"), withoutEmotion.keys)
        assertFalse(withoutEmotion.containsKey("emotion"))
        assertFalse(withoutEmotion.containsKey("cfg_value"))
        assertFalse(withoutEmotion.containsKey("inference_timesteps"))
        assertFalse(withoutEmotion.containsKey("model"))
        assertFalse(withoutEmotion.containsKey("response_format"))
        // 语气指令括号原样保留，由后端按引擎策略处理。
        assertEquals("(轻快)你好", withoutEmotion["input"]?.jsonPrimitive?.content)
    }

    @Test
    fun speechPayloadCarriesVoxCpm2KnobsOnlyWhenSet() {
        val withKnobs = speechPayload("(轻快)你好", "vox.wav", null, cfgValue = 2.5, inferenceTimesteps = 12)
        assertEquals(setOf("input", "voice", "cfg_value", "inference_timesteps"), withKnobs.keys)
        assertEquals(2.5, withKnobs["cfg_value"]!!.jsonPrimitive.double, 0.0)
        assertEquals(12, withKnobs["inference_timesteps"]!!.jsonPrimitive.int)
        // 情绪字段与 VoxCPM2 参数互斥：IndexTTS 路径绝不带 cfg/timesteps。
        val local = speechPayload("你好", "a.wav", 0.8, cfgValue = null, inferenceTimesteps = null)
        assertEquals(setOf("input", "voice", "emotion"), local.keys)
    }
}