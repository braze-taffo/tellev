package app.tellev.core.plugin

import app.tellev.core.extension.ExtensionEvent
import app.tellev.core.extension.ExtensionHandle
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionManifest
import app.tellev.core.extension.ScriptLoadFailed
import app.tellev.core.extension.ScriptModulesFailed
import app.tellev.core.extension.SlashCommandResult
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.plugin.builtin.StCompatPlugins
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class StCompatRoutingTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val active = ConcurrentHashMap<String, String>()
    private val calls = CopyOnWriteArrayList<String>()
    private val card = ExtensionManifest(id = "card", characterScript = true)
    private val installed = ExtensionManifest(id = "example")
    private val fake = Proxy.newProxyInstance(
        ExtensionHost::class.java.classLoader, arrayOf(ExtensionHost::class.java),
    ) { _, method, args ->
        when (method.name) {
            "load" -> {
                val id = (args[0] as ExtensionManifest).id
                when (args[1]) {
                    "broken module" -> throw ScriptModulesFailed("broken module")
                    "unready" -> throw ScriptLoadFailed("unready")
                }
                active[id] = args[1] as String
                calls.add("load:$id")
                ExtensionHandle(id, id, true, capabilityToken = "native-$id")
            }
            "unload" -> { active.remove(args[0] as String); Unit }
            "capabilityToken" -> (args[0] as String).takeIf { active.containsKey(it) }?.let { "native-$it" }
            "executeStScript" -> SlashCommandResult(true, "native")
            "emitMutable" -> (args[0] as ExtensionEvent).payload
            "reportHostEvent", "emit" -> { calls.add((args[0] as ExtensionEvent).name); Unit }
            else -> error("Unexpected runtime call: " + method.name)
        }
    } as ExtensionHost

    private lateinit var manager: PluginManager
    private lateinit var host: StCompatPlugins
    private val hub get() = manager.hub
    private val helperId = "tellev.compat.tavern-helper"
    private val stId = "tellev.compat.st"

    private fun initialize() {
        manager = PluginRound2ArchitectureTest().createFullFixture(temp.newFolder().toPath()).manager
        host = StCompatPlugins(fake, hub, scope)
        host.register(manager)
    }

    private suspend fun bootstrap() = manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(manager))
    private suspend fun until(condition: suspend () -> Boolean) = withTimeout(5000) {
        while (!condition()) delay(10)
    }

    @After fun close() { scope.cancel() }

    @Test fun badScriptsRetainTheirErrorTypeAndDoNotDisableTheRuntime() = runBlocking {
        initialize()
        bootstrap()
        for ((manifest, provider) in listOf(card to helperId, installed to stId)) {
            repeat(4) {
                val failure = runCatching { host.load(manifest, "broken module") }.exceptionOrNull()
                assertTrue(failure is ScriptModulesFailed)
                assertEquals("broken module", failure?.message)
                assertNull(host.capabilityToken(manifest.id))
                assertNull(host.owner(manifest.id))
            }
            assertTrue(runCatching { host.load(manifest, "unready") }.exceptionOrNull() is ScriptLoadFailed)
            assertEquals(0, hub.getViolationCount(provider))
            assertFalse(hub.isDegraded(provider))
            assertTrue(host.load(manifest, "valid").loaded)
            host.unload(manifest.id)
        }
    }

    @Test fun startupDeferredUntilBootstrapAndEachRuntimeRestoresIndependently() = runBlocking {
        initialize()
        assertFalse(host.load(card, "from preset").loaded)
        bootstrap()
        until { active[card.id] == "from preset" && "app_ready" in calls }
        assertTrue(host.load(installed, "installed script").loaded)
        manager.setPluginEnabled(helperId, false)
        assertNull(host.capabilityToken(card.id))
        until { card.id !in active.keys }
        assertEquals("installed script", active[installed.id])
        assertEquals("native", host.executeStScript("/echo example").output)
        manager.setPluginEnabled(helperId, true)
        until { active[card.id] == "from preset" }
        hub.permissionStore.revoke(stId, PluginPermission.CHAT_READ)
        assertFalse(host.executeStScript("/echo example").handled)
        until { installed.id !in active.keys }
        assertEquals("from preset", active[card.id])
        hub.permissionStore.grant(stId, PluginPermission.CHAT_READ)
        until { active[installed.id] == "installed script" }
        assertEquals("native", host.executeStScript("/echo example").output)
    }

    @Test fun staleCleanupCannotReviveOrRemoveAnotherCardsScript() = runBlocking {
        initialize()
        bootstrap()
        manager.setPluginEnabled(helperId, false)
        host.load(card, "first")
        val token = requireNotNull(host.owner(card.id))
        host.load(card, "second")
        host.release(card.id, token)
        manager.setPluginEnabled(helperId, true)
        until { active[card.id] == "second" }
        manager.setPluginEnabled(helperId, false)
        until { card.id !in active.keys }
        host.release(card.id, requireNotNull(host.owner(card.id)))
        manager.setPluginEnabled(helperId, true)
        host.load(installed, "installed")
        assertFalse(active.containsKey(card.id))
        assertEquals(1, calls.count { it == "load:card" })
    }

    @Test fun jsRuntimeTakesOverScriptsEventsAndCommandsAndRevocationBlocksNativeFallback() = runBlocking {
        initialize()
        bootstrap()
        val dir = temp.newFolder()
        val id = "community.test-compat"
        dir.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Compat","version":"1.0.0","main":"main.js",
             "provides":["compat.st","compat.tavern-helper","test.compat"],
             "permissions":["service.replace","chat.read","chat.write","storage","character.read","prompt.modify"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = { activate(ctx) {
              const received = {};
              function handle(p) {
                if (p.action === "load") {
                  received[p.extensionId] = p.source;
                  return {loaded:true};
                }
                if (p.action === "unload") delete received[p.extensionId];
                if (p.action === "script") return {handled:true,output:"js:" + p.script};
                if (p.action === "mutableEvent") return {payload:{args:["changed"]}};
                return {};
              }
              ctx.provide("compat.st", handle);
              ctx.provide("compat.tavern-helper", handle);
              ctx.provide("test.compat", () => received);
            }};
        """.trimIndent())
        val pkg = manager.installDirectory(dir.toPath())
        hub.permissionStore.grantAll(id, pkg.manifest.permissions)
        manager.setPluginEnabled(id, true)
        host.load(card, "card-source")
        host.load(installed, "installed-source")
        hub.profileStore.setGlobalConnection(Services.COMPAT_ST, id)
        hub.profileStore.setGlobalConnection(Services.COMPAT_TAVERN_HELPER, id)
        until {
            val report = hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, "test.compat").jsonObject
            report["card"]?.jsonPrimitive?.content == "card-source" &&
                report["example"]?.jsonPrimitive?.content == "installed-source"
        }
        assertTrue(active.isEmpty())
        assertEquals("js:/echo ok", host.executeStScript("/echo ok").output)
        val result = host.emitMutable(ExtensionEvent("test", payload = buildJsonObject {
            put("args", JsonArray(listOf(JsonPrimitive("old"))))
        }))
        assertEquals("changed", result["args"]!!.jsonArray.single().jsonPrimitive.content)
        assertTrue(runCatching {
            hub.call("tellev.chat-ui", Services.COMPAT_ST, buildJsonObject { put("action", "script") })
        }.exceptionOrNull() is PluginPermissionDeniedException)
        // Only a host cleanup with action and extensionId may still reach a former provider.
        hub.profileStore.setGlobalConnection(Services.COMPAT_ST, stId)
        until {
            val report = hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, "test.compat").jsonObject
            "example" !in report && "card" in report && active["example"] == "installed-source"
        }
        assertTrue(runCatching {
            hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, Services.COMPAT_ST, buildJsonObject {
                put("action", "unload")
                put("extensionId", "card")
                put("source", "invalid")
            }, explicitProviderPluginId = id)
        }.exceptionOrNull() is PluginException)
        hub.profileStore.setGlobalConnection(Services.COMPAT_ST, id)
        until {
            "example" in hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, "test.compat").jsonObject &&
                active.isEmpty()
        }
        hub.permissionStore.revoke(id, PluginPermission.SERVICE_REPLACE)
        assertFalse(host.executeStScript("/echo blocked").handled)
        assertTrue(active.isEmpty())
        hub.profileStore.setGlobalConnection(Services.COMPAT_ST, stId)
        hub.profileStore.setGlobalConnection(Services.COMPAT_TAVERN_HELPER, helperId)
        until { active.keys.containsAll(listOf("card", "example")) }
        assertEquals("native", host.executeStScript("/echo restored").output)
        manager.setPluginEnabled(id, false)
    }
}
