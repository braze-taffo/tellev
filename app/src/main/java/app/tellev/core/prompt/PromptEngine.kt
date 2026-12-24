package app.tellev.core.prompt

import app.tellev.core.extension.EjsTemplateSettings
import app.tellev.core.extension.LocalVariableBackend
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import app.tellev.core.model.WorldBookEntry
import app.tellev.core.model.reasoningParts
import app.tellev.core.prompt.PromptInjectionProcessor.hasJailbreakSlot
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.IdentityHashMap

interface PromptEngine {
    fun build(request: PromptBuildRequest): PromptBuildResult

    fun processChatText(
        text: String, role: MessageRole, character: app.tellev.core.model.CharacterCard?,
        preset: app.tellev.core.model.GenerationPreset?, context: MacroContext,
        expandMacros: Boolean = true, depth: Int = 0, isEdit: Boolean = false,
        includeNormal: Boolean = true,
    ): ProcessedChatText = ChatTextProcessing.process(text, role, character, preset, context,
        expandMacros = expandMacros, depth = depth, isEdit = isEdit, includeNormal = includeNormal)

    fun buildWithLocalVariableBackend(
        request: PromptBuildRequest,
        backend: LocalVariableBackend,
    ): PromptBuildResult = build(request)

    suspend fun buildWithLocalVariableBackendAsync(request: PromptBuildRequest, backend: LocalVariableBackend): PromptBuildResult =
        withContext(Dispatchers.Default) {
            buildWithLocalVariableBackend(request, backend)
        }

    fun snapshotPromptTemplateVariables(): PromptTemplateVariableSnapshot = PromptTemplateVariableSnapshot()

    fun persistGlobalPromptTemplateVariables(variables: JsonObject) {}
}

class DefaultPromptEngine(
    private val macroEngine: MacroEngine = DefaultMacroEngine(),
    private val promptTemplateProcessor: PromptTemplateProcessor = DefaultPromptTemplateProcessor(),
) : PromptEngine {

    override fun processChatText(
        text: String, role: MessageRole, character: app.tellev.core.model.CharacterCard?,
        preset: app.tellev.core.model.GenerationPreset?, context: MacroContext,
        expandMacros: Boolean, depth: Int, isEdit: Boolean,
        includeNormal: Boolean,
    ): ProcessedChatText {
        // ST-Prompt-Template render_permanent (handler.ts handleMessageRender with
        // raw_message_evaluation_enabled, docs "Process Raw Message Content"): the
        // floor's own `<% %>` runs on the raw text before any regex or macro
        // preprocessing; the result takes the normal path and its writes feed the
        // scopes (local into the macro scope, global into the store).
        var scoped = context
        var source = text
        if (promptTemplateProcessor.isGenerateActive && text.contains("<%")) {
            val store = (macroEngine as? DefaultMacroEngine)?.variableStore
            val before = context.globalVariables ?: store?.globalObject() ?: JsonObject(emptyMap())
            val rendered = promptTemplateProcessor.renderMessage(
                text, messageTemplateRequest(character, context.copy(globalVariables = before)),
                PromptTemplateMessageContext(isLast = true, isUser = role == MessageRole.User, isSystem = role == MessageRole.System),
            )
            source = rendered.content
            rendered.variableUpdates.local?.let { local ->
                scoped = context.copy(localVariables = local)
            }
            rendered.variableUpdates.global?.let { store?.applyGlobalChanges(before, it) }
        }
        return ChatTextProcessing.process(source, role, character, preset, scoped, macroEngine,
            expandMacros, depth, isEdit, includeNormal)
    }

    /** The render_permanent environment: the floor's variables plus the catalog and chat the context carries. */
    private fun messageTemplateRequest(character: app.tellev.core.model.CharacterCard?, context: MacroContext) = PromptTemplateRequest(
        messages = emptyList(),
        context = context,
        metadata = buildJsonObject {
            put("promptTemplateLocalVariables", context.localVariables ?: JsonObject(emptyMap()))
            put("promptTemplateGlobalVariables", context.globalVariables ?: JsonObject(emptyMap()))
        },
        worldCatalog = context.templateWorldCatalog,
        currentWorldBookId = character?.let { StDataStore.embeddedCharacterBookId(it.id) },
        messageVariables = context.messageVariables,
        chat = context.templateChat,
    )

    /**
     * Update the EJS template settings used by the internal
     * [DefaultPromptTemplateProcessor].  Callers (typically the UI layer
     * after the user changes a setting) should persist the new settings
     * through [ExtensionSettingsStore] first, then call this method so
     * subsequent [build] calls respect the updated configuration.
     */
    fun updateEjsSettings(settings: EjsTemplateSettings) {
        (promptTemplateProcessor as? DefaultPromptTemplateProcessor)?.ejsSettings = settings
        CharacterRegexApplier.templatePluginEnabled =
            (promptTemplateProcessor as? DefaultPromptTemplateProcessor)?.pluginEnabled ?: { true }
        CharacterRegexApplier.promptTemplateFilter =
            if (settings.enabled && settings.filterMessageEnabled) CharacterRegexApplier.PROMPT_TEMPLATE_FILTER else JsonArray(emptyList())
    }

    override fun snapshotPromptTemplateVariables(): PromptTemplateVariableSnapshot {
        val variableStore = (macroEngine as? DefaultMacroEngine)?.variableStore
            ?: return PromptTemplateVariableSnapshot()
        return PromptTemplateVariableSnapshot(
            local = variableStore.localObject(),
            global = variableStore.globalObject(),
        )
    }

    override fun persistGlobalPromptTemplateVariables(variables: JsonObject) {
        (macroEngine as? DefaultMacroEngine)?.variableStore?.replaceGlobal(variables)
    }

    override fun buildWithLocalVariableBackend(
        request: PromptBuildRequest,
        backend: LocalVariableBackend,
    ): PromptBuildResult {
        val variableStore = (macroEngine as? DefaultMacroEngine)?.variableStore
            ?: return build(request)
        return variableStore.withLocalBackend(backend) {
            build(request)
        }
    }

    override fun build(request: PromptBuildRequest): PromptBuildResult = buildWithCast(CharacterCastPrompt.enrich(request, macroEngine))

    private fun buildWithCast(request: PromptBuildRequest): PromptBuildResult {
        val rawGeneration = request.metadata["tavernRawGeneration"]?.jsonPrimitive?.booleanOrNull == true
        // 1. Build MacroContext from request data
        val macroContext = PromptMacroContextBuilder.buildMacroContext(request).copy(
            sessionId = (request.metadata["chatId"] as? JsonPrimitive)?.contentOrNull
                ?: (request.macroMessages ?: request.messages).firstOrNull()?.id.orEmpty(),
        )
        val variableStore = (macroEngine as? DefaultMacroEngine)?.variableStore

        // 2. Expand macros in all text fields
        val expandedCharacter = PromptMacroContextBuilder.expandCharacterFields(request.character, macroContext, macroEngine)
        val expandedUserInput = if (request.metadata["userInputNormalProcessed"]?.jsonPrimitive?.booleanOrNull == true) {
            request.userInput
        } else macroEngine.expand(request.userInput, macroContext)
        val quietPrompt = request.quietPrompt?.takeIf { it.isNotBlank() }
            ?.let { macroEngine.expand(it, macroContext) }

        // 3. Build search text for world book key matching
        val worldInfoScanDepth = request.metadata["worldInfoScanDepth"]?.jsonPrimitive?.intOrNull
            ?.coerceAtLeast(1) ?: 12
        val userName = request.persona?.name ?: "User"
        val maximumScanDepth = maxOf(worldInfoScanDepth,
            request.worldBooks.asSequence().flatMap { it.entries.asSequence() }.mapNotNull { it.scanDepth }.maxOrNull() ?: 0,
        ).coerceIn(0, 1000)
        val scanMessages by lazy { (request.messages.asReversed().asSequence().filterNot { it.isHidden }.take(maximumScanDepth).map {
            "${it.name.ifBlank { if (it.role == MessageRole.User) userName else request.character.name }}: ${it.swipes.getOrNull(it.swipeIndex) ?: it.content}"
        }.toList()).let { history ->
            if (quietPrompt == null) listOf("$userName: $expandedUserInput") + history else history
        } }
        val scanTexts = HashMap<Int, String>()
        fun searchTextAtDepth(depth: Int): String = scanTexts.getOrPut(depth.coerceIn(0, 1000)) { buildString {
            if (depth <= 0) return@buildString
            // WorldInfoBuffer.get: newest first, depth includes the pending user floor.
            scanMessages.take(depth.coerceAtMost(1000)).forEach { append('\u0001'); appendLine(it.trim()) }
            PromptInjectionProcessor.extensionInjectionScanText(request.metadata).forEach(::appendLine)
            quietPrompt?.let(::appendLine)
        } }
        val searchText = searchTextAtDepth(worldInfoScanDepth)

        val maxContextTokens = request.preset.maxContextTokens
            ?: PromptMacroContextBuilder.extractMaxContextTokens(request.metadata)
            ?: DEFAULT_MAX_CONTEXT_TOKENS
        val maxCompletionTokens = request.preset.maxCompletionTokens
            ?: request.preset.maxTokens
            ?: PromptMacroContextBuilder.extractMaxResponseTokens(request.metadata)
            ?: DEFAULT_MAX_COMPLETION_TOKENS
        val worldInfoTokenBudget = worldInfoBudgetFor(maxContextTokens)

        // 4. Activate world book entries with depth/position support
        val worldInfoRecursive = request.metadata["worldInfoRecursive"]?.jsonPrimitive?.booleanOrNull ?: false
        val worldInfoMaxRecursionSteps = request.metadata["worldInfoMaxRecursionSteps"]?.jsonPrimitive?.intOrNull ?: 0
        fun expandWorldContent(content: String, context: MacroContext): String =
            CharacterRegexApplier.applyWorldInfoForPrompt(
                text = macroEngine.expand(content, context),
                character = request.character,
                userName = userName,
                preset = request.preset,
                macroExpander = { macroEngine.expand(it, context) },
                globalScripts = request.globalRegexScripts,
            )
        val isGenerateActive = promptTemplateProcessor.isGenerateActive
        // Keep the text before template directives are removed for the system prompt.
        val expandedWorldContent = HashMap<WorldBookEntry, String>()
        val worldScanner = WorldInfoScanner(
            maxRecursionSteps = if (worldInfoRecursive) {
                if (worldInfoMaxRecursionSteps > 0) worldInfoMaxRecursionSteps else Int.MAX_VALUE
            } else {
                0
            },
            maxContentTokens = worldInfoTokenBudget,
        )
        val worldScan = worldScanner.scan(
            entries = request.worldBooks.flatMap { it.entries },
            searchText = searchText,
            expand = { entry, content ->
                val expanded = expandWorldContent(content, macroContext)
                if (isGenerateActive) expandedWorldContent[entry] = expanded
                promptTemplateProcessor.systemPromptContentFor(
                    PromptTemplateWorldEntry(id = entry.id, content = expanded, raw = entry.raw),
                )
            },
            keyExpand = { macroEngine.expand(it, macroContext) },
            entrySearchText = { entry -> searchTextAtDepth(entry.scanDepth ?: worldInfoScanDepth) },
        )
        // 5. Build system prompt
        val contextPresetObj = request.metadata["contextPreset"] as? JsonObject
        val contextPreset = contextPresetObj?.let { ContextTemplate.loadPreset(it) }

        val promptTemplateWorldEntries = if (isGenerateActive) mutableListOf<PromptTemplateWorldEntry>() else null
        val promptTemplateWorldCatalog = if (promptTemplateWorldEntries == null) emptyList() else {
            val activatedEntries = worldScan.allActivated.mapTo(HashSet()) { it.entry }
            val catalogContext by lazy {
                val local = variableStore?.localObject() ?: macroContext.localVariables ?: JsonObject(emptyMap())
                val global = variableStore?.globalObject() ?: macroContext.globalVariables ?: JsonObject(emptyMap())
                macroContext.copy(
                    localVariables = local,
                    globalVariables = global,
                    variableAccess = ReadOnlyCatalogMacroVariables(SnapshotMacroVariables(local, global)),
                )
            }
            request.worldBooks.flatMap { book ->
                book.entries.map { entry ->
                    val active = entry in activatedEntries
                    PromptTemplateWorldEntry(
                        id = entry.id,
                        content = if (active) expandedWorldContent.getValue(entry)
                            else expandWorldContent(entry.content, catalogContext),
                        raw = entry.raw,
                        bookId = book.id,
                        bookName = book.name,
                        comment = entry.comment,
                    ).also { if (active) promptTemplateWorldEntries.add(it) }
                }
            }
        }
        val systemPrompt = if (contextPreset != null) {
            PromptSystemBuilder.buildSystemPromptWithContextTemplate(
                expandedCharacter = expandedCharacter,
                contextPreset = contextPreset,
                macroContext = macroContext,
                worldScan = worldScan,
                request = request,
                macroEngine = macroEngine,
            )
        } else {
            PromptSystemBuilder.buildSystemPrompt(request, expandedCharacter, worldScan, macroContext, macroEngine)
        }

        // 6. Build prompt messages
        val visibleHistory = request.messages.filterNot { it.isHidden }
        val historyDepths = IntArray(visibleHistory.size)
        var depth = 0
        for (index in visibleHistory.indices.reversed()) {
            historyDepths[index] = depth
            val role = visibleHistory[index].role
            if (role != MessageRole.System && role != MessageRole.Tool) depth++
        }
        // Both projections must share one evaluation of side-effecting macros.
        val expandedHistory = visibleHistory.map { message ->
            val body = message.reasoningParts().body
            // script.js expands chat[0].mes before filtering coreChat, including
            // a user first floor. Later stored bodies are not fully expanded.
            if (message.id == request.messages.firstOrNull()?.id) {
                macroEngine.expand(body, macroContext)
            } else body
        }
        // Templates read saved chat floors, including the current input. Reuse
        // history expansions so side-effecting macros are not evaluated twice.
        val expandedHistoryByMessage = IdentityHashMap<ChatMessage, String>().apply {
            visibleHistory.forEachIndexed { index, message -> put(message, expandedHistory[index]) }
        }
        val macroSnapshot = request.macroMessages ?: request.messages
        val macroFloorIds = IdentityHashMap<ChatMessage, Int>().apply {
            macroSnapshot.forEachIndexed { index, message -> put(message, index) }
        }
        val chatSnippets = macroSnapshot.mapIndexed { index, message ->
            PromptTemplateChatMessage(
                id = index,
                isUser = message.role == MessageRole.User,
                isSystem = message.isHidden,
                name = message.name,
                content = expandedHistoryByMessage[message] ?: message.reasoningParts().body,
            )
        }
        val savedInputFloor = macroSnapshot.lastIndex.takeIf {
            request.macroMessages != null && !rawGeneration &&
                macroSnapshot.lastOrNull()?.let { message ->
                    message.role == MessageRole.User && !message.isHidden &&
                        message.reasoningParts().body == request.userInput
                } == true
        }
        val groupNames = PromptMacroContextBuilder.groupMemberNamesList(request.metadata)
        val newChatMarker = if (groupNames.size > 1) {
            request.preset.raw["new_group_chat_prompt"]?.jsonPrimitive?.contentOrNull
                ?: "[Start a new group chat. Group members: {{group}}]"
        } else {
            request.preset.raw["new_chat_prompt"]?.jsonPrimitive?.contentOrNull
                ?: "[Start a new Chat]"
        }
        val rawMessages = buildList {
            add(PromptMessage(role = MessageRole.System, content = systemPrompt, channel = CHANNEL_MAIN))
            if (newChatMarker.isNotBlank()) {
                add(
                    PromptMessage(
                        role = MessageRole.System,
                        content = macroEngine.expand(newChatMarker, macroContext),
                        channel = CHANNEL_MARKER,
                    ),
                )
            }
            visibleHistory.forEachIndexed { index, message ->
                val parts = message.reasoningParts()
                if (parts.body.isBlank() && parts.reasoning.isNotBlank()) return@forEachIndexed
                val expandedContent = expandedHistory[index]
                add(
                    PromptMessage(
                        role = when (message.role) {
                            MessageRole.Character -> MessageRole.Assistant
                            else -> message.role
                        },
                        name = message.name,
                        content = CharacterRegexApplier.applyForPrompt(
                            text = expandedContent,
                            role = message.role,
                            character = request.character,
                            userName = request.persona?.name ?: "User",
                            depth = historyDepths[index],
                            preset = request.preset,
                            includeNormal = !CharacterRegexApplier.isNormalProcessed(message),
                            macroExpander = { macroEngine.expand(it, macroContext) },
                            globalScripts = request.globalRegexScripts,
                        ),
                        channel = CHANNEL_CHAT,
                        chatMessageId = macroFloorIds[message],
                        attachments = message.attachments,
                    ),
                )
            }
            if (quietPrompt == null && !request.inputAlreadyInHistory) add(
                PromptMessage(
                    role = MessageRole.User,
                    name = request.persona?.name,
                    content = CharacterRegexApplier.applyForPrompt(
                        text = expandedUserInput,
                        role = MessageRole.User,
                        character = request.character,
                        userName = request.persona?.name ?: "User",
                        depth = 0,
                        preset = request.preset,
                        includeNormal = request.metadata["userInputNormalProcessed"]
                            ?.jsonPrimitive?.booleanOrNull != true,
                        macroExpander = { macroEngine.expand(it, macroContext) },
                        globalScripts = request.globalRegexScripts,
                    ),
                    channel = if (rawGeneration) "user_input" else CHANNEL_CHAT,
                    chatMessageId = savedInputFloor,
                    attachments = request.attachments,
                ),
            )
        }

        // 7. Handle preset prompt order and group chat ordering
        val preferCharPrompt = request.metadata["preferCharacterPrompt"]
            ?.jsonPrimitive?.booleanOrNull ?: true
        val preferCharJailbreak = request.metadata["preferCharacterJailbreak"]
            ?.jsonPrimitive?.booleanOrNull ?: true
        val presetOrder = PromptOrderProcessor.applyPresetPromptOrder(
            messages = rawMessages,
            preset = request.preset,
            context = macroContext,
            character = expandedCharacter,
            personaDescription = request.persona?.description.orEmpty(),
            worldScan = worldScan,
            preferCharPrompt = preferCharPrompt,
            preferCharJailbreak = preferCharJailbreak,
            macroEngine = macroEngine,
            rawGeneration = rawGeneration,
            overrides = request.metadata["tavernPromptOverrides"] as? JsonObject ?: JsonObject(emptyMap()),
        )
        val orderedMessages = PromptOrderProcessor.applyGroupChatOrdering(presetOrder.messages, request.metadata)

        // 8. Apply ST-Prompt-Template compatible EJS processing
        val templateMetadata = if (variableStore == null) request.metadata else {
            val liveLocal = variableStore.localObject()
            val liveGlobal = variableStore.globalObject()
            JsonObject(request.metadata.toMutableMap().apply {
                put("promptTemplateLocalVariables", liveLocal)
                put("promptTemplateGlobalVariables", liveGlobal)
                put("promptTemplateVariables", buildJsonObject {
                    liveGlobal.forEach { (key, value) -> put(key, value) }
                    liveLocal.forEach { (key, value) -> put(key, value) }
                })
            })
        }
        val templateRequest = PromptTemplateRequest(
            messages = orderedMessages,
            context = macroContext,
            metadata = templateMetadata,
            worldEntries = promptTemplateWorldEntries.orEmpty(),
            worldCatalog = promptTemplateWorldCatalog,
            currentWorldBookId = StDataStore.embeddedCharacterBookId(request.character.id),
            messageVariables = macroContext.messageVariables,
            chat = chatSnippets,
        )
        val promptTemplateResult = promptTemplateProcessor.process(templateRequest)
        val templatedMessages = promptTemplateResult.messages
        val templatedSystemPrompt = templatedMessages.firstOrNull()?.content ?: systemPrompt

        // 9. Apply token budget
        val extensionInjections = PromptInjectionProcessor.collectExtensionInjections(
            request.metadata,
            if (request.metadata["tavernWithDepthEntries"]?.jsonPrimitive?.booleanOrNull == false) emptyList() else worldScan.atDepth,
            macroContext,
            macroEngine,
        )
        val characterInjections = PromptInjectionProcessor.collectCharacterCardInjections(
            character = request.character,
            context = macroContext,
            preferCharJailbreak = preferCharJailbreak,
            includeJailbreak = !rawGeneration && !request.preset.hasJailbreakSlot(),
            macroEngine = macroEngine,
        )
        val anInjections = PromptInjectionProcessor.collectAuthorsNoteWorldInfo(worldScan)
        val memoryInjection = request.metadata["tellevMemoryContext"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?.let { listOf(ExtensionInjection(it, 0, 0, MessageRole.System, 0, key = "tellev-core-memory")) }
            ?: emptyList()
        val allInjectionsForBudget =
            presetOrder.absoluteInjections + extensionInjections + characterInjections + anInjections + memoryInjection
        val injectionTokens = PromptInjectionProcessor.injectionTokenCost(allInjectionsForBudget)
        val quietTokens = quietPrompt?.let { TokenBudget.estimateTokens(it) + 4 } ?: 0
        val budgetedRaw = TokenBudget.fitToBudget(
            systemPrompt = if (rawGeneration) "" else templatedSystemPrompt,
            worldInfo = emptyList(),
            characterDescription = "",
            messages = if (rawGeneration) templatedMessages else templatedMessages.drop(1),
            budget = (maxContextTokens - (maxCompletionTokens ?: 0) - injectionTokens - quietTokens)
                .coerceAtLeast(0),
        )
        val budgetedMessages = if (rawGeneration) budgetedRaw.drop(1) else if (budgetedRaw.isEmpty()) budgetedRaw else {
            listOf(budgetedRaw.first().copy(channel = templatedMessages.firstOrNull()?.channel)) + budgetedRaw.drop(1)
        }

        // 9.5. Splice in extension-injected prompts and character-card injections.
        // 连续历史（微信预设模式的「历史保持连续」）：IN_CHAT 注入整体挪到历史之前，
        // 聊天历史保持一整块；正文不写这个 metadata key，走默认的逐深度散插。
        val continuousHistory = request.metadata["continuousChatHistory"]?.jsonPrimitive?.booleanOrNull == true
        val withInjections = PromptInjectionProcessor.applyExtensionInjections(budgetedMessages, allInjectionsForBudget, continuousHistory)
        val withControlPrompt = if (quietPrompt == null) withInjections else
            withInjections + PromptMessage(MessageRole.System, content = quietPrompt)

        // 10. Check for instruct mode
        val instructPresetObj = request.metadata["instructPreset"] as? JsonObject
        val instructPreset = instructPresetObj?.let { InstructMode.loadPreset(it) }

        val namesApplied = (if (instructPreset != null) {
            val instructText = InstructMode.applyInstruct(
                messages = withControlPrompt,
                preset = instructPreset,
                macroEngine = macroEngine,
                macroContext = macroContext,
            )
            listOf(PromptMessage(role = MessageRole.User, content = instructText))
        } else {
            PromptPostProcessor.applyNamesBehavior(withControlPrompt, request.metadata, request.preset)
        }).filter { it.content.isNotBlank() || it.attachments.isNotEmpty() || it.wireFields != null }

        val squashed = if (request.preset.raw["squash_system_messages"]
                ?.jsonPrimitive?.booleanOrNull == true
        ) PromptPostProcessor.squashAdjacentSystemMessages(namesApplied) else namesApplied

        val assistantPrefill = if (quietPrompt != null) "" else request.preset.raw["assistant_prefill"]
            ?.jsonPrimitive?.contentOrNull.orEmpty()
            .let { macroEngine.expand(it, macroContext) }
        val finalMessages = if (assistantPrefill.isBlank() || instructPreset != null) squashed
            else squashed + PromptMessage(MessageRole.Assistant, content = assistantPrefill)

        // 11. Build stop sequences
        val stopSequences = PromptPostProcessor.buildStopSequences(request.preset.stop, instructPreset, contextPreset)

        // 12. Estimate token count for diagnostics
        val estimatedTokens = TokenBudget.estimateTotalTokens(finalMessages)

        return PromptBuildResult(
            messages = finalMessages,
            stop = stopSequences,
            maxTokens = maxCompletionTokens,
            providerType = request.providerType,
            diagnostics = PromptDiagnostics(
                activatedWorldEntryIds = worldScan.allActivated.map { it.entry.id },
                estimatedTokenCount = estimatedTokens,
                warnings = PromptPostProcessor.compatibilityWarnings(request) + promptTemplateResult.warnings,
            ),
            promptTemplateVariableUpdates = promptTemplateResult.variableUpdates,
            // Scripts inject after this build (CHAT_COMPLETION_PROMPT_READY);
            // their EJS is rendered once the payload is final, like ST.
            templateFinalizer = if (promptTemplateProcessor.isGenerateActive) PromptTemplateFinalizer { final ->
                promptTemplateProcessor.renderAfterScripts(final, templateRequest, promptTemplateResult.variableUpdates)
            } else null,
        )
    }
}

/** Prompt injections marked for scanning contribute keys but are not necessarily sent (position NONE). */
internal fun extensionInjectionScanText(metadata: JsonObject): List<String> =
    PromptInjectionProcessor.extensionInjectionScanText(metadata)
