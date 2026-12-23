package app.tellev.feature.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class RenderPacketTest {
    @Test fun `standalone HTML travels verbatim and mixed segments retain their types and order`() {
        val file = Files.createTempFile("render-result", ".out").toFile()
        try {
            val html = TavernRenderSegment.Frontend("<body>\uD800\n\"中\" &amp; \\</body>".repeat(20_000))
            val direct = RenderPacket.writeResult(file, listOf(html))
            assertEquals(html.html, RenderPacket.read(file))
            assertEquals(listOf(html), RenderPacket.readResult(file, direct))
            val mixed = listOf(TavernRenderSegment.Reasoning("plan"), html, TavernRenderSegment.Text("end"))
            for (segments in listOf(mixed, listOf(TavernRenderSegment.Text("[]")), emptyList())) {
                val format = RenderPacket.writeResult(file, segments)
                assertEquals(segments, RenderPacket.readResult(file, format))
            }
            assertThrows(IllegalStateException::class.java) { RenderPacket.readResult(file, -1) }
        } finally { file.delete() }
    }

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
