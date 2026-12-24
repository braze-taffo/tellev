package app.tellev.feature.chat

import app.tellev.core.extension.CharacterTavernHelperScripts
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.model.WorldBook
import app.tellev.core.prompt.TavernInitVariables
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.postMessageChanges
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import app.tellev.core.plugin.builtin.processForChat
import app.tellev.core.plugin.builtin.TemplateCompatPlugins
import app.tellev.core.prompt.ChatTextProcessing
import app.tellev.core.prompt.MacroContext
import app.tellev.core.prompt.ProcessedChatText
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.model.GenerationPreset
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.core.storage.StDataStore
import app.tellev.core.storage.codec.ChatJsonlCodec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Helpers for creating, greeting-upgrading, and variable-initializing chat sessions.
 */
internal object ChatSessionInit {
    private const val GREETING_VERSIONS = "tellev_greeting_macro_versions"
    private const val GREETING_COUNT = "tellev_greeting_source_count"
    private const val GREETING_HASHES = "tellev_greeting_macro_hashes"

    suspend fun createSessionForCharacter(
        character: CharacterCard,
        personaName: String,
        dataStore: StDataStore,
        promptEngine: PromptEngine = DefaultPromptEngine(),
        preset: GenerationPreset? = null,
        globalScripts: JsonArray? = null,
    ): ChatSession {
        val sessionId = generateSessionId()
        val now = System.currentTimeMillis()
        val greetings = character.initialGreetings()
        val firstMessage = if (greetings.isNotEmpty()) {
            listOf(
                ChatMessage(
                    id = generateMessageId(),
                    role = MessageRole.Character,
                    name = character.name,
                    content = greetings.first(),
                    createdAtMillis = now,
                    swipes = greetings,
                    swipeIndex = 0,
                ),
            )
        } else {
            emptyList()
        }

        val session = ChatSession(
            id = sessionId,
            title = character.name,
            characterId = character.id,
            groupId = null,
            messages = firstMessage,
            rawHeader = buildJsonObject {
                put("user_name", personaName)
                put("character_name", character.name)
                // ST 兼容的创建时间：即使开场白被删掉，创建时间也不漂移。
                // serializeChatSessionJsonl 会原样回写 rawHeader 的键。
                put("create_date", ChatJsonlCodec.formatMillisToIso(now))
            },
        )

        val regexScripts = globalScripts ?: dataStore.readGlobalRegexScripts()
        val hub = (promptEngine as? PluginAwarePromptEngine)?.compatibilityHub()
        val initialized = withContext(Dispatchers.Default) { session.withTavernInitVariables(
            character = character,
            worldBooks = listOfNotNull(character.characterBook),
            hub = hub,
        ).withRoutedGreeting(character, personaName, promptEngine, preset, regexScripts) }
        dataStore.saveChatSession(initialized)
        hub?.postMessageChanges(initialized.id, emptyList(), initialized.messages)
        return dataStore.readChatSession(initialized.id)
    }

    suspend fun ChatSession.withTavernInitVariables(
        character: CharacterCard,
        worldBooks: List<WorldBook>,
        hub: PluginHub? = null,
    ): ChatSession {
        if (hub != null && !TemplateCompatPlugins.mvuEnabled(hub)) return this
        if ((hub == null || TemplateCompatPlugins.shouldUseNativeMvu(hub)) &&
            CharacterTavernHelperScripts.extract(character).any { it.content.contains("MagVarUpdate/") }
        ) return this
        if (messages.any { message ->
                (message.variables.getOrNull(message.swipeIndex) as? JsonObject)?.containsKey("stat_data") == true
            }
        ) {
            return this
        }
        val source = TavernInitVariables.source(worldBooks.ifEmpty { listOfNotNull(character.characterBook) }) ?: return this
        val initial = TemplateCompatPlugins.initializeVariables(hub, id, source) ?: return this
        if (messages.isEmpty()) return this

        val targetIndex = messages.indexOfFirst {
            it.role == MessageRole.Character || it.role == MessageRole.Assistant
        }.takeIf { it >= 0 } ?: 0
        val updatedMessages = messages.toMutableList()
        val message = updatedMessages[targetIndex]
        val swipeCount = message.swipes.ifEmpty { listOf(message.content) }.size
            .coerceAtLeast(message.swipeIndex + 1)
        val variables = MutableList(swipeCount) { initial }
        val initialized = MutableList(swipeCount) { JsonPrimitive(true) }
        updatedMessages[targetIndex] = message.copy(
            variables = variables,
            variablesInitialized = initialized,
        )
        return copy(messages = updatedMessages)
    }

    fun CharacterCard.initialGreetings(): List<String> =
        (listOf(firstMessage) + alternateGreetings)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun ChatSession.withCharacterGreetingSwipes(character: CharacterCard): ChatSession {
        val greetings = character.initialGreetings()
        if (greetings.size <= 1 || messages.isEmpty()) return this

        val first = messages.first()
        if (first.role != MessageRole.Character && first.role != MessageRole.Assistant) return this

        val count = (first.metadata[GREETING_COUNT] as? JsonPrimitive)?.intOrNull ?: 0
        val existingSwipes = if (count > 0) first.swipes else first.swipes
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val mergedSwipes = existingSwipes + greetings.drop(count.coerceAtLeast(0)).filterNot { it in existingSwipes }
        if (mergedSwipes == first.swipes) return this

        val currentIndex = mergedSwipes.indexOf(first.content).takeIf { it >= 0 }
            ?: first.swipeIndex.coerceIn(0, mergedSwipes.lastIndex)
        val versions = (first.metadata[GREETING_VERSIONS] as? JsonArray)
            ?: JsonArray(existingSwipes.indices.map { JsonPrimitive(1) })
        val upgradedFirst = first.copy(
            swipes = mergedSwipes,
            swipeIndex = currentIndex,
            content = mergedSwipes[currentIndex],
            metadata = JsonObject(first.metadata + mapOf(
                GREETING_VERSIONS to versions,
                GREETING_COUNT to JsonPrimitive(mergedSwipes.size),
            )),
        )
        return copy(messages = listOf(upgradedFirst) + messages.drop(1))
    }

    /** ST script.js messageFormatting/getFirstMessage: persist only the chosen greeting. */
    fun ChatSession.withProcessedGreeting(
        character: CharacterCard, userName: String, promptEngine: PromptEngine,
        preset: GenerationPreset? = null,
        globalScripts: JsonArray = JsonArray(emptyList()),
        worldBooks: List<WorldBook> = listOfNotNull(character.characterBook),
    ): ChatSession = processGreeting(character, userName, globalScripts, worldBooks) { first, context, normal ->
        promptEngine.processChatText(first.content, first.role, character, preset, context, includeNormal = normal)
    }

    internal suspend fun ChatSession.withRoutedGreeting(
        character: CharacterCard, userName: String, promptEngine: PromptEngine,
        preset: GenerationPreset? = null, globalScripts: JsonArray = JsonArray(emptyList()),
        worldBooks: List<WorldBook> = listOfNotNull(character.characterBook),
    ): ChatSession = processGreeting(character, userName, globalScripts, worldBooks) { first, context, normal ->
        promptEngine.processForChat("greeting", id, first.content, first.role, character, preset, context, includeNormal = normal)
    }

    private inline fun ChatSession.processGreeting(
        character: CharacterCard, userName: String, globalScripts: JsonArray, worldBooks: List<WorldBook>,
        process: (ChatMessage, MacroContext, Boolean) -> ProcessedChatText,
    ): ChatSession {
        val first = messages.firstOrNull() ?: return this
        if (first.role != MessageRole.Character && first.role != MessageRole.Assistant) return this
        val versions = (first.metadata[GREETING_VERSIONS] as? JsonArray)?.toMutableList() ?: mutableListOf()
        val hashes = (first.metadata[GREETING_HASHES] as? JsonArray)?.toMutableList() ?: mutableListOf()
        if ((versions.getOrNull(first.swipeIndex) as? JsonPrimitive)?.intOrNull == 1 &&
            (hashes.getOrNull(first.swipeIndex) as? JsonPrimitive)?.content == greetingHash(first.content)) return this
        val rawText = first.content
        val originalGreeting = rawText in character.initialGreetings()
        // ST also expands imported first bot floors, but does not rerun their
        // creation-time normal regex. Plain custom first floors stay untouched
        // unless they carry a template.
        if (!originalGreeting && !rawText.contains("{{") && !rawText.contains("<%")) return this
        val context = ChatTextProcessing.context(character, this, userName, globalScripts = globalScripts, worldBooks = worldBooks).copy(
            preserveExistingLocalVariables = versions.isEmpty() &&
                (messages.size > 1 || (metadata["variables"] as? JsonObject)?.isNotEmpty() == true),
        )
        val processed = process(first, context, originalGreeting && !CharacterRegexApplier.isNormalProcessed(first))
        val swipes = first.swipes.toMutableList().apply { if (isNotEmpty()) this[first.swipeIndex] = processed.text }
        while (versions.size <= first.swipeIndex) versions.add(JsonNull)
        versions[first.swipeIndex] = JsonPrimitive(1)
        while (hashes.size <= first.swipeIndex) hashes.add(JsonNull)
        hashes[first.swipeIndex] = JsonPrimitive(greetingHash(processed.text))
        val updatedFirst = CharacterRegexApplier.markNormalProcessed(first.copy(
            content = processed.text, swipes = swipes,
            metadata = JsonObject(first.metadata + mapOf(
                GREETING_VERSIONS to JsonArray(versions), GREETING_COUNT to JsonPrimitive(character.initialGreetings().size),
                GREETING_HASHES to JsonArray(hashes),
            )),
        ))
        return copy(messages = listOf(updatedFirst) + messages.drop(1), metadata = JsonObject(metadata + ("variables" to processed.localVariables)))
    }

    /**
     * The greeting after a script rebuilt floor 0 from its swipe arrays
     * ([app.tellev.core.extension.applyTavernChatMessages]: MVU's init writes the greeting's
     * `swipes_data`). Upstream takes the text from `swipes[swipe_id]` and `extra` from
     * `swipe_info[swipe_id]`, but tellev keeps unselected greetings as the card's raw text
     * and expands the selected one lazily, and its record of that lives in the dropped
     * `extra` — so the floor came back as `{{user}}` with no trace it was ever expanded.
     * [before] is the session as it was before the script's write.
     */
    fun ChatSession.withScriptRebuiltGreeting(
        before: ChatSession,
        character: CharacterCard, userName: String, promptEngine: PromptEngine,
        preset: GenerationPreset? = null,
        globalScripts: JsonArray = JsonArray(emptyList()),
    ): ChatSession = rebuiltGreeting(before)?.withProcessedGreeting(character, userName, promptEngine, preset, globalScripts) ?: this

    internal suspend fun ChatSession.withRoutedRebuiltGreeting(
        before: ChatSession, character: CharacterCard, userName: String, promptEngine: PromptEngine,
        preset: GenerationPreset?, globalScripts: JsonArray,
    ): ChatSession = rebuiltGreeting(before)?.withRoutedGreeting(character, userName, promptEngine, preset, globalScripts) ?: this

    private fun ChatSession.rebuiltGreeting(before: ChatSession): ChatSession? {
        val previous = before.messages.firstOrNull() ?: return null
        val current = messages.firstOrNull() ?: return null
        if (current == previous) return null
        return copy(messages = listOf(current.withGreetingBookkeepingFrom(previous)) + messages.drop(1))
    }

    /**
     * Tellev's own record of a greeting floor, carried across a script's swipe-array rebuild:
     * the greeting versions/hashes and the Normal-regex marks, where the rebuild left none.
     * The text is not touched; [withProcessedGreeting] decides from the record whether the
     * selected swipe still needs expanding.
     */
    fun ChatMessage.withGreetingBookkeepingFrom(before: ChatMessage): ChatMessage {
        if (role != MessageRole.Character && role != MessageRole.Assistant) return this
        var restored = this
        for (key in listOf(GREETING_VERSIONS, GREETING_COUNT, GREETING_HASHES)) {
            val value = before.metadata[key] ?: continue
            if (key !in restored.metadata) {
                restored = restored.copy(metadata = JsonObject(restored.metadata + (key to value)))
            }
        }
        // The Normal marker addresses the selected slot, so it is read and written slot by slot.
        val slots = maxOf(before.swipes.size, restored.swipes.size).coerceAtLeast(1)
        var marked = restored
        for (slot in 0 until slots) {
            val wasProcessed = slot < maxOf(before.swipes.size, 1) &&
                CharacterRegexApplier.isNormalProcessed(before.copy(swipeIndex = slot))
            if (!wasProcessed || slot >= marked.swipes.size) continue
            val candidate = marked.copy(swipeIndex = slot)
            if (!CharacterRegexApplier.isNormalProcessed(candidate)) marked = CharacterRegexApplier.markNormalProcessed(candidate)
        }
        return if (marked === restored) restored else marked.copy(swipeIndex = restored.swipeIndex)
    }

    private fun greetingHash(text: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun generateMessageId(): String = "msg-${UUID.randomUUID()}"
    fun generateSessionId(): String = "sess-${UUID.randomUUID()}"
}
