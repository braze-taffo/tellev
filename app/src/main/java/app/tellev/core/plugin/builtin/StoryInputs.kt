package app.tellev.core.plugin.builtin

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** The phone can ask plugins for a different view of the owning story. A response never
 * changes the active session, original swipes, card data or the target of a later write. */
internal class StoryInputs(
    private val data: StDataStore,
    private val hub: PluginHub?,
    private val actor: String,
    private val upstream: PluginCallContext?,
) {
    private val chain = upstream?.callerChain.orEmpty()
    private fun invalid(service: String): Nothing = throw PluginException("INVALID_RESULT", service)
    private fun stale(): Nothing = throw PluginException("STALE_SESSION", "sessionId")
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.visible(service: String) = (get("active") as? JsonPrimitive)
        ?.takeUnless { it.isString }?.booleanOrNull ?: invalid(service)

    private suspend fun query(service: String, id: String, provider: String, p: JsonObject): JsonObject =
        checkNotNull(hub).call(actor, service, p, id, upstream?.callChain.orEmpty(), chain,
            explicitProviderPluginId = provider) as? JsonObject ?: invalid(service)

    private fun selected(service: String): String? {
        val active = hub ?: return null
        val chosen = active.resolveProviderId(service, actor) ?: throw PluginServiceNotFoundException(service, actor)
        if (active.useNative(actor, service, JsonObject(emptyMap()), chain)) return null
        return chosen
    }

    private suspend fun session(id: String): ChatSession? {
        if (upstream?.sessionId != null && upstream.sessionId != id) stale()
        val service = Services.CHAT_SESSION_CURRENT
        val provider = selected(service)
        val local = try {
            data.readChatSession(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            return null // The phone also works without a story.
        }
        if (local.id != id) stale()
        if (provider == null) return local
        val result = query(service, id, provider, buildJsonObject {
            put("sessionId", id)
            local.characterId?.let { put("characterId", it) }
        })
        if (!result.visible(service)) return null
        if (result.text("id") != id || ("characterId" in result && result.text("characterId") != local.characterId)) stale()
        return local
    }

    suspend fun character(id: String): CharacterCard? {
        val key = session(id)?.characterId ?: return null
        val service = Services.CHARACTER_CURRENT
        val provider = selected(service) ?: return try {
            data.readCharacter(key)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            null
        }
        val result = query(service, id, provider, buildJsonObject { put("characterId", key) })
        if (!result.visible(service)) return null
        if (result.text("id") != key) stale()
        val name = result.text("name")?.takeIf { it.isNotBlank() && it.length <= 512 } ?: invalid(service)
        return CharacterCard(key, name, description = result.text("description").orEmpty().take(16_384),
            scenario = result.text("scenario").orEmpty().take(16_384))
    }

    suspend fun messages(id: String): List<ChatMessage> {
        val messages = session(id)?.messages.orEmpty()
        if (messages.isEmpty()) return emptyList()
        val service = Services.CHAT_HISTORY
        val provider = selected(service) ?: return messages
        val pages = ArrayDeque<List<ChatMessage>>()
        var end = messages.size
        while (end > 0) {
            val start = (end - 200).coerceAtLeast(0)
            val slice = messages.subList(start, end)
            if (selected(service) != provider) stale()
            val result = query(service, id, provider, buildJsonObject {
                put("sessionId", id); put("offset", messages.size - end); put("limit", slice.size)
                put("available", JsonArray(slice.map { JsonPrimitive(it.id) }))
            })
            if (result.text("sessionId") != id) stale()
            val items = result["messages"] as? JsonArray ?: invalid(service)
            if (items.size > slice.size) invalid(service)
            val available = slice.associateBy { it.id }.toMutableMap()
            pages.addFirst(items.map { entry ->
                val row = entry as? JsonObject
                val key = row?.text("id") ?: (entry as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid(service)
                val original = available.remove(key) ?: stale()
                if (row == null || "content" !in row) original
                else original.copy(content = row.text("content") ?: invalid(service))
            })
            end = start
        }
        return pages.flatten()
    }
}
