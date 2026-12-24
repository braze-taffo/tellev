package app.tellev.ui

import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.TellevGraph
import app.tellev.core.extension.awaitValidationProfile
import app.tellev.core.i18n.S
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermissionStore
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.feature.plugins.serviceTitles
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Tests discovery and dispatch, not the business semantics of a placeholder implementation. */
class PluginCatalogueAndroidTest {
    @Test fun everyBusinessRouteCanBeReplacedAndRevokedOnTheActualAppGraph() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        check(context.packageName.endsWith(".mvuvalidation"))
        val graph = withContext(Dispatchers.Main) { TellevGraph.create(context) }
        graph.awaitValidationProfile()
        val manager = graph.pluginManager
        val hub = graph.pluginHub
        val catalogue = instrument.context.assets.open("service-catalog.generated.json")
            .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        val names = catalogue.getValue("services").jsonArray.map { it.jsonObject.getValue("value").jsonPrimitive.content }
        val host = names.filter { it.startsWith("host.") }.toSet()
        val business = names.toSet() - host
        val streams = hub.listAllServices().filter { it.streaming && it.serviceName in business }.map { it.serviceName }.toSet()
        assertEquals(names.size, host.size + business.size)
        assertTrue(host.isNotEmpty() && streams.containsAll(setOf(Services.LLM_GENERATE, Services.CREATION_GENERATE)))
        assertEquals(business, PluginHub.CORE_REPLACEABLE_SERVICES)
        assertEquals(business, serviceTitles.keys)
        serviceTitles.values.forEach { id ->
            assertTrue(context.getString(id).isNotBlank())
            // The same titles are resolved by name during activation, and by JVM fallbacks in tests.
            val name = context.resources.getResourceEntryName(id)
            assertEquals(name, id, S.idByName[name])
            assertFalse(name, S.fallbackZh[name].isNullOrBlank())
        }
        fun declared(id: String, vararg services: String) {
            val plugin = requireNotNull(manager.getPluginManifest(id))
            assertTrue(id, services.all { it in plugin.requires || it in plugin.optional })
        }
        declared("tellev.module.chat.picker.ui", Services.CHARACTER_LIST)
        declared("tellev.module.character.ui", Services.CHARACTER_LIST, Services.WORLDBOOK_LIST)
        declared("tellev.module.worldbook.ui", Services.WORLDBOOK_LIST)
        declared("tellev.chat-ui", Services.MEMORY_STATUS, Services.MEMORY_MANAGE, Services.CHAT_SEND, Services.CHAT_GESTURE, Services.CARD_LAYOUT, Services.QUICK_REPLY_EXECUTE, Services.PRESET_LIST)
        declared("tellev.chat-engine", Services.CHAT_TEXT, Services.MEMORY_RECORD, Services.MEMORY_RETRIEVE)
        declared("tellev.wechat", Services.PROMPT_BUILD, Services.SOCIAL_WECHAT_STATUS, Services.LLM_MODELS,
            Services.WORLDBOOK_LIST, Services.PRESET_LIST)
        declared("tellev.settings", Services.AUDIO_TTS, Services.LLM_MODELS, Services.MEDIA_CONNECT,
            Services.MEDIA_GENERATE, Services.IMAGE_GENERATE)
        assertEquals("Missing app services", emptyList<String>(), names.filterNot(hub::hasService))
        val probe = "fixture.catalogue"
        check(manager.getPluginManifest(probe) == null)
        val caller = PluginPermissionStore.HOST_SYSTEM_CALLER
        val saved = hub.profileStore.activeProfile().consumerConnections
        fun array(items: Collection<String>) = JsonArray(items.map(::JsonPrimitive))
        val manifest = buildJsonObject {
            put("id", probe); put("version", "1.0.0"); put("name", "Catalogue")
            put("main", "main.js"); put("ui", "index.html"); put("lifecycle", "eager")
            put("permissions", array(PluginPermission.entries.map { it.wireName }))
            put("provides", array(business))
            putJsonArray("serviceSpecs") {
                streams.forEach { name -> addJsonObject { put("name", name); put("streaming", true) } }
            }
        }
        val script = """
            module.exports = { activate(ctx) {
                for (const name of ${array(business - PluginHub.PAGE_SERVICES)}) {
                    ctx.provide(name, () => ({handled:name}));
                }
                for (const name of ${array(streams)}) {
                    ctx.provideStream(name, (params,emit) => emit({type:'done',done:true,text:name}));
                }
            }};
        """.trimIndent()
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { out ->
            for ((name, value) in mapOf("manifest.json" to manifest.toString(), "main.js" to script, "index.html" to "<p>Fixture</p>")) {
                out.putNextEntry(ZipEntry(name))
                out.write(value.toByteArray())
                out.closeEntry()
            }
        }
        val installed = manager.installZip(buffer.toByteArray().inputStream(), autoEnable = false)
        try {
            assertFalse(installed.manifest.official)
            hub.permissionStore.grantAll(probe, installed.manifest.permissions)
            manager.setPluginEnabled(probe, true)
            assertEquals("Reserved capabilities", emptyList<String>(), host.filter { hub.canProvideService(probe, it) })
            hub.profileStore.updateActiveProfile {
                it.copy(consumerConnections = saved + (caller to business.associateWith { probe }))
            }
            for (name in business) {
                assertEquals(name, probe, hub.resolveProviderId(name, caller))
                val answer = hub.call(caller, name, buildJsonObject { put("action", "list") }).jsonObject
                if (name in PluginHub.PAGE_SERVICES) {
                    assertEquals(name, JsonPrimitive(probe), answer["pluginId"])
                    assertEquals(name, JsonPrimitive("index.html"), answer["ui"])
                } else assertEquals(name, JsonPrimitive(name), answer["handled"])
            }
            for (name in streams) {
                assertEquals(name, probe, hub.resolveProviderId(name, caller, requireStreaming = true))
                assertEquals(name, hub.stream(caller, name).first().text)
            }
            hub.permissionStore.revoke(probe, PluginPermission.SERVICE_REPLACE)
            assertEquals("Providers left after revocation", emptyList<String>(),
                business.filter { hub.resolveProviderId(it, caller) == probe })
            assertEquals("Streams left after revocation", emptyList<String>(),
                streams.filter { hub.resolveProviderId(it, caller, true) == probe })
        } finally {
            hub.profileStore.updateActiveProfile { it.copy(consumerConnections = saved) }
            manager.uninstallPlugin(probe, keepData = false)
        }
        Unit
    }
}
