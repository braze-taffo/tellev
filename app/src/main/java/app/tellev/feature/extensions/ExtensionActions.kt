package app.tellev.feature.extensions

import android.content.Context
import app.tellev.R
import app.tellev.TellevGraph
import app.tellev.core.extension.*
import app.tellev.core.model.PresetCategory
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.regex.RegexImport
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal fun registerExtensionCapabilities(graph: TellevGraph, context: Context) {
    ExtensionActions(graph.dataStore, graph.extensionHost, graph.permissionManager, graph.extensionSettingsStore)
        .register(graph.pluginHub)
    graph.pluginManager.registerModule(Services.EXTENSIONS_MANAGE, context.getString(R.string.nav_tab_extensions),
        extensionGrants, listOf(Services.COMPAT_ST)) { ctx, p ->
        graph.pluginHub.call(moduleId(Services.EXTENSIONS_MANAGE), Services.HOST_EXTENSIONS, p,
            ctx.sessionId, ctx.callChain, ctx.callerChain, ctx.timeoutMs)
    }
}

internal val extensionJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

internal fun RegexScope.params(action: String, append: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
    put("action", action)
    when (val scope = this@params) {
        RegexScope.Global -> put("scope", "global")
        is RegexScope.Character -> { put("scope", "character"); put("id", scope.characterId) }
        is RegexScope.Preset -> {
            put("scope", "preset")
            put("id", scope.presetId)
            put("category", scope.category.name)
        }
    }
    append()
}

/** Typed access to the existing installation and settings. Never accepts a file path, source, grant or token. */
internal class ExtensionActions(
    private val store: StDataStore,
    private val host: ExtensionHost,
    permissions: ExtensionPermissionManager,
    private val settings: ExtensionSettingsStore,
) {
    private val installed = InstalledExtensions(store, host, permissions)
    private val toggles = Mutex()
    private val edits = Mutex()

    fun register(hub: PluginHub) {
        hub.registerHostCapability(Services.HOST_EXTENSIONS, ::extensionPermissions) { _, p -> perform(p) }
    }

    private fun CompatSettings.document() = buildJsonObject {
        put("EjsTemplate", extensionJson.encodeToJsonElement(EjsTemplateSettings.serializer(), ejs))
        put("tavern_helper", extensionJson.encodeToJsonElement(TavernHelperSettings.serializer(), helper))
    }

    private fun JsonObject.confirm() {
        if (!flag("confirmed")) invalid("confirmed")
    }

    private suspend fun perform(p: JsonObject): JsonObject {
        val action = p.string("action")
        return when (action) {
            "list" -> withContext(Dispatchers.IO) {
                val summaries = installed.builtInExtensions() + installed.installed()
                buildJsonObject {
                    put("items", JsonArray(summaries.map { portable(extensionJson.encodeToJsonElement(ExtensionInfo.serializer(), it)) }))
                }
            }
            "load", "unload" -> toggles.withLock {
                if (p.keys.any { it !in setOf("action", "id") }) invalid("fields")
                val loaded = installed.setLoaded(p.identifier(), action == "load")
                buildJsonObject { put("loaded", loaded) }
            }
            "settings.read", "settings.update" -> {
                if (action == "settings.update") {
                    val patch = p.obj("patch").checkedInput()
                    if (patch.isEmpty() || patch.any { (key, value) ->
                            key !in setOf("EjsTemplate", "tavern_helper") || value !is JsonObject
                        }) invalid("patch")
                    settings.compat.patch(patch) { current -> p.checkRevision(versionOf(current.document())) }
                }
                val doc = settings.compat.snapshot().document()
                buildJsonObject {
                    put("revision", versionOf(doc))
                    put("data", portable(doc))
                }
            }
            "regex.list", "regex.toggle", "regex.import", "regex.delete" ->
                withContext(Dispatchers.IO) { edits.withLock { regex(p, action) } }
            "diagnostics.read" -> diagnostics()
            "logs.clear" -> {
                p.confirm()
                host.clearHostRuntimeLogs(if ("id" in p) p.identifier() else null)
                buildJsonObject { put("cleared", true) }
            }
            "diagnostics.clear" -> {
                p.confirm()
                host.clearHostPromptDiagnostics()
                buildJsonObject { put("cleared", true) }
            }
            else -> invalid("action")
        }
    }

    private suspend fun regex(p: JsonObject, action: String): JsonObject {
        val scope = when (p.optionalString("scope") ?: "global") {
            "global" -> RegexScope.Global
            "character" -> RegexScope.Character(p.identifier())
            "preset" -> RegexScope.Preset(PresetCategory.entries.firstOrNull {
                it.name.equals(p.optionalString("category") ?: "openai", ignoreCase = true)
            } ?: invalid("category"), p.identifier())
            else -> invalid("scope")
        }
        var merge: RegexImport.Result? = null
        fun transform(previous: JsonArray): JsonArray {
            if (action == "regex.list") return previous
            p.checkRevision(versionOf(previous))
            return when (action) {
                "regex.delete" -> { p.confirm(); RegexImport.delete(previous, p.string("scriptId")) }
                "regex.toggle" -> RegexImport.toggle(previous, p.string("scriptId"))
                "regex.import" -> {
                    val scripts = p["scripts"]?.checkedInput() ?: invalid("scripts")
                    val incoming = RegexImport.parse(scripts.toString())
                    RegexImport.merge(previous, incoming).also { merge = it }.scripts
                }
                else -> invalid("action")
            }
        }
        val write = action != "regex.list"
        val scripts = when (scope) {
            is RegexScope.Preset -> {
                val named = store.readPreset(scope.category, scope.presetId) ?: notFound()
                val changed = transform(RegexImport.scripts(named))
                if (write) {
                    if (store.readSelectedPresetName(scope.category) == scope.presetId) {
                        store.readPreset(scope.category, "in_use")?.let {
                            store.saveWorkingPreset(scope.category, RegexImport.withScripts(it, changed))
                        }
                    }
                    store.savePreset(RegexImport.withScripts(named, changed))
                }
                changed
            }
            is RegexScope.Character -> {
                val card = store.readCharacter(scope.characterId) ?: notFound()
                val changed = transform(RegexImport.scripts(card))
                if (write) store.saveCharacter(RegexImport.withScripts(card, changed))
                changed
            }
            RegexScope.Global -> transform(store.readGlobalRegexScripts()).also {
                if (write) store.saveGlobalRegexScripts(it)
            }
        }
        return buildJsonObject {
            put("scripts", portable(scripts))
            put("revision", versionOf(scripts))
            merge?.let { put("added", it.added); put("replaced", it.replaced) }
        }
    }

    private fun diagnostics(): JsonObject {
        val runtime = host.snapshotHostEvents().fold(ExtensionRuntimeOverview()) { state, event ->
            reduceExtensionRuntimeEvent(state, event, System.currentTimeMillis())
        }
        // Do not forward arbitrary script log text, prompts, event payloads or permission requests.
        return buildJsonObject {
            put("logs", buildJsonArray {
                runtime.logs.forEach { log -> add(buildJsonObject {
                    put("id", log.extensionId)
                    put("time", log.timestampMillis)
                    put("level", log.level.name)
                }) }
            })
            runtime.promptDebugSnapshot?.let { debug ->
                put("messages", debug.messages.size)
                put("tokens", debug.estimatedTokenCount)
                put("worldEntries", debug.activatedWorldEntryIds.size)
                put("warnings", debug.warnings.size)
            }
        }
    }
}
