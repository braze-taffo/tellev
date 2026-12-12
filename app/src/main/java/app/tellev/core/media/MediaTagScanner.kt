package app.tellev.core.media

/**
 * Tag scanning for media auto-generation, ported from the media-auto-generation SillyTavern
 * extension (index.js). The chat message content is scanned for `[image]prompt[/image]` tags
 * while guarding against false triggers from chain-of-thought blocks and HTML attribute values.
 *
 * Message text is read-only here: callers receive [ScannedMediaTag]s and resolve media display
 * from MediaGenerationStore at render time.
 */
object MediaTagScanner {

    // ---------------------------------------------------------------------------
    // Regex utilities
    // ---------------------------------------------------------------------------

    /**
     * Accepts a JS-style regex literal (`/pattern/gi`) or a plain pattern body; `g` is a no-op
     * (Kotlin [Regex.findAll] is global) and `i` maps to [RegexOption.IGNORE_CASE].
     */
    fun parseRegexLiteral(source: String): Regex? {
        val trimmed = source.trim()
        if (trimmed.isEmpty()) return null
        val jsLiteral = trimmed.length >= 2 && trimmed.startsWith("/") && trimmed.lastIndexOf("/") > 0
        if (!jsLiteral) return runCatching { Regex(trimmed, setOf(RegexOption.IGNORE_CASE)) }.getOrNull()
        val lastSlash = trimmed.lastIndexOf("/")
        val body = trimmed.substring(1, lastSlash)
        val flags = trimmed.substring(lastSlash + 1)
        val options = buildSet {
            if (flags.contains('i', ignoreCase = true)) add(RegexOption.IGNORE_CASE)
            if (flags.contains('m', ignoreCase = true)) add(RegexOption.MULTILINE)
            if (flags.contains('s', ignoreCase = true)) add(RegexOption.DOT_MATCHES_ALL)
        }
        return runCatching { Regex(body, options) }.getOrNull()
    }

    /**
     * Inverse of the plugin's `escapeHtmlAttribute`; order matters — `&amp;` decoded last so
     * `&amp;lt;` only collapses one level. Plugin `unescapeHtmlAttr` (index.js L5914).
     */
    fun unescapeHtmlAttr(value: String): String = value
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&#13;", "\r")
        .replace("&#10;", "\n")
        .replace("&amp;", "&")

    /**
     * True when [index] sits inside an HTML tag (between the nearest `<` and `>`).
     * Wrapper/placeholder attribute values carry raw tag text, so rescans must skip matches
     * found inside attributes. `index <= 0` is never inside (plugin L191: JS `lastIndexOf`
     * with a negative fromIndex would otherwise misjudge position 0).
     */
    fun isInsideHtmlTag(text: String, index: Int): Boolean {
        if (index <= 0) return false
        val lt = text.lastIndexOf('<', index - 1)
        val gt = text.lastIndexOf('>', index - 1)
        return lt > gt
    }

    /**
     * Properly closed `<!--…-->` comment spans as `[start, endExclusive)`. An unterminated
     * opener is left alone: masking from it would blank every real tag after it, while the
     * [isInsideHtmlTag] guard still drops matches that start inside such a run-on comment.
     */
    internal fun htmlCommentRanges(text: String): List<IntRange> {
        if (!text.contains("<!--")) return emptyList()
        val ranges = mutableListOf<IntRange>()
        var cursor = 0
        while (true) {
            val start = text.indexOf("<!--", cursor)
            if (start < 0) break
            val end = text.indexOf("-->", start + 4)
            if (end < 0) break
            ranges += start until (end + 3)
            cursor = end + 3
        }
        return ranges
    }

    /**
     * Same-length copy of [text] with every HTML comment blanked to spaces. Indices stay
     * valid against the original, while literal `[image]`-style text inside a comment can no
     * longer start a match that swallows the first real tag after the comment (the raw-text
     * scan vs rendered-segment scan would then disagree on occurrence numbering and shift
     * every later media slot by one).
     */
    private fun maskHtmlComments(text: String): String {
        val ranges = htmlCommentRanges(text)
        if (ranges.isEmpty()) return text
        val chars = text.toCharArray()
        for (range in ranges) {
            for (i in range) if (chars[i] != '\n') chars[i] = ' '
        }
        return String(chars)
    }

    // ---------------------------------------------------------------------------
    // Prompt extraction
    // ---------------------------------------------------------------------------

    /**
     * Group semantics: group 1 = paired `[image]...[/image]` branch, group 2 = unclosed inline
     * fallback. A pair match with an empty body yields an empty prompt (JS `|| ''` collapses
     * falsy values), which callers skip. trim → decode entities → fold whitespace.
     */
    fun extractTagPrompt(match: TagMatch): String {
        val body = if (match.group1.isNotEmpty()) match.group1 else match.group2
        return unescapeHtmlAttr(body.trim()).replace(Regex("""\s+"""), " ")
    }

    // ---------------------------------------------------------------------------
    // Chain-of-thought guard (plugin L209-L282)
    // ---------------------------------------------------------------------------

    /** Think-block open tag whitelist; deliberately narrow (`<mind>` etc. are NOT think blocks). */
    private val THINK_OPEN_RE = Regex(
        """<((?:think|thought|reason|rationale|scratchpad|analysis|cot|chain[-_]?of[-_]?thought|deliberation|reflection|inner[-_]?(?:thought|monologue|voice))[\w:-]*)((?:\s[^<>]*?)?)>""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Legacy built-in declare description formats (plugin defaults: `[img_Declare]` /
     * `[video_Declare]` / `<pic_Declare>`), single capture group. Still accepted for old
     * records' display stripping; new capture follows the configured tag names instead.
     */
    private val PIC_DECLARE_RE = Regex(
        """(?:\[(?:img|video)_Declare\]|<pic_Declare>)([\s\S]*?)(?:\[/(?:img|video)_Declare\]|</pic_Declare>)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Declare regex from configured tag names: each matches both `[name]…[/name]` and
     * `<name>…</name>`, ignore case, single shared capture group. Null when the list is
     * empty (= capture disabled).
     */
    fun declareRegexOf(tagNames: List<String>): Regex? {
        val alt = tagNames.map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString("|") { Regex.escape(it) }
        if (alt.isEmpty()) return null
        return Regex(
            """(?:\[(?:$alt)\]|<(?:$alt)>)([\s\S]*?)(?:\[/(?:$alt)\]|</(?:$alt)>)""",
            RegexOption.IGNORE_CASE,
        )
    }

    /** Display-stripping patterns: legacy formats plus the configured names (may be empty). */
    fun displayDeclarePatterns(tagNames: List<String>): List<Regex> =
        listOfNotNull(PIC_DECLARE_RE, declareRegexOf(tagNames))

    private data class ThinkOpen(val name: String, val start: Int, val end: Int)

    /**
     * Collect `[start, end)` ranges of chain-of-thought blocks. Open tags inside HTML
     * attributes are rejected and the scan resumes right after the rejected `<`, preventing a
     * fake open tag from consuming the real closing tag. An unclosed think block extends to
     * end-of-text and stops collection (everything after it is treated as thinking).
     */
    fun collectThinkRanges(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        if (!text.contains('<')) return ranges
        val opens = mutableListOf<ThinkOpen>()
        var cursor = 0
        while (true) {
            val m = THINK_OPEN_RE.find(text, cursor) ?: break
            cursor = m.range.last + 1
            if (m.value.endsWith("/>")) continue // self-closing = empty thought, not a block
            if (isInsideHtmlTag(text, m.range.first)) {
                cursor = m.range.first + 1
                continue
            }
            opens += ThinkOpen(m.groupValues[1], m.range.first, m.range.last + 1)
        }
        for (open in opens) {
            if (isInsideThinkRanges(ranges, open.start, open.end)) continue
            val closing = Regex("""</\s*${Regex.escape(open.name)}\s*>""", RegexOption.IGNORE_CASE)
                .find(text, startIndex = open.end)
            if (closing != null) {
                ranges += open.start..(closing.range.last)
            } else {
                ranges += open.start..(text.length - 1).coerceAtLeast(open.start)
                break
            }
        }
        return ranges
    }

    /** Overlap check; half-crossing tags count as inside. */
    fun isInsideThinkRanges(ranges: List<IntRange>, start: Int, end: Int): Boolean =
        ranges.any { start <= it.last && end - 1 >= it.first }

    /**
     * Run [regex] only on the complement segments of [ranges], remapping match indices back to
     * original coordinates. Segment-wise scanning prevents "snake" matches that start inside a
     * think block and swallow the first real tag in the body (and vice versa).
     */
    fun scanOutsideThinkRanges(text: String, ranges: List<IntRange>, regex: Regex): List<TagMatch> {
        val segments = mutableListOf<Pair<Int, Int>>()
        var pos = 0
        for (range in ranges.sortedBy { it.first }) {
            if (range.first > pos) segments += pos to range.first
            pos = maxOf(pos, range.last + 1)
        }
        if (pos < text.length) segments += pos to text.length
        val out = mutableListOf<TagMatch>()
        for ((start, end) in segments) {
            val segment = text.substring(start, end)
            for (m in regex.findAll(segment)) {
                out += TagMatch(
                    full = m.value,
                    group1 = m.groupValues.getOrNull(1) ?: "",
                    group2 = m.groupValues.getOrNull(2) ?: "",
                    index = start + m.range.first,
                )
            }
        }
        return out
    }

    // ---------------------------------------------------------------------------
    // Declare blocks (plugin L383, L5964)
    // ---------------------------------------------------------------------------

    internal data class DeclareMatch(val start: Int, val endExclusive: Int, val text: String)

    /**
     * Collect declare blocks matched by any of [patterns], sorted by position with overlaps
     * dropped (first pattern wins) — the union lets configured names and legacy formats coexist.
     */
    private fun collectDeclares(text: String, patterns: List<Regex> = listOf(PIC_DECLARE_RE)): List<DeclareMatch> =
        patterns.flatMap { regex -> regex.findAll(text).map { m ->
            DeclareMatch(m.range.first, m.range.last + 1, m.groupValues[1].trim())
        } }
            .sortedBy { it.start }
            .fold(mutableListOf()) { acc, match ->
                if (acc.none { existing -> match.start < existing.endExclusive && existing.start < match.endExclusive }) {
                    acc += match
                }
                acc
            }

    /**
     * The declare block immediately preceding position [pos] (only whitespace between them)
     * is associated with the media tag; anything further away is not (plugin `declareForPosition`).
     */
    private fun declareForPosition(declares: List<DeclareMatch>, text: String, pos: Int): String? =
        declareMatchBefore(declares, text, pos)?.text

    private fun declareMatchBefore(
        declares: List<DeclareMatch>,
        text: String,
        pos: Int,
    ): DeclareMatch? {
        for (d in declares.asReversed()) {
            if (d.endExclusive > pos) continue
            val gap = text.substring(d.endExclusive, pos)
            return if (gap.isBlank()) d else null
        }
        return null
    }

    /**
     * Whole-floor「declare blocks + media tag originals」plain text (media preview floor copy,
     * plugin buildFloorTagsText). Keeps only declare blocks and tag originals in source order —
     * every other part of the message body is dropped — joined by newlines. tellev never rewrites
     * the message content, so tag originals are read directly instead of being rebuilt from HTML
     * attributes like the plugin does.
     *
     * Guards mirror the unfulfilled-media collection: declare blocks and tags inside
     * chain-of-thought ranges are skipped (format-spec examples), and [excludeRanges] (e.g. the
     * phone-block ranges a story floor owns) drops both declares and tags inside. Tag scanning
     * runs through [scanMediaTagsMulti] so HTML-comment masking, attribute guards and the merged
     * image+video source list all match the display split.
     */
    fun floorTagsText(
        text: String,
        regexSources: List<String>,
        declareTagNames: List<String> = emptyList(),
        excludeRanges: List<IntRange> = emptyList(),
    ): String {
        if (text.isBlank()) return ""
        val thinkRanges = collectThinkRanges(text)
        fun excluded(start: Int, endExclusive: Int): Boolean =
            excludeRanges.any { start < it.last + 1 && endExclusive > it.first }
        val segments = mutableListOf<Pair<Int, String>>()
        // Declare blocks verbatim (legacy + configured union, whole tag pair like the plugin).
        // Overlaps across patterns collapse first-wins, same as the display collection.
        val declareSpans = mutableListOf<Pair<Int, String>>()
        for (pattern in displayDeclarePatterns(declareTagNames)) {
            for (m in pattern.findAll(text)) {
                if (isInsideThinkRanges(thinkRanges, m.range.first, m.range.last + 1)) continue
                if (excluded(m.range.first, m.range.last + 1)) continue
                declareSpans += m.range.first to m.value
            }
        }
        for ((start, block) in declareSpans.sortedBy { it.first }) {
            if (segments.any { it.first <= start && start < it.first + it.second.length }) continue
            segments += start to block
        }
        // Tag originals, generated or not (display-split parity: both regex sources always scan).
        for (tag in scanMediaTagsMulti(text, regexSources)) {
            if (excluded(tag.matchIndex, tag.matchIndex + tag.originalTag.length)) continue
            segments += tag.matchIndex to tag.originalTag
        }
        return segments.sortedBy { it.first }.joinToString("\n") { it.second }
    }

    /** A declare block of a text: the chars its whole tag pair takes, and the description inside. */
    data class DeclareSpan(val range: IntRange, val text: String)

    /**
     * The declare block that sits immediately before [pos] (only whitespace between them), as
     * the span of its whole tag pair — the same association the scan makes for a media tag
     * ([declareForPosition]). Null when there is none. [patterns] defaults to the legacy
     * formats; display stripping passes the legacy + configured union.
     */
    fun declareSpanBefore(text: String, pos: Int, patterns: List<Regex> = listOf(PIC_DECLARE_RE)): DeclareSpan? {
        if (pos <= 0 || pos > text.length) return null
        val match = declareMatchBefore(collectDeclares(text, patterns), text, pos) ?: return null
        return DeclareSpan(match.start until match.endExclusive, match.text)
    }

    /**
     * The declare block that opens [text] (nothing but whitespace in front of it) and the rest
     * behind it: `null to text` when the text does not open with one.
     */
    fun takeLeadingDeclare(text: String): Pair<String?, String> {
        val start = text.indexOfFirst { !it.isWhitespace() }
        if (start < 0) return null to text
        val match = collectDeclares(text).firstOrNull { it.start == start } ?: return null to text
        return match.text to text.substring(match.endExclusive)
    }

    // ---------------------------------------------------------------------------
    // Main scan
    // ---------------------------------------------------------------------------

    data class TagMatch(
        val full: String,
        val group1: String,
        val group2: String,
        val index: Int,
        /** Which entry of the merged regex source list matched (0 = image, 1 = video by default order). */
        val sourceIndex: Int = 0,
    )

    /**
     * One resolved trigger: the raw tag occurrence plus everything the queue needs.
     */
    data class ScannedMediaTag(
        val occurrence: Int,
        val originalTag: String,
        val matchIndex: Int,
        val rawPrompt: String,
        /** Prompt after fixed-character-tag injection; the hash input (plugin L4549). */
        val modifiedPrompt: String,
        val characterTagsInjected: Boolean,
        val promptHash: String,
        val declare: String?,
        /** Index of the matching pattern in [regexSources]; the caller maps it to a media type. */
        val sourceIndex: Int = 0,
    )

    /**
     * Scan finalized message text for media tags. Mirrors the plugin's final scan
     * (`processMessageContent` with `isFinal=true`): both regex branches are honored, HTML
     * attribute and think-block guards apply, and duplicate prompts inside one message get
     * occurrence-suffixed hashes (`hash#N`) so the in-flight lock never collapses them.
     *
     * @param allowUnclosedBranch set false while streaming (pair branch only); final scans
     *   keep the default `true`.
     * @param declarePattern the configured declare capture pattern (see [declareRegexOf]);
     *   null = no declare capture, the legacy default keeps plugin behavior.
     */
    fun scanMediaTags(
        text: String,
        regexSource: String,
        characterTags: Map<String, String> = emptyMap(),
        allowUnclosedBranch: Boolean = true,
        declarePattern: Regex? = PIC_DECLARE_RE,
    ): List<ScannedMediaTag> = scanMediaTagsMulti(
        text = text,
        regexSources = listOf(regexSource),
        characterTags = characterTags,
        allowUnclosedBranch = allowUnclosedBranch,
        declarePattern = declarePattern,
    )

    /**
     * Scan against several regex sources (image + video tag patterns) merged into one
     * non-overlapping, index-ordered match list — plugin display-scan parity ("都扫,与
     * mediaType 设置无关"): floors keep their media slots even after the mode switches.
     * Occurrence numbering runs over the merged list, so trigger and display scans must
     * pass the same source list to agree on slot indices.
     */
    fun scanMediaTagsMulti(
        text: String,
        regexSources: List<String>,
        characterTags: Map<String, String> = emptyMap(),
        allowUnclosedBranch: Boolean = true,
        declarePattern: Regex? = PIC_DECLARE_RE,
    ): List<ScannedMediaTag> {
        val patterns = regexSources.mapNotNull { parseRegexLiteral(it) }
        if (patterns.isEmpty()) return emptyList()
        val scanText = maskHtmlComments(text)
        val thinkRanges = collectThinkRanges(text)
        // Merge per-regex matches left-to-right, dropping overlaps (first pattern wins);
        // each match keeps which pattern produced it so callers can tell image from video.
        val matches = mutableListOf<TagMatch>()
        for ((sourceIdx, regex) in patterns.withIndex()) {
            for (match in scanOutsideThinkRanges(scanText, thinkRanges, regex)) {
                if (matches.any { existing ->
                        match.index < existing.index + existing.full.length &&
                            existing.index < match.index + match.full.length
                    }) {
                    continue
                }
                matches += match.copy(sourceIndex = sourceIdx)
            }
        }
        matches.sortBy { it.index }
        if (matches.isEmpty()) return emptyList()

        val declares = declarePattern?.let { collectDeclares(scanText, listOf(it)) } ?: emptyList()
        val seenInThisMsg = HashMap<String, Int>()
        val out = mutableListOf<ScannedMediaTag>()
        for (match in matches) {
            if (isInsideHtmlTag(scanText, match.index)) continue
            if (isInsideThinkRanges(thinkRanges, match.index, match.index + match.full.length)) continue
            if (!allowUnclosedBranch && match.group1.isEmpty()) continue

            val rawPrompt = extractTagPrompt(match)
            if (rawPrompt.isEmpty()) continue

            val injection = MediaPromptPipeline.injectCharacterTags(rawPrompt, characterTags)
            val baseHash = MediaPromptPipeline.promptHash(MediaPromptPipeline.normalizePrompt(injection.modifiedPrompt))
            val occ = seenInThisMsg.getOrDefault(baseHash, 0)
            seenInThisMsg[baseHash] = occ + 1
            out += ScannedMediaTag(
                occurrence = out.size,
                originalTag = match.full,
                matchIndex = match.index,
                rawPrompt = rawPrompt,
                modifiedPrompt = injection.modifiedPrompt,
                characterTagsInjected = injection.injected,
                promptHash = if (occ > 0) "$baseHash#$occ" else baseHash,
                declare = declareForPosition(declares, scanText, match.index),
                sourceIndex = match.sourceIndex,
            )
        }
        return out
    }
}
