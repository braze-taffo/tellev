package app.tellev.core.plugin

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.wechat.*
import app.tellev.core.model.*
import app.tellev.core.storage.GeneratedImageStore
import app.tellev.feature.chat.ChatImageEngine
import app.tellev.feature.chat.ChatImageGenerationCoordinator
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.ModelDirectory
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.plugin.capabilities.PhonePreferences
import app.tellev.core.plugin.capabilities.phonePermissions
import app.tellev.core.extension.VirtualApiRequest
import app.tellev.core.extension.VirtualApiRouter
import app.tellev.core.provider.*
import app.tellev.feature.settings.ProviderCapabilities
import app.tellev.feature.settings.SettingsActions
import app.tellev.feature.settings.SettingsUiState
import app.tellev.feature.settings.controller.ProviderSettingsController
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightDirectoryTest {
    @get:Rule val dir = TemporaryFolder()

    private val adapter = object : ProviderAdapter {
        override val id = "gemini"
        override val displayName = "Local"
        override val capabilities = setOf(ProviderCapability.Chat)
        override suspend fun checkStatus(config: ProviderConfig): ProviderStatus {
            assertEquals("unsaved", config.apiKey)
            return ProviderStatus(true, "local check")
        }
        override suspend fun listModels(config: ProviderConfig) = listOf(ProviderModel("local-" + config.model))
        override fun streamGenerate(config: ProviderConfig, request: GenerateRequest): Flow<GenerateChunk> =
            error("listing should not generate")
    }
    private val registry = ProviderRegistry(listOf(adapter))
    private val secrets = ModuleSecrets()
    private suspend fun fromScreen(actor: String, hub: PluginHub): SettingsUiState {
        val state = MutableStateFlow(SettingsUiState(
            selectedProviderId = adapter.id, baseUrl = "https://test.invalid", apiKey = "unsaved", model = "draft",
        ))
        coroutineScope {
            ProviderSettingsController(secrets, registry, Json, this, state) { ModelDirectory(hub, actor) }.testConnection()
        }
        return state.value
    }

    @Test fun unsavedNativeConfigurationStaysLocalAndCannotBypassNetworkRevocation() = runBlocking {
        val fixture = PluginRound2ArchitectureTest().createFullFixture(
            dir.newFolder().toPath(), providerRegistry = registry, credentials = secrets,
        )
        fixture.dataStore.bootstrap()
        fixture.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(fixture.manager))
        val hub = fixture.manager.hub
        val actor = "tellev.chat-engine"
        val state = fromScreen(actor, hub)
        assertEquals(state.error, "local check", state.providerStatus?.message)
        assertEquals(listOf("local-draft"), state.availableModels)
        assertFalse(secrets.listSecretIds().any { secrets.readSecret(it) == "unsaved" })
        hub.permissionStore.revoke(actor, NETWORK)
        val blocked = fromScreen(actor, hub)
        assertNull(blocked.providerStatus)
        assertTrue(blocked.availableModels.isEmpty())
        assertNotNull(blocked.error)
    }

    @Test fun sceneSummaryUsesSelectedJsModelWhenNoLocalTextAdapterExists() = runBlocking {
        val f = ParityFixture(dir)
        f.start()
        val id = "community.scene"
        val folder = dir.newFolder()
        folder.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Scene","version":"1.0.0","main":"main.js","provides":["llm.generate"],
             "serviceSpecs":[{"name":"llm.generate","streaming":true}],"permissions":["service.replace","service.call"]}
        """.trimIndent())
        folder.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                ctx.provideStream("llm.generate", (p,emit,signal,call) => {
                    if (call.sessionId!=="scene") throw Error("missing story");
                    emit({type:"done",done:true,text:"solo, sunset, blue sky, garden, standing"});
                });
            }};
        """.trimIndent())
        val manifest = f.manager.installDirectory(folder.toPath()).manifest
        f.grants.grantAll(id, manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        f.hub.profileStore.setConsumerConnection("tellev.chat-ui", Services.LLM_GENERATE, id)
        val files = f.f.dataStore
        val coordinator = ChatImageGenerationCoordinator(
            files, ProviderRegistry(emptyList()), secrets, GeneratedImageStore(files.layout),
            MediaGenSettingsStore(ExtensionSettingsStore(files.layout.extensions), secrets), f.hub,
        )
        val session = ChatSession("scene", "Test", "card", null, listOf(
            ChatMessage("line", MessageRole.User, "User", "I stand in the garden.", 10),
        ))
        val result = coordinator.summarizeScenePrompt(
            CharacterCard("card", "Test"), session, null, "gemini",
            ChatImageEngine.entries.first { it.usesEnglishTags },
        ) {}
        assertTrue(result, "garden" in result)
    }

    @Test fun phoneDirectoryRetainsCustomPathAndHttpFailureWithoutFallbackOrKeyEcho() = runBlocking {
        var calls = 0
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https://fixture.invalid/v1/groups/list", request.url.toString())
            assertEquals("Bearer placeholder", request.header("Authorization"))
            calls++
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (calls == 1) 200 else 503).message("test")
                .body("""{"data":[{"id":"model-a"},{"id":"placeholder"}]}""".toResponseBody()).build()
        }.build()
        val adapters = ProviderRegistry(listOf(OpenAiCompatibleAdapter(transport)))
        val f = PluginRound2ArchitectureTest().createFullFixture(
            dir.newFolder().toPath(), providerRegistry = adapters, credentials = secrets,
        )
        val files = f.dataStore
        files.bootstrap()
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))
        val hub = f.manager.hub
        val ext = ExtensionSettingsStore(files.layout.extensions)
        val media = MediaGenSettingsStore(ext, secrets)
        val actor = "tellev.wechat"
        val phone = WechatComms(
            files, adapters, secrets, WechatSettingsStore(ext), WechatStore(files.layout),
            MediaGenerationRunner(files, adapters, secrets, media), media, pluginHub = hub, actor = actor,
        )
        val profile = phone.customApiConfig(
            "https://fixture.invalid/v1", "placeholder", "selected", "/v1/groups/list", "/v1/chat/completions",
        )
        assertEquals(listOf("model-a"), phone.fetchCustomModels(profile).getOrThrow())
        assertEquals("HTTP 503", phone.fetchCustomModels(profile).exceptionOrNull()?.message)
        hub.permissionStore.revoke(actor, NETWORK)
        assertTrue(phone.fetchCustomModels(profile).isFailure)
        assertEquals(2, calls)
    }

    @Test fun phoneModelButtonUsesSelectedDirectoryWithoutSendingKeyOrEndpoint() = runBlocking {
        val f = ParityFixture(dir)
        f.start()
        f.install(permissions = listOf(SERVICE_CALL, WECHAT_READ, SETTINGS_MANAGE, PROVIDER_MANAGE))
        val id = "community.phone-directory"
        val folder = dir.newFolder()
        folder.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Phone directory","version":"1.0.0","main":"main.js","provides":["llm.models"],
             "permissions":["service.replace","service.call"]}
        """.trimIndent())
        folder.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                ctx.provide("llm.models", p => {
                    if (p.providerType !== "${ProviderCatalog.OPENAI_COMPATIBLE}" ||
                        Object.keys(p).sort().join() !== "action,providerType") throw Error("Unexpected profile fields");
                    return p.action === "test" ? {available:true} : {models:["phone-offline"]};
                });
            }};
        """.trimIndent())
        val manifest = f.manager.installDirectory(folder.toPath()).manifest
        f.grants.grantAll(id, manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        f.hub.profileStore.setConsumerConnection(f.actor, Services.LLM_MODELS, id)
        val files = f.f.dataStore
        val ext = ExtensionSettingsStore(files.layout.extensions)
        val settings = WechatSettingsStore(ext)
        val media = MediaGenSettingsStore(ext, secrets)
        val phone = WechatComms(
            files, registry, secrets, settings, WechatStore(files.layout),
            MediaGenerationRunner(files, registry, secrets, media), media,
            pluginHub = f.hub, actor = f.actor,
        )
        val endpoint = "http://127.0.0.1:1"
        val profile = phone.customApiConfig(endpoint, "private-placeholder", "sample", "/custom/models", "/custom/chat")
        assertTrue(phone.testCustomApi(profile).available)
        assertEquals(listOf("phone-offline"), phone.fetchCustomModels(profile).getOrThrow())
        val credentials = WechatApiCredentials(secrets)
        settings.save(WechatSettings(customApiProfiles = listOf(
            WxCustomApiProfile("wx", "Offline", endpoint, "sample", "/custom/models", "/custom/chat"),
        )))
        credentials.save("wx", endpoint, "private-placeholder")
        val prefs = PhonePreferences(settings, files, credentials)
        f.hub.registerHostCapability(Services.HOST_WECHAT, ::phonePermissions) { _, p ->
            prefs.queryApi(p, phone)
        }
        suspend fun check(json: String) = f.call(Services.HOST_WECHAT, json)
        assertEquals(record("""{"models":["phone-offline"]}"""), check("""{"action":"api.models","id":"wx"}"""))
        assertEquals(record("""{"available":true}"""), check("""{"action":"api.test","id":"wx"}"""))
        denied("INVALID_PARAMS") { check("""{"action":"api.models","id":"wx","endpoint":"https://other.invalid"}""") }
        denied("CONFLICT") { check("""{"action":"api.models","id":"wx","revision":"stale"}""") }
        f.grants.revoke(f.actor, SETTINGS_MANAGE)
        denied("PERMISSION_DENIED") { check("""{"action":"api.test","id":"wx"}""") }
        f.grants.revoke(id, SERVICE_REPLACE)
        assertTrue(phone.fetchCustomModels(profile).isFailure)
    }

    @Test fun installedDirectorySuppliesUiAndPublicSettingsWithoutSeeingConfiguration() = runBlocking {
        val f = ParityFixture(dir)
        f.start()
        f.install(permissions = listOf(SERVICE_CALL, STORAGE, PROVIDER_MANAGE))
        val id = "community.models"
        val folder = dir.newFolder()
        folder.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Models","version":"1.0.0","main":"main.js","provides":["llm.models"],
             "permissions":["service.replace","service.call"]}
        """.trimIndent())
        folder.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                ctx.provide("llm.models", p => {
                    if (p.providerType !== "gemini" || Object.keys(p).sort().join() !== "action,providerType")
                        throw Error("unexpected provider fields");
                    if (p.action === "test") return {available:true, message:"external check"};
                    return {models:["one",{id:"two",displayName:"second"}]};
                });
            }};
        """.trimIndent())
        val manifest = f.manager.installDirectory(folder.toPath()).manifest
        f.grants.grantAll(id, manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        val api = ProviderCapabilities(registry, secrets, f.hub)
        f.hub.registerHostCapability(Services.HOST_SETTINGS, SettingsActions::permissions) { ctx, p ->
            api.call(p, ctx) {}
        }
        f.hub.profileStore.setConsumerConnection(f.actor, Services.LLM_MODELS, id)
        val state = fromScreen(f.actor, f.hub)
        assertEquals(state.error, "external check", state.providerStatus?.message)
        assertEquals(listOf("one", "two"), state.availableModels)
        suspend fun lookup() = f.hub.call(
            f.actor, Services.HOST_SETTINGS, record("""{"action":"provider.models","id":"gemini"}"""),
        ).jsonObject
        assertEquals(record("""{"models":["one","two"]}"""), lookup())
        f.hub.profileStore.setGlobalConnection(Services.LLM_MODELS, id)
        val router = VirtualApiRouter(f.f.dataStore, registry, secrets, hubProvider = { f.hub })
        val models = router.route(VirtualApiRequest("GET", "/api/providers/gemini/models"))
        assertEquals(models.body, 200, models.status)
        assertEquals(listOf("one", "two"), record(models.body)["models"]!!.jsonArray.map {
            it.jsonObject.getValue("id").jsonPrimitive.content
        })
        val check = router.route(VirtualApiRequest("GET", "/api/providers/gemini/status"))
        assertEquals(JsonPrimitive("external check"), record(check.body).getValue("message"))
        f.grants.revoke(id, SERVICE_REPLACE)
        val failed = runCatching { lookup() }.exceptionOrNull()
        assertTrue(failed.toString(), failed is PluginException)
        f.grants.grant(id, SERVICE_REPLACE)
        f.grants.revoke(f.actor, PROVIDER_MANAGE)
        val denied = runCatching { lookup() }.exceptionOrNull()
        assertEquals("PERMISSION_DENIED", (denied as? PluginException)?.code)
    }
}
