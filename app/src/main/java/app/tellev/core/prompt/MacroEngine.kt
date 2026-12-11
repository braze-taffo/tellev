package app.tellev.core.prompt

import app.tellev.core.extension.VariableStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

interface MacroEngine {
    fun expand(text: String, context: MacroContext): String
    fun registerCustomMacro(name: String, resolver: (MacroContext) -> String)
}

@kotlinx.serialization.Serializable
data class MacroContext(
    val characterName: String = "",
    val userName: String = "",
    val characterDescription: String = "",
    val characterPersonality: String = "",
    val characterScenario: String = "",
    val exampleMessages: String = "",
    val firstMessage: String = "",
    val lastMessage: String = "",
    val groupMemberNames: String = "",
    val maxPromptTokens: Int = 0,
    val maxContextTokens: Int = 0,
    val customVariables: Map<String, String> = emptyMap(),
    // ── SillyTavern macro parity (added in step 5 gap-fill) ──
    /** {{persona}} — current user persona description. */
    val personaDescription: String = "",
    /** {{model}} — selected model id for the current provider. */
    val modelName: String = "",
    /** {{maxResponse}} / {{maxResponseTokens}}. */
    val maxResponseTokens: Int = 0,
    /** {{input}} — text currently in the send box. */
    val inputText: String = "",
    /** {{lastUserMessage}} — most recent user-visible message content. */
    val lastUserMessage: String = "",
    /** {{lastCharMessage}} — most recent character/assistant message content. */
    val lastCharMessage: String = "",
    /** {{lastMessageId}} — index of the last message in the chat. */
    val lastMessageId: String = "",
    /** ST-Prompt-Template template constant: chat index of the last user message (-1 when none). */
    val lastUserMessageId: Int = -1,
    /** ST-Prompt-Template template constant: chat index of the last character message (-1 when none). */
    val lastCharMessageId: Int = -1,
    /** ST-Prompt-Template template constant: the character card id. */
    val characterId: String = "",
    /** {{greeting::N}} — alternate greetings (index 1+ = alternateGreetings[N-1]). */
    val alternateGreetings: List<String> = emptyList(),
    /**
     * Variables of the most recent message that carries a variables object at
     * its current swipe (js-slash-runner message scope; used by the
     * `{{get_message_variable::…}}` / `{{format_message_variable::…}}` macros).
     */
    val messageVariables: kotlinx.serialization.json.JsonObject? = null,
    /**
     * Character-scope variables (`data.extensions.tavern_helper.variables`).
     * Read-only defaults shipped with the card; used by
     * `{{get_character_variable::…}}` / `{{format_character_variable::…}}`.
     */
    val characterVariables: kotlinx.serialization.json.JsonObject? = null,
    /** Immutable render inputs, or an explicit mutable scope for message processing. */
    val localVariables: JsonObject? = null,
    val globalVariables: JsonObject? = null,
    @kotlinx.serialization.Transient val variableAccess: MacroVariableAccess? = null,
    val preserveExistingLocalVariables: Boolean = false,
    /** Immutable regex snapshot owned by this processing/render request. */
    val globalRegexScripts: JsonArray = JsonArray(emptyList()),
    val sessionId: String = "",
    /**
     * World entries and chat floors visible to message-level EJS (ST-Prompt-Template's
     * render_permanent environment: `getwi`/`include` see every enabled entry and
     * `getChatMessage` reads the saved chat). Only populated for message processing.
     */
    @kotlinx.serialization.Transient val templateWorldCatalog: List<PromptTemplateWorldEntry> = emptyList(),
    @kotlinx.serialization.Transient val templateChat: List<PromptTemplateChatMessage> = emptyList(),
)

internal class ReadOnlyCatalogMacroVariables(private val snapshot: SnapshotMacroVariables) :
    MacroVariableAccess by snapshot {
    override fun setLocal(name: String, value: String) {}
    override fun addLocal(name: String, increment: String): String = getLocal(name) ?: "0"
    override fun incLocal(name: String): String = addLocal(name, "1")
    override fun decLocal(name: String): String = addLocal(name, "-1")
    override fun deleteLocal(name: String) {}
    override fun setGlobal(name: String, value: String) {}
    override fun addGlobal(name: String, increment: String): String = getGlobal(name) ?: "0"
    override fun incGlobal(name: String): String = addGlobal(name, "1")
    override fun decGlobal(name: String): String = addGlobal(name, "-1")
    override fun deleteGlobal(name: String) {}
}

class DefaultMacroEngine : MacroEngine {

    // DefaultMacroEngine is shared across requests (constructed once and injected
    // into DefaultPromptEngine), so customMacros is read from build() coroutines
    // while extensions write to it. Use a ConcurrentHashMap for safe concurrent
    // access instead of a plain mutableMapOf.
    private val customMacros = ConcurrentHashMap<String, (MacroContext) -> String>()

    /**
     * Backing store for the SillyTavern variable macros (`{{getvar::}}`,
     * `{{setvar::name::value}}`, ...).  Plugged in by the extension graph;
     * when null the variable macros degrade safely (getters return "",
     * setters are no-ops).
     */
    @Volatile
    var variableStore: VariableStore? = null

    // Matches {{...}} patterns - non-greedy, handles nested colons for transforms
    private val macroPattern = Regex("""\{\{([^{}]+)\}\}""")

    override fun registerCustomMacro(name: String, resolver: (MacroContext) -> String) {
        customMacros[name] = resolver
    }

    override fun expand(text: String, context: MacroContext): String {
        val scoped = if (context.variableAccess == null && context.localVariables != null) {
            context.copy(variableAccess = SnapshotMacroVariables(context.localVariables, context.globalVariables ?: JsonObject(emptyMap())))
        } else context
        return expandRecursive(text, scoped, depth = 0)
    }

    // ST trim macro: {{trim}} removes itself AND any surrounding newlines
    // (macros.js:633). Applied per recursion pass so {{trim}} produced by
    // earlier expansions is also cleaned up.
    private val trimPattern = Regex("(?:\\r?\\n)*\\{\\{trim\\}\\}(?:\\r?\\n)*")

    private fun expandRecursive(text: String, context: MacroContext, depth: Int): String {
        if (depth >= 10) return text

        val removed = mutableListOf<IntRange>()
        val trimmed = text.replace(trimPattern) {
            removed.add(it.range)
            ""
        }
        val sourceSeed = 31L * (31L * context.sessionId.hashCode() +
            context.characterId.ifEmpty { context.characterName }.hashCode()) + text.hashCode()
        var removedIndex = 0
        var removedLength = 0
        val result = macroPattern.replace(trimmed) { matchResult ->
            val offset = matchResult.range.first
            while (removedIndex < removed.size && removed[removedIndex].first <= offset + removedLength) {
                val range = removed[removedIndex++]
                removedLength += range.last - range.first + 1
            }
            val macroExpression = matchResult.groupValues[1].trim()
            resolveExpression(macroExpression, context, 31L * sourceSeed + offset + removedLength)
        }

        // If expansion changed the text and result still contains macros, recurse
        if (result != text && result.contains("{{") && depth < 9) {
            return expandRecursive(result, context, depth + 1)
        }

        return result
    }

    private fun resolveExpression(expression: String, context: MacroContext, pickSeed: Long): String {
        fun argument(prefix: String): String? =
            if (expression.startsWith(prefix, ignoreCase = true)) expression.substring(prefix.length) else null

        // Comment macro: {{// comment}} -> empty
        if (expression.startsWith("//")) {
            return ""
        }

        // SillyTavern variable shorthand: {{.name}} / {{$name}} and their operator
        // forms ({{.name++}}, {{.name=value}}, {{.name==value}}, {{$name||default}},
        // ...). Must run before the `::` variable macros and the standard `when`,
        // since these expressions contain no `::` and would otherwise fall through.
        resolveShorthand(expression, context)?.let { return it }

        // Text transform macros: {{upper:...}}, {{lower:...}}, {{capitalize:...}}
        argument("upper:")?.let { inner ->
            val resolved = resolveExpression(inner, context, pickSeed)
            // If inner resolved to a known value (not pass-through), use it; otherwise use literal
            val text = if (resolved == "{{$inner}}") inner else resolved
            return text.uppercase()
        }
        argument("lower:")?.let { inner ->
            val resolved = resolveExpression(inner, context, pickSeed)
            val text = if (resolved == "{{$inner}}") inner else resolved
            return text.lowercase()
        }
        argument("capitalize:")?.let { inner ->
            val resolved = resolveExpression(inner, context, pickSeed)
            val text = if (resolved == "{{$inner}}") inner else resolved
            return text.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
            }
        }

        // Random macros: {{random:N}} or {{random:N-M}} (numeric, tellev
        // extension) and {{random::a::b::c}} / {{random:a,b,c}} (list pick,
        // SillyTavern canonical forms; `\,` escapes a comma).
        argument("random:")?.let { spec ->
            if (spec.startsWith(':') || "::" in spec || ',' in spec) {
                return chooseListItem(listOptions(spec.removePrefix(":")), Random)
            }
            return resolveRandom(spec)
        }
        argument("pick:")?.let { spec ->
            return chooseListItem(listOptions(spec.removePrefix(":")), Random(pickSeed))
        }

        // Reverse transform: {{reverse::text}} and ST legacy {{reverse:text}}.
        (argument("reverse::") ?: argument("reverse:"))?.let { inner ->
            val resolved = resolveExpression(inner, context, pickSeed)
            // If inner wasn't a recognized macro it resolves to its pass-through
            // form; fall back to the literal text in that case (matches upper:/lower:).
            val text = if (resolved == "{{${inner}}}") inner else resolved
            return text.reversed()
        }

        // Dice roll: {{roll::1d20}}, {{roll:1d6}} / {{roll 3d6+4}} (ST legacy forms).
        (argument("roll::") ?: argument("roll:") ?: argument("roll "))?.let { return resolveRoll(it) }

        // Time with UTC offset: {{time_UTC+8}} (ST legacy form).
        argument("time_UTC")?.let {
            val offset = it.toIntOrNull() ?: 0
            return java.time.OffsetTime.now(java.time.ZoneOffset.ofHours(offset))
                .format(DateTimeFormatter.ofPattern("HH:mm"))
        }

        // Alternate greeting by index: {{greeting::1}} = alternateGreetings[0].
        argument("greeting::")?.let {
            val index = it.trim().toIntOrNull()
            return if (index != null && index >= 1) {
                context.alternateGreetings.getOrNull(index - 1) ?: ""
            } else {
                context.firstMessage
            }
        }

        // Whitespace macros with optional repeat count: {{newline}}, {{newline::3}},
        // {{space}}, {{space::4}}, {{noop}}.
        resolveWhitespaceMacro(expression)?.let { return it }

        // datetimeformat macro: {{datetimeformat iso}}
        argument("datetimeformat")?.let { return resolveDateTimeFormat(it.trim()) }

        // js-slash-runner macro_like family: {{get_<scope>_variable::path}} and
        // {{format_<scope>_variable::path}} (macro_like.ts:60-78).
        resolveScopedVariableMacro(expression, context)?.let { return it }

        // SillyTavern variable macros: {{getvar::name}}, {{setvar::name::value}}, ...
        resolveVariableMacro(expression, context)?.let { return it }

        // Bias macro: {{bias "text"}} -> pass through
        if (argument("bias ") != null) {
            return "{{${expression}}}"
        }

        // Trim macro: {{trim}} -> marker for whitespace trimming
        if (expression == "trim") {
            return ""
        }

        // Rollback macro: {{rollback}} -> strip
        if (expression == "rollback") {
            return ""
        }

        // Macro recursive expansion marker
        if (expression == "macro") {
            // This is a recursive expansion trigger - return empty to avoid infinite loop
            return ""
        }

        // Standard macros. Matched case-insensitively: every macro regex in
        // SillyTavern's macros.js carries the /i flag, and real cards very
        // commonly write {{Char}}, {{User}}, {{Description}}, {{Scenario}} —
        // an exact match left those in the prompt as literal braces.
        return when (expression.lowercase(Locale.ROOT)) {
            "char", "name2" -> context.characterName
            "user", "name1" -> context.userName
            "description" -> context.characterDescription
            "personality" -> context.characterPersonality
            "scenario" -> context.characterScenario
            "mes_example", "dialogueexamples" -> context.exampleMessages
            "charprompt" -> "" // System prompt placeholder, handled at higher level
            "chardescription" -> context.characterDescription
            "chatstart" -> "" // Chat start marker, handled at higher level
            "lastmessage" -> context.lastMessage
            "firstmessage" -> context.firstMessage
            "group" -> context.groupMemberNames
            "date" -> LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
            "time" -> LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
            "weekday" -> LocalDate.now().dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
            "isodate" -> LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
            "isotime" -> LocalTime.now().format(DateTimeFormatter.ISO_LOCAL_TIME)
            "maxprompt", "maxprompttokens" -> context.maxPromptTokens.toString()
            "maxcontext", "maxcontexttokens" -> context.maxContextTokens.toString()
            "maxresponse", "maxresponsetokens" -> context.maxResponseTokens.toString()
            "model" -> context.modelName
            "persona" -> context.personaDescription
            "input" -> context.inputText
            "lastusermessage" -> context.lastUserMessage
            "lastcharmessage" -> context.lastCharMessage
            "lastmessageid" -> context.lastMessageId
            "ismobile" -> "true"
            // Greeting / alternate greetings. {{greeting}} and {{charFirstMessage}}
            // resolve to the main first message; {{greeting::N}} (N>=1) picks the
            // Nth alternate greeting. Handled below for the ::N form.
            "greeting", "charfirstmessage" -> context.firstMessage
            else -> {
                // Check custom variables
                context.customVariables[expression]?.let { return it }
                // Check custom macros
                customMacros[expression]?.let { return it(context) }
                context.customVariables.entries
                    .firstOrNull { it.key.equals(expression, ignoreCase = true) }
                    ?.let { return it.value }
                customMacros.entries
                    .firstOrNull { it.key.equals(expression, ignoreCase = true) }
                    ?.let { return it.value(context) }
                // Unknown macro: pass through unchanged
                "{{${expression}}}"
            }
        }
    }

    private fun resolveRandom(rangeSpec: String): String {
        val trimmed = rangeSpec.trim()
        return if (trimmed.contains("-")) {
            val parts = trimmed.split("-", limit = 2)
            val low = parts[0].trim().toIntOrNull() ?: 0
            val high = parts[1].trim().toIntOrNull() ?: 0
            if (low <= high) {
                Random.nextInt(low, high + 1).toString()
            } else {
                Random.nextInt(high, low + 1).toString()
            }
        } else {
            val max = trimmed.toIntOrNull()
            when {
                max != null && max > 0 -> Random.nextInt(0, max).toString()
                max != null -> "0"
                // ST semantics: a non-numeric spec is a single-item list and
                // comes back unchanged (macros.js:492-509).
                else -> trimmed
            }
        }
    }

    private fun resolveDateTimeFormat(format: String): String {
        return when (format.lowercase()) {
            "iso" -> {
                val date = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
                val time = LocalTime.now().format(DateTimeFormatter.ISO_LOCAL_TIME)
                "${date}T${time}"
            }
            else -> {
                try {
                    val now = java.time.LocalDateTime.now()
                    now.format(DateTimeFormatter.ofPattern(format))
                } catch (_: Exception) {
                    val date = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
                    val time = LocalTime.now().format(DateTimeFormatter.ISO_LOCAL_TIME)
                    "${date}T${time}"
                }
            }
        }
    }

    /**
     * js-slash-runner macro_like family (macro_like.ts:60-78):
     * `{{get_<scope>_variable::path}}` returns the value (JSON for objects),
     * `{{format_<scope>_variable::path}}` formats it as YAML. Keys starting
     * with `$` are stripped like js's omitDeepBy. Scopes map to tellev stores;
     * character/preset scopes are not yet persisted and resolve empty.
     */
    private fun resolveScopedVariableMacro(expression: String, context: MacroContext): String? {
        val match = Regex("""^(get|format)_(message|chat|character|preset|global)_variable::(.+)$""")
            .matchEntire(expression) ?: return null
        val (kind, scope, path) = match.destructured
        val variables: JsonObject? = when (scope) {
            "message" -> context.messageVariables
            "chat" -> variableStore?.localObject()
            "global" -> variableStore?.globalObject()
            "character" -> context.characterVariables
            else -> null // preset scope is not persisted yet
        }
        val value = variables?.let { getJsonPathStripped(it, path.trim()) }
        return when {
            value == null || value is JsonNull -> "null"
            value is JsonPrimitive -> value.content
            kind == "get" -> value.toString()
            else -> dumpYaml(value).trimEnd()
        }
    }

    /** Path lookup (`a.b.0.c`) with `$`-prefixed keys stripped (js omitDeepBy). */
    private fun getJsonPathStripped(root: JsonObject, path: String): JsonElement? {
        var current: JsonElement = root
        for (part in path.split('.').filter { it.isNotBlank() }) {
            current = when (current) {
                is JsonObject -> current[part] ?: return null
                is JsonArray -> current.getOrNull(part.toIntOrNull() ?: return null) ?: return null
                else -> return null
            }
        }
        return stripDollarKeys(current)
    }

    private fun stripDollarKeys(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.filterKeys { !it.startsWith("$") }.mapValues { stripDollarKeys(it.value) },
        )
        is JsonArray -> JsonArray(element.map { stripDollarKeys(it) })
        else -> element
    }

    /** Minimal block-style YAML emitter for JSON-like values (maps/lists/scalars). */
    private fun dumpYaml(element: JsonElement, indent: Int = 0): String {
        val pad = "  ".repeat(indent)
        return when (element) {
            is JsonObject -> {
                if (element.isEmpty()) return "{}"
                element.entries.joinToString("\n") { (key, value) ->
                    when {
                        isEmptyContainer(value) -> "$pad$key: ${yamlScalar(value)}"
                        value is JsonObject || value is JsonArray -> "$pad$key:\n${dumpYaml(value, indent + 1)}"
                        else -> "$pad$key: ${yamlScalar(value)}"
                    }
                }
            }
            is JsonArray -> {
                if (element.isEmpty()) return "[]"
                element.joinToString("\n") { item ->
                    when {
                        isEmptyContainer(item) -> "$pad- ${yamlScalar(item)}"
                        item is JsonObject || item is JsonArray ->
                            "$pad- " + dumpYaml(item, indent + 1).removePrefix("$pad  ")
                        else -> "$pad- ${yamlScalar(item)}"
                    }
                }
            }
            else -> "$pad${yamlScalar(element)}"
        }
    }

    private fun isEmptyContainer(element: JsonElement): Boolean = when (element) {
        is JsonObject -> element.isEmpty()
        is JsonArray -> element.isEmpty()
        else -> false
    }

    private fun yamlScalar(element: JsonElement): String = when (element) {
        JsonNull -> "null"
        is JsonObject -> "{}"
        is JsonArray -> "[]"
        is JsonPrimitive -> {
            if (!element.isString) {
                element.content
            } else {
                val s = element.content
                when {
                    s.isEmpty() -> "''"
                    s.contains('\n') -> "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
                        .replace("\n", "\\n") + "\""
                    needsYamlQuoting(s) -> "'" + s.replace("'", "''") + "'"
                    else -> s
                }
            }
        }
    }

    private fun needsYamlQuoting(s: String): Boolean {
        if (s != s.trim()) return true
        if (s.toLongOrNull() != null || s.toDoubleOrNull() != null) return true
        if (s.lowercase() in setOf("true", "false", "null", "~", "yes", "no", "on", "off")) return true
        if (s.contains(": ") || s.contains(" #") || s.endsWith(':')) return true
        return s.first() in "-?:,[]{}#&*!|>'\"%@`"
    }

    /**
     * SillyTavern variable macros. Local scope: getvar/setvar/addvar/incvar/
     * decvar/deletevar/hasvar (and the getchatvar/setchatvar aliases).
     * Global scope: the `*globalvar` variants. Returns null if [expression]
     * is not a variable macro, so the caller can continue resolution.
     */
    private fun resolveVariableMacro(expression: String, context: MacroContext): String? {
        val variableStore = context.variableAccess ?: variableStore
        val separator = "::"
        val firstSep = expression.indexOf(separator)
        if (firstSep <= 0) return null
        val head = expression.substring(0, firstSep).lowercase()
        val rest = expression.substring(firstSep + separator.length)

        // Commands that take only a name.
        return when (head) {
            "getvar", "getchatvar" -> {
                variableStore?.getLocal(rest.trim()) ?: ""
            }
            "getglobalvar" -> {
                variableStore?.getGlobal(rest.trim()) ?: ""
            }
            "incvar", "incchatvar" -> {
                variableStore?.incLocal(rest.trim()) ?: "0"
            }
            "incglobalvar" -> {
                variableStore?.incGlobal(rest.trim()) ?: "0"
            }
            "decvar", "decchatvar" -> {
                variableStore?.decLocal(rest.trim()) ?: "0"
            }
            "decglobalvar" -> {
                variableStore?.decGlobal(rest.trim()) ?: "0"
            }
            "deletevar", "delvar" -> {
                variableStore?.deleteLocal(rest.trim()); ""
            }
            "deleteglobalvar", "delglobalvar" -> {
                variableStore?.deleteGlobal(rest.trim()); ""
            }
            "hasvar", "varexists" -> {
                if (variableStore?.hasLocal(rest.trim()) == true) "true" else "false"
            }
            "hasglobalvar", "globalvarexists" -> {
                if (variableStore?.hasGlobal(rest.trim()) == true) "true" else "false"
            }
            "setvar", "setchatvar", "setglobalvar",
            "addvar", "addchatvar", "addglobalvar" -> {
                // name::value — value may itself contain "::", so split only once.
                val nameEnd = rest.indexOf(separator)
                val name: String
                val value: String
                if (nameEnd < 0) {
                    name = rest.trim()
                    value = ""
                } else {
                    name = rest.substring(0, nameEnd).trim()
                    value = rest.substring(nameEnd + separator.length)
                }
                when (head) {
                    "setvar", "setchatvar" -> { variableStore?.setLocal(name, value); "" }
                    "setglobalvar" -> { variableStore?.setGlobal(name, value); "" }
                    // ST's addvar macro is side-effect only and renders empty
                    // (variables.js getVariableMacros). Emitting the new value
                    // pushed bare numbers into the prompt at every
                    // `{{addvar::好感度::5}}` in a card.
                    "addvar", "addchatvar" -> { variableStore?.addLocal(name, value); "" }
                    "addglobalvar" -> { variableStore?.addGlobal(name, value); "" }
                    else -> ""
                }
            }
            else -> null
        }
    }

    /**
     * SillyTavern variable shorthand. `.` prefixes local scope, `$` prefixes
     * global scope. Supports get, `++`/`--`, `=`/`+=`/`-=` assignment, `==`/`!=`
     * and `>`/`<`/`>=`/`<=` comparison, `||`/`??` defaulting, and `||=`/`??=`
     * conditional assignment. Returns null when [expression] is not a shorthand
     * so the caller continues resolution.
     */
    private fun resolveShorthand(expression: String, context: MacroContext): String? {
        val variableStore = context.variableAccess ?: variableStore
        if (expression.isEmpty()) return null
        val scopeChar = expression[0]
        if (scopeChar != '.' && scopeChar != '$') return null
        val scopeIsGlobal = scopeChar == '$'
        val body = expression.substring(1)
        // Name = leading identifier; everything after is operator + operand.
        val nameMatch = Regex("""^[A-Za-z_][A-Za-z0-9_]*""").find(body) ?: return null
        val name = nameMatch.value
        if (name.isEmpty()) return null
        val op = body.substring(nameMatch.range.last + 1)

        fun has(name: String, global: Boolean): Boolean =
            if (global) variableStore?.hasGlobal(name) == true else variableStore?.hasLocal(name) == true

        fun get(): String =
            if (scopeIsGlobal) variableStore?.getGlobal(name) ?: "" else variableStore?.getLocal(name) ?: ""

        fun set(value: String): String {
            if (scopeIsGlobal) variableStore?.setGlobal(name, value) else variableStore?.setLocal(name, value)
            return value
        }

        fun add(delta: String): String =
            if (scopeIsGlobal) variableStore?.addGlobal(name, delta) ?: "0"
            else variableStore?.addLocal(name, delta) ?: "0"

        return when {
            op.isEmpty() -> get()
            op == "++" -> if (scopeIsGlobal) variableStore?.incGlobal(name) ?: "0" else variableStore?.incLocal(name) ?: "0"
            op == "--" -> if (scopeIsGlobal) variableStore?.decGlobal(name) ?: "0" else variableStore?.decLocal(name) ?: "0"
            // Multi-char operators must precede their single-char prefixes so
            // e.g. `==` is not swallowed by the bare `=` assignment branch.
            op.startsWith("+=") -> add(op.substring(2))
            op.startsWith("-=") -> add("-" + op.substring(2))
            op.startsWith("==") -> compareEq(get(), op.substring(2))
            op.startsWith("!=") -> if (compareEq(get(), op.substring(2)) == "true") "false" else "true"
            op.startsWith(">=") -> compareCmp(get(), op.substring(2), ">=")
            op.startsWith("<=") -> compareCmp(get(), op.substring(2), "<=")
            op.startsWith("||=") -> {
                val operand = op.substring(3)
                if (isFalsy(get())) set(operand) else get()
            }
            op.startsWith("??=") -> {
                val operand = op.substring(3)
                if (variableStore == null || !has(name, scopeIsGlobal)) set(operand) else get()
            }
            op.startsWith("||") -> {
                val operand = op.substring(2)
                val current = get()
                if (isFalsy(current)) operand else current
            }
            op.startsWith("??") -> {
                val operand = op.substring(2)
                if (variableStore == null || !has(name, scopeIsGlobal)) operand else get()
            }
            op.startsWith(">") -> compareCmp(get(), op.substring(1), ">")
            op.startsWith("<") -> compareCmp(get(), op.substring(1), "<")
            op.startsWith("=") -> set(op.substring(1))
            else -> null
        }
    }

    private fun isFalsy(value: String): Boolean =
        value.isEmpty() || value == "0" || value.equals("false", ignoreCase = true) || value == "null"

    private fun compareEq(a: String, b: String): String {
        val la = a.toLongOrNull()
        val lb = b.toLongOrNull()
        val equal = if (la != null && lb != null) la == lb else a == b
        return if (equal) "true" else "false"
    }

    /**
     * Ordered comparison. Numeric when both sides parse as Long; lexicographic
     * when neither does; mixed (one numeric, one not) is not comparable → false.
     */
    private fun compareCmp(a: String, b: String, op: String): String {
        val la = a.toLongOrNull()
        val lb = b.toLongOrNull()
        val result = when {
            la != null && lb != null -> when (op) {
                ">=" -> la >= lb; "<=" -> la <= lb; ">" -> la > lb; "<" -> la < lb; else -> false
            }
            la == null && lb == null -> {
                val c = a.compareTo(b)
                when (op) {
                    ">=" -> c >= 0; "<=" -> c <= 0; ">" -> c > 0; "<" -> c < 0; else -> false
                }
            }
            else -> false
        }
        return if (result) "true" else "false"
    }

    private val listComma = Regex("""(?<!\\),""")

    private fun listOptions(spec: String): List<String> =
        (if ("::" in spec) spec.split("::") else listComma.split(spec).map { it.replace("\\,", ",") })
            .filter { it.isNotEmpty() }

    private fun chooseListItem(items: List<String>, random: Random): String =
        if (items.isEmpty()) "" else items[random.nextInt(items.size)]

    private fun resolveRoll(spec: String): String {
        // Supports: `d20`, `1d20`, `3d6`, `3d6+4`, `6` (bare count = 1dN).
        val trimmed = spec.trim()
        val dice = Regex("""^(\d*)d(\d+)([+-]\d+)?$""", RegexOption.IGNORE_CASE)
        val bare = trimmed.toIntOrNull()
        return when {
            dice.matches(trimmed) -> {
                val g = dice.find(trimmed)!!.groupValues
                val count = g[1].ifEmpty { "1" }.toInt()
                val sides = g[2].toInt()
                val mod = g[3].ifEmpty { "0" }.toInt()
                var total = 0
                repeat(count) { total += Random.nextInt(1, sides + 1) }
                (total + mod).toString()
            }
            bare != null && bare > 0 -> Random.nextInt(1, bare + 1).toString()
            else -> "0"
        }
    }

    private fun resolveWhitespaceMacro(expression: String): String? {
        return when {
            expression == "newline" -> "\n"
            expression.startsWith("newline::", ignoreCase = true) -> {
                val n = expression.substring("newline::".length).trim().toIntOrNull() ?: 1
                "\n".repeat(n.coerceAtLeast(0))
            }
            expression == "space" -> " "
            expression.startsWith("space::", ignoreCase = true) -> {
                val n = expression.substring("space::".length).trim().toIntOrNull() ?: 1
                " ".repeat(n.coerceAtLeast(0))
            }
            expression == "noop" -> ""
            else -> null
        }
    }
}
