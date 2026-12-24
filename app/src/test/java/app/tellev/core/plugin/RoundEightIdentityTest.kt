package app.tellev.core.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightIdentityTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun cancellingRpcOrStreamStopsTheNestedRequestWithoutDisablingOtherServices() = runBlocking {
        val f = ParityFixture(temp)
        val id = "community.delegator"
        val starts = List(2) { CompletableDeferred<Unit>() }
        val stops = List(2) { CompletableDeferred<Unit>() }
        f.hub.registerHostCapability("host.hold", { emptySet() }) { _, p ->
            val index = p.getValue("index").jsonPrimitive.int
            starts[index].complete(Unit)
            try { awaitCancellation() } finally { stops[index].complete(Unit) }
        }
        f.start()
        f.install()
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Calls","version":"1.0.0","main":"main.js",
             "provides":["fixture.routed","fixture.routedStream"],
             "serviceSpecs":[{"name":"fixture.routed"},{"name":"fixture.routedStream","streaming":true}],
             "permissions":["service.call"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = { activate(ctx) {
              ctx.provide("fixture.routed", p => p.ping ? "ok" : ctx.call("host.hold", {index:0}));
              ctx.provideStream("fixture.routedStream", () => ctx.call("host.hold", {index:1}));
            }};
        """.trimIndent())
        val plugin = f.manager.installDirectory(dir.toPath(), autoEnable = false)
        f.grants.grantAll(id, plugin.manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        try {
            withTimeout(5_000) {
                val first = launch { f.hub.call(f.actor, "fixture.routed") }
                val second = launch { f.hub.stream(f.actor, "fixture.routedStream").single() }
                starts.forEach { it.await() }
                first.cancelAndJoin()
                stops[0].await()
                assertEquals(false, stops[1].isCompleted)
                assertEquals(JsonPrimitive("ok"), f.hub.call(f.actor, "fixture.routed", buildJsonObject { put("ping", true) }))
                second.cancelAndJoin()
                stops[1].await()
            }
        } finally {
            f.manager.uninstallPlugin(id, false)
        }
    }

    @Test fun aSuspendedCallerDoesNotChangeAnotherCallersSessionOrRightsOnTheSameJsInstance() = runBlocking {
        val f = ParityFixture(temp)
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val phone = "community.receiver"
        val provider = "community.shared"
        f.hub.registerHostCapability("host.pause", { emptySet() }) { _, _ ->
            entered.complete(Unit)
            resume.await()
            JsonNull
        }
        f.hub.registerStreamingCapability(
            "host.probe", { emptySet() }, { _, _ -> JsonNull },
            { _, _ -> flowOf(PluginStreamChunk(type = "delta", text = "ok")) },
        )
        f.hub.registerHostCapability("host.identity", { emptySet() }) { ctx, _ ->
            buildJsonObject {
                put("session", ctx.sessionId)
                put("participants", ctx.callerChain.joinToString())
            }
        }
        f.hub.registerHostCapability("host.mediaCheck", { setOf(PluginPermission.MEDIA) }) { _, _ -> JsonPrimitive(true) }
        f.start()
        f.install()
        f.install(phone)
        f.grants.revoke(phone, PluginPermission.MEDIA)
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {"id":"$provider","name":"Shared","version":"1.0.0","main":"main.js",
             "provides":["fixture.identity","fixture.identityStream"],
             "serviceSpecs":[{"name":"fixture.identity"},{"name":"fixture.identityStream","streaming":true}],
             "permissions":["service.call","media"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = { activate(ctx) {
              const opts = {callCtx:{callerChain:[],callChain:[]}};
              async function probe(p) {
                if (p.suspend) await ctx.call("host.pause", {});
                await new Promise((resolve,reject) => {
                  ctx.stream("host.probe", {}, {onDone:resolve,onError:reject},opts);
                });
                const r = await ctx.call("host.identity", {},opts);
                try {
                  await ctx.call("host.mediaCheck", {},opts);
                  const file = ctx.resources.create("text/plain", r.session);
                  r.data = ctx.resources.readText(file.handle);
                } catch (e) { r.data = e.code || e.message; }
                return r;
              }
              ctx.provide("fixture.identity", probe);
              ctx.provideStream("fixture.identityStream", async (p,emit) => emit({data:await probe(p)}));
            }};
        """.trimIndent())
        val installed = f.manager.installDirectory(dir.toPath(), autoEnable = false)
        f.grants.grantAll(provider, installed.manifest.permissions)
        f.manager.setPluginEnabled(provider, true)
        fun verify(result: JsonObject, owner: String, session: String, answer: String) {
            assertEquals(JsonPrimitive(session), result["session"])
            assertEquals(JsonPrimitive("$owner, $provider"), result["participants"])
            assertEquals(JsonPrimitive(answer), result["data"])
        }
        withTimeout(8_000) {
            val held = async {
                f.hub.call(phone, "fixture.identity", buildJsonObject { put("suspend", true) }, "a").jsonObject
            }
            try {
                entered.await()
                val next = f.hub.call(f.actor, "fixture.identity", sessionId = "b").jsonObject
                verify(next, f.actor, "b", "b")
                val stream = f.hub.stream(f.actor, "fixture.identityStream", sessionId = "c").single()
                verify(stream.data, f.actor, "c", "c")
            } finally {
                resume.complete(Unit)
            }
            verify(held.await(), phone, "a", "PERMISSION_DENIED")
        }
        f.manager.uninstallPlugin(provider, false)
        Unit
    }
}
