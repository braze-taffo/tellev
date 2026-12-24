package app.tellev.core.plugin

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.model.CharacterCard
import app.tellev.core.extension.VirtualApiRequest
import app.tellev.core.extension.router.ChatApiHandler
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.PluginPlatformConstants.Slots
import app.tellev.core.plugin.capabilities.string
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginEventDeliveryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun tavernWritesAndCharacterCascadePreserveIdsAndPublishOnlySuccessfulChanges() = runBlocking {
        val fixture = temp.pluginFixture()
        val hub = fixture.manager.hub
        val store = FileStDataStore(fixture.dataStore.layout, onCharacterChatsDeleted = hub::postSessionsDeleted)
        val api = ChatApiHandler(store, Json, onMessagesCommitted = hub::postMessageChanges)
        val card = CharacterCard("lighthouse", "Harbour")
        store.saveCharacter(card)
        store.saveChatSession(ChatSession("story", card.name, card.id, null, emptyList()))
        val events = CopyOnWriteArrayList<PluginEvent>()
        val collect = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            hub.events.collect { if (it.name in Events.chat) events.add(it) }
        }
        fun request(json: String) = VirtualApiRequest("POST", "/api/chats", body = json)
        try {
            val first = """{"id":"a","role":"user","name":"A","content":"First","createdAtMillis":1}"""
            val second = """{"id":"b","role":"user","name":"A","content":"Second","createdAtMillis":2}"""
            assertEquals(200, api.handleAppendMessage("story", request(first)).status)
            val insert = request("""{"message":$second,"before":0}""")
            assertEquals(200, api.handleInsertMessage("story", insert).status)
            assertEquals(409, api.handleInsertMessage("story", insert).status)
            val body = api.handleStGetChat(request("""{"file_name":"story"}""")).body
            val edited = body.replace("First", "Revised")
            val save = request("""{"file_name":"story","chat":$edited}""")
            assertEquals(200, api.handleStSaveChat(save).status)
            assertEquals(200, api.handleStSaveChat(save).status)
            assertEquals(listOf("b", "a"), store.readChatSession("story").messages.map { it.id })
            assertEquals(200, api.handleDeleteMessages("story", request("""{"message_ids":["b"]}""")).status)
            store.deleteCharacter(card.id)
            assertFalse(store.chatSessionExists("story"))
            withTimeout(2_000) { while (events.none { it.name == Events.CHAT_SESSION_DELETED }) delay(10) }
            assertEquals(listOf(Events.CHAT_MESSAGE_SAVED, Events.CHAT_MESSAGE_SAVED, Events.CHAT_MESSAGE_EDITED,
                Events.CHAT_MESSAGE_DELETED, Events.CHAT_SESSION_DELETED), events.map { it.name })
            assertEquals(listOf("a", "b", "a", "b"), events.take(4).map { it.payload.string("messageId") })
            assertEquals("Revised", events[2].payload.string("content"))
        } finally {
            collect.cancelAndJoin()
        }
    }

    @Test fun suspendedActionCannotReturnAfterTheUserRevokesAccess() = runBlocking {
        val manager = temp.pluginFixture().manager
        val hub = manager.hub
        val install = manager.installDirectory(examplePlugin("community-story-markers"), autoEnable = true)
        try {
            hub.permissionStore.grantAll(MARKERS, install.manifest.permissions)
            val start = CompletableDeferred<JsonObject>()
            hub.registerUiActionHandler(MARKERS) { _, payload ->
                start.complete(payload)
                awaitCancellation()
            }
            val entry = hub.uiContributionsForSlot(Slots.CHAT_MESSAGE_AFTER).single { it.pluginId == MARKERS }
            val message = ChatMessage("floor", MessageRole.User, "A", "test", 1L)
            val action = async {
                denied("ACCESS_CHANGED") {
                    hub.performSlotAction(entry, PluginSlotContext("story", "card"), message, { _, _, _ -> fail() }) { fail() }
                }
            }
            val params = withTimeout(2_000) { start.await() }
            assertEquals(JsonPrimitive("test"), params["content"])
            assertEquals(setOf("slot", "contributionId"), params.filterPluginPageContext(emptySet()).keys)
            assertEquals(setOf("notificationId"), buildJsonObject {
                put("notificationId", "note")
                put("sessionId", "story")
            }.filterPluginPageContext(emptySet()).keys)
            hub.permissionStore.revoke(MARKERS, PluginPermission.CHAT_READ)
            withTimeout(1_000) { action.await() }
            assertEquals(0, hub.getViolationCount(MARKERS))
        } finally {
            manager.setPluginEnabled(MARKERS, false)
        }
    }

    @Test fun oldInstallationRemainsManageableWhileNewBrokenDeclarationsAreRejected() = runBlocking {
        val hub = temp.pluginFixture().manager.hub
        val installed = temp.newFolder()
        val installer = PluginPackageInstaller(installed.toPath(), temp.newFolder().toPath(), hub.permissionStore, hub.storageManager)
        val dir = installed.resolve("community.legacy").apply { mkdirs() }
        dir.resolve("main.js").writeText("module.exports = { activate() {} }")
        val manifest = dir.resolve("manifest.json")
        manifest.writeText("""{
          "id":"community.legacy","name":"Previous","version":"1.0.0","main":"main.js",
          "permissions":["ui.register","events"], "listens":["chat.message.saved"],
          "uiContributions":[{"id":"entry","label":"Old","slot":"unknown","action":"emit_event","target":"chat.message.deleted"}]
        }""")
        val issues = PluginManifestValidator.parseAndValidate(manifest.readText()).second.errors
        assertTrue(issues.toString(), issues.map { it.pointer }.containsAll(listOf(
            "/permissions", "/uiContributions/0/slot", "/uiContributions/0/target",
        )))
        denied("INVALID_MANIFEST") { installer.installFromDirectory(dir.toPath()) }
        assertEquals("community.legacy", installer.scanInstalled().single().first.id)
        manifest.writeText(manifest.readText().replace("unknown", ""))
        assertTrue(installer.scanInstalled().isEmpty())
    }

    @Test fun jsDisposerStopsSubscriptionAndDeactivateCanPersistFinalState() = runBlocking {
        val manager = temp.pluginFixture().manager
        val hub = manager.hub
        val id = "fixture.disposal"
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""{
          "id":"$id","name":"Subscriber","version":"1.0.0","main":"main.js","permissions":["events","storage"],
          "lifecycle":"eager"
        }""")
        dir.resolve("main.js").writeText("""
            let savedCtx;
            module.exports = {
                activate(ctx) {
                    savedCtx = ctx;
                    const off = ctx.on("test.custom", () => ctx.storage.set("unexpected", true));
                    off();
                    off();
                    ctx.on("test.custom", e => ctx.storage.set("received", e.payload.value));
                },
                deactivate() { savedCtx.storage.set("stopped", true); }
            };
        """.trimIndent())
        val installed = manager.installDirectory(dir.toPath(), autoEnable = true)
        try {
            hub.permissionStore.grantAll(id, installed.manifest.permissions)
            hub.emit(id, "test.custom", buildJsonObject { put("value", 7) })
            assertNull(hub.storageManager.get(id, "unexpected"))
            assertEquals(JsonPrimitive(7), hub.storageManager.get(id, "received"))
            denied("RESERVED_EVENT") { hub.emit(id, Events.PLUGIN_DISABLED) }
        } finally {
            manager.setPluginEnabled(id, false)
        }
        assertEquals(JsonPrimitive(true), hub.storageManager.get(id, "stopped", checkPermission = false))
    }

    @Test fun oneCommitDeliversAllDeletionsAndSlowConsumersSkipOnlyRedundantStreamSnapshots() = runBlocking {
        val manager = temp.pluginFixture().manager
        val hub = manager.hub
        val installed = manager.installDirectory(examplePlugin("community-story-markers"), autoEnable = true)
        try {
            hub.permissionStore.grantAll(MARKERS, installed.manifest.permissions)
            val resume = CompletableDeferred<Unit>()
            val started = CompletableDeferred<Unit>()
            val ended = CompletableDeferred<Unit>()
            val seen = mutableListOf<String>()
            hub.on(MARKERS, "*") { e ->
                when (e.name) {
                    Events.GENERATION_STARTED -> { started.complete(Unit); resume.await() }
                    Events.CHAT_MESSAGE_DELETED -> seen.add(e.payload.string("messageId"))
                    Events.GENERATION_DELTA -> seen.add(e.payload.string("text"))
                    Events.GENERATION_ENDED -> ended.complete(Unit)
                }
                Unit
            }
            val before = ChatSession("story", "Story", null, null, List(256) { ChatMessage("m$it", MessageRole.User, "A", "x", 1L) })
            hub.postHostEvent(Events.GENERATION_STARTED, JsonObject(emptyMap()), "story")
            withTimeout(2_000) { started.await() }
            hub.postChatCommit(before, before.copy(messages = emptyList()))
            repeat(300) { hub.postHostEvent(Events.GENERATION_DELTA, buildJsonObject { put("text", "delta$it") }, "story") }
            hub.postHostEvent(Events.GENERATION_ENDED, JsonObject(emptyMap()), "story")
            resume.complete(Unit)
            withTimeout(3_000) { ended.await() }
            assertEquals(before.messages.map { it.id } + "delta299", seen)
            assertEquals(0, hub.getViolationCount(MARKERS))
        } finally {
            manager.setPluginEnabled(MARKERS, false)
        }
    }

    @Test fun conversationApiPublishesOnlyCommittedWrites() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            install()
            val events = CopyOnWriteArrayList<PluginEvent>()
            val done = CompletableDeferred<Unit>()
            val subscription = hub.on(actor, "*") { event ->
                if (event.name in Events.chat) events.add(event)
                if (event.name == Events.CHAT_MESSAGE_DELETED) done.complete(Unit)
            }
            try {
                f.dataStore.saveChatSession(ChatSession("saved", "Local", null, null, emptyList()))
                suspend fun send(body: String) = call(Services.HOST_CONVERSATION, body)
                val read = """{"action":"history","sessionId":"saved"}"""
                val rev = send(read).string("revision")
                val append = """{"action":"message.append","sessionId":"saved","revision":"$rev","name":"A","role":"user","content":"First"}"""
                val rev2 = send(append).string("revision")
                denied("CONFLICT") { send(append) }
                val history = send(read)
                assertEquals(rev2, history.string("revision"))
                val message = history.getValue("items").jsonArray.single().jsonObject.string("id")
                val rev3 = send("""{"action":"message.edit","sessionId":"saved","revision":"$rev2","messageId":"$message","content":"Second"}""").string("revision")
                val delete = """{"action":"message.delete","sessionId":"saved","revision":"$rev3","messageId":"$message","confirm":false}"""
                denied("CONFIRMATION_REQUIRED") { send(delete) }
                val removed = send(delete.replace("false", "true"))
                assertEquals(removed.string("revision"), send(read).string("revision"))
                withTimeout(2_000) { done.await() }
                assertEquals(listOf(Events.CHAT_MESSAGE_SAVED, Events.CHAT_MESSAGE_EDITED, Events.CHAT_MESSAGE_DELETED), events.map { it.name })
                assertEquals(listOf("First", "Second"), events.take(2).map { it.payload.string("content") })
                assertTrue(events.all { it.sessionId == "saved" && it.payload.string("messageId") == message })
            } finally {
                subscription.dispose()
                manager.setPluginEnabled(actor, false)
            }
        }
    }
}
