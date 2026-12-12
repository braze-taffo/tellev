package app.tellev.core.prompt

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatSession
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.model.Persona
import app.tellev.core.model.WorldBook
import app.tellev.core.model.reasoningParts
import app.tellev.core.regex.CharacterRegexApplier
import kotlinx.serialization.json.JsonObject

data class ProcessedChatText(val text: String, val localVariables: JsonObject)

/** Normal regex precedes macro expansion at ST's greeting/user/edit persistence boundary. */
object ChatTextProcessing {
    /**
     * [worldBooks] feed the message-level EJS environment only (ST render_permanent:
     * `getwi`/`include` see the entries of the active books); callers that never
     * render templates can leave it empty.
     */
    fun context(character: CharacterCard, session: ChatSession, userName: String, persona: Persona? = null,
                globalScripts: kotlinx.serialization.json.JsonArray = kotlinx.serialization.json.JsonArray(emptyList()),
                worldBooks: List<WorldBook> = emptyList()): MacroContext {
        return PromptMacroContextBuilder.withChatSnapshot(MacroContext(
            globalRegexScripts = globalScripts,
            characterName = character.name, userName = userName,
            characterDescription = character.description, characterPersonality = character.personality,
            characterScenario = character.scenario, exampleMessages = character.exampleMessages,
            firstMessage = character.firstMessage,
            alternateGreetings = character.alternateGreetings, characterId = character.id,
            personaDescription = persona?.description.orEmpty(),
            characterVariables = PromptMacroContextBuilder.extractCharacterVariables(character),
            groupMemberNames = PromptMacroContextBuilder.extractGroupMemberNames(session.metadata),
            localVariables = session.metadata["variables"] as? JsonObject ?: JsonObject(emptyMap()),
            templateWorldCatalog = worldBooks.flatMap { book ->
                book.entries.map { entry ->
                    PromptTemplateWorldEntry(id = entry.id, content = entry.content, raw = entry.raw,
                        bookId = book.id, bookName = book.name, comment = entry.comment)
                }
            },
            templateChat = session.messages.mapIndexed { index, message ->
                PromptTemplateChatMessage(id = index, isUser = message.role == MessageRole.User,
                    isSystem = message.isHidden, name = message.name, content = message.reasoningParts().body)
            },
        ), session.messages)
    }

    fun process(
        text: String, role: MessageRole, character: CharacterCard?, preset: GenerationPreset?,
        context: MacroContext, macroEngine: MacroEngine = DefaultMacroEngine(),
        expandMacros: Boolean = true, depth: Int = 0, isEdit: Boolean = false,
        includeNormal: Boolean = true,
    ): ProcessedChatText {
        val variables = SnapshotMacroVariables(
            context.localVariables ?: JsonObject(emptyMap()), context.globalVariables ?: JsonObject(emptyMap()),
            globalAccess = (macroEngine as? DefaultMacroEngine)?.variableStore,
            preserveExistingLocal = context.preserveExistingLocalVariables,
        )
        val responseTokens = preset?.maxCompletionTokens ?: preset?.maxTokens ?: context.maxResponseTokens
        val scoped = context.copy(variableAccess = variables, inputText = text,
            maxContextTokens = preset?.maxContextTokens ?: context.maxContextTokens,
            maxPromptTokens = responseTokens, maxResponseTokens = responseTokens)
        val expand: (String) -> String = { macroEngine.expand(it, scoped) }
        val normal = if (includeNormal) CharacterRegexApplier.applyNormal(text, role, character, preset, context.userName, depth, isEdit, expand, context.globalRegexScripts) else text
        return ProcessedChatText(if (expandMacros) expand(normal) else normal, variables.localObject())
    }
}
