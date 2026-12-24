package app.tellev.core.plugin

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.model.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import app.tellev.core.plugin.builtin.buildForConsumer
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.security.SecretStore
import app.tellev.core.wechat.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class ModuleSecrets : SecretStore {
    private val values = mutableMapOf<String, String>()
    override suspend fun putSecret(id: String, value: String) { values[id] = value }
    override suspend fun readSecret(id: String) = values[id]
    override suspend fun deleteSecret(id: String) { values.remove(id) }
    override suspend fun listSecretIds() = values.keys.toList()
}

internal fun record(json: String) = Json.parseToJsonElement(json).jsonObject

class RoundEightRoutingTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun serviceAvailabilityReflectsRevokedDataPermissionsAndRepair() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            val provider = "community.player"
            val permissions = listOf(SERVICE_REPLACE, MEDIA, WECHAT_READ)
            hub.registerManifest(PluginManifest(provider, "Player", "1.0.0",
                provides = listOf(Services.AUDIO_TTS, Services.WECHAT_CALL), permissions = permissions))
            grants.grantAll(provider, permissions)
            for (service in listOf(Services.AUDIO_TTS, Services.WECHAT_CALL)) {
                hub.provideService(provider, service, "Test") { _, _ -> JsonObject(emptyMap()) }
            }
            fun visible(name: String) = hub.servicesSnapshot.value.single {
                it.pluginId == provider && it.serviceName == name
            }
            for ((name, grant) in listOf(Services.AUDIO_TTS to MEDIA, Services.WECHAT_CALL to WECHAT_READ)) {
                assertTrue(visible(name).eligible)
                grants.revoke(provider, grant)
                assertFalse(visible(name).eligible)
                assertEquals(listOf(grant), visible(name).missingPermissions)
                assertEquals(visible(name), hub.listProviders(name).single { it.pluginId == provider })
                assertFalse(hub.canProvideService(provider, name))
                grants.grant(provider, grant)
                assertTrue(visible(name).eligible)
                assertTrue(visible(name).missingPermissions.isEmpty())
                assertTrue(hub.canProvideService(provider, name))
            }
        }
    }

    @Test fun hostSyncCanReadAndPatchThroughAProviderButCannotRecursivelyStartSync() = runBlocking {
        val fx = ParityFixture(temp)
        val host = Services.HOST_WECHAT
        fx.hub.registerHostCapability(host, ::phonePermissions) { ctx, p ->
            if (p.string("action") == "sync") {
                fx.hub.call(ctx.callerPluginId, "test.reentrant", p, ctx.sessionId, ctx.callChain, ctx.callerChain)
            } else buildJsonObject { put("sessionId", ctx.sessionId); put("action", p.string("action")) }
        }
        fx.start()
        fx.install()
        val dir = temp.newFolder()
        val plugin = "community.sync"
        dir.resolve("manifest.json").writeText("""
            {"id":"$plugin","name":"Sync","version":"1.0.0","main":"main.js","provides":["test.reentrant"],
             "permissions":["service.call","wechat.read","wechat.write","chat.read"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                ctx.provide("test.reentrant", async p => {
                    try {
                        const previous = await ctx.call("host.wechat", {action:"read"});
                        return await ctx.call("host.wechat", {action:p.next, sessionId:previous.sessionId});
                    } catch (error) { return {code:error.code}; }
                });
            }};
        """.trimIndent())
        val manifest = fx.manager.installDirectory(dir.toPath()).manifest
        fx.grants.grantAll(plugin, manifest.permissions)
        fx.manager.setPluginEnabled(plugin, true)
        suspend fun sync(next: String) = fx.hub.call(fx.actor, host,
            record("""{"action":"sync","next":"$next"}"""), sessionId = "test").jsonObject
        assertEquals("test", sync("update").string("sessionId"))
        assertEquals("CIRCULAR_DEPENDENCY", sync("sync").string("code"))
        fx.grants.revoke(plugin, WECHAT_WRITE)
        assertEquals("PERMISSION_DENIED", sync("update").string("code"))
    }

    @Test fun actualPhoneReplyAndProxyUseTheSameJsEngineAndOfflineModelWithoutNativeCredentials() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        val id = "community.phone-generation"
        val page = "tellev.wechat"
        val folder = temp.newFolder()
        folder.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Phone","version":"1.0.0","main":"main.js",
             "provides":["prompt.build","llm.generate","demo.counts"],
             "serviceSpecs":[{"name":"llm.generate","streaming":true}],
             "permissions":["service.replace","service.call","prompt.modify","worldbook.read","preset.read"]}
        """.trimIndent())
        folder.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
              let prompt=0, model=0;
              ctx.provide("demo.counts",()=>({prompt,model}));
              ctx.provide("prompt.build",p => {
                if (p.sessionId!=="story" || p.consumer!=="tellev.wechat" || !p.presetData || !p.continuousChatHistory)
                  throw Error("wrong prompt delegation");
                prompt++;
                return {messages:[{role:"system",content:"selected-prompt-"+prompt}]};
              });
              ctx.provideStream("llm.generate",(p,emit,signal,call) => {
                if (call.sessionId!=="story" || call.callerPluginId!=="tellev.wechat" ||
                    !p.messages.some(m => m.content.includes("selected-prompt-"+(model+1))))
                  throw Error("wrong generation context");
                model++;
                emit({type:"done",done:true,text:model===1?"[文本]林雨: 收到了":"[文本]我: 周五见"});
              });
            }};
        """.trimIndent())
        val manifest = f.manager.installDirectory(folder.toPath()).manifest
        f.grants.grantAll(id, manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        for (service in listOf(Services.PROMPT_BUILD, Services.LLM_GENERATE)) {
            f.hub.profileStore.setConsumerConnection(page, service, id)
            assertEquals(id, f.hub.resolveProviderId(service, page))
        }
        f.grants.revoke(page, NETWORK)
        val files = f.f.dataStore
        val secrets = ModuleSecrets()
        val ext = ExtensionSettingsStore(files.layout.extensions)
        val settings = WechatSettingsStore(ext)
        settings.save(WechatSettings(
            presetMode = true, presetModePresetName = "WX", apiMode = WX_API_CUSTOM, customApiProfiles = emptyList(),
            presetModePresetJson = """{"prompts":[{"identifier":"main","role":"system","content":"demo","name":"Main"}]}""",
        ))
        val media = MediaGenSettingsStore(ext, secrets)
        val adapters = ProviderRegistry(emptyList())
        val store = WechatStore(files.layout)
        files.saveChatSession(ChatSession("story", "Test", null, null, emptyList()))
        store.update("story") {
            WechatData(
                nowMillis = 1720000001000L, userInfo = WxUserInfo(nickname = "阿测"),
                contacts = listOf(WxContact("c", "林雨")),
                chats = listOf(WxChat("ch", WX_CHAT_SINGLE, "c", messages = listOf(
                    WxMessage("m", WX_ME, text = "你好", createdAtMillis = 1720000000000L),
                ))),
            )
        }
        val phone = WechatComms(
            files, adapters, secrets, settings, store, MediaGenerationRunner(files, adapters, secrets, media), media,
            promptEngine = PluginAwarePromptEngine(DefaultPromptEngine()) { f.hub }, pluginHub = f.hub, actor = page,
        )
        val reply = phone.replyToChat("story", "ch")
        assertTrue(reply.error, reply.ok)
        val proxy = phone.composeForMe("story", "ch", "帮我道别")
        assertTrue(proxy.error, proxy.ok)
        val messages = store.read("story").chats.single().messages
        assertEquals(listOf("你好", "收到了", "周五见"), messages.map { it.text })
        assertEquals(listOf(WX_ME, "c", WX_ME), messages.map { it.senderId })
        assertEquals(record("""{"prompt":2,"model":2}"""), f.hub.call(page, "demo.counts", record("{}")))
        f.grants.revoke(page, PRESET_READ)
        assertFalse(phone.composeForMe("story", "ch", "cancel").ok)
        assertEquals(messages, store.read("story").chats.single().messages)
        assertEquals(record("""{"prompt":2,"model":2}"""), f.hub.call(page, "demo.counts", record("{}")))
    }

    @Test fun externalPageBuildsWithTemporaryWorldAndPresetAndRevocationBlocksBoth() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        val page = "community.page"
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {"id":"$page","name":"Page","version":"1.0.0","main":"main.js","provides":["demo.request"],
             "permissions":["service.call","character.read","chat.read","worldbook.read","preset.read","prompt.modify"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                ctx.provide("demo.request", async p => {
                    try { return await ctx.call("prompt.build", p); } catch(e) { return {code:e.code}; }
                });
            }};
        """.trimIndent())
        val manifest = f.manager.installDirectory(dir.toPath()).manifest
        f.grants.grantAll(page, manifest.permissions)
        f.manager.setPluginEnabled(page, true)
        val request = record("""
            {"character":{"id":"char","name":"Example"},"messages":[],"userInput":"hello",
             "worldBooks":[{"id":"temporary","name":"Temporary","entries":[
                 {"id":"ephemeral","keys":[],"constant":true,"content":"TEMPORARY-PHONE-INJECTION"}]}],
             "presetData":{"id":"once","name":"Local","providerType":"openai-compatible","maxCompletionTokens":377,"stop":["#done"]}}
        """)
        suspend fun build() = f.hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, "demo.request", request).jsonObject
        val result = build()
        assertTrue(result.toString(), result["messages"].toString().contains("TEMPORARY-PHONE-INJECTION"))
        assertEquals(JsonPrimitive(377), result["maxTokens"])
        assertEquals(JsonPrimitive("#done"), result["stop"]?.jsonArray?.first())
        assertTrue(f.f.dataStore.listWorldBooks().none { it.id == "temporary" })
        for (permission in listOf(WORLDBOOK_READ, PRESET_READ)) {
            f.grants.revoke(page, permission)
            assertEquals("PERMISSION_DENIED", build().string("code"))
            f.grants.grant(page, permission)
        }
    }

    @Test fun externalProviderActuallyReceivesPhonePresetsAndSync() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        val id = "community.round8"
        val page = "tellev.wechat"
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Routes","version":"1.0.0","main":"main.js",
             "provides":["prompt.build","social.wechat.sync"],
             "permissions":["storage","events","service.call","service.replace","prompt.modify","wechat.read",
                "wechat.write","chat.read","worldbook.read","preset.read","character.read"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                ctx.provide("prompt.build", p => p.sessionId==="broken" ? {messages:[]} : ({
                    maxTokens:55, diagnostics:{activatedWorldEntryIds:["a"],estimatedTokenCount:27,warnings:["demo"]},
                    messages:[{role:"user",content:[p.consumer,p.sessionId,p.userInput,
                        p.worldBooks ? p.worldBooks[0].entries[0].content : "hidden",
                        p.presetData ? p.presetData.id : "hidden"].join("/")}]
                }));
                ctx.provide("social.wechat.sync", p => ({synced:p.sessionId === "s" && p.messages[0].content==="new"}));
            }};
        """.trimIndent())
        val installed = f.manager.installDirectory(dir.toPath())
        f.grants.grantAll(id, installed.manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        f.hub.profileStore.setConsumerConnection(page, Services.PROMPT_BUILD, id)
        f.hub.profileStore.setConsumerConnection(page, Services.SOCIAL_WECHAT_SYNC, id)
        f.hub.registerPipeline(id, "prompt.before_build") {
            JsonObject(it + ("userInput" to JsonPrimitive("adjusted")))
        }
        val engine = PluginAwarePromptEngine(DefaultPromptEngine()) { f.hub }
        val req = PromptBuildRequest(
            CharacterCard(id = "c", name = "Alice"), null, emptyList(),
            listOf(WorldBook("__wechat_story", "Phone", listOf(WorldBookEntry("a", emptyList(), content = "story")))),
            GenerationPreset(id = "copy", name = "Phone", providerType = "openai-compatible"),
            "hello", "openai-compatible", record("""{"sessionId":"s","continuousChatHistory":true}"""),
        )
        val prompt = engine.buildForConsumer(page, null, req)
        assertEquals("tellev.wechat/s/adjusted/story/copy", prompt.messages.single().content)
        assertEquals(55, prompt.maxTokens)
        assertEquals(listOf("a"), prompt.diagnostics.activatedWorldEntryIds)
        assertEquals(27, prompt.diagnostics.estimatedTokenCount)
        assertTrue("demo" in prompt.diagnostics.warnings)
        val invalid = runCatching {
            engine.buildForConsumer(page, null, req.copy(metadata = record("""{"sessionId":"broken"}""")))
        }.exceptionOrNull() as? PluginException
        assertEquals("INVALID_RESULT", invalid?.code)
        f.grants.revoke(id, WORLDBOOK_READ)
        f.grants.revoke(id, PRESET_READ)
        assertEquals("tellev.wechat/s/adjusted/hidden/hidden", engine.buildForConsumer(page, null, req).messages.single().content)
        val store = WechatStore(f.f.dataStore.layout)
        suspend fun run(text: String) = f.hub.syncStory(
            page, null, "s", listOf(ChatMessage("f", MessageRole.User, "User", text, 1)), null, store,
        ) { error("native sync invoked for a replacement") }
        assertNotNull(run("new"))
        assertNull(run("other"))
        f.grants.revoke(id, WECHAT_WRITE)
        assertNull(run("new"))
        assertTrue(f.hub.canReceiveEvent(id, Events.WECHAT_CALL_CHANGED))
        f.grants.revoke(id, WECHAT_READ)
        assertFalse(f.hub.canReceiveEvent(id, Events.WECHAT_CALL_CHANGED))
    }
}
