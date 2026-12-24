package app.tellev.core.plugin

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightActivationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun startupCanCallAnotherLazyProviderAndRefusesCyclesWithoutBlockingOtherPlugins() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        suspend fun install(name: String, body: String) {
            val folder = temp.newFolder()
            val id = "fixture.$name"
            folder.resolve("manifest.json").writeText("""
                {"id":"$id","name":"$name","version":"1.0.0","main":"main.js",
                 "provides":["$id"],"permissions":["service.call"]}
            """.trimIndent())
            folder.resolve("main.js").writeText("""
                module.exports = {async activate(ctx) {
                  let result = {code:"early"};
                  ctx.provide("$id", () => result);
                  $body
                }};
            """.trimIndent())
            val manifest = f.manager.installDirectory(folder.toPath(), autoEnable = false).manifest
            f.grants.grantAll(id, manifest.permissions)
            f.manager.setPluginEnabled(id, true)
        }
        install("one", """result = await ctx.call("fixture.two", {});""")
        install("two", """
            const other = await ctx.call("fixture.three", {});
            try { result = await ctx.call("fixture.one", {}); }
            catch (e) { result = {code:e.code, upstream:other.code}; }
        """)
        install("three", """result = {code:"loaded"};""")
        val answer = withTimeout(5_000) {
            f.hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, "fixture.one").jsonObject
        }
        assertEquals(JsonPrimitive("loaded"), answer["upstream"])
        assertEquals(JsonPrimitive("CIRCULAR_DEPENDENCY"), answer["code"])
    }

    @Test fun multiHopStartupFailureNamesEveryProviderInOrderAndReleasesTheWait() = runBlocking {
        val activation = PluginActivation().apply { loading = { true } }
        try {
            activation.await("two", "one", emptyList()) {
                activation.await("three", "two", emptyList()) {
                    activation.await("one", "three", emptyList()) { fail("Should reject cycle") }
                }
            }
            fail("Missing startup cycle")
        } catch (e: PluginCircularDependencyException) {
            assertEquals(listOf("three", "one", "two", "three"), e.chain)
        }
        activation.await("one", "three", emptyList()) {}
    }

    @Test fun cancellingFirstUseCannotLeaveHalfActivatedServices() = runBlocking {
        val f = ParityFixture(temp)
        val first = CompletableDeferred<Unit>()
        val disposed = CompletableDeferred<Unit>()
        f.hub.registerHostCapability("host.activationWait", { emptySet() }) { _, _ ->
            if (first.complete(Unit)) {
                try { awaitCancellation() } finally { disposed.complete(Unit) }
            }
            JsonObject(emptyMap())
        }
        f.start()
        val id = "community.lazy"
        val folder = temp.newFolder()
        folder.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Startup","version":"1.0.0","main":"main.js",
             "provides":["fixture.first","fixture.second"],"permissions":["service.call"]}
        """.trimIndent())
        folder.resolve("main.js").writeText("""
            module.exports = {async activate(ctx) {
                let ready = false;
                ctx.provide("fixture.first", () => ({ready}));
                await ctx.call("host.activationWait", {});
                ready = true;
                ctx.provide("fixture.second", () => ({ready}));
            }};
        """.trimIndent())
        val manifest = f.manager.installDirectory(folder.toPath(), autoEnable = false).manifest
        f.grants.grantAll(id, manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        suspend fun read(service: String) = f.hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, service).jsonObject["ready"]
        val interrupted = launch { read("fixture.second") }
        withTimeout(5_000) { first.await() }
        interrupted.cancelAndJoin()
        assertEquals(JsonPrimitive(true), read("fixture.first"))
        assertEquals(JsonPrimitive(true), read("fixture.second"))
        withTimeout(5_000) { disposed.await() }
        f.manager.uninstallPlugin(id, false)
        Unit
    }
}
