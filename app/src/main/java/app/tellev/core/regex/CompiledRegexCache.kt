package app.tellev.core.regex

/** Patterns only: never cache matches or expansions with variable side effects. */
internal object CompiledRegexCache {
    private data class Key(val pattern: String, val options: Set<RegexOption>)
    private val entries = object : LinkedHashMap<Key, Regex?>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Regex?>): Boolean = size > 256
    }

    fun compile(pattern: String, options: Set<RegexOption> = emptySet()): Regex? = synchronized(entries) {
        val key = Key(pattern, options.toSet())
        if (entries.containsKey(key)) entries[key]
        else runCatching { Regex(pattern, options) }.getOrNull().also { entries[key] = it }
    }
}
