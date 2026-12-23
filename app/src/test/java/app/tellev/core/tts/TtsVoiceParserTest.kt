package app.tellev.core.tts

import org.junit.Assert.assertEquals
import org.junit.Test

/** 音色列表解析：标准 JSON（顶层 voices / data[].voices）优先，正则兜底；保留相对路径、去重。 */
class TtsVoiceParserTest {

    @Test
    fun parsesTopLevelVoicesArray() {
        val raw = """{"voices": ["软糯萝莉.wav", "甜美萌妹.wav"]}"""
        assertEquals(listOf("软糯萝莉.wav", "甜美萌妹.wav"), TtsVoiceParser.parse(raw))
    }

    @Test
    fun parsesOpenAiModelsShapeAndDedupesCaseInsensitively() {
        val raw = """
            {
              "object": "list",
              "data": [
                {"id": "index-tts-2.5", "object": "model", "voices": ["甜美萌妹.wav", "软糯萝莉.wav"]}
              ],
              "voices": ["Demo.WAV", "软糯萝莉.wav", "demo.wav"]
            }
        """.trimIndent()
        assertEquals(
            listOf("Demo.WAV", "软糯萝莉.wav", "甜美萌妹.wav"),
            TtsVoiceParser.parse(raw),
        )
    }

    @Test
    fun keepsRelativePathsAcrossDirectoryLevels() {
        val raw = """
            {"voices": [
              "软糯萝莉.wav",
              "01_冷冽低起伏/01冷冽低起伏_申鹤_极清冷平直少情绪起伏.wav",
              "分类/子分类/深层.wav"
            ]}
        """.trimIndent()
        assertEquals(
            listOf(
                "软糯萝莉.wav",
                "01_冷冽低起伏/01冷冽低起伏_申鹤_极清冷平直少情绪起伏.wav",
                "分类/子分类/深层.wav",
            ),
            TtsVoiceParser.parse(raw),
        )
    }

    @Test
    fun normalizesBackslashesToPosixSeparators() {
        val raw = """{"voices": ["01_冷冽低起伏\\申鹤.wav"]}"""
        assertEquals(listOf("01_冷冽低起伏/申鹤.wav"), TtsVoiceParser.parse(raw))
    }

    @Test
    fun dedupesOnFullPathButKeepsSameBasenameInDifferentDirs() {
        val raw = """{"voices": ["a/同名.wav", "b/同名.wav", "a/同名.WAV"]}"""
        assertEquals(listOf("a/同名.wav", "b/同名.wav"), TtsVoiceParser.parse(raw))
    }

    @Test
    fun regexFallbackKeepsSubdirectoryPrefix() {
        val raw = """{"audio": {"names": ["values/软糯萝莉.wav", "甜美 萌妹(1).WAV"]}, "note": "not a voice.mp3"}"""
        assertEquals(
            listOf("values/软糯萝莉.wav", "甜美 萌妹(1).WAV"),
            TtsVoiceParser.parse(raw),
        )
    }

    @Test
    fun ignoresStructuredNonWavEntriesAndFindsWavInRawText() {
        val raw = """{"voices": ["foo.mp3", "bar.txt"], "extra": "dir/声音.wav"}"""
        assertEquals(listOf("dir/声音.wav"), TtsVoiceParser.parse(raw))
    }

    @Test
    fun returnsEmptyWhenNoWavFileExists() {
        assertEquals(emptyList<String>(), TtsVoiceParser.parse("""{"voices": ["foo.mp3"]}"""))
        assertEquals(emptyList<String>(), TtsVoiceParser.parse("plain text without voices"))
        assertEquals(emptyList<String>(), TtsVoiceParser.parse(""))
    }

    @Test
    fun regexDoesNotSwallowJsonQuotesOrPunctuation() {
        val raw = """{"x": "a.wav", "y": "b.wav"}"""
        assertEquals(listOf("a.wav", "b.wav"), TtsVoiceParser.parse(raw))
    }
}
