package app.tellev.core.plugin

import app.tellev.core.model.*
import app.tellev.feature.chat.CardLayout
import app.tellev.feature.chat.cardLayoutResponse
import app.tellev.feature.chat.confirmLongPress
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.ChatEngineCommand
import app.tellev.core.plugin.capabilities.*
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightChatTest {
    @get:Rule val temp = TemporaryFolder()
    private val session = ChatSession("s", "Session", "card", null, emptyList())
    private val commands = mutableListOf<ChatEngineCommand>()
    private val image = Base64.getDecoder().decode("iVBORw0KGgo=")

    private suspend fun fixture(): ParityFixture = ParityFixture(temp).also { fx ->
        fx.start()
        fx.install()
        fx.f.liveChatState.update { it.copy(session = session, engineHandler = commands::add) }
    }

    @Test fun compareAndReplaceAffectsOnlyTheVisibleCandidateAndRejectsStaleTimeEdits() {
        val row = ChatMessage("m", MessageRole.Character, "A", "Morning", 0,
            swipes = listOf("First", "Morning"), swipeIndex = 1)
        val story = session.copy(messages = listOf(row))
        val update = ChatEngineCommand.ReplaceText("m", "Morning", 1, "Later")
        val result = update.applyTo(story)!!.messages.single()
        assertEquals("Later", result.content)
        assertEquals(listOf("First", "Later"), result.swipes)
        assertNull(update.applyTo(session))
        assertNull(update.copy(swipeIndex = 0).applyTo(story))
        assertNull(update.copy(previousContent = "Earlier").applyTo(story))
        assertNotEquals(clockTargetVersion(row), clockTargetVersion(row.copy(swipeIndex = 0)))
        assertNotEquals(clockTargetVersion(row), clockTargetVersion(row.copy(content = "Later")))
    }

    @Test fun nestedPhoneAndGalleryCallsKeepOriginEvenWhenJsOmitsOrChangesOptions() = runBlocking {
        val fx = fixture()
        val id = "community.session"
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Scope","version":"1.0.0","main":"main.js","provides":["test.forward"],
             "permissions":["service.call","chat.read","wechat.read"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                ctx.provide("test.forward", async p => {
                    await Promise.resolve();
                    try { return await ctx.call(p.service, {action:"read"}, p.options); }
                    catch (error) { return {code:error.code}; }
                });
            }};
        """.trimIndent())
        val manifest = fx.manager.installDirectory(dir.toPath()).manifest
        fx.grants.grantAll(id, manifest.permissions)
        fx.manager.setPluginEnabled(id, true)
        for (service in listOf(Services.HOST_WECHAT, Services.HOST_GALLERY)) {
            fx.hub.registerHostCapability(service, { setOf(CHAT_READ) }) { ctx, _ ->
                buildJsonObject { put("session", ctx.sessionId) }
            }
            suspend fun invoke(options: String) = fx.hub.call(fx.actor, "test.forward",
                record("""{"service":"$service","options":$options}"""), sessionId = "old").jsonObject
            assertEquals("old", invoke("{}").string("session"))
            assertEquals("STALE_SESSION", invoke("""{"sessionId":"new","callCtx":{"callerChain":[]}}""").string("code"))
        }
        for (service in listOf(Services.CHAT_ENGINE, Services.CHAT_SEND)) {
            val wrong = record("""{"service":"$service","options":{"sessionId":"new"}}""")
            val answer = fx.hub.call(fx.actor, "test.forward", wrong, sessionId = "old").jsonObject
            assertEquals("STALE_SESSION", answer.string("code"))
        }
    }

    @Test fun replacementCanCommitSelectedStateChangesOnceAndCannotForgeAnotherDelegation() = runBlocking {
        val fx = fixture()
        val id = "community.editor"
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Editor","version":"1.0.0","main":"main.js","provides":["chat.engine","test.other"],
             "permissions":["service.call","service.replace","media","chat.read","chat.write","preset.read","preset.write","persona.manage"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
              ctx.provide("chat.engine", async p => {
                if (p.action === "send") {
                  if (p.attachments[0].relativePath) throw Error("file path");
                  const bytes = await ctx.call("host.resources",{action:"read",handle:p.attachments[0].handle});
                  return {accepted: bytes.base64 === "iVBORw0KGgo="};
                }
                return ctx.call("host.conversation", {action:"apply", command:p});
              });
              ctx.provide("test.other", async p => {
                try {
                  return await ctx.call("host.conversation",{action:"apply",command:{action:"createSession"}},
                    {callCtx:{callChain:["$id:chat.engine"]}});
                } catch (e) {return {code:e.code};}
              });
            }};
        """.trimIndent())
        val installed = fx.manager.installDirectory(dir.toPath())
        fx.grants.grantAll(id, installed.manifest.permissions)
        fx.manager.setPluginEnabled(id, true)
        fx.hub.profileStore.setGlobalConnection(Services.CHAT_ENGINE, id)
        val changes = listOf(
            ChatEngineCommand.SwipeMessage("m", -1), ChatEngineCommand.EditMessage("m", "edited"),
            ChatEngineCommand.ReplaceText("m", "old", 1, "edited exactly"),
            ChatEngineCommand.DeleteMessage("m"), ChatEngineCommand.RenameSession("s", "renamed"),
            ChatEngineCommand.DeleteSessions(listOf("old")), ChatEngineCommand.SelectPreset("p"),
            ChatEngineCommand.SelectPersona("a"), ChatEngineCommand.DeselectCharacter,
        )
        for (command in changes) assertTrue(command.dispatch(fx.hub, "s"))
        assertEquals(changes, commands)
        val path = "user/images/att-demo.png"
        val file = fx.f.dataStore.layout.root.resolve(path)
        Files.createDirectories(file.parent)
        Files.write(file, image)
        assertTrue(ChatEngineCommand.Send("photo", listOf(Attachment("img", "photo.png", "image/png", path))).dispatch(fx.hub, "s"))
        assertEquals("PERMISSION_DENIED", fx.call("test.other", "{}").string("code"))
        fx.grants.revoke(id, CHAT_WRITE)
        denied("PERMISSION_DENIED") { changes.first().dispatch(fx.hub, "s") }
        assertEquals(changes, commands)
    }

    @Test fun selectedLayoutAndLongPressPolicySeeOnlyTheirOwnInputs() = runBlocking {
        val fx = fixture()
        val dir = temp.newFolder()
        val id = "community.display"
        dir.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Display","version":"1.0.0","main":"main.js",
             "provides":["chat.gesture","chat.card.layout"],"permissions":["service.replace","ui.register","chat.read"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports={activate(ctx) {
              ctx.provide("chat.gesture", p => ({action:p.messageId === "m" ? "handled" : "confirmRegenerate"}));
              ctx.provide("chat.card.layout", p => ({mode:"viewport",maxHeightDp:p.availableHeightDp * 4}));
            }};
        """.trimIndent())
        val installed = fx.manager.installDirectory(dir.toPath())
        fx.grants.grantAll(id, installed.manifest.permissions)
        fx.manager.setPluginEnabled(id, true)
        val caller = "tellev.chat-ui"
        assertFalse(fx.hub.confirmLongPress(caller, "s", "m"))
        assertTrue(fx.hub.confirmLongPress(caller, "s", "next"))
        val result = fx.call(Services.CARD_LAYOUT, """{"availableHeightDp":420}""", caller)
        assertEquals(CardLayout(true, 420), cardLayoutResponse(result, 420))
        fx.grants.revoke(id, CHAT_READ)
        assertNull(fx.hub.resolveProviderId(Services.CHAT_GESTURE))
        assertEquals(id, fx.hub.resolveProviderId(Services.CARD_LAYOUT))
    }

    @Test fun externalPageSendsOwnedImageAndConfirmedCommandsToNativeEngine() = runBlocking {
        val fx = fixture()
        val ref = fx.hub.resourceRegistry.registerBytes(fx.actor, "image/png", image)
        val send = """{"action":"send","text":"ok","attachments":[{"handle":"${ref.handle}"}]}"""
        assertTrue(fx.call(Services.CHAT_ENGINE, send).flag("accepted"))
        val file = (commands.single() as ChatEngineCommand.Send).attachments.single()
        assertTrue(file.relativePath.startsWith("user/images/att-"))
        assertArrayEquals(image, Files.readAllBytes(fx.f.dataStore.layout.root.resolve(file.relativePath)))
        denied("INVALID_PARAMS") {
            fx.call(Services.CHAT_ENGINE, """{"action":"send","text":"X","attachments":[{"relativePath":"anything"}]}""")
        }
        denied("CONFIRMATION_REQUIRED") {
            fx.call(Services.CHAT_ENGINE, """{"action":"deleteSessions","sessionIds":["old"]}""")
        }
        denied("SESSION_CHANGED") {
            fx.hub.call(fx.actor, Services.CHAT_ENGINE, record("""{"action":"deleteMessage","messageId":"m","confirm":true}"""), "stale")
        }
        fx.grants.revoke(fx.actor, MEDIA)
        denied("PERMISSION_DENIED") { fx.call(Services.CHAT_ENGINE, send) }
        assertEquals(1, commands.size)
    }
}
