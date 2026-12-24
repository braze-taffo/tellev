package app.tellev.core.plugin.builtin

import app.tellev.core.plugin.BuiltinNativePlugin
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginManifest
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.ServiceDeclaration
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import app.tellev.feature.creation.CreationTransport
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/** The authoring surface and the per-round text service can be replaced independently. */
class CreationPlugin(
    secrets: SecretStore,
    providers: ProviderRegistry,
) : BuiltinNativePlugin {
    private val transport = CreationTransport(secrets, providers)

    override val manifest = PluginManifest(
        id = ID,
        name = "AI 制卡与世界书创作",
        version = "1.0.0",
        author = "Tellev Team",
        description = "角色卡与世界书草稿、创作工具及分段提取，使用独立创作参数。",
        official = true,
        category = "feature",
        provides = listOf(Services.CREATION_UI, Services.CREATION_GENERATE),
        serviceSpecs = listOf(
            ServiceDeclaration(Services.CREATION_UI, description = "创作首页与编辑器"),
            ServiceDeclaration(Services.CREATION_GENERATE, streaming = true, description = "逐轮生成创作内容"),
        ),
        optional = listOf(Services.LLM_GENERATE, Services.CREATION_GENERATE),
        permissions = listOf(
            PluginPermission.UI_REGISTER, PluginPermission.SERVICE_CALL, PluginPermission.LLM_INVOKE,
            PluginPermission.NETWORK, PluginPermission.STORAGE, PluginPermission.FILES,
            PluginPermission.CREATION_READ, PluginPermission.CREATION_WRITE,
            PluginPermission.CHARACTER_READ, PluginPermission.CHARACTER_WRITE,
            PluginPermission.WORLDBOOK_READ, PluginPermission.WORLDBOOK_WRITE,
        ),
    )

    override suspend fun activate(hub: PluginHub) {
        hub.provideService(ID, Services.CREATION_UI, "创作首页与编辑器") { _, _ ->
            buildJsonObject {
                put("pluginId", ID)
                put("mode", "compose")
            }
        }
        hub.provideStreamService(ID, Services.CREATION_GENERATE, "逐轮生成创作内容") { ctx, params ->
            flow {
                val input = params["messages"] as? JsonArray
                val temperature = (params["temperature"] as? JsonPrimitive)?.doubleOrNull ?: 0.7
                if (input.isNullOrEmpty() || !temperature.isFinite()) {
                    throw PluginException("INVALID_PARAMS", Services.CREATION_GENERATE)
                }
                // Never forward request-supplied paths, provider overrides, arbitrary tools or wire fields.
                val messages = input.map { entry ->
                    val fields = entry as? JsonObject ?: throw PluginException("INVALID_PARAMS", "messages")
                    val role = (fields["role"] as? JsonPrimitive)?.contentOrNull ?: "user"
                    val text = (fields["content"] as? JsonPrimitive)?.contentOrNull
                        ?: throw PluginException("INVALID_PARAMS", "content")
                    PromptMessage(role = PluginAwarePromptEngine.wireToRole(role), content = text)
                }
                hub.permissionStore.requirePermission(ID, PluginPermission.NETWORK)
                hub.permissionStore.requirePermission(ID, PluginPermission.LLM_INVOKE)
                hub.permissionStore.requirePermission(ID, PluginPermission.SERVICE_CALL)
                withCreationLifetime(hub, ctx.callerPluginId, nativeUi = false, callerChain = ctx.callerChain) {
                    emitAll(transport.stream(messages, temperature, hub, ctx))
                }
            }
        }
    }

    companion object {
        const val ID = "tellev.creation"
    }
}

/**
 * A multi-round authoring turn also owns time spent waiting for a user answer or between chunks.
 * Cancel the entire turn on replacement, not just the currently active network call.
 */
internal suspend fun <T> withCreationLifetime(
    hub: PluginHub,
    caller: String,
    nativeUi: Boolean,
    callerChain: List<String> = emptyList(),
    block: suspend () -> T,
): T = coroutineScope {
    val owner = currentCoroutineContext().job
    val id = CreationPlugin.ID
    val generator = hub.resolveProviderId(Services.CREATION_GENERATE, caller, requireStreaming = true)
    val model = hub.binding(Services.LLM_GENERATE, id)
    val profile = hub.profileStore.activeProfile().id
    val participants = (callerChain + caller).distinct()
    fun stillActive(): Boolean {
        val current = hub.profileStore.activeProfile()
        if (current.id != profile) return false
        val permissions = hub.permissionStore
        if (nativeUi) {
            if (caller == id && hub.resolveProviderId(Services.CREATION_UI) != id) return false
            if (participants.any { !hub.isPluginEnabled(it) ||
                    !permissions.isGranted(it, PluginPermission.UI_REGISTER) ||
                    !permissions.isGranted(it, PluginPermission.CREATION_READ) ||
                    !permissions.isGranted(it, PluginPermission.CREATION_WRITE)
                }) return false
        }
        if (hub.resolveProviderId(Services.CREATION_GENERATE, caller, true) != generator) return false
        if (hub.binding(Services.LLM_GENERATE, id) != model) return false
        if (!nativeUi && generator != id) return false
        return participants.all {
            permissions.isGranted(it, PluginPermission.LLM_INVOKE) &&
                permissions.isGranted(it, PluginPermission.SERVICE_CALL)
        } &&
            (generator != id || (permissions.isGranted(id, PluginPermission.NETWORK) &&
                permissions.isGranted(id, PluginPermission.LLM_INVOKE) &&
                permissions.isGranted(id, PluginPermission.SERVICE_CALL)))
    }
    if (!stillActive()) throw PluginException("UNAVAILABLE", Services.CREATION_GENERATE)
    val registration = hub.scopeFor(if (nativeUi) caller else id).coroutineScope.coroutineContext.job.invokeOnCompletion { owner.cancel() }
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        combine(hub.profileStore.state, hub.permissionStore.state, hub.servicesSnapshot) { _, _, _ -> stillActive() }
            .first { !it }
        owner.cancel()
    }
    try {
        currentCoroutineContext().ensureActive()
        block()
    } finally {
        registration.dispose()
        watcher.cancel()
    }
}
