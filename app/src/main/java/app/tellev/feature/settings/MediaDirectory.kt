package app.tellev.feature.settings

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.comfyAuthHeaders
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services.MEDIA_CONNECT
import app.tellev.core.provider.*
import app.tellev.core.security.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

private const val LIST = "comfy.lists"
private const val TEST = "novelai.test"
private val categories = setOf("checkpoints", "samplers", "schedulers", "loras", "upscaleModels")

/** Only the selected native adapter can receive an unsaved endpoint, token or header. */
private class LocalConnection(val actor: String, val config: ProviderConfig) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LocalConnection>
    var status: ProviderStatus? = null
    var lists: ComfyConnectionLists? = null
}

internal class MediaDirectory(
    private val hub: PluginHub? = null,
    private val actor: String = SettingsPlugin.ID,
    private val chain: List<String> = emptyList(),
    private val upstream: PluginCallContext? = null,
) {
    private fun invalid(): Nothing = throw PluginException("INVALID_RESULT", MEDIA_CONNECT)

    private suspend fun query(action: String, config: ProviderConfig, timeoutMs: Long): Pair<LocalConnection?, JsonObject> {
        val active = checkNotNull(hub)
        val id = active.resolveProviderId(MEDIA_CONNECT, actor) ?: throw PluginServiceNotFoundException(MEDIA_CONNECT, actor)
        val local = if (id == moduleId(MEDIA_CONNECT) && active.nativeCheck(id)) LocalConnection(actor, config) else null
        suspend fun request() = active.call(
            actor, MEDIA_CONNECT, buildJsonObject { put("action", action) }, upstream?.sessionId,
            upstream?.callChain.orEmpty(), chain, minOf(timeoutMs, upstream?.timeoutMs ?: timeoutMs), id,
        ) as? JsonObject ?: invalid()
        return local to if (local == null) request() else withContext(local) { request() }
    }

    suspend fun test(config: ProviderConfig, registry: ProviderRegistry): ProviderStatus {
        if (hub == null) return registry.require(ProviderCatalog.NOVELAI_IMAGE).checkStatus(config)
        val (local, result) = query(TEST, config, 120_000L)
        local?.status?.let { return it }
        val available = (result["available"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: invalid()
        val message = (result["message"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.take(512)
        return ProviderStatus(available, message ?: MEDIA_CONNECT)
    }

    suspend fun lists(
        config: ProviderConfig,
        timeoutMs: Long,
        fallback: suspend (ProviderConfig) -> ComfyConnectionLists,
    ): ComfyConnectionLists {
        if (hub == null) return fallback(config)
        val (local, result) = query(LIST, config, timeoutMs)
        local?.lists?.let { return it }
        fun name(value: JsonElement) = (value as? JsonPrimitive)?.takeIf {
            it.isString && it.content.isNotBlank() && it.content.length <= 1024 && it.content.none(Char::isISOControl)
        }?.content ?: invalid()
        fun items(key: String): List<String> {
            val list = result[key] ?: return emptyList()
            return (list as? JsonArray)?.takeIf { it.size <= 4096 }?.map(::name) ?: invalid()
        }
        if (categories.none { it in result }) invalid()
        val failures = items("failed").associateWith { if (it in categories) "unavailable" else invalid() }
        val checkpoints = items("checkpoints")
        val files = checkpoints.toHashSet()
        val labels = (result["checkpointLabels"] ?: JsonObject(emptyMap())) as? JsonObject ?: invalid()
        if (labels.keys.any { it !in files }) invalid()
        return ComfyConnectionLists(checkpoints, labels.mapValues { name(it.value) }, items("samplers"),
            items("schedulers"), items("loras"), items("upscaleModels"), failures)
    }
}

internal fun registerMediaDirectory(
    manager: PluginManager, registry: ProviderRegistry, store: MediaGenSettingsStore, secrets: SecretStore,
) {
    manager.registerModule(
        MEDIA_CONNECT, UiStrings.get(S.plugins_service_media_connect),
        setOf(PluginPermission.MEDIA_MANAGE, PluginPermission.PROVIDER_MANAGE, PluginPermission.NETWORK),
    ) { ctx, p ->
        if (p.keys != setOf("action")) throw PluginException("INVALID_PARAMS", MEDIA_CONNECT)
        val local = currentCoroutineContext()[LocalConnection]?.takeIf { it.actor == ctx.callerPluginId }
        try {
            when (p["action"]) {
                JsonPrimitive(TEST) -> {
                    val config = local?.config ?: ProviderConfigPersistence.loadProviderConfig(secrets, ProviderCatalog.NOVELAI_IMAGE)
                    val status = registry.require(ProviderCatalog.NOVELAI_IMAGE).checkStatus(config)
                    local?.status = status
                    buildJsonObject { put("available", status.available) }
                }
                JsonPrimitive(LIST) -> {
                    val config = local?.config ?: run {
                        val preset = store.loadForEdit().activePreset() ?: settingsNotFound()
                        if (preset.comfyUrl.isBlank()) settingsNotFound()
                        ProviderConfig(providerType = ProviderCatalog.COMFYUI, baseUrl = preset.comfyUrl.trim(),
                            headers = comfyAuthHeaders(preset.comfyAuth))
                    }
                    val adapter = registry.find(ProviderCatalog.COMFYUI) as? ComfyUiAdapter ?: ComfyUiAdapter()
                    val lists = adapter.fetchConnectionLists(config)
                    local?.lists = lists
                    if (local != null) settingsOk() else lists.publicResult(config)
                }
                else -> throw PluginException("INVALID_PARAMS", MEDIA_CONNECT)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            throw PluginException((error as? PluginException)?.code ?: "CONNECT_FAILED", MEDIA_CONNECT)
        }
    }
}

/** Never export provider error text, path prefixes from the endpoint or reflected auth values. */
private fun ComfyConnectionLists.publicResult(config: ProviderConfig): JsonObject = buildJsonObject {
    val protected = (config.headers.values + config.headers.values.map { it.substringAfter(' ') } + config.baseUrl)
        .filter(String::isNotBlank)
    fun clean(value: String) = value.isNotBlank() && value.length <= 1024 && value.none(Char::isISOControl) &&
        protected.none(value::contains)
    fun safe(values: List<String>) = values.asSequence().filter(::clean).take(4096).toList()
    val files = safe(checkpoints)
    put("checkpoints", JsonArray(files.map(::JsonPrimitive)))
    put("checkpointLabels", buildJsonObject {
        files.forEach { key -> checkpointLabels[key]?.takeIf(::clean)?.let { put(key, it) } }
    })
    put("samplers", JsonArray(safe(samplers).map(::JsonPrimitive)))
    put("schedulers", JsonArray(safe(schedulers).map(::JsonPrimitive)))
    put("loras", JsonArray(safe(loras).map(::JsonPrimitive)))
    put("upscaleModels", JsonArray(safe(upscaleModels).map(::JsonPrimitive)))
    put("failed", JsonArray(failures.keys.filter { it in categories }.map(::JsonPrimitive)))
}
