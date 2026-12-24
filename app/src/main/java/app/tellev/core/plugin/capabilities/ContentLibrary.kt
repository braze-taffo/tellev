package app.tellev.core.plugin.capabilities

import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.model.*
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.storage.CharacterExporter
import app.tellev.core.storage.CharacterImporter
import app.tellev.core.storage.StDataStore
import app.tellev.core.storage.codec.PresetCodec
import app.tellev.core.storage.codec.WorldBookCodec
import java.nio.file.Paths
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

internal val libraryJson = Json { encodeDefaults = true }
internal inline fun <reified T> T.asRecord(): JsonObject = libraryJson.encodeToJsonElement(this).jsonObject
internal inline fun <reified T> JsonObject.readAs(): T = libraryJson.decodeFromJsonElement(this)
internal fun idResult(id: String) = buildJsonObject { put("id", id) }
internal fun JsonObject.only(vararg fields: String): JsonObject = apply {
    keys.firstOrNull { it !in fields }?.let { invalid(it) }
}

/** Public IDs are store keys. Raw documents never determine a destination, provider or file name. */
internal class ContentLibrary(private val store: StDataStore) : LibraryOperation {
    private fun access(kind: String) = when (kind) {
        "character" -> CHARACTER_READ to CHARACTER_WRITE
        "worldbook" -> WORLDBOOK_READ to WORLDBOOK_WRITE
        "preset" -> PRESET_READ to PRESET_WRITE
        else -> invalid("action")
    }

    override fun permissions(p: JsonObject): Set<PluginPermission> {
        val action = p.string("action")
        val (read, write) = access(action.substringBefore('.'))
        return when (action.substringAfter('.', "")) {
            "list", "read", "export" -> setOf(read)
            "create", "import" -> setOf(write)
            "update", "delete" -> setOf(read, write)
            else -> invalid("action")
        }
    }

    private fun category(p: JsonObject): PresetCategory =
        PresetCategory.entries.firstOrNull { it.name.equals(p.optionalString("category") ?: "openai", true) }
            ?: invalid("category")

    private suspend fun list(kind: String, p: JsonObject) = p.page(when (kind) {
        "character" -> store.listCharacters().map { buildJsonObject { put("id", it.id); put("name", it.name) } }
        "worldbook" -> store.listWorldBookSummaries().map { buildJsonObject {
            put("id", it.id); put("name", it.name); put("entryCount", it.entryCount)
        } }
        "preset" -> store.listPresets().map { buildJsonObject {
            put("id", it.id); put("name", it.name); put("category", it.category.name.lowercase())
        } }
        else -> invalid("action")
    })

    internal suspend fun readDocument(kind: String, id: String, category: PresetCategory = PresetCategory.OpenAi): JsonObject =
        when (kind) {
            "character" -> store.readCharacter(id).asRecord()
            "worldbook" -> store.readWorldBook(id).asRecord()
            "preset" -> store.readPreset(category, id)?.asRecord() ?: notFound()
            else -> invalid("action")
        }

    private fun external(kind: String, data: JsonObject): JsonObject = when (kind) {
        "character" -> libraryJson.parseToJsonElement(CharacterExporter().exportToJson(data.readAs())).jsonObject
        "worldbook" -> WorldBookCodec.serializeWorldBook(data.readAs())
        "preset" -> data.obj("raw")
        else -> invalid("action")
    }

    private fun validatePatch(kind: String, patch: JsonObject) {
        val reserved = setOf("id", "raw", "avatarRelativePath", "tailPrompt", "providerType", "category")
        patch.keys.firstOrNull { it in reserved }?.let { invalid(it) }
        if (patch.isEmpty()) invalid("patch")
        if (kind == "preset" && "name" in patch) invalid("name")
    }

    private suspend fun write(kind: String, id: String, data: JsonObject) {
        currentCoroutineContext().ensureActive()
        when (kind) {
            "character" -> {
                val card = data.readAs<CharacterCard>()
                if (card.id != id || card.name.isBlank()) invalid("name")
                store.saveCharacter(card)
            }
            "worldbook" -> {
                val book = data.readAs<WorldBook>()
                if (book.id != id || book.name.isBlank()) invalid("name")
                store.saveWorldBook(book.copy(tailPrompt = null))
            }
            "preset" -> {
                val preset = data.readAs<GenerationPreset>()
                if (preset.id != id || preset.name.isBlank()) invalid("name")
                store.savePreset(preset)
            }
        }
    }

    override suspend fun perform(p: JsonObject, ctx: PluginCallContext): JsonObject {
        val kind = p.string("action").substringBefore('.')
        val action = p.string("action").substringAfter('.')
        if (action == "list") return list(kind, p)
        val category = if (kind == "preset") category(p) else PresetCategory.OpenAi
        if (action == "create" || action == "import") {
            val input = p.obj("data").checkedInput()
            val id = when (kind) {
                "character" -> "char_${UUID.randomUUID()}"
                "worldbook" -> "wb_${UUID.randomUUID()}"
                "preset" -> p.identifier("name").also {
                    if (it == "in_use" || store.readPreset(category, it) != null) conflict()
                }
                else -> invalid("action")
            }
            val data = if (action == "import") when (kind) {
                "character" -> CharacterImporter().importFromJson(input.toString()).copy(id = id, avatarRelativePath = null).asRecord()
                "worldbook" -> {
                    if (input["entries"] !is JsonObject) invalid("entries")
                    WorldBook(id, input.optionalString("name") ?: p.string("name"), WorldBookCodec.parseWorldBookEntries(input), input).asRecord()
                }
                else -> PresetCodec.parsePreset(Paths.get("$id.json"), input, category, category.name.lowercase()).asRecord()
            } else {
                validatePatch(kind, input)
                val base = when (kind) {
                    "character" -> CharacterCard(id, "").asRecord()
                    "worldbook" -> WorldBook(id, "", emptyList()).asRecord()
                    else -> GenerationPreset(id, id, category.name.lowercase(), category).asRecord()
                }
                base.overlay(input)
            }
            write(kind, id, data)
            return idResult(id)
        }
        val id = p.identifier()
        val data = readDocument(kind, id, category)
        val revision = versionOf(data)
        when (action) {
            "read", "export" -> return buildJsonObject {
                put("id", id)
                put("revision", revision)
                put("data", portable(if (action == "read") data else external(kind, data)))
            }
            "update" -> {
                p.checkRevision(revision)
                val patch = p.obj("patch").checkedInput()
                validatePatch(kind, patch)
                write(kind, id, data.overlay(patch))
            }
            "delete" -> {
                p.checkRevision(revision)
                if (!p.flag("confirm")) throw PluginException("CONFIRMATION_REQUIRED", "confirm")
                currentCoroutineContext().ensureActive()
                when (kind) {
                    "character" -> store.deleteCharacter(id)
                    "worldbook" -> store.deleteWorldBook(id)
                    "preset" -> if (!store.deletePreset(id, category.name.lowercase())) notFound()
                }
            }
            else -> invalid("action")
        }
        return idResult(id)
    }
}
