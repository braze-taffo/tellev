package app.tellev.core.plugin.capabilities

import android.content.Context
import app.tellev.TellevGraph
import app.tellev.core.extension.VariableStore
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.postChatCommit
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.builtin.LiveChatStateBridge
import app.tellev.core.prompt.DefaultMacroEngine
import app.tellev.core.storage.StDataStore
import app.tellev.feature.creation.CreationRepository
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal fun registerLibraryCapabilities(graph: TellevGraph, context: Context) {
    LibraryCapabilities(
        graph.dataStore, CreationRepository(context.filesDir.resolve("ai-creation")), graph.liveChatState,
        (graph.macroEngine as? DefaultMacroEngine)?.variableStore, graph.apiRouter.externalChatWrites,
        graph.sharedMemoryService,
    ).register(graph.pluginHub)
}

/** Use the same stores and the same permissions for direct, delegated and WebView calls. */
internal class LibraryCapabilities(
    private val store: StDataStore,
    drafts: CreationRepository,
    live: LiveChatStateBridge,
    variables: VariableStore? = null,
    port: app.tellev.core.extension.ExternalChatWritePort? = null,
    memory: app.tellev.core.memory.MemoryService? = null,
) {
    private val library = ContentLibrary(store)
    private val creation = DraftLibrary(store, drafts, library)
    private val conversation = { hub: PluginHub -> ConversationLibrary(store, live, variables, port, hub, hub::postChatCommit, memory) }
    private val edits = Mutex()

    fun register(hub: PluginHub) {
        hub.chatImages = ChatImages(hub, store.layout.root)
        for ((name, capability) in listOf(
            "host.library" to library,
            "host.creation" to creation,
            "host.conversation" to conversation(hub),
        )) {
            hub.registerHostCapability(name, permissions = capability::permissions) { ctx, params ->
                if (capability is ConversationLibrary && params["action"] == JsonPrimitive("apply")) {
                    return@registerHostCapability capability.apply(ctx, params)
                }
                // A draft may publish into the same library another call is editing.
                // Serialize the version check and commit across the three entry points.
                edits.withLock {
                    currentCoroutineContext().ensureActive()
                    try {
                        capability.perform(params, ctx)
                    } catch (_: CreationRepository.RevisionConflict) {
                        conflict()
                    } catch (_: java.io.FileNotFoundException) {
                        notFound()
                    } catch (_: java.nio.file.NoSuchFileException) {
                        notFound()
                    }
                }
            }
        }
    }
}

internal interface LibraryOperation {
    fun permissions(p: JsonObject): Set<PluginPermission>
    suspend fun perform(p: JsonObject, ctx: PluginCallContext): JsonObject
}

internal fun invalid(field: String): Nothing = throw PluginException("INVALID_PARAMS", field)
internal fun conflict(): Nothing = throw PluginException("CONFLICT", "revision")
internal fun notFound(): Nothing = throw PluginException("NOT_FOUND", "id")
internal fun JsonObject.string(key: String): String = (this[key] as? JsonPrimitive)
    ?.takeIf { it.isString }?.content ?: invalid(key)
internal fun JsonObject.optionalString(key: String): String? = if (key in this) string(key) else null
internal fun JsonObject.obj(key: String): JsonObject = this[key] as? JsonObject ?: invalid(key)
internal fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)
    ?.takeIf { !it.isString }?.booleanOrNull ?: invalid(key)
internal fun JsonObject.number(key: String, default: Int): Int = if (key !in this) default else
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: invalid(key)

// Identifiers only. Never allow an archive path, absolute path, URI or Windows drive.
internal fun JsonObject.identifier(key: String = "id"): String = string(key).also { value ->
    if (value.isBlank() || value.length > 255 || value == "." || value == ".." ||
        value.any { it.isISOControl() || it == '/' || it == '\\' } ||
        Regex("^[a-zA-Z]:").containsMatchIn(value)
    ) invalid(key)
}

internal fun JsonObject.page(items: List<JsonObject>): JsonObject {
    val offset = number("offset", 0).takeIf { it >= 0 } ?: invalid("offset")
    val limit = number("limit", 50).takeIf { it in 1..200 } ?: invalid("limit")
    val rows = items.drop(offset).take(limit)
    return buildJsonObject {
        put("items", JsonArray(rows))
        put("total", items.size)
        put("hasMore", offset.toLong() + rows.size < items.size)
    }
}

internal fun JsonObject.checkRevision(actual: String, key: String = "revision") {
    if (string(key) != actual) conflict()
}

private const val HEX = "0123456789abcdef"
internal fun versionOf(value: JsonElement): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(value.toString().toByteArray())
    return buildString(bytes.size * 2) {
        for (byte in bytes) {
            val b = byte.toInt() and 0xff
            append(HEX[b ushr 4])
            append(HEX[b and 15])
        }
    }
}

/** Credential-bearing ST fields and provider routing headers are never portable editing data. */
private val credentialNames = setOf(
    "apikey", "apisecret", "password", "passwd", "secret", "secretkey", "accesstoken", "refreshtoken",
    "authtoken", "privatetoken", "bearertoken", "secrettoken", "privatekey", "credentials", "clientsecret",
    "authorization", "cookie", "setcookie", "headers", "customincludeheaders", "customexcludeheaders",
    "proxyurl", "reverseproxy", "proxyaddress", "webhookurl", "customurl", "baseurl",
)
private val credentialText = Regex("""(?i)^(?:Bearer\s+\S+|(?:sk|xai|key)-[a-z0-9_.-]{16,})$""")
private fun String.privateField(): Boolean {
    val normalized = lowercase().filter { it.isLetterOrDigit() }
    return credentialNames.any { normalized.endsWith(it) }
}

internal fun portable(value: JsonElement, depth: Int = 0): JsonElement {
    if (depth > 96) invalid("depth")
    return when (value) {
        is JsonObject -> buildJsonObject {
            for ((key, item) in value) if (!key.privateField()) put(key, portable(item, depth + 1))
        }
        is JsonArray -> JsonArray(value.map { portable(it, depth + 1) })
        is JsonPrimitive -> if (value.isString && credentialText.matches(value.content)) JsonPrimitive("[REDACTED]") else value
    }
}

internal fun <T : JsonElement> T.checkedInput(): T {
    if (portable(this) != this) throw PluginException("SENSITIVE_FIELD", "data")
    return this
}

/** Partial object updates preserve fields not represented by the plugin, including opaque ST extensions. */
internal fun JsonObject.overlay(patch: JsonObject): JsonObject = JsonObject(toMutableMap().apply {
    for ((key, value) in patch) {
        val previous = this[key]
        this[key] = when {
            value is JsonObject && previous is JsonObject -> previous.overlay(value)
            previous != null && portable(previous) != previous -> throw PluginException("SENSITIVE_FIELD", "patch")
            else -> value
        }
    }
})
