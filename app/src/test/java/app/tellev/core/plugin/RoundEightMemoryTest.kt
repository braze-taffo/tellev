package app.tellev.core.plugin

import app.tellev.core.memory.*
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.string
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightMemoryTest {
    @get:Rule val dir = TemporaryFolder()

    private fun story() = ChatSession("one", "Local", null, null, listOf(
        ChatMessage("q", MessageRole.User, "User", "Where?", 1),
        ChatMessage("a", MessageRole.Character, "A", "The red lighthouse.", 2),
    ))

    @Test fun recordsSurviveDisabledBundledProviderAndRejectRacesAndChangedSources() = runBlocking {
        val f = ParityFixture(dir)
        f.start()
        f.install()
        f.install("another.provider")
        val service = Services.HOST_CONVERSATION
        val files = f.f.dataStore
        files.saveChatSession(story())
        fun request(action: String, revision: String? = null, fields: JsonObjectBuilder.() -> Unit = {}) =
            buildJsonObject {
                put("action", action)
                put("sessionId", "one")
                revision?.let { put("revision", it) }
                fields()
            }
        suspend fun call(p: JsonObject, actor: String = f.actor) = f.hub.call(actor, service, p, "one").jsonObject
        suspend fun view() = call(request("memory.read"))
        val chat = view().string("chatRevision")
        call(request("memory.select", chat) { put("mode", "EPISODIC"); put("confirm", true) })
        denied("CONFLICT") {
            call(request("memory.select", view().string("chatRevision")) { put("mode", "ARCHIVE"); put("confirm", true) })
        }
        f.manager.setPluginEnabled(MEMORY_ACTOR, false)
        val revision = view().string("revision")
        fun save(rev: String, source: String = "a", text: String = "lighthouse") = request("memory.commit", rev) {
            putJsonArray("records") {
                addJsonObject {
                    put("id", "note"); put("text", text)
                    putJsonArray("sourceIds") { add(source) }
                }
            }
        }
        denied("INVALID_PARAMS") { call(save(revision, "unknown")) }
        val attempts = listOf(f.actor, "another.provider").map { id ->
            async { runCatching { call(save(revision), id) } }
        }.awaitAll()
        assertEquals(1, attempts.count { it.isSuccess })
        assertEquals("CONFLICT", (attempts.single { it.isFailure }.exceptionOrNull() as PluginException).code)
        val next = view()
        assertEquals("lighthouse", next.getValue("records").jsonArray.single().jsonObject.string("text"))
        assertEquals("a", next.getValue("processedIds").jsonArray.single().jsonPrimitive.content)
        f.manager.setPluginEnabled(MEMORY_ACTOR, true)
        val status = f.call(Services.MEMORY_STATUS, """{"sessionId":"one"}""")
        assertEquals("lighthouse", status.getValue("records").jsonArray.single().jsonObject.string("text"))
        denied("CONFIRMATION_REQUIRED") {
            call(request("memory.commit", next.string("revision")) { put("replace", true) })
        }
        f.f.memoryService.editIfIdle {
            denied("BUSY") { call(save(next.string("revision"))) }
        }
        call(request("message.edit", next.string("chatRevision")) {
            put("messageId", "a"); put("content", "Blue house.")
        })
        denied("CONFLICT") { call(save(next.string("revision"))) }
        assertEquals(JsonPrimitive(true), view()["needsRebuild"])
        assertTrue(view().getValue("records").jsonArray.isEmpty())
        f.grants.revoke(f.actor, CHAT_WRITE)
        denied("PERMISSION_DENIED") { call(save(view().string("revision"))) }
        f.grants.revoke(f.actor, CHAT_READ)
        denied("PERMISSION_DENIED") { view() }
    }

    @Test fun manualServiceCommandsRespectModeSessionAndConfirmation() = runBlocking {
        val f = ParityFixture(dir)
        f.start()
        f.install()
        f.f.dataStore.saveChatSession(story().withMemoryMode(MemoryMode.EPISODIC))
        val service = Services.MEMORY_MANAGE
        suspend fun run(command: String) = f.hub.call(f.actor, service, record(command), "one").jsonObject
        denied("STALE_SESSION") { run("""{"action":"add","sessionId":"other","text":"Wrong"}""") }
        denied("CONFLICT") { run("""{"action":"initialize","mode":"ARCHIVE"}""") }
        val added = run("""{"action":"add","subject":"Port","text":"The lighthouse"}""")
        assertEquals(JsonPrimitive(true), added.getValue("records").jsonArray.single().jsonObject["manual"])
        denied("CONFIRMATION_REQUIRED") { run("""{"action":"clear"}""") }
        assertEquals(1, f.f.memoryService.store.read("one")?.records?.size)
        assertTrue(run("""{"action":"clear","confirm":true}""").getValue("records").jsonArray.isEmpty())
        assertEquals(setOf("q","a"), f.f.memoryService.store.read("one")?.baselineIds)
    }

    @Test fun storedMemoryUsesSelectedOfflineTextAndVectorServicesAndNoUnselectedFallback() = runBlocking {
        val f = ParityFixture(dir)
        f.start()
        f.install()
        val id = "community.remember"
        val folder = dir.newFolder()
        folder.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Memory","version":"1.0.0","main":"main.js",
            "provides":["memory.embed","llm.generate","fixture.count"],
            "serviceSpecs":[{"name":"llm.generate","streaming":true}],
            "permissions":["chat.read","llm.invoke","service.replace","service.call"]}
        """.trimIndent())
        folder.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                let hits = 0;
                ctx.provide("fixture.count", () => ({hits}));
                ctx.provide("memory.embed", (p,call) => {
                    if (call.sessionId !== "one" || call.callerPluginId !== "tellev.memory" ||
                        Object.keys(p).join() !== "input") throw Error("Unexpected vector request");
                    hits++;
                    if (p.input === "bad data") return {vector:[1,"x",2]};
                    return {vector:[0.25,0.5]};
                });
                ctx.provideStream("llm.generate", (p,emit,signal,call) => {
                    if (call.sessionId !== "one" || p.apiKey || p.baseUrl) throw Error("Unexpected summary");
                    emit({type:"done",done:true,text:JSON.stringify({facts:[{text:"Lighthouse",importance:4}]})});
                });
            }};
        """.trimIndent())
        val pkg = f.manager.installDirectory(folder.toPath(), autoEnable = false)
        f.grants.grantAll(id, pkg.manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        for (name in listOf(Services.MEMORY_EMBED, Services.LLM_GENERATE)) {
            f.hub.profileStore.setConsumerConnection(MEMORY_ACTOR, name, id)
        }
        f.grants.revoke(MEMORY_ACTOR, NETWORK)
        val memory = f.f.memoryService
        val session = story().withMemoryMode(MemoryMode.EPISODIC)
        f.f.dataStore.saveChatSession(session)
        memory.settings.write(MemorySettings(enabled = true, vectorEnabled = true))
        suspend fun count() = f.call("fixture.count", "{}").getValue("hits").jsonPrimitive.int
        f.call(Services.MEMORY_MANAGE, """{"sessionId":"one","action":"rebuild"}""")
        val doc = memory.store.read(session.id)!!
        assertEquals(doc.toString(), 1, doc.records.size)
        val item = doc.records.single()
        assertEquals(id, item.vectorProvider)
        assertEquals(listOf(0.25f, 0.5f), item.vector)
        val result = memory.context(session, "unrelated", emptySet())
        assertTrue(result, "Lighthouse" in result)
        assertEquals(2, count())
        memory.rebuildVectors(session.id)
        assertEquals(3, count())
        assertNull(memory.embedding.vector(id, session.id, "bad data"))
        assertEquals(4, count())
        f.grants.revoke(id, CHAT_READ)
        assertNull(memory.embedding.vector(id, session.id, "secret"))
        assertTrue(runCatching { memory.rebuildVectors(session.id) }.isFailure)
        assertEquals(4, count())
        assertEquals(item, memory.store.read(session.id)!!.records.single())
    }
}
