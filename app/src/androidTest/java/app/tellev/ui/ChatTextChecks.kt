package app.tellev.ui

import app.tellev.TellevGraph
import app.tellev.core.model.CharacterCard
import app.tellev.core.plugin.PluginPlatformConstants.Services
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.*
import org.junit.Assert.*

internal suspend fun verifyChatEditors(
    graph: TellevGraph,
    cache: File,
    await: suspend (String, suspend () -> Boolean) -> Unit,
    screenshot: (String) -> Unit,
    requestRetry: suspend () -> Unit,
    checkVisible: suspend (String, Boolean) -> Unit,
    initializeArchive: suspend () -> Unit,
) {
    val token = UUID.randomUUID().toString()
    val card = CharacterCard("text-$token", "顾止", firstMessage = "欢迎")
    val hub = graph.pluginHub
    val manager = graph.pluginManager
    val disk = graph.dataStore
    val memory = graph.sharedMemoryService.settings
    val previousMemory = memory.read()
    val root = cache.resolve("chat-text-$token").apply { mkdirs() }
    val native = "tellev.chat-engine"
    val engine = "fixture.chat-engine"
    val text = "fixture.chat-text"
    val original = hub.profileStore.activeProfile()
    val wasEnabled = manager.isPluginEnabled(native)
    val installed = mutableListOf<String>()
    val ui = "tellev.chat-ui"
    val allowCommit = CompletableDeferred<Unit>()
    var release: app.tellev.core.plugin.PluginDisposable? = null
    suspend fun install(id: String, service: String, code: String) {
        require(manager.getPluginManifest(id) == null)
        val folder = root.resolve(id).apply { mkdirs() }
        val permissions = if (id == text) "prompt.modify" else "service.call"
        val serves = if (id == text) ",\"fixture.gate\"" else ""
        val streams = if (id == engine) """{"name":"chat.engine","streaming":true}""" else ""
        folder.resolve("manifest.json").writeText("""
            {"id":"$id","version":"1.0.0","name":"$id","main":"main.js","provides":["$service"$serves],"serviceSpecs":[$streams],
             "permissions":["service.replace","chat.read","chat.write","character.read","$permissions"]}
        """.trimIndent())
        folder.resolve("main.js").writeText("module.exports={activate(ctx){$code}};")
        val spec = manager.installDirectory(folder.toPath(), autoEnable = false).manifest
        installed += id
        hub.permissionStore.grantAll(id, spec.permissions)
        manager.setPluginEnabled(id, true)
    }
    try {
        memory.write(app.tellev.core.memory.MemorySettings(enabled = true))
        disk.saveCharacter(card)
        install(engine, Services.CHAT_ENGINE, """
            ctx.provide("chat.engine", p => ctx.call("host.conversation",{action:"apply",command:p}));
            ctx.provideStream("chat.engine", async (p,emit,signal,meta) => {
                if (p.action!=="regenerate" || meta.callerPluginId!=="$ui") throw Error("wrong request");
                const sessionId = meta.sessionId;
                const snap = await ctx.call("host.conversation", {action:"history",sessionId});
                const row = snap.items[0];
                if (row.id!==p.messageId || row.content!=="你好，我们又见面了。") throw Error("wrong floor");
                emit("新"); emit("的候选回复");
                await ctx.call("fixture.gate", {});
                if (signal.aborted) return;
                const saved = await ctx.call("host.conversation", {action:"message.swipe",sessionId,
                    messageId:p.messageId, swipeIndex:row.swipeIndex, revision:snap.revision, content:"新的候选回复"});
                emit({type:"done",data:{started:saved.swipeIndex===1, messageId:saved.messageId}});
            });
        """)
        install(text, Services.CHAT_TEXT, """
            ctx.provide("chat.text.process", (p, meta) => {
                if (meta.callerPluginId!=="$engine" || p.sessionId!==meta.sessionId ||
                    !meta.callerChain.includes("$ui") || !meta.callerChain.includes("$engine"))
                    throw Error("lost origin");
                if (p.phase==="greeting") return {text:p.text+"，初次见面。", variables:{opened:true}};
                if (p.phase==="edit" && p.isEdit && p.context.localVariables.opened)
                    return {text:p.text+"，我们又见面了。", variables:{edited:true}};
                throw Error("unexpected phase");
            });
        """)
        hub.profileStore.setGlobalConnection(Services.CHAT_ENGINE, engine)
        hub.profileStore.setConsumerConnection(engine, Services.CHAT_TEXT, text)
        manager.setPluginEnabled(native, false)
        assertFalse(manager.isPluginEnabled(native))
        val chosen = hub.call(ui, Services.CHAT_ENGINE, buildJsonObject {
            put("action", "selectCharacter")
            put("characterId", card.id)
        }).jsonObject
        assertEquals(card.id, chosen.getValue("selected").jsonPrimitive.content)
        await("delegated greeting") { graph.liveChatState.current().character?.id == card.id }
        val session = requireNotNull(graph.liveChatState.current().session)
        val first = session.messages.single()
        assertEquals("欢迎，初次见面。", first.content)
        initializeArchive()
        await("archive mode in session") {
            graph.liveChatState.current().session?.metadata?.get("tellev_memory_mode") == JsonPrimitive("ARCHIVE")
        }
        await("independent memory service initialized") {
            graph.sharedMemoryService.store.read(session.id)?.mode == "ARCHIVE"
        }
        val receipt = hub.call(ui, Services.CHAT_ENGINE, buildJsonObject {
            put("action", "editMessage")
            put("messageId", first.id)
            put("content", "你好")
        }, session.id).jsonObject
        assertEquals(JsonPrimitive(true), receipt["accepted"])
        await("delegated edit") {
            graph.liveChatState.current().session?.messages?.firstOrNull()?.content == "你好，我们又见面了。"
        }
        await("persisted edit") {
            disk.readChatSession(session.id).messages.single().content == "你好，我们又见面了。"
        }
        val saved = disk.readChatSession(session.id).metadata.getValue("variables").jsonObject
        assertEquals(JsonPrimitive(true), saved["opened"])
        assertEquals(JsonPrimitive(true), saved["edited"])
        screenshot("delegated-text")
        // Pause only this fixture while the UI and the unmodified file are checked independently.
        release = hub.provideService(text, "fixture.gate") { ctx, _ ->
            check(ctx.callerPluginId == engine && ctx.sessionId == session.id)
            allowCommit.await()
            JsonObject(emptyMap())
        }
        requestRetry()
        checkVisible("新的候选回复", true)
        screenshot("stream-draft")
        assertEquals("你好，我们又见面了。", disk.readChatSession(session.id).messages.single().content)
        allowCommit.complete(Unit)
        await("persisted alternative") {
            val row = disk.readChatSession(session.id).messages.single()
            row.id == first.id && row.swipeIndex == 1 && row.swipes == listOf("你好，我们又见面了。", "新的候选回复")
        }
        checkVisible("新的候选回复", false)
        screenshot("stream-saved")
        val back = hub.call(ui, Services.CHAT_ENGINE, buildJsonObject {
            put("action", "swipeMessage")
            put("messageId", first.id)
            put("direction", -1)
        }, session.id).jsonObject
        assertEquals(JsonPrimitive(true), back["accepted"])
        checkVisible("你好，我们又见面了。", false)
        await("selected original saved") {
            val row = disk.readChatSession(session.id).messages.single()
            row.swipeIndex == 0 && row.content == "你好，我们又见面了。" && row.swipes.last() == "新的候选回复"
        }
        hub.call(ui, Services.CHAT_ENGINE, buildJsonObject { put("action", "deselectCharacter") }, session.id)
        await("deselect fixture") { graph.liveChatState.current().session == null }
    } finally {
        allowCommit.complete(Unit)
        release?.dispose()
        memory.write(previousMemory)
        if (wasEnabled && !manager.isPluginEnabled(native)) manager.setPluginEnabled(native, true)
        hub.profileStore.setGlobalConnection(Services.CHAT_ENGINE, original.globalConnections[Services.CHAT_ENGINE])
        hub.profileStore.setConsumerConnection(engine, Services.CHAT_TEXT, original.consumerConnections[engine]?.get(Services.CHAT_TEXT))
        installed.asReversed().forEach { manager.uninstallPlugin(it, keepData = false) }
        disk.listChatSessionSummaries(characterId = card.id).forEach {
            graph.sharedMemoryService.store.delete(it.id)
            disk.deleteChatSession(it.id)
        }
        disk.deleteCharacter(card.id)
        root.deleteRecursively()
    }
}
