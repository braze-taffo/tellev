package app.tellev.core.plugin

import app.tellev.core.memory.MemoryMode
import app.tellev.core.memory.MemorySettings
import app.tellev.core.memory.withMemoryMode
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.OpenAiCompatibleAdapter
import app.tellev.core.provider.ProviderAdapter
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderRegistry
import app.tellev.feature.chat.ChatMemoryActions
import app.tellev.feature.chat.ChatSessionRuntime
import app.tellev.feature.chat.ChatUiState
import app.tellev.feature.chat.parseMemoryRecordsFromJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MemoryRoutingTest {
    @get:Rule val temp = TemporaryFolder()
    private val caller = "tellev.chat-engine"
    private val provider = "tellev.memory"
    private val rebuild = buildJsonObject { put("action", "rebuild"); put("sessionId", "A") }

    private fun fixture(vararg adapters: ProviderAdapter) = runBlocking {
        val f = PluginRound2ArchitectureTest().createFullFixture(
            temp.newFolder().toPath(), providerRegistry = ProviderRegistry(adapters.toList()),
        )
        f.dataStore.bootstrap()
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))
        f
    }

    @Test fun longBatchesKeepMakingProgressAndShortOperationsKeepTheirLimit() {
        val hub = fixture().manager.hub
        runTest {
            val stages = mutableListOf<String>()
            val idle = PluginRpcTimeout.MEMORY_IDLE_MS
            for (service in listOf(Services.MEMORY_MANAGE, Services.MEMORY_RECORD)) {
                hub.provideService(provider, service) { ctx, _ ->
                    repeat(3) { step ->
                        ctx.reportProgress?.invoke("step $step")
                        delay(idle - 1_000L)
                    }
                    buildJsonObject { put("ok", true) }
                }
                for (action in if (service == Services.MEMORY_RECORD) listOf("record")
                    else listOf("rebuild", "retry", "resume", "rebuild_vectors")) {
                    stages.clear()
                    val params = buildJsonObject { put("action", action) }
                    hub.call(caller, service, params, onProgress = { stages.add(it) })
                    assertEquals(listOf("step 0", "step 1", "step 2"), stages)
                }
            }
            assertEquals(0, hub.getViolationCount(provider))
            hub.provideService(provider, Services.MEMORY_MANAGE) { ctx, _ ->
                assertEquals(30_000L, ctx.timeoutMs)
                delay(31_000L)
                buildJsonObject {}
            }
            denied("TIMEOUT") {
                hub.call(caller, Services.MEMORY_MANAGE, buildJsonObject { put("action", "correct") })
            }
            assertEquals(1, hub.getViolationCount(provider))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun stalledBatchExplicitDeadlineAndCallerCancellationRemainDistinct() {
        val hub = fixture().manager.hub
        runTest {
            var cancelled = 0
            hub.provideService(provider, Services.MEMORY_MANAGE) { ctx, _ ->
                try {
                    delay(10)
                    ctx.reportProgress?.invoke("one")
                    delay(10)
                    ctx.reportProgress?.invoke("two")
                    awaitCancellation()
                } finally {
                    cancelled++
                }
            }
            val outer = runCatching {
                withTimeout(25) { hub.call(caller, Services.MEMORY_MANAGE, rebuild) }
            }.exceptionOrNull()
            assertTrue(outer is TimeoutCancellationException)
            assertEquals(0, hub.getViolationCount(provider))
            val start = testScheduler.currentTime
            denied("TIMEOUT") { hub.call(caller, Services.MEMORY_MANAGE, rebuild, timeoutMs = 25) }
            assertEquals(25L, testScheduler.currentTime - start)
            val waiting = testScheduler.currentTime
            denied("TIMEOUT") { hub.call(caller, Services.MEMORY_MANAGE, rebuild) }
            assertEquals(PluginRpcTimeout.MEMORY_IDLE_MS + 20L, testScheduler.currentTime - waiting)
            assertEquals(3, cancelled)
            assertEquals(2, hub.getViolationCount(provider))
        }
    }

    @Test fun revokingChatAccessInterruptsMemoryWithoutCountingATimeout() = runBlocking {
        val hub = fixture().manager.hub
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        hub.provideService(provider, Services.MEMORY_RECORD) { ctx, _ ->
            try {
                ctx.reportProgress?.invoke("working")
                started.complete(Unit)
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        withTimeout(5_000) {
            val running = async { runCatching { hub.call(caller, Services.MEMORY_RECORD, sessionId = "A") } }
            started.await()
            hub.permissionStore.revoke(provider, PluginPermission.CHAT_READ)
            val failure = running.await().exceptionOrNull()
            assertEquals("ACCESS_CHANGED", (failure as? PluginException)?.code)
            stopped.await()
            assertEquals(0, hub.getViolationCount(provider))
        }
    }

    @Test fun sourceIdsSurviveRecordStatusAndRebuildAndStayInTheOriginalChat() = runBlocking {
        val steps = Channel<Int>(Channel.UNLIMITED)
        val proceed = Channel<Unit>(Channel.UNLIMITED)
        var calls = 0
        val model = object : ProviderAdapter by OpenAiCompatibleAdapter() {
            override fun streamGenerate(config: ProviderConfig, request: GenerateRequest) = flow<GenerateChunk> {
                steps.send(++calls)
                proceed.receive()
                emit(GenerateChunk.Completed("""{"summary":"turn $calls","state":[],"events":[]}""", "stop"))
            }
        }
        val f = fixture(model)
        val hub = f.manager.hub
        val memory = f.memoryService
        memory.settings.write(MemorySettings(enabled = true, customBaseUrl = "https://fixture.invalid", customModel = "fake"))
        val original = ChatSession("A", "Story", "fixture", null, emptyList()).withMemoryMode(MemoryMode.ARCHIVE)
        f.dataStore.saveChatSession(original)
        memory.initialize(original, MemoryMode.ARCHIVE)
        val chat = original.copy(messages = (1..3).flatMap { i ->
            listOf(ChatMessage("u$i", MessageRole.User, "Reader", "Which box?", 2L * i),
                ChatMessage("r$i", MessageRole.Character, "Test", "Box $i.", 2L * i + 1))
        })
        f.dataStore.saveChatSession(chat)
        val state = MutableStateFlow(ChatUiState(currentSession = chat, messages = chat.messages))
        val runtime = ChatSessionRuntime(f.dataStore)
        try {
            withTimeout(10_000) {
                val actions = ChatMemoryActions(this, state, runtime, memory, hub)
                actions.rebuildMemory()
                for (i in 1..3) {
                    assertEquals(i, steps.receive())
                    if (i <= 2) state.first { it.memoryStatus == "整理第 $i/3 段" }
                    if (i == 2) state.value = ChatUiState(currentSession = original.copy(id = "B"), memoryStatus = "B")
                    proceed.send(Unit)
                }
            }
            assertEquals("B", state.value.memoryStatus)
            assertTrue(state.value.memoryRecords.isEmpty())
            val sources = (1..3).map { listOf("u$it", "r$it") }
            assertEquals(sources, memory.store.read("A")!!.records.map { it.sourceIds })
            for (service in listOf(Services.MEMORY_RECORD, Services.MEMORY_STATUS)) {
                val response = hub.call(caller, service, sessionId = "A", params = buildJsonObject {
                    put("sessionId", "A")
                }).jsonObject
                val rows = response["records"]!!.jsonArray
                assertEquals(sources, parseMemoryRecordsFromJson(rows)!!.map { it.sourceIds })
                assertTrue(rows.none { "vector" in it.jsonObject || "links" in it.jsonObject })
            }
            state.value = ChatUiState(currentSession = chat, messages = chat.messages)
            withTimeout(5_000) {
                val actions = ChatMemoryActions(this, state, runtime, memory, hub)
                actions.refreshMemory()
                state.first { it.memoryRecords.size == 3 }
                assertEquals(sources, state.value.memoryRecords.map { it.sourceIds })
                actions.correctMemory(state.value.memoryRecords.first().id, "Changed")
                state.first { it.memoryRecords.first().manual }
                assertTrue(state.value.memoryRecords.first().sourceIds.isEmpty())
            }
            assertEquals(3, calls)
            assertEquals(chat.messages.map { it.content }, f.dataStore.readChatSession("A").messages.map { it.content })
        } finally {
            runtime.sessionWriteScope.cancel()
        }
    }

    @Test fun quickJsMemoryProgressReachesOnlyTheActiveCall() = runBlocking {
        val f = fixture()
        val manager = f.manager
        val hub = manager.hub
        val id = "community.memory-progress"
        val folder = temp.newFolder()
        folder.resolve("manifest.json").writeText("""
            {
              "id":"$id","name":"Memory tests","version":"1.0.0","main":"main.js",
              "provides":["memory.manage","test.memory.client"],
              "permissions":["chat.read","chat.write","storage","service.replace","service.call"]
            }
        """.trimIndent())
        folder.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
              let previous;
              ctx.provide("memory.manage", (p, call) => {
                if (previous) previous("stale");
                previous = call.reportProgress;
                call.reportProgress(p.sessionId);
                return {ok:true};
              });
              ctx.provide("test.memory.client", async () => {
                const steps = [];
                const result = await ctx.call("memory.record", {sessionId:"A"}, {
                  onProgress: stage => steps.push(stage)
                });
                return {timeout:result.timeout, steps};
              });
            }};
        """.trimIndent())
        val installed = manager.installDirectory(folder.toPath(), autoEnable = false)
        hub.permissionStore.grantAll(id, installed.manifest.permissions)
        manager.setPluginEnabled(id, true)
        try {
            hub.profileStore.setGlobalConnection(Services.MEMORY_MANAGE, id)
            val stages = mutableListOf<String>()
            for (session in listOf("A", "B")) {
                val params = buildJsonObject { put("sessionId", session); put("action", "rebuild") }
                hub.call(caller, Services.MEMORY_MANAGE, params, sessionId = session, onProgress = { stages.add(it) })
            }
            assertEquals(listOf("A", "B"), stages)
            hub.provideService(provider, Services.MEMORY_RECORD) { ctx, _ ->
                ctx.reportProgress?.invoke("loading 'A'")
                buildJsonObject { put("timeout", ctx.timeoutMs) }
            }
            val reply = hub.call(caller, "test.memory.client").jsonObject
            assertEquals(PluginRpcTimeout.MEMORY_IDLE_MS.toString(), reply["timeout"].toString())
            assertEquals(Json.parseToJsonElement("""["loading 'A'"]"""), reply["steps"])
        } finally {
            manager.setPluginEnabled(id, false)
        }
    }

    @Test fun legacyAndMalformedRecordsDoNotHideOtherSources() {
        val records = Json.parseToJsonElement("""
            [
                {"id":"a","text":"legacy","sourceMessageId":"one"},
                {"id":"b","text":"manual","manual":true,"sourceMessageId":"old"},
                {"id":"c","text":"array","sourceIds":["a",null,{},1,"b","a",""],"sourceMessageId":"other"},
                {"id":"d","text":"unknown"},
                {"id":"e","text":"removed","sourceIds":[],"sourceMessageId":"old"}
            ]
        """).jsonArray
        val rows = parseMemoryRecordsFromJson(records)!!
        assertEquals(listOf(listOf("one"), emptyList(), listOf("a", "b"), emptyList(), emptyList()), rows.map { it.sourceIds })
        assertTrue(rows[1].manual)
        assertFalse(rows[3].manual)
    }
}
