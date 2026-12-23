package app.tellev.core.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 音色兼容解析与显示名：裸文件名补全成完整相对路径（唯一匹配）、原样透传已在列表里的路径、
 * 找不到或同名多义返回 null；显示名按「目录 / 文件名」分层展示。
 */
class TtsVoiceResolveTest {
    private val voices = listOf(
        "软糯萝莉.wav",
        "01_冷冽低起伏/01冷冽低起伏_申鹤_极清冷平直少情绪起伏.wav",
        "分类/子分类/深层.wav",
    )

    @Test
    fun passesThroughServerSpellingForKnownPaths() {
        assertEquals("软糯萝莉.wav", resolveTtsVoice("软糯萝莉.wav", voices))
        assertEquals(
            "01_冷冽低起伏/01冷冽低起伏_申鹤_极清冷平直少情绪起伏.wav",
            resolveTtsVoice("01_冷冽低起伏/01冷冽低起伏_申鹤_极清冷平直少情绪起伏.wav", voices),
        )
    }

    @Test
    fun matchesPathsCaseInsensitivelyAndWithoutExtension() {
        assertEquals("软糯萝莉.wav", resolveTtsVoice("软糯萝莉", voices))
        assertEquals(
            "01_冷冽低起伏/01冷冽低起伏_申鹤_极清冷平直少情绪起伏.wav",
            resolveTtsVoice("01_冷冽低起伏/01冷冽低起伏_申鹤_极清冷平直少情绪起伏.WAV", voices),
        )
    }

    @Test
    fun completesBareFileNameToUniqueSubdirectoryEntry() {
        assertEquals(
            "分类/子分类/深层.wav",
            resolveTtsVoice("深层.wav", voices),
        )
    }

    @Test
    fun toleratesBackslashesAndWhitespace() {
        assertEquals("软糯萝莉.wav", resolveTtsVoice(" 软糯萝莉.wav ", voices))
        assertEquals(
            "分类/子分类/深层.wav",
            resolveTtsVoice("分类\\子分类\\深层.wav", voices),
        )
    }

    @Test
    fun returnsNullForMissingVoice() {
        assertNull(resolveTtsVoice("不存在的音色.wav", voices))
        assertNull(resolveTtsVoice("", voices))
        assertNull(resolveTtsVoice("   ", voices))
    }

    @Test
    fun returnsNullWhenBareNameIsAmbiguous() {
        val ambiguous = listOf("a/同名.wav", "b/同名.wav")
        assertNull(resolveTtsVoice("同名.wav", ambiguous))
        // 带目录前缀时仍可唯一定位
        assertEquals("b/同名.wav", resolveTtsVoice("b/同名.wav", ambiguous))
    }

    @Test
    fun hierarchicalLabelUsesSlashSeparatedLevels() {
        assertEquals("软糯萝莉", ttsVoiceLabel("软糯萝莉.wav"))
        assertEquals(
            "01_冷冽低起伏 / 01冷冽低起伏_申鹤_极清冷平直少情绪起伏",
            ttsVoiceLabel("01_冷冽低起伏/01冷冽低起伏_申鹤_极清冷平直少情绪起伏.wav"),
        )
        assertEquals("分类 / 子分类 / 深层", ttsVoiceLabel("分类/子分类/深层.wav"))
        assertEquals("分类 / 子分类 / 深层", ttsVoiceLabel("分类\\子分类\\深层.WAV"))
    }
}
