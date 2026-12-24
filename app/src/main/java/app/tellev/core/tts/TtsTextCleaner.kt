package app.tellev.core.tts

import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Text preparation for POST /v1/audio/speech:
 *  - the server cleans newlines/emoji/markdown decoration itself, but the client mirrors the
 *    same cleaning so cache keys and the 2000-char split line up with what the server sees;
 *  - video-call lines (and chat voice transcripts that carry stage directions) drop content in
 *    full- and half-width parentheses, and square-bracket action segments `[动作]` (the
 *    video-call line format), before speaking.
 */
object TtsTextCleaner {
    private val htmlTag = Regex("<[^>]*>")
    private val parenFull = Regex("（[^（）]*）")
    private val parenHalf = Regex("\\([^()]*\\)")
    /** 通话台词动作中括号段 `[动作/神态]`——显示用，不进 TTS（所有 provider 都剥）。 */
    private val squareAction = Regex("\\[[^\\[\\]]*]")
    private val markdownDecor = Regex("[*#~<>\\[\\]{}|_`]")
    private val whitespace = Regex("\\s+")

    /** Clean [raw] for synthesis. [stripParentheses] removes `（…）` / `(…)` action text. */
    fun clean(raw: String, stripParentheses: Boolean = false): String {
        var text = raw
        // 动作中括号段无条件整段删掉（VoxCPM2 路径保留半角 `(指令)`，但中括号动作不朗读）；
        // 必须先于 markdownDecor——后者只删方括号字符、会把内容剩下来。循环兜底嵌套方括号。
        while (true) {
            val next = squareAction.replace(text, " ")
            if (next == text) break
            text = next
        }
        if (stripParentheses) {
            // Iterate so nested parentheses disappear from the inside out.
            while (true) {
                val next = parenHalf.replace(parenFull.replace(text, " "), " ")
                if (next == text) break
                text = next
            }
        }
        text = htmlTag.replace(text, " ")
        text = markdownDecor.replace(text, " ")
        text = removeEmoji(text)
        text = text.replace('\n', ' ').replace('\r', ' ')
        return whitespace.replace(text, " ").trim()
    }

    /** Speech-only text of a chat voice message / video call line: drop bracketed stage actions. */
    fun speechText(raw: String): String = clean(raw, stripParentheses = true)

    /**
     * Split cleaned text into chunks of at most [maxChars] at sentence boundaries. A single
     * run-on sentence longer than [maxChars] is hard-split. Caller cleans first (or uses [clean]).
     */
    fun splitForTts(text: String, maxChars: Int = TTS_MAX_INPUT_CHARS): List<String> {
        val cleaned = text.trim()
        if (cleaned.length <= maxChars) return listOf(cleaned)

        val sentences = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in cleaned) {
            current.append(ch)
            if (ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '.' ||
                ch == ';' || ch == '；' || ch == '\n'
            ) {
                val piece = current.toString().trim()
                if (piece.isNotEmpty()) sentences.add(piece)
                current.clear()
            }
        }
        if (current.isNotEmpty()) {
            val piece = current.toString().trim()
            if (piece.isNotEmpty()) sentences.add(piece)
        }

        val chunks = mutableListOf<String>()
        val packed = StringBuilder()
        for (sentence in sentences) {
            if (sentence.length > maxChars) {
                if (packed.isNotEmpty()) {
                    chunks.add(packed.toString())
                    packed.clear()
                }
                var start = 0
                while (start < sentence.length) {
                    val end = minOf(start + maxChars, sentence.length)
                    chunks.add(sentence.substring(start, end))
                    start = end
                }
            } else if (packed.length + sentence.length > maxChars) {
                chunks.add(packed.toString())
                packed.clear()
                packed.append(sentence)
            } else {
                packed.append(sentence)
            }
        }
        if (packed.isNotEmpty()) chunks.add(packed.toString())
        return chunks.ifEmpty { listOf(cleaned) }
    }

    private fun removeEmoji(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            if (!isEmojiCodePoint(codePoint)) out.appendCodePoint(codePoint)
            i += charCount
        }
        return out.toString()
    }

    private fun isEmojiCodePoint(codePoint: Int): Boolean =
        codePoint == 0xFE0F || codePoint == 0xFE0E || codePoint == 0x200D || codePoint == 0x20E3 ||
            codePoint in 0x1F000..0x1FAFF ||
            codePoint in 0x1F1E6..0x1F1FF ||
            codePoint in 0x2600..0x27BF ||
            codePoint in 0xE0020..0xE007F
}

/**
 * Concatenate WAV files returned for consecutive text chunks (22050 Hz mono 16-bit PCM per the
 * server contract): keeps the first file's `fmt ` chunk and joins the raw `data` payloads so the
 * playback is one seamless clip.
 */
object WavConcat {
    internal fun checkChunk(bytes: ByteArray) {
        val parsed = parseWav(bytes)
        require(parsed.fmt.size >= 16 && parsed.data.isNotEmpty()) { "Invalid WAV chunk" }
    }

    fun concat(chunks: List<ByteArray>): ByteArray {
        if (chunks.isEmpty()) return ByteArray(0)
        if (chunks.size == 1) return chunks[0]
        val parsed = chunks.map(::parseWav)
        val fmt = parsed.first().fmt
        val totalData = parsed.sumOf { it.data.size }
        val out = ByteArrayOutputStream(44 + fmt.size + totalData + 1)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeIntLe(out, 4 + 8 + fmt.size + 8 + totalData + (totalData and 1))
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeIntLe(out, fmt.size)
        out.write(fmt)
        out.write("data".toByteArray(Charsets.US_ASCII))
        writeIntLe(out, totalData)
        parsed.forEach { out.write(it.data) }
        if ((totalData and 1) == 1) out.write(0)
        return out.toByteArray()
    }

    private class WavParts(val fmt: ByteArray, val data: ByteArray)

    private fun parseWav(bytes: ByteArray): WavParts {
        require(bytes.size >= 12 &&
            String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE") { "不是有效的 WAV 数据" }
        var fmt: ByteArray? = null
        var data: ByteArray? = null
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = readIntLe(bytes, offset + 4)
            val bodyStart = offset + 8
            val bodyEnd = (bodyStart + size).coerceAtMost(bytes.size)
            if (bodyEnd < bodyStart) break
            when (id) {
                "fmt " -> fmt = bytes.copyOfRange(bodyStart, bodyEnd)
                "data" -> data = bytes.copyOfRange(bodyStart, bodyEnd)
            }
            offset = bodyStart + size + (size and 1)
            if (fmt != null && data != null) break
        }
        requireNotNull(fmt) { "WAV 缺少 fmt 块" }
        requireNotNull(data) { "WAV 缺少 data 块" }
        return WavParts(fmt, data)
    }

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun writeIntLe(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 24) and 0xFF)
    }
}

/**
 * Display label for a voice entry, showing the directory hierarchy (`软糯萝莉.wav` → `软糯萝莉`;
 * `01_冷冽低起伏/01冷冽低起伏_申鹤.wav` → `01_冷冽低起伏 / 01冷冽低起伏_申鹤`). Only used for
 * display — the stored/sent value stays the full server-returned relative path.
 */
fun ttsVoiceLabel(voice: String): String {
    val path = voice.trim().replace('\\', '/')
    val stem = if (path.endsWith(".wav", ignoreCase = true)) path.dropLast(4) else path
    return stem.split('/').filter { it.isNotBlank() }.joinToString(" / ")
}

/** Deterministic emotion text for cache keys (avoids locale-dependent formatting). */
internal fun emotionKey(emotion: Double): String = String.format(Locale.US, "%.2f", emotion)