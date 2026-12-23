package app.tellev.core.tts

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/**
 * Voice-list parser for the local IndexTTS service. Strictly follows the contract:
 *
 * 1. standard JSON first: top-level `voices` array or `data[].voices`; string values are kept
 *    verbatim — since the multi-level voices format they are relative POSIX paths under
 *    `voices/` (e.g. `软糯萝莉.wav` or `01_冷冽低起伏/01冷冽低起伏_申鹤_….wav`), which
 *    POST /v1/audio/speech echoes back, so no basename extraction happens here;
 * 2. if that yields nothing, fall back to a lenient regex scan of the raw response text for
 *    `xxx.wav` tokens (Chinese, spaces, letters, digits, `_`, `-`, parentheses, dots and the
 *    `/` subdirectory separator);
 * 3. normalize backslashes to `/`, de-duplicate case-insensitively on the full path while
 *    preserving the first spelling and the original order.
 */
object TtsVoiceParser {
    private val json = Json { ignoreUnknownKeys = true }

    /** Matches a wav token (path segments included) without swallowing JSON punctuation/quotes. */
    private val rawWav = Regex("""[\w一-鿿 ./\-()（）]+\.wav""", RegexOption.IGNORE_CASE)

    fun parse(raw: String): List<String> {
        val structured = mutableListOf<String>()
        val element = runCatching { json.parseToJsonElement(raw) }.getOrNull()
        if (element != null) collectStructured(element, structured)

        var names = structured
            .map { it.trim().replace('\\', '/') }
            .filter { it.isNotEmpty() && it.endsWith(".wav", ignoreCase = true) }

        if (names.isEmpty()) {
            names = rawWav.findAll(raw).map { it.value.trim().replace('\\', '/') }.toList()
        }

        val seen = mutableSetOf<String>()
        return names.mapNotNull { name ->
            if (name.isEmpty() || !name.endsWith(".wav", ignoreCase = true)) return@mapNotNull null
            if (seen.add(name.lowercase(Locale.ROOT))) name else null
        }
    }

    private fun collectStructured(element: JsonElement, out: MutableList<String>) {
        val obj = element as? JsonObject ?: return
        obj["voices"]?.let { collectStrings(it, out) }
        (obj["data"] as? JsonArray)?.forEach { item ->
            val dataObj = item as? JsonObject ?: return@forEach
            dataObj["voices"]?.let { collectStrings(it, out) }
        }
    }

    private fun collectStrings(element: JsonElement, out: MutableList<String>) {
        val array = element as? JsonArray ?: return
        array.forEach { item ->
            val primitive = item as? JsonPrimitive ?: return@forEach
            if (primitive.isString) out.add(primitive.content)
        }
    }
}