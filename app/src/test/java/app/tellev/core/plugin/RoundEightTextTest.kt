package app.tellev.core.plugin

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.builtin.processForChat
import app.tellev.core.prompt.MacroContext
import app.tellev.core.prompt.PromptTemplateWorldEntry
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.feature.chat.ChatSessionInit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightTextTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun directRpcIsIsolatedAndSessionAndSensitiveVariablesCannotBeReplaced() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        f.install()
        val service = PluginPlatformConstants.Services.CHAT_TEXT
        val actor = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID
        val direct = f.call(service, """{"phase":"input","role":"user","text":"Hi {{user}}","context":{"userName":"Alice"}}""")
        assertEquals("Hi Alice", direct["text"]?.jsonPrimitive?.content)
        denied("STALE_SESSION") {
            f.hub.call(f.actor, service, record("""{"sessionId":"other"}"""), "story")
        }
        val id = "community.regex"
        val grants = textPermissions + setOf(SERVICE_REPLACE, PRESET_READ, WORLDBOOK_READ, SETTINGS_READ)
        f.hub.registerManifest(PluginManifest(id, "Rule", "1.0.0", provides = listOf(service), permissions = grants.toList()))
        f.grants.grantAll(id, grants)
        var seen = JsonObject(emptyMap())
        var output = record("""{"text":"Done","variables":{"new":true},"unset":["remove"]}""")
        f.hub.provideService(id, service, "Process") { _, params -> seen = params; output }
        f.hub.profileStore.setConsumerConnection(actor, service, id)
        val engine = PluginAwarePromptEngine(DefaultPromptEngine()) { f.hub }
        val card = CharacterCard("card", "Character", avatarRelativePath = "private.png")
        val preset = GenerationPreset(id = "copy", name = "Test", providerType = "openai-compatible")
        val context = MacroContext(
            localVariables = record("""{"remove":"a","keep":"b","secret":"private"}"""),
            globalRegexScripts = JsonArray(listOf(JsonPrimitive("pattern"))),
            templateWorldCatalog = listOf(PromptTemplateWorldEntry("page", "world")),
        )
        suspend fun process(phase: String) = engine.processForChat(
            phase, "story", "source", if (phase == "input") MessageRole.User else MessageRole.Character,
            card, preset, context, expandMacros = phase != "reply", depth = 1, isEdit = phase == "edit",
        )
        assertEquals(record("""{"keep":"b","new":true,"secret":"private"}"""), process("edit").localVariables)
        assertTrue(seen["isEdit"]!!.jsonPrimitive.boolean)
        assertEquals("page", seen["worldEntries"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("copy", seen["presetData"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("pattern", seen["globalRegexScripts"]!!.jsonArray.single().jsonPrimitive.content)
        assertFalse(seen.toString().contains("private"))
        f.grants.revoke(id, WORLDBOOK_READ)
        f.grants.revoke(actor, SETTINGS_READ)
        f.grants.revoke(id, PRESET_READ)
        output = record("""{"text":"Reply"}""")
        assertEquals(context.localVariables, process("reply").localVariables)
        assertFalse(seen["expandMacros"]!!.jsonPrimitive.boolean)
        for (field in listOf("worldEntries", "presetData", "globalRegexScripts")) assertFalse(field, field in seen)
        assertFalse(seen.toString().contains("pattern"))
        assertEquals("Reply", process("input").text)
        assertEquals("user", seen.getValue("role").jsonPrimitive.content)
        output = record("""{"text":"No","unset":["secret"]}""")
        denied("SENSITIVE_FIELD") { process("input") }
        output = record("""{"text":"No","variables":{"a":1},"unset":["a"]}""")
        denied("INVALID_PARAMS") { process("input") }
        output = record("""{"text":123}""")
        denied("INVALID_RESULT") { process("input") }
        f.grants.revoke(actor, CHAT_WRITE)
        denied("PERMISSION_DENIED") { process("edit") }
    }

    @Test fun persistedGreetingUsesTheSelectedJsProcessorAndSharesItsVariables() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        val actor = PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID
        val service = "chat.text.process"
        val id = "community.text"
        val folder = temp.newFolder()
        folder.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Text","version":"1.0.0","main":"main.js","provides":["chat.text.process"],
             "permissions":["service.replace","prompt.modify","character.read","chat.read","chat.write"]}
        """.trimIndent())
        folder.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                ctx.provide("chat.text.process", (p, call) => {
                    if (p.phase!=="greeting" || !p.sessionId || p.sessionId!==call.sessionId ||
                        p.characterData?.id!=="card" || p.characterData.avatarRelativePath ||
                        p.presetData || p.worldEntries || p.context.globalRegexScripts?.length ||
                        p.role!=="assistant" || !p.includeNormal) throw Error("wrong snap");
                    return {text:"JS "+p.text, variables:{started:p.context.userName}};
                });
            }};
        """.trimIndent())
        val installed = f.manager.installDirectory(folder.toPath(), autoEnable = false)
        f.grants.grantAll(id, installed.manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        val files = f.f.dataStore
        val card = CharacterCard("card", "Character", firstMessage = "Hello {{user}}", avatarRelativePath = "private.png")
        files.saveCharacter(card)
        val engine = PluginAwarePromptEngine(DefaultPromptEngine()) { f.hub }
        suspend fun create() = ChatSessionInit.createSessionForCharacter(card, "Kay", files, engine)
        f.hub.profileStore.setConsumerConnection(actor, service, id)
        val first = create()
        assertEquals("JS Hello {{user}}", first.messages.single().content)
        assertEquals("Kay", first.metadata.getValue("variables").jsonObject.getValue("started").jsonPrimitive.content)
        f.grants.revoke(id, CHAT_WRITE)
        denied("SERVICE_NOT_FOUND") { create() }
        f.hub.profileStore.setConsumerConnection(actor, service, null)
        assertEquals("Hello Kay", create().messages.single().content)
        // An engine with its own binding can delegate the write even if the bundled engine is off.
        f.grants.grant(id, CHAT_WRITE)
        val editor = "community.editor"
        val plugin = temp.newFolder()
        plugin.resolve("manifest.json").writeText("""
            {"id":"$editor","name":"Editor","version":"1.0.0","main":"main.js","provides":["chat.engine"],
             "permissions":["service.replace","service.call","character.read","chat.read","chat.write"]}
        """.trimIndent())
        plugin.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                ctx.provide("chat.engine", p => ctx.call("host.conversation", {action:"apply",command:p}));
            }};
        """.trimIndent())
        val editorSpec = f.manager.installDirectory(plugin.toPath(), autoEnable = false)
        f.grants.grantAll(editor, editorSpec.manifest.permissions)
        f.manager.setPluginEnabled(editor, true)
        f.hub.profileStore.setConsumerConnection(editor, service, id)
        f.hub.profileStore.setGlobalConnection("chat.engine", editor)
        f.manager.setPluginEnabled(actor, false)
        var delegated: String? = null
        f.f.liveChatState.update { it.copy(engineHandler = {
            delegated = create().messages.single().content
            true
        }) }
        assertTrue(app.tellev.core.plugin.builtin.ChatEngineCommand.CreateSession.dispatch(f.hub, null))
        assertEquals("JS Hello {{user}}", delegated)
        assertEquals(first.messages, files.readChatSession(first.id).messages)
    }
}
