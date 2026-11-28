package app.tellev.core.storage

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonPrimitive

/**
 * Applies only fields changed by this operation. A stale unrelated field is never copied back.
 * Concurrent edits of the same field fail explicitly.
 *
 * Message order is merged by stable identity. A local mutation may append messages at the
 * tail and/or delete messages it started from, and its surviving messages keep their relative
 * order. Insertions and deletions already stored by another writer (for example an extension
 * creating or deleting floors while a reply is generated) survive at their stored position:
 * stored insertions keep their place, stored deletions are not resurrected, and local appends
 * go after every stored floor. A local middle insertion or reorder of a surviving message, a
 * duplicate id, or an edit racing with a deletion on the other side still fails explicitly:
 * no total order can be derived from those without guessing.
 * Message identity is stable across deletion/reordering; an array index is never an identity.
 */
fun applyChatSessionMutation(base: ChatSession, desired: ChatSession, current: ChatSession): ChatSession {
    require(base.id == desired.id && base.id == current.id) { "A chat mutation cannot change ownership" }
    require(base.characterId == desired.characterId && base.groupId == desired.groupId) { "A chat mutation cannot move storage owners" }
    val beforeIds = base.messages.map { it.id }
    val afterIds = desired.messages.map { it.id }
    val currentIds = current.messages.map { it.id }
    require(beforeIds.distinct().size == beforeIds.size && afterIds.distinct().size == afterIds.size && currentIds.distinct().size == currentIds.size) {
        "Duplicate stable message IDs"
    }
    val before = base.messages.associateBy { it.id }
    val after = desired.messages.associateBy { it.id }
    val present = current.messages.associateBy { it.id }
    (before.keys intersect after.keys).forEach { id ->
        check(before[id] == after[id] || id in present) { "Message was removed before modification: $id" }
    }
    val order = when {
        afterIds == beforeIds -> currentIds
        currentIds == beforeIds || currentIds == afterIds -> afterIds
        else -> mergeConcurrentMessageOrder(beforeIds, afterIds, currentIds, base.id)
    }
    // A deletion conflicts with a concurrent edit of the deleted object.
    (before.keys - after.keys).forEach { id ->
        val live = present[id]
        check(live == null || sameMessageForDeletion(before.getValue(id), live)) { "Message changed before deletion: $id" }
    }
    val messages = order.map { id ->
        if (before[id] == after[id]) return@map present.getValue(id)
        if (present[id] == before[id] || present[id] == after[id]) return@map after.getValue(id)
        check(before[id] != null && after[id] != null && present[id] != null) { "Message was removed or replaced: $id" }
        // `raw.mes` is an import snapshot; FileStDataStore writes `content` over it.
        // Generation changes content without refreshing raw, whereas TavernHelper changes
        // both. Compare the authoritative text on all sides of the disk round trip so
        // this cache cannot manufacture a conflict after an ordered generation commit.
        val normalizeRawText = listOf(before.getValue(id), after.getValue(id), present.getValue(id))
            .map { it.raw["mes"] }.distinct().size > 1
        fun normalizedRaw(message: ChatMessage): JsonObject {
            val emptyUpstreamSelection = message.raw["swipes"] == JsonArray(emptyList()) &&
                message.swipes.isEmpty() && "mes" !in message.raw && message.content.isEmpty()
            return if (normalizeRawText && !emptyUpstreamSelection)
                JsonObject(message.raw + ("mes" to JsonPrimitive(message.content))) else message.raw
        }
        val old = before.getValue(id)
        val desiredMessage = after.getValue(id)
        val live = present.getValue(id)
        fun <T> value(a: T, b: T, c: T, field: String): T {
            if (a == b) return c
            if (c == a || c == b) return b
            error("Conflicting stale update at message[$id].$field")
        }
        fun array(a: List<JsonElement>, b: List<JsonElement>, c: List<JsonElement>, field: String): List<JsonElement> {
            if (a == b) return c
            if (c == a || c == b) return b
            val path = "message[$id].$field"
            return (mergeChangedFields(JsonArray(a), JsonArray(b), JsonArray(c), path, setOf(path)) as JsonArray).toList()
        }
        // Merge typed fields in place. Large MVU trees stay JsonElements instead
        // of being encoded/decoded three times as complete ChatMessage objects.
        live.copy(
            role = value(old.role, desiredMessage.role, live.role, "role"),
            name = value(old.name, desiredMessage.name, live.name, "name"),
            content = value(old.content, desiredMessage.content, live.content, "content"),
            createdAtMillis = value(old.createdAtMillis, desiredMessage.createdAtMillis, live.createdAtMillis, "createdAtMillis"),
            isHidden = value(old.isHidden, desiredMessage.isHidden, live.isHidden, "isHidden"),
            swipeIndex = value(old.swipeIndex, desiredMessage.swipeIndex, live.swipeIndex, "swipeIndex"),
            swipes = if (old.swipes == desiredMessage.swipes) live.swipes else array(
                old.swipes.map(::JsonPrimitive), desiredMessage.swipes.map(::JsonPrimitive), live.swipes.map(::JsonPrimitive), "swipes",
            ).map { it.jsonPrimitive.content },
            attachments = value(old.attachments, desiredMessage.attachments, live.attachments, "attachments"),
            metadata = mergeChangedFields(old.metadata, desiredMessage.metadata, live.metadata, "message[$id].metadata")!!.jsonObject,
            raw = mergeChangedFields(normalizedRaw(old), normalizedRaw(desiredMessage), normalizedRaw(live), "message[$id].raw")!!.jsonObject,
            variables = array(old.variables, desiredMessage.variables, live.variables, "variables"),
            swipeInfo = array(old.swipeInfo, desiredMessage.swipeInfo, live.swipeInfo, "swipeInfo"),
            isEjsProcessed = array(old.isEjsProcessed, desiredMessage.isEjsProcessed, live.isEjsProcessed, "isEjsProcessed"),
            variablesInitialized = array(old.variablesInitialized, desiredMessage.variablesInitialized, live.variablesInitialized, "variablesInitialized"),
        )
    }
    // Header mutations must never serialize (or deserialize) the message bodies.
    // Copying the typed result also preserves object identity for unchanged floors.
    fun scalar(before: String, after: String, present: String, field: String): String {
        if (before == after) return present
        if (present == before || present == after) return after
        error("Conflicting stale update at chat[${base.id}].$field")
    }
    return current.copy(
        title = scalar(base.title, desired.title, current.title, "title"),
        messages = if (base.messages === desired.messages) current.messages else messages,
        metadata = mergeChangedFields(base.metadata, desired.metadata, current.metadata, "chat[${base.id}].metadata")!!.jsonObject,
        rawHeader = mergeChangedFields(base.rawHeader, desired.rawHeader, current.rawHeader, "chat[${base.id}].rawHeader")!!.jsonObject,
    )
}

private val typedMessageRawKeys = setOf(
    "_tellev_message_id", "name", "is_user", "is_system", "is_hidden", "role", "send_date", "mes", "content",
    "extra", "swipes", "swipe_id", "variables", "swipe_info", "is_ejs_processed", "variables_initialized", "attachments",
)

private fun sameMessageForDeletion(before: ChatMessage, present: ChatMessage): Boolean {
    if (before == present) return true
    val beforeMetadata = before.metadata - "tellev_regex_normal_versions"
    val presentMetadata = present.metadata - "tellev_regex_normal_versions"
    val expectedMetadata = if (before.role == MessageRole.System && "type" !in beforeMetadata) {
        beforeMetadata + ("type" to JsonPrimitive("narrator"))
    } else beforeMetadata
    return (beforeMetadata == presentMetadata || expectedMetadata == presentMetadata) &&
        before.raw.filterKeys { it !in typedMessageRawKeys } == present.raw.filterKeys { it !in typedMessageRawKeys } &&
        before.copy(metadata = present.metadata, raw = present.raw) == present
}

/**
 * Message order for a mutation whose local structure changed while another writer also
 * changed the stored structure. The stored structure wins on order and deletions; local
 * additions are appended only when they are a pure tail append. Anything that would need
 * a guessed position (middle insertion, reordering of surviving ids) remains a conflict.
 */
private fun mergeConcurrentMessageOrder(
    beforeIds: List<String>,
    afterIds: List<String>,
    currentIds: List<String>,
    chatId: String,
): List<String> {
    val beforeSet = beforeIds.toSet()
    val afterSet = afterIds.toSet()
    val addedByDesired = afterIds.filterNot { it in beforeSet }
    val removedByDesired = beforeIds.filterNot { it in afterSet }.toSet()
    // A surviving id keeps its relative order, and every local addition must be at the
    // tail; otherwise its intended position among the other writer's insertions is unknown.
    check(
        afterIds.filter { it in beforeSet } == beforeIds.filter { it in afterSet } &&
            afterIds.takeLast(addedByDesired.size) == addedByDesired,
    ) { "Concurrent message insertion, deletion or reordering in chat $chatId" }
    val currentSet = currentIds.toSet()
    return buildList(currentIds.size + addedByDesired.size) {
        for (id in currentIds) if (id !in removedByDesired) add(id)
        // A current-only id normally cannot collide with a local addition; skip instead of
        // duplicating, and let the per-message merge decide whether the contents agree.
        for (id in addedByDesired) if (id !in currentSet) add(id)
    }
}

/** Small, unambiguous operation fingerprint; immutable merge bases stay in memory. */
fun chatSessionMutationPayload(base: ChatSession, desired: ChatSession): JsonObject {
    val json = Json { encodeDefaults = true }
    fun change(before: JsonElement?, after: JsonElement?, present: Boolean): JsonObject = buildJsonObject {
        put("present", present)
        when {
            !present -> Unit
            before is JsonObject && after is JsonObject -> put("objectPatch", buildJsonObject {
                for (key in before.keys + after.keys) if (before[key] != after[key]) {
                    put(key, change(before[key], after[key], key in after))
                }
            })
            before is JsonArray && after is JsonArray && before.size == after.size -> put("arrayPatch", buildJsonObject {
                for (index in after.indices) if (before[index] != after[index]) {
                    put(index.toString(), change(before[index], after[index], true))
                }
            })
            else -> after?.let { put("value", it) }
        }
    }
    fun changes(before: JsonObject, after: JsonObject): JsonObject = buildJsonObject {
        for (key in before.keys + after.keys) {
            if (before[key] == after[key]) continue
            // This describes the fingerprint only; business-array conflict
            // semantics remain in applyChatSessionMutation, not in this delta.
            put(key, change(before[key], after[key], key in after))
        }
    }
    return buildJsonObject {
        put("header", changes(
            json.encodeToJsonElement(ChatSession.serializer(), base.copy(messages = emptyList())).jsonObject,
            json.encodeToJsonElement(ChatSession.serializer(), desired.copy(messages = emptyList())).jsonObject,
        ))
        if (base.messages !== desired.messages) {
            val previous = base.messages.associateBy { it.id }
            if (base.messages.map { it.id } != desired.messages.map { it.id }) {
                put("order", JsonArray(desired.messages.map { JsonPrimitive(it.id) }))
            }
            put("messages", buildJsonObject {
                for (message in desired.messages) {
                    val old = previous[message.id]
                    if (old == message) continue
                    put(message.id, changes(
                        old?.let { json.encodeToJsonElement(ChatMessage.serializer(), it).jsonObject } ?: JsonObject(emptyMap()),
                        json.encodeToJsonElement(ChatMessage.serializer(), message).jsonObject,
                    ))
                }
            })
        }
    }
}

private fun mergeChangedFields(before: JsonElement?, after: JsonElement?, current: JsonElement?, path: String,
    swipeFields: Set<String> = emptySet()): JsonElement? {
    if (before == after) return current
    if (current == before || current == after) return after
    if (before is JsonObject && after is JsonObject && current is JsonObject) {
        val fields = current.toMutableMap()
        (before.keys + after.keys).forEach { key ->
            val value = mergeChangedFields(before[key], after[key], current[key], "$path.$key", swipeFields)
            if (value == null) fields.remove(key) else fields[key] = value
        }
        return JsonObject(fields)
    }
    if (path in swipeFields && before is JsonArray && after is JsonArray && current is JsonArray) {
        val size = when {
            after.size == before.size -> current.size
            current.size == before.size || current.size == after.size -> after.size
            else -> error("Concurrent swipe structure changes at $path")
        }
        for (i in size until maxOf(before.size, after.size, current.size)) {
            check(after.getOrNull(i) == before.getOrNull(i) || current.getOrNull(i) == before.getOrNull(i) || after.getOrNull(i) == current.getOrNull(i)) {
                "Swipe was removed during modification at $path[$i]"
            }
        }
        return JsonArray(List(size) { i ->
            mergeChangedFields(before.getOrNull(i), after.getOrNull(i), current.getOrNull(i), "$path[$i]")
                ?: error("Missing swipe at $path[$i]")
        })
    }
    error("Conflicting stale update at $path")
}
