package app.tellev.core.tts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** 文本清洗 / 括号动作剔除 / 2000 字切分 / WAV 拼接 / 地址归一化。 */
class TtsTextCleanerTest {

    @Test
    fun speechTextDropsFullAndHalfWidthParentheses() {
        assertEquals("喂？看得到我吗", TtsTextCleaner.speechText("（把手机举高了些）喂？看得到我吗"))
        assertEquals("Hello", TtsTextCleaner.speechText("(smiles) Hello"))
        assertEquals(
            "这边信号好像不太稳，你别挂啊",
            TtsTextCleaner.speechText("这边信号好像不太稳，你别挂啊(小声)"),
        )
    }

    @Test
    fun speechTextHandlesNestedParentheses() {
        assertEquals("你好", TtsTextCleaner.speechText("（外层（内层）外层）你好"))
    }

    @Test
    fun cleanStripsMarkdownHtmlEmojiAndCollapsesWhitespace() {
        val cleaned = TtsTextCleaner.clean("  **你好**\n# <b>世界</b> 😀❤️ [链接]  ")
        assertEquals("你好 世界", cleaned)
    }

    @Test
    fun cleanDropsSquareBracketActionSegmentsForEveryProvider() {
        // VoxCPM2 路径（stripParentheses = false）：半角语气指令保留，中括号动作整段删掉。
        assertEquals(
            "(羞窘，语速急促，微颤)你……你还好意思提儿子这两个字！",
            TtsTextCleaner.clean("[屏幕被大红唇印盖住，手忙脚乱地抬手抹了下屏幕](羞窘，语速急促，微颤)你……你还好意思提儿子这两个字！"),
        )
        // IndexTTS 路径（stripParentheses = true）：动作与语气括号都删，只剩台词。
        assertEquals(
            "你……你还好意思提儿子这两个字！",
            TtsTextCleaner.clean(
                "[屏幕被大红唇印盖住，手忙脚乱地抬手抹了下屏幕](羞窘，语速急促，微颤)你……你还好意思提儿子这两个字！",
                stripParentheses = true,
            ),
        )
        // 兜底：嵌套方括号循环剥净；语音消息里误出现的 [] 也不朗读。
        assertEquals("喂 好", TtsTextCleaner.clean("[外层[内层]外层] 喂 好"))
        assertEquals("你好", TtsTextCleaner.speechText("[眨了眨眼](轻快)你好"))
    }

    @Test
    fun cleanDropsMultipleSquareBracketActionsInOneLine() {
        // 一行多段 `[动作](语气)台词[动作](语气)台词`：所有 [ ] 都剥，语气括号按 provider 语义保留/剥除。
        val line = "[往后一缩](惊魂未定，语速快)你干嘛突然砸屏幕！[凑近镜头皱着眉](又气又好笑，压低声)吓死我了……"
        assertEquals(
            "(惊魂未定，语速快)你干嘛突然砸屏幕！ (又气又好笑，压低声)吓死我了……",
            TtsTextCleaner.clean(line),
        )
        assertEquals(
            "你干嘛突然砸屏幕！ 吓死我了……",
            TtsTextCleaner.clean(line, stripParentheses = true),
        )
    }

    @Test
    fun cleanKeepsParenthesesContentUnlessRequested() {
        assertEquals("（笑）哈哈 好", TtsTextCleaner.clean("（笑）哈哈\n好"))
        assertEquals("哈哈 好", TtsTextCleaner.clean("（笑）哈哈\n好", stripParentheses = true))
    }

    @Test
    fun cleanReturnsBlankForDecorationsOnly() {
        assertEquals("", TtsTextCleaner.clean("*** 😀 ~~~"))
    }

    @Test
    fun splitForTtsPacksSentencesUpToLimit() {
        val sentence = "一".repeat(800) + "。"
        val text = sentence.repeat(3) // 2403 chars, 3 sentences
        val chunks = TtsTextCleaner.splitForTts(text, maxChars = 2000)
        assertEquals(2, chunks.size)
        assertTrue(chunks.all { it.length <= 2000 })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun splitForTtsHardSplitsRunOnSentence() {
        val text = "字".repeat(4500)
        val chunks = TtsTextCleaner.splitForTts(text, maxChars = 2000)
        assertEquals(listOf(2000, 2000, 500), chunks.map { it.length })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun splitForTtsKeepsShortTextSingleChunk() {
        assertEquals(listOf("短句。"), TtsTextCleaner.splitForTts("短句。"))
    }

    @Test
    fun wavConcatJoinsDataChunksIntoSingleWav() {
        val first = wav(byteArrayOf(1, 2, 3))
        val second = wav(byteArrayOf(4, 5))
        val joined = WavConcat.concat(listOf(first, second))
        assertEquals(44 + 5 + 1, joined.size) // data + odd-length pad byte
        assertEquals("RIFF", String(joined, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(joined, 8, 4, Charsets.US_ASCII))
        val dataOffset = 12 + 8 + 16 + 8
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 0), joined.copyOfRange(dataOffset, joined.size))
    }

    @Test
    fun wavConcatReturnsSingleChunkUnchanged() {
        val only = wav(byteArrayOf(9, 8))
        assertArrayEquals(only, WavConcat.concat(listOf(only)))
    }

    @Test
    fun normalizesBaseUrlAndStripsDuplicateV1() {
        assertEquals("http://127.0.0.1:8092", normalizeTtsBaseUrl(" http://127.0.0.1:8092/ "))
        assertEquals("http://127.0.0.1:8092", normalizeTtsBaseUrl("http://127.0.0.1:8092/v1/"))
        assertEquals("https://tts.example.com", normalizeTtsBaseUrl("https://tts.example.com/v1"))
    }

    @Test
    fun emotionLevelIndexMapsToNearestStop() {
        assertEquals(0, emotionLevelIndex(0.0))
        assertEquals(1, emotionLevelIndex(0.3))
        assertEquals(2, emotionLevelIndex(0.6))
        assertEquals(3, emotionLevelIndex(0.8))
        assertEquals(4, emotionLevelIndex(1.0))
        assertEquals(2, emotionLevelIndex(0.55))
    }

    @Test
    fun voiceLabelDropsWavSuffix() {
        assertEquals("软糯萝莉", ttsVoiceLabel("软糯萝莉.wav"))
        assertEquals("Demo", ttsVoiceLabel("Demo.WAV"))
        assertEquals("noext", ttsVoiceLabel("noext"))
    }

    private fun wav(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeIntLe(out, 36 + data.size)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeIntLe(out, 16)
        out.write(byteArrayOf(1, 0)) // PCM
        out.write(byteArrayOf(1, 0)) // mono
        writeIntLe(out, 22050)
        writeIntLe(out, 22050 * 2)
        out.write(byteArrayOf(2, 0))
        out.write(byteArrayOf(16, 0))
        out.write("data".toByteArray(Charsets.US_ASCII))
        writeIntLe(out, data.size)
        out.write(data)
        return out.toByteArray()
    }

    private fun writeIntLe(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 24) and 0xFF)
    }
}