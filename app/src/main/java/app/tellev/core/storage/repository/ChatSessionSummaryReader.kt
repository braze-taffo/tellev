package app.tellev.core.storage.repository

import app.tellev.core.model.ChatSessionSummary
import app.tellev.core.storage.codec.ChatJsonlCodec
import app.tellev.core.storage.isGeneratedImage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.nameWithoutExtension

/** Reads the header and tail, without decoding or migrating inactive histories. */
internal class ChatSessionSummaryReader(
    private val json: Json,
    private val stats: SessionStatsCache? = null,
) {
    fun read(path: Path): ChatSessionSummary {
        val id = path.nameWithoutExtension
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java)
        val size = attrs.size()
        val mtime = attrs.lastModifiedTime().toMillis()
        val firstLines = path.toFile().bufferedReader(Charsets.UTF_8).use { reader ->
            generateSequence { reader.readLine() }.filter { it.isNotBlank() }.take(2).toList()
        }
        val header = firstLines.firstOrNull()?.let {
            runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull()
        }
        val hasHeader = header?.containsKey("user_name") == true
        val chatMetadata = header?.get("chat_metadata") as? JsonObject
        val title = if (hasHeader) {
            (chatMetadata?.get("title") as? JsonPrimitive)?.content ?: id
        } else id
        val tellevOrigin = (chatMetadata?.get(app.tellev.core.model.TELLEV_ORIGIN_KEY) as? JsonPrimitive)?.content.orEmpty()
        val characterName = (header?.get("character_name") as? JsonPrimitive)?.content.orEmpty()
        val lastTime = RandomAccessFile(path.toFile(), "r").use { file ->
            reverseLines(file).firstNotNullOfOrNull { line ->
                if (line.isBlank()) return@firstNotNullOfOrNull null
                val raw = runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull()
                if (raw?.containsKey("user_name") == true) return@firstNotNullOfOrNull null
                val message = ChatJsonlCodec.parseStChatMessage(line, id, 0, json)
                if (message.isGeneratedImage()) null else message.createdAtMillis
            } ?: 0L
        }
        // 消息数：先查缓存；没统计过的会话扫一次文件并记下来
        var messageCount = stats?.count(id, size, mtime) ?: -1
        if (messageCount < 0) {
            messageCount = runCatching {
                SessionSummaryParts.countMessageLines(Files.newInputStream(path)) - if (hasHeader) 1 else 0
            }.getOrDefault(-1)
            if (messageCount >= 0) stats?.record(id, size, mtime, messageCount)
        }
        val headerDate = (header?.get("create_date") as? JsonPrimitive)?.content
        val metadataDate = (header?.get("chat_metadata") as? JsonObject)?.get("create_date")
        val firstMessageLine = if (hasHeader) firstLines.getOrNull(1) else firstLines.firstOrNull()
        val firstMessageMillis = firstMessageLine?.let { line ->
            (runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull()?.get("send_date"))
                ?.let { sendDate -> (sendDate as? JsonPrimitive)?.content }
                ?.let { SessionSummaryParts.parseStDate(it) }
        } ?: 0L
        val createdAt = SessionSummaryParts.createdAtMillis(
            headerDate = headerDate,
            metadataDate = metadataDate,
            fileName = id,
            firstMessageMillis = firstMessageMillis,
        )
        return ChatSessionSummary(
            id = id,
            title = title,
            lastMessageAtMillis = lastTime,
            createdAtMillis = createdAt,
            messageCount = messageCount,
            fileSizeBytes = size,
            characterName = characterName,
            modifiedAtMillis = mtime,
            tellevOrigin = tellevOrigin,
        )
    }

    // Reverse bytes only to find LF boundaries; decode UTF-8 after restoring order.
    // Block reads avoid a syscall for every byte and stop at the last real message.
    private fun reverseLines(file: RandomAccessFile): Sequence<String> = sequence {
        var position = file.length()
        val block = ByteArray(8192)
        val line = ByteArrayOutputStream()
        while (position > 0) {
            val count = minOf(position, block.size.toLong()).toInt()
            position -= count
            file.seek(position)
            file.readFully(block, 0, count)
            for (index in count - 1 downTo 0) {
                if (block[index] == 10.toByte()) {
                    yield(line.toByteArray().reversedArray().toString(Charsets.UTF_8))
                    line.reset()
                } else line.write(block[index].toInt())
            }
        }
        if (line.size() > 0) yield(line.toByteArray().reversedArray().toString(Charsets.UTF_8))
    }
}
