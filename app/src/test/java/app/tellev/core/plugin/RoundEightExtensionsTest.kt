package app.tellev.core.plugin

import app.tellev.core.extension.*
import app.tellev.core.model.ChatSession
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatStore
import app.tellev.feature.extensions.ExtensionActions
import app.tellev.feature.extensions.pendingPermission
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightExtensionsTest {
    @get:Rule val temp = TemporaryFolder()

    private val permissions = ExtensionPermissionManager()
    private var source: String? = null

    private suspend fun fixture(): ParityFixture {
        val fx = ParityFixture(temp)
        val host = Proxy.newProxyInstance(ExtensionHost::class.java.classLoader, arrayOf(ExtensionHost::class.java)) { _, m, args ->
            when (m.name) {
                "capabilityToken" -> source?.let { "not-for-plugins" }
                "load" -> {
                    source = args[1] as String
                    val manifest = args[0] as ExtensionManifest
                    ExtensionHandle(manifest.id, manifest.effectiveName, true, capabilityToken = "not-for-plugins")
                }
                "unload" -> { source = null; Unit }
                "snapshotHostEvents" -> emptyList<ExtensionEvent>()
                else -> error(m.name)
            }
        } as ExtensionHost
        val store = fx.f.dataStore
        ExtensionActions(store, host, permissions, ExtensionSettingsStore(store.layout.extensions)).register(fx.hub)
        fx.start()
        fx.install()
        return fx
    }

    @Test fun installedScriptsAreResolvedByIdWithoutSourceTokensOrPermissionEscalation() = runBlocking {
        val fx = fixture()
        val root = fx.f.dataStore.layout.extensions
        val dir = Files.createDirectories(root.resolve("mirror"))
        dir.resolve("manifest.json").toFile().writeText("""{"display_name":"Mirror","js":"../foreign.js","permissions":["Network","Storage","Secrets"]}""")
        root.resolve("foreign.js").toFile().writeText("private")
        dir.resolve("index.js").toFile().writeText("first")
        suspend fun run(p: String) = fx.call(Services.HOST_EXTENSIONS, p)
        assertTrue(run("""{"action":"list"}""").toString().contains("Mirror"))
        dir.resolve("index.js").toFile().writeText("second")
        denied("INVALID_PARAMS") { run("""{"action":"load","id":"mirror","script":"wrong"}""") }
        assertEquals(JsonPrimitive(true), run("""{"action":"load","id":"mirror"}""")["loaded"])
        assertEquals("second", source)
        assertEquals(setOf(ExtensionPermission.Storage), permissions.getGrantedPermissions("mirror"))
        val list = run("""{"action":"list"}""").toString()
        assertFalse(list.contains("not-for-plugins") || list.contains("second"))
        denied("INVALID_PARAMS") { run("""{"action":"grant","id":"mirror"}""") }
        run("""{"action":"unload","id":"mirror"}""")
        assertNull(source)
        fx.grants.revoke(fx.actor, COMPAT_INVOKE)
        denied("PERMISSION_DENIED") { run("""{"action":"load","id":"mirror"}""") }
        val event = ExtensionEvent("permission_requested", "mirror", record("""{"permission":"Network","requestId":"abc"}"""))
        assertEquals(ExtensionPermission.Network, event.pendingPermission()?.permission)
        assertNull(event.copy(name = "permission_resolved").pendingPermission())
    }

    @Test fun twoEditorsCannotOverwriteTheSameSettingsOrRegexRevision() = runBlocking {
        val fx = fixture()
        fx.install("other.editor")
        suspend fun run(p: String, actor: String = fx.actor) = fx.call(Services.HOST_EXTENSIONS, p, actor)
        val start = run("""{"action":"settings.read"}""")["revision"]
        val update = """{"action":"settings.update","revision":$start,"patch":{"EjsTemplate":{"enabled":false}}}"""
        assertEquals(JsonPrimitive(false), run(update)["data"]!!.jsonObject["EjsTemplate"]!!.jsonObject["enabled"])
        denied("CONFLICT") { run(update, "other.editor") }
        val rev = run("""{"action":"regex.list"}""")["revision"]
        val import = """{"action":"regex.import","revision":$rev,"scripts":[{"id":"abc","scriptName":"rule","findRegex":"abc","opaque":7}]}"""
        val next = run(import)
        assertEquals(JsonPrimitive(1), next["added"])
        denied("CONFLICT") { run(import, "other.editor") }
        val scriptId = next.getValue("scripts").jsonArray.single().jsonObject.getValue("id")
        val toggle = """{"action":"regex.toggle","revision":${next["revision"]},"scriptId":$scriptId}"""
        val outcomes = listOf(fx.actor, "other.editor").map { actor ->
            async(Dispatchers.Default) { runCatching { run(toggle, actor) } }
        }.awaitAll()
        assertEquals(1, outcomes.count { it.isSuccess })
        assertEquals("CONFLICT", (outcomes.single { it.isFailure }.exceptionOrNull() as PluginException).code)
        val saved = fx.f.dataStore.readGlobalRegexScripts().single().jsonObject
        assertEquals(JsonPrimitive(7), saved["opaque"])
        assertEquals(JsonPrimitive(true), saved["disabled"])
        val revision = run("""{"action":"regex.list"}""")["revision"]
        denied("INVALID_PARAMS") { run("""{"action":"regex.delete","revision":$revision,"scriptId":$scriptId}""") }
        fx.grants.revoke(fx.actor, SETTINGS_WRITE)
        denied("PERMISSION_DENIED") { run(toggle) }
        val last = run("""{"action":"regex.delete","revision":$revision,"scriptId":$scriptId,"confirmed":true}""", "other.editor")
        assertTrue(last.getValue("scripts").jsonArray.isEmpty())
    }

    @Test fun removingNativePageKeepsSessionCleanupAndProtectsRestoredDocuments() = runBlocking {
        val fx = ParityFixture(temp)
        fx.start()
        fx.install()
        fx.hub.profileStore.setGlobalConnection(Services.WECHAT_UI, fx.actor)
        fx.manager.setPluginEnabled(WECHAT_ID, false)
        assertEquals(fx.actor, selectedPhone(fx.hub))
        val status = moduleId(Services.SOCIAL_WECHAT_STATUS)
        assertEquals(status, fx.hub.resolveProviderId(Services.SOCIAL_WECHAT_STATUS))
        val data = fx.f.dataStore
        val phones = WechatStore(data.layout)
        phones.write("retired", WechatData())
        phones.write("restored", WechatData())
        data.saveChatSession(ChatSession("restored", "Local", null, null, emptyList()))
        fx.hub.postSessionsDeleted(listOf("restored", "retired"))
        withTimeout(5000) { while (phones.exists("retired")) delay(20) }
        assertTrue(phones.exists("restored"))
        assertTrue(phones.restoreFromTrash("retired"))
        denied("CONFLICT") { archivePhone(data, phones, "restored") }
        phones.write("missing", WechatData())
        val result = fx.call(Services.SOCIAL_WECHAT_STATUS, """{"action":"reconcile"}""")
        assertEquals(JsonPrimitive(2), result["archived"])
        assertTrue(phones.exists("restored"))
        fx.grants.revoke(fx.actor, WECHAT_WRITE)
        denied("PERMISSION_DENIED") { fx.call(Services.SOCIAL_WECHAT_STATUS, """{"action":"reconcile"}""") }
    }
}
