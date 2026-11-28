package app.tellev.feature.chat

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageReasoning
import app.tellev.core.model.MessageRole
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.core.prompt.DefaultMacroEngine
import app.tellev.core.prompt.MacroContext
import app.tellev.core.prompt.SnapshotMacroVariables
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull

private fun displayCardScripts(card: CharacterCard?): JsonArray? {
    val raw = card?.raw ?: return null
    val data = raw["data"] as? JsonObject ?: raw
    return (data["extensions"] as? JsonObject)?.get("regex_scripts") as? JsonArray
}

/**
 * True when [scripts] contains at least one rule the display pipeline can run.
 * A script object counts as enabled unless its `disabled` field is the JSON
 * boolean `true`; a non-object array entry is conservatively treated as
 * enabled because the pipeline cannot prove it inert. A card/preset/global
 * list whose rules are all disabled is display-equivalent to no rules at all,
 * so it must not pay for the isolated renderer process.
 */
internal fun hasEnabledRegexScripts(scripts: JsonArray?): Boolean =
    scripts?.any { element ->
        val script = element as? JsonObject ?: return@any true
        script["disabled"] != JsonPrimitive(true)
    } == true

private fun hasDisplayRegexScripts(scripts: JsonArray?, input: RenderInputs): Boolean {
    val bodyPlacement = when (input.role) {
        MessageRole.User -> 1
        MessageRole.Character, MessageRole.Assistant -> 2
        MessageRole.System -> 3
        MessageRole.Tool -> null
    }
    val hasReasoning = input.parts.reasoning.isNotBlank()
    return scripts?.any { element ->
        val script = element as? JsonObject ?: return@any true
        if (script["disabled"] == JsonPrimitive(true)) return@any false
        val markdownOnly = (script["markdownOnly"] as? JsonPrimitive)?.booleanOrNull == true
        if (!markdownOnly && script["promptOnly"] == JsonPrimitive(true)) return@any false
        val canRunOnBody = markdownOnly || input.includeNormal
        if (!canRunOnBody && !hasReasoning) return@any false

        if (!hasReasoning) {
            val minDepth = (script["minDepth"] as? JsonPrimitive)?.intOrNull
            val maxDepth = (script["maxDepth"] as? JsonPrimitive)?.intOrNull
            if (minDepth != null && input.depth < minDepth) return@any false
            if (maxDepth != null && maxDepth >= 0 && input.depth > maxDepth) return@any false
        }
        val placements = (script["placement"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.intOrNull } ?: return@any true
        (canRunOnBody && bodyPlacement in placements) || (hasReasoning && 6 in placements)
    } == true
}

/** Only rules that can run in the current display pipeline need the killable renderer. */
internal fun needsRenderIsolation(input: RenderInputs): Boolean =
    hasDisplayRegexScripts(displayCardScripts(input.character), input) ||
        hasDisplayRegexScripts(input.preset?.extensions?.get("regex_scripts") as? JsonArray, input) ||
        hasDisplayRegexScripts(input.macroContext?.globalRegexScripts, input)

/** Only regex definitions need card/preset data here; macros keep their full snapshot. */
internal fun renderEnvironment(input: RenderInputs): RenderInputs {
    val character = input.character?.let { card ->
        val scripts = displayCardScripts(card)
        CharacterCard(id = card.id, name = card.name, raw = buildJsonObject {
            put("extensions", buildJsonObject { scripts?.let { put("regex_scripts", it) } })
        })
    }
    val preset = input.preset?.let { source ->
        GenerationPreset(id = source.id, name = source.name, providerType = source.providerType, category = source.category,
            extensions = buildJsonObject { source.extensions["regex_scripts"]?.let { put("regex_scripts", it) } })
    }
    return input.copy(parts = MessageReasoning.Parts(""), character = character, preset = preset)
}

/**
 * Full display pipeline for finalized messages. Callers use [ChatMessageRenderCache]
 * for worker admission, the execution budget and degraded fallback. Streaming
 * uses [computeStreamingRenderState], which caches local renders when no rule
 * can run and uses regex-free rendering for frames that would need isolation.
 */
internal fun renderMessageParts(
    parts: MessageReasoning.Parts,
    role: MessageRole,
    character: CharacterCard?,
    preset: GenerationPreset?,
    userName: String,
    depth: Int,
    includeNormal: Boolean,
    macroContext: MacroContext? = null,
): List<TavernRenderSegment> {
    val input = RenderInputs(parts, role, character, preset, userName, depth, includeNormal, macroContext)
    return if (needsRenderIsolation(input)) MessageRenderProcess.render(input) ?: renderMessagePartsLocal(input)
        else renderMessagePartsLocal(input)
}

/**
 * Pure display computation shared by the isolated process and local render
 * workers. Streaming frames reach this pipeline only when isolation is unnecessary.
 */
internal fun renderMessagePartsLocal(input: RenderInputs): List<TavernRenderSegment> = with(input) { buildList {
    // Workers retain the owning session's snapshot, including after a chat switch.
    val base = macroContext ?: MacroContext(characterName = character?.name ?: "Character", userName = userName)
    val scoped = base.copy(variableAccess = SnapshotMacroVariables(
        base.localVariables ?: JsonObject(emptyMap()), base.globalVariables ?: JsonObject(emptyMap()),
    ))
    val engine = DefaultMacroEngine()
    val expand: (String) -> String = { engine.expand(it, scoped) }
    if (parts.reasoning.isNotBlank()) {
        val context = CharacterRegexApplier.RegexExecutionContext(
            character, preset, role, userName, depth,
            phase = CharacterRegexApplier.RegexPhase.Normal,
            macroExpander = expand,
            globalScripts = base.globalRegexScripts,
        )
        val normal = CharacterRegexApplier.apply(parts.reasoning, context, 6)
        val display = CharacterRegexApplier.apply(normal, context.copy(phase = CharacterRegexApplier.RegexPhase.Display), 6)
        add(TavernRenderSegment.Reasoning(display))
    }
    val displayBody = CharacterRegexApplier.applyForDisplay(
        parts.body, role, character, userName, depth, preset = preset, includeNormal = includeNormal,
        macroExpander = expand,
        globalScripts = base.globalRegexScripts,
    )
    // Display rules may create tags, but cannot move body text into the reasoning channel.
    val assistant = role == MessageRole.Character || role == MessageRole.Assistant
    TavernRenderParser.parseBody(displayBody).forEach { segment ->
        // Card/preset rules get the anchor first. Only hide leftovers in visible text;
        // the stored message and authored frontend HTML must retain their anchors.
        if (assistant && segment is TavernRenderSegment.Text) {
            val visible = hideStandaloneMvuPlaceholder(segment.text)
            if (visible.isNotBlank()) add(TavernRenderSegment.Text(visible))
        } else add(segment)
    }
} }

/**
 * Regex-free degradation of [renderMessageParts]: parsing and MVU-anchor
 * hiding only, linear in message size and safe on any thread. Used as the
 * placeholder while the real pipeline runs on a worker and as the fallback
 * when a preset/card regex exceeds the render budget instead of freezing
 * the app.
 */
internal fun renderMessagePartsUnregulated(
    parts: MessageReasoning.Parts,
    role: MessageRole,
): List<TavernRenderSegment> = buildList {
    if (parts.reasoning.isNotBlank()) {
        add(TavernRenderSegment.Reasoning(parts.reasoning))
    }
    val assistant = role == MessageRole.Character || role == MessageRole.Assistant
    TavernRenderParser.parseBody(parts.body).forEach { segment ->
        if (assistant && segment is TavernRenderSegment.Text) {
            val visible = hideStandaloneMvuPlaceholder(segment.text)
            if (visible.isNotBlank()) add(TavernRenderSegment.Text(visible))
        } else add(segment)
    }
}

private val mvuPlaceholderLine = Regex("""^ {0,3}<StatusPlaceHolderImpl[ \t]*/>[ \t]*$""")
private val markdownFenceLine = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")

private fun hideStandaloneMvuPlaceholder(text: String): String {
    if (!text.contains("<StatusPlaceHolderImpl")) return text
    var fenceCharacter: Char? = null
    var fenceLength = 0
    return text.lineSequence().filter { line ->
        val fence = markdownFenceLine.matchEntire(line)
        if (fenceCharacter != null) {
            if (fence != null && fence.groupValues[1].first() == fenceCharacter &&
                fence.groupValues[1].length >= fenceLength && fence.groupValues[2].isBlank()) {
                fenceCharacter = null
            }
            true
        } else if (fence != null &&
            (fence.groupValues[1].first() != '`' || !fence.groupValues[2].contains('`'))) {
            fenceCharacter = fence.groupValues[1].first()
            fenceLength = fence.groupValues[1].length
            true
        } else !mvuPlaceholderLine.matches(line)
    }.joinToString("\n").trim()
}
