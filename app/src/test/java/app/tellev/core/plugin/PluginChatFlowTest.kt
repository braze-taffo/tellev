package app.tellev.core.plugin

import androidx.lifecycle.ViewModelStore
import app.tellev.core.extension.ExtensionEvent
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionPermissionManager
import app.tellev.core.model.*
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.PipelineStages as Stages
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.provider.*
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.StDataStore
import app.tellev.feature.chat.ChatUiState
import app.tellev.feature.chat.ChatViewModel
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real view model, official chat engine, prompt builder, JSONL writes and installed JS. No external model. */
@OptIn(ExperimentalCoroutinesApi::class)
class PluginChatFlowTest {
    @get:Rule val temp = TemporaryFolder()

    private class Model : ProviderAdapter by OpenAiCompatibleAdapter() {
        val requests = CopyOnWriteArrayList<GenerateRequest>()
        var output = "reply[[pause]][[cut]][[star]]"
        var hang = false
        override fun streamGenerate(config: ProviderConfig, request: GenerateRequest) = flow<GenerateChunk> {
            requests.add(request)
            if (hang) awaitCancellation()
            emit(GenerateChunk.Delta("reply", "notes"))
            emit(GenerateChunk.Completed(output, "stop", reasoning = "notes"))
        }
    }

    private class Disk(val delegate: StDataStore) : StDataStore by delegate {
        @Volatile var fail = false
        val commits = CopyOnWriteArrayList<ChatSession>()
        override suspend fun commitChatMutation(
            base: ChatSession, desired: ChatSession, expectedRevision: Long?, operationId: String?,
        ): ChatSession {
            if (fail) throw java.io.IOException("fixture-write-error")
            return delegate.commitChatMutation(base, desired, expectedRevision, operationId).also { commits.add(it) }
        }
    }

    private class FlowTest(val vm: ChatViewModel, val hub: PluginHub, val disk: Disk, val model: Model) {
        val events = CopyOnWriteArrayList<PluginEvent>()
        fun events(name: String) = events.filter { it.name == name }
        suspend fun waitFor(predicate: (ChatUiState) -> Boolean) {
            withTimeout(12_000) {
                while (!predicate(vm.uiState.value)) {
                    vm.uiState.value.error?.let { error(it) }
                    delay(15)
                }
            }
        }
        suspend fun waitEnded(count: Int) {
            waitFor { !it.isGenerating && events(Events.GENERATION_ENDED).size >= count }
            assertNull(vm.uiState.value.error)
            assertEquals(JsonPrimitive("completed"), events(Events.GENERATION_ENDED).last().payload["status"])
        }
    }

    private fun exercise(block: suspend FlowTest.() -> Unit) = runBlocking {
        val model = Model()
        val f = temp.pluginFixture(model)
        val disk = Disk(f.dataStore)
        val hub = f.manager.hub
        val card = CharacterCard("card", "Fixture")
        disk.saveCharacter(card)
        disk.saveChatSession(ChatSession("story", "Fixture", card.id, null, emptyList()))
        val installed = f.manager.installDirectory(examplePlugin("community-story-markers"), autoEnable = true)
        hub.permissionStore.grantAll(MARKERS, installed.manifest.permissions)
        val observer = temp.newFolder("observer")
        observer.resolve("manifest.json").writeText("""
            {"id":"fixture.observer","name":"Observer","version":"1.0.0","main":"main.js",
             "lifecycle":"eager","permissions":["storage","events","chat.read","character.read","prompt.modify"]}
        """.trimIndent())
        observer.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
              const stages = [];
              const events = [];
              ctx.on("*", event => {
                events.push(event.name);
                ctx.storage.set("events", events);
              });
              for (const stage of ["prompt.before_build","prompt.worldbook","prompt.memory","prompt.after_build","prompt.tail"]) {
                ctx.pipeline.register(stage, p => {
                  stages.push(stage);
                  ctx.storage.set("stages", stages);
                  if (stage === "prompt.worldbook") p.injections.push({role:"system",content:"fixture-world"});
                  if (stage === "prompt.memory") p.injections.push({role:"system",content:"fixture-memory"});
                  if (stage === "prompt.tail") p.tailPrompt = "fixture-tail";
                  return p;
                });
              }
            }};
        """.trimIndent())
        val listener = f.manager.installDirectory(observer.toPath(), autoEnable = true)
        hub.permissionStore.grantAll(listener.manifest.id, listener.manifest.permissions)
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val models = ViewModelStore()
        Dispatchers.setMain(main)
        try {
            val vm = withContext(main) {
                ChatViewModel(disk, ProviderRegistry(listOf(model)), PluginAwarePromptEngine(DefaultPromptEngine()) { hub },
                    TestSecrets, host(), ExtensionPermissionManager(), pluginHub = hub, sharedMemoryService = f.memoryService,
                    liveChatState = f.liveChatState).also { models.put("chat", it) }
            }
            val test = FlowTest(vm, hub, disk, model)
            val collect = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { hub.events.collect { test.events.add(it) } }
            try {
                test.waitFor { !it.isLoading && it.characters.isNotEmpty() }
                withContext(main) { vm.selectCharacter("card") }
                test.waitFor { !it.isLoading && it.currentSession?.id == "story" }
                test.waitFor { test.events(Events.CHARACTER_CHANGED).any { ev -> ev.payload["characterId"] == JsonPrimitive("card") } }
                withContext(main) { test.block() }
            } finally {
                collect.cancelAndJoin()
            }
        } finally {
            withContext(main) { models.clear() }
            f.manager.setPluginEnabled(listener.manifest.id, false)
            f.manager.setPluginEnabled(MARKERS, false)
            Dispatchers.resetMain()
            main.close()
        }
    }

    @Test fun chatUsesAllStagesWithOneFinalEventAndPreservesOtherSwipes() = exercise {
        // A late, faulty plugin must not discard earlier prompt changes or crash decoding.
        for (stage in listOf(Stages.PROMPT_BEFORE_BUILD, Stages.PROMPT_WORLDBOOK, Stages.PROMPT_MEMORY,
            Stages.PROMPT_AFTER_BUILD, Stages.PROMPT_TAIL)) {
            hub.registerPipeline("fixture.observer", stage, 500, "bad-$stage") {
                Json.parseToJsonElement("""{"userInput":{},"injections":[{"content":[]}],"messages":[{"content":{}}],"tailPrompt":{}}""").jsonObject
            }
        }
        val source = "[[scene]] A[[pause]][[star]]"
        val storedInput = "【场景】 A……[[star]]"
        val storedReply = "reply……（转场）[[star]]"
        assertTrue(vm.sendMessage(source))
        waitEnded(1)
        val messages = disk.readChatSession("story").messages
        assertEquals(listOf(storedInput, storedReply), messages.map { it.content })
        assertTrue(disk.commits.any { it.messages.lastOrNull()?.content == "reply……[[cut]][[star]]" })
        assertEquals(listOf(storedReply), messages.last().swipes)
        assertEquals("notes", messages.last().reasoningParts().reasoning)
        val prompt = model.requests.single().prompt
        for (token in listOf(storedInput, "fixture-world", "fixture-memory")) {
            assertTrue(prompt.messages.toString(), prompt.messages.any { token in it.content })
        }
        assertEquals("fixture-tail", prompt.tailPrompt)
        val stages = hub.storageManager.get("fixture.observer", "stages")!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf(Stages.PROMPT_BEFORE_BUILD, Stages.PROMPT_WORLDBOOK, Stages.PROMPT_MEMORY,
            Stages.PROMPT_AFTER_BUILD, Stages.PROMPT_TAIL), stages)
        val id = messages.last().id
        assertEquals("reply……（转场）★", hub.processMessageText(Stages.MESSAGE_RENDER, storedReply, "story", id, "assistant"))
        assertEquals(storedReply, disk.readChatSession("story").messages.last().content)
        assertEquals(listOf(Events.CHAT_MESSAGE_SAVED, Events.GENERATION_STARTED, Events.GENERATION_DELTA,
            Events.CHAT_MESSAGE_SAVED, Events.GENERATION_ENDED), events.map { it.name }.filter { it.startsWith("generation.") || it == Events.CHAT_MESSAGE_SAVED })
        assertEquals(JsonPrimitive(storedReply), events(Events.CHAT_MESSAGE_SAVED).last().payload["content"])
        model.output = "second[[cut]]"
        assertTrue(vm.regenerateResponse(id))
        waitEnded(2)
        val regenerated = disk.readChatSession("story").messages.last()
        assertEquals(id, regenerated.id)
        assertEquals(listOf(storedReply, "second（转场）"), regenerated.swipes)
        assertEquals(1, regenerated.swipeIndex)
        assertEquals(3, events(Events.CHAT_MESSAGE_SAVED).size)
        assertEquals(JsonPrimitive(true), events(Events.CHAT_MESSAGE_SAVED).last().payload["isRegeneration"])
        assertTrue(events(Events.CHAT_MESSAGE_EDITED).isEmpty())
        vm.editMessage(1, "edited[[pause]]")
        waitFor { events(Events.CHAT_MESSAGE_EDITED).size == 1 }
        assertEquals(JsonPrimitive("edited……"), events(Events.CHAT_MESSAGE_EDITED).single().payload["content"])
        assertEquals("edited……", disk.readChatSession("story").messages[1].content)
        vm.deleteMessage(1)
        waitFor { events(Events.CHAT_MESSAGE_DELETED).size == 1 }
        assertEquals(JsonPrimitive(id), events(Events.CHAT_MESSAGE_DELETED).single().payload["messageId"])
        assertEquals(1, disk.readChatSession("story").messages.size)
        vm.createNewSession()
        waitFor { it.currentSession != null && it.currentSession.id != "story" && !it.isLoading }
        vm.deleteSessions(listOf("story"))
        waitFor { events(Events.CHAT_SESSION_DELETED).any { ev -> ev.sessionId == "story" } }
        val expected = listOf(Events.CHARACTER_CHANGED, Events.CHAT_SESSION_CHANGED, Events.CHAT_MESSAGE_SAVED,
            Events.CHAT_MESSAGE_EDITED, Events.CHAT_MESSAGE_DELETED, Events.CHAT_SESSION_DELETED, Events.GENERATION_STARTED,
            Events.GENERATION_DELTA, Events.GENERATION_ENDED)
        waitFor { hub.storageManager.get("fixture.observer", "events")?.jsonArray?.contains(JsonPrimitive(Events.CHAT_SESSION_DELETED)) == true }
        val names = hub.storageManager.get("fixture.observer", "events")!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(names.toString(), names.containsAll(expected))
    }

    @Test fun userEditRunsOnceAndLinksReplacementWhileFailedPostProcessorPreservesReply() = exercise {
        val runs = CopyOnWriteArrayList<JsonObject>()
        hub.registerPipeline(MARKERS, Stages.MESSAGE_BEFORE_SEND, 1, "measure") { input ->
            runs.add(input)
            input
        }
        assertTrue(vm.sendMessage("initial"))
        waitEnded(1)
        val original = disk.readChatSession("story").messages.first()
        model.output = "second[[pause]]"
        hub.registerPipeline(MARKERS, Stages.MESSAGE_AFTER_RECEIVE, 1, "fail") { error("test") }
        vm.editMessage(0, "[[scene]] revised[[pause]]")
        waitEnded(2)
        val saved = disk.readChatSession("story").messages
        assertEquals(listOf("【场景】 revised……", "second……"), saved.map { it.content })
        assertEquals(2, runs.size)
        assertEquals(JsonPrimitive(true), runs.last()["isEdit"])
        val edit = events(Events.CHAT_MESSAGE_EDITED).single().payload
        assertEquals(JsonPrimitive(original.id), edit["previousMessageId"])
        assertEquals(JsonPrimitive(saved.first().id), edit["messageId"])
        assertEquals(4, events(Events.CHAT_MESSAGE_SAVED).size)
        assertEquals(1, hub.getViolationCount(MARKERS))
    }

    @Test fun rejectedEditsDoNotPublishAndCancelledOrEmptyRepliesAlwaysEnd() = exercise {
        model.hang = true
        assertTrue(vm.sendMessage("first"))
        waitFor { model.requests.size == 1 }
        vm.stopGeneration()
        waitFor { events(Events.GENERATION_ENDED).size == 1 && !it.isGenerating }
        assertEquals(JsonPrimitive("cancelled"), events(Events.GENERATION_ENDED).single().payload["status"])
        model.hang = false
        model.output = ""
        assertTrue(vm.sendMessage("second"))
        withTimeout(10_000) { vm.uiState.first { it.error != null && !it.isGenerating } }
        assertEquals(2, events(Events.GENERATION_ENDED).size)
        assertEquals(JsonPrimitive("EMPTY_REPLY"), events(Events.GENERATION_ENDED).last().payload["error"])
        disk.fail = true
        vm.deleteMessage(0)
        withTimeout(10_000) { vm.uiState.first { it.error?.contains("fixture-write-error") == true } }
        assertTrue(events(Events.CHAT_MESSAGE_DELETED).isEmpty())
        assertEquals(2, disk.readChatSession("story").messages.size)
    }

    private object TestSecrets : SecretStore {
        override suspend fun putSecret(id: String, value: String) = Unit
        override suspend fun readSecret(id: String): String? = null
        override suspend fun deleteSecret(id: String) = Unit
        override suspend fun listSecretIds() = emptyList<String>()
    }

    private fun host(): ExtensionHost {
        val flow = MutableSharedFlow<ExtensionEvent>(extraBufferCapacity = 128)
        return Proxy.newProxyInstance(ExtensionHost::class.java.classLoader, arrayOf(ExtensionHost::class.java)) { _, method, args ->
            when (method.name) {
                "setLocalVariableBackend", "setContextProvider", "setMessageVariableBackend", "unload", "flushWrites" -> Unit
                "getEvents" -> flow
                "emit", "reportHostEvent" -> { flow.tryEmit(args[0] as ExtensionEvent); Unit }
                "emitMutable" -> (args[0] as ExtensionEvent).payload
                "snapshotExtensionSettings", "collectInjectedPrompts" -> buildJsonObject {}
                else -> error("Unexpected extension host operation " + method.name)
            }
        } as ExtensionHost
    }
}
