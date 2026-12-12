package app.tellev.core.media

/**
 * Prompt assembly pipeline, ported from the media-auto-generation SillyTavern extension
 * (index.js; function names mirror the JS originals).
 *
 * Order is fixed and matters (plugin `generateViaComfyInner`):
 * 1. [injectCharacterTags] (done by the scanner, hash input)
 * 2. [applyStylePrefix] — `[%style%]` in-place / `[Shot 1]` aware / prepend fallback
 * 3. [applyStyleSuffix]
 * 4. [applyBeautyPack] — expands tokens in prompt AND prefix/suffix text
 */
object MediaPromptPipeline {

    private const val STYLE_PREFIX_PLACEHOLDER = "[%style%]"
    private const val SHOT_TAG = "[Shot 1]"
    private val TRAILING_COMMA_WS = Regex("""[\s,，]+$""")
    private val SENTENCE_END = Regex("""[.。!?？]$""")
    private val LEADING_COMMA = Regex("""^\s*,[\s,]*""")
    private val BEAUTY_TOKEN = Regex("""\[%beauty:([^%]+)%\]""")

    /** JS replacement helpers live here; the hash/injection helpers are in [MediaPromptPipeline]. */
    // ------------------------------------------------------------------
    // Style picking (plugin L883-L1010)
    // ------------------------------------------------------------------

    /** Cycle count of an entry: negative → 0 (skipped while cycling). */
    fun styleEntryCount(entry: PromptStyleEntry): Int = maxOf(0, entry.count)

    fun clampStyleIndex(value: Int, listLength: Int): Int {
        if (listLength <= 0) return 0
        return value.coerceIn(0, listLength - 1)
    }

    data class PickedStyle(
        val prefix: String,
        val suffix: String,
        val negative: String,
        val name: String,
    ) {
        companion object {
            val EMPTY = PickedStyle("", "", "", "")
        }
    }

    data class StylePick(val style: PickedStyle, val updatedPreset: MediaGenPreset)

    /**
     * Which style entry this generation uses. Cycling consumes the cursor on every call
     * ("发出即消耗", failures included) and returns the updated preset for the caller to
     * persist. Entry count 0 rows are skipped; an all-zero table means no style this round.
     */
    fun pickPromptStyle(preset: MediaGenPreset): StylePick {
        val list = preset.styles
        if (list.isEmpty()) return StylePick(PickedStyle.EMPTY, preset)

        if (!preset.styleCycle) {
            val idx = clampStyleIndex(preset.activeStyleIndex, list.size)
            return StylePick(picked(list, idx), preset)
        }

        if (list.none { styleEntryCount(it) > 0 }) return StylePick(PickedStyle.EMPTY, preset)

        var row = Math.floorMod(preset.styleCursorRow, list.size)
        var used = maxOf(0, preset.styleCursorUsed)
        while (used >= styleEntryCount(list[row])) {
            row = (row + 1) % list.size
            used = 0
        }
        val pickedIdx = row
        val result = picked(list, pickedIdx)
        used += 1
        if (used >= styleEntryCount(list[pickedIdx])) {
            row = (row + 1) % list.size
            used = 0
        }
        return StylePick(
            result,
            preset.copy(styleCursorRow = row, styleCursorUsed = used),
        )
    }

    private fun picked(list: List<PromptStyleEntry>, idx: Int) = PickedStyle(
        prefix = list[idx].prefix,
        suffix = list[idx].suffix,
        negative = list[idx].negative,
        name = list[idx].name,
    )

    // ------------------------------------------------------------------
    // Prompt assembly (plugin L789-L871)
    // ------------------------------------------------------------------

    /**
     * Style-prefix aware of `[Shot 1]` storyboard format:
     * ① prompt contains `[%style%]` → literal in-place replacement of every occurrence;
     * ② prompt contains `[Shot 1]` → prefix (normalized to a sentence-final period) inserted
     *    right after the first tag, swallowing the comma that followed the insertion point;
     * ③ otherwise prepend `prefix, prompt`.
     */
    fun applyStylePrefix(prompt: String, prefix: String): String {
        if (prefix.isEmpty()) return prompt
        if (prompt.contains(STYLE_PREFIX_PLACEHOLDER)) {
            return prompt.replace(STYLE_PREFIX_PLACEHOLDER, prefix)
        }
        val shotIdx = prompt.indexOf(SHOT_TAG)
        if (shotIdx >= 0) {
            val trimmed = prefix.replace(TRAILING_COMMA_WS, "")
            val prefixDot = if (SENTENCE_END.containsMatchIn(trimmed)) trimmed else "$trimmed."
            val insertAt = shotIdx + SHOT_TAG.length
            val rest = prompt.substring(insertAt).replace(LEADING_COMMA, "").trimStart()
            return prompt.substring(0, insertAt) + " " + prefixDot + (if (rest.isNotEmpty()) " $rest" else "")
        }
        val sep = if (prefix.endsWith(",")) "" else ","
        return prefix + sep + prompt
    }

    /** Append the suffix; comma-terminated prompts join with a space, otherwise `", "`. */
    fun applyStyleSuffix(prompt: String, suffix: String): String {
        if (suffix.isEmpty()) return prompt
        val trimmed = prompt.trimEnd()
        if (trimmed.isEmpty()) return suffix
        val sep = if (trimmed.endsWith(",") || trimmed.endsWith("，")) " " else ", "
        return "$trimmed$sep$suffix"
    }

    /**
     * Expand `[%beauty:name%]` tokens (names trimmed, first matching entry wins); unmatched
     * tokens are kept as-is. Function-style replacement keeps `$` sequences in user text safe.
     */
    fun applyBeautyPack(prompt: String, beautyPack: Map<String, String>): String {
        if (!prompt.contains("[%beauty:")) return prompt
        return BEAUTY_TOKEN.replace(prompt) { m ->
            val key = m.groupValues[1].trim()
            beautyPack[key] ?: m.value
        }
    }

    /** Fixed assembly order: prefix → suffix → beauty expansion. */
    fun buildFinalPrompt(modifiedPrompt: String, style: PickedStyle, beautyPack: Map<String, String>): String =
        applyBeautyPack(
            applyStyleSuffix(
                applyStylePrefix(modifiedPrompt, style.prefix.trimEnd()),
                style.suffix.trim(),
            ),
            beautyPack,
        )

    // ------------------------------------------------------------------
    // Hash helpers (kept here from M1 for pipeline cohesion)
    // ------------------------------------------------------------------

    /** JS `simpleHash` (DJB2 variant) with exact int32 semantics. */
    fun simpleHash(str: String): String {
        var hash = 5381
        for (c in str) {
            hash = (hash * 33) xor c.code
        }
        return (hash.toLong() and 0xFFFFFFFFL).toString(16)
    }

    fun normalizePrompt(str: String): String =
        str.trim().replace(Regex("""\s+"""), " ").lowercase()

    fun promptHash(normalizedPrompt: String): String = simpleHash(normalizedPrompt)

    data class CharacterTagResult(val modifiedPrompt: String, val injected: Boolean)

    /** Character name → `Name, tags` rewrite on word-bounded, case-insensitive mention. */
    fun injectCharacterTags(prompt: String, characterTags: Map<String, String>): CharacterTagResult {
        var modified = prompt
        var injected = false
        for ((name, tags) in characterTags) {
            val n = name.trim()
            val t = tags.trim()
            if (n.isEmpty() || t.isEmpty()) continue
            val pattern = Regex("""\b${Regex.escape(n)}\b""", RegexOption.IGNORE_CASE)
            if (pattern.containsMatchIn(modified)) {
                modified = pattern.replace(modified) { match -> "${match.value}, $t" }
                injected = true
            }
        }
        return CharacterTagResult(modified, injected)
    }
}
