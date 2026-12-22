package app.tellev.feature.creation

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.GenerationPreset
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginStreamChunk
import app.tellev.core.plugin.builtin.CreationPlugin
import app.tellev.core.plugin.builtin.PluginAwareLlmBridge
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.OpenAiCompatibleAdapter
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.provider.ProviderDefaults
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.presetCategoryForProvider
import app.tellev.core.provider.supportsChatGeneration
import app.tellev.core.security.SecretStore
import app.tellev.feature.creation.CreationEngine.Companion.MAX_OUTPUT_TOKENS
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Protocol

/** The official creation provider owns the authoring preset, tool schema and isolated HTTP client. */
internal class CreationTransport(
    private val secrets: SecretStore,
    private val providers: ProviderRegistry,
) {
    // Keep the creation agent's transport separate from chat. Some compatible
    // relays close an HTTP/2 connection before sending its initial SETTINGS
    // frame; using HTTP/1.1 here avoids a second, potentially billable POST.
    private val compatibleCreationAdapter by lazy {
        OpenAiCompatibleAdapter(client = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            // The model may take minutes to answer, but opening a TCP socket should not.
            // A shorter connect limit lets OkHttp try another resolved address sooner.
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.MINUTES)
            .readTimeout(5, TimeUnit.MINUTES)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            // 创作请求与聊天走不同 client，同样纳入 provider 调用日志。
            .addInterceptor(app.tellev.core.provider.ProviderCallLog.interceptor)
            .build())
    }

    fun stream(
        messages: List<PromptMessage>,
        temperature: Double,
        hub: PluginHub? = null,
        upstream: PluginCallContext? = null,
    ): Flow<PluginStreamChunk> = flow {
        val selectedId = secrets.readSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID)
            ?: ProviderCatalog.OPENAI_COMPATIBLE
        val adapterId = ProviderConfigPersistence.adapterIdFor(selectedId)
        val selectedAdapter = providers.find(adapterId)
            ?.takeIf { it.supportsChatGeneration }
        val adapter = if (adapterId == ProviderCatalog.OPENAI_COMPATIBLE &&
            selectedAdapter is OpenAiCompatibleAdapter
        ) compatibleCreationAdapter else selectedAdapter
        val config = ProviderConfigPersistence.loadProviderConfig(secrets, selectedId)
        val route = PluginAwareLlmBridge.route(hub, config, CreationPlugin.ID)
        val label = if (route.usesHub) route.binding else {
            if (adapter == null) error(UiStrings.get(S.creng_error_provider_not_supported))
            "${adapter.displayName} · ${config.model?.takeIf(String::isNotBlank) ?: UiStrings.get(S.creng_default_model_label)}"
        }
        // Provider labels can contain user-defined values. Only the native screen needs this hint.
        if (upstream == null || upstream.callerPluginId == CreationPlugin.ID) {
            emit(PluginStreamChunk("meta", data = buildJsonObject { put("providerLabel", label) }))
        }
        // This preset is owned by the creation agent. User chat presets and the
        // chat prompt engine must never alter authoring instructions or sampling.
        val agentPreset = GenerationPreset(
            id = "ai-creation-agent",
            name = "AI 协作创作",
            providerType = config.providerType,
            category = presetCategoryForProvider(config.providerType),
            temperature = temperature,
            maxContextTokens = 1_000_000,
            maxCompletionTokens = MAX_OUTPUT_TOKENS,
        )
        val prompt = PromptBuildResult(
            // Defensive copy: the loop keeps mutating its history list; a request
            // must not alias it or later rounds rewrite earlier requests.
            messages = messages.toList(),
            stop = emptyList(),
            maxTokens = MAX_OUTPUT_TOKENS,
            providerType = config.providerType,
            diagnostics = PromptDiagnostics(emptyList()),
        )
        val request = GenerateRequest(
            prompt = prompt, preset = agentPreset, stream = true,
            metadata = buildJsonObject {
                put("creation_agent", true)
                put("require_stream_terminator", true)
                put("tools", creationNativeTools())
                put("tool_choice", "auto")
            },
        )
        var retriedConnect = false
        var receivedDelta = false
        do {
            var retry = false
            val chunks = PluginAwareLlmBridge.dispatch(hub, config, request, upstream?.sessionId, route, upstream)
                ?: requireNotNull(adapter).streamGenerate(config, request)
            chunks.collect { chunk ->
                when (chunk) {
                    is GenerateChunk.Delta -> {
                        if (chunk.text.isNotEmpty() || chunk.reasoning.isNotEmpty()) {
                            receivedDelta = true
                            emit(PluginStreamChunk("delta", chunk.text, data = buildJsonObject {
                                if (chunk.reasoning.isNotEmpty()) put("reasoning", chunk.reasoning)
                            }))
                        }
                    }
                    is GenerateChunk.Completed -> emit(PluginStreamChunk("done", chunk.text, done = true, data = buildJsonObject {
                        chunk.finishReason?.let { put("finishReason", it) }
                        chunk.toolCalls?.let { put("toolCalls", it) }
                        if (chunk.reasoning.isNotEmpty()) put("reasoning", chunk.reasoning)
                    }))
                    is GenerateChunk.Failed -> {
                        if (!route.usesHub && adapter === compatibleCreationAdapter &&
                            shouldRetryCreationConnect(chunk.error, receivedDelta, retriedConnect)
                        ) {
                            retry = true
                            emit(PluginStreamChunk("retry"))
                        } else {
                            val local = upstream == null || upstream.callerPluginId == CreationPlugin.ID
                            emit(PluginStreamChunk("error", error = if (local) chunk.error.message.take(300) else chunk.error.code,
                                done = true, data = buildJsonObject {
                                    put("code", chunk.error.code)
                                    chunk.error.causeType?.let { put("causeType", it) }
                                }))
                        }
                    }
                }
            }
            retriedConnect = retriedConnect || retry
        } while (retry)
    }
}
