package app.tellev.feature.settings

import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.builtin.ModelDirectory
import app.tellev.core.plugin.PluginException
import app.tellev.core.provider.CustomProviderConfig
import app.tellev.core.provider.OpenAiCompatibilitySettings
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfigPersistence as Config
import app.tellev.core.provider.ProviderDefaults
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.supportsChatGeneration
import app.tellev.core.security.SecretStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID

/** The settings RPC operates on registered IDs. Connection secrets and advanced
 * protocol bodies never enter JS. Only the user-facing panel can edit either. */
internal class ProviderCapabilities(
    private val registry: ProviderRegistry,
    private val store: SecretStore,
    private val hub: PluginHub? = null,
) {
    private val edits = Mutex()

    suspend fun call(p: JsonObject, upstream: PluginCallContext? = null, checkAccess: () -> Unit): JsonObject {
        val action = p.action()
        if (action == "provider.test" || action == "provider.models") {
            p.only("id")
            val id = validatedId(p)
            val source = ModelDirectory(
                hub, upstream?.callerPluginId ?: SettingsPlugin.ID, upstream?.callerChain.orEmpty(), upstream,
            )
            val config = Config.loadProviderConfig(store, id)
            checkAccess()
            if (action == "provider.test") {
                val status = source.status(registry, config)
                return buildJsonObject { put("available", status.available) }
            }
            // Never include response bodies, status messages or provider metadata.
            val protected = (config.headers.values + listOfNotNull(config.apiKey)).filter { it.isNotEmpty() }
            val models = source.models(registry, config).map { it.id }.filter { model ->
                model.length in 1..512 && protected.none { model.contains(it) }
            }.take(1024)
            return buildJsonObject { put("models", JsonArray(models.map { JsonPrimitive(it) })) }
        }
        return edits.withLock {
            checkAccess()
            when (action) {
                "provider.list" -> {
                    p.only()
                    list()
                }
                "provider.select" -> {
                    p.only("id")
                    val id = validatedId(p)
                    checkAccess()
                    store.putSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID, id)
                    settingsOk()
                }
                "provider.create" -> {
                    if (registry.find(ProviderCatalog.OPENAI_COMPATIBLE)?.supportsChatGeneration != true) settingsNotFound()
                    val id = "cust_" + UUID.randomUUID()
                    val config = edit(CustomProviderConfig(id, p.textField("name", 96)), p, creating = true)
                    Config.migrateLegacyOpenAiCompatible(store)
                    Config.editCustomConfigs(store) { current ->
                        checkAccess()
                        current + config
                    }
                    buildJsonObject { put("id", Config.selectedIdFor(id)) }
                }
                "provider.update" -> {
                    val id = validatedId(p)
                    if (Config.isCustomConfigId(id)) {
                        Config.editCustomConfigs(store) { current ->
                            checkAccess()
                            val old = current.singleOrNull { it.id == Config.customIdFrom(id) } ?: settingsNotFound()
                            val updated = edit(old, p, creating = false)
                            current.map { if (it.id == old.id) updated else it }
                        }
                    } else {
                        // Built-in URLs may be bound to multiple secret keys and protocol routes.
                        // Changing those requires explicit input in the protected panel.
                        p.only("id", "model")
                        val model = p.model()
                        checkAccess()
                        store.putSecret("provider-$id-model", model)
                    }
                    settingsOk()
                }
                "provider.delete" -> {
                    p.only("id")
                    val id = validatedId(p)
                    if (!Config.isCustomConfigId(id)) invalidSettings()
                    if (store.readSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID) == id) {
                        throw PluginException("PROVIDER_IN_USE", SettingsActions.SERVICE)
                    }
                    Config.editCustomConfigs(store) { configs ->
                        checkAccess()
                        configs.filterNot { it.id == Config.customIdFrom(id) }
                    }
                    settingsOk()
                }
                else -> invalidSettings()
            }
        }
    }

    private suspend fun validatedId(p: JsonObject): String {
        val id = p.textField("id")
        if (registry.find(Config.adapterIdFor(id))?.supportsChatGeneration != true) settingsNotFound()
        if (Config.isCustomConfigId(id) &&
            Config.readCustomConfigsForEdit(store).none { it.id == Config.customIdFrom(id) }
        ) settingsNotFound()
        return id
    }

    private suspend fun list(): JsonObject {
        val selected = store.readSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID) ?: ProviderCatalog.OPENAI_COMPATIBLE
        val builtins = registry.chatAdapters().map { adapter ->
            val config = Config.loadProviderConfig(store, adapter.id)
            buildJsonObject {
                put("id", adapter.id)
                put("name", adapter.displayName)
                put("model", config.model.orEmpty())
                put("selected", adapter.id == selected)
                put("custom", false)
            }
        }
        val custom = Config.readCustomConfigsForEdit(store).map { config ->
            val id = Config.selectedIdFor(config.id)
            buildJsonObject {
                put("id", id)
                put("name", config.name)
                put("model", config.model)
                put("selected", id == selected)
                put("custom", true)
            }
        }
        return buildJsonObject { put("providers", JsonArray(builtins + custom)) }
    }

    private fun JsonObject.model(): String = textField("model", 512).trim().also {
        if (it.any { c -> c.isISOControl() || c in "?#\\" } || ".." in it.split('/')) invalidSettings()
    }

    private fun edit(old: CustomProviderConfig, p: JsonObject, creating: Boolean): CustomProviderConfig {
        p.only("id", "name", "baseUrl", "model", "options")
        if (creating && "id" in p) invalidSettings()
        val endpoint = if ("baseUrl" in p) {
            val url = p.textField("baseUrl", 2048).toHttpUrlOrNull() ?: invalidSettings()
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) {
                invalidSettings()
            }
            val next = url.toString().trimEnd('/')
            if (next != old.baseUrl.trimEnd('/') &&
                (old.apiKey.isNotEmpty() || old.advanced != OpenAiCompatibilitySettings())
            ) throw PluginException("PROTECTED_ENDPOINT", SettingsActions.SERVICE)
            next
        } else old.baseUrl
        val protocol = if ("options" in p) {
            val opts = p["options"] as? JsonObject ?: invalidSettings()
            opts.only("includeUsage", "supportsModelListing", "supportsTopK", "supportsTools", "supportsReasoning", "supportsVision")
            fun flag(key: String, original: Boolean) = if (key in opts) opts.boolField(key) else original
            with(old.advanced) {
                copy(
                    includeUsage = flag("includeUsage", includeUsage),
                    supportsModelListing = flag("supportsModelListing", supportsModelListing),
                    supportsTopK = flag("supportsTopK", supportsTopK),
                    supportsTools = flag("supportsTools", supportsTools),
                    supportsReasoning = flag("supportsReasoning", supportsReasoning),
                    supportsVision = flag("supportsVision", supportsVision),
                )
            }
        } else old.advanced
        return old.copy(
            name = if ("name" in p) p.textField("name", 96).trim() else old.name,
            model = if ("model" in p) p.model() else old.model,
            baseUrl = endpoint,
            advanced = protocol,
        )
    }
}
