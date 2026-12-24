package app.tellev.core.plugin.capabilities

import app.tellev.core.memory.*
import app.tellev.core.model.ChatSession
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** The backing records remain available if the user disables the bundled summarizer. */
internal class MemoryLibrary(
    private val service: MemoryService,
    private val files: StDataStore,
    private val hub: PluginHub,
) {
    private fun revision(chat: String, document: MemoryDocument?) = versionOf(buildJsonObject {
        put("chat", chat)
        put("memory", document?.asRecord() ?: JsonNull)
    })

    private fun changed(session: ChatSession, doc: MemoryDocument): Boolean {
        val messages = session.messages.associateBy { it.id }
        return doc.needsRebuild || doc.processed.any { (key, digest) ->
            messages[key]?.let { service.digest(it.content) } != digest
        }
    }

    suspend fun perform(session: ChatSession, p: JsonObject, chatRevision: String): JsonObject {
        val id = session.id
        val mode = MemoryMode.of(session)
        if (p.string("action") == "memory.read") {
            val doc = service.store.read(id)
            val stale = doc != null && (doc.mode != mode?.name || changed(session, doc))
            val vectors = p["includeVectors"] == JsonPrimitive(true)
            return buildJsonObject {
                put("sessionId", id)
                put("revision", revision(chatRevision, doc))
                put("chatRevision", chatRevision)
                put("mode", mode?.name)
                put("needsRebuild", stale)
                put("baselineIds", JsonArray(doc?.baselineIds.orEmpty().map(::JsonPrimitive)))
                put("processedIds", JsonArray(doc?.processed.orEmpty().keys.map(::JsonPrimitive)))
                val rows = doc?.records.orEmpty().filter { !stale || it.manual }
                val offset = p.number("offset", 0).takeIf { it >= 0 } ?: invalid("offset")
                val limit = p.number("limit", 50).takeIf { it in 1..200 } ?: invalid("limit")
                val page = rows.drop(offset).take(limit)
                put("records", JsonArray(page.map { record ->
                    val data = if (vectors) record.asRecord() else JsonObject(record.copy(vector = emptyList()).asRecord() - "vector")
                    portable(data)
                }))
                put("hasMore", offset.toLong() + page.size < rows.size)
                put("total", rows.size)
            }
        }
        if (mode == null || mode == MemoryMode.NONE) invalid("mode")
        return service.editIfIdle {
            val previous = service.store.read(id)
            p.checkRevision(revision(chatRevision, previous))
            if (previous != null && (previous.version != 1 || previous.mode != mode.name)) conflict()
            val replace = "replace" in p && p.flag("replace")
            val removes = if ("deleteIds" in p) p.identifiers("deleteIds") else emptyList()
            if ((replace || removes.isNotEmpty()) && p["confirm"] != JsonPrimitive(true)) {
                throw PluginException("CONFIRMATION_REQUIRED", "confirm")
            }
            if (replace && removes.isNotEmpty()) invalid("deleteIds")
            val fresh = MemoryDocument.empty(mode)
            val base = if (replace) fresh else previous ?: fresh.copy(baselineIds = session.messages.map { it.id }.toSet())
            if (changed(session, base)) conflict()
            val records = base.records.associateByTo(linkedMapOf()) { it.id }
            removes.forEach { if (records.remove(it) == null) notFound() }
            val messages = session.messages.associateBy { it.id }
            val processed = base.processed.toMutableMap()
            val provided = hashSetOf<String>()
            val rows = if ("records" in p) p["records"] as? JsonArray ?: invalid("records") else emptyList()
            if (!replace && removes.isEmpty() && rows.isEmpty()) invalid("records")
            for (raw in rows) {
                val row = (raw as? JsonObject)?.checkedInput() ?: invalid("records")
                val key = row.identifier()
                if (!provided.add(key) || key in removes) invalid("id")
                val next = edit(row, records[key])
                for (source in next.sourceIds) {
                    val message = messages[source] ?: invalid("sourceIds")
                    processed[source] = service.digest(message.content)
                }
                records[key] = next
            }
            val updated = base.copy(records = records.values.toList(), processed = processed, stage = fresh.stage, error = null)
            val current = files.readChatSession(id)
            if (current.id != id || current.storageRevision != session.storageRevision ||
                current.messages != session.messages || MemoryMode.of(current) != mode) conflict()
            currentCoroutineContext().ensureActive()
            if (!service.store.commit(id, previous, updated)) conflict()
            buildJsonObject {
                put("sessionId", id)
                put("count", records.size)
                put("revision", revision(chatRevision, updated))
            }
        }
    }

    private fun edit(row: JsonObject, old: MemoryRecord?): MemoryRecord {
        val base = old ?: MemoryRecord(row.identifier(), "fact", "")
        val value = try {
            base.asRecord().overlay(row).readAs<MemoryRecord>()
        } catch (_: IllegalArgumentException) {
            invalid("records")
        }
        if (value.kind.isBlank() || value.text.isBlank() || value.importance !in 1..5 ||
            value.createdAtMillis < 0 || value.manual && value.sourceIds.isNotEmpty() ||
            value.sourceIds.distinct().size != value.sourceIds.size ||
            value.vector.size > 65_536 || value.vector.any { !it.isFinite() }
        ) invalid("records")
        if ("vector" in row && value.vector.isNotEmpty()) {
            val target = hub.resolveProviderId(Services.MEMORY_EMBED, MEMORY_ACTOR) ?: invalid("vector")
            val index = service.embedding.index(target)
            if (row.optionalString("vectorProvider")?.let { it != index } == true) invalid("vectorProvider")
            return value.copy(vectorProvider = index)
        }
        if (base.text != value.text || "vector" in row) return value.copy(vector = emptyList(), vectorProvider = "")
        return value.copy(vectorProvider = base.vectorProvider)
    }
}
