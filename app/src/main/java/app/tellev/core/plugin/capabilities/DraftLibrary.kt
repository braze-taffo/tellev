package app.tellev.core.plugin.capabilities

import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.storage.StDataStore
import app.tellev.feature.creation.*
import java.util.Base64
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** Edits share the editor's revision lock and publication checks. Imported merge bases stay host-owned. */
internal class DraftLibrary(
    private val store: StDataStore,
    private val drafts: CreationRepository,
    private val library: ContentLibrary,
) : LibraryOperation {
    override fun permissions(p: JsonObject): Set<PluginPermission> = buildSet {
        add(CREATION_READ)
        when (p.string("action")) {
            "list", "read", "source.read", "cover.read" -> Unit
            "create", "update", "delete", "source.write", "cover.write" -> add(CREATION_WRITE)
            "fromCharacter" -> { add(CREATION_WRITE); add(CHARACTER_READ) }
            "fromWorldBook" -> { add(CREATION_WRITE); add(WORLDBOOK_READ) }
            "publish" -> {
                add(CREATION_WRITE)
                when (p.string("kind")) {
                    "character" -> { add(CHARACTER_WRITE); add(CHARACTER_READ) }
                    "worldbook" -> { add(WORLDBOOK_WRITE); add(WORLDBOOK_READ) }
                    else -> invalid("kind")
                }
            }
            else -> invalid("action")
        }
    }

    private fun CreationSession.view() = JsonObject(asRecord().filterKeys {
        it !in setOf("originalCard", "originalBook", "referenceBook", "additionalReferenceBooks",
            "referenceSourceIds", "coverSha256", "sourceSha256")
    } + ("lore" to JsonArray(lore.map { JsonObject(it.asRecord() - "originalEntry") })))

    private fun CreationSession.edit(changes: JsonObject): CreationSession {
        val patch = changes.checkedInput().only("card", "worldName", "lore", "turns", "allowAgentLoreEdits", "advancedExtensions")
        val updated = asRecord().overlay(patch).readAs<CreationSession>()
        val existing = lore.filter { it.id.isNotBlank() }.associateBy { it.id }
        val keys = updated.lore.map { it.id }.filter { it.isNotBlank() }
        if (keys.distinct().size != keys.size) invalid("lore.id")
        val merged = updated.lore.mapIndexed { index, entry ->
            val old = if (entry.id.isBlank()) lore.getOrNull(index)?.takeIf { it.id.isBlank() } else existing[entry.id]
            if (entry.originalEntry != null && entry.originalEntry != old?.originalEntry) invalid("originalEntry")
            entry.copy(originalEntry = old?.originalEntry)
        }
        return updated.copy(lore = merged, updatedAt = System.currentTimeMillis())
    }

    private suspend fun store(session: CreationSession, expected: String?): JsonObject {
        currentCoroutineContext().ensureActive()
        val version = drafts.saveCurrent(session, expected)
        return buildJsonObject { put("id", session.id); put("revision", version) }
    }

    override suspend fun perform(p: JsonObject, ctx: PluginCallContext): JsonObject {
        val action = p.string("action")
        when (action) {
            "list" -> return p.page(drafts.list().map { summary -> buildJsonObject {
                put("id", summary.id)
                put("kind", summary.kind.name.lowercase())
                put("title", if (summary.kind == CreationKind.Character) summary.cardName else summary.worldName)
                put("updatedAt", summary.updatedAt)
                put("turns", summary.turnsCount)
                put("entries", summary.loreCount)
            } })
            "create" -> {
                val kind = CreationKind.entries.firstOrNull { it.name.equals(p.string("kind"), true) } ?: invalid("kind")
                val initial = CreationSession(kind = kind)
                return store(if ("data" in p) initial.edit(p.obj("data")) else initial, null)
            }
            "fromCharacter" -> return store(CreationSession.fromCharacter(store.readCharacter(p.identifier())), null)
            "fromWorldBook" -> return store(CreationSession.fromWorldBook(store.readWorldBook(p.identifier())), null)
        }
        val id = p.identifier()
        val (draft, revision) = drafts.snapshot(id)
        when (action) {
            "read" -> return buildJsonObject {
                put("revision", revision)
                put("data", portable(draft.view()))
            }
            "source.read" -> return buildJsonObject {
                put("text", if (draft.sourceSha256.isBlank()) "" else drafts.readSource(id, draft.sourceSha256))
            }
            "cover.read" -> return buildJsonObject {
                put("base64", if (draft.coverSha256.isBlank()) "" else
                    Base64.getEncoder().encodeToString(drafts.readCover(id, draft.coverSha256)))
            }
        }
        p.checkRevision(revision)
        currentCoroutineContext().ensureActive()
        return when (action) {
            "update" -> store(draft.edit(p.obj("patch")), revision)
            "delete" -> {
                if (!p.flag("confirm")) throw PluginException("CONFIRMATION_REQUIRED", "confirm")
                drafts.deleteCurrent(id, revision)
                idResult(id)
            }
            "source.write" -> {
                val text = p.string("text")
                if (text.length > 4_000_000) invalid("text")
                val (hash, length) = drafts.saveSource(id, text)
                store(draft.copy(sourceSha256 = hash, sourceLength = length, sourceCursor = 0,
                    sourceName = p.optionalString("name").orEmpty(), updatedAt = System.currentTimeMillis()), revision)
            }
            "cover.write" -> {
                val hash = drafts.saveCover(id, Base64.getDecoder().decode(p.string("base64")))
                store(draft.copy(coverSha256 = hash, updatedAt = System.currentTimeMillis()), revision)
            }
            "publish" -> {
                val kind = draft.kind.name.lowercase()
                if (p.string("kind") != kind) invalid("kind")
                val prepared = draft.withArtifactId()
                if (draft.savedArtifactId.isNotBlank()) {
                    p.checkRevision(versionOf(library.readDocument(kind, draft.savedArtifactId)), "artifactRevision")
                }
                val artifact = drafts.publishArtifact(prepared, store) {
                    currentCoroutineContext().ensureActive()
                    if (drafts.snapshot(id).revision != revision) conflict()
                }
                val result = store(prepared, revision)
                JsonObject(result + ("artifactId" to JsonPrimitive(artifact)))
            }
            else -> invalid("action")
        }
    }
}
