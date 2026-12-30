package app.tellev.core.storage.repository

import app.tellev.core.model.Persona
import app.tellev.core.storage.JournaledFileWriter
import app.tellev.core.storage.StDirectoryLayout
import app.tellev.core.storage.safeStorageChild
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension

internal class PersonaRepository(
    private val layout: StDirectoryLayout,
    private val json: Json,
    private val durableFiles: JournaledFileWriter,
    private val personaChanges: MutableSharedFlow<String>,
) {
    suspend fun listPersonas(): List<Persona> = withContext(Dispatchers.IO) {
        StorageFileOps.readJsonFiles(layout.user, json).map { (path, raw) ->
            Persona(
                id = path.nameWithoutExtension,
                name = raw["name"]?.jsonPrimitive?.content ?: path.nameWithoutExtension,
                description = raw["description"]?.jsonPrimitive?.content ?: "",
                avatarRelativePath = (raw["avatar"] ?: raw["avatarRelativePath"])
                    ?.takeIf { it !is JsonNull }
                    ?.jsonPrimitive?.content,
                metadata = raw,
            )
        }
    }

    suspend fun savePersona(persona: Persona): Unit = withContext(Dispatchers.IO) {
        layout.user.createDirectories()
        val path = safeStorageChild(layout.user, persona.id, ".json")
        // listPersonas keeps the complete imported document in metadata. Re-encoding
        // that as a child on every edit nests metadata and loses the original avatar.
        val document = if (persona.metadata.isEmpty()) {
            json.encodeToString(persona)
        } else {
            val fields = persona.metadata.toMutableMap()
            fields["name"] = JsonPrimitive(persona.name)
            fields["description"] = JsonPrimitive(persona.description)
            val avatarKey = if ("avatar" in fields || "avatarRelativePath" !in fields) "avatar" else "avatarRelativePath"
            if (persona.avatarRelativePath != null || avatarKey in fields) {
                fields[avatarKey] = JsonPrimitive(persona.avatarRelativePath)
            }
            json.encodeToString(JsonObject(fields))
        }
        StorageFileOps.durableWriteText(durableFiles, path, document)
        personaChanges.tryEmit(persona.id)
    }

    suspend fun deletePersona(id: String): Unit = withContext(Dispatchers.IO) {
        safeStorageChild(layout.user, id, ".json").deleteIfExists()
        personaChanges.tryEmit(id)
    }

    fun ensureDefaultPersona() {
        if (layout.user.listDirectoryEntries("*.json").isNotEmpty()) return
        layout.user.createDirectories()
        val default = Persona(
            id = "default-user",
            name = "用户",
            description = DEFAULT_DESCRIPTION,
        )
        val path = layout.user.resolve("${default.id}.json")
        StorageFileOps.durableWriteText(durableFiles, path, json.encodeToString(default))
    }

    companion object {
        /** 首次启动生成的占位人设描述：等于它视为「没有真实身份」，微信模块可据此让 AI 按剧情推断。 */
        const val DEFAULT_DESCRIPTION = "默认用户人设。"
    }
}
