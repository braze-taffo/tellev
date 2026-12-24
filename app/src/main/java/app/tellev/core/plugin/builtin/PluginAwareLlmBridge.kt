package app.tellev.core.plugin.builtin

import app.tellev.core.model.TellevError
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.capabilities.withOfferedImages
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.ProviderConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.transformWhile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Freeze the target before completion scripts run. A stale binding may fail but never redirects. */
object PluginAwareLlmBridge {
    private const val SERVICE = PluginPlatformConstants.Services.LLM_GENERATE

    internal data class Route(
        val consumer: String,
        val selected: String,
        val binding: String?,
    ) {
        val usesHub get() = binding != null && binding != selected
    }

    internal fun route(
        hub: PluginHub?,
        config: ProviderConfig,
        consumer: String = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
    ) = Route(consumer, "tellev.provider.${config.providerType}", hub?.binding(SERVICE, consumer))

    fun willRouteViaPluginHub(
        hub: PluginHub?,
        config: ProviderConfig,
        consumerPluginId: String = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
    ) = route(hub, config, consumerPluginId).usesHub

    fun maybeStreamViaPluginHub(
        hub: PluginHub?,
        config: ProviderConfig,
        request: GenerateRequest,
        sessionId: String?,
        consumerPluginId: String = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
    ): Flow<GenerateChunk>? = dispatch(hub, config, request, sessionId, route(hub, config, consumerPluginId))

    internal fun dispatch(
        hub: PluginHub?,
        config: ProviderConfig,
        request: GenerateRequest,
        sessionId: String?,
        route: Route,
        upstream: PluginCallContext? = null,
    ): Flow<GenerateChunk>? {
        if (hub == null) return null
        val consumerPluginId = route.consumer
        fun ensureCurrent() {
            if (hub.binding(SERVICE, consumerPluginId) != route.binding ||
                route.selected != "tellev.provider.${config.providerType}"
            ) throw app.tellev.core.plugin.PluginServiceNotFoundException(SERVICE, consumerPluginId)
        }
        ensureCurrent()
        val target = route.binding ?: route.selected
        if (hub.nativeCheck(target) &&
            (request.attachments.isNotEmpty() || request.prompt.messages.any { it.attachments.isNotEmpty() })
        ) {
            hub.permissionStore.requireCallChainPermission(consumerPluginId, upstream?.callerChain.orEmpty(), PluginPermission.MEDIA)
            hub.permissionStore.requirePermission(target, PluginPermission.MEDIA)
        }
        if (!route.usesHub) {
            hub.requireNativeRoute(consumerPluginId, SERVICE, route.selected, upstream?.callerChain.orEmpty())
            return null
        }
        val providerId = requireNotNull(route.binding)
        fun params(handles: Map<String, String>) = buildJsonObject {
            put("model", config.model ?: "")
            put("providerType", config.providerType)
            put("stream", request.stream)
            put("messages", PluginAwarePromptEngine.serializePromptMessages(request.prompt.messages, handles = handles))
            request.prompt.tailPrompt?.let { put("tailPrompt", it) }
            put("temperature", request.preset.temperature)
            if (consumerPluginId == CreationPlugin.ID) {
                // The creation tool schema is fixed by the host. Never forward arbitrary metadata.
                request.metadata["tools"]?.let { put("tools", it) }
                request.metadata["tool_choice"]?.let { put("tool_choice", it) }
            }
            // Expose generation settings, not imported raw presets, scripts, secrets or private metadata.
            val sampling = request.preset.copy(
                raw = buildJsonObject {}, extensions = buildJsonObject {}, prompts = emptyList(), promptsUnused = emptyList(),
            )
            put("preset", Json.encodeToJsonElement(sampling))
            put("stop", JsonArray((request.preset.stop + request.prompt.stop).distinct().map(::JsonPrimitive)))
            request.prompt.maxTokens?.let { put("maxTokens", it) }
            if (request.attachments.isNotEmpty()) {
                put("attachments", PluginAwarePromptEngine.serializeAttachments(request.attachments, handles))
            }
        }

        return flow<GenerateChunk> {
            val text = StringBuilder()
            val reasoning = StringBuilder()
            var terminal = false
            ensureCurrent()
            val files = request.prompt.messages.flatMap { it.attachments } + request.attachments
            hub.withOfferedImages(consumerPluginId, providerId, upstream?.callerChain.orEmpty(), files) { handles ->
                hub.stream(
                    callerPluginId = consumerPluginId,
                    serviceName = SERVICE,
                    params = params(handles),
                    sessionId = sessionId,
                    explicitProviderPluginId = providerId,
                    generationRequest = request,
                    callerChain = upstream?.callerChain.orEmpty(),
                    callChain = upstream?.callChain.orEmpty(),
                    timeoutMs = upstream?.timeoutMs ?: 120_000L,
                ).transformWhile { chunk ->
                    emit(chunk)
                    !chunk.done && chunk.type != "done" && chunk.type != "error"
                }.collect { chunk ->
                    if (chunk.type == "error") {
                        terminal = true
                        emit(GenerateChunk.Failed(TellevError("PLUGIN_PROVIDER_ERROR", chunk.error ?: providerId)))
                        return@collect
                    }
                    if (chunk.type == "reasoning") {
                        reasoning.append(chunk.text)
                        emit(GenerateChunk.Delta(text = "", reasoning = chunk.text))
                    } else if (chunk.type == "delta" && chunk.text.isNotEmpty()) {
                        text.append(chunk.text)
                        emit(GenerateChunk.Delta(text = chunk.text))
                    }
                    if (chunk.done || chunk.type == "done") {
                        terminal = true
                        emit(GenerateChunk.Completed(
                            text = if (chunk.type == "done" && chunk.text.isNotEmpty()) chunk.text else text.toString(),
                            finishReason = (chunk.data["finishReason"] as? JsonPrimitive)?.contentOrNull ?: "stop",
                            reasoning = (chunk.data["reasoning"] as? JsonPrimitive)?.contentOrNull ?: reasoning.toString(),
                            usage = chunk.data["usage"] as? JsonObject,
                            toolCalls = chunk.data["toolCalls"] as? JsonArray,
                        ))
                    }
                }
                if (!terminal) emit(GenerateChunk.Failed(TellevError("PLUGIN_INCOMPLETE_STREAM", providerId)))
            }
        }.catch { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            emit(GenerateChunk.Failed(TellevError("PLUGIN_PROVIDER_ERROR", error.message ?: providerId)))
        }
    }
}
