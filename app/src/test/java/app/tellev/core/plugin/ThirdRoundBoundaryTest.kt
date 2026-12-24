package app.tellev.core.plugin

import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThirdRoundBoundaryTest {
    @get:Rule val temp = TemporaryFolder()

    private suspend fun hub(): PluginHub {
        val manager = PluginRound2ArchitectureTest().createFullFixture(temp.newFolder().toPath()).manager
        manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(manager))
        return manager.hub
    }

    @Test fun upgradesCannotSelfGrant() {
        val permissions = PluginPermissionStore(temp.newFolder().toPath())
        for (official in listOf(false, true)) {
            val id = if (official) "tellev.upgrade" else "community.upgrade"
            val manifest = PluginManifest(id, id, "1", official = official, permissions = listOf(PluginPermission.STORAGE))
            permissions.ensureInitialized(manifest)
            permissions.revoke(id, PluginPermission.STORAGE)
            permissions.ensureInitialized(manifest.copy(version = "2", permissions = PluginPermission.entries))
            for (permission in PluginPermission.entries.filter { it.highRisk } + listOf(
                PluginPermission.STORAGE, PluginPermission.CHAT_READ, PluginPermission.CHARACTER_READ,
            )) assertFalse(permissions.isGranted(id, permission))
        }
    }

    @Test fun serviceCallAloneCannotReadOrModifyChat() = runBlocking {
        val hub = hub()
        val caller = "community.limited"
        hub.permissionStore.grant(caller, PluginPermission.SERVICE_CALL)
        suspend fun denied(service: String, action: String, permission: PluginPermission) {
            val params = buildJsonObject { put("action", action) }
            val failure = runCatching { hub.call(caller, service, params) }.exceptionOrNull()
            assertEquals(permission, (failure as? PluginPermissionDeniedException)?.permission)
        }
        denied(Services.CHAT_ENGINE, "status", PluginPermission.CHAT_READ)
        for (action in listOf("send", "stop", "regenerate", " switchSession ", "createSession", "selectCharacter")) {
            denied(Services.CHAT_ENGINE, action, PluginPermission.CHAT_WRITE)
        }
        denied(Services.PROMPT_BUILD, "", PluginPermission.PROMPT_MODIFY)
        hub.permissionStore.grant(caller, PluginPermission.PROMPT_MODIFY)
        denied(Services.PROMPT_BUILD, "", PluginPermission.CHAT_READ)
        hub.permissionStore.grant(caller, PluginPermission.CHAT_READ)
        denied(Services.PROMPT_BUILD, "", PluginPermission.CHARACTER_READ)
    }

    @Test fun parentTimeoutDoesNotPenalizeService() = runBlocking {
        val hub = hub()
        hub.provideService("tellev.shell", "test.wait") { _, _ -> delay(1000); buildJsonObject {} }
        val failure = runCatching {
            withTimeout(50) { hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, "test.wait") }
        }.exceptionOrNull()
        assertTrue(failure is TimeoutCancellationException)
        assertEquals(0, hub.getViolationCount("tellev.shell"))
    }

    @Test fun streamRechecksPermissionAtCollectionAndTimesOut() = runBlocking {
        val hub = hub()
        val caller = "tellev.chat-engine"
        var started = false
        hub.provideStreamService("tellev.shell", "test.slow") { _, _ ->
            flow { started = true; delay(1000); emit(PluginStreamChunk("done")) }
        }
        val stream = hub.stream(caller, "test.slow", timeoutMs = 50)
        hub.permissionStore.revoke(caller, PluginPermission.SERVICE_CALL)
        assertTrue(runCatching { stream.toList() }.exceptionOrNull() is PluginPermissionDeniedException)
        assertFalse(started)
        hub.permissionStore.grant(caller, PluginPermission.SERVICE_CALL)
        assertTrue(runCatching { stream.toList() }.exceptionOrNull() is PluginTimeoutException)
        assertEquals(1, hub.getViolationCount("tellev.shell"))
    }
}
