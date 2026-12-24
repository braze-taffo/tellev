package app.tellev.core.plugin

import app.tellev.core.model.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.ChatEngineCommand
import app.tellev.feature.chat.ChatEngineDispatch
import app.tellev.feature.chat.ChatUiState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightStreamTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun chatSendRelayPreviewsAndCancelsTheSelectedJsStreamWithoutAnRpcRetry() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        val id = "community.stream-chat"
        val session = ChatSession("A", "Story", "fixture", null, emptyList())
        f.f.dataStore.saveChatSession(session)
        f.f.liveChatState.update { it.copy(session = session) }
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {"id":"$id","version":"1.0.0","name":"Stream","main":"main.js",
             "provides":["chat.engine","test.stats"],"serviceSpecs":[{"name":"chat.engine","streaming":true}],
             "permissions":["service.replace","service.call","chat.read","chat.write"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports={activate(ctx){
              let attempts=0, rpc=0, aborts=0;
              ctx.provide("test.stats", () => ({attempts,rpc,aborts}));
              ctx.provide("chat.engine", p => {rpc++;return {accepted:false}});
              ctx.provideStream("chat.engine", async (p,emit,signal,meta)=>{
                attempts++;
                if(meta.sessionId!=="A" || meta.callerPluginId!=="tellev.chat-ui") throw Error("wrong consumer");
                if(p.text==="reject") {emit({type:"done",data:{accepted:false}});return}
                if(p.text==="missing") return;
                if(p.text==="error") {emit({type:"error",error:"unavailable"});return}
                if(p.text==="burst") {
                  for(let i=0;i<600;i++) emit(String(i));
                  emit({type:"done",data:{accepted:true}});
                  return;
                }
                if(p.text==="hold") {
                  emit("Load"); emit("ing");
                  await new Promise(resolve=>signal.onAbort(()=>{aborts++;resolve()}));
                  return;
                }
                emit("A");
                emit("B");
                emit({type:"done",data:{accepted:true}});
              });
            }};
        """.trimIndent())
        val pkg = f.manager.installDirectory(dir.toPath(), autoEnable = false)
        f.grants.grantAll(id, pkg.manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        f.hub.profileStore.setConsumerConnection("tellev.chat-ui", Services.CHAT_ENGINE, id)
        val ui = MutableStateFlow(ChatUiState(currentSession = session))
        val dispatch = ChatEngineDispatch(f.hub, ui, this) { error("native fallback") }
        suspend fun stats() = f.hub.call("tellev.chat-ui", "test.stats").jsonObject
        suspend fun send(text: String) = dispatch.dispatch(ChatEngineCommand.Send(text))
        withTimeout(8_000) {
            val pending = async { send("hold") }
            val preview = dispatch.previews.first { it["A"]?.text == "Loading" }
            assertEquals("Loading", preview.getValue("A").text)
            assertFalse(send("duplicate"))
            assertTrue(dispatch.dispatch(ChatEngineCommand.Stop))
            assertFalse(pending.await())
            assertTrue(dispatch.previews.value.isEmpty())
            assertTrue(dispatch.pendingSessions.value.isEmpty())
            while (stats()["aborts"] != JsonPrimitive(1)) delay(10)
            assertTrue(send("ok"))
            assertFalse(send("reject"))
            assertFalse(send("missing"))
            assertFalse(send("error"))
        }
        assertEquals(record("""{"rpc":0,"attempts":5,"aborts":1}"""), stats())
        denied("STREAM_OVERFLOW") {
            f.hub.stream("tellev.chat-ui", Services.CHAT_ENGINE, record("""{"action":"send","text":"burst"}"""), "A")
                .collect { chunk ->
                    // Wait for the interpreter to finish the synchronous burst before draining the queue.
                    if (chunk.text == "0") assertEquals(JsonPrimitive(6), stats()["attempts"])
                    assertFalse(chunk.done || chunk.type == "done")
                }
        }
        assertTrue(f.f.dataStore.readChatSession("A").messages.isEmpty())
    }

    @Test fun swipeCommitPreservesBothVersionsAndProtectsAgainstStaleOrRevokedUpdates() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        f.install()
        val old = ChatMessage("m", MessageRole.Character, "Character", "first", 1L)
            .withGenerationReasoning(MessageReasoning.Parts("first", "saved"), "first", "saved", null, false)
        val session = ChatSession("A", "Story", "fixture", null, listOf(old))
        f.f.dataStore.saveChatSession(session)
        suspend fun history() = f.call(Services.HOST_CONVERSATION, """{"action":"history","sessionId":"A"}""")
        suspend fun commit(revision: String, index: Int) = f.call(Services.HOST_CONVERSATION, """
            {"action":"message.swipe","sessionId":"A","revision":"$revision","messageId":"m",
             "swipeIndex":$index,"content":"second","reasoning":"new"}
        """.trimIndent())
        val initial = history().getValue("revision").jsonPrimitive.content
        val updated = commit(initial, 0)
        assertEquals(JsonPrimitive(1), updated["swipeIndex"])
        val latest = history().getValue("revision").jsonPrimitive.content
        assertNotEquals(initial, latest)
        denied("CONFLICT") { commit(initial, 0) }
        denied("CONFLICT") { commit(latest, 0) }
        f.grants.revoke(f.actor, CHAT_WRITE)
        denied("PERMISSION_DENIED") { commit(latest, 1) }
        val saved = f.f.dataStore.readChatSession("A").messages.single()
        assertEquals("m", saved.id)
        assertEquals(listOf("first", "second"), saved.swipes)
        assertEquals("second", saved.content)
        assertEquals("new", saved.reasoningParts().reasoning)
        assertEquals("saved", saved.selectReasoningSwipe(0).reasoningParts().reasoning)
    }
}
