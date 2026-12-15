package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import app.tellev.core.model.WorldBookEntry

internal object WechatStoryContext {
    /**
     * The filter tags as the user wrote them, one per comma (either width), blanks dropped. A
     * tag keeps its brackets — `<content>`, `[content]`, `【正文】`: the bracket style is the
     * user's choice, made by typing the tag the way it appears in the story.
     */
    fun parseStoryFilterTags(raw: String): List<String> =
        raw.split(',', '，').map { it.trim() }.filter { it.isNotBlank() }.distinct()

    /** Opening / closing bracket pairs a tag can be written with. */
    private val STORY_TAG_BRACKETS = listOf('<' to '>', '[' to ']', '【' to '】', '{' to '}', '（' to '）')

    /**
     * The part of one story floor the phone requests keep. Floors run to many thousand
     * characters, most of it things like variable updates or analysis wrapped in tags; [tags]
     * are those tags as typed.
     *  - [WX_STORY_FILTER_INSIDE]: only what they wrap, in order of appearance — a floor with
     *    none of them is left out entirely, and an empty [tags] list keeps nothing;
     *  - [WX_STORY_FILTER_OUTSIDE]: everything but those tags and what they wrap — a floor that
     *    is nothing but them is left out entirely, and an empty [tags] list removes nothing;
     *  - [WX_STORY_FILTER_ALL]: the floor as it is.
     */
    fun filterStoryFloor(text: String, mode: String, tags: List<String>): String {
        if (mode == WX_STORY_FILTER_ALL) return text
        // Group 1 is the wrapped text; the whole match is the tag pair including what they wrap.
        // The same span can match twice (a bare `content` and a typed `<content>` are both kept),
        // so "keep only" would repeat it — duplicates of a range collapse.
        val found = tags.flatMap { tag -> storyTagPatterns(tag).flatMap { it.findAll(text) } }.sortedBy { it.range.first }
        val wrapped = found.mapNotNull { it.groups[1] }.map { it.range }.distinct()
        if (wrapped.isEmpty()) return if (mode == WX_STORY_FILTER_INSIDE) "" else text
        return when (mode) {
            WX_STORY_FILTER_INSIDE -> wrapped.joinToString("\n") { text.substring(it.first, it.last + 1) }
            WX_STORY_FILTER_OUTSIDE -> buildString {
                var cursor = 0
                for (match in found) {
                    val block = match.range
                    if (block.first > cursor) append(text, cursor, block.first)
                    // A block that had the floor to itself on its line takes its line break along,
                    // so removing it does not leave a blank line behind.
                    var next = block.last + 1
                    if (block.first > 0 && text[block.first - 1] == '\n' && next < text.length && text[next] == '\n') next++
                    cursor = maxOf(cursor, next)
                }
                append(text, cursor, text.length)
            }.replace(Regex("""\n{3,}"""), "\n\n").trim()
            else -> text
        }
    }

    /**
     * The closed tags one floor carries, written the way the filter page stores them
     * (`<content>`, `[img]`, `【正文】`), in order of first opening. Floors nest — a whole
     * floor can sit inside one outer tag (`<dream_plot>` wrapping everything) — so tags are
     * not paired up by one consuming regex: opening and closing tokens are balanced per name,
     * and a tag is listed once its depth returns to zero. Tags inside it list as well, the
     * outer one hiding nothing. Only closed tags count — the filter keeps what they wrap, and
     * an unclosed tag wraps to the end of the floor without a visible span to pick. Angle
     * tags pair without case and dedup without case (the filter matches that way), so
     * `<Content>` and `<CONTENT>` list once; the attributes form (`<content class="x">`)
     * lists as `<content>`. A closing tag with nothing open is ignored.
     */
    fun scanClosedStoryTags(text: String): List<String> {
        data class Hit(val pos: Int, val written: String, val key: String)

        val hits = mutableListOf<Hit>()
        for ((open, close) in STORY_TAG_BRACKETS) {
            val o = Regex.escape(open.toString())
            val c = Regex.escape(close.toString())
            val angle = open == '<'
            val nameClass = if (angle) """[A-Za-z_][\w:.-]*""" else """[^<>\[\]【】{}（）\s]+"""
            val options = if (angle) setOf(RegexOption.IGNORE_CASE) else emptySet()
            val openPattern = if (angle) Regex("<($nameClass)(?:\\s[^<>]*)?>", options) else Regex("$o($nameClass)$c", options)
            val closePattern = if (angle) Regex("</($nameClass)\\s*>", options) else Regex("$o/($nameClass)$c", options)
            // Openings and closings merged in text order, then balanced per name.
            val tokens = buildList {
                openPattern.findAll(text).forEach { add(Triple(it.range.first, it.groupValues[1], false)) }
                closePattern.findAll(text).forEach { add(Triple(it.range.first, it.groupValues[1], true)) }
            }.sortedBy { it.first }
            val depth = mutableMapOf<String, Int>()
            val pending = mutableMapOf<String, Hit>()
            for ((pos, name, isClose) in tokens) {
                val key = if (angle) name.lowercase() else name
                val written = if (angle) "<$name>" else "$open$name$close"
                if (isClose) {
                    val d = (depth[key] ?: 0) - 1
                    if (d < 0) continue // nothing open under this name: stray closing tag
                    depth[key] = d
                    if (d == 0) {
                        pending[key]?.let { hits += it }
                        pending.remove(key)
                    }
                } else {
                    depth[key] = (depth[key] ?: 0) + 1
                    if (depth[key] == 1) pending[key] = Hit(pos, written, key)
                }
            }
        }
        val seen = mutableSetOf<String>()
        return hits.sortedBy { it.pos }.mapNotNull { hit -> if (seen.add(hit.key)) hit.written else null }
    }

    /**
     * Patterns of one tag as typed. Written with brackets it matches that style only, and the
     * closing tag is the same brackets around a slash (`[content]` is closed by `[/content]`).
     * A bare name (`content`) matches the angle-bracket and the square-bracket style alike.
     * An angle tag typed with attributes (`<content class="x">`) is the tag `content`.
     */
    private fun storyTagPatterns(tag: String): List<Regex> {
        val pair = STORY_TAG_BRACKETS.firstOrNull { (open, close) ->
            tag.length >= 2 && tag.startsWith(open) && tag.endsWith(close)
        }
        return when (pair) {
            null -> listOf('<' to '>', '[' to ']').map { (open, close) -> storyTagPattern(open, tag, close) }
            else -> {
                val inner = tag.substring(1, tag.length - 1).trim()
                val name = if (pair.first == '<') inner.split(Regex("""\s+"""), limit = 2).first() else inner
                listOf(storyTagPattern(pair.first, name, pair.second))
            }
        }
    }

    /**
     * One tag and what it wraps. Group 1 is the wrapped text. After the name comes the closing
     * bracket directly, or whitespace and attributes (`<content class="x">`) — so `<content>`
     * does not also match a longer name like `<content_note>`. An opening tag that is never
     * closed runs to the end of the floor.
     */
    private fun storyTagPattern(open: Char, name: String, close: Char): Regex {
        val o = Regex.escape(open.toString())
        val c = Regex.escape(close.toString())
        val n = Regex.escape(name)
        return Regex(
            """$o$n(?:\s[^$c]*)?$c([\s\S]*?)(?:$o\s*/\s*$n\s*$c|\z)""",
            RegexOption.IGNORE_CASE,
        )
    }

    /**
     * The story lines of a request, oldest first: the last [floors] non-system messages that
     * still have text after filtering, each one `名字: 内容`. Whether a floor is carried is
     * decided by the filter alone — a floor without a time tag is story like any other; the
     * phone places it by whatever the request still knows. The greeting (the session's first
     * real floor) is exempt: when the window covers it, it rides along whole whatever the
     * filter would do to it; outside the window it is not added back. The story's own WeChat
     * blocks never enter — the phone's chat records hold what they said.
     */
    fun storyLines(messages: List<ChatMessage>, floors: Int, mode: String, tags: List<String>): List<String> {
        val greetingIndex = messages.indexOfFirst { it.role != MessageRole.System && it.content.isNotBlank() }
        return messages
            .withIndex()
            .filter { it.value.role != MessageRole.System && it.value.content.isNotBlank() }
            .takeLast(floors.coerceIn(0, 50))
            .mapNotNull { (index, msg) ->
                // The story's own WeChat blocks are in the phone's chat records already.
                val stripped = WechatReplyParser.stripWechat(msg.content)
                val kept = if (index == greetingIndex) {
                    stripped.trim()
                } else {
                    filterStoryFloor(stripped, mode, tags).trim()
                }
                if (kept.isEmpty()) return@mapNotNull null
                val name = msg.name.ifBlank { if (msg.role == MessageRole.User) "User" else "Character" }
                "$name: $kept"
            }
    }

    /**
     * Character counts behind [storyLines] for the settings page: the selected floors before
     * filtering and what the request would actually carry. Floors dropped by the filter count
     * as 0 after it.
     */
    fun storySizes(messages: List<ChatMessage>, floors: Int, mode: String, tags: List<String>): Pair<Int, Int> {
        val selected = messages
            .filter { it.role != MessageRole.System && it.content.isNotBlank() }
            .takeLast(floors.coerceIn(0, 50))
        val before = selected.sumOf { it.content.trim().length }
        val after = storyLines(messages, floors, mode, tags).sumOf { it.length }
        return before to after
    }

    // ----------------------------------------------------------------------
    // World book selection (simplified SillyTavern activation)
    // ----------------------------------------------------------------------

    /**
     * Entries a phone request carries from one world book: enabled constant entries always;
     * keyed entries only when one of their keys occurs in [scanText] (case-insensitive
     * substring, or a regex when the entry asks for it). Entries in [excluded] (unchecked by
     * the user for the phone) never ride along, disabled or not. Higher insertionOrder (= ST
     * `order`) first, the order the character budget is spent in.
     */
    fun activeWorldEntries(
        entries: List<WorldBookEntry>,
        scanText: String,
        excluded: Set<String> = emptySet(),
    ): List<WorldBookEntry> =
        entries.filter { entry ->
            entry.id !in excluded && entry.enabled && entry.content.isNotBlank() &&
                (entry.constant || matchesKeys(entry, scanText))
        }.sortedWith(compareByDescending<WorldBookEntry> { it.insertionOrder }.thenBy { it.id })

    /** Characters of the entries that are carried by every request regardless of the chat. */
    fun alwaysOnChars(entries: List<WorldBookEntry>, excluded: Set<String> = emptySet()): Int =
        entries.filter { it.enabled && it.constant && it.id !in excluded }.sumOf { it.content.length }

    private fun matchesKeys(entry: WorldBookEntry, scanText: String): Boolean {
        if (entry.keys.isEmpty()) return false
        return entry.keys.any { key ->
            val k = key.trim()
            k.isNotEmpty() && runCatching {
                if (entry.useRegex) {
                    Regex(k, setOf(RegexOption.IGNORE_CASE)).containsMatchIn(scanText)
                } else if (entry.caseSensitive) {
                    scanText.contains(k)
                } else {
                    scanText.contains(k, ignoreCase = true)
                }
            }.getOrDefault(false)
        }
    }

    /**
     * Keep [texts] (already in priority order) until [charLimit] characters are used up. An
     * entry that does not fit is skipped and smaller ones behind it still get their turn, so
     * the budget is not left idle; the very first entry is cut when it alone exceeds the
     * limit. A limit <= 0 keeps everything.
     */
    fun fitCharBudget(texts: List<String>, charLimit: Int): List<String> {
        if (charLimit <= 0) return texts
        val out = mutableListOf<String>()
        var used = 0
        for (text in texts) {
            if (used + text.length <= charLimit) {
                out += text
                used += text.length
            } else if (out.isEmpty()) {
                out += text.take(charLimit)
                used += charLimit
            }
        }
        return out
    }
}
