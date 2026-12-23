package app.tellev.core.tts

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本机部署安装提示词资产：服务商 → 资产路径映射、资产存在且含完整服务契约关键字、
 * 不含作者本机专属路径/代理端口，也不残留对另一份提示词的交叉引用。
 */
class TtsInstallPromptAssetsTest {
    @Test
    fun mapsProviderToInstalledPromptAsset() {
        assertEquals("guide/tts/install-index-tts.md", ttsInstallPromptAsset(TTS_PROVIDER_LOCAL))
        assertEquals("guide/tts/install-voxcpm2.md", ttsInstallPromptAsset(TTS_PROVIDER_VOXCPM2))
        assertEquals("guide/tts/install-index-tts.md", ttsInstallPromptAsset(null))
        assertEquals("guide/tts/install-index-tts.md", ttsInstallPromptAsset("legacy-unknown"))
    }

    @Test
    fun indexTtsPromptIsSelfContainedAndGeneric() {
        val text = readPrompt(TTS_INSTALL_PROMPT_INDEX_ASSET)
        listOf(
            "IndexTTS-2.5",
            "/v1/audio/voices",
            "/v1/audio/speech",
            "start_api.bat",
            "8092",
            "emotion",
            "X-Cache",
            "voices/",
        ).forEach { marker -> assertTrue("missing '$marker' in $TTS_INSTALL_PROMPT_INDEX_ASSET", text.contains(marker)) }
        assertNoAuthorTraces(text, TTS_INSTALL_PROMPT_INDEX_ASSET)
    }

    @Test
    fun voxCpm2PromptIsSelfContainedAndGeneric() {
        val text = readPrompt(TTS_INSTALL_PROMPT_VOXCPM2_ASSET)
        listOf(
            "VoxCPM2",
            "/v1/audio/voices",
            "/v1/audio/speech",
            "start_api.bat",
            "8093",
            "cfg_value",
            "inference_timesteps",
            "split_paren_segments",
            "X-Cache",
        ).forEach { marker -> assertTrue("missing '$marker' in $TTS_INSTALL_PROMPT_VOXCPM2_ASSET", text.contains(marker)) }
        assertNoAuthorTraces(text, TTS_INSTALL_PROMPT_VOXCPM2_ASSET)
    }

    private fun assertNoAuthorTraces(text: String, asset: String) {
        val localPath = Regex("""(?i)[a-z]:[\\/](users[\\/]|voice|comfyui|anaconda3|ai[\\/]tellev)""")
        assertFalse("local path leaked into $asset", localPath.containsMatchIn(text))
        listOf(
            "127.0.0.1:7897",
            "tts-api-server-generic.md",
        ).forEach { trace -> assertFalse("author trace '$trace' leaked into $asset", text.contains(trace)) }
        assertFalse("$asset should be UTF-8 without replacement chars", text.contains('�'))
    }

    private fun readPrompt(assetPath: String): String {
        val file = assetsRootDir().resolve(assetPath)
        assertTrue("missing asset ${file.toAbsolutePath()}", Files.isRegularFile(file))
        val text = String(Files.readAllBytes(file), StandardCharsets.UTF_8)
        assertTrue("asset $assetPath is empty", text.isNotBlank())
        return text
    }

    /** Walks up from the test working directory so the test works from app/ or the repo root. */
    private fun assetsRootDir(): Path {
        var dir: Path? = Paths.get("").toAbsolutePath()
        while (dir != null) {
            val candidate = dir.resolve("app/src/main/assets")
            if (Files.isDirectory(candidate)) return candidate
            dir = dir.parent
        }
        error("assets directory not found, starting from ${Paths.get("").toAbsolutePath()}")
    }
}