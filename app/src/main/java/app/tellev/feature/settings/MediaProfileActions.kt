package app.tellev.feature.settings

import app.tellev.core.media.*
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.capabilities.checkRevision
import app.tellev.core.plugin.capabilities.checkedInput
import app.tellev.core.plugin.capabilities.portable
import app.tellev.core.plugin.capabilities.versionOf
import app.tellev.core.provider.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val profileJson = Json { encodeDefaults = true }

internal fun MediaGenSettings.profileRevision() =
    versionOf(profileJson.encodeToJsonElement(MediaGenSettings.serializer(), this))

internal fun ComfyConnectionLists.mergedCache(url: String, previous: ComfyListCache?): ComfyListCache {
    val old = previous?.takeIf { it.url == url }
    return ComfyListCache(
        url = url,
        checkpoints = checkpoints.ifEmpty { old?.checkpoints.orEmpty() },
        checkpointLabels = checkpointLabels.ifEmpty { old?.checkpointLabels.orEmpty() },
        samplers = samplers.ifEmpty { old?.samplers.orEmpty() },
        schedulers = schedulers.ifEmpty { old?.schedulers.orEmpty() },
        loras = loras.ifEmpty { old?.loras.orEmpty() },
        upscaleModels = upscaleModels.ifEmpty { old?.upscaleModels.orEmpty() },
    )
}

private fun String.allowedEndpoint(): Boolean {
    if (isEmpty()) return true
    val url = toHttpUrlOrNull() ?: return false
    return url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null
}

private fun MediaGenSettings.named(p: JsonObject): MediaGenPreset {
    val name = if ("name" in p) p.textField("name") else activePreset()?.name
    return presets.singleOrNull { it.name == name } ?: settingsNotFound()
}

private fun MediaGenPreset.options(): JsonObject {
    val encoded = profileJson.encodeToJsonElement(MediaGenPreset.serializer(), this).jsonObject
    return JsonObject(encoded - setOf("name", "comfyUrl", "comfyListCache", "workflowJson"))
}

private fun MediaGenSettings.describe(selected: MediaGenPreset?, endpoint: Boolean) = buildJsonObject {
    put("revision", profileRevision())
    put("activePresetName", activePreset()?.name.orEmpty())
    put("presets", JsonArray(presets.map { JsonPrimitive(it.name) }))
    selected?.let { preset ->
        put("name", preset.name)
        put("options", portable(preset.options()))
        if (endpoint && preset.comfyUrl.allowedEndpoint()) put("endpoint", preset.comfyUrl)
        put("configured", preset.comfyUrl.isNotBlank())
        if (preset.workflowJson.isNotBlank()) {
            val workflow = runCatching { Json.parseToJsonElement(preset.workflowJson) as? JsonObject }.getOrNull()
            // Don't round-trip a redacted credential or an unparseable workflow over the original.
            if (workflow != null && portable(workflow) == workflow) put("workflow", workflow)
            else put("workflowProtected", true)
        }
        preset.comfyListCache?.let { cache ->
            val lists = profileJson.encodeToJsonElement(ComfyListCache.serializer(), cache).jsonObject
            put("lists", portable(JsonObject(lists - "url")))
        }
    }
}

private fun JsonObject.profileName(key: String) = textField(key, 128).trim().also {
    if (it.any(Char::isISOControl)) invalidSettings()
}

private fun MediaGenPreset.patchOptions(p: JsonObject): MediaGenPreset {
    val fields = if ("options" in p) (p["options"] as? JsonObject ?: invalidSettings()).checkedInput() else JsonObject(emptyMap())
    val original = options()
    if (fields.keys.any { it !in original }) invalidSettings()
    if (fields.any { (key, _) -> original[key]?.let { portable(it) != it } == true }) invalidSettings()
    val endpoint = if ("endpoint" in p) p.textField("endpoint", 2048, allowEmpty = true).trim().also {
        if (!it.allowedEndpoint()) invalidSettings()
    } else comfyUrl
    val workflow = if ("workflow" !in p) workflowJson else {
        if (workflowJson.isNotBlank()) {
            val old = runCatching { Json.parseToJsonElement(workflowJson) as? JsonObject }.getOrNull()
            if (old == null || portable(old) != old) throw PluginException("SENSITIVE_FIELD", "workflow")
        }
        val obj = (p["workflow"] as? JsonObject ?: invalidSettings()).checkedInput()
        if (obj.size > 4096 || obj.values.any { it !is JsonObject }) invalidSettings()
        if (obj.isEmpty()) "" else obj.toString()
    }
    val next = try {
        val merged = JsonObject(original + fields + ("name" to JsonPrimitive(name)))
        profileJson.decodeFromJsonElement(MediaGenPreset.serializer(), merged)
    } catch (_: IllegalArgumentException) {
        invalidSettings()
    }
    with(next) {
        if (width !in 1..16384 || height !in 1..16384 || steps !in 1..10_000 ||
            !scale.isFinite() || scale !in 0.0..1000.0 || denoise !in 0.0..1.0 ||
            mediaType !in setOf(MEDIA_TYPE_IMAGE, MEDIA_TYPE_VIDEO) ||
            fetchTimeoutSec !in 1..3600 || imageGenTimeoutSec !in 1..86400 ||
            videoGenTimeoutSec !in 1..86400 || cooldownMs !in 0L..86_400_000L ||
            styles.size !in 1..512 || styles.any { it.count !in 0..1_000_000 ||
                (it.image.isNotEmpty() && !it.image.startsWith("data:image/")) } ||
            beautyPacks.map { it.name }.distinct().size != beautyPacks.size ||
            activeBeautyPack.isNotEmpty() && beautyPacks.none { it.name == activeBeautyPack } ||
            listOf(videoRegex, tagRegex, declareTags).any { it.length > 8192 }
        ) invalidSettings()
        for (field in listOf("styleCursorRow", "activeStyleIndex")) {
            if (field in fields && fields[field]?.jsonPrimitive?.intOrNull !in styles.indices) invalidSettings()
        }
        if (styleCursorUsed !in 0..1_000_000) invalidSettings()
    }
    val reset = "styles" in fields || "styleCycle" in fields
    return next.copy(
        comfyUrl = endpoint,
        comfyAuth = if (endpoint == comfyUrl) comfyAuth else "",
        comfyListCache = if (endpoint == comfyUrl) comfyListCache else null,
        workflowJson = workflow,
        activeStyleIndex = next.activeStyleIndex.coerceIn(next.styles.indices),
        styleCursorRow = if (reset && "styleCursorRow" !in fields) 0 else next.styleCursorRow.coerceIn(next.styles.indices),
        styleCursorUsed = if (reset && "styleCursorUsed" !in fields) 0 else next.styleCursorUsed,
    )
}

internal class MediaProfileActions(
    private val store: MediaGenSettingsStore,
    private val changed: suspend (MediaGenSettings) -> Unit,
    private val fetch: suspend (ProviderConfig) -> ComfyConnectionLists = { ComfyUiAdapter().fetchConnectionLists(it) },
) {
    suspend fun call(
        p: JsonObject, directory: MediaDirectory = MediaDirectory(), checkAccess: () -> Unit,
    ): JsonObject {
        val action = p.action().removePrefix("media.profile.")
        if (action == "read") {
            p.only("name", "includeEndpoint")
            val current = store.loadForEdit()
            checkAccess()
            val selected = if ("name" in p) current.named(p) else current.activePreset()
            return current.describe(selected, p["includeEndpoint"] == JsonPrimitive(true))
        }
        val rename = if (action == "rename") p.profileName("name") to p.profileName("newName") else null
        val refreshed = if (action == "connect") {
            p.only("name", "revision")
            val current = store.loadForEdit()
            p.checkRevision(current.profileRevision())
            val selected = current.named(p)
            val url = selected.comfyUrl.trim()
            if (url.isEmpty() || !url.allowedEndpoint()) invalidSettings()
            checkAccess()
            val timeout = selected.fetchTimeoutSec.coerceIn(1, 3600) * 1000L
            val config = ProviderConfig(providerType = ProviderCatalog.COMFYUI, baseUrl = url,
                headers = comfyAuthHeaders(selected.comfyAuth))
            val lists = withTimeoutOrNull(timeout) {
                directory.lists(config, timeout, fetch)
            } ?: throw PluginException("TIMEOUT", action)
            if (lists.failures.size == MediaGenEditState.FETCH_LIST_COUNT) throw PluginException("CONNECT_FAILED", action)
            lists.mergedCache(url, selected.comfyListCache)
        } else null
        var selectedName: String? = null
        val saved = store.editProfiles(rename) { current ->
            checkAccess()
            p.checkRevision(current.profileRevision())
            val names = current.presets.map { it.name }
            fun unique(name: String) = name.also { if (it in names) throw PluginException("CONFLICT", "name") }
            fun add(next: MediaGenPreset): MediaGenSettings {
                if (names.size >= 256) invalidSettings()
                return current.copy(presets = current.presets + next, activePresetName = next.name)
            }
            when (action) {
                "create" -> {
                    p.only("name", "options", "workflow", "endpoint", "revision")
                    add(MediaGenPreset(name = unique(p.profileName("name"))).patchOptions(p))
                }
                "duplicate" -> {
                    p.only("name", "newName", "revision")
                    val copy = current.named(p).duplicated(names)
                    add(copy.copy(name = if ("newName" in p) unique(p.profileName("newName")) else copy.name, comfyAuth = ""))
                }
                "rename" -> {
                    p.only("name", "newName", "revision")
                    val previous = current.named(p)
                    val name = unique(checkNotNull(rename).second)
                    selectedName = name
                    current.copy(presets = current.presets.map { if (it === previous) it.copy(name = name) else it },
                        activePresetName = if (current.activePreset() === previous) name else current.activePresetName)
                }
                "delete" -> {
                    p.only("name", "revision", "confirmed")
                    if (!p.boolField("confirmed")) invalidSettings()
                    current.withoutPreset(current.named(p).name)
                }
                "select" -> {
                    p.only("name", "revision")
                    current.copy(activePresetName = current.named(p).name)
                }
                "update", "connect" -> {
                    p.only("name", "options", "workflow", "endpoint", "revision")
                    val previous = current.named(p)
                    val edited = if (refreshed != null) previous.copy(comfyListCache = refreshed) else previous.patchOptions(p)
                    selectedName = edited.name
                    current.copy(presets = current.presets.map { if (it === previous) edited else it })
                }
                else -> invalidSettings()
            }
        }
        changed(saved)
        checkAccess()
        return saved.describe(saved.presets.find { it.name == selectedName } ?: saved.activePreset(), false)
    }
}
