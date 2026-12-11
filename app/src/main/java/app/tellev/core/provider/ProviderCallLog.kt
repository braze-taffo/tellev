package app.tellev.core.provider

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 统一的 provider HTTP 调用日志。
 *
 * 背景：provider 请求失败时，界面只显示服务器响应体（例如中转站返回的
 * HTML "Page not found"），既没有 HTTP 状态码也没有请求路径，用户无从排查。
 * 本模块在 OkHttpClient 上挂一个拦截器，把每次调用记录为
 * 一条日志（时间 / 方法 / URL / 状态码 / 耗时 / 失败时的响应体样本），并
 * 输出到三个地方：
 *   1. logcat（tag `tellev-provider`，可用 `adb logcat -s tellev-provider` 查看）
 *   2. 文件（`filesDir/logs/provider-log.txt`，超过 512KB 自动截断保留后半段，
 *      可通过设置 → 关于 → 运行日志复制或 adb pull）
 *   3. 内存环形缓冲（最近 [MAX_ENTRIES] 条，供应用内日志查看页展示）
 *
 * 接线范围（TellevGraph）：只有对话/文本模型适配器（OpenAI 兼容、Anthropic、
 * Gemini、Ollama、Kobold、NAI 文本等）的 client 挂了本拦截器；图片/视频/语音/
 * 翻译等媒体请求（ComfyUI、SD、NAI 图、OpenAI 图/语音、谷歌翻译）走不带拦截器
 * 的同配置 client——运行日志只保留模型 API 的请求与响应，其他请求不出现。
 *   1. logcat（tag `tellev-provider`，可用 `adb logcat -s tellev-provider` 查看）
 *   2. 文件（`filesDir/logs/provider-log.txt`，超过 512KB 自动截断保留后半段，
 *      可通过设置 → 关于 → 运行日志复制或 adb pull）
 *   3. 内存环形缓冲（最近 [MAX_ENTRIES] 条，供应用内日志查看页展示）
 *
 * 隐私约定：默认只记录 URL（query 中疑似密钥的参数会被脱敏）、状态码与响应体
 * 样本；不记录请求头与请求体。用户在查看页打开 [detailEnabled] 后，额外在
 * **内存**中保留最近 [MAX_DETAIL_ENTRIES] 次调用的请求体与完整响应体
 * （各截断到 [DETAIL_LIMIT] 字符），供展开查看和复制；这部分不写文件、
 * 不进 logcat，重启即清空。请求头（含密钥）任何情况下都不记录。
 *
 * JVM 单测环境没有 android.util.Log 与应用文件系统：Log 调用用 runCatching
 * 兜底，未调用 [install] 时不写文件。
 */
object ProviderCallLog {

    /** 内存环形缓冲容量：足够覆盖一次完整排障会话的调用次数。 */
    const val MAX_ENTRIES = 300

    /** 保留完整请求/回复文本的调用条数；超出部分的正文被丢弃，只留一行记录。 */
    const val MAX_DETAIL_ENTRIES = 30

    /** 单条响应体样本的最大长度，防止大 HTML / 错误页撑爆缓冲。 */
    private const val BODY_SAMPLE_LIMIT = 800

    /** 请求体 / 响应体全文各自的最大字符数。 */
    private const val DETAIL_LIMIT = 500_000

    /** 日志文件上限，超过后保留后半段。 */
    private const val FILE_MAX_BYTES = 512L * 1024

    private const val LOG_TAG = "tellev-provider"
    private const val PREFS_DETAIL = "detail_enabled"

    /**
     * 一次调用的完整请求 / 响应文本。仅在 [detailEnabled] 打开时创建；
     * 响应体边流边抄，读完才落到 [response]，所以中途取消或失败的调用也保留
     * 已到达的部分。
     */
    class Detail {
        @Volatile var request: String? = null
        @Volatile var response: String? = null
        /** 响应体读完、失败或取消后置 true；UI 据此判断是否还在接收。 */
        @Volatile var complete: Boolean = false

        /** 从 [response] 提取的可读回复文本（SSE 增量拼接、JSON 内容字段展开）。 */
        val responseText: String get() = response?.let(::extractText).orEmpty()
    }

    /** 一条 provider HTTP 调用记录。[code] 为 null 表示请求本身抛了异常。 */
    data class Entry(
        val timeMs: Long,
        val method: String,
        val url: String,
        val code: Int?,
        val durationMs: Long,
        val bodySample: String,
        val seq: Long = 0,
        /** 仅详细记录开启时非空；被淘汰出 [MAX_DETAIL_ENTRIES] 窗口后会置回 null。 */
        var detail: Detail? = null,
    )

    private val buffer = ArrayDeque<Entry>()
    private val sequence = AtomicLong(0)

    /** 缓冲或某条记录的正文发生变化时递增，查看页据此刷新。 */
    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes.asStateFlow()

    @Volatile
    private var logFile: File? = null

    private var prefs: SharedPreferences? = null

    /** 是否保留请求 / 响应全文。由查看页开关控制，经 [install] 注入的偏好持久化。 */
    @Volatile
    var detailEnabled: Boolean = false
        private set

    /**
     * 在应用启动时注入日志文件路径与偏好存储（TellevGraph 调用）。传 null 表示禁用
     * 文件落盘 / 不持久化开关（JVM 单测）。
     */
    fun install(file: File?, prefs: SharedPreferences? = null) {
        logFile = file
        this.prefs = prefs
        detailEnabled = runCatching { prefs?.getBoolean(PREFS_DETAIL, false) }.getOrNull() ?: false
    }

    fun setDetailEnabled(enabled: Boolean) {
        detailEnabled = enabled
        runCatching { prefs?.edit()?.putBoolean(PREFS_DETAIL, enabled)?.apply() }
    }

    /** 共享拦截器：挂在 providerClient 与创作 agent 的独立 client 上。 */
    val interceptor: Interceptor = Interceptor { chain ->
        val request = chain.request()
        val detail = if (detailEnabled) Detail().also { it.request = requestBodyText(request) } else null
        val startAt = System.currentTimeMillis()
        try {
            val response = chain.proceed(request)
            val duration = System.currentTimeMillis() - startAt
            // 失败时读取响应体样本；peekBody 不消费流，适配器自己的错误分支仍能读到完整 body。
            val sample = if (response.isSuccessful) "" else peekBodySample(response)
            record(
                Entry(
                    timeMs = System.currentTimeMillis(),
                    method = request.method,
                    url = sanitizeUrl(request.url.toString()),
                    code = response.code,
                    durationMs = duration,
                    bodySample = sample,
                    seq = sequence.incrementAndGet(),
                    detail = detail,
                ),
            )
            if (detail == null) response else teeResponse(response, detail)
        } catch (failure: Exception) {
            // 取消不算故障：停止生成会触发 IOException，属于正常流程。
            val cancelled = failure is java.io.InterruptedIOException || failure is kotlinx.coroutines.CancellationException
            val duration = System.currentTimeMillis() - startAt
            detail?.complete = true
            record(
                Entry(
                    timeMs = System.currentTimeMillis(),
                    method = request.method,
                    url = sanitizeUrl(request.url.toString()),
                    code = null,
                    durationMs = duration,
                    bodySample = if (cancelled) "" else "${failure::class.simpleName}: ${failure.message.orEmpty()}".take(BODY_SAMPLE_LIMIT),
                    seq = sequence.incrementAndGet(),
                    detail = detail,
                ),
                isCancelled = cancelled,
            )
            throw failure
        }
    }

    private fun peekBodySample(response: Response): String {
        val raw = runCatching { response.peekBody(BODY_SAMPLE_LIMIT.toLong()).string() }.getOrNull().orEmpty()
        return readableBody(raw, BODY_SAMPLE_LIMIT)
    }

    /**
     * 把响应体包成边读边抄的源：适配器读到多少就抄多少，读完或关闭时把全文
     * 落到 [detail.response]。流式 SSE 在拦截器返回时还没传完，只能这样拿。
     */
    private fun teeResponse(response: Response, detail: Detail): Response {
        val body = response.body ?: return response.also { detail.complete = true }
        val upstream = body.source()
        val captured = Buffer()
        val scratch = Buffer()
        val finished = AtomicBoolean(false)
        fun finish() {
            if (finished.compareAndSet(false, true)) {
                detail.response = truncate(captured.readUtf8())
                detail.complete = true
                _changes.value = _changes.value + 1
            }
        }
        val tee = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val read = upstream.read(scratch, byteCount)
                if (read > 0) {
                    if (captured.size < DETAIL_LIMIT) scratch.copyTo(captured, 0, minOf(read, DETAIL_LIMIT - captured.size))
                    sink.write(scratch, read)
                } else if (read < 0) {
                    finish()
                }
                return read
            }

            override fun timeout(): Timeout = upstream.timeout()

            override fun close() {
                runCatching { upstream.close() }
                finish()
            }
        }
        val teed: BufferedSource = tee.buffer()
        val teedBody = object : ResponseBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun source(): BufferedSource = teed
        }
        return response.newBuilder().body(teedBody).build()
    }

    /**
     * 请求体全文（JSON 美化输出）。一次性请求体（multipart 上传流）不能重复
     * 写出，否则会破坏上传，直接跳过；二进制类型同样不抄。
     */
    private fun requestBodyText(request: Request): String? {
        val body = request.body ?: return null
        val type = body.contentType()
        val textual = type == null || type.type == "text" || type.subtype.endsWith("json")
        if (!textual || body.isOneShot()) return null
        return runCatching {
            val buffer = Buffer()
            body.writeTo(buffer)
            truncate(prettyJson(buffer.readUtf8()))
        }.getOrNull()
    }

    private val lenientJson = Json { isLenient = true; ignoreUnknownKeys = true }
    private val prettyPrinter = Json { isLenient = true; prettyPrint = true }

    private fun prettyJson(text: String): String = runCatching {
        prettyPrinter.encodeToString(JsonElement.serializer(), lenientJson.parseToJsonElement(text))
    }.getOrDefault(text)

    private fun truncate(text: String): String =
        if (text.length <= DETAIL_LIMIT) text else text.take(DETAIL_LIMIT) + "\n...[truncated, ${text.length} chars total]"

    /**
     * 承载回复正文的字段名；覆盖 OpenAI / Anthropic / Gemini / TextGen / Ollama
     * 的流式与非流式形态。白名单之外的字段（含 `reasoning_content` / `thinking`
     * 等思维链）一律跳过，合并输出只保留回复正文；要看推理过程请展开响应原文。
     */
    private val textKeys = setOf("content", "text", "response")

    /**
     * 从响应体里尽力提取可读回复：SSE 的每个 `data:` 事件按 JSON 解析，非流式
     * 整体按 JSON 解析，递归收集 [textKeys] 下的字符串按出现顺序拼接；既不是
     * SSE 也不是 JSON 时（纯文本补全）原样返回。只是显示辅助，原文另有保留。
     */
    fun extractText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val out = StringBuilder()
        if (trimmed.startsWith("data:") || trimmed.contains("\ndata:")) {
            for (line in raw.lineSequence()) {
                val payload = line.trim().removePrefix("data:").trim()
                if (payload.isEmpty() || payload == "[DONE]") continue
                val element = runCatching { lenientJson.parseToJsonElement(payload) }.getOrNull() ?: continue
                collectText(element, out)
            }
        } else {
            val element = runCatching { lenientJson.parseToJsonElement(trimmed) }.getOrNull() ?: return raw
            collectText(element, out)
        }
        return out.toString()
    }

    private fun collectText(element: JsonElement, out: StringBuilder) {
        when (element) {
            is JsonObject -> for ((key, value) in element) {
                val primitive = value as? JsonPrimitive
                if (key in textKeys && primitive?.isString == true) {
                    val text = primitive.content
                    if (text.isNotEmpty()) out.append(text)
                } else {
                    collectText(value, out)
                }
            }
            is JsonArray -> element.forEach { collectText(it, out) }
            else -> Unit
        }
    }

    /** 记录一条日志并推送到 logcat 与文件。 */
    @Synchronized
    private fun record(entry: Entry, isCancelled: Boolean = false) {
        while (buffer.size >= MAX_ENTRIES) buffer.removeFirst()
        buffer.addLast(entry)
        // 正文远大于一行记录：只给最新的几条保留，其余丢正文留记录，缓冲才有界。
        val withDetail = buffer.filter { it.detail != null }
        if (withDetail.size > MAX_DETAIL_ENTRIES) {
            withDetail.take(withDetail.size - MAX_DETAIL_ENTRIES).forEach { it.detail = null }
        }
        val line = formatLine(entry)
        if (!isCancelled) { // 取消请求不写 logcat / 文件，只留内存轨迹
            runCatching { android.util.Log.println(android.util.Log.WARN, LOG_TAG, line) }
            appendToFile(line)
        }
        _changes.value = _changes.value + 1
    }

    /** 单条记录的一行文本表示（查看页与文件共用此格式）。 */
    fun formatLine(entry: Entry): String {
        val status = if (entry.code != null) "HTTP ${entry.code}" else "ERR"
        val head = "$status ${entry.method} ${entry.url} (${entry.durationMs}ms)"
        return if (entry.bodySample.isBlank()) head else "$head body: ${entry.bodySample}"
    }

    /** 最近一条失败记录（含 HTTP 4xx/5xx 与网络异常），无失败时返回 null。 */
    @Synchronized
    fun lastFailure(): Entry? = buffer.lastOrNull { it.code == null || it.code >= 400 }

    /** 最近日志快照（旧→新），供应用内查看页展示。 */
    @Synchronized
    fun recent(): List<Entry> = buffer.toList()

    /** 导出为可复制/落盘的多行文本（旧→新）。只含一行一条的概要，不含请求/回复全文。 */
    fun exportText(): String {
        val time = java.time.Instant.now().toString()
        val header = "tellev provider log @ $time\n"
        return header + recent().joinToString("\n") { formatLine(it) }
    }

    @Synchronized
    fun clear() {
        buffer.clear()
        runCatching { logFile?.delete() }
        _changes.value = _changes.value + 1
    }

    private fun appendToFile(line: String) {
        val file = logFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            if (file.exists() && file.length() > FILE_MAX_BYTES) {
                // 简单轮转：保留后半段，避免长期使用后无限膨胀。
                val bytes = file.readBytes()
                file.writeBytes(bytes.copyOfRange(bytes.size / 2, bytes.size))
            }
            file.appendText(line + "\n", Charsets.UTF_8)
        }
    }

    /**
     * 把失败响应体整理成人类可读的错误片段：HTML 标签剥掉（中转站 404 页面
     * 常见 `<html>...Page not found...</html>`，不剥的话界面满屏标签）、
     * JSON 保持原样截断、压缩空白。
     */
    fun readableBody(raw: String, limit: Int = BODY_SAMPLE_LIMIT): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""
        val looksLikeHtml = text.startsWith("<") || text.contains("<html", ignoreCase = true) ||
            text.contains("<!DOCTYPE", ignoreCase = true)
        if (looksLikeHtml) {
            text = text
                .replace(Regex("<(script|style)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE), " ")
                // <head> 里是 title/meta 等元信息（如 <title>404 Not Found</title>），
                // 整块剥掉，只留正文文本。
                .replace(Regex("<head[^>]*>[\\s\\S]*?</head>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<[^>]+>"), " ")
                .replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
        return text.take(limit)
    }

    /**
     * 拼装面向用户的失败消息：状态码 + 方法 + 路径 + 可读响应体。
     * 让"Page not found"这类裸响应体带上 HTTP 404 与请求路径，一眼定位是 URL 配错。
     */
    fun formatFailure(code: Int, method: String, url: String, body: String, fallback: String): String {
        val readable = readableBody(body).ifBlank { fallback }
        val path = url.toHttpUrlOrNull()?.encodedPath
            ?: url.substringAfter('/', missingDelimiterValue = url)
        return if (readable.isBlank()) "HTTP $code ($method $path)" else "HTTP $code ($method $path): $readable"
    }

    /** URL 脱敏：query 里疑似密钥的参数值替换为 ***。 */
    private fun sanitizeUrl(url: String): String {
        val sensitive = setOf("key", "api_key", "apikey", "api-key", "token", "access_token", "auth", "signature", "sig")
        return runCatching {
            val parsed = url.toHttpUrlOrNull() ?: return url
            val builder = parsed.newBuilder()
            for (name in parsed.queryParameterNames) {
                if (name != null && name.lowercase() in sensitive) {
                    builder.setQueryParameter(name, "***")
                }
            }
            builder.build().toString()
        }.getOrDefault(url)
    }
}
