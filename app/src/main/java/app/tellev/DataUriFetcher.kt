package app.tellev

import android.content.Context
import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import okio.Buffer
import java.util.Base64

/**
 * Coil 2.x 不内置 data URI（`data:[<mediatype>][;base64],<payload>`）支持，注册进全局
 * ImageLoader 后所有 `AsyncImage(model = "data:…")` 才能加载：风格缩略图/预览/放大、
 * 扩展设置里的图片 data URL 都走这里。
 * 注意必须注册成 `Fetcher.Factory<Uri>`：EngineInterceptor 先把原始数据经 Mapper
 * （String → Uri）映射再选 fetcher，按 String 注册的 factory 永远不会被命中。
 * 只接受 base64 载荷（App 内产生的 data URL 全是这个格式，未做 url-encoded 分支）。
 */
class DataUriFetcher private constructor(
    private val mimeType: String?,
    private val bytes: ByteArray,
    private val context: Context,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        // ImageSource(BufferedSource, Context)：与 coil.decode.ImageSource 类同名的工厂函数
        val source = ImageSource(Buffer().write(bytes), context)
        return SourceResult(source, mimeType, DataSource.MEMORY)
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (!data.scheme.equals("data", ignoreCase = true)) return null
            val parsed = parseDataUri(data.toString()) ?: return null
            return DataUriFetcher(parsed.mimeType, parsed.bytes, options.context)
        }
    }
}

/** 解析结果：mime 可为空（RFC 允许缺省，Coil 再按内容嗅探）。 */
internal data class ParsedDataUri(val mimeType: String?, val bytes: ByteArray)

/**
 * 解析 `data:[<mediatype>][;base64],<payload>`；无逗号、非 base64 载荷或 base64
 * 非法时返回 null（交回 Coil 走默认失败路径）。
 */
internal fun parseDataUri(uri: String): ParsedDataUri? {
    // Factory 已确认 "data:" 前缀（大小写不限），这里按定长取头
    val header = uri.substring("data:".length)
    val comma = header.indexOf(',')
    if (comma < 0) return null
    val meta = header.substring(0, comma)
    if (!meta.endsWith(";base64", ignoreCase = true)) return null
    val mimeType = meta.removeSuffix(";base64").ifBlank { null }
    // Mime decoder 容忍换行与标准/URL 字母表，行为覆盖 android Base64.DEFAULT；
    // 非法字符会被静默跳过，所以解码出空数组也按失败处理
    val bytes = runCatching { Base64.getMimeDecoder().decode(header.substring(comma + 1)) }.getOrNull()
        ?.takeIf { it.isNotEmpty() }
        ?: return null
    return ParsedDataUri(mimeType, bytes)
}
