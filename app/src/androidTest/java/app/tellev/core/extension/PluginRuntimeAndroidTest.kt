package app.tellev.core.extension

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.MainActivity
import app.tellev.TellevGraph
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermissionStore
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.PluginServiceNotFoundException
import app.tellev.core.plugin.builtin.TemplateCompatPlugins
import app.tellev.feature.plugins.PluginWebViewPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Exercise real Android WebViews and the plugin manager, without external cards or network. */
class PluginRuntimeAndroidTest {
    @Test fun switchingCompatibilityServicesRetiresOnlyAffectedRuntimes() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".mvuvalidation"))
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val graph = TellevGraph.create(context)
        val host = graph.awaitScriptHost()
        val runtime = checkNotNull(host.webViewRuntime())
        val hub = graph.pluginHub
        val manager = graph.pluginManager
        val st = "st-${UUID.randomUUID()}"
        val card = "card-${UUID.randomUUID()}"
        suspend fun toggle(service: String, verify: suspend () -> Unit) {
            val plugin = "tellev.$service"
            assertEquals(plugin, hub.resolveProviderId(service))
            try {
                manager.setPluginEnabled(plugin, false)
                assertNull(hub.resolveProviderId(service))
                verify()
            } finally {
                manager.setPluginEnabled(plugin, true)
            }
            assertEquals(plugin, hub.resolveProviderId(service))
        }
        suspend fun evaluateEjs() = hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER, Services.COMPAT_EJS, buildJsonObject {
                put("action", "evaluate")
                put("request", buildJsonObject { put("template", "<%= await Promise.resolve(21 * 2) %>") })
            },
        ).jsonObject["content"]
        fun nextLoad(id: String) = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(15_000) {
                host.events.first { it.extensionId == id && it.name == "extension_loaded" }
            }
        }
        suspend fun checkReload(id: String, previous: String) {
            assertEquals("true", runtime.evaluateRuntime(id, "window.fixtureReady"))
            assertTrue(previous != host.capabilityToken(id))
            assertNotNull(host.capabilityToken(id))
        }
        try {
            val source = "export {}; window.fixtureReady = true;"
            val stToken = host.load(ExtensionManifest(id = st), source).capabilityToken
            val cardToken = host.load(ExtensionManifest(id = card, characterScript = true), source).capabilityToken
            assertTrue(stToken.isNotEmpty() && cardToken.isNotEmpty())
            val stReload = nextLoad(st)
            toggle(Services.COMPAT_ST) {
                assertNull(host.capabilityToken(st))
                assertEquals(cardToken, host.capabilityToken(card))
                assertEquals("true", runtime.evaluateRuntime(card, "window.fixtureReady"))
            }
            stReload.await()
            checkReload(st, stToken)
            val restored = host.capabilityToken(st)
            val helperReload = nextLoad(card)
            toggle(Services.COMPAT_TAVERN_HELPER) {
                assertNull(host.capabilityToken(card))
                assertEquals(restored, host.capabilityToken(st))
                assertEquals("true", runtime.evaluateRuntime(st, "window.fixtureReady"))
            }
            helperReload.await()
            checkReload(card, cardToken)
            val beforeMvu = requireNotNull(host.capabilityToken(card))
            val mvuReload = nextLoad(card)
            toggle(Services.COMPAT_MVU) {
                assertTrue(!TemplateCompatPlugins.mvuEnabled(hub))
                val response = CompatAssets.intercept(context,
                    "https://cdn.jsdelivr.net/gh/MagicalAstrogy/MagVarUpdate/artifact/bundle.js",
                    TemplateCompatPlugins.shouldUseNativeMvu(hub))
                assertEquals(403, response?.statusCode)
                mvuReload.await()
                checkReload(card, beforeMvu)
            }
            assertTrue(TemplateCompatPlugins.shouldUseNativeMvu(hub))
            assertEquals(JsonPrimitive("42"), evaluateEjs())
            toggle(Services.COMPAT_EJS) {
                assertTrue(runCatching { evaluateEjs() }.exceptionOrNull() is PluginServiceNotFoundException)
                assertTrue(TemplateCompatPlugins.shouldUseNativeMvu(hub))
            }
            assertEquals(JsonPrimitive("42"), evaluateEjs())
        } finally {
            host.unload(card)
            host.unload(st)
            withContext(Dispatchers.Main) { activity.finish() }
        }
    }

    @Test fun installedJsCanReplaceAllFourServicesUntilRevoked() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".mvuvalidation"))
        val graph = TellevGraph.create(context)
        val host = graph.awaitScriptHost()
        val manager = graph.pluginManager
        val hub = graph.pluginHub
        val original = hub.profileStore.activeProfile().globalConnections
        val services = listOf(Services.COMPAT_ST, Services.COMPAT_TAVERN_HELPER, Services.COMPAT_EJS, Services.COMPAT_MVU)
        val id = "community.test-${UUID.randomUUID()}"
        val st = "st-$id"
        val card = "card-$id"
        val manifest = """
            {"id":"$id","name":"Offline compatibility test","version":"1.0.0","main":"main.js",
             "provides":["compat.st","compat.tavern-helper","compat.ejs","compat.mvu"],
             "permissions":["service.replace","chat.read","chat.write","storage","character.read","prompt.modify"]}
        """.trimIndent()
        val js = """
            module.exports = { activate(ctx) {
                const loaded = {};
                for (const service of ["compat.st", "compat.tavern-helper"]) {
                    ctx.provide(service, p => {
                        if (p.action === "load") {
                            loaded[service] = p.source;
                            return { loaded: true };
                        }
                        if (p.action === "script") return {
                            handled: true, output: [loaded["compat.st"], loaded["compat.tavern-helper"], p.script].join("|")
                        };
                        return {};
                    });
                }
                ctx.provide("compat.ejs", p => ({ content: "test:" + p.request.template }));
                ctx.provide("compat.mvu", p => ({ variables: { fixture: p.source } }));
            }};
        """.trimIndent()
        val installed = manager.installZip(packageStream(manifest, js))
        suspend fun render() = hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, Services.COMPAT_EJS,
            buildJsonObject {
                put("action", "evaluate")
                put("request", buildJsonObject { put("template", "42") })
            }).jsonObject["content"]
        try {
            hub.permissionStore.grantAll(id, installed.manifest.permissions)
            manager.setPluginEnabled(id, true)
            for (service in services) {
                assertEquals("tellev.$service", hub.resolveProviderId(service))
                hub.profileStore.setGlobalConnection(service, id)
                assertEquals(id, hub.resolveProviderId(service))
            }
            assertTrue(host.load(ExtensionManifest(id = st), "extension").loaded)
            assertTrue(host.load(ExtensionManifest(id = card, characterScript = true), "character").loaded)
            assertNull(host.capabilityToken(st))
            assertNull(host.capabilityToken(card))
            assertEquals("extension|character|/test", host.executeStScript("/test").output)
            assertEquals(JsonPrimitive("test:42"), render())
            val variables = TemplateCompatPlugins.initializeVariables(hub, "test", "initial")
            assertEquals(JsonPrimitive("initial"), variables?.get("fixture"))

            hub.permissionStore.revoke(id, PluginPermission.SERVICE_REPLACE)
            services.forEach { assertNull(hub.resolveProviderId(it)) }
            assertFalse(host.executeStScript("/test").handled)
            assertTrue(runCatching { render() }.exceptionOrNull() is PluginServiceNotFoundException)
            assertTrue(runCatching {
                TemplateCompatPlugins.initializeVariables(hub, "test", "revoked")
            }.exceptionOrNull() is PluginServiceNotFoundException)
        } finally {
            host.unload(card)
            host.unload(st)
            services.forEach { hub.profileStore.setGlobalConnection(it, original[it]) }
            manager.uninstallPlugin(id, keepData = false)
        }
        services.forEach { assertEquals("tellev.$it", hub.resolveProviderId(it)) }
    }
    @Test fun replacementMemoryCanReportProgressInAndroidQuickJs() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".mvuvalidation"))
        val graph = TellevGraph.create(context)
        graph.awaitScriptHost()
        val hub = graph.pluginHub
        val manager = graph.pluginManager
        val service = Services.MEMORY_MANAGE
        val previous = hub.profileStore.activeProfile().globalConnections[service]
        val id = "community.timeline-${UUID.randomUUID()}"
        val manifest = """
            {"id":"$id","name":"Timeline","version":"1.0.0","main":"main.js",
             "provides":["memory.manage"],"permissions":["chat.read","chat.write","storage","service.replace"]}
        """.trimIndent()
        val script = """
            module.exports = { activate(ctx) {
                ctx.provide("memory.manage", async (params, call) => {
                    call.reportProgress("loading " + call.sessionId);
                    return {status:"ready"};
                });
            }};
        """.trimIndent()
        val pkg = manager.installZip(packageStream(manifest, script))
        try {
            hub.permissionStore.grantAll(id, pkg.manifest.permissions)
            manager.setPluginEnabled(id, true)
            hub.profileStore.setGlobalConnection(service, id)
            val stages = mutableListOf<String>()
            val result = hub.call("tellev.chat-engine", service, buildJsonObject {
                put("action", "rebuild")
                put("sessionId", "demo")
            }, sessionId = "demo", onProgress = { stages.add(it) })
            assertEquals(listOf("loading demo"), stages)
            assertEquals(JsonPrimitive("ready"), result.jsonObject["status"])
        } finally {
            hub.profileStore.setGlobalConnection(service, previous)
            manager.uninstallPlugin(id, keepData = false)
        }
    }

    @Test fun webViewMemoryCallUsesTheBatchLimitAndReportsBeforeCompletion() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        check(context.packageName.endsWith(".mvuvalidation"))
        val graph = TellevGraph.create(context)
        graph.awaitScriptHost()
        val hub = graph.pluginHub
        val manager = graph.pluginManager
        val service = Services.MEMORY_MANAGE
        val previous = hub.profileStore.activeProfile().globalConnections[service]
        val id = "community.progress-page-${UUID.randomUUID()}"
        val manifest = """
            {"id":"$id","name":"Memory progress","version":"1.0.0","main":"main.js","ui":"index.html",
             "provides":["memory.manage"],
             "permissions":["chat.read","chat.write","storage","service.replace","ui.register","service.call"]}
        """.trimIndent()
        val html = """
            <html><head></head><body><script>
              const api = window.tellev;
              api.call("memory.manage", {action:"rebuild", sessionId:"web"}, {
                onProgress: stage => api.storage.set("progress", stage)
              }).then(result => api.storage.set("result", result.status))
                .catch(err => api.storage.set("result", err.code || "error"));
            </script></body></html>
        """.trimIndent()
        val activity = instrument.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val pkg = manager.installZip(packageStream(manifest, "module.exports = {activate() {}};", html))
        val started = CompletableDeferred<Long>()
        val finish = CompletableDeferred<Unit>()
        try {
            hub.permissionStore.grantAll(id, pkg.manifest.permissions)
            manager.setPluginEnabled(id, true)
            hub.provideService(id, service) { call, _ ->
                started.complete(call.timeoutMs)
                call.reportProgress?.invoke("index '2' of 3")
                finish.await()
                buildJsonObject { put("status", "ready") }
            }
            hub.profileStore.setGlobalConnection(service, id)
            withContext(Dispatchers.Main) {
                activity.setContent {
                    PluginWebViewPage(id, "index.html", manager, {}, {}, { _, _ -> })
                }
            }
            withTimeout(15_000) {
                assertEquals(300_000L, started.await())
                while (hub.storageManager.get(id, "progress") == null) delay(50)
                assertEquals(JsonPrimitive("index '2' of 3"), hub.storageManager.get(id, "progress"))
                assertNull(hub.storageManager.get(id, "result"))
                finish.complete(Unit)
                while (hub.storageManager.get(id, "result") == null) delay(50)
                assertEquals(JsonPrimitive("ready"), hub.storageManager.get(id, "result"))
            }
        } finally {
            finish.complete(Unit)
            withContext(Dispatchers.Main) { activity.finish() }
            hub.profileStore.setGlobalConnection(service, previous)
            manager.uninstallPlugin(id, keepData = false)
        }
    }

    private fun packageStream(manifest: String, js: String, html: String? = null): java.io.InputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            val files = mutableMapOf("manifest.json" to manifest, "main.js" to js)
            if (html != null) files["index.html"] = html
            for ((path, source) in files) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(source.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray().inputStream()
    }

    @Test fun realThirdPartyCodeUsesSharedHostServicesOnlyWhileGranted() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".mvuvalidation"))
        val graph = TellevGraph.create(context)
        graph.awaitScriptHost()
        val hub = graph.pluginHub
        val manager = graph.pluginManager
        val id = "community.host-${UUID.randomUUID()}"
        val manifest = """
            {"id":"$id","name":"Offline host test","version":"1.0.0","main":"main.js",
             "provides":["fixture.inspect"], "optional":["host.settings","host.compat","host.wechat"],
             "permissions":["storage","service.call","settings.read","wechat.read","compat.invoke"]}
        """.trimIndent()
        val js = """
            module.exports = {activate(ctx) {
                ctx.provide("fixture.inspect", async () => {
                    const results = {};
                    for (const [key, service, params] of [
                        ["style", "host.settings", {action:"appearance.read"}],
                        ["ejs", "host.compat", {action:"ejs.evaluate", request:{template:"<%= 6 * 7 %>"}}],
                        ["phone", "host.wechat", {action:"read"}]
                    ]) {
                        try { results[key] = await ctx.call(service, params); }
                        catch (error) { results[key] = error.code; }
                    }
                    return results;
                });
            }};
        """.trimIndent()
        val pkg = manager.installZip(packageStream(manifest, js))
        suspend fun inspect() = hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, "fixture.inspect").jsonObject
        try {
            manager.setPluginEnabled(id, true)
            for (key in listOf("style", "ejs", "phone")) {
                assertEquals(JsonPrimitive("PERMISSION_DENIED"), inspect()[key])
            }
            hub.permissionStore.grantAll(id, pkg.manifest.permissions)
            val result = inspect()
            assertTrue(result.getValue("style").jsonObject.containsKey("chatFontSizeSp"))
            assertEquals(JsonPrimitive("42"), result.getValue("ejs").jsonObject["content"])
            assertEquals(JsonPrimitive("NO_SESSION"), result["phone"])
            hub.permissionStore.revoke(id, PluginPermission.COMPAT_INVOKE)
            val revoked = inspect()
            assertEquals(JsonPrimitive("PERMISSION_DENIED"), revoked["ejs"])
            assertEquals(result["style"], revoked["style"])
        } finally {
            manager.uninstallPlugin(id, keepData = false)
        }
    }
}
