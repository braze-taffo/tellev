package app.tellev.core.plugin

import androidx.lifecycle.ViewModelStore
import app.tellev.core.extension.ExtensionEvent
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionPermissionManager
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.Attachment
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.ChatEngineCommand
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import app.tellev.feature.chat.ChatViewModel
import app.tellev.feature.chat.ChatEngineDispatch
import app.tellev.feature.chat.ChatUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.Executors
import org.junit.rules.TemporaryFolder

class ChatEngineRoutingTest {
    @get:Rule val temp = TemporaryFolder()
    private val session = ChatSession("a", "A", "char", null, emptyList())
    private val state = MutableStateFlow(ChatUiState(currentSession = session))
    private val nativeCommands = mutableListOf<ChatEngineCommand>()
    private val engineId = "community.test-engine"
    private val uiId = "tellev.chat-ui"

    private lateinit var fixture: PluginRound2ArchitectureTest.FullPlatformFixture

    private suspend fun setupEngine(): PluginManager {
        val f = PluginRound2ArchitectureTest().createFullFixture(temp.newFolder().toPath())
        fixture = f
        val manager = f.manager
        manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(manager))
        f.liveChatState.update { it.copy(session = session, engineHandler = { cmd -> nativeCommands.add(cmd) }) }
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {
              "id": "$engineId", "name": "Test engine", "version": "1.0.0", "main": "main.js",
              "provides": ["chat.engine", "test.history"],
              "permissions": ["service.replace", "chat.read", "chat.write", "service.call"],
              "lifecycle": "on_demand"
            }
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = { activate(ctx) {
              const handled = [];
              ctx.provide("test.history", () => handled);
              ctx.provide("chat.engine", (p, call) => {
                handled.push({action:p.action, id:call.sessionId, text:p.text, hops:call.callChain.length,
                              target:p.messageId, role:p.role, edit:p.editMessageId, file:p.attachments?.[0]?.id});
                if (p.text === "loop") return ctx.call("chat.send", {text:"loop"});
                if (p.text === "invalid") return { accepted:"false" };
                return { accepted:p.text !== "reject", started:true, stopped:true,
                         selected:p.characterId, switched:p.sessionId, created:true };
              });
            }};
        """.trimIndent())
        val plugin = manager.installDirectory(dir.toPath(), autoEnable = false)
        manager.hub.permissionStore.grantAll(engineId, plugin.manifest.permissions)
        manager.setPluginEnabled(engineId, true)
        manager.hub.profileStore.setGlobalConnection(Services.CHAT_ENGINE, engineId)
        return manager
    }

    @Test fun nativeActionsAndChatSendReachRealJsEngineOnlyOnce() = runBlocking {
        val manager = setupEngine()
        val hub = manager.hub
        val entry = ChatEngineDispatch(hub, state, this) { error("native fallback") }
        val file = Attachment("a.png", "A", "image/png", "user/images/a.png")
        assertTrue(entry.dispatch(ChatEngineCommand.Send("hello", listOf(file), editMessageId = "m1")))
        assertTrue(entry.dispatch(ChatEngineCommand.Send("system text", role = MessageRole.System)))
        assertTrue(entry.dispatch(ChatEngineCommand.Regenerate("r1")))
        assertTrue(entry.dispatch(ChatEngineCommand.Stop))
        assertTrue(entry.dispatch(ChatEngineCommand.SelectCharacter("c")))
        assertTrue(entry.dispatch(ChatEngineCommand.SwitchSession("b")))
        assertTrue(entry.dispatch(ChatEngineCommand.CreateSession))
        val response = hub.call(uiId, Services.CHAT_SEND, buildJsonObject { put("text", "relay") })
        assertTrue(response.jsonObject.getValue("sent").jsonPrimitive.boolean)
        assertFalse(entry.dispatch(ChatEngineCommand.Send("reject")))
        val log = hub.call(uiId, "test.history").jsonArray.map { it.jsonObject }
        assertEquals(
            listOf("send", "send", "regenerate", "stop", "selectCharacter", "switchSession", "createSession", "send", "send"),
            log.map { it.getValue("action").jsonPrimitive.content },
        )
        assertTrue(log.all { it.getValue("id").jsonPrimitive.content == "a" })
        assertEquals("a.png", log[0].getValue("file").jsonPrimitive.content)
        assertEquals("m1", log[0].getValue("edit").jsonPrimitive.content)
        assertEquals("system", log[1].getValue("role").jsonPrimitive.content)
        assertEquals("r1", log[2].getValue("target").jsonPrimitive.content)
        assertEquals("relay", log[7].getValue("text").jsonPrimitive.content)
        assertEquals("2", log[7].getValue("hops").jsonPrimitive.content)
        assertTrue(nativeCommands.isEmpty())
        manager.setPluginEnabled(engineId, false)
    }

    @Test fun malformedResultRecursionRevocationAndDisableNeverSilentlySend() = runBlocking {
        val manager = setupEngine()
        val hub = manager.hub
        val entry = ChatEngineDispatch(hub, state, this) { error("native fallback") }
        assertFalse(entry.dispatch(ChatEngineCommand.Send("invalid")))
        withTimeout(5000) { assertFalse(entry.dispatch(ChatEngineCommand.Send("loop"))) }
        assertEquals(2, hub.call(uiId, "test.history").jsonArray.size)
        hub.permissionStore.revoke(engineId, PluginPermission.SERVICE_REPLACE)
        assertFalse(entry.dispatch(ChatEngineCommand.Send("revoked")))
        hub.permissionStore.grant(engineId, PluginPermission.SERVICE_REPLACE)
        manager.setPluginEnabled(engineId, false)
        assertFalse(entry.dispatch(ChatEngineCommand.Send("disabled")))
        assertTrue(nativeCommands.isEmpty())
        assertTrue(!state.value.error.isNullOrEmpty())
    }

    @Test fun consumerBindingAlsoControlsChatSendAndOfficialReceivesTypedInput() = runBlocking {
        val manager = setupEngine()
        val hub = manager.hub
        hub.profileStore.setConsumerConnection(uiId, Services.CHAT_ENGINE, "tellev.chat-engine")
        val entry = ChatEngineDispatch(hub, state, this) { error("native fallback") }
        val image = Attachment("x", "x", "image/png", "user/images/x.png")
        val edit = ChatEngineCommand.Send("", listOf(image), editMessageId = "m1")
        assertTrue(entry.dispatch(edit))
        val relay = hub.call(uiId, Services.CHAT_SEND, buildJsonObject { put("text", "hi") })
        assertTrue(relay.jsonObject.getValue("sent").jsonPrimitive.boolean)
        assertEquals(listOf(edit, ChatEngineCommand.Send("hi")), nativeCommands)
        hub.permissionStore.revoke(uiId, PluginPermission.CHAT_WRITE)
        assertFalse(entry.dispatch(ChatEngineCommand.Send("denied")))
        assertEquals(2, nativeCommands.size)
        manager.setPluginEnabled(engineId, false)
    }

    @Test fun plainTextUsesSelectedSendProviderThenTheOriginalConsumersEngineExactlyOnce() = runBlocking {
        val manager = setupEngine()
        val hub = manager.hub
        val id = "community.filter"
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Filter","version":"1.0.0","main":"main.js",
             "provides":["chat.send"],"permissions":["service.replace","chat.write","service.call"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
              ctx.provide("chat.send", (p,c) => {
                if (c.sessionId !== "a") throw Error("missing session");
                if (p.text === "skip") return {sent:false};
                if (p.text === "bad") return {sent:true,forward:"duplicate"};
                return {forward:"prepared " + p.text};
              });
            }};
        """.trimIndent())
        val installed = manager.installDirectory(dir.toPath(), autoEnable = false)
        hub.permissionStore.grantAll(id, installed.manifest.permissions)
        manager.setPluginEnabled(id, true)
        hub.profileStore.setConsumerConnection(uiId, Services.CHAT_SEND, id)
        hub.profileStore.setConsumerConnection(uiId, Services.CHAT_ENGINE, "tellev.chat-engine")
        val entry = ChatEngineDispatch(hub, state, this) { error("native fallback") }
        assertTrue(entry.dispatch(ChatEngineCommand.Send("hello")))
        assertFalse(entry.dispatch(ChatEngineCommand.Send("skip")))
        assertFalse(entry.dispatch(ChatEngineCommand.Send("bad")))
        val edit = ChatEngineCommand.Send("edit", editMessageId = "m2")
        assertTrue(entry.dispatch(edit))
        hub.permissionStore.revoke(id, PluginPermission.SERVICE_CALL)
        assertFalse(entry.dispatch(ChatEngineCommand.Send("blocked")))
        hub.permissionStore.grant(id, PluginPermission.SERVICE_CALL)
        hub.permissionStore.revoke(id, PluginPermission.CHAT_WRITE)
        assertFalse(entry.dispatch(ChatEngineCommand.Send("blocked")))
        assertEquals(listOf(ChatEngineCommand.Send("prepared hello"), edit), nativeCommands)
        assertTrue(hub.call(uiId, "test.history").jsonArray.isEmpty())
        manager.setPluginEnabled(id, false)
        manager.setPluginEnabled(engineId, false)
    }

    @Test fun lateAcceptanceDoesNotClearNextSessionsDraft() = runBlocking {
        val manager = setupEngine()
        val hub = manager.hub
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        hub.profileStore.setGlobalConnection(Services.CHAT_ENGINE, "tellev.chat-engine")
        hub.provideService("tellev.chat-engine", Services.CHAT_ENGINE) { _, _ ->
            entered.complete(Unit)
            release.await()
            buildJsonObject { put("accepted", true) }
        }
        val entry = ChatEngineDispatch(hub, state, this) { error("native fallback") }
        val sent = async { entry.dispatch(ChatEngineCommand.Send("a")) }
        withTimeout(5000) { entered.await() }
        assertFalse(entry.dispatch(ChatEngineCommand.Send("duplicate")))
        state.value = state.value.copy(currentSession = session.copy(id = "b"))
        release.complete(Unit)
        assertFalse(sent.await())
        assertTrue(entry.pendingSessions.value.isEmpty())
        manager.setPluginEnabled(engineId, false)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun viewModelRoutesWithoutComposeAndRestoresOfficialSessionControls() = runBlocking {
        val manager = setupEngine()
        val hub = manager.hub
        val disk = fixture.dataStore
        disk.bootstrap()
        disk.saveCharacter(CharacterCard("char", "Character"))
        val original = ChatMessage("m1", MessageRole.User, "User", "untouched", 1L)
        disk.saveChatSession(session.copy(messages = listOf(original)))
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val store = ViewModelStore()
        Dispatchers.setMain(main)
        try {
            hub.profileStore.setGlobalConnection(Services.CHAT_ENGINE, "tellev.chat-engine")
            val secrets = object : SecretStore {
                override suspend fun putSecret(id: String, value: String) = Unit
                override suspend fun readSecret(id: String): String? = null
                override suspend fun deleteSecret(id: String) = Unit
                override suspend fun listSecretIds() = emptyList<String>()
            }
            val events = MutableSharedFlow<ExtensionEvent>(extraBufferCapacity = 16)
            val host = Proxy.newProxyInstance(ExtensionHost::class.java.classLoader, arrayOf(ExtensionHost::class.java)) { _, method, args ->
                when (method.name) {
                    "getEvents" -> events
                    "setLocalVariableBackend", "setContextProvider", "setMessageVariableBackend", "unload", "flushWrites" -> Unit
                    "emit", "reportHostEvent" -> { events.tryEmit(args[0] as ExtensionEvent); Unit }
                    "emitMutable" -> (args[0] as ExtensionEvent).payload
                    "snapshotExtensionSettings", "collectInjectedPrompts" -> buildJsonObject {}
                    else -> error("Unexpected host method: " + method.name)
                }
            } as ExtensionHost
            val vm = withContext(main) {
                ChatViewModel(
                    disk, ProviderRegistry(emptyList()), DefaultPromptEngine(), secrets, host, ExtensionPermissionManager(),
                    pluginHub = hub, liveChatState = fixture.liveChatState,
                ).also { store.put("chat", it) }
            }
            withTimeout(10000) { vm.uiState.first { !it.isLoading && it.characters.isNotEmpty() } }
            withContext(main) { vm.selectCharacter("char") }
            withTimeout(10000) { vm.uiState.first { !it.isLoading && it.currentSession?.id == "a" } }
            hub.profileStore.setGlobalConnection(Services.CHAT_ENGINE, engineId)
            withContext(main) {
                assertTrue(vm.sendMessage("ask"))
                assertTrue(vm.regenerateResponse("answer"))
                vm.stopGeneration()
                vm.editMessage(0, "replacement")
            }
            withTimeout(5000) {
                while (hub.call(uiId, "test.history").jsonArray.size < 4) delay(10)
            }
            val calls = hub.call(uiId, "test.history").jsonArray.map { it.jsonObject }
            assertEquals(listOf("regenerate", "send", "send", "stop"), calls.map { it["action"]!!.jsonPrimitive.content }.sorted())
            assertEquals("m1", calls.single { it["text"]?.jsonPrimitive?.content == "replacement" }["edit"]!!.jsonPrimitive.content)
            // Long-pressing send after deleting the reply targets the existing user floor.
            // A replacement engine must receive the action, without a second native generation.
            withContext(main) { vm.regenerateLatestReply() }
            val latest = withTimeout(5000) {
                var history = hub.call(uiId, "test.history").jsonArray
                while (history.size == calls.size) {
                    delay(10)
                    history = hub.call(uiId, "test.history").jsonArray
                }
                history.drop(calls.size).single().jsonObject
            }
            assertEquals("regenerate", latest.getValue("action").jsonPrimitive.content)
            assertEquals(original.id, latest.getValue("target").jsonPrimitive.content)
            assertEquals("untouched", disk.readChatSession("a").messages.single().content)
            withContext(main) {
                vm.swipeMessage(0, 1)
                vm.deleteMessage(0)
                vm.renameSession("a", "title")
                vm.deleteSessions(listOf("a"))
                vm.selectPreset("sample")
                vm.selectPersona("persona")
            }
            // This fixture has no persona/preset grants, so those two calls must fail before JS.
            val routed = withTimeout(5000) {
                var observed = hub.call(uiId, "test.history").jsonArray
                while (observed.size < calls.size + 5) {
                    delay(10)
                    observed = hub.call(uiId, "test.history").jsonArray
                }
                observed.drop(calls.size + 1).map { it.jsonObject["action"]!!.jsonPrimitive.content }.toSet()
            }
            assertEquals(setOf("swipeMessage", "deleteMessage", "renameSession", "deleteSessions"), routed)
            assertEquals("untouched", disk.readChatSession("a").messages.single().content)
            hub.profileStore.setGlobalConnection(Services.CHAT_ENGINE, "tellev.chat-engine")
            withContext(main) { vm.createNewSession() }
            withTimeout(10000) { vm.uiState.first { !it.isLoading && it.currentSession?.id?.let { id -> id != "a" } == true } }
            withContext(main) { vm.switchSession("a") }
            withTimeout(10000) { vm.uiState.first { !it.isLoading && it.currentSession?.id == "a" } }
            assertTrue(nativeCommands.isEmpty())
        } finally {
            withContext(main) { store.clear() }
            Dispatchers.resetMain()
            main.close()
            manager.setPluginEnabled(engineId, false)
        }
    }
}
