package app.tellev.feature.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class RenderPacketTest {
    @Test fun `render transport preserves split surrogate chunks controls and large Unicode values exactly`() {
        val file = Files.createTempFile("render-packet", ".bin").toFile()
        try {
            for (value in listOf("", "a\uD800b\uDC00c", "\uD83D\uDE00", "\u0000\u2028\u2029", "汉字".repeat(20_000))) {
                val encoded = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(value))
                RenderPacket.write(file, encoded)
                val decoded = Json.decodeFromString(JsonPrimitive.serializer(), RenderPacket.read(file)).content
                assertEquals(value, decoded)
            }
            file.writeBytes(byteArrayOf(1))
            assertThrows(IllegalArgumentException::class.java) { RenderPacket.read(file) }
        } finally { file.delete() }
    }
}
