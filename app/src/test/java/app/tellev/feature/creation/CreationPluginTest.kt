package app.tellev.feature.creation

import androidx.lifecycle.ViewModelStore
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginManager
import app.tellev.core.plugin.PluginManifest
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermissionDeniedException
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.PluginRound2ArchitectureTest
import app.tellev.core.plugin.PluginServiceNotFoundException
import app.tellev.core.plugin.PluginStreamChunk
import app.tellev.core.plugin.builtin.CreationPlugin
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.Executors

class CreationPluginTest {
    @get:Rule val temp = TemporaryFolder()

    private val secrets = object : SecretStore {
        override suspend fun putSecret(id: String, value: String) = error("write")
        override suspend fun readSecret(id: String): String? = error("unrouted provider read")
        override suspend fun deleteSecret(id: String) = error("delete")
        override suspend fun listSecretIds() = emptyList<String>()
    }

    private suspend fun fixture(): PluginRound2ArchitectureTest.FullPlatformFixture {
        val f = PluginRound2ArchitectureTest().createFullFixture(temp.newFolder().toPath())
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))
        return f
    }

    private fun engine(hub: PluginHub) = CreationEngine(secrets, ProviderRegistry(emptyList()), hub)

    private suspend fun installLocal(manager: PluginManager): String {
        val root = listOf(".", "..", "../..").map { Paths.get(it, "examples/modules/creation-local") }
            .first { Files.isDirectory(it) }.toAbsolutePath().normalize()
        val manifest = manager.installDirectory(root, autoEnable = false).manifest
        manager.hub.permissionStore.grantAll(manifest.id, manifest.permissions)
        manager.setPluginEnabled(manifest.id, true)
        manager.hub.profileStore.setGlobalConnection(Services.CREATION_GENERATE, manifest.id)
        return manifest.id
    }

    @Test fun javascriptCanReplaceBothDraftKindsAndExtractSourceWithoutChatModel() = runBlocking {
        val manager = fixture().manager
        val id = installLocal(manager)
        val hub = manager.hub
        val engine = engine(hub)
        for (kind in listOf(CreationKind.Character, CreationKind.WorldBook)) {
            val result = engine.converse(CreationSession(kind = kind), "test")
            assertTrue(result.message.contains("创作离线测试"))
        }
        val source = SourceChunk(0, 7, "excerpt")
        val reply = engine.extractChunk(source, "fixture")
        assertEquals("excerpt", verifiedLoreFromChunk(source, reply.lore.orEmpty(), "fixture", "test").single().sourceQuote)
        hub.permissionStore.revoke(id, PluginPermission.SERVICE_REPLACE)
        val failed = runCatching { engine.converse(CreationSession(kind = CreationKind.Character), "test") }
        assertTrue(failed.exceptionOrNull() is PluginServiceNotFoundException)
        manager.setPluginEnabled(id, false)
        Unit
    }

    @Test fun nativeCreationRoutesByConsumerPreservingToolsAndRejectsNetworkRevocation() = runBlocking {
        val hub = fixture().manager.hub
        val id = "community.author-model"
        val session = CreationSession(kind = CreationKind.WorldBook)
        hub.permissionStore.grant(id, PluginPermission.SERVICE_REPLACE)
        hub.profileStore.setGlobalConnection(Services.LLM_GENERATE, "unavailable.chat")
        hub.profileStore.setConsumerConnection(CreationPlugin.ID, Services.LLM_GENERATE, id)
        var calls = 0
        hub.provideStreamService(id, Services.LLM_GENERATE) { context, params ->
            calls++
            assertEquals(CreationPlugin.ID, context.callerPluginId)
            assertTrue(context.callChain.first().endsWith(":creation.generate"))
            assertFalse("apiKey" in params || "baseUrl" in params)
            assertEquals("ai-creation-agent", params.getValue("preset").jsonObject.getValue("id").jsonPrimitive.content)
            assertEquals(creationNativeTools(), params.getValue("tools"))
            flowOf(PluginStreamChunk("done", "author-only", done = true))
        }
        assertEquals("author-only", engine(hub).converse(session, "testing").message)
        hub.permissionStore.revoke(CreationPlugin.ID, PluginPermission.NETWORK)
        val failed = runCatching { engine(hub).converse(session, "denied") }
        assertTrue(failed.exceptionOrNull() is PluginPermissionDeniedException)
        assertEquals(1, calls)
    }

    @Test fun incompleteReplacementStreamDoesNotCommitAnAnswer() = runBlocking {
        val hub = fixture().manager.hub
        hub.provideStreamService(CreationPlugin.ID, Services.CREATION_GENERATE) { _, _ ->
            flowOf(PluginStreamChunk("delta", "partial"))
        }
        val failed = runCatching { engine(hub).converse(CreationSession(kind = CreationKind.Character), "test") }
        assertTrue(failed.isFailure)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun disableAndReplaceCancelActiveTurnsWithoutDroppingTheDraft() = runBlocking {
        val f = fixture()
        val manager = f.manager
        val hub = manager.hub
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val store = ViewModelStore()
        Dispatchers.setMain(main)
        try {
            f.dataStore.bootstrap()
            val drafts = CreationRepository(temp.newFolder())
            val vm = withContext(main) {
                CreationViewModel(drafts, f.dataStore, secrets, ProviderRegistry(emptyList()), hub)
                    .also { store.put("author", it); it.start(CreationKind.Character) }
            }
            val id = vm.state.value.current!!.id
            for (action in listOf("network", "ui", "disable")) {
                val started = CompletableDeferred<Unit>()
                val stopped = CompletableDeferred<Unit>()
                hub.provideStreamService(CreationPlugin.ID, Services.CREATION_GENERATE) { _, _ ->
                    flow {
                        try {
                            emit(PluginStreamChunk("delta", "partial"))
                            started.complete(Unit)
                            awaitCancellation()
                        } finally { stopped.complete(Unit) }
                    }
                }
                withContext(main) { vm.send(action) }
                withTimeout(5000) { started.await() }
                when (action) {
                    "network" -> hub.permissionStore.revoke(CreationPlugin.ID, PluginPermission.NETWORK)
                    "ui" -> {
                        val alt = "community.author-page"
                        hub.registerManifest(PluginManifest(alt, "Alternate UI", "1.0.0", ui = "index.html"))
                        hub.permissionStore.grantAll(alt, listOf(PluginPermission.SERVICE_REPLACE, PluginPermission.UI_REGISTER))
                        hub.provideService(alt, Services.CREATION_UI) { _, _ -> buildJsonObject {} }
                        hub.profileStore.setGlobalConnection(Services.CREATION_UI, alt)
                    }
                    else -> manager.setPluginEnabled(CreationPlugin.ID, false)
                }
                withTimeout(5000) { stopped.await(); vm.state.first { !it.busy } }
                assertEquals(action, drafts.load(id).turns.last().text)
                hub.permissionStore.grant(CreationPlugin.ID, PluginPermission.NETWORK)
                hub.profileStore.setGlobalConnection(Services.CREATION_UI, CreationPlugin.ID)
            }
            manager.setPluginEnabled(CreationPlugin.ID, true)
            assertEquals(CreationPlugin.ID, hub.resolveProviderId(Services.CREATION_UI))
            assertEquals(id, drafts.load(id).id)
            hub.permissionStore.revoke(CreationPlugin.ID, PluginPermission.LLM_INVOKE)
            withContext(main) {
                vm.send("unsent draft")
                // A new turn must replace the previous failure before send returns,
                // even when Main queues the coroutine that writes the draft.
                assertEquals("unsent draft", vm.state.value.current!!.turns.last().text)
                assertTrue(vm.state.value.busy)
                assertNull(vm.state.value.error)
                vm.send("duplicate tap")
            }
            withTimeout(5000) { vm.state.first { !it.busy && it.error != null } }
            assertEquals("unsent draft", drafts.load(id).turns.last().text)
            hub.permissionStore.grant(CreationPlugin.ID, PluginPermission.LLM_INVOKE)
            hub.provideStreamService(CreationPlugin.ID, Services.CREATION_GENERATE) { _, _ ->
                val question = """<tool_call>{"name":"ask_user","arguments":{"question":"Tone?","options":[{"label":"A"},{"label":"B"}]}}</tool_call>"""
                flowOf(PluginStreamChunk("done", question, done = true))
            }
            withContext(main) { vm.retry() }
            withTimeout(5000) { vm.state.first { it.pendingQuestion != null } }
            manager.setPluginEnabled(CreationPlugin.ID, false)
            withTimeout(5000) { vm.state.first { !it.busy && it.pendingQuestion == null } }
            assertEquals("unsent draft", drafts.load(id).turns.last().text)
        } finally {
            withContext(main) { store.clear() }
            Dispatchers.resetMain()
            main.close()
        }
    }
}
