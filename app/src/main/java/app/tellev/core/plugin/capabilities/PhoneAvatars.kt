package app.tellev.core.plugin.capabilities

import app.tellev.TellevGraph
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.wechat.WechatMediaLibrary
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** The caller selects both the prompt model and the image provider. No local file path leaves the store. */
internal fun registerPhoneAvatar(graph: TellevGraph) {
    val store = graph.wechatStore
    graph.pluginManager.registerModule(
        Services.WECHAT_AVATAR, UiStrings.get(S.plugins_phone_avatar),
        setOf(PluginPermission.WECHAT_READ, PluginPermission.WECHAT_WRITE, PluginPermission.MEDIA,
            PluginPermission.CHAT_READ, PluginPermission.CHARACTER_READ, PluginPermission.WORLDBOOK_READ,
            PluginPermission.LLM_INVOKE, PluginPermission.NETWORK),
        listOf(Services.LLM_GENERATE, Services.IMAGE_GENERATE, Services.MEDIA_GENERATE),
    ) { ctx, p ->
        val session = graph.checkedPhoneSession(ctx, p)
        val client = graph.phoneFor(ctx)
        when (p.string("action")) {
            "ready" -> buildJsonObject { put("ready", client.imageGenerationReady()) }
            "prompts" -> {
                val ids = p.identifiers("contactIds").toSet()
                val contacts = store.read(session).contacts.filter { it.id in ids }
                if (ids.size != contacts.size) notFound()
                val poses = if ("poses" in p) {
                    p.obj("poses").mapValues { (id, value) ->
                        if (id !in ids) invalid("poses")
                        (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid("poses")
                    }
                } else emptyMap()
                val result = client.generateAvatarPrompts(session, contacts, poses)
                graph.checkedPhoneSession(ctx, p)
                if (result.error != null && result.prompts.isEmpty()) throw PluginException("GENERATION_FAILED", "prompts")
                buildJsonObject { put("prompts", JsonObject(result.prompts.mapValues { JsonPrimitive(it.value) })) }
            }
            "generate" -> {
                val contactId = p.identifier("contactId")
                val before = store.read(session).contact(contactId) ?: notFound()
                val prompt = (p.optionalString("prompt") ?: before.avatarPrompt).trim().ifEmpty { invalid("prompt") }
                val files = client.generateContactAvatar(session, contactId, prompt)
                var saved = false
                try {
                    currentCoroutineContext().ensureActive()
                    store.patch(session) { data ->
                        graph.checkedPhoneSession(ctx, p)
                        val current = data.contact(contactId) ?: notFound()
                        if (current.avatarPath != before.avatarPath || current.avatarOriginalPath != before.avatarOriginalPath ||
                            current.avatarPrompt != before.avatarPrompt
                        ) conflict()
                        WechatMediaLibrary.withGeneratedAvatar(data, contactId, files.avatarPath, files.originalPath, prompt)
                    }
                    saved = true
                    buildJsonObject { put("ok", true); put("contactId", contactId) }
                } finally {
                    if (!saved) withContext(NonCancellable) {
                        // A concurrent writer may already have linked the generated file.
                        store.pruneMedia(setOf(files.avatarPath, files.originalPath))
                    }
                }
            }
            else -> invalid("action")
        }
    }
}
