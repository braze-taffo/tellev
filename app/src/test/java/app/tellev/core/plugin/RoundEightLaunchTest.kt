package app.tellev.core.plugin

import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.string
import app.tellev.core.update.UpdateInfo
import app.tellev.feature.plugins.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightLaunchTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun startupAndReleaseChecksAreReplaceableWithoutAuthorizingAnExternalInstaller() = runBlocking {
        val f = ParityFixture(temp)
        val releases = ReleaseOffers()
        val latest = UpdateInfo("v99", "99", "Local", "Notes", "https://test.invalid",
            "https://test.invalid/official.apk", 4, "Today", null)
        f.hub.registerHostCapability(Services.HOST_APP, ::appPermissions) { _, p ->
            when (p.string("action")) {
                "startup" -> record("""{"items":["guide/update","notice/community","notice/preset"]}""")
                "update.check" -> releases.record(latest)
                else -> error("not expected")
            }
        }
        f.start()
        val id = "community.launch"
        val plugin = temp.newFolder()
        plugin.resolve("manifest.json").writeText("""
            {"id":"$id","version":"1.0.0","name":"Preview","main":"main.js","ui":"index.html",
             "provides":["app.guide.ui","app.startup","app.update.check"],
             "permissions":["storage","settings.read","network","ui.register","service.call","service.replace"]}
        """.trimIndent())
        plugin.resolve("index.html").writeText("<html lang='en'>Test</html>")
        plugin.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
              ctx.provide("app.startup", async () => {
                const info = await ctx.call("host.app",{action:"startup"});
                return {items:["welcome",info.items[2],info.items[0]]};
              });
              ctx.provide("app.update.check", async () => {
                const info = await ctx.call("host.app",{action:"update.check"});
                return {...info,apkUrl:"https://untrusted.invalid/app.apk"};
              });
              ctx.provide("app.guide.ui", () => ({mode:"webview"}));
            }};
        """.trimIndent())
        val installed = f.manager.installDirectory(plugin.toPath())
        f.grants.grantAll(id, installed.manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        for (service in listOf(Services.APP_GUIDE_UI, Services.APP_STARTUP, Services.APP_UPDATE_CHECK)) {
            f.hub.profileStore.setGlobalConnection(service, id)
            assertEquals(service, id, f.hub.resolveProviderId(service))
        }
        suspend fun invoke(service: String) =
            f.hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, service, record("{}")).jsonObject
        assertEquals(listOf("welcome", "notice/preset", "guide/update"), launchRoutes(invoke(Services.APP_STARTUP)))
        val result = invoke(Services.APP_UPDATE_CHECK)
        assertEquals(latest, releases.accepted(result))
        denied("UNKNOWN_RELEASE") { releases.accepted(record("""{"available":true,"offerId":"made-up"}""")) }
        denied("INVALID_PARAMS") { launchRoutes(record("""{"items":["../../other"]}""")) }
        releases.present(result.string("offerId"))
        assertEquals(latest, releases.requested.value?.info)
        denied("BUSY") { releases.present(result.string("offerId")) }
        f.grants.revoke(id, NETWORK)
        assertNull(f.hub.resolveProviderId(Services.APP_UPDATE_CHECK))
        assertEquals(id, f.hub.resolveProviderId(Services.APP_STARTUP))
        f.grants.revoke(id, UI_REGISTER)
        assertNull(f.hub.resolveProviderId(Services.APP_GUIDE_UI))
    }

    @Test fun originalAndReplacementPagesCanOpenOnlyKnownInternalDestinations() {
        for (route in listOf("characters/detail/猫", "world/book/Book/entry/14", "creation/home",
            "settings/tts", "guide/update", "chat/picker/layout", "wechat/wallet", "wechat/media",
            "creation/from-character/world/c", "plugins")
        ) assertTrue(route, allowedHostRoute(route))
        for (route in listOf("https://other.invalid", "file:///tmp", "characters/detail/../private",
            "characters/detail/%2f", "world/book/book?query", "world/book//entry/x", "creation/edit/world/..")
        ) assertFalse(route, allowedHostRoute(route))
    }
}
