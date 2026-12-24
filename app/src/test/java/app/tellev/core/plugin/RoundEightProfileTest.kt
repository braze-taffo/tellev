package app.tellev.core.plugin

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.media.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.provider.ComfyUiAdapter
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderRegistry
import app.tellev.feature.settings.controller.ImageGenSettingsController
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import app.tellev.core.provider.ComfyConnectionLists
import app.tellev.feature.settings.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightProfileTest {
    @get:Rule val temp = TemporaryFolder()
    private val profileJson = Json { encodeDefaults = true }

    @Test fun legacyProfileCopiesOnlyMissingMemoryBindingsAndDoesNotResetCustomChoices() {
        val folder = temp.newFolder().toPath()
        val standard = PersistedProfileState.DEFAULT_PROFILE_ID
        val old = PluginProfile(standard, "Standard", builtIn = true, updatedAtMs = 1_770_000_000_000L,
            enabledPlugins = setOf("tellev.chat-ui"),
            consumerConnections = mapOf(
                "tellev.chat-engine" to mapOf(Services.MEMORY_STATUS to "old.info", Services.MEMORY_MANAGE to "old.edit",
                    Services.MEMORY_RECORD to "old.record"),
                "tellev.chat-ui" to mapOf(Services.MEMORY_STATUS to "page.info"),
            ))
        val other = old.copy(id = "custom", builtIn = false)
        val state = PersistedProfileState(version = 1, activeProfileId = other.id,
            profiles = mapOf(standard to old, other.id to other))
        folder.resolve("profiles.json").toFile().writeText(
            profileJson.encodeToString(PersistedProfileState.serializer(), state))
        val profile = old.copy(enabledPlugins = old.enabledPlugins + moduleId(Services.CHAT_TEXT))
        val migrated = PluginProfileStore(folder).load(profile)
        val page = migrated.profiles.getValue(standard)
        assertTrue(moduleId(Services.CHAT_TEXT) in page.enabledPlugins)
        assertEquals(mapOf(Services.MEMORY_STATUS to "page.info", Services.MEMORY_MANAGE to "old.edit"),
            page.consumerConnections["tellev.chat-ui"])
        assertEquals(old.consumerConnections["tellev.chat-engine"], page.consumerConnections["tellev.chat-engine"])
        assertEquals(other, migrated.profiles[other.id])
        assertEquals(other.id, migrated.activeProfileId)
        assertEquals(migrated, PluginProfileStore(folder).load(profile))
    }

    @Test fun profileEditingKeepsWorkflowsCredentialsAndCursorsIsolated() = runBlocking {
        val fx = ParityFixture(temp)
        val secrets = ModuleSecrets()
        val ext = ExtensionSettingsStore(fx.f.dataStore.layout.extensions)
        val store = MediaGenSettingsStore(ext, secrets)
        val changes = mutableListOf<MediaGenSettings>()
        val api = MediaProfileActions(store, { changes += it }) { config ->
            assertEquals("https://example.invalid", config.baseUrl)
            assertTrue(config.headers.isNotEmpty())
            ComfyConnectionLists(listOf("chosen"), emptyMap(), emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        }
        fx.hub.registerHostCapability(Services.HOST_SETTINGS, SettingsActions::permissions) { _, p ->
            api.call(p) {}
        }
        fx.start()
        fx.install()
        val initial = MediaGenPreset(name = "day", comfyUrl = "https://example.invalid", comfyAuth = "private-placeholder")
        store.save(MediaGenSettings(listOf(initial), initial.name))
        val cfg = MediaGenSettingsStore.EXTENSION_ID
        val disk = ext.getSettings(cfg)["settings"]!!.jsonObject
        ext.saveSettings(cfg, buildJsonObject {
            put("settings", JsonObject(disk + mapOf(
                "vendor" to JsonPrimitive(42),
                "presets" to JsonArray(listOf(JsonObject(disk["presets"]!!.jsonArray.first().jsonObject + ("custom" to JsonPrimitive(true))))),
            )))
        })
        suspend fun action(action: String, fields: String = "") = fx.call(Services.HOST_SETTINGS,
            """{"action":"media.profile.$action"$fields}""").also { assertFalse(it.toString().contains("private-placeholder")) }
        val before = action("read")
        assertFalse("endpoint" in before)
        val old = before.string("revision")
        val editor = MediaGenEditState(store)
        editor.load()
        editor.updatePreset { it.copy(model = "obsolete") }
        val updated = action("update", ""","revision":"$old","name":"day",
          "workflow":{"1":{"class_type":"Sampler","inputs":{"positive":"%positive%"}}},
          "options":{"model":"chosen","width":512,"steps":30,"styleCycle":true,
            "styles":[{"name":"A","count":2},{"name":"B","suffix":"night"}],
            "beautyPacks":[{"name":"beauty","items":{"a":"day"}}],"activeBeautyPack":"beauty",
            "characterTags":{"A":"b"}}""")
        assertEquals("Sampler", updated.obj("workflow").obj("1").string("class_type"))
        assertEquals(2, updated.obj("options")["styles"]!!.jsonArray.size)
        denied("CONFLICT") { editor.save() }
        denied("CONFLICT") { action("update", ""","revision":"$old","options":{"model":"stale"}""") }
        val connected = action("connect", ""","revision":"${updated.string("revision")}"""".trim())
        assertEquals("chosen", connected.obj("lists")["checkpoints"]!!.jsonArray.single().jsonPrimitive.content)
        val rev = connected.string("revision")
        denied("SENSITIVE_FIELD") {
            action("update", ""","revision":"$rev","workflow":{"2":{"inputs":{"api_key":"placeholder"}}}""")
        }
        denied("INVALID_PARAMS") {
            action("update", ""","revision":"$rev","options":{"comfyAuth":"manual"}""")
        }
        fx.grants.revoke(fx.actor, PROVIDER_MANAGE)
        denied("PERMISSION_DENIED") { action("read", ""","includeEndpoint":true""") }
        denied("PERMISSION_DENIED") {
            action("update", ""","revision":"$rev","endpoint":"https://other.invalid"""".trim())
        }
        val clone = action("duplicate", ""","revision":"$rev","newName":"night"""".trim())
        val saved = store.loadForEdit()
        assertEquals("private-placeholder", saved.presets.first().comfyAuth)
        assertTrue(saved.activePreset()!!.comfyAuth.isEmpty())
        assertEquals("chosen", saved.activePreset()!!.model)
        val renamed = action("rename", ""","revision":"${clone.string("revision")}","name":"day","newName":"sun"""".trim())
        assertEquals("private-placeholder", store.loadForEdit().presets.first().comfyAuth)
        val removed = action("delete", ""","revision":"${renamed.string("revision")}","name":"night","confirmed":true""")
        assertEquals("sun", removed.string("activePresetName"))
        fx.grants.grant(fx.actor, PROVIDER_MANAGE)
        val moved = action("update", ""","revision":"${removed.string("revision")}","endpoint":"https://other.invalid"""".trim())
        assertEquals("sun", moved.string("name"))
        assertTrue(store.loadForEdit().activePreset()!!.comfyAuth.isBlank())
        assertEquals(store.loadForEdit(), changes.last())
        val raw = ext.getSettings(cfg).obj("settings")
        assertEquals(JsonPrimitive(42), raw["vendor"])
        assertEquals(JsonPrimitive(true), raw["presets"]!!.jsonArray.single().jsonObject["custom"])
        assertFalse(raw.toString().contains("private-placeholder"))
    }

    @Test fun bothEditorsAndImageDiagnosticsUseAnInstalledDirectoryWithoutSharingDrafts() = runBlocking {
        val fx = ParityFixture(temp)
        val secrets = ModuleSecrets()
        val store = MediaGenSettingsStore(ExtensionSettingsStore(fx.f.dataStore.layout.extensions), secrets)
        val registry = ProviderRegistry(emptyList())
        registerMediaDirectory(fx.manager, registry, store, secrets)
        val api = SettingsDataCapabilities(fx.f.dataStore, secrets, store) {}
        fx.hub.registerHostCapability(Services.HOST_SETTINGS, SettingsActions::permissions) { ctx, p ->
            api.call(p, MediaDirectory(fx.hub, ctx.callerPluginId, ctx.callerChain, ctx)) {}
        }
        fx.start()
        fx.install()
        val service = Services.MEDIA_CONNECT
        val id = "community.image-directory"
        val folder = temp.newFolder()
        folder.resolve("manifest.json").writeText("""
            {"id":"$id","version":"1.0.0","name":"Directory","main":"main.js","provides":["media.connect"],
             "permissions":["service.replace","media.manage","provider.manage"]}
        """.trimIndent())
        folder.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
              ctx.provide("media.connect", p => {
                if (Object.keys(p).join() !== "action") throw Error("private fields");
                if (p.action === "novelai.test") return {available:true,message:"offline"};
                if (p.action !== "comfy.lists") throw Error("unknown operation");
                return {checkpoints:["external"],checkpointLabels:{external:"Local model"},failed:["samplers"]};
              });
            }};
        """.trimIndent())
        val manifest = fx.manager.installDirectory(folder.toPath()).manifest
        fx.grants.grantAll(id, manifest.permissions)
        fx.manager.setPluginEnabled(id, true)
        val url = "https://private.invalid"
        val preset = MediaGenPreset(name = "day", comfyUrl = url, comfyAuth = "private-placeholder",
            comfyListCache = ComfyListCache(url = url, samplers = listOf("saved")))
        store.save(MediaGenSettings(listOf(preset), preset.name))
        val dir = MediaDirectory(fx.hub, fx.actor)
        val cfg = ProviderConfig(providerType = ProviderCatalog.NOVELAI_IMAGE, baseUrl = url, apiKey = "not-shared")
        fx.grants.revoke(fx.actor, NETWORK)
        denied("PERMISSION_DENIED") { dir.test(cfg, registry) }
        fx.hub.profileStore.setConsumerConnection(fx.actor, service, id)
        val state = MutableStateFlow(SettingsUiState(novelAiToken = "unsaved"))
        coroutineScope { ImageGenSettingsController(secrets, registry, this, state, dir).testNovelAiImage() }
        assertEquals(state.value.error, "offline", state.value.novelAiStatus?.message)
        val editor = MediaGenEditState(store, dir)
        editor.load()
        editor.connectComfy(ComfyUiAdapter()) {}
        val cache = editor.settings!!.comfyListCache!!
        assertEquals(listOf("external"), cache.checkpoints)
        assertEquals(listOf("saved"), cache.samplers)
        fx.grants.grant(fx.actor, NETWORK)
        val rev = store.loadForEdit().profileRevision()
        val response = fx.call(Services.HOST_SETTINGS, """{"action":"media.profile.connect","name":"day","revision":"$rev"}""")
        assertEquals("Local model", response.obj("lists").obj("checkpointLabels").string("external"))
        assertFalse(response.toString().contains("private"))
        fx.grants.revoke(id, MEDIA_MANAGE)
        assertNull(fx.hub.resolveProviderId(service, fx.actor))
        denied("SERVICE_NOT_FOUND") { dir.test(cfg, registry) }
    }

    @Test fun settingsActionsSeparateLogMediaAndPickerGrants() {
        fun grants(action: String) = SettingsActions.permissions(record("""{"action":"$action"}"""))
        assertTrue(grants("logs.read").contains(SETTINGS_MANAGE))
        assertTrue(grants("picker.read").containsAll(setOf(CHARACTER_READ, SETTINGS_READ)))
        assertTrue(grants("picker.update").containsAll(setOf(CHARACTER_READ, SETTINGS_WRITE)))
        assertTrue(grants("media.profile.connect").containsAll(setOf(NETWORK, MEDIA_MANAGE, MEDIA, PROVIDER_MANAGE)))
        assertFalse(grants("media.profile.read").contains(NETWORK))
    }
}
