package app.tellev.core.storage.repository

import app.tellev.core.storage.codec.ChatJsonlCodec
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.io.InputStream
import java.time.ZonedDateTime
import java.util.regex.Pattern

/**
 * 会话摘要的纯函数解析件：消息行数计数与创建时间提取。
 * 全部无状态，便于 JVM 单测。
 */
internal object SessionSummaryParts {
    // ST 1.x 把创建时间写进文件名/首行，格式如 `2026-12-6@16h 30m 30s 500ms`
    // （旧版首行带空格 `2024-1-15 @10h 30m 30s 500ms`，两种写法都要过）。
    private val ST_DATE = Pattern.compile(
        "(\\d{4})-(\\d{1,2})-(\\d{1,2})\\s*@\\s*(\\d{1,2})h\\s*(\\d{1,2})m\\s*(\\d{1,2})s\\s*(\\d{1,3})ms",
    )

    /** 数出非空行数；每条消息是压成一行的 JSON，原始 0x0A 字节只会是行分隔符。 */
    fun countMessageLines(input: InputStream): Int {
        input.use { stream ->
            val block = ByteArray(64 * 1024)
            var count = 0
            var lineHasContent = false
            var trailingPartial = false
            while (true) {
                val read = stream.read(block)
                if (read <= 0) break
                for (index in 0 until read) {
                    val byte = block[index]
                    if (byte == '\n'.code.toByte() || byte == '\r'.code.toByte()) {
                        if (lineHasContent) count++
                        lineHasContent = false
                        trailingPartial = false
                    } else {
                        // 0x0A 不可能出现在 UTF-8 多字节序列中间，逐字节判断即安全
                        if (byte != ' '.code.toByte()) lineHasContent = true
                        trailingPartial = true
                    }
                }
            }
            // 文件非空且最后一个字节不是换行：最后一段也是一行
            if (trailingPartial && lineHasContent) count++
            return count
        }
    }

    /** ISO / 纯数字毫秒走 [app.tellev.core.storage.codec.ChatJsonlCodec.parseDateStringToMillis]；否则按 ST 的 humanized 格式解析。 */
    fun parseStDate(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        ChatJsonlCodec.parseDateStringToMillis(text).takeIf { it > 0L }?.let { return it }
        val matcher = ST_DATE.matcher(text)
        if (!matcher.find()) return 0L
        return runCatching {
            ZonedDateTime.of(
                matcher.group(1).toInt(),
                matcher.group(2).toInt(),
                matcher.group(3).toInt(),
                matcher.group(4).toInt(),
                matcher.group(5).toInt(),
                matcher.group(6).toInt(),
                matcher.group(7).toInt() * 1_000_000,
                java.time.ZoneId.systemDefault(),
            ).toInstant().toEpochMilli()
        }.getOrDefault(0L)
    }

    /**
     * 创建时间按优先级取第一个大于 0 的来源：
     * 首行顶层 create_date → chat_metadata.create_date → 文件名里的 ST 时间戳
     * → 第一条消息的 send_date；都没有返回 0（界面不显示「创建于」）。
     * 不取文件系统的创建时间：备份恢复、ST 导入会让它变成误导性的日期。
     */
    fun createdAtMillis(
        headerDate: String?,
        metadataDate: JsonElement?,
        fileName: String,
        firstMessageMillis: Long,
    ): Long {
        parseStDate(headerDate).takeIf { it > 0L }?.let { return it }
        val metadataText = (metadataDate as? JsonPrimitive)?.content
        if (metadataText != null) {
            parseStDate(metadataText).takeIf { it > 0L }?.let { return it }
        }
        val matcher = ST_DATE.matcher(fileName)
        if (matcher.find()) {
            parseStDate(matcher.group()).takeIf { it > 0L }?.let { return it }
        }
        return firstMessageMillis.takeIf { it > 0L } ?: 0L
    }
}
