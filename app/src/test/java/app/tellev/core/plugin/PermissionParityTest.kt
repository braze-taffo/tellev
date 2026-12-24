package app.tellev.core.plugin

import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.provider.BlockingProviderHttpServer
import app.tellev.feature.creation.CreationRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class ParityFixture(val directory: TemporaryFolder) {
    val f = PluginRound2ArchitectureTest().createFullFixture(directory.newFolder().toPath())
    val manager = f.manager
    val hub = manager.hub
    val grants = hub.permissionStore
    val actor = "community.parity"
    val library = LibraryCapabilities(f.dataStore, CreationRepository(directory.newFolder()), f.liveChatState, memory = f.memoryService)

    suspend fun start() {
        f.dataStore.bootstrap()
        library.register(hub)
        NetworkCapability().register(hub)
        manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(manager))
    }

    suspend fun install(
        id: String = actor,
        permissions: Collection<PluginPermission> = PluginPermission.entries,
        approve: Boolean = true,
    ) {
        val dir = directory.newFolder()
        dir.resolve("manifest.json").writeText("""
        {
          "id":"$id", "version":"1.0.0", "name":"Control", "main":"main.js", "ui":"index.html",
          "permissions":[${permissions.joinToString { "\"${it.wireName}\"" }}],
          "provides":["parity.${id.substringAfter('.')}", "social.wechat.ui"]
        }
        """.trimIndent())
        dir.resolve("index.html").writeText("<p>Control</p>")
        dir.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
                ctx.provide("parity.${id.substringAfter('.')}", async p => {
                    try {
                        return await ctx.call("host.library", {action:"character.list"},
                            {callCtx:{callerChain:[],callChain:[]}});
                    } catch (e) { return {denied:true, code:e.code}; }
                });
                ctx.provide("social.wechat.ui", () => ({page:"index.html"}));
            }};
        """.trimIndent())
        val installed = manager.installDirectory(dir.toPath(), autoEnable = false)
        if (approve) grants.grantAll(id, installed.manifest.permissions)
        manager.setPluginEnabled(id, true)
    }

    suspend fun call(service: String, json: String, id: String = actor): JsonObject =
        hub.call(id, service, Json.parseToJsonElement(json).jsonObject).jsonObject
}

internal suspend fun denied(code: String, block: suspend () -> Any?) {
    try {
        block()
        fail("Expected $code")
    } catch (error: PluginException) {
        assertEquals(error.message, code, error.code)
    }
}

class PermissionParityTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun freshBootstrapWaitsForUserAndNeverRegrantsDeclinedPermissions() = runBlocking {
        val root = temp.newFolder().toPath()
        val review = PluginGrantReview()
        val manager = PluginRound2ArchitectureTest().createFullFixture(root, review = review).manager
        val job = async { manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(manager)) }
        val proposals = withTimeout(4_000) { review.pending.first { it.isNotEmpty() } }
        assertTrue(proposals.any { it.manifest.id == "tellev.shell" && SERVICE_REPLACE in it.permissions })
        assertFalse(job.isCompleted)
        assertFalse(manager.hub.permissionStore.isGranted("tellev.wechat", WECHAT_READ))
        review.submit(proposals.associate { it.manifest.id to (it.permissions - WECHAT_READ) } +
            ("community.spoof" to setOf(NETWORK)))
        job.await()
        assertTrue(manager.hub.canProvideService("tellev.shell", Services.APP_HOME))
        assertFalse(manager.hub.permissionStore.isGranted("community.spoof", NETWORK))
        assertFalse(manager.hub.canProvideService("tellev.wechat", Services.WECHAT_UI))
        val next = PluginRound2ArchitectureTest().createFullFixture(root, review = PluginGrantReview()).manager
        withTimeout(4_000) { next.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(next)) }
        assertFalse(next.hub.permissionStore.isGranted("tellev.wechat", WECHAT_READ))
        assertTrue(next.hub.permissionStore.isGranted("tellev.wechat", WECHAT_WRITE))
    }

    @Test fun restoringDefaultsDoesNotUndoRejectionAndOnlySelectedGrantsRestoreHome() = runBlocking {
        val review = PluginGrantReview()
        val manager = PluginRound2ArchitectureTest().createFullFixture(temp.newFolder().toPath(), review = review).manager
        val job = async { manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(manager)) }
        withTimeout(4000) { review.pending.first { it.isNotEmpty() } }
        review.submit(emptyMap())
        job.await()
        assertTrue(manager.recoveryRequired.value)
        manager.resetToOfficialDefaults()
        assertTrue(manager.recoveryRequired.value)
        assertTrue(manager.approveRecoverySelection(mapOf("tellev.shell" to setOf(SERVICE_REPLACE, NETWORK))))
        assertFalse(manager.recoveryRequired.value)
        assertFalse(manager.hub.permissionStore.isGranted("tellev.shell", NETWORK))
        assertFalse(manager.hub.permissionStore.isGranted("tellev.wechat", WECHAT_WRITE))
    }

    @Test fun identicalDeclarationsGetIdenticalDefaultsAndTrimmedGrants() {
        val store = PluginPermissionStore(temp.newFolder().toPath())
        val one = PluginManifest("tellev.custom", "A", "1.0.0", official = true, permissions = PluginPermission.entries)
        val two = one.copy(id = "community.custom", official = false)
        for (manifest in listOf(one, two)) {
            store.ensureInitialized(manifest)
            assertEquals(setOf(STORAGE, EVENTS, SERVICE_CALL, UI_REGISTER), store.getRecord(manifest.id).granted)
            store.grant(manifest.id, SECRETS_MANAGE)
            store.ensureInitialized(manifest.copy(permissions = listOf(STORAGE)))
            assertEquals(setOf(STORAGE), store.getRecord(manifest.id).granted)
            store.ensureInitialized(manifest)
            assertFalse(store.isGranted(manifest.id, SECRETS_MANAGE))
        }
    }

    @Test fun bothPageProvidersNeedSameUserSwitchAndNoOneMayRegisterHostServices() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            install(approve = false)
            val native = "tellev.wechat"
            val name = Services.WECHAT_UI
            assertFalse(hub.canProvideService(actor, name))
            grants.grant(actor, SERVICE_REPLACE)
            assertTrue(hub.canProvideService(actor, name))
            for (id in listOf(actor, native)) {
                hub.profileStore.setGlobalConnection(name, id)
                assertEquals(id, hub.resolveProviderId(name))
                // Preserve the previous round's recovery to a still-authorized default UI.
                val fallback = if (id == native) null else native
                grants.revoke(id, UI_REGISTER)
                assertFalse(hub.canProvideService(id, name))
                assertEquals(fallback, hub.resolveProviderId(name))
                grants.grant(id, UI_REGISTER)
                grants.revoke(id, SERVICE_REPLACE)
                assertFalse(hub.canProvideService(id, name))
                assertEquals(fallback, hub.resolveProviderId(name))
                grants.grant(id, SERVICE_REPLACE)
                assertEquals(id, hub.resolveProviderId(name))
                assertFalse(hub.canProvideService(id, "host.panel"))
                assertTrue(runCatching { hub.provideService(id, "host.library", "") { _, _ -> JsonNull } }.isFailure)
            }
            grants.grant(actor, WECHAT_READ)
            assertTrue(manager.uninstallPlugin(actor, keepData = true))
            install(approve = false)
            assertFalse(grants.isGranted(actor, WECHAT_READ))
            assertFalse(grants.isGranted(actor, SERVICE_REPLACE))
        }
    }

    @Test fun storyIntegrationUsesOnlyTheSelectedPhonesGrants() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            install()
            assertTrue(canShareWechatStory(hub))
            hub.profileStore.setGlobalConnection(Services.WECHAT_UI, actor)
            manager.setPluginEnabled(WECHAT_ID, false)
            assertTrue(canShareWechatStory(hub))
            for (permission in listOf(PROMPT_MODIFY, CHAT_READ, WECHAT_READ, SERVICE_REPLACE)) {
                grants.revoke(actor, permission)
                assertFalse(canShareWechatStory(hub))
                grants.grant(actor, permission)
                assertTrue(canShareWechatStory(hub))
            }
            manager.setPluginEnabled(WECHAT_ID, true)
            grants.revoke(actor, PROMPT_MODIFY)
            assertFalse(canShareWechatStory(hub))
            hub.profileStore.setGlobalConnection(Services.WECHAT_UI, WECHAT_ID)
            assertTrue(canShareWechatStory(hub))
        }
    }

    @Test fun nativeChatEditorAndPreviouslyEnabledCallersRespectRevocation() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            install()
            val chat = "tellev.chat-ui"
            for (permission in listOf(CHAT_WRITE, CHARACTER_READ, CHAT_READ)) {
                grants.revoke(chat, permission)
                assertNull(manager.activeChatUiPluginId())
                grants.grant(chat, permission)
                assertEquals(chat, manager.activeChatUiPluginId())
            }
            manager.setPluginEnabled(actor, false)
            denied("PLUGIN_DISABLED") { hub.call(actor, Services.CHARACTER_LIST) }
            denied("PLUGIN_DISABLED") { hub.call(chat, Services.CHARACTER_LIST, callerChain = listOf(actor)) }
            manager.setPluginEnabled(actor, true)
            assertNotNull(hub.call(actor, Services.CHARACTER_LIST))
        }
    }

    @Test fun realJsCannotDropUpstreamIdentityWithEmptyCallOptions() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            install()
            val upstream = "community.reader"
            install(upstream, approve = false)
            val denial = hub.call(upstream, "parity.parity").jsonObject
            assertTrue(denial.getValue("denied").jsonPrimitive.boolean)
            assertEquals(JsonPrimitive("PERMISSION_DENIED"), denial["code"])
            grants.grant(upstream, CHARACTER_READ)
            assertTrue("items" in hub.call(upstream, "parity.parity").jsonObject)
            grants.revoke(actor, CHARACTER_READ)
            assertTrue(hub.call(upstream, "parity.parity").jsonObject.getValue("denied").jsonPrimitive.boolean)
        }
    }

    @Test fun foregroundIsRequiredAndAWindowCannotOutliveItsPageOrGrants() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            install()
            val route = """{"route":"settings/providers"}"""
            denied("FOREGROUND_REQUIRED") { call(Services.HOST_PANEL, route) }
            val token = Any()
            hub.windows.show(token, actor)
            call(Services.HOST_PANEL, route)
            val current = requireNotNull(hub.windows.pending.value)
            assertTrue(current.valid())
            denied("BUSY") { call(Services.HOST_PANEL, route) }
            grants.revoke(actor, SECRETS_MANAGE)
            assertFalse(current.valid())
            hub.windows.hide(token)
            assertNull(hub.windows.pending.value)
            hub.windows.show(token, actor)
            denied("PERMISSION_DENIED") { call(Services.HOST_PANEL, route) }
            denied("INVALID_PARAMS") { call(Services.HOST_FILES, """{"action":"save","name":"../leak","text":"x"}""") }
            val result = async {
                denied("ACCESS_CHANGED") { call(Services.HOST_CLIPBOARD, """{"action":"read"}""") }
            }
            withTimeout(4000) { hub.windows.pending.first { it != null } }
            grants.revoke(actor, CLIPBOARD)
            withTimeout(4000) { result.await() }
            assertNull(hub.windows.pending.value)
            hub.windows.hide(token)
        }
    }

    @Test fun voicePanelRequiresTheSameGrantsAsNativeSettingsAndClosesOnRevoke() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            install()
            val route = """{"route":"settings/tts"}"""
            val token = Any()
            hub.windows.show(token, actor)
            try {
                val access = app.tellev.feature.settings.SettingsAccess(hub, actor, emptyList())
                for (permission in listOf(SETTINGS_MANAGE, PROVIDER_MANAGE, SECRETS_MANAGE, MEDIA, NETWORK)) {
                    assertTrue(access.tts)
                    call(Services.HOST_PANEL, route)
                    val request = requireNotNull(hub.windows.pending.value)
                    assertTrue(request.valid())
                    grants.revoke(actor, permission)
                    assertFalse(request.valid())
                    assertFalse(access.tts)
                    request.finish()
                    denied("PERMISSION_DENIED") { call(Services.HOST_PANEL, route) }
                    grants.grant(actor, permission)
                }
            } finally {
                hub.windows.hide(token)
            }
        }
    }

    @Test fun networkSupportsRpcAndStreamsAndInterruptsStalledReadsOnRevoke() = runBlocking {
        with(ParityFixture(temp)) {
            start()
            install()
            val stalled = CountDownLatch(1)
            val release = CountDownLatch(1)
            BlockingProviderHttpServer { server ->
                if (server.requestPath == "/pause") server.stallBody(stalled, release) else server.respondJson("同一段内容")
            }.use { server ->
                val service = Services.HOST_NETWORK
                val payload = buildJsonObject { put("url", server.baseUrl) }
                assertEquals("同一段内容", hub.call(actor, service, payload).jsonObject.string("text"))
                val chunks = hub.stream(actor, service, payload).toList()
                assertEquals("同一段内容", chunks.joinToString("") { it.text })
                assertTrue(chunks.last().done)
                val headersReceived = CompletableDeferred<Unit>()
                val read = async(Dispatchers.IO) {
                    denied("ACCESS_CHANGED") {
                        hub.stream(actor, service, buildJsonObject { put("url", server.baseUrl + "/pause") })
                            .onEach { if (it.type == "meta") headersReceived.complete(Unit) }.toList()
                    }
                }
                try {
                    assertTrue(stalled.await(4, TimeUnit.SECONDS))
                    withTimeout(4000) { headersReceived.await() }
                    grants.revoke(actor, NETWORK)
                    withTimeout(4000) { read.await() }
                    denied("PERMISSION_DENIED") { hub.call(actor, service, payload) }
                } finally { release.countDown() }
            }
        }
    }
}
