package app.tellev

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

/**
 * data URI 解析（[parseDataUri]）纯函数测试：Coil data URI fetcher 的入口过滤与
 * 载荷解码都在这里，mime 缺省/大小写/非法载荷等分支逐个覆盖。
 */
class DataUriFetcherTest {

    private fun b64(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray())

    @Test
    fun `标准 jpeg data url 解析出 mime 与字节`() {
        val payload = b64("hello")
        val parsed = parseDataUri("data:image/jpeg;base64,$payload")
        assertEquals("image/jpeg", parsed?.mimeType)
        assertEquals("hello", parsed?.bytes?.decodeToString())
    }

    @Test
    fun `mime 缺省时为 null`() {
        val parsed = parseDataUri("data:;base64,${b64("x")}")
        assertNull(parsed?.mimeType)
        assertEquals("x", parsed?.bytes?.decodeToString())
    }

    @Test
    fun `非 base64 载荷返回 null`() {
        assertNull(parseDataUri("data:image/svg+xml,%3Csvg/%3E"))
    }

    @Test
    fun `无逗号返回 null`() {
        assertNull(parseDataUri("data:image/png;base64"))
    }

    @Test
    fun `非 data 前缀交给调用方过滤`() {
        // parseDataUri 只负责解析，前缀过滤在 Factory；这里保证纯文本不会被误吞
        assertNull(parseDataUri("data:hello world"))
    }

    @Test
    fun `base64 载荷非法时返回 null`() {
        assertNull(parseDataUri("data:image/jpeg;base64,!!!!"))
    }

    @Test
    fun `base64 载荷含换行仍可解码`() {
        val wrapped = b64("hello world").chunked(8).joinToString("\n")
        val parsed = parseDataUri("data:image/jpeg;base64,$wrapped")
        assertEquals("hello world", parsed?.bytes?.decodeToString())
    }
}
