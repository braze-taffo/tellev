package app.tellev.core.plugin.builtin

import app.tellev.core.model.CharacterSummary
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.WorldBook
import app.tellev.core.model.WorldBookSummary
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.PluginServiceNotFoundException
import kotlinx.serialization.json.*

/** Directory results control the choices shown on screen, never the records used for editing,
 * active sessions, macros, import collision checks, deletion or generation. */
internal class LibraryChoices<T>(
    val service: String, private val resultKey: String,
    private val id: (T) -> String, private val category: (T) -> String? = { null },
) {
    fun native(hub: PluginHub, actor: String, chain: List<String>) =
        hub.useNative(actor, service, JsonObject(emptyMap()), chain)

    suspend fun select(
        hub: PluginHub?, actor: String, source: List<T>, upstream: PluginCallContext? = null,
        chain: List<String> = upstream?.callerChain.orEmpty(),
        selected: String? = hub?.resolveProviderId(service, actor),
    ): List<T> {
        if (hub == null || source.isEmpty()) return source
        if (selected == null || hub.resolveProviderId(service, actor) != selected) {
            throw PluginServiceNotFoundException(service, actor)
        }
        if (native(hub, actor, chain)) return source
        val params = buildJsonObject {
            // A provider can read further metadata from host.library or host.settings with
            // its own grants. Never serialize image paths, book bodies or complete presets.
            putJsonArray("available") {
                source.forEach { row ->
                    addJsonObject {
                        put("id", id(row))
                        category(row)?.let { put("category", it) }
                    }
                }
            }
        }
        val result = hub.call(
            actor, service, params, upstream?.sessionId, upstream?.callChain.orEmpty(), chain,
            explicitProviderPluginId = selected,
        )
        fun invalid(): Nothing = throw PluginException("INVALID_RESULT", service)
        val rows = (result as? JsonObject)?.get(resultKey) as? JsonArray ?: invalid()
        val byId = source.groupBy(id)
        val emitted = mutableSetOf<Pair<String, String?>>()
        return buildList {
            for (row in rows) {
                val entry = row as? JsonObject
                val key = ((entry?.get("id") ?: row) as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
                    ?.content ?: invalid()
                val group = entry?.get("category")?.let { (it as? JsonPrimitive)?.takeIf { v -> v.isString }?.content ?: invalid() }
                for (original in byId[key].orEmpty()) {
                    val actual = category(original)
                    if (group != null && actual != null && group != actual) continue
                    if (emitted.add(key to actual)) add(original)
                }
            }
        }
    }

    companion object {
        val characters = LibraryChoices(Services.CHARACTER_LIST, "characters", CharacterSummary::id)
        val presets = LibraryChoices(Services.PRESET_LIST, "presets", GenerationPreset::id) { it.category.name }
        val books = LibraryChoices(Services.WORLDBOOK_LIST, "worldBooks", WorldBookSummary::id)
        val fullBooks = LibraryChoices(Services.WORLDBOOK_LIST, "worldBooks", WorldBook::id)
    }
}
