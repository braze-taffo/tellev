package app.tellev.core.provider

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 统一的运行日志：记录模型 API、ComfyUI 与 TTS 的 HTTP 调用。
 *
 * 背景：provider 请求失败时，界面只显示服务器响应体（例如中转站返回的
 * HTML "Page not found"），既没有 HTTP 状态码也没有请求路径，用户无从排查。
 * 本模块在 OkHttpClient 上挂按类型区分的拦截器，把每次调用记录为
 * 一条日志（类型 / 时间 / 方法 / URL / 状态码 / 耗时 / 失败时的响应体样本），并
 * 输出到四个地方：
 *   1. logcat（tag `tellev-provider`，可用 `adb logcat -s tellev-provider` 查看）
 *   2. 文件（`filesDir/logs/provider-log.txt`，超过 512KB 自动截断保留后半段，
 *      可通过设置 → 关于 → 运行日志复制或 adb pull）
 *   3. 内存环形缓冲（最近 [MAX_ENTRIES] 条，供应用内日志查看页展示）
 *   4. 本地持久化文件（`filesDir/logs/run-log.json`，最近 [PERSIST_ENTRIES] 条，
 *      重启后仍可在运行日志页查看）
 *
 * 拦截器范围（TellevGraph）：对话/文本模型适配器（OpenAI 兼容、Anthropic、
 * Gemini、Ollama、Kobold、NAI 文本等）记 [Kind.API]；ComfyUI 适配器记
 * [Kind.COMFYUI]（/history 尚未完成的空轮询不逐条记录，避免刷屏）；本地 TTS
 * 客户端（IndexTTS）记 [Kind.TTS]。其他媒体请求（SD、NAI 图、OpenAI 图/语音、
 * 谷歌翻译）不记录。图片/音频等二进制响应只记录类型与字节数，不抄正文。
 *
 * 隐私约定：默认只记录 URL（query 中疑似密钥的参数会被脱敏）、状态码与响应体
 * 样本；不记录请求头与请求体。用户在查看页打开 [detailEnabled] 后，额外保留
 * 最近 [MAX_DETAIL_ENTRIES] 次调用的请求体与完整响应体
 * （各截断到 [DETAIL_LIMIT] 字符），供展开查看和复制；这部分随运行日志一并写入
 * 本地持久化文件（最近 [PERSIST_ENTRIES] 条），开关打开时才采集。请求头（含密钥）
 * 任何情况下都不记录。
 *
 * JVM 单测环境没有 android.util.Log 与应用文件系统：Log 调用用 runCatching
 * 兜底，未调用 [install] 时不写文件。
 */
object ProviderCallLog {

    /** 日志类型：查看页与导出的每条记录都带此标记。 */
    enum class Kind(val label: String) {
        API("API"),
        COMFYUI("ComfyUI"),
        TTS("TTS"),
    }

    /** 内存环形缓冲容量：保留最近 50 条完整调用记录。 */
    const val MAX_ENTRIES = 50

    /** 保留完整请求/回复文本的调用条数；超出部分的正文被丢弃，只留一行记录。 */
    const val MAX_DETAIL_ENTRIES = 50

    /** 本地持久化的条数：重启后还保留最近 50 条。 */
    const val PERSIST_ENTRIES = 50

    /** 单条响应体样本的最大长度，防止大 HTML / 错误页撑爆缓冲。 */
    private const val BODY_SAMPLE_LIMIT = 800

    /** 请求体 / 响应体全文各自的最大字符数。 */
    private const val DETAIL_LIMIT = 500_000

    /** 日志文件上限，超过后保留后半段。 */
    private const val FILE_MAX_BYTES = 512L * 1024

    /** ComfyUI 轮询判定时最多窥探的响应体字节数。 */
    private const val COMFY_PEEK_LIMIT = 1024L * 1024

    private const val LOG_TAG = "tellev-provider"
    private const val PREFS_DETAIL = "detail_enabled"

    /**
     * 一次调用的完整请求 / 响应文本。仅在 [detailEnabled] 打开时创建；
     * 响应体边流边抄，读完才落到 [response]，所以中途取消或失败的调用也保留
     * 已到达的部分。二进制响应（图片/音频）不抄正文，只记类型与字节数。
     */
    class Detail {
        @Volatile var request: String? = null
        @Volatile var response: String? = null
        /** 响应体读完、失败或取消后置 true；UI 据此判断是否还在接收。 */
        @Volatile var complete: Boolean = false
        /** 响应体是二进制（图片/音频等），[response] 只是大小摘要。 */
        @Volatile var binary: Boolean = false

        /** 从 [response] 提取的可读回复文本（SSE 增量拼接、JSON 内容字段展开）。 */
        val responseText: String get() = if (binary) "" else response?.let(::extractText).orEmpty()
    }

    /**
     * 从模型 API 响应 usage 中提取的 token 统计（仅 [Kind.API] 记录）。
     * [inputTokens] 为归一化后的总输入 token（Anthropic 含缓存读取/创建部分），
     * [cachedTokens] 为命中缓存的 token，[hitRatePercent] = cached / input。
     */
    data class TokenUsage(
        val inputTokens: Long?,
        val outputTokens: Long?,
        val cachedTokens: Long?,
    ) {
        val hitRatePercent: Double?
            get() {
                val cached = cachedTokens ?: return null
                val input = inputTokens ?: return null
                if (input <= 0L) return null
                return cached.toDouble() / input.toDouble() * 100.0
            }

        fun merge(other: TokenUsage): TokenUsage = TokenUsage(
            inputTokens = other.inputTokens ?: inputTokens,
            outputTokens = other.outputTokens ?: outputTokens,
            cachedTokens = other.cachedTokens ?: cachedTokens,
        )
    }

    /**
     * 一条 HTTP 调用记录。发起请求时就创建并标记 [pending]，收到响应头或失败后
     * 回填 [code] / [durationMs] / [bodySample]；[code] 为 null 且非 pending 表示请求本身抛了异常。
     */
    data class Entry(
        val timeMs: Long,
        val method: String,
        val url: String,
        @Volatile var code: Int?,
        @Volatile var durationMs: Long,
        @Volatile var bodySample: String,
        val seq: Long = 0,
        /** 仅详细记录开启时非空；被淘汰出 [MAX_DETAIL_ENTRIES] 窗口后会置回 null。 */
        var detail: Detail? = null,
        val kind: Kind = Kind.API,
        /** 用户取消产生的记录：只留内存轨迹，不写 logcat / 文件 / 本地持久化。 */
        @Volatile var cancelled: Boolean = false,
        /** 请求已发出、还未收到响应头/错误；此状态立刻进内存缓冲便于查看入参。 */
        @Volatile var pending: Boolean = false,
    ) {
        /** API 响应的 token 用量；流式响应在 body 读完时回填。 */
        @Volatile var usage: TokenUsage? = null
    }

    @Serializable
    private data class StoredEntry(
        val timeMs: Long,
        val method: String,
        val url: String,
        val code: Int? = null,
        val durationMs: Long,
        val bodySample: String = "",
        val kind: String = "API",
        val request: String? = null,
        val response: String? = null,
        val binary: Boolean = false,
        val inputTokens: Long? = null,
        val outputTokens: Long? = null,
        val cachedTokens: Long? = null,
    )

    @Serializable
    private data class StoredLog(
        val version: Int = 1,
        val entries: List<StoredEntry> = emptyList(),
    )

    private val buffer = ArrayDeque<Entry>()
    private val sequence = AtomicLong(0)

    /** 缓冲或某条记录的正文发生变化时递增，查看页据此刷新。 */
    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes.asStateFlow()

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var storeFile: File? = null

    private var prefs: SharedPreferences? = null

    /** 是否保留请求 / 响应全文。由查看页开关控制，经 [install] 注入的偏好持久化。 */
    @Volatile
    var detailEnabled: Boolean = false
        private set

    private val storeJson = Json { ignoreUnknownKeys = true }

    private val persistExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "provider-log-persist").apply { isDaemon = true }
    }
    private val persistDirty = AtomicBoolean(false)
    private val persistRunning = AtomicBoolean(false)
    private val persistFileLock = Any()

    /**
     * 在应用启动时注入日志文件路径、偏好存储与持久化文件（TellevGraph 调用）。
     * 传 null 表示禁用对应落盘 / 不持久化开关（JVM 单测）。
     */
    fun install(file: File?, prefs: SharedPreferences? = null, storeFile: File? = null) {
        logFile = file
        this.prefs = prefs
        detailEnabled = runCatching { prefs?.getBoolean(PREFS_DETAIL, false) }.getOrNull() ?: false
        this.storeFile = storeFile
        loadPersisted(storeFile)
    }

    fun setDetailEnabled(enabled: Boolean) {
        detailEnabled = enabled
        runCatching { prefs?.edit()?.putBoolean(PREFS_DETAIL, enabled)?.apply() }
    }

    /** 共享拦截器（模型 API）：挂在 providerClient 与创作 agent 的独立 client 上。 */
    val interceptor: Interceptor = interceptorFor(Kind.API)

    /** 按日志类型创建拦截器。 */
    fun interceptorFor(kind: Kind): Interceptor = Interceptor { chain ->
        val request = chain.request()
        val detail = if (detailEnabled) Detail().also { it.request = requestBodyText(request) } else null
        val startAt = System.currentTimeMillis()
        val url = sanitizeUrl(request.url.toString())
        // ComfyUI 的 /history 轮询在响应为空时整条丢弃，不先建占位条目；
        // 其余请求在发出瞬间就先进缓冲，入参立即可见，响应到达后再回填状态与耗时。
        val comfyPoll = kind == Kind.COMFYUI && request.method == "GET" &&
            request.url.encodedPath.contains("/history/")
        val entry = if (comfyPoll) {
            null
        } else {
            Entry(
                timeMs = startAt,
                method = request.method,
                url = url,
                code = null,
                durationMs = 0L,
                bodySample = "",
                seq = sequence.incrementAndGet(),
                detail = detail,
                kind = kind,
                pending = true,
            ).also { record(it) }
        }
        try {
            val response = chain.proceed(request)
            // ComfyUI 每 500ms 轮询一次 /history，尚未完成的空响应不记录，避免刷满日志。
            if (kind == Kind.COMFYUI && isComfyPendingPoll(request, response)) {
                detail?.complete = true
                return@Interceptor response
            }
            val duration = System.currentTimeMillis() - startAt
            val textual = isTextualResponse(response)
            // 失败时读取响应体样本；peekBody 不消费流，适配器自己的错误分支仍能读到完整 body。
            val sample = if (response.isSuccessful) "" else peekBodySample(response, textual)
            val target = if (entry != null) {
                synchronized(this) {
                    entry.code = response.code
                    entry.durationMs = duration
                    entry.bodySample = sample
                    entry.pending = false
                }
                finishEntry(entry, cancelled = false)
                entry
            } else {
                // 仅 ComfyUI /history 完成或报错的那一次：此时才落一条记录。
                Entry(
                    timeMs = startAt,
                    method = request.method,
                    url = url,
                    code = response.code,
                    durationMs = duration,
                    bodySample = sample,
                    seq = sequence.incrementAndGet(),
                    detail = detail,
                    kind = kind,
                ).also { record(it) }
            }
            // 模型 API 成功响应始终旁路解析 usage（输入/输出/缓存 token），与详细记录开关无关。
            val captureUsage = kind == Kind.API && response.isSuccessful && textual
            if (detail == null && !captureUsage) response else teeResponse(response, target, detail, textual, captureUsage)
        } catch (failure: Exception) {
            // 取消不算故障：停止生成会触发 IOException，属于正常流程。
            val cancelled = failure is java.io.InterruptedIOException || failure is kotlinx.coroutines.CancellationException
            val duration = System.currentTimeMillis() - startAt
            detail?.complete = true
            val sample = if (cancelled) "" else "${failure::class.simpleName}: ${failure.message.orEmpty()}".take(BODY_SAMPLE_LIMIT)
            if (entry != null) {
                synchronized(this) {
                    entry.code = null
                    entry.durationMs = duration
                    entry.bodySample = sample
                    entry.cancelled = cancelled
                    entry.pending = false
                }
                finishEntry(entry, cancelled)
            } else {
                record(
                    Entry(
                        timeMs = startAt,
                        method = request.method,
                        url = url,
                        code = null,
                        durationMs = duration,
                        bodySample = sample,
                        seq = sequence.incrementAndGet(),
                        detail = detail,
                        kind = kind,
                        cancelled = cancelled,
                    ),
                    isCancelled = cancelled,
                )
            }
            throw failure
        }
    }

    /**
     * ComfyUI GET /history/{prompt_id} 在任务未完成时返回空对象或缺少完成状态；
     * 这类轮询响应不逐条记日志，只在完成、报错或 HTTP 失败时留一条。
     */
    private fun isComfyPendingPoll(request: Request, response: Response): Boolean {
        if (request.method != "GET" || !response.isSuccessful) return false
        val path = request.url.encodedPath
        if (!path.contains("/history/")) return false
        val promptId = path.substringAfterLast('/')
        if (promptId.isBlank()) return false
        val raw = runCatching { response.peekBody(COMFY_PEEK_LIMIT).string() }.getOrNull() ?: return false
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "{}") return true
        val root = runCatching { lenientJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return false
        val entry = root[promptId] as? JsonObject ?: return true
        val status = entry["status"] as? JsonObject
        val statusStr = (status?.get("status_str") as? JsonPrimitive)?.contentOrNull
        if (statusStr == "error") return false
        val outputs = entry["outputs"] as? JsonObject
        if (!outputs.isNullOrEmpty()) return false
        return (status?.get("completed") as? JsonPrimitive)?.contentOrNull != "true"
    }

    private fun isTextualResponse(response: Response): Boolean =
        isTextualContentType(response.body?.contentType())

    private fun isTextualContentType(type: MediaType?): Boolean {
        if (type == null) return true
        if (type.type.equals("text", ignoreCase = true)) return true
        val subtype = type.subtype.lowercase()
        return subtype == "json" || subtype.endsWith("+json") ||
            subtype == "xml" || subtype.endsWith("+xml") ||
            subtype == "javascript" || subtype == "x-www-form-urlencoded" ||
            subtype == "event-stream" || subtype == "graphql"
    }

    private fun peekBodySample(response: Response, textual: Boolean): String {
        if (!textual) {
            val type = response.body?.contentType()?.toString() ?: "binary"
            val length = response.body?.contentLength() ?: -1L
            return if (length >= 0) "[binary $type, $length bytes]" else "[binary $type]"
        }
        val raw = runCatching { response.peekBody(BODY_SAMPLE_LIMIT.toLong()).string() }.getOrNull().orEmpty()
        return readableBody(raw, BODY_SAMPLE_LIMIT)
    }

    /**
     * 把响应体包成边读边抄的源：适配器读到多少就抄多少，读完或关闭时把全文
     * 落到 [detail.response]，并在 [captureUsage] 时解析 API usage。流式 SSE
     * 在拦截器返回时还没传完，只能这样拿。二进制响应只统计字节数。
     */
    private fun teeResponse(
        response: Response,
        entry: Entry,
        detail: Detail?,
        textual: Boolean,
        captureUsage: Boolean,
    ): Response {
        val body = response.body ?: run {
            detail?.complete = true
            return response
        }
        val upstream = body.source()
        val finished = AtomicBoolean(false)
        if (!textual) {
            val type = body.contentType()?.toString() ?: "binary"
            var counted = 0L
            fun finish() {
                if (finished.compareAndSet(false, true) && detail != null) {
                    detail.binary = true
                    detail.response = "[binary $type, $counted bytes]"
                    detail.complete = true
                    _changes.value = _changes.value + 1
                    schedulePersist()
                }
            }
            val tee = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val read = upstream.read(sink, byteCount)
                    if (read > 0) counted += read else if (read < 0) finish()
                    return read
                }

                override fun timeout(): Timeout = upstream.timeout()

                override fun close() {
                    runCatching { upstream.close() }
                    finish()
                }
            }
            return response.newBuilder().body(teedBody(body, tee.buffer())).build()
        }
        val captured = Buffer()
        val scratch = Buffer()
        fun finish() {
            if (!finished.compareAndSet(false, true)) return
            val raw = truncate(captured.readUtf8())
            var changed = false
            if (detail != null) {
                detail.response = raw
                detail.complete = true
                changed = true
            }
            if (captureUsage) {
                extractUsage(raw)?.let { usage ->
                    entry.usage = usage
                    changed = true
                }
            }
            if (changed) {
                _changes.value = _changes.value + 1
                schedulePersist()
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
        return response.newBuilder().body(teedBody(body, tee.buffer())).build()
    }

    private fun teedBody(original: ResponseBody, source: BufferedSource): ResponseBody =
        object : ResponseBody() {
            override fun contentType() = original.contentType()
            override fun contentLength() = original.contentLength()
            override fun source(): BufferedSource = source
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

    /**
     * 从模型 API 响应文本（SSE 或非流式 JSON）中提取 token 用量：
     * 兼容 OpenAI/DeepSeek 的 `usage.prompt_tokens_details.cached_tokens` /
     * `prompt_cache_hit_tokens`、Anthropic 的 `cache_read_input_tokens`、
     * Gemini 的 `usageMetadata.cachedContentTokenCount` 等字段，多个事件合并取最新值。
     */
    fun extractUsage(raw: String): TokenUsage? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        var acc: TokenUsage? = null
        if (trimmed.startsWith("data:") || trimmed.contains("\ndata:")) {
            for (line in raw.lineSequence()) {
                val text = line.trim()
                if (!text.startsWith("data:")) continue
                val payload = text.removePrefix("data:").trim()
                if (payload.isEmpty() || payload == "[DONE]") continue
                val element = runCatching { lenientJson.parseToJsonElement(payload) }.getOrNull() ?: continue
                acc = foldUsage(element, acc)
            }
        } else {
            val element = runCatching { lenientJson.parseToJsonElement(trimmed) }.getOrNull() ?: return null
            acc = foldUsage(element, acc)
        }
        return acc
    }

    private fun foldUsage(element: JsonElement, acc: TokenUsage?): TokenUsage? {
        var current = acc
        when (element) {
            is JsonObject -> {
                parseUsageObject(element)?.let { parsed ->
                    current = current?.merge(parsed) ?: parsed
                }
                for (value in element.values) current = foldUsage(value, current)
            }
            is JsonArray -> element.forEach { current = foldUsage(it, current) }
            else -> Unit
        }
        return current
    }

    private fun JsonObject.longField(key: String): Long? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

    private fun parseUsageObject(obj: JsonObject): TokenUsage? {
        val promptTokens = obj.longField("prompt_tokens") ?: obj.longField("promptTokenCount")
        val inputRaw = obj.longField("input_tokens")
        val cacheRead = obj.longField("cache_read_input_tokens")
        val cacheCreate = obj.longField("cache_creation_input_tokens")
        val output = obj.longField("completion_tokens")
            ?: obj.longField("candidatesTokenCount")
            ?: obj.longField("output_tokens")
        val cachedDetails = (obj["prompt_tokens_details"] as? JsonObject)?.longField("cached_tokens")
            ?: (obj["input_tokens_details"] as? JsonObject)?.longField("cached_tokens")
        val hit = obj.longField("prompt_cache_hit_tokens")
        val miss = obj.longField("prompt_cache_miss_tokens")
        val cached = cachedDetails
            ?: obj.longField("cached_tokens")
            ?: hit
            ?: cacheRead
            ?: obj.longField("cachedContentTokenCount")
        if (promptTokens == null && inputRaw == null && cacheRead == null && cacheCreate == null &&
            output == null && cached == null && hit == null && miss == null
        ) {
            return null
        }
        // Anthropic 的 input_tokens 不含缓存读取/创建部分，归一到总输入。
        val anthropicStyle = cacheRead != null || cacheCreate != null
        val input = when {
            anthropicStyle -> (inputRaw ?: 0L) + (cacheRead ?: 0L) + (cacheCreate ?: 0L)
            promptTokens != null -> promptTokens
            hit != null || miss != null -> (hit ?: 0L) + (miss ?: 0L)
            inputRaw != null -> inputRaw
            else -> null
        }
        return TokenUsage(
            inputTokens = input,
            outputTokens = output,
            cachedTokens = cached,
        )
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
        if (!isCancelled && !entry.pending) {
            // 取消请求只留内存轨迹；进行中的占位条目等响应到达后再写文件/logcat。
            runCatching { android.util.Log.println(android.util.Log.WARN, LOG_TAG, line) }
            appendToFile(line)
            schedulePersist()
        }
        _changes.value = _changes.value + 1
    }

    /** 占位条目收到响应头或失败后的收尾：写 logcat / 文件、落盘并刷新查看页。 */
    @Synchronized
    private fun finishEntry(entry: Entry, cancelled: Boolean) {
        if (!cancelled) {
            val line = formatLine(entry)
            runCatching { android.util.Log.println(android.util.Log.WARN, LOG_TAG, line) }
            appendToFile(line)
            schedulePersist()
        }
        _changes.value = _changes.value + 1
    }

    /** 单条记录的一行文本表示（查看页与文件共用此格式）。时长以秒显示（请求发出到收到响应头）。 */
    fun formatLine(entry: Entry, includeKind: Boolean = true): String {
        val status = when {
            entry.pending -> "请求中…"
            entry.cancelled -> "已取消"
            else -> entry.code?.let { "HTTP $it" } ?: "ERR"
        }
        val seconds = String.format(java.util.Locale.US, "%.1f", entry.durationMs / 1000.0)
        val prefix = if (includeKind) "[${entry.kind.label}] " else ""
        val head = if (entry.pending) {
            "$prefix$status ${entry.method} ${entry.url}"
        } else {
            "$prefix$status ${entry.method} ${entry.url} (${seconds}s)"
        }
        return if (entry.bodySample.isBlank()) head else "$head body: ${entry.bodySample}"
    }

    /** 最近一条失败记录（含 HTTP 4xx/5xx 与网络异常），无失败时返回 null。 */
    @Synchronized
    fun lastFailure(): Entry? = buffer.lastOrNull { entry ->
        if (entry.pending) return@lastOrNull false
        val code = entry.code
        code == null || code >= 400
    }

    /** 最近日志快照（旧→新），供应用内查看页展示。 */
    @Synchronized
    fun recent(): List<Entry> = buffer.toList()

    /** 导出为可复制/落盘的多行文本（旧→新）。只含一行一条的概要，不含请求/回复全文。 */
    fun exportText(): String {
        val time = java.time.Instant.now().toString()
        val header = "tellev provider log @ $time\n"
        return header + recent().joinToString("\n") { formatLine(it) }
    }

    fun clear() {
        synchronized(this) { buffer.clear() }
        runCatching { logFile?.delete() }
        synchronized(persistFileLock) {
            runCatching { storeFile?.delete() }
        }
        schedulePersist()
        _changes.value = _changes.value + 1
    }

    // ---------- 本地持久化：最近 PERSIST_ENTRIES 条（含请求/响应全文） ----------

    private fun schedulePersist() {
        if (storeFile == null) return
        persistDirty.set(true)
        if (persistRunning.compareAndSet(false, true)) {
            persistExecutor.execute { drainPersist() }
        }
    }

    private fun drainPersist() {
        try {
            while (true) {
                persistDirty.set(false)
                val file = storeFile
                if (file != null) {
                    synchronized(persistFileLock) {
                        val snapshot = synchronized(this) {
                            buffer.filter { !it.cancelled && !it.pending }
                                .takeLast(PERSIST_ENTRIES)
                                .map(::toStoredEntry)
                        }
                        if (snapshot.isEmpty()) {
                            runCatching { file.delete() }
                        } else {
                            writeStored(file, snapshot)
                        }
                    }
                }
                if (!persistDirty.get()) break
                // 短时间去抖：流式/连续请求的多次变更合并成一次写盘。
                runCatching { Thread.sleep(300) }
            }
        } finally {
            persistRunning.set(false)
            if (persistDirty.get() && storeFile != null) schedulePersist()
        }
    }

    private fun toStoredEntry(entry: Entry): StoredEntry = StoredEntry(
        timeMs = entry.timeMs,
        method = entry.method,
        url = entry.url,
        code = entry.code,
        durationMs = entry.durationMs,
        bodySample = entry.bodySample,
        kind = entry.kind.name,
        request = entry.detail?.request,
        response = entry.detail?.response,
        binary = entry.detail?.binary ?: false,
        inputTokens = entry.usage?.inputTokens,
        outputTokens = entry.usage?.outputTokens,
        cachedTokens = entry.usage?.cachedTokens,
    )

    private fun writeStored(file: File, entries: List<StoredEntry>) {
        runCatching {
            file.parentFile?.mkdirs()
            val text = storeJson.encodeToString(StoredLog.serializer(), StoredLog(entries = entries))
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            try {
                Files.move(
                    tmp.toPath(), file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    private fun loadPersisted(file: File?) {
        if (file == null || !file.exists()) return
        val stored = runCatching {
            storeJson.decodeFromString(StoredLog.serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return
        synchronized(this) {
            buffer.clear()
            stored.entries.takeLast(MAX_ENTRIES).forEach { saved ->
                val detail = if (saved.request != null || saved.response != null) {
                    Detail().also {
                        it.request = saved.request
                        it.response = saved.response
                        it.binary = saved.binary
                        it.complete = true
                    }
                } else {
                    null
                }
                val kind = runCatching { Kind.valueOf(saved.kind) }.getOrDefault(Kind.API)
                val entry = Entry(
                    timeMs = saved.timeMs,
                    method = saved.method,
                    url = saved.url,
                    code = saved.code,
                    durationMs = saved.durationMs,
                    bodySample = saved.bodySample,
                    seq = sequence.incrementAndGet(),
                    detail = detail,
                    kind = kind,
                )
                if (saved.inputTokens != null || saved.outputTokens != null || saved.cachedTokens != null) {
                    entry.usage = TokenUsage(
                        inputTokens = saved.inputTokens,
                        outputTokens = saved.outputTokens,
                        cachedTokens = saved.cachedTokens,
                    )
                }
                buffer.addLast(entry)
            }
        }
        _changes.value = _changes.value + 1
    }

    /** 单测用：等待排队的持久化写入完成。 */
    internal fun flushPersistForTest() {
        val latch = CountDownLatch(1)
        persistExecutor.execute { latch.countDown() }
        latch.await(5, TimeUnit.SECONDS)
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
