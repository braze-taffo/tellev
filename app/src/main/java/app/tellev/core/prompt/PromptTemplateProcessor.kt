package app.tellev.core.prompt

import app.tellev.core.extension.EjsTemplateSettings
import app.tellev.core.model.MessageRole
import kotlinx.serialization.json.JsonObject

interface PromptTemplateProcessor {
    val isGenerateActive: Boolean get() = true
    fun process(request: PromptTemplateRequest): PromptTemplateResult
    fun systemPromptContentFor(entry: PromptTemplateWorldEntry): String = entry.content

    /**
     * Second EJS pass over the payload scripts finalised. ST renders the final
     * completion payload once at CHAT_COMPLETION_SETTINGS_READY — after 酒馆助手
     * scripts inject — while tellev renders before the script stage because the
     * token budget needs the output. Default: no-op.
     */
    fun renderAfterScripts(messages: List<PromptMessage>, request: PromptTemplateRequest, priorUpdates: PromptTemplateVariableUpdates): PromptTemplateResult =
        PromptTemplateResult(messages)

    /**
     * ST-Prompt-Template's render_permanent (handler.ts handleMessageRender with
     * raw_message_evaluation_enabled): a message's own `<% %>` is evaluated once
     * when the floor is created and the result replaces the stored text. Default: untouched.
     */
    fun renderMessage(template: String, request: PromptTemplateRequest, messageContext: PromptTemplateMessageContext): MessageTemplateResult =
        MessageTemplateResult(template)
}

/** Outcome of rendering one message's own template. */
data class MessageTemplateResult(
    val content: String,
    val variableUpdates: PromptTemplateVariableUpdates = PromptTemplateVariableUpdates(),
)

/**
 * Carried on the built prompt so the script stage can run
 * [PromptTemplateProcessor.renderAfterScripts]. A capability handle rather than
 * content: every instance compares equal, so two builds of the same prompt keep
 * producing equal [PromptBuildResult]s (a lambda member would not).
 */
class PromptTemplateFinalizer(private val renderFn: (List<PromptMessage>) -> PromptTemplateResult) {
    fun render(messages: List<PromptMessage>): PromptTemplateResult = renderFn(messages)
    override fun equals(other: Any?): Boolean = other is PromptTemplateFinalizer
    override fun hashCode(): Int = PromptTemplateFinalizer::class.java.name.hashCode()
}

/**
 * Bridge to the production EJS renderer running on the template WebView.
 *
 * [evaluate] mirrors ST-Prompt-Template's `evalTemplate`; the two lifecycle
 * hooks give [DefaultPromptTemplateProcessor] the per-generation controls ST
 * performs in handler.ts — sticky-injection decay (handler.ts:403) and outlet
 * placeholder resolution (handler.ts:382).
 */
interface PromptTemplateJsBridge {
    fun evaluate(request: JsonObject): JsonObject

    /** Decrement sticky counters on injected prompts; called once per prompt build. */
    fun deactivateInjectedPrompts() {}

    /**
     * Resolve `{{outletPromptsInjected:key}}` placeholders in content that did
     * not go through EJS rendering; rendered content is already resolved.
     */
    fun replaceOutletPlaceholders(content: String): String = content
}

class DefaultPromptTemplateProcessor(
    @Volatile var ejsSettings: EjsTemplateSettings = EjsTemplateSettings.DEFAULT,
    private val javascriptEvaluator: PromptTemplateJsBridge? = null,
    internal val pluginEnabled: () -> Boolean = { true },
) : PromptTemplateProcessor {

    override val isGenerateActive: Boolean
        get() = ejsSettings.let { it.enabled && it.generateEnabled } && pluginEnabled()

    override fun process(request: PromptTemplateRequest): PromptTemplateResult {
        if (!isGenerateActive) {
            return PromptTemplateResult(messages = request.messages)
        }

        // ST decays sticky injections once per generation (handler.ts:403).
        // Decaying at the start of each build keeps the same observable
        // lifetime: entries registered during this build stay available for
        // this build's outlet collection, then expire per their sticky count.
        if (javascriptEvaluator != null) {
            javascriptEvaluator.deactivateInjectedPrompts()
        } else {
            PromptInjectedRegistry.deactivate()
        }

        val entryParses = request.worldEntries.map { PromptTemplateParser.parseWorldEntry(it) }

        // When generate_loader_enabled is off, skip [GENERATE:BEFORE] /
        // @INJECT instruction blocks from world entries.  The entry text
        // is still included as plain content (normalText) but no
        // instruction-driven message injection happens.
        val activeBlocks = if (ejsSettings.generateLoaderEnabled) {
            entryParses.flatMap { it.blocks }
        } else {
            emptyList()
        }

        // Fast path for content without EJS, outlet placeholders, or
        // instruction markers. Marker-bearing requests route to the full path
        // so the end-of-build scan below resolves them (ST handler.ts:380).
        if (!request.messages.any { it.content.contains("<%") || it.content.contains(OUTLET_MARKER) || PromptTemplateParser.hasInstructionMarker(it.content) } &&
            activeBlocks.isEmpty()
        ) {
            return PromptTemplateResult(messages = request.messages)
        }

        val state = buildState(request)

        val injectedMessages = PromptTemplateInstructionApplier.applyInstructionBlocks(
            request.messages.map { message -> message.copy(content = PromptTemplateParser.stripInstructionBlocks(message.content)) },
            activeBlocks,
            state,
        )

        // When render_enabled is off, skip EJS rendering (<%= ... %>) on
        // message content.  Instruction blocks are still applied above
        // because they are part of the generate phase, not the render phase.
        val rendered = if (ejsSettings.renderEnabled) {
            // Side-effect isolation: ST renders each historical floor once at
            // creation (is_ejs_processed guard, handler.ts:443-446), so its
            // setvar/incvar apply exactly once. Tellev must re-render floors
            // every build for fresh output — without isolation a `<% incvar %>`
            // in any history message would accumulate on every generation.
            // Only the system prompt (the worldbook generate phase, where the
            // current turn's message has not been rendered yet) and the last
            // chat message (the current turn) persist writes.
            val lastChatIndex = injectedMessages.indexOfLast { it.channel != CHANNEL_MARKER }
            // ST renders each chat floor with per-floor fields in scope
            // (message_id/is_user/is_system/name/is_last, handler.ts:43) and
            // leaves them unset for the system prompt's generate-before pass.
            var chatFloor = -1
            injectedMessages.mapIndexed { index, message ->
                val persistent = index == 0 || index == lastChatIndex
                val messageContext = if (message.channel == CHANNEL_CHAT && message.role != MessageRole.System) {
                    chatFloor++
                    PromptTemplateMessageContext(
                        messageId = message.chatMessageId ?: chatFloor,
                        isLast = index == lastChatIndex,
                        isUser = message.role == MessageRole.User,
                        isSystem = false,
                        name = message.name,
                    )
                } else {
                    null
                }
                val content = if (persistent) {
                    PromptTemplateExpressionEvaluator.renderTemplate(message.content, state, javascriptEvaluator, messageContext = messageContext)
                } else {
                    val isolatedState = state.isolatedSnapshot()
                    val isolatedContent = PromptInjectedRegistry.withIsolatedSnapshot {
                        val rendered = PromptTemplateExpressionEvaluator.renderTemplate(
                            message.content, isolatedState, javascriptEvaluator, isolated = true,
                            messageContext = messageContext,
                        )
                        // A floor that injects AND collects within itself must
                        // still see its own content: resolve its placeholders
                        // inside the snapshot scope, before the rollback.
                        PromptTemplateOutlet.apply(rendered)
                    }
                    state.warnings.addAll(isolatedState.warnings)
                    isolatedContent
                }
                message.copy(content = content)
            }
        } else {
            injectedMessages
        }

        return PromptTemplateResult(
            messages = resolveOutletPlaceholders(rendered),
            warnings = state.warnings.toList(),
            variableUpdates = variableUpdates(state),
        )
    }

    /**
     * Renders the EJS that 酒馆助手 scripts inject after the first pass (预设
     *助手-style SPreset injections, compressed history carrying world-entry
     * templates). Messages already rendered carry no `<%` and come back
     * untouched, so instruction blocks and sticky-injection decay — already
     * applied by [process] — are deliberately not repeated here. Writes persist
     * like ST's single pass over the final payload would.
     */
    override fun renderAfterScripts(messages: List<PromptMessage>, request: PromptTemplateRequest, priorUpdates: PromptTemplateVariableUpdates): PromptTemplateResult {
        if (!isGenerateActive || !ejsSettings.renderEnabled) return PromptTemplateResult(messages)
        if (messages.none { it.content.contains("<%") || it.content.contains(OUTLET_MARKER) }) return PromptTemplateResult(messages)
        val state = buildState(request, priorUpdates)
        val rendered = messages.map { message ->
            if (!message.content.contains("<%")) message
            else message.copy(content = PromptTemplateExpressionEvaluator.renderTemplate(message.content, state, javascriptEvaluator))
        }
        return PromptTemplateResult(
            messages = resolveOutletPlaceholders(rendered),
            warnings = state.warnings.toList(),
            variableUpdates = variableUpdates(state),
        )
    }

    /**
     * render_permanent: gated by render_enabled (handler.ts returns early) and
     * raw_message_evaluation_enabled. Text without `<%` is returned untouched so
     * the common path stays free; writes are reported like ST's render pass.
     */
    override fun renderMessage(template: String, request: PromptTemplateRequest, messageContext: PromptTemplateMessageContext): MessageTemplateResult {
        if (!isGenerateActive || !ejsSettings.renderEnabled || !ejsSettings.rawMessageEvaluationEnabled || !template.contains("<%")) {
            return MessageTemplateResult(template)
        }
        val state = buildState(request)
        val content = PromptTemplateExpressionEvaluator.renderTemplate(template, state, javascriptEvaluator, messageContext = messageContext)
        return MessageTemplateResult(content, variableUpdates(state))
    }

    /** The initial variable scopes, with an earlier pass's absolute results layered on top. */
    private fun buildState(request: PromptTemplateRequest, prior: PromptTemplateVariableUpdates = PromptTemplateVariableUpdates()): TemplateState {
        val scopes = PromptTemplateExpressionEvaluator.extractVariableScopes(request.metadata)
        fun overlay(base: Map<String, Any?>, update: JsonObject?): Map<String, Any?> =
            if (update == null) base else base + update.mapValues { PromptTemplateExpressionEvaluator.toKotlinValue(it.value) }
        val local = overlay(scopes.local, prior.local)
        val global = overlay(scopes.global, prior.global)
        val message = PromptTemplateExpressionEvaluator.messageVariableMap(prior.message ?: request.messageVariables)
        // ST-Prompt-Template's getters use the saved chat (ejs.ts), not the
        // filtered core macro view. Its user getter also includes hidden users.
        val templateContext = if (request.chat.isEmpty()) {
            request.context.copy(lastMessageId = request.context.lastMessageId.ifEmpty { "-1" })
        } else {
            val user = request.chat.lastOrNull { it.isUser }
            val character = request.chat.lastOrNull { !it.isUser && !it.isSystem }
            request.context.copy(
                lastUserMessage = user?.content.orEmpty(), lastUserMessageId = user?.id ?: -1,
                lastCharMessage = character?.content.orEmpty(), lastCharMessageId = character?.id ?: -1,
                lastMessageId = request.chat.last().id.toString(),
            )
        }
        return TemplateState(
            context = templateContext,
            localVariables = PromptTemplateExpressionEvaluator.deepCopyMap(local),
            globalVariables = PromptTemplateExpressionEvaluator.deepCopyMap(global),
            messageVariables = PromptTemplateExpressionEvaluator.deepCopyMap(message),
            initialLocalVariables = PromptTemplateExpressionEvaluator.deepCopyMap(local),
            initialGlobalVariables = PromptTemplateExpressionEvaluator.deepCopyMap(global),
            initialMessageVariables = message,
            worldCatalog = request.worldCatalog.ifEmpty { request.worldEntries },
            currentWorldBookId = request.currentWorldBookId,
            chatMessages = request.chat,
        ).also(PromptTemplateExpressionEvaluator::refreshMergedVariables)
    }

    /** Absolute snapshots of the scopes a pass mutated; null means untouched. */
    private fun variableUpdates(state: TemplateState) = PromptTemplateVariableUpdates(
        local = state.localVariables
            .takeIf { it != state.initialLocalVariables }
            ?.let(PromptTemplateExpressionEvaluator::toJsonObject),
        global = state.globalVariables
            .takeIf { it != state.initialGlobalVariables }
            ?.let(PromptTemplateExpressionEvaluator::toJsonObject),
        message = state.messageVariables
            .takeIf { it != state.initialMessageVariables }
            ?.let(PromptTemplateExpressionEvaluator::toJsonObject),
    )

    /**
     * ST resolves {{outletPromptsInjected:key}} across message content after
     * the whole generate pass (handler.ts:382) — entries injected by the
     * worldbook entries rendered inside the system prompt must be visible to
     * placeholders sitting in plain messages that never went through EJS.
     */
    private fun resolveOutletPlaceholders(messages: List<PromptMessage>): List<PromptMessage> {
        if (messages.none { it.content.contains(OUTLET_MARKER) }) return messages
        return messages.map { message ->
            if (message.content.contains(OUTLET_MARKER)) {
                message.copy(
                    content = if (javascriptEvaluator != null) {
                        javascriptEvaluator.replaceOutletPlaceholders(message.content)
                    } else {
                        PromptTemplateOutlet.apply(message.content)
                    },
                )
            } else {
                message
            }
        }
    }

    override fun systemPromptContentFor(entry: PromptTemplateWorldEntry): String =
        if (!pluginEnabled() || !ejsSettings.enabled || !ejsSettings.generateLoaderEnabled) {
            // When disabled, return the raw content unchanged so world
            // book entries are still included as plain text.
            entry.content
        } else {
            PromptTemplateParser.parseWorldEntry(entry).normalText.trim()
        }
}

private const val OUTLET_MARKER = "{{outletPromptsInjected:"
