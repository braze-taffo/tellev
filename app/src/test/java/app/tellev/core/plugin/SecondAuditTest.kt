package app.tellev.core.plugin

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.extension.LocalVariableBackend
import app.tellev.core.extension.VariableStore
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.memory.MemoryService
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.builtin.LiveChatStateBridge
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDirectoryLayout
import app.tellev.core.wechat.WechatComms
import app.tellev.core.wechat.WechatSettingsStore
import app.tellev.core.wechat.WechatStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import app.tellev.core.provider.*
import app.tellev.core.plugin.builtin.PluginAwareLlmBridge
import app.tellev.core.prompt.PromptMessage
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.delay
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicBoolean

class SecondAuditTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun examplesDir(): Path {
        val candidates = listOf(
            Paths.get("examples/plugins"),
            Paths.get("../examples/plugins"),
            Paths.get("../../examples/plugins"),
        )
        return candidates.firstOrNull { Files.isDirectory(it) }?.toAbsolutePath()?.normalize()
            ?: error("无法定位 examples/plugins 目录")
    }

    private fun emptyLocalBackend(): LocalVariableBackend = object : LocalVariableBackend {
        private val map = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
        override fun snapshot(): Map<String, kotlinx.serialization.json.JsonElement> = map.toMap()
        override fun update(transform: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit): Map<String, kotlinx.serialization.json.JsonElement> {
            transform(map)
            return map.toMap()
        }
    }

    private data class FullPlatformFixture(
        val root: Path,
        val dataStore: FileStDataStore,
        val liveChatState: LiveChatStateBridge,
        val manager: PluginManager,
        val wechatPluginActive: AtomicBoolean,
    )

    private fun createFullFixture(
        root: Path,
        wechatPluginActive: AtomicBoolean = AtomicBoolean(false),
    ): FullPlatformFixture {
        val layout = StDirectoryLayout.fromRoot(root.resolve("st-data"))
        val dataStore = FileStDataStore(layout)
        val secretStore = object : SecretStore {
            private val map = linkedMapOf<String, String>()
            override suspend fun putSecret(id: String, value: String) { map[id] = value }
            override suspend fun readSecret(id: String): String? = if(id.endsWith("-baseurl")) "https://test.invalid" else map[id]
            override suspend fun deleteSecret(id: String) { map.remove(id) }
            override suspend fun listSecretIds(): List<String> = map.keys.toList()
        }
        val providerRegistry = ProviderRegistry(adapters)
        val rawPromptEngine = DefaultPromptEngine()
        val extSettings = ExtensionSettingsStore(layout.extensions)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val variableStore = VariableStore(scope, extSettings, "test-vars")
        val mediaSettings = MediaGenSettingsStore(extSettings, secretStore)
        val mediaRunner = MediaGenerationRunner(dataStore, providerRegistry, secretStore, mediaSettings)
        val memoryService = MemoryService(dataStore, providerRegistry, secretStore)
        val wechatSettings = WechatSettingsStore(extSettings)
        val wechatStore = WechatStore(layout)
        val wechatComms = WechatComms(dataStore, providerRegistry, secretStore, wechatSettings, wechatStore, mediaRunner, mediaSettings)
        val liveChatState = LiveChatStateBridge()

        val pluginsRoot = layout.root.resolve("plugins")
        val permissions = PluginPermissionStore(pluginsRoot.resolve("_state"))
        val profiles = PluginProfileStore(pluginsRoot.resolve("_state"))
        val storage = PluginStorageManager(pluginsRoot.resolve("_data"), permissions)
        val resources = PluginResourceRegistry(pluginsRoot.resolve("_resources"), permissions)
        val hub = PluginHub(permissions, profiles, storage, resources)
        lateinit var manager: PluginManager
        val installer = PluginPackageInstaller(
            installedRoot = pluginsRoot.resolve("installed"),
            stagingRoot = pluginsRoot.resolve("_staging"),
            permissionStore = permissions,
            storageManager = storage,
            officialPluginIdsProvider = { manager.officialPluginIds() },
        )
        manager = PluginManager(
            permissionReview = TestPluginReview(),
            hub = hub,
            installer = installer,
            jsRuntimeFactory = QuickJsPluginRuntimeFactory(engineProvider = JvmTestQuickJsEngineProvider),
        )
        OfficialBuiltinPlugins.registerAll(
            manager = manager,
            dataStore = dataStore,
            secretStore = secretStore,
            providerRegistry = providerRegistry,
            rawPromptEngine = rawPromptEngine,
            extensionSettingsStore = extSettings,
            variableStore = variableStore,
            liveChatState = liveChatState,
            sharedMediaRunner = mediaRunner,
            sharedMediaSettingsStore = mediaSettings,
            memoryService = memoryService,
            wechatStore = wechatStore,
            phoneClient = { wechatComms },
            onWechatPluginActiveChanged = { active -> wechatPluginActive.set(active) },
        )
        return FullPlatformFixture(root, dataStore, liveChatState, manager, wechatPluginActive)
    }


    private val recorded=mutableListOf<Pair<String,GenerateRequest>>()
    private inner class Fake(override val id:String):ProviderAdapter {
        override val displayName=id
        override val capabilities=setOf(ProviderCapability.Chat,ProviderCapability.Streaming)
        override suspend fun checkStatus(config:ProviderConfig)=ProviderStatus(true,"test")
        override suspend fun listModels(config:ProviderConfig)=emptyList<ProviderModel>()
        override fun streamGenerate(config:ProviderConfig,request:GenerateRequest)=flow<GenerateChunk>{
            recorded+=id to request
            emit(GenerateChunk.Completed("from "+id))
        }
    }
    private val adapters=listOf(Fake("deepseek"),Fake("gemini"))
    private suspend fun fresh():FullPlatformFixture {
        val f=createFullFixture(tempFolder.newFolder().toPath())
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))
        return f
    }
    private val key="llm.generate"
    private suspend fun runChat(f:FullPlatformFixture, active:String) {
        val preset=GenerationPreset(id="chosen",name="chosen",providerType=active,temperature=0.37)
        val req=PromptBuildRequest(CharacterCard(id="c",name="AA"),null,emptyList(),emptyList(),preset,"hello",active)
        val prompt=DefaultPromptEngine().buildWithLocalVariableBackendAsync(req,emptyLocalBackend()).copy(stop=listOf("STOP-HERE"))
        val config=ProviderConfig(active,"https://test.invalid", model="unit")
        val data=GenerateRequest(prompt=prompt,preset=preset,stream=true)
        (PluginAwareLlmBridge.maybeStreamViaPluginHub(f.manager.hub,config,data,"s")
            ?:adapters.first{ it.id==active }.streamGenerate(config,data)).toList()
    }
    @Test fun ordinarySelectedProvider()=runBlocking {
        val f=fresh()
        runChat(f,"gemini")
        assertEquals(listOf("gemini"),recorded.map{it.first})
    }
    @Test fun explicitOfficialTargetActuallyInvoked()=runBlocking {
        val f=fresh()
        f.manager.hub.profileStore.setGlobalConnection(key,"tellev.provider.gemini")
        runChat(f,"deepseek")
        assertEquals(listOf("gemini"),recorded.map{it.first})
    }
    @Test fun disabledBindingDoesNotSendElsewhere()=runBlocking {
        val f=fresh()
        f.manager.hub.profileStore.setGlobalConnection(key,"tellev.provider.gemini")
        f.manager.setPluginEnabled("tellev.provider.gemini",false)
        runCatching { runChat(f,"deepseek") }
        assertEquals(emptyList<String>(),recorded.map{it.first})
    }
    @Test fun explicitTargetPreservesPreset()=runBlocking {
        val f=fresh()
        f.manager.hub.profileStore.setGlobalConnection(key,"tellev.provider.gemini")
        runChat(f,"deepseek")
        val data=recorded.single().second
        assertEquals("chosen:0.37:[STOP-HERE]",data.preset.id+":"+data.preset.temperature+":"+data.prompt.stop)
    }
    @Test fun lostPermissionFileShouldNotBeOverwritten()=runBlocking {
        val f=fresh()
        val dir=f.dataStore.layout.root.resolve("plugins/_state")
        val original="{broken-json"
        Files.write(dir.resolve("permissions.json"),original.toByteArray())
        val next=createFullFixture(f.root)
        runCatching { next.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(next.manager)) }
        assertTrue("original lost", Files.list(dir).use { paths -> paths.anyMatch { Files.isRegularFile(it) && String(Files.readAllBytes(it))==original } })
    }
    @Test fun officialRevokeSurvives()=runBlocking {
        val f=fresh()
        f.manager.hub.permissionStore.revoke("tellev.chat-engine",PluginPermission.CHAT_READ)
        val next=createFullFixture(f.root)
        next.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(next.manager))
        assertFalse(next.manager.hub.permissionStore.isGranted("tellev.chat-engine",PluginPermission.CHAT_READ))
    }
    @Test fun timeoutReportedAsPluginTimeout()=runBlocking {
        val f=fresh()
        f.manager.hub.provideService("tellev.shell","demo.sleep"){_,_->delay(1000);buildJsonObject{}}
        val err=runCatching { f.manager.hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER,"demo.sleep",timeoutMs=50) }.exceptionOrNull()
        assertEquals("PluginTimeoutException",err?.javaClass?.simpleName)
    }
    @Test fun rolePreservedOnUnchangedWireMessage() {
        val original=listOf(PromptMessage(role=MessageRole.Character, content="hi", name="Joe"))
        val data=PluginAwarePromptEngine.serializePromptMessages(original,true)
        assertEquals(MessageRole.Character,PluginAwarePromptEngine.parsePromptMessages(data,original).single().role)
    }

    @Test fun uiRouteInputsChangeOnRevoke()=runBlocking {
        val f=fresh()
        val m=f.manager
        val h=m.hub
        val pkg=m.installDirectory(examplesDir().resolve("community-vn-chat-ui"), autoEnable=false)
        val id=pkg.manifest.id
        h.permissionStore.grantAll(id,pkg.manifest.permissions)
        m.setPluginEnabled(id,true)
        h.profileStore.setGlobalConnection("chat.ui",id)
        val before=h.servicesSnapshot.value to h.profileStore.state.value
        assertEquals(id,m.activeChatUiPluginId())
        h.permissionStore.revoke(id,PluginPermission.SERVICE_REPLACE)
        assertEquals("tellev.chat-ui",m.activeChatUiPluginId())
        val after=h.servicesSnapshot.value to h.profileStore.state.value
        assertTrue("both remember keys unchanged after provider changed",before!=after)
    }
    @Test fun selectedProviderAfterClearingOverride()=runBlocking {
        val f=fresh()
        f.manager.hub.profileStore.setGlobalConnection(key,"tellev.provider.deepseek")
        f.manager.hub.profileStore.setGlobalConnection(key,null)
        runChat(f,"gemini")
        assertEquals(listOf("gemini"),recorded.map{it.first})
    }
    @Test fun consumerOverrideBeatsGlobal()=runBlocking {
        val f=fresh()
        f.manager.hub.profileStore.setGlobalConnection(key,"tellev.provider.deepseek")
        f.manager.hub.profileStore.setConsumerConnection("tellev.chat-engine",key,"tellev.provider.gemini")
        runChat(f,"deepseek")
        assertEquals(listOf("gemini"),recorded.map{it.first})
    }
    @Test fun disabledWechatStillDisabledAfterRestart()=runBlocking {
        val f=fresh()
        f.manager.setPluginEnabled("tellev.wechat",false)
        assertFalse(f.wechatPluginActive.get())
        val next=createFullFixture(f.root,AtomicBoolean(true))
        next.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(next.manager))
        assertFalse("profile unexpectedly enabled", "tellev.wechat" in next.manager.hub.profileStore.activeProfile().enabledPlugins)
        assertFalse("disabled profile but runtime flag still on",next.wechatPluginActive.get())
    }
}
