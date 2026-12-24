package app.tellev.core.plugin

import app.tellev.feature.creation.CreationRepository
import app.tellev.core.model.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.*
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.provider.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightAttachmentTest {
    @get:Rule val dir = TemporaryFolder()
    private val bytes = Base64.getDecoder().decode("iVBORw0KGgo=")

    @Test fun replacementEngineSavesSentImagesThatOtherAuthorizedPagesCanRead() = runBlocking {
        val f = ParityFixture(dir)
        f.start()
        f.install()
        val session = "local"
        val store = f.f.dataStore
        store.saveChatSession(ChatSession(session, "Local", null, null, emptyList()))
        val id = "community.attachment-saver"
        val plugin = dir.newFolder()
        plugin.resolve("manifest.json").writeText("""
            {"id":"$id","version":"1.0.0","name":"Writer","main":"main.js","provides":["chat.engine"],
             "permissions":["service.call","service.replace","media","chat.read","chat.write"]}
        """.trimIndent())
        plugin.resolve("main.js").writeText("""
            module.exports = {activate(ctx){
              ctx.provide("chat.engine", async p => {
                const previous = await ctx.call("host.conversation",{action:"history"});
                const result = await ctx.call("host.conversation",{action:"message.append",revision:previous.revision,
                    role:"user",name:"U",content:p.text,attachments:p.attachments});
                return {accepted:!!result.messageId};
              });
            }};
        """.trimIndent())
        val ins = f.manager.installDirectory(plugin.toPath())
        f.grants.grantAll(id, ins.manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        f.hub.profileStore.setGlobalConnection(Services.CHAT_ENGINE, id)
        val file = Attachment("local", "sample.png", "image/png", "user/images/att-local.png")
        val source = store.layout.root.resolve(file.relativePath)
        Files.createDirectories(source.parent)
        Files.write(source, bytes)
        assertTrue(ChatEngineCommand.Send("Hello", listOf(file)).dispatch(f.hub, session))
        val service = Services.HOST_CONVERSATION
        val history = f.call(service, """{"action":"history","sessionId":"$session"}""")
        assertFalse(history.toString().contains("user/images/"))
        val message = history.getValue("items").jsonArray.single().jsonObject
        val media = message.getValue("attachments").jsonArray.single().jsonObject
        val read = """{"action":"attachment.read","sessionId":"$session","messageId":"${message.string("id")}",
            "attachmentId":"${media.string("id")}"}"""
        val handle = f.call(service, read).string("handle")
        val saved = f.hub.resourceRegistry.resolveForRead(f.actor, handle).second
        assertNotEquals(source, saved)
        assertArrayEquals(bytes, Files.readAllBytes(saved))
        f.grants.revoke(f.actor, PluginPermission.MEDIA)
        denied("PERMISSION_DENIED") { f.call(service, read) }
        denied("STALE_SESSION") { f.hub.call(f.actor, service, record("""{"action":"history","sessionId":"other"}"""), session) }
    }

    @Test fun promptAndStreamReceiveSeparateRevocableImagesAndCannotInventPaths() = runBlocking {
        val f = ParityFixture(dir)
        f.start()
        val consumer = "tellev.chat-engine"
        val provider = "community.image-aware"
        val plugin = dir.newFolder()
        plugin.resolve("manifest.json").writeText("""
            {"id":"$provider","version":"1.0.0","name":"Vision","main":"main.js",
             "provides":["prompt.build","llm.generate"],
             "serviceSpecs":[{"name":"llm.generate","streaming":true},{"name":"prompt.build"}],
             "permissions":["storage","service.call","service.replace","media","prompt.modify","llm.invoke"]}
        """.trimIndent())
        plugin.resolve("main.js").writeText("""
            module.exports = {activate(ctx){
              async function image(p) {
                const file = p.messages[0].attachments[0];
                if (file.relativePath || file.metadata || file.name !== "cat.png") throw Error("private fields");
                if (!file.handle) return "no-grant";
                const value = await ctx.call("host.resources",{action:"read",handle:file.handle});
                if (value.base64 !== "iVBORw0KGgo=") throw Error("wrong file");
                return file.handle;
              }
              ctx.provide("prompt.build",async p => ({messages:[{role:"user",content:await image(p),
                attachments:[{id:p.messages[0].attachments[0].id,relativePath:"forged"},{id:"fake",relativePath:"secret"}]}]}));
              ctx.provideStream("llm.generate",async (p,emit) => {
                emit({type:"delta",text:await image(p)}); emit({type:"done",done:true});
              });
            }};
        """.trimIndent())
        val installed = f.manager.installDirectory(plugin.toPath())
        f.grants.grantAll(provider, installed.manifest.permissions)
        f.manager.setPluginEnabled(provider, true)
        f.hub.profileStore.setConsumerConnection(consumer, Services.PROMPT_BUILD, provider)
        f.hub.profileStore.setConsumerConnection(consumer, Services.LLM_GENERATE, provider)
        val file = Attachment("x", "private/cat.png", "image/png", "user/images/x.png",
            metadata = record("""{"local":"no"}"""))
        val path = f.f.dataStore.layout.root.resolve(file.relativePath)
        Files.createDirectories(path.parent)
        Files.write(path, bytes)
        val preset = GenerationPreset("p", "Plain", providerType = "vision")
        val request = PromptBuildRequest(
            CharacterCard(id = "card", name = "A"), null,
            listOf(ChatMessage("m", MessageRole.User, "U", "image", 0, attachments = listOf(file))),
            emptyList(), preset, "what?", "vision",
        )
        val prompt = PluginAwarePromptEngine(DefaultPromptEngine()) { f.hub }
        val result = prompt.buildForConsumer(consumer, null, request)
        assertEquals(listOf(file), result.messages.single().attachments)
        val first = result.messages.single().content
        assertNotEquals("no-grant", first)
        denied("RESOURCE_NOT_FOUND") { f.hub.resourceRegistry.resolveForRead(provider, first) }
        fun stream() = checkNotNull(PluginAwareLlmBridge.maybeStreamViaPluginHub(
            f.hub, ProviderConfig("vision", ""), GenerateRequest(prompt = result, preset = preset, stream = true), "s",
        ))
        val chunks = stream().toList()
        assertTrue(chunks.toString(), chunks.last() is GenerateChunk.Completed)
        val second = (chunks.last() as GenerateChunk.Completed).text
        assertNotEquals(first, second)
        assertNotEquals("no-grant", second)
        denied("RESOURCE_NOT_FOUND") { f.hub.resourceRegistry.resolveForRead(provider, second) }
        val aborted = (stream().first() as GenerateChunk.Delta).text
        denied("RESOURCE_NOT_FOUND") { f.hub.resourceRegistry.resolveForRead(provider, aborted) }
        f.grants.revoke(provider, PluginPermission.MEDIA)
        assertEquals("no-grant", prompt.buildForConsumer(consumer, null, request).messages.single().content)
        assertEquals("no-grant", (stream().last() as GenerateChunk.Completed).text)
        assertArrayEquals(bytes, Files.readAllBytes(path))
    }

    @Test fun publicModelRpcConsumesVerifiedImagesAndCleansOnlyItsOwnTemporaryFiles() = runBlocking {
        val directory = dir.newFolder().toPath()
        val paths = mutableListOf<Path>()
        lateinit var root: Path
        val testModel = object : ProviderAdapter {
            override val id = "gemini"
            override val displayName = "Fixture"
            override val capabilities = setOf(ProviderCapability.Chat, ProviderCapability.Streaming)
            override suspend fun checkStatus(config: ProviderConfig) = ProviderStatus(true, "test")
            override suspend fun listModels(config: ProviderConfig) = emptyList<ProviderModel>()
            override fun streamGenerate(config: ProviderConfig, request: GenerateRequest) = flow<GenerateChunk> {
                val input = request.prompt.messages.single().attachments.single()
                assertEquals(input, request.attachments.single())
                val path = root.resolve(input.relativePath)
                paths.add(path)
                assertArrayEquals(bytes, Files.readAllBytes(path))
                emit(GenerateChunk.Delta("value"))
                emit(GenerateChunk.Completed("value"))
            }
        }
        val credentials = ModuleSecrets().apply { putSecret("provider-gemini-baseurl", "https://test.invalid") }
        val fixture = PluginRound2ArchitectureTest().createFullFixture(
            directory, providerRegistry = ProviderRegistry(listOf(testModel)), credentials = credentials,
        )
        val hub = fixture.manager.hub
        root = fixture.dataStore.layout.root
        fixture.dataStore.bootstrap()
        LibraryCapabilities(fixture.dataStore, CreationRepository(dir.newFolder()), fixture.liveChatState).register(hub)
        fixture.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(fixture.manager))
        val caller = "tellev.chat-engine"
        val image = hub.resourceRegistry.registerBytes(caller, "image/png", bytes)
        val attachment = """[{"handle":"${image.handle}","name":"cat.png"}]"""
        val input = record("""{"messages":[{"role":"user","content":"hi","attachments":$attachment}],"attachments":$attachment}""")
        val selected = "tellev.provider.gemini"
        hub.profileStore.setConsumerConnection(caller, Services.LLM_GENERATE, selected)
        val text = hub.call(caller, Services.LLM_GENERATE, input).jsonObject.string("text")
        assertEquals("value", text)
        assertFalse(Files.exists(paths.single()))
        assertEquals("value", hub.stream(caller, Services.LLM_GENERATE, input).first().text)
        assertEquals(2, paths.size)
        assertTrue(paths.all { !Files.exists(it) })
        val forged = record("""{"prompt":"x","attachments":[{"relativePath":"local.png"}]}""")
        for (service in listOf(Services.PROMPT_BUILD, Services.LLM_GENERATE)) {
            denied("INVALID_PARAMS") { hub.call(caller, service, forged) }
        }
        hub.permissionStore.revoke(selected, PluginPermission.MEDIA)
        denied("PERMISSION_DENIED") { hub.call(caller, Services.LLM_GENERATE, input) }
        assertEquals(2, paths.size)
        val original = hub.resourceRegistry.resolveForRead(caller, image.handle).second
        assertArrayEquals(bytes, Files.readAllBytes(original))
    }
}
