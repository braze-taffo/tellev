package app.tellev.core.plugin.builtin

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services.CHAT_TEXT
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine.Companion.OFFICIAL_CHAT_ENGINE_ID
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.prompt.ChatTextProcessing
import app.tellev.core.prompt.MacroContext
import app.tellev.core.prompt.ProcessedChatText
import app.tellev.core.prompt.PromptEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Copy only immutable identity across accepted writes, never the parent's job or callbacks. */
internal class ChatEditor(ctx: PluginCallContext) : AbstractCoroutineContextElement(Key) {
    val actor = ctx.callerPluginId
    val callers = ctx.callerChain
    val calls = ctx.callChain

    companion object Key : CoroutineContext.Key<ChatEditor>
}

/** Never serialize the template runtime, live variable store or an unredacted card to an RPC. */
private class NativeText(
    val actor: String,
    val request: JsonObject,
    val process: () -> ProcessedChatText,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<NativeText>
}

internal fun registerChatText(manager: PluginManager) {
    manager.registerModule(
        CHAT_TEXT, UiStrings.get(S.plugins_chat_text),
        textPermissions + setOf(PRESET_READ, WORLDBOOK_READ, SETTINGS_READ),
    ) { ctx, p ->
        val offered = currentCoroutineContext()[NativeText]
        if (offered != null && offered.request === p && ctx.callerPluginId == offered.actor) {
            val processed = offered.process()
            buildJsonObject { put("text", processed.text); put("variables", processed.localVariables) }
        } else processSuppliedText(p)
    }
}

/** Direct, independent calls work on the supplied snapshot only. No live chat or global writes. */
private suspend fun processSuppliedText(p: JsonObject): JsonObject = withContext(Dispatchers.Default) {
    val context = p["context"]?.let {
        try { Json.decodeFromJsonElement<MacroContext>(it.checkedInput()) }
        catch (_: IllegalArgumentException) { invalid("context") }
    } ?: MacroContext()
    val role = p.string("role").takeIf { it in setOf("assistant", "character", "user", "system", "tool") }
        ?: invalid("role")
    val card = PromptInputs.character(p, "worldEntries" in p)
    val scope = context.copy(
        globalVariables = null,
        globalRegexScripts = if ("globalRegexScripts" in p) (p["globalRegexScripts"] as? JsonArray)?.checkedInput()
            ?: invalid("globalRegexScripts") else JsonArray(emptyList()),
    )
    val result = ChatTextProcessing.process(
        p.string("text"), PluginAwarePromptEngine.wireToRole(role), card, PromptInputs.preset(p), scope,
        expandMacros = "expandMacros" !in p || p.flag("expandMacros"),
        depth = p.number("depth", 0).takeIf { it >= 0 } ?: invalid("depth"),
        isEdit = "isEdit" in p && p.flag("isEdit"),
        includeNormal = "includeNormal" !in p || p.flag("includeNormal"),
    )
    val previous = scope.localVariables.orEmpty()
    buildJsonObject {
        put("text", result.text)
        put("variables", JsonObject(result.localVariables.filter { (key, value) -> previous[key] != value }))
        put("unset", JsonArray((previous.keys - result.localVariables.keys).map(::JsonPrimitive)))
    }
}

/** Keep omitted and non-portable data. An update cannot also delete the same key. */
private fun updatedVariables(previous: JsonObject, response: JsonObject): JsonObject {
    val updates = if ("variables" in response) response.obj("variables").checkedInput() else JsonObject(emptyMap())
    val unset = if ("unset" in response) response["unset"] as? JsonArray ?: invalid("unset") else JsonArray(emptyList())
    if (updates.isEmpty() && unset.isEmpty()) return previous
    val removed = unset.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: invalid("unset") }
    if (removed.any { it in updates }) invalid("unset")
    for (key in removed + updates.keys) {
        JsonObject(mapOf(key to (previous[key] ?: JsonNull))).checkedInput()
    }
    return JsonObject(previous - removed.toSet() + updates)
}

internal suspend fun PromptEngine.processForChat(
    phase: String, sessionId: String, text: String, role: MessageRole, character: CharacterCard?,
    preset: GenerationPreset?, context: MacroContext, expandMacros: Boolean = true, depth: Int = 0,
    isEdit: Boolean = false, includeNormal: Boolean = true,
): ProcessedChatText {
    val hub = (this as? PluginAwarePromptEngine)?.compatibilityHub()
        ?: return processChatText(text, role, character, preset, context, expandMacros, depth, isEdit, includeNormal)
    val editor = currentCoroutineContext()[ChatEditor]
    val actor = editor?.actor ?: OFFICIAL_CHAT_ENGINE_ID
    val chain = editor?.callers.orEmpty()
    if (editor != null && !hub.canProvideService(actor, PluginPlatformConstants.Services.CHAT_ENGINE)) {
        throw PluginServiceNotFoundException(PluginPlatformConstants.Services.CHAT_ENGINE, actor)
    }
    val selected = hub.resolveProviderId(CHAT_TEXT, actor) ?: throw PluginServiceNotFoundException(CHAT_TEXT, actor)
    val native = hub.nativeCheck(selected)
    val participants = (chain + actor + selected).distinct()
    fun allowed(permission: PluginPermission) = participants.all { hub.permissionStore.isGranted(it, permission) }
    val settings = allowed(SETTINGS_READ)
    val books = allowed(WORLDBOOK_READ)
    val scoped = context.copy(
        globalVariables = context.globalVariables.takeIf { settings },
        globalRegexScripts = if (settings) context.globalRegexScripts else JsonArray(emptyList()),
        templateWorldCatalog = if (books) context.templateWorldCatalog else emptyList(),
    )
    val card = if (books) character else character?.copy(characterBook = null)
    val sampling = preset?.takeIf { allowed(PRESET_READ) }
    val request = buildJsonObject {
        put("phase", phase)
        put("sessionId", sessionId)
        put("role", PluginAwarePromptEngine.roleToWire(role))
        put("expandMacros", expandMacros)
        put("depth", depth)
        put("isEdit", isEdit)
        put("includeNormal", includeNormal)
        // The same permission keys are checked again by the hub during and after dispatch.
        if (books) put("worldEntries", if (native) JsonNull else buildJsonArray {
            for (entry in scoped.templateWorldCatalog) addJsonObject {
                put("id", entry.id)
                put("content", entry.content)
                put("bookId", entry.bookId)
                put("bookName", entry.bookName)
                put("comment", entry.comment)
                put("title", entry.title)
            }
        })
        if (sampling != null) put("presetData", if (native) JsonNull else portable(sampling.asRecord()))
        if (settings) put("globalRegexScripts", if (native) JsonNull else portable(scoped.globalRegexScripts))
        if (!native) {
            put("text", text)
            card?.let { put("characterData", PromptInputs.card(it, books)) }
            put("context", portable(scoped.copy(globalVariables = null, globalRegexScripts = JsonArray(emptyList())).asRecord()))
            putJsonArray("messages") {
                for (message in scoped.templateChat) addJsonObject {
                    put("id", message.id)
                    put("isUser", message.isUser)
                    put("isSystem", message.isSystem)
                    put("name", message.name)
                    put("content", message.content)
                }
            }
        }
    }
    suspend fun invoke() = hub.call(
        actor, CHAT_TEXT, request, sessionId, editor?.calls.orEmpty(), chain, explicitProviderPluginId = selected,
    )
    val result = if (native) withContext(NativeText(actor, request) {
        processChatText(text, role, card, sampling, scoped, expandMacros, depth, isEdit, includeNormal)
    }) { invoke() } else invoke()
    val response = result as? JsonObject ?: throw PluginException("INVALID_RESULT", CHAT_TEXT)
    val value = (response["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw PluginException("INVALID_RESULT", CHAT_TEXT)
    val variables = if (native) response.obj("variables") else
        updatedVariables(context.localVariables ?: JsonObject(emptyMap()), response)
    return ProcessedChatText(value, variables)
}
