package app.tellev.core.plugin

import app.tellev.core.extension.CompatAssets
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginPlatformConstants.Services.COMPAT_EJS
import app.tellev.core.plugin.PluginPlatformConstants.Services.COMPAT_MVU
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.plugin.builtin.TemplateCompatPlugins
import app.tellev.core.prompt.DefaultPromptTemplateProcessor
import app.tellev.core.prompt.MacroContext
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.prompt.PromptTemplateJsBridge
import app.tellev.core.prompt.PromptTemplateRequest
import app.tellev.feature.chat.MessageCompatPolicy
import app.tellev.feature.chat.wrapTavernHtml
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TemplateCompatPluginsTest {
    @get:Rule val temp = TemporaryFolder()
    private val pluginId = "community.variables-test"
    private var evaluations = 0
    private val native = object : PromptTemplateJsBridge {
        override fun evaluate(request: JsonObject) = buildJsonObject {
            evaluations++
            put("content", "native")
        }
    }

    private suspend fun platform(): Pair<PluginManager, TemplateCompatPlugins> {
        val manager = PluginRound2ArchitectureTest().createFullFixture(temp.newFolder().toPath()).manager
        val plugins = TemplateCompatPlugins(native) { manager.hub }
        plugins.register(manager)
        manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(manager))
        return manager to plugins
    }

    private suspend fun installReplacement(manager: PluginManager) {
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {
              "id": "$pluginId", "name": "Variables", "version": "1.0.0", "main": "main.js",
              "provides": ["compat.ejs", "compat.mvu"],
              "permissions": ["chat.read", "chat.write", "character.read", "prompt.modify", "service.replace"]
            }
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = { activate(ctx) {
                ctx.provide("compat.ejs", p => {
                    if (p.action === "deactivate") return { ok:true };
                    if (p.action === "outlet") return { content:"outlet" };
                    return { content:"custom:" + p.request.template, local:{ saved:true } };
                });
                ctx.provide("compat.mvu", (p,c) => {
                    if (p.action === "updateReply") return { variables:{ hp:p.variables.hp - 1, session:c.sessionId } };
                    if (p.action === "initialize") return { variables:{ stat_data:{ hp:12 } } };
                    if (p.action === "ready") return { READY:true };
                    return { parsed:p.args[0] };
                });
            }};
        """.trimIndent())
        val plugin = manager.installDirectory(dir.toPath(), autoEnable = false)
        manager.hub.permissionStore.grantAll(pluginId, plugin.manifest.permissions)
        manager.setPluginEnabled(pluginId, true)
    }

    @Test fun templateProcessorDispatchesAndRevertsWithoutChangingPreferences() = runBlocking {
        val (manager, plugins) = platform()
        val processor = DefaultPromptTemplateProcessor(javascriptEvaluator = plugins, pluginEnabled = plugins::ejsEnabled)
        val request = PromptTemplateRequest(
            messages = listOf(PromptMessage(MessageRole.System, content = "<%= value %>")),
            context = MacroContext(), metadata = buildJsonObject {},
        )
        fun render() = processor.process(request).messages.single().content
        assertEquals("native", render())
        manager.setPluginEnabled("tellev.compat.ejs", false)
        assertFalse(processor.isGenerateActive)
        assertEquals("<%= value %>", render())
        assertTrue(TemplateCompatPlugins.shouldUseNativeMvu(manager.hub))
        installReplacement(manager)
        manager.hub.profileStore.setGlobalConnection(COMPAT_EJS, pluginId)
        assertEquals("custom:<%= value %>", render())
        assertEquals("outlet", plugins.replaceOutletPlaceholders("sample"))
        manager.setPluginEnabled("tellev.compat.ejs", true)
        manager.hub.permissionStore.revoke(pluginId, PluginPermission.CHAT_READ)
        assertFalse(processor.isGenerateActive)
        assertEquals("<%= value %>", render())
        assertEquals(1, evaluations)
        manager.hub.profileStore.setGlobalConnection(COMPAT_EJS, "tellev.compat.ejs")
        assertEquals("native", render())
        manager.setPluginEnabled(pluginId, false)
    }

    @Test fun mvuNativeContextAndCustomReplyVariablesStayScoped() = runBlocking {
        val (manager, plugins) = platform()
        val hub = manager.hub
        val args = buildJsonObject { put("method", "parseMessage"); put("args", JsonArray(listOf(JsonPrimitive(13)))) }
        val result = TemplateCompatPlugins.mvuRequest(hub, "one", "mvuCall", args) { JsonPrimitive(7) }
        assertEquals(JsonPrimitive(7), result)
        assertEquals(JsonPrimitive(8), TemplateCompatPlugins.initializeVariables(hub, "one", "hp: 8")!!["stat_data"]!!.jsonObject["hp"])
        assertTrue(runCatching { hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, COMPAT_MVU, args) }.isFailure)
        manager.setPluginEnabled("tellev.compat.mvu", false)
        assertFalse(TemplateCompatPlugins.mvuEnabled(hub))
        assertTrue(plugins.ejsEnabled())
        assertTrue(runCatching {
            TemplateCompatPlugins.mvuRequest(hub, "one", "mvuCall", args) { JsonPrimitive(7) }
        }.exceptionOrNull() is PluginServiceNotFoundException)
        installReplacement(manager)
        hub.profileStore.setGlobalConnection(COMPAT_MVU, pluginId)
        assertFalse(TemplateCompatPlugins.shouldUseNativeMvu(hub))
        val parsed = TemplateCompatPlugins.mvuRequest(hub, "one", "mvuCall", args) { error("native fallback") }
        assertEquals(JsonPrimitive(13), parsed.jsonObject["parsed"])
        assertEquals(JsonPrimitive(12), TemplateCompatPlugins.initializeVariables(hub, "one", "hp: 8")!!["stat_data"]!!.jsonObject["hp"])
        val initial = buildJsonObject { put("hp", 8) }
        val message = ChatMessage("reply", MessageRole.Character, "A", "new", 0L,
            swipeIndex = 1, swipes = listOf("old", "new"), variables = listOf(initial, initial))
        val original = listOf(message)
        val changed = TemplateCompatPlugins.updateReply(hub, "one", original, "reply").single()
        assertEquals(initial, changed.variables[0])
        assertEquals(buildJsonObject { put("hp", 7); put("session", "one") }, changed.variables[1])
        hub.permissionStore.revoke(pluginId, PluginPermission.CHAT_WRITE)
        assertEquals(original, TemplateCompatPlugins.updateReply(hub, "two", original, "reply"))
        manager.setPluginEnabled(pluginId, false)
    }

    @Test fun pinnedUrlsAndMessageDocumentRespectIndependentPolicies() {
        assertTrue(CompatAssets.isMvuResource("https://cdn.jsdelivr.net/gh/MagicalAstrogy/MagVarUpdate/artifact/bundle.js?v=1"))
        assertFalse(CompatAssets.isMvuResource("https://cdn.jsdelivr.net/unrelated.js"))
        val static = wrapTavernHtml("<p>plain</p>", "#fff", compat = MessageCompatPolicy(st = false, helper = false))
        assertFalse(static.contains("message-host.js"))
        assertTrue(static.contains("/fontawesome/icons.css"))
        assertTrue(static.contains("plain"))
        val gated = wrapTavernHtml("<p>plain</p>", "#fff", compat = MessageCompatPolicy(mvuEnabled = false))
        assertTrue(gated.contains("message-host.js"))
        assertTrue(gated.contains("delete window.Mvu"))
    }
}
