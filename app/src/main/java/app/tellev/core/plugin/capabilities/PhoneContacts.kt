package app.tellev.core.plugin.capabilities

import app.tellev.core.plugin.PluginException
import app.tellev.core.storage.StDataStore
import app.tellev.core.wechat.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Generation is a proposal. The consumer chooses whether and how to commit it. */
internal class PhoneContacts(
    private val disk: StDataStore,
    private val store: WechatStore,
    private val current: (String) -> Boolean,
) {
    private fun checkActive(id: String) {
        if (!current(id)) throw PluginException("STALE_SESSION", "sessionId")
    }

    private data class Source(val id: String, val contacts: List<WxContact>)

    private suspend fun previous(id: String): Source? {
        val card = disk.readChatSession(id).characterId?.takeIf(String::isNotBlank) ?: return null
        val others = disk.listChatSessionSummaries(card).sortedByDescending { it.lastMessageAtMillis }
        for (other in others) {
            checkActive(id)
            if (store.sameDocument(id, other.id)) continue
            val contacts = store.read(other.id).contacts
            if (contacts.any { it.source == "ai" }) return Source(other.id, contacts)
        }
        return null
    }

    private fun token(id: String, current: WechatData, source: Source) = versionOf(buildJsonArray {
        add(id)
        add(source.id)
        add(JsonArray(current.contacts.map { it.asRecord() }))
        add(JsonArray(source.contacts.map { it.asRecord() }))
    })

    suspend fun call(id: String, p: JsonObject): JsonObject {
        checkActive(id)
        return when (p.string("action")) {
            "contacts.previous" -> {
                val source = previous(id)
                val target = store.read(id)
                checkActive(id)
                buildJsonObject {
                    put("count", source?.contacts?.size ?: 0)
                    if (source != null) put("token", token(id, target, source))
                }
            }
            "contacts.inherit" -> inherit(id, p)
            "contacts.merge" -> merge(id, p)
            else -> invalid("action")
        }
    }

    private suspend fun inherit(id: String, p: JsonObject): JsonObject {
        if (!p.flag("confirmed")) invalid("confirmed")
        val source = previous(id) ?: conflict()
        p.checkRevision(token(id, store.read(id), source), "token")
        checkActive(id)
        val task = currentCoroutineContext()
        var copies = emptyList<WxContact>()
        var committed = false
        var applied = false
        try {
            // Track the copies even if cancellation arrives on the return to the caller.
            withContext(NonCancellable) {
                copies = WechatContactInherit.copyAvatarFiles(disk.layout.root.toFile(), source.contacts)
            }
            task.ensureActive()
            val saved = store.patchFrom(id, source.id) { target, original ->
                if (source.contacts != original.contacts) conflict()
                p.checkRevision(token(id, target, source), "token")
                checkActive(id)
                task.ensureActive()
                applied = true
                target.copy(contacts = WechatContactInherit.mergeInto(target.contacts, copies))
            }
            if (!applied) notFound()
            committed = true
            return result(saved, copies.size)
        } finally {
            // pruneMedia also checks live and recoverable phones if the commit raced cancellation.
            if (copies.isNotEmpty() && !committed) prune(copies)
        }
    }

    private suspend fun merge(id: String, p: JsonObject): JsonObject {
        val replace = when (p.string("mode")) {
            "APPEND_NEW" -> false
            "REPLACE_ALL" -> true
            else -> invalid("mode")
        }
        if (replace && !p.flag("confirmed")) invalid("confirmed")
        val proposals = (p["contacts"] as? JsonArray)?.takeIf { it.isNotEmpty() } ?: invalid("contacts")
        val incoming = proposals.map { item ->
            val record = (item as? JsonObject)?.checkedInput() ?: invalid("contacts")
            if (record.keys.any { it.endsWith("Path", true) || it.endsWith("Paths", true) } ||
                record.identifier() == WX_ME || record.string("nickname").isBlank()
            ) invalid("contacts")
            if (!record.optionalString("characterId").isNullOrBlank()) record.identifier("characterId")
            try {
                record.readAs<WxContact>().copy(source = "ai")
            } catch (_: IllegalArgumentException) {
                invalid("contacts")
            }
        }
        var old: List<WxContact>? = null
        val task = currentCoroutineContext()
        val saved = store.patch(id) { data ->
            p.checkRevision(versionOf(data.asRecord()))
            val next = if (replace) WechatContactMerge.replaceAllContacts(data, incoming)
                else WechatContactMerge.appendNewContacts(data, incoming)
            checkActive(id)
            task.ensureActive()
            old = data.contacts
            next
        }
        val before = old ?: notFound()
        if (replace) prune(before)
        return result(saved, saved.contacts.size - if (replace) 0 else before.size)
    }

    private suspend fun prune(contacts: List<WxContact>) = withContext(NonCancellable) {
        val paths = contacts.flatMap { listOf(it.avatarPath, it.avatarOriginalPath) }
            .filterTo(mutableSetOf()) { it.startsWith("user/avatars/") }
        // An unreadable archive prevents file cleanup. The committed phone remains valid.
        if (paths.isNotEmpty()) runCatching { store.pruneMedia(paths) }
        Unit
    }

    private fun result(data: WechatData, changed: Int) = buildJsonObject {
        put("ok", true)
        put("count", data.contacts.size)
        put("applied", changed)
        put("revision", versionOf(data.asRecord()))
    }
}
