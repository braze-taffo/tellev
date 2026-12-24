package app.tellev.feature.settings

import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaGenPreset
import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.Persona
import app.tellev.core.model.PresetCategory
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.util.UUID

/** Expose individual records and options, never the backup directory, preset
 * scripts, embedded credentials, private avatar paths or a raw extension file. */
internal class SettingsDataCapabilities(
    private val data: StDataStore,
    private val secrets: SecretStore,
    private val media: MediaGenSettingsStore,
    private val mediaChanged: suspend (MediaGenSettings) -> Unit,
) {
    private val edits = Mutex()
    private val profiles = MediaProfileActions(media, mediaChanged)

    suspend fun call(
        p: JsonObject, directory: MediaDirectory = MediaDirectory(), checkAccess: () -> Unit,
    ): JsonObject {
        // Never hold an editor lock while waiting for another plugin. Profile commits use the
        // store's own lock and compare the revision again after the directory responds.
        if (p.action().startsWith("media.profile.")) {
            checkAccess()
            return profiles.call(p, directory, checkAccess)
        }
        return edit(p, checkAccess)
    }

    private suspend fun edit(p: JsonObject, checkAccess: () -> Unit): JsonObject = edits.withLock {
        checkAccess()
        when (p.action()) {
            "persona.list" -> {
                p.only()
                val entries = data.listPersonas().map { it.summary() }
                buildJsonObject { put("personas", JsonArray(entries)) }
            }
            "persona.create" -> {
                p.only("name", "description")
                val persona = Persona(
                    id = "persona_" + UUID.randomUUID(),
                    name = p.textField("name").trim(),
                    description = if ("description" in p) p.textField("description", 100_000, true) else "",
                )
                data.savePersona(persona)
                persona.summary()
            }
            "persona.update", "persona.delete" -> {
                val id = p.textField("id")
                val previous = data.listPersonas().singleOrNull { it.id == id } ?: settingsNotFound()
                checkAccess()
                if (p.action() == "persona.delete") {
                    p.only("id")
                    data.deletePersona(id)
                    settingsOk()
                } else {
                    p.only("id", "name", "description")
                    if ("name" !in p && "description" !in p) invalidSettings()
                    val next = previous.copy(
                        name = if ("name" in p) p.textField("name").trim() else previous.name,
                        description = if ("description" in p) p.textField("description", 100_000, true) else previous.description,
                    )
                    data.savePersona(next)
                    next.summary()
                }
            }
            "preset.list" -> {
                p.only()
                val selected = PresetCategory.entries.associateWith { data.readSelectedPresetName(it) }
                val entries = data.listPresets().map { it.summary(selected[it.category] == it.id) }
                buildJsonObject { put("presets", JsonArray(entries)) }
            }
            "preset.select", "preset.update" -> {
                val category = PresetCategory.entries.singleOrNull { it.name.lowercase() == p.textField("category") }
                    ?: invalidSettings()
                val id = p.textField("id")
                // Only operate on listed files, excluding in_use and private working copies.
                val current = data.listPresets().singleOrNull { it.id == id && it.category == category }
                    ?: settingsNotFound()
                if (p.action() == "preset.select") {
                    p.only("id", "category")
                    checkAccess()
                    data.selectPreset(category, current.id)
                    current.summary(selected = true)
                } else {
                    p.only("id", "category", "key", "value")
                    val selected = data.readSelectedPresetName(category) == current.id
                    val next = current.edit(p)
                    checkAccess()
                    data.savePreset(next)
                    // Refresh in_use through the same workflow as the native editor.
                    if (selected) data.selectPreset(category, next.id)
                    next.summary(selected)
                }
            }
            "media.read" -> {
                p.only()
                val settings = media.loadForEdit()
                settings.summary(ProviderConfigPersistence.loadImageEngine(secrets))
            }
            "media.update" -> {
                p.only("key", "value")
                if (p.textField("key") == "engine") {
                    val engine = p.textField("value")
                    if (engine != ProviderCatalog.COMFYUI && engine != ProviderCatalog.NOVELAI_IMAGE) invalidSettings()
                    ProviderConfigPersistence.saveImageEngine(secrets, engine)
                } else {
                    media.updateOptions {
                        checkAccess()
                        it.edit(p)
                    }
                }
                val settings = media.loadForEdit()
                checkAccess()
                mediaChanged(settings)
                settings.summary(ProviderConfigPersistence.loadImageEngine(secrets))
            }
            else -> invalidSettings()
        }
    }

    private fun Persona.summary() = buildJsonObject {
        put("id", id)
        put("name", name)
        put("description", description)
    }

    private fun GenerationPreset.summary(selected: Boolean) = buildJsonObject {
        put("id", id)
        put("name", name)
        put("category", category.name.lowercase())
        put("selected", selected)
        put("temperature", temperature)
        put("topP", topP)
        put("topK", topK)
        put("maxTokens", maxCompletionTokens ?: maxTokens)
        put("maxContextTokens", maxContextTokens)
    }

    private fun GenerationPreset.edit(p: JsonObject): GenerationPreset {
        fun decimal(range: ClosedFloatingPointRange<Double>) =
            p.field("value").takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() && it in range }
                ?: invalidSettings()
        return when (p.textField("key")) {
            "temperature" -> copy(temperature = decimal(0.0..5.0))
            "topP" -> copy(topP = decimal(0.0..1.0))
            "topK" -> copy(topK = p.intField(0..Int.MAX_VALUE))
            "maxTokens" -> p.intField(1..Int.MAX_VALUE).let { copy(maxTokens = it, maxCompletionTokens = it) }
            "maxContextTokens" -> copy(maxContextTokens = p.intField(1..Int.MAX_VALUE))
            else -> invalidSettings()
        }
    }

    private fun MediaGenSettings.summary(engine: String) = buildJsonObject {
        put("engine", engine)
        put("revision", profileRevision())
        put("enabled", enabled)
        put("activePresetName", activePreset()?.name.orEmpty())
        put("presets", JsonArray(presets.map { JsonPrimitive(it.name) }))
        put("activeBeautyPack", activeBeautyPack)
        put("beautyPacks", JsonArray(beautyPacks.map { JsonPrimitive(it.name) }))
        put("mediaType", mediaType)
        put("cooldownMs", cooldownMs)
        put("fetchTimeoutSec", fetchTimeoutSec)
        put("imageGenTimeoutSec", imageGenTimeoutSec)
        put("videoGenTimeoutSec", videoGenTimeoutSec)
        put("videoDefaultSound", videoDefaultSound)
    }

    private fun MediaGenSettings.edit(p: JsonObject): MediaGenSettings {
        if (p.textField("key") == "activePresetName") {
            val name = p.textField("value").takeIf { name -> presets.any { it.name == name } } ?: settingsNotFound()
            return copy(activePresetName = name)
        }
        val active = activePreset() ?: settingsNotFound()
        val edited = active.edit(p)
        return copy(presets = presets.map { if (it === active) edited else it })
    }

    private fun MediaGenPreset.edit(p: JsonObject) = when (p.textField("key")) {
        "enabled" -> copy(enabled = p.boolField())
        "activeBeautyPack" -> copy(
            activeBeautyPack = p.textField("value").takeIf { name -> beautyPacks.any { it.name == name } } ?: settingsNotFound(),
        )
        "mediaType" -> copy(
            mediaType = p.textField("value").takeIf { it == MEDIA_TYPE_IMAGE || it == MEDIA_TYPE_VIDEO } ?: invalidSettings(),
        )
        "cooldownMs" -> copy(cooldownMs = p.intField(0..86_400_000).toLong())
        "fetchTimeoutSec" -> copy(fetchTimeoutSec = p.intField(1..3600))
        "imageGenTimeoutSec" -> copy(imageGenTimeoutSec = p.intField(1..86_400))
        "videoGenTimeoutSec" -> copy(videoGenTimeoutSec = p.intField(1..86_400))
        "videoDefaultSound" -> copy(videoDefaultSound = p.boolField())
        else -> invalidSettings()
    }
}
