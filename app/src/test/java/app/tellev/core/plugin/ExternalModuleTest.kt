package app.tellev.core.plugin

import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.provider.*
import app.tellev.core.security.SecretStore
import app.tellev.core.wechat.WechatStore
import app.tellev.feature.settings.ProviderCapabilities
import app.tellev.feature.settings.SettingsActions
import java.nio.file.Files
import java.nio.file.Paths
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExternalModuleTest {
    @get:Rule val temp = TemporaryFolder()
    private suspend fun ParityFixture.useExample(name: String): String {
        val path = listOf("", "../", "../../").map { Paths.get(it + "examples/modules/$name") }
            .first { Files.isDirectory(it) }.toAbsolutePath().normalize()
        val manifest = manager.installDirectory(path, autoEnable = false).manifest
        grants.grantAll(manifest.id, manifest.permissions)
        manager.setPluginEnabled(manifest.id, true)
        return manifest.id
    }

    @Test fun jsImageProviderSharesARealImageWithReplacementPhoneAndNativeChat() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            val image = useExample("postcard")
            val phone = useExample("phone")
            val caller = RoutedMediaGenerator.CHAT_CALLER
            val layout = f.dataStore.layout
            val store = WechatStore(layout)
            val documents = PhoneDocuments(store)
            val media = PhoneMedia(store, layout.root, hub)
            manager.setPluginEnabled("tellev.wechat", false)
            manager.setPluginEnabled("tellev.media", false)
            hub.profileStore.setGlobalConnection(Services.WECHAT_UI, phone)
            hub.profileStore.setGlobalConnection(Services.IMAGE_GENERATE, image)
            manager.ensureActivated(phone)
            assertEquals(phone, hub.resolveProviderId(Services.WECHAT_UI))
            val request = """{"prompt":"Mira","mediaType":"image"}"""
            val handle = call(Services.IMAGE_GENERATE, request, phone).string("resourceHandle")
            assertTrue(handle.startsWith("res://"))
            denied("PERMISSION_DENIED") { hub.resourceRegistry.resolveForRead(caller, handle) }
            val version = documents.read("demo").string("revision")
            media.setAvatar(phone, "demo", buildJsonObject { put("revision", version); put("handle", handle) })
            val ref = media.open(phone, "demo", buildJsonObject { put("kind", "self") })
            val read = """{"action":"read","handle":"${ref.string("handle")}","limit":8}"""
            val chunk = call(Services.HOST_RESOURCES, read, phone)
            assertEquals("iVBORw0KGgo=", chunk.string("base64"))
            assertFalse(documents.read("demo").toString().contains("user/avatars"))
            val images = RoutedMediaGenerator(hub, caller, layout)
            val result = images.generate("demo", "Mira", "image")
            val output = layout.root.resolve(result.relativePath)
            assertArrayEquals(Files.readAllBytes(output), Files.readAllBytes(hub.resourceRegistry.resolveForRead(phone,handle).second))
            grants.revoke(phone, MEDIA)
            denied("PERMISSION_DENIED") { call(Services.HOST_RESOURCES, read, phone) }
            grants.grant(phone, MEDIA)
            denied("RESOURCE_NOT_FOUND") { call(Services.HOST_RESOURCES, read, phone) }
            grants.revoke(image, SERVICE_REPLACE)
            assertNull(images.selection())
            assertTrue(Files.isRegularFile(output))
        }
    }

    @Test fun anInFlightTaskCannotConsumeAResultAfterRoutingChanges() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            val provider = useExample("postcard")
            hub.profileStore.setGlobalConnection(Services.IMAGE_GENERATE, provider)
            val generator = RoutedMediaGenerator(hub, RoutedMediaGenerator.CHAT_CALLER, f.dataStore.layout)
            val ready = CompletableDeferred<Unit>()
            val job = async {
                denied("SERVICE_NOT_FOUND") {
                    generator.whileSelected(generator.selection(), "image") { ready.complete(Unit); awaitCancellation() }
                }
            }
            withTimeout(4000) { ready.await() }
            hub.profileStore.setGlobalConnection(Services.IMAGE_GENERATE, "tellev.media")
            withTimeout(4000) { job.await() }
        }
    }

    @Test fun settingsPanelAndSharedDraftStillWorkWithBothNativeModulesOff() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            val editor = useExample("workbench")
            manager.setPluginEnabled("tellev.creation", false)
            hub.profileStore.setGlobalConnection(Services.CREATION_UI, editor)
            hub.profileStore.setGlobalConnection(Services.SETTINGS_UI, editor)
            manager.ensureActivated(editor)
            assertEquals(editor, hub.resolveProviderId(Services.CREATION_UI))
            assertEquals(editor, hub.resolveProviderId(Services.SETTINGS_UI))
            val token = Any()
            hub.windows.show(token, editor)
            call(Services.HOST_PANEL, """{"route":"settings"}""", editor)
            val panel = requireNotNull(hub.windows.pending.value)
            assertTrue(panel.valid())
            grants.revoke(editor, BACKUP_MANAGE)
            assertFalse(panel.valid())
            hub.windows.hide(token)
            val created = call(Services.HOST_CREATION,
                """{"action":"create","kind":"character","data":{"card":{"name":"First"}}}""", editor)
            assertTrue(created.string("id").isNotBlank())
        }
    }

    @Test fun providerEditingNeverReturnsOrRedirectsStoredCredentials() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            val editor = useExample("workbench")
            val secrets = object : SecretStore {
                private val data = mutableMapOf<String, String>()
                override suspend fun putSecret(id:String, value:String) { data[id] = value }
                override suspend fun readSecret(id:String) = data[id]
                override suspend fun listSecretIds() = data.keys.toList()
                override suspend fun deleteSecret(id:String) { data.remove(id) }
            }
            val api = ProviderCapabilities(ProviderRegistry(listOf(OpenAiCompatibleAdapter())), secrets)
            hub.registerHostCapability(Services.HOST_SETTINGS, SettingsActions::permissions) { _, p -> api.call(p) {} }
            val service = Services.HOST_SETTINGS
            val id = call(service, """{"action":"provider.create","name":"Local","baseUrl":"https://one.invalid","model":"none"}""", editor).string("id")
            ProviderConfigPersistence.editCustomConfigs(secrets) { current ->
                current.map { if (it.id == ProviderConfigPersistence.customIdFrom(id)) it.copy(apiKey = "synthetic-secret") else it }
            }
            val list = call(service, """{"action":"provider.list"}""", editor).toString()
            assertTrue("Local" in list)
            assertFalse("synthetic-secret" in list || "one.invalid" in list)
            denied("PROTECTED_ENDPOINT") {
                call(service, """{"action":"provider.update","id":"$id","baseUrl":"https://two.invalid"}""", editor)
            }
            denied("INVALID_PARAMS") {
                call(service, """{"action":"provider.update","id":"$id","apiKey":"untrusted"}""", editor)
            }
            grants.revoke(editor, PROVIDER_MANAGE)
            denied("PERMISSION_DENIED") { call(service, """{"action":"provider.list"}""", editor) }
            val config = ProviderConfigPersistence.listCustomConfigs(secrets).single { it.id == ProviderConfigPersistence.customIdFrom(id) }
            assertEquals("synthetic-secret", config.apiKey)
            assertEquals("https://one.invalid", config.baseUrl)
        }
    }

    @Test fun untrustedServiceOrEventCannotImpersonateHostOrDeletePhone() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            install()
            denied("RESERVED_EVENT") {
                hub.emit(actor, PluginPlatformConstants.Events.CHAT_SESSION_DELETED, buildJsonObject { put("sessionId", "sample") })
            }
            denied("INVALID_PARAMS") { call(Services.HOST_NETWORK, """{"url":"file:///data/test"}""") }
            denied("INVALID_PARAMS") { call(Services.HOST_NETWORK, """{"url":"https://example.invalid","headers":{"Host":"other"}}""") }
            denied("INVALID_MEDIA") {
                RoutedMediaGenerator.checkedFormat(Base64.getDecoder().decode("ZmFrZQ=="), "image/png", "image")
            }
        }
    }
}
