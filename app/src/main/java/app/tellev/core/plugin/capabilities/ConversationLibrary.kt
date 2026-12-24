package app.tellev.core.plugin.capabilities

import app.tellev.core.model.withRegeneratedSwipe
import app.tellev.core.model.MessageReasoning
import app.tellev.core.model.withGenerationReasoning
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.core.extension.ExternalChatWritePort
import app.tellev.core.extension.VariableStore
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.Attachment
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import java.nio.file.Files
import java.nio.file.Path
import app.tellev.core.model.ChatSession
import app.tellev.core.memory.MemoryMode
import app.tellev.core.memory.MemoryService
import app.tellev.core.memory.withMemoryMode
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.domainPermissions
import app.tellev.core.plugin.builtin.ChatEngineCommand
import app.tellev.core.plugin.builtin.ChatEditor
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
    private val hub: PluginHub,
    private val onCommitted: (ChatSession, ChatSession) -> Unit = { _, _ -> },
    memory: MemoryService? = null,
) : LibraryOperation {
    private val memories = memory?.let { MemoryLibrary(it, store, hub) }
    private val writes = setOf("message.edit", "message.append", "message.swipe", "message.delete", "variable.set", "variable.delete", "rename", "memory.select", "memory.commit")

    override fun permissions(p: JsonObject): Set<PluginPermission> = when (p.string("action")) {
        "list", "current", "history", "variable.get" -> setOf(CHAT_READ)
        "apply" -> setOf(CHAT_READ, CHAT_WRITE) + domainPermissions(Services.CHAT_ENGINE, p.obj("command"))
        "memory.read" -> setOf(CHAT_READ, STORAGE)
        "memory.select", "memory.commit" -> setOf(CHAT_READ, CHAT_WRITE, STORAGE)
        "attachment.read" -> setOf(CHAT_READ, MEDIA)
        in writes -> if ("attachments" in p) setOf(CHAT_READ, CHAT_WRITE, MEDIA) else setOf(CHAT_READ, CHAT_WRITE)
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
        if (attachments.isNotEmpty()) put("attachments", PluginAwarePromptEngine.serializeAttachments(attachments))
    }

    /** Only an engine handling a routed command can delegate live-state mutations. No recursive generation. */
    suspend fun apply(ctx: PluginCallContext, p: JsonObject): JsonObject {
        val engine = ctx.callerPluginId
        if (ctx.callChain.dropLast(1).lastOrNull() != "$engine:${Services.CHAT_ENGINE}") {
            throw PluginException("PERMISSION_DENIED", "chat.engine")
        }
        val command = p.obj("command")
        if (command.string("action").trim().lowercase() !in setOf(
                "selectcharacter", "deselectcharacter", "switchsession", "createsession", "renamesession",
                "deletesessions", "swipemessage", "editmessage", "replacetext", "deletemessage", "selectpreset", "selectpersona",
            )
        ) invalid("command")
        val snapshot = live.current()
        if (ctx.sessionId != null && snapshot.session?.id != ctx.sessionId) throw PluginException("SESSION_CHANGED", "sessionId")
        val parsed = ChatEngineCommand.parse(ctx, command, snapshot)
        val accepted = withContext(ChatEditor(ctx)) { with(live) { snapshot.execute(parsed) } }
        return JsonObject(parsed.result(accepted) + ("engine" to JsonPrimitive(engine)))
    }

    override suspend fun perform(p: JsonObject, ctx: PluginCallContext): JsonObject {
        val sessionId = ctx.sessionId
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
        if (sessionId != null && id != sessionId) throw PluginException("STALE_SESSION", "sessionId")
        if (action in writes && current.session?.id == id && current.isGenerating) conflict()
        port?.quiesce(id)
        val base = store.readChatSession(id)
        if (base.id != id) notFound()
        val rev = base.revision()
        if (action == "memory.read" || action == "memory.commit") {
            return memories?.perform(base, p, rev) ?: throw PluginException("UNAVAILABLE", "memory")
        }
        val local = base.metadata["variables"] as? JsonObject ?: JsonObject(emptyMap())
        if (action == "variable.get") return buildJsonObject {
            put("value", portable(local[key] ?: JsonNull)); put("revision", rev)
        }
        if (action == "attachment.read") {
            val message = base.messages.singleOrNull { it.id == p.identifier("messageId") } ?: notFound()
            val file = message.attachments.singleOrNull { it.id == p.identifier("attachmentId") } ?: notFound()
            return hub.chatImages?.open(ctx.callerPluginId, file) ?: notFound()
        }
        if (action == "history") {
            val rows = p.page(base.messages.map { it.publicMessage() })
            return JsonObject(rows + mapOf("sessionId" to JsonPrimitive(id), "revision" to JsonPrimitive(rev)))
        }
        p.checkRevision(rev)
        val created = mutableListOf<Path>()
        var saved = false
        suspend fun attachments(previous: List<Attachment>): List<Attachment> {
            if ("attachments" !in p) return previous
            val rows = p["attachments"] as? JsonArray ?: invalid("attachments")
            return hub.chatImages?.receive(ctx.callerPluginId, rows, created) ?: invalid("attachments")
        }
        try {
            val desired = when (action) {
                "memory.select" -> {
                    if (!p.flag("confirm")) throw PluginException("CONFIRMATION_REQUIRED", "confirm")
                    if (MemoryMode.of(base) != null) conflict()
                    val mode = MemoryMode.entries.firstOrNull { it.name == p.string("mode") } ?: invalid("mode")
                    base.withMemoryMode(mode)
                }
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
                        items[index] = old.copy(content = content, swipes = swipes, attachments = attachments(old.attachments))
                    }
                    base.copy(messages = items)
                }
                "message.swipe" -> {
                    val previous = base.messages.lastOrNull() ?: notFound()
                    if (previous.id != p.identifier("messageId") || previous.swipeIndex != p.number("swipeIndex", -1)) conflict()
                    if (previous.role !in setOf(MessageRole.Character, MessageRole.Assistant)) invalid("role")
                    if ("attachments" in p) invalid("attachments")
                    val content = p.string("content").takeIf(String::isNotBlank) ?: invalid("content")
                    val reasoning = p.optionalString("reasoning").orEmpty()
                    val next = previous.withRegeneratedSwipe(content).withGenerationReasoning(
                        MessageReasoning.Parts(content, reasoning), content, reasoning, p.optionalString("finishReason"), true,
                    )
                    base.copy(messages = base.messages.dropLast(1) + CharacterRegexApplier.markNormalProcessed(next))
                }
                "message.append" -> {
                    val role = MessageRole.entries.firstOrNull { it.name.equals(p.string("role"), true) } ?: invalid("role")
                    val message = ChatMessage(
                        UUID.randomUUID().toString(), role, p.string("name"), p.string("content"), System.currentTimeMillis(),
                        attachments = attachments(emptyList()),
                    )
                    base.copy(messages = base.messages + message)
                }
                else -> invalid("action")
            }
            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) {
                val committed = store.commitChatMutation(base, desired, expectedRevision = base.storageRevision)
                saved = true
                if (action.startsWith("message.")) onCommitted(base, committed)
                port?.notifyWritten(id)
                buildJsonObject {
                    put("sessionId", id); put("revision", committed.revision())
                    if (action == "message.append") put("messageId", committed.messages.last().id)
                    if (action == "message.swipe") {
                        put("messageId", committed.messages.last().id)
                        put("swipeIndex", committed.messages.last().swipeIndex)
                    }
                }
            }
        } finally {
            if (!saved) for (file in created) runCatching { Files.deleteIfExists(file) }
        }
    }
}
