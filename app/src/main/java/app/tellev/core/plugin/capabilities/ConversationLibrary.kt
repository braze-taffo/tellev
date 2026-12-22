package app.tellev.core.plugin.capabilities

import app.tellev.core.extension.ExternalChatWritePort
import app.tellev.core.extension.VariableStore
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.builtin.LiveChatStateBridge
import app.tellev.core.storage.StDataStore
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Session changes use the same quiesce / commit / re-adopt barrier as the virtual API. */
internal class ConversationLibrary(
    private val store: StDataStore,
    private val live: LiveChatStateBridge,
    private val variables: VariableStore?,
    private val port: ExternalChatWritePort?,
    private val onCommitted: (ChatSession, ChatSession) -> Unit = { _, _ -> },
) : LibraryOperation {
    private val writes = setOf("message.edit", "message.append", "message.delete", "variable.set", "variable.delete", "rename")

    override fun permissions(p: JsonObject): Set<PluginPermission> = when (p.string("action")) {
        "list", "current", "history", "variable.get" -> setOf(CHAT_READ)
        in writes -> setOf(CHAT_READ, CHAT_WRITE)
        else -> invalid("action")
    }

    // A JSONL round-trip populates raw header/message fields that aren't present in
    // the commit result. The journal receipt identifies the same write on both sides.
    private fun ChatSession.revision(): String {
        if (storageRevision == 0L) return versionOf(asRecord())
        return versionOf(buildJsonObject {
            put("sessionId", id)
            put("revision", storageRevision)
        })
    }
    private fun ChatMessage.publicMessage() = buildJsonObject {
        put("id", id); put("role", role.name.lowercase()); put("name", name)
        put("content", content); put("createdAtMillis", createdAtMillis); put("swipeIndex", swipeIndex)
        put("isHidden", isHidden)
        put("swipes", JsonArray(swipes.map(::JsonPrimitive)))
        put("variables", portable(JsonArray(variables)))
    }

    override suspend fun perform(p: JsonObject, sessionId: String?): JsonObject {
        val action = p.string("action")
        if (action == "list") {
            val character = if ("characterId" in p) p.identifier("characterId") else null
            return p.page(store.listChatSessionSummaries(characterId = character).map { summary ->
                buildJsonObject {
                    put("id", summary.id); put("title", summary.title)
                    put("messageCount", summary.messageCount); put("lastMessageAtMillis", summary.lastMessageAtMillis)
                }
            })
        }
        val variable = action.startsWith("variable.")
        val key = if (variable) p.identifier("key") else ""
        if (variable && p.optionalString("scope") == "global") {
            val globals = variables ?: throw PluginException("UNAVAILABLE", "variables")
            currentCoroutineContext().ensureActive()
            when (action) {
                "variable.set" -> globals.setGlobal(key, p.string("value"))
                "variable.delete" -> globals.deleteGlobal(key)
            }
            return buildJsonObject { put("value", globals.getGlobal(key)?.let(::JsonPrimitive) ?: JsonNull) }
        }
        if (variable && p.optionalString("scope") !in listOf(null, "local")) invalid("scope")
        val current = live.current()
        if (action == "current") return buildJsonObject {
            put("sessionId", current.session?.id.orEmpty()); put("generating", current.isGenerating)
        }
        val id = when {
            "sessionId" in p -> p.identifier("sessionId")
            !sessionId.isNullOrBlank() -> buildJsonObject { put("id", sessionId) }.identifier()
            else -> current.session?.id ?: notFound()
        }
        if (action in writes && current.session?.id == id && current.isGenerating) conflict()
        port?.quiesce(id)
        val base = store.readChatSession(id)
        if (base.id != id) notFound()
        val rev = base.revision()
        val local = base.metadata["variables"] as? JsonObject ?: JsonObject(emptyMap())
        if (action == "variable.get") return buildJsonObject {
            put("value", portable(local[key] ?: JsonNull)); put("revision", rev)
        }
        if (action == "history") {
            val rows = p.page(base.messages.map { it.publicMessage() })
            return JsonObject(rows + mapOf("sessionId" to JsonPrimitive(id), "revision" to JsonPrimitive(rev)))
        }
        p.checkRevision(rev)
        val desired = when (action) {
            "rename" -> base.copy(title = p.string("title").trim().takeIf { it.isNotBlank() } ?: invalid("title"))
            "variable.set", "variable.delete" -> {
                val next = if (action == "variable.set") local + (key to (p["value"]?.checkedInput() ?: invalid("value")))
                    else local - key
                base.copy(metadata = JsonObject(base.metadata + ("variables" to JsonObject(next))))
            }
            "message.edit", "message.delete" -> {
                val message = p.identifier("messageId")
                val index = base.messages.indexOfFirst { it.id == message }.takeIf { it >= 0 } ?: notFound()
                val items = base.messages.toMutableList()
                if (action == "message.delete") {
                    if (!p.flag("confirm")) throw PluginException("CONFIRMATION_REQUIRED", "confirm")
                    items.removeAt(index)
                } else {
                    val old = items[index]
                    val content = p.string("content")
                    val swipes = old.swipes.mapIndexed { i, s -> if (i == old.swipeIndex) content else s }
                    items[index] = old.copy(content = content, swipes = swipes)
                }
                base.copy(messages = items)
            }
            "message.append" -> {
                val role = MessageRole.entries.firstOrNull { it.name.equals(p.string("role"), true) } ?: invalid("role")
                val message = ChatMessage(UUID.randomUUID().toString(), role, p.string("name"), p.string("content"), System.currentTimeMillis())
                base.copy(messages = base.messages + message)
            }
            else -> invalid("action")
        }
        currentCoroutineContext().ensureActive()
        val committed = store.commitChatMutation(base, desired, expectedRevision = base.storageRevision)
        if (action.startsWith("message.")) onCommitted(base, committed)
        withContext(NonCancellable) { port?.notifyWritten(id) }
        return buildJsonObject { put("sessionId", id); put("revision", committed.revision()) }
    }
}
