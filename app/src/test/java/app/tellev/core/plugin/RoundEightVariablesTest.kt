package app.tellev.core.plugin

import app.tellev.core.extension.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.StCompatPlugins
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class RoundEightVariablesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun malformedCommandsCannotImplicitlyEraseAnExistingValue() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        f.install()
        f.call(Services.VARIABLES_SET, """{"key":"score","value":"42"}""")
        for (request in listOf(
            """{"key":"score"}""", """{"key":"score","action":{},"value":"0"}""",
            """{"key":"score","action":"add"}""", """{"key":"score","value":null}""",
        )) {
            denied("INVALID_PARAMS") { f.call(Services.VARIABLES_SET, request) }
        }
        assertEquals(JsonPrimitive("42"), f.call(Services.VARIABLES_GET, """{"key":"score"}""")["value"])
    }

    @Test fun globalCommandsAndConditionalReadsUseTheSameSelectedServiceAndDoNotChangeSavedVariables() = runBlocking {
        val f = ParityFixture(temp)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val empty = Proxy.newProxyInstance(ExtensionHost::class.java.classLoader, arrayOf(ExtensionHost::class.java)) { _, method, _ ->
            error("Unrelated host method: ${method.name}")
        } as ExtensionHost
        val raw = object : ExtensionHost by empty {
            private val engine = SlashCommandEngine()
            override suspend fun executeStScript(script: String): SlashCommandResult {
                val result = engine.executeAsync(script)
                return SlashCommandResult(result.handled && !result.isError, result.output)
            }
        }
        val host = StCompatPlugins(raw, f.hub, scope)
        try {
            host.register(f.manager)
            f.start()
            val consumer = "tellev.compat.st"
            val plugin = "community.globals"
            suspend fun command(input: String) = host.executeStScript(input).output
            assertEquals("42", command("/setglobalvar score 42 | /getglobalvar score"))
            val folder = temp.newFolder()
            folder.resolve("manifest.json").writeText("""
                {"id":"$plugin","name":"Globals","version":"1.0.0","main":"main.js",
                 "provides":["variables.get","variables.set"],"permissions":["service.replace","chat.read","chat.write"]}
            """.trimIndent())
            folder.resolve("main.js").writeText("""
                module.exports = {activate(ctx) {
                  const values = new Map();
                  ctx.provide("variables.get", p => p.action==="list" ? {keys:[...values.keys()]}
                    : {exists:values.has(p.key),value:values.get(p.key) ?? ""});
                  ctx.provide("variables.set", p => {
                    if (p.action==="delete") values.delete(p.key);
                    else if (p.action==="add") values.set(p.key, String(Number(values.get(p.key)||0)+Number(p.value)));
                    else values.set(p.key,p.value);
                    return {ok:true,value:values.get(p.key)};
                  });
                }};
            """.trimIndent())
            val manifest = f.manager.installDirectory(folder.toPath(), autoEnable = false).manifest
            f.grants.grantAll(plugin, manifest.permissions)
            f.manager.setPluginEnabled(plugin, true)
            val services = listOf(Services.VARIABLES_GET, Services.VARIABLES_SET)
            services.forEach { f.hub.profileStore.setConsumerConnection(consumer, it, plugin) }
            assertEquals("false", command("/hasglobalvar score"))
            assertEquals("2", command("/setglobalvar score 1 | /incglobalvar score"))
            assertEquals("shared", command("/if left=score right=2 rule=eq {: /echo shared :}"))
            assertEquals("score", command("/listvar scope=global"))
            assertEquals("1", command("/decglobalvar score"))
            assertEquals("4", command("/addglobalvar score 3"))
            assertEquals("true", command("/hasglobalvar score"))
            command("/flushglobalvar score")
            assertEquals("false", command("/hasglobalvar score"))
            f.grants.revoke(plugin, CHAT_WRITE)
            denied("SERVICE_NOT_FOUND") { command("/setglobalvar score 6") }
            services.forEach { f.hub.profileStore.setConsumerConnection(consumer, it, null) }
            assertEquals("42", command("/getglobalvar score"))
        } finally {
            scope.cancel()
        }
    }
}
