package app.tellev.core.plugin

import androidx.lifecycle.ViewModel
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.feature.plugins.ModuleStores
import app.tellev.feature.settings.Appearance
import app.tellev.feature.settings.SettingsPlugin
import app.tellev.ui.theme.InterfaceStyle
import app.tellev.ui.theme.ThemeAccent
import app.tellev.ui.theme.ThemeMode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Paths

class ModulePagesTest {
    @get:Rule val temp = TemporaryFolder()
    private var style = Appearance(ThemeMode.System, ThemeAccent.Warm, InterfaceStyle.Classic, 0.6f, 16, false)

    private suspend fun create(): PluginManager {
        val manager = PluginRound2ArchitectureTest().createFullFixture(temp.newFolder().toPath()).manager
        manager.registerBuiltinNative(SettingsPlugin({ style }) { _, next -> style = next })
        manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(manager))
        return manager
    }

    @Test fun nativePagesStopRestoreAndKeepIndependentState() = runBlocking {
        val manager = create()
        val hub = manager.hub
        val caller = "tellev.settings"
        hub.call(caller, Services.SETTINGS_WRITE, buildJsonObject {
            put("key", "chatFontSizeSp")
            put("value", 19)
        })
        assertEquals(19, style.chatFontSizeSp)
        for ((id, service) in listOf(caller to Services.SETTINGS_UI, "tellev.creation" to Services.CREATION_UI)) {
            assertEquals(id, hub.resolveProviderId(service))
            manager.setPluginEnabled(id, false)
            assertNull(hub.resolveProviderId(service))
            if (id == caller) assertNull(hub.resolveProviderId(Services.SETTINGS_WRITE))
            assertEquals("tellev.shell", manager.activeHomePluginId())
            manager.setPluginEnabled(id, true)
            assertEquals(id, hub.resolveProviderId(service))
            hub.permissionStore.revoke(id, PluginPermission.STORAGE)
            assertNull(hub.resolveProviderId(service))
            hub.permissionStore.grant(id, PluginPermission.STORAGE)
            assertEquals(id, hub.resolveProviderId(service))
        }
        assertEquals(19, hub.call(caller, Services.SETTINGS_READ).jsonObject.getValue("chatFontSizeSp").jsonPrimitive.int)
    }

    @Test fun webViewReplacementHasSeparateReadWriteAndRouteGrants() = runBlocking {
        val manager = create()
        val hub = manager.hub
        val path = listOf("examples/modules/appearance", "../examples/modules/appearance")
            .map { Paths.get(it) }.first { Files.isDirectory(it) }
        val pkg = manager.installDirectory(path, autoEnable = true)
        val id = pkg.manifest.id
        hub.profileStore.setGlobalConnection(Services.SETTINGS_UI, id)
        assertEquals(SettingsPlugin.ID, hub.resolveProviderId(Services.SETTINGS_UI))
        hub.permissionStore.grant(id, PluginPermission.SERVICE_REPLACE)
        assertEquals(id, hub.resolveProviderId(Services.SETTINGS_UI))
        assertTrue(runCatching { hub.call(id, Services.SETTINGS_READ) }.exceptionOrNull() is PluginPermissionDeniedException)
        hub.permissionStore.grant(id, PluginPermission.SETTINGS_READ)
        val keys = hub.call(id, Services.SETTINGS_READ).jsonObject.keys
        assertEquals(setOf("themeMode", "themeAccent", "chatFontSizeSp", "chatImmersive", "chatBubbleAlpha", "interfaceStyle"), keys)
        suspend fun write(key: String, value: JsonPrimitive) = hub.call(id, Services.SETTINGS_WRITE, buildJsonObject {
            put("key", key)
            put("value", value)
        })
        assertTrue(runCatching { write("chatImmersive", JsonPrimitive(true)) }.exceptionOrNull() is PluginPermissionDeniedException)
        hub.permissionStore.grant(id, PluginPermission.SETTINGS_WRITE)
        assertEquals(setOf("key", "value"), write("chatImmersive", JsonPrimitive(true)).jsonObject.keys)
        assertTrue(style.chatImmersive)
        for ((key, value) in listOf(
            "chatFontSizeSp" to JsonPrimitive(21), "chatImmersive" to JsonPrimitive("false"),
            "apiKey" to JsonPrimitive("ignored"), "themeMode" to JsonPrimitive("other"),
        )) assertEquals("INVALID_PARAMS", (runCatching { write(key, value) }.exceptionOrNull() as PluginException).code)
        assertEquals(16, style.chatFontSizeSp)
        hub.permissionStore.revoke(id, PluginPermission.SERVICE_REPLACE)
        assertEquals(SettingsPlugin.ID, hub.resolveProviderId(Services.SETTINGS_UI))
        hub.permissionStore.revoke(id, PluginPermission.SETTINGS_WRITE)
        assertTrue(runCatching { write("chatImmersive", JsonPrimitive(false)) }.exceptionOrNull() is PluginPermissionDeniedException)
    }

    @Test fun notebookUiAndOfflineGeneratorCanBeBoundAndRevokedIndependently() = runBlocking {
        val manager = create()
        val hub = manager.hub
        suspend fun install(folder: String): String {
            val dir = listOf(".", "..", "../..").map { Paths.get(it, "examples/modules", folder) }
                .first { Files.isDirectory(it) }
            val manifest = manager.installDirectory(dir, autoEnable = false).manifest
            hub.permissionStore.grantAll(manifest.id, manifest.permissions)
            manager.setPluginEnabled(manifest.id, true)
            return manifest.id
        }
        val notebook = install("creation-notebook")
        val local = install("creation-local")
        try {
            hub.profileStore.setGlobalConnection(Services.CREATION_UI, notebook)
            hub.profileStore.setConsumerConnection(notebook, Services.CREATION_GENERATE, local)
            assertEquals(notebook, hub.resolveProviderId(Services.CREATION_UI))
            assertEquals(local, hub.resolveProviderId(Services.CREATION_GENERATE, notebook, true))
            assertEquals("tellev.creation", hub.resolveProviderId(Services.CREATION_GENERATE, "tellev.creation", true))
            suspend fun generate() = hub.stream(notebook, Services.CREATION_GENERATE, buildJsonObject {
                put("messages", buildJsonArray {
                    add(buildJsonObject { put("role", "user"); put("content", "offline") })
                })
            }).toList()
            val frames = generate()
            assertTrue(frames.any { it.type == "delta" && "创作离线测试" in it.text })
            assertTrue(frames.last().done)
            hub.permissionStore.revoke(notebook, PluginPermission.LLM_INVOKE)
            assertTrue(runCatching { generate() }.exceptionOrNull() is PluginPermissionDeniedException)
            assertEquals(notebook, hub.resolveProviderId(Services.CREATION_UI))
            hub.permissionStore.revoke(notebook, PluginPermission.SERVICE_REPLACE)
            assertEquals("tellev.creation", hub.resolveProviderId(Services.CREATION_UI))
            assertEquals(local, hub.resolveProviderId(Services.CREATION_GENERATE, notebook, true))
        } finally {
            manager.setPluginEnabled(notebook, false)
            manager.setPluginEnabled(local, false)
        }
    }

    @Test fun replacementDisposesOnlyTheAffectedStore() {
        val stores = ModuleStores()
        var cleared = false
        val owner = stores.owner("tellev.settings")
        owner.viewModelStore.put("settings", object : ViewModel() {
            override fun onCleared() { cleared = true }
        })
        val editor = stores.owner("tellev.creation")
        stores.retain(setOf("tellev.creation", "community.appearance"))
        assertTrue(cleared)
        assertSame(editor, stores.owner("tellev.creation"))
        assertNotSame(owner, stores.owner("tellev.settings"))
    }
}
