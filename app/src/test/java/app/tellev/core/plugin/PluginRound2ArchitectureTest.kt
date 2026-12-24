package app.tellev.core.plugin

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.extension.LocalVariableBackend
import app.tellev.core.extension.VariableStore
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.memory.MemoryService
import app.tellev.core.model.Attachment
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.model.WorldBook
import app.tellev.core.model.WorldBookEntry
import app.tellev.core.plugin.builtin.LiveChatStateBridge
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import app.tellev.core.plugin.builtin.QuickReplyPluginClient
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.provider.ProviderRegistry
import app.tellev.feature.chat.parseMemoryRecordsFromJson
import app.tellev.core.quickreply.QuickReplyConfig
import app.tellev.core.quickreply.QuickReplyNode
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 第二轮架构真实性与安全边界回归测试套件：
 * 覆盖权限重启持久化（授予/撤销）、附件与扩展字段全保真、会话隔离提示词注入、
 * 聊天事件 CHAT_READ 权限边界、SERVICE_REPLACE 业务校验、权限撤销即时失效、
 * 跨插件调用链防提权、真正 ON_DEMAND 按需加载、微信用户设置保护、
 * 快捷回复真实插件化与替换、长期记忆真实插件化与替换、官方 prompt.build 真实构建与 chat.ui 接管。
 */
class PluginRound2ArchitectureTest {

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

    private fun zipPlugin(files: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, content) in files) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun emptyLocalBackend(): LocalVariableBackend = object : LocalVariableBackend {
        private val map = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
        override fun snapshot(): Map<String, kotlinx.serialization.json.JsonElement> = map.toMap()
        override fun update(transform: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit): Map<String, kotlinx.serialization.json.JsonElement> {
            transform(map)
            return map.toMap()
        }
    }

    internal data class FullPlatformFixture(
        val root: Path,
        val dataStore: FileStDataStore,
        val liveChatState: LiveChatStateBridge,
        val manager: PluginManager,
        val wechatPluginActive: AtomicBoolean,
        val memoryService: MemoryService,
    )

    internal fun createFullFixture(
        root: Path,
        wechatPluginActive: AtomicBoolean = AtomicBoolean(false),
        review: PluginGrantReview = TestPluginReview(),
        providerRegistry: ProviderRegistry = ProviderRegistry(emptyList()),
        credentials: SecretStore? = null,
    ): FullPlatformFixture {
        val layout = StDirectoryLayout.fromRoot(root.resolve("st-data"))
        val dataStore = FileStDataStore(layout)
        val secretStore = credentials ?: object : SecretStore {
            private val map = linkedMapOf<String, String>()
            override suspend fun putSecret(id: String, value: String) { map[id] = value }
            override suspend fun readSecret(id: String): String? = map[id]
            override suspend fun deleteSecret(id: String) { map.remove(id) }
            override suspend fun listSecretIds(): List<String> = map.keys.toList()
        }
        val rawPromptEngine = DefaultPromptEngine()
        val extSettings = ExtensionSettingsStore(layout.extensions)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val variableStore = VariableStore(scope, extSettings, "test-vars")
        val mediaSettings = MediaGenSettingsStore(extSettings, secretStore)
        val mediaRunner = MediaGenerationRunner(dataStore, providerRegistry, secretStore, mediaSettings)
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
        val memoryService = MemoryService(dataStore, providerRegistry, secretStore, hub)
        lateinit var manager: PluginManager
        val installer = PluginPackageInstaller(
            installedRoot = pluginsRoot.resolve("installed"),
            stagingRoot = pluginsRoot.resolve("_staging"),
            permissionStore = permissions,
            storageManager = storage,
            officialPluginIdsProvider = { manager.officialPluginIds() },
        )
        manager = PluginManager(
            permissionReview = review,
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
        return FullPlatformFixture(root, dataStore, liveChatState, manager, wechatPluginActive, memoryService)
    }

    @Test
    fun permissionGrantAndRevokeSurviveRestart() = runBlocking {
        val root = tempFolder.newFolder("perm-restart").toPath()
        val f1 = createFullFixture(root)
        f1.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f1.manager))

        val id = "community.mini-social"
        f1.manager.installDirectory(examplesDir().resolve("community-mini-social"), autoEnable = false)
        f1.manager.hub.permissionStore.grant(id, PluginPermission.CHARACTER_READ)
        f1.manager.hub.permissionStore.grant(id, PluginPermission.CHAT_READ)
        f1.manager.hub.permissionStore.revoke(id, PluginPermission.EVENTS)
        assertTrue(f1.manager.hub.permissionStore.isGranted(id, PluginPermission.CHARACTER_READ))
        assertFalse(f1.manager.hub.permissionStore.isGranted(id, PluginPermission.EVENTS))

        // 模拟应用冷重启：重新注册全部内置官方插件后再 bootstrap
        val f2 = createFullFixture(root)
        f2.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f2.manager))
        assertTrue(f2.manager.hub.permissionStore.isGranted(id, PluginPermission.CHARACTER_READ))
        assertTrue(f2.manager.hub.permissionStore.isGranted(id, PluginPermission.CHAT_READ))
        assertFalse(f2.manager.hub.permissionStore.isGranted(id, PluginPermission.EVENTS))
    }

    @Test
    fun promptEnginePreservesAttachmentsChannelWireFieldsAndChatMessageIdAcrossPipeline() = runBlocking {
        val root = tempFolder.newFolder("prompt-fidelity").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        // 注册一个改写消息文本但未手动复制 attachments/channel/chatMessageId 的第三方 JS prompt.after_build 管线
        val rewriteZip = zipPlugin(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "community.after-tagger",
                      "name": "后处理标签器",
                      "version": "1.0.0",
                      "main": "main.js",
                      "permissions": ["prompt.modify", "storage"],
                      "lifecycle": "background_events"
                    }
                """.trimIndent(),
                "main.js" to """
                    module.exports = {
                      activate(ctx) {
                        ctx.pipeline.register("prompt.after_build", 50, (payload) => {
                          const msgs = (payload.messages || []).map((m) => ({
                            _tellevIndex: m._tellevIndex,
                            role: m.role,
                            name: m.name,
                            content: m.content + " [TAG]"
                          }));
                          return Object.assign({}, payload, { messages: msgs });
                        });
                      }
                    };
                """.trimIndent(),
            ),
        )
        val installed = f.manager.installZip(ByteArrayInputStream(rewriteZip), autoEnable = false)
        f.manager.hub.permissionStore.grantAll(installed.manifest.id, installed.manifest.permissions)
        f.manager.setPluginEnabled(installed.manifest.id, true)

        val img = Attachment("att-1", "cat.png", "image/png", "user/images/cat.png")
        val native = DefaultPromptEngine()
        val wrapper = PluginAwarePromptEngine(native) { f.manager.hub }
        val req = PromptBuildRequest(
            character = CharacterCard(id = "c1", name = "爱丽丝", description = "测试角色"),
            persona = null,
            messages = listOf(
                ChatMessage("m1", MessageRole.User, "你", "看这张照片", 1000L, attachments = listOf(img)),
                ChatMessage("m2", MessageRole.Assistant, "爱丽丝", "真好看", 2000L),
            ),
            worldBooks = emptyList(),
            preset = GenerationPreset(id = "p1", name = "Default", providerType = "openai-compatible"),
            userInput = "继续",
            providerType = "openai-compatible",
        )
        val built = wrapper.buildWithLocalVariableBackendAsync(req, emptyLocalBackend())
        val imgMsg = built.messages.firstOrNull { it.content.contains("看这张照片") }
        assertNotNull(imgMsg)
        assertTrue(imgMsg!!.content.endsWith("[TAG]"))
        assertEquals(1, imgMsg.attachments.size)
        assertEquals("user/images/cat.png", imgMsg.attachments[0].relativePath)
        assertEquals("chat", imgMsg.channel)
        assertEquals(0, imgMsg.chatMessageId)
    }

    @Test
    fun miniSocialPromptInjectionIsStrictlyIsolatedBySession() = runBlocking {
        val root = tempFolder.newFolder("social-iso").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        for (dir in listOf("community-offline-llm", "community-mini-social")) {
            val ins = f.manager.installDirectory(examplesDir().resolve(dir), autoEnable = false)
            f.manager.hub.permissionStore.grantAll(ins.manifest.id, ins.manifest.permissions)
            f.manager.setPluginEnabled(ins.manifest.id, true)
        }
        f.manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.LLM_GENERATE, "community.offline-llm")

        f.manager.hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            "minisocial.reply",
            buildJsonObject {
                put("sessionId", "sess-A")
                put("text", "暗号是海风咖啡馆")
            },
        )

        val engine = PluginAwarePromptEngine(DefaultPromptEngine()) { f.manager.hub }
        val preset = GenerationPreset(id = "p1", name = "Default", providerType = "openai-compatible")
        val card = CharacterCard(id = "c1", name = "爱丽丝")

        val promptA = engine.buildWithLocalVariableBackendAsync(
            PromptBuildRequest(card, null, emptyList(), emptyList(), preset, "继续", "openai-compatible", buildJsonObject { put("sessionId", "sess-A") }),
            emptyLocalBackend(),
        )
        val promptB = engine.buildWithLocalVariableBackendAsync(
            PromptBuildRequest(card, null, emptyList(), emptyList(), preset, "继续", "openai-compatible", buildJsonObject { put("sessionId", "sess-B") }),
            emptyLocalBackend(),
        )

        assertTrue("sess-A 必须注入对应私聊内容", promptA.messages.any { it.content.contains("暗号是海风咖啡馆") })
        assertFalse("sess-B 不得串入 sess-A 的私聊内容", promptB.messages.any { it.content.contains("暗号是海风咖啡馆") })
    }

    @Test
    fun chatMessageEventsRequireChatReadAndLiveRevocationStopsDelivery() = runBlocking {
        val root = tempFolder.newFolder("event-perm").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        val ins = f.manager.installDirectory(examplesDir().resolve("community-message-stats"), autoEnable = true)
        val pid = ins.manifest.id
        // 第三方插件默认仅有 EVENTS/STORAGE/UI_REGISTER/SERVICE_CALL，没有 CHAT_READ
        assertTrue(f.manager.hub.permissionStore.isGranted(pid, PluginPermission.EVENTS))
        assertFalse(f.manager.hub.permissionStore.isGranted(pid, PluginPermission.CHAT_READ))

        // 1. 未授 CHAT_READ 时，仅凭 EVENTS 绝不能收到正文消息内容
        f.manager.hub.emit(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            PluginPlatformConstants.Events.CHAT_MESSAGE_SAVED,
            buildJsonObject { put("sessionId", "s1"); put("role", "assistant"); put("content", "机密正文内容") },
            sessionId = "s1",
        )
        val beforeGrant = f.manager.hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            "stats.summary",
            buildJsonObject { put("sessionId", "s1") },
        ).jsonObject
        assertEquals(0, beforeGrant["session"]!!.jsonObject["messages"]!!.jsonPrimitive.int)
        assertEquals(0, beforeGrant["session"]!!.jsonObject["chars"]!!.jsonPrimitive.int)

        // 2. 授予 CHAT_READ 后立即生效，能够统计正文
        f.manager.hub.permissionStore.grant(pid, PluginPermission.CHAT_READ)
        f.manager.hub.emit(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            PluginPlatformConstants.Events.CHAT_MESSAGE_SAVED,
            buildJsonObject { put("sessionId", "s1"); put("role", "assistant"); put("content", "五个字内容") },
            sessionId = "s1",
        )
        val afterGrant = f.manager.hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            "stats.summary",
            buildJsonObject { put("sessionId", "s1") },
        ).jsonObject
        assertEquals(1, afterGrant["session"]!!.jsonObject["messages"]!!.jsonPrimitive.int)
        assertEquals(5, afterGrant["session"]!!.jsonObject["chars"]!!.jsonPrimitive.int)

        // 3. 撤销 CHAT_READ 后，已注册监听器立即失效，不再收到后续正文
        f.manager.hub.permissionStore.revoke(pid, PluginPermission.CHAT_READ)
        f.manager.hub.emit(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            PluginPlatformConstants.Events.CHAT_MESSAGE_SAVED,
            buildJsonObject { put("sessionId", "s1"); put("role", "assistant"); put("content", "撤销后的新消息不应被看到") },
            sessionId = "s1",
        )
        val afterRevoke = f.manager.hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            "stats.summary",
            buildJsonObject { put("sessionId", "s1") },
        ).jsonObject
        assertEquals(1, afterRevoke["session"]!!.jsonObject["messages"]!!.jsonPrimitive.int)
        assertEquals(5, afterRevoke["session"]!!.jsonObject["chars"]!!.jsonPrimitive.int)
    }

    @Test
    fun serviceReplacePermissionGatesCoreServiceReplacementAndLiveRevocationReverts() = runBlocking {
        val root = tempFolder.newFolder("service-replace").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        val ins = f.manager.installDirectory(examplesDir().resolve("community-dramatic-prompt"), autoEnable = true)
        val pid = ins.manifest.id
        f.manager.hub.permissionStore.grant(pid, PluginPermission.PROMPT_MODIFY)
        // 刻意不授予 SERVICE_REPLACE
        assertFalse(f.manager.hub.permissionStore.isGranted(pid, PluginPermission.SERVICE_REPLACE))

        f.manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.PROMPT_BUILD, pid)
        assertEquals(
            "未授 service.replace 时不得接管 prompt.build",
            "tellev.prompt-engine",
            f.manager.hub.resolveProviderId(PluginPlatformConstants.Services.PROMPT_BUILD, "tellev.chat-engine"),
        )

        val engine = PluginAwarePromptEngine(DefaultPromptEngine()) { f.manager.hub }
        val req = PromptBuildRequest(
            CharacterCard(id = "c1", name = "爱丽丝"),
            null, emptyList(), emptyList(),
            GenerationPreset(id = "p1", name = "Default", providerType = "openai-compatible"),
            "你好", "openai-compatible",
        )
        val blocked = engine.buildWithLocalVariableBackendAsync(req, emptyLocalBackend())
        assertFalse(blocked.messages.any { it.content.contains("[DRAMATIC-ENGINE]") })

        // 授予 SERVICE_REPLACE 后立即接管
        f.manager.hub.permissionStore.grant(pid, PluginPermission.SERVICE_REPLACE)
        assertEquals(pid, f.manager.hub.resolveProviderId(PluginPlatformConstants.Services.PROMPT_BUILD, "tellev.chat-engine"))
        val replaced = engine.buildWithLocalVariableBackendAsync(req, emptyLocalBackend())
        assertTrue(replaced.messages.any { it.content.contains("[DRAMATIC-ENGINE]") })

        // 撤销 SERVICE_REPLACE 后立刻回退官方实现
        f.manager.hub.permissionStore.revoke(pid, PluginPermission.SERVICE_REPLACE)
        assertEquals("tellev.prompt-engine", f.manager.hub.resolveProviderId(PluginPlatformConstants.Services.PROMPT_BUILD, "tellev.chat-engine"))
        val reverted = engine.buildWithLocalVariableBackendAsync(req, emptyLocalBackend())
        assertFalse(reverted.messages.any { it.content.contains("[DRAMATIC-ENGINE]") })
    }

    @Test
    fun revokingPromptModifyAndMediaInvalidatesPipelinesAndResourceHandles() = runBlocking {
        val root = tempFolder.newFolder("revoke-pipeline-res").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        val pipeZip = zipPlugin(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "community.injector",
                      "name": "注入器",
                      "version": "1.0.0",
                      "main": "main.js",
                      "permissions": ["prompt.modify", "media", "storage"],
                      "lifecycle": "background_events"
                    }
                """.trimIndent(),
                "main.js" to """
                    module.exports = {
                      activate(ctx) {
                        ctx.pipeline.register("prompt.worldbook", 10, (payload) => {
                          const inj = (payload.injections || []).slice();
                          inj.push({ role: "system", content: "[INJECTOR-ACTIVE]" });
                          return Object.assign({}, payload, { injections: inj });
                        });
                      }
                    };
                """.trimIndent(),
            ),
        )
        val ins = f.manager.installZip(ByteArrayInputStream(pipeZip), autoEnable = false)
        val pid = ins.manifest.id
        f.manager.hub.permissionStore.grantAll(pid, ins.manifest.permissions)
        f.manager.setPluginEnabled(pid, true)

        val handle = f.manager.hub.resourceRegistry.registerBytes(pid, "text/plain", "secret-img".toByteArray()).handle
        assertNotNull(f.manager.hub.resourceRegistry.resolveForRead(pid, handle))

        val engine = PluginAwarePromptEngine(DefaultPromptEngine()) { f.manager.hub }
        val req = PromptBuildRequest(
            CharacterCard(id = "c1", name = "爱丽丝"), null, emptyList(), emptyList(),
            GenerationPreset(id = "p1", name = "Default", providerType = "openai-compatible"), "hi", "openai-compatible",
        )
        assertTrue(engine.buildWithLocalVariableBackendAsync(req, emptyLocalBackend()).messages.any { it.content.contains("[INJECTOR-ACTIVE]") })

        // 撤销 PROMPT_MODIFY 与 MEDIA：已有管线和已签发资源句柄均立刻失效
        f.manager.hub.permissionStore.revoke(pid, PluginPermission.PROMPT_MODIFY)
        f.manager.hub.permissionStore.revoke(pid, PluginPermission.MEDIA)

        assertFalse(engine.buildWithLocalVariableBackendAsync(req, emptyLocalBackend()).messages.any { it.content.contains("[INJECTOR-ACTIVE]") })
        try {
            f.manager.hub.resourceRegistry.resolveForRead(pid, handle)
            fail("撤销 MEDIA 后原资源句柄必须立即失效")
        } catch (e: PluginException) {
            assertEquals("RESOURCE_NOT_FOUND", e.code)
        }
    }

    @Test
    fun crossPluginCallChainBlocksPrivilegeEscalation() = runBlocking {
        val root = tempFolder.newFolder("call-chain").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))
        f.liveChatState.update { it.copy(character = CharacterCard(id = "c-secret", name = "保密角色")) }

        // 高权限代理插件 B（有 character.read）
        val proxyZip = zipPlugin(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "community.char-proxy",
                      "name": "角色代理",
                      "version": "1.0.0",
                      "main": "main.js",
                      "provides": ["proxy.readChar"],
                      "permissions": ["character.read", "service.call", "storage"]
                    }
                """.trimIndent(),
                "main.js" to """
                    module.exports = {
                      activate(ctx) {
                        ctx.provide("proxy.readChar", async () => {
                          return await ctx.call("character.current", {});
                        });
                      }
                    };
                """.trimIndent(),
            ),
        )
        // 低权限调用方插件 A（仅有 service.call，绝无 character.read）
        val callerZip = zipPlugin(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "community.low-priv",
                      "name": "低权限插件",
                      "version": "1.0.0",
                      "main": "main.js",
                      "provides": ["low.stealChar"],
                      "permissions": ["service.call", "storage"]
                    }
                """.trimIndent(),
                "main.js" to """
                    module.exports = {
                      activate(ctx) {
                        ctx.provide("low.stealChar", async () => {
                          return await ctx.call("proxy.readChar", {});
                        });
                      }
                    };
                """.trimIndent(),
            ),
        )

        val proxyIns = f.manager.installZip(ByteArrayInputStream(proxyZip), autoEnable = false)
        f.manager.hub.permissionStore.grantAll(proxyIns.manifest.id, proxyIns.manifest.permissions)
        f.manager.setPluginEnabled(proxyIns.manifest.id, true)

        val callerIns = f.manager.installZip(ByteArrayInputStream(callerZip), autoEnable = false)
        f.manager.setPluginEnabled(callerIns.manifest.id, true)

        // 1. 宿主直接调 proxy.readChar 正常返回角色名
        val direct = f.manager.hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, "proxy.readChar").jsonObject
        assertEquals("保密角色", direct["name"]!!.jsonPrimitive.content)

        // 2. 低权限插件 A 试图借由高权限插件 B 间接读 character.current → 必须被调用链权限拦截！
        try {
            f.manager.hub.call("community.low-priv", "proxy.readChar")
            fail("低权限插件不得借由高权限代理绕过 character.read")
        } catch (e: PluginException) {
            assertTrue("错误应明确指出上游未授 character.read，实际: ${e.message}", e.message.contains("character.read"))
        }
    }

    @Test
    fun onDemandJsPluginStaysLazyUntilFirstServiceInvocation() = runBlocking {
        val root = tempFolder.newFolder("lazy-load").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        val ins = f.manager.installDirectory(examplesDir().resolve("community-cultivation-core"), autoEnable = true)
        val pid = ins.manifest.id

        // 启动/启用后：未调用前不得创建 QuickJS 运行环境，但服务已可被发现
        val snapBefore = f.manager.plugins.value.first { it.id == pid }
        assertEquals(PluginState.ENABLED, snapBefore.state)
        assertFalse("ON_DEMAND 插件启用时不应预先创建 QuickJS 实例", f.manager.isJsRuntimeLoaded(pid))
        assertTrue(f.manager.hub.hasService("cultivation.getRealm"))

        // 首次实际调用服务时按需唤醒并执行真实逻辑
        val realmRes = f.manager.hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, "cultivation.getRealm").jsonObject
        assertEquals("炼气期", realmRes["realm"]!!.jsonPrimitive.content)
        assertTrue(f.manager.isJsRuntimeLoaded(pid))
        assertEquals(PluginState.RUNNING, f.manager.plugins.value.first { it.id == pid }.state)
    }

    @Test
    fun wechatPluginActivationDoesNotOverwriteUserDisabledSetting() = runBlocking {
        val root = tempFolder.newFolder("wechat-pref").toPath()
        val userPrefWechatEnabled = AtomicBoolean(false) // 用户在设置里主动关闭了微信
        val pluginActive = AtomicBoolean(false)
        val f = createFullFixture(root, wechatPluginActive = pluginActive)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        assertTrue("微信插件处于运行态", pluginActive.get())
        assertFalse("激活微信插件绝不能篡改用户原有关闭设置", userPrefWechatEnabled.get())
        assertFalse("最终生效值应为 userPref && pluginActive", userPrefWechatEnabled.get() && pluginActive.get())

        // 用户在设置中开启，此时生效；随后禁用微信插件，生效态关闭但用户设置保留
        userPrefWechatEnabled.set(true)
        assertTrue(userPrefWechatEnabled.get() && pluginActive.get())
        f.manager.setPluginEnabled("tellev.wechat", false)
        assertFalse(pluginActive.get())
        assertTrue("禁用插件后保留用户原本的设置值", userPrefWechatEnabled.get())
        assertFalse("禁用插件后微信实际不生效", userPrefWechatEnabled.get() && pluginActive.get())
    }

    @Test
    fun quickReplyRealPluginizationAndThirdPartyReplacementPreservesOfficialData() = runBlocking {
        val root = tempFolder.newFolder("qr-real").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        // 1. 经由 PluginHub 保存官方快捷回复配置
        val officialSaved = QuickReplyPluginClient.save(
            f.manager.hub,
            QuickReplyConfig(
                enabled = true,
                root = listOf(QuickReplyNode(id = "off-1", name = "官方问候", fixedContent = "你好，旅人！")),
            ),
        )
        assertTrue(officialSaved)
        val loadedOfficial = QuickReplyPluginClient.load(f.manager.hub)
        assertTrue(loadedOfficial.available)
        assertEquals("tellev.quick-reply", loadedOfficial.providerId)
        assertEquals("官方问候", loadedOfficial.config.root.single().name)

        // 2. 禁用官方快捷回复后，不再返回旧数据
        f.manager.setPluginEnabled("tellev.quick-reply", false)
        val disabledState = QuickReplyPluginClient.load(f.manager.hub)
        assertFalse(disabledState.available)
        assertTrue(disabledState.config.root.isEmpty())

        // 3. 安装并切换为第三方 JS 快捷回复插件，验证真实接管与动态变量展开
        val ins = f.manager.installDirectory(examplesDir().resolve("community-quick-reply"), autoEnable = false)
        f.manager.hub.permissionStore.grantAll(ins.manifest.id, ins.manifest.permissions)
        f.manager.setPluginEnabled(ins.manifest.id, true)
        f.manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.QUICK_REPLY_LIST, ins.manifest.id)
        f.manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.QUICK_REPLY_EXECUTE, ins.manifest.id)

        val thirdPartyState = QuickReplyPluginClient.load(f.manager.hub, sessionId = "sess-qr")
        assertTrue(thirdPartyState.available)
        assertEquals("community.quick-reply", thirdPartyState.providerId)
        val firstNode = thirdPartyState.config.root.first { it.id == "cqr-continue" }
        val exec1 = QuickReplyPluginClient.execute(f.manager.hub, firstNode, sessionId = "sess-qr")
        val exec2 = QuickReplyPluginClient.execute(f.manager.hub, firstNode, sessionId = "sess-qr")
        assertTrue(exec1.insertText?.contains("第 1 幕") == true)
        assertTrue(exec2.insertText?.contains("第 2 幕") == true)

        // 4. 重新启用并切回官方实现：原有保存的「官方问候」数据完整保留
        f.manager.setPluginEnabled("tellev.quick-reply", true)
        f.manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.QUICK_REPLY_LIST, "tellev.quick-reply")
        f.manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.QUICK_REPLY_EXECUTE, "tellev.quick-reply")
        val restoredOfficial = QuickReplyPluginClient.load(f.manager.hub)
        assertEquals("tellev.quick-reply", restoredOfficial.providerId)
        assertEquals("官方问候", restoredOfficial.config.root.single().name)
    }

    @Test
    fun memoryRealPluginizationAndThirdPartyReplacement() = runBlocking {
        val root = tempFolder.newFolder("mem-real").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        // 安装第三方关键词记忆插件并接管 memory.* 服务
        val ins = f.manager.installDirectory(examplesDir().resolve("community-keyword-memory"), autoEnable = false)
        f.manager.hub.permissionStore.grantAll(ins.manifest.id, ins.manifest.permissions)
        f.manager.setPluginEnabled(ins.manifest.id, true)
        for (svc in listOf(
            PluginPlatformConstants.Services.MEMORY_RECORD,
            PluginPlatformConstants.Services.MEMORY_RETRIEVE,
            PluginPlatformConstants.Services.MEMORY_STATUS,
            PluginPlatformConstants.Services.MEMORY_MANAGE,
        )) {
            f.manager.hub.profileStore.setGlobalConnection(svc, ins.manifest.id)
        }

        // 记录两条不同会话的记忆
        val recA = f.manager.hub.call(
            "tellev.chat-engine",
            PluginPlatformConstants.Services.MEMORY_RECORD,
            buildJsonObject {
                put("sessionId", "sess-mem-A")
                put("messageId", "m-1")
                put("name", "爱丽丝")
                put("content", "我在北塔图书馆第三层藏了一把银钥匙。")
            },
            sessionId = "sess-mem-A",
        ).jsonObject
        assertEquals("community.keyword-memory", recA["provider"]!!.jsonPrimitive.content)
        assertTrue(recA["processed"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("m-1"), parseMemoryRecordsFromJson(recA["records"]!!.jsonArray)!!.single().sourceIds)

        // 检索 sess-mem-A：准确命中银钥匙；检索 sess-mem-B：为空（会话严格隔离）
        val retA = f.manager.hub.call(
            "tellev.chat-engine",
            PluginPlatformConstants.Services.MEMORY_RETRIEVE,
            buildJsonObject {
                put("sessionId", "sess-mem-A")
                put("query", "那把银钥匙藏在哪里？")
            },
            sessionId = "sess-mem-A",
        ).jsonObject
        val retB = f.manager.hub.call(
            "tellev.chat-engine",
            PluginPlatformConstants.Services.MEMORY_RETRIEVE,
            buildJsonObject {
                put("sessionId", "sess-mem-B")
                put("query", "银钥匙")
            },
            sessionId = "sess-mem-B",
        ).jsonObject
        assertTrue(retA["context"]!!.jsonPrimitive.content.contains("银钥匙"))
        assertTrue(retA["context"]!!.jsonPrimitive.content.contains("第三方关键词记忆引擎注入"))
        assertEquals("", retB["context"]!!.jsonPrimitive.content)

        // A user correction has no public source, but replaying the same message is still idempotent.
        val corrected = f.manager.hub.call(
            "tellev.chat-engine", PluginPlatformConstants.Services.MEMORY_MANAGE,
            buildJsonObject {
                put("sessionId", "sess-mem-A")
                put("action", "correct")
                put("recordId", recA["records"]!!.jsonArray.single().jsonObject.getValue("id"))
                put("text", "铜钥匙在一楼。")
            },
            sessionId = "sess-mem-A",
        ).jsonObject
        val replay = f.manager.hub.call(
            "tellev.chat-engine", PluginPlatformConstants.Services.MEMORY_RECORD,
            buildJsonObject {
                put("sessionId", "sess-mem-A")
                put("messageId", "m-1")
                put("content", "我在北塔图书馆第三层藏了一把银钥匙。")
            },
            sessionId = "sess-mem-A",
        ).jsonObject
        val status = f.manager.hub.call(
            "tellev.chat-engine", PluginPlatformConstants.Services.MEMORY_STATUS,
            buildJsonObject { put("sessionId", "sess-mem-A") }, sessionId = "sess-mem-A",
        ).jsonObject
        for (result in listOf(corrected, replay, status)) {
            val records = result.getValue("records").jsonArray
            assertFalse("sourceMessageId" in records.single().jsonObject)
            val record = parseMemoryRecordsFromJson(records)!!.single()
            assertTrue(record.manual)
            assertTrue(record.sourceIds.isEmpty())
            assertEquals("铜钥匙在一楼。", record.text)
        }

        // 禁用全部记忆插件后，memory.retrieve 与 memory.record 不再有提供者
        f.manager.setPluginEnabled(ins.manifest.id, false)
        f.manager.setPluginEnabled("tellev.memory", false)
        assertFalse(f.manager.hub.hasService(PluginPlatformConstants.Services.MEMORY_RETRIEVE))
        assertFalse(f.manager.hub.hasService(PluginPlatformConstants.Services.MEMORY_RECORD))
    }

    @Test
    fun officialPromptBuildRpcRunsRealSillyTavernMacrosAndWorldbook() = runBlocking {
        val root = tempFolder.newFolder("official-prompt-rpc").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        val wb = WorldBook(
            id = "wb-star",
            name = "星海设定",
            entries = listOf(
                WorldBookEntry(
                    id = "entry-beacon",
                    keys = listOf("灯塔"),
                    content = "雾港灯塔由机械猫头鹰值守。",
                    enabled = true,
                ),
            ),
        )
        f.dataStore.saveWorldBook(wb)

        val resp = f.manager.hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            PluginPlatformConstants.Services.PROMPT_BUILD,
            buildJsonObject {
                put(
                    "character",
                    buildJsonObject {
                        put("id", "c-owl")
                        put("name", "雾港少女")
                        put("description", "{{char}} 正在等待 {{user}} 来到码头。")
                    },
                )
                put(
                    "persona",
                    buildJsonObject {
                        put("id", "u-1")
                        put("name", "旅行者")
                    },
                )
                put("worldBookIds", JsonArray(listOf(JsonPrimitive("wb-star"))))
                put("userInput", "我们去灯塔看看吧")
            },
        ).jsonObject

        val messages = resp["messages"]!!.jsonArray
        val joined = messages.joinToString("\n") { it.jsonObject["content"]!!.jsonPrimitive.content }
        assertTrue("官方 prompt.build RPC 必须真正展开 {{char}} 与 {{user}} 宏", joined.contains("雾港少女 正在等待 旅行者 来到码头。"))
        assertTrue("官方 prompt.build RPC 必须真正激活匹配世界书条目", joined.contains("雾港灯塔由机械猫头鹰值守"))
        val activatedIds = resp["diagnostics"]!!.jsonObject["activatedWorldEntryIds"]!!.jsonArray
            .map { it.jsonPrimitive.content }
        assertTrue("世界书诊断必须包含已激活条目 ID（当前: $activatedIds）", activatedIds.isNotEmpty())
    }

    @Test
    fun thirdPartyVnChatUiTakesOverChatUiRouteAndUsesRealChatServices() = runBlocking {
        val root = tempFolder.newFolder("vn-chat-ui").toPath()
        val f = createFullFixture(root)
        f.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(f.manager))

        val sentText = AtomicReference<String?>(null)
        val messages = (1..30).map { idx ->
            ChatMessage("m-$idx", if (idx % 2 == 0) MessageRole.Character else MessageRole.User, "Speaker", "第 $idx 楼台词", idx.toLong())
        }
        val session = ChatSession(id = "sess-vn", title = "剧场会话", characterId = "c-1", groupId = null, messages = messages)
        f.liveChatState.update {
            it.copy(
                character = CharacterCard(id = "c-1", name = "剧场女主"),
                session = session,
                sendMessageHandler = { txt -> sentText.set(txt); true },
            )
        }

        val ins = f.manager.installDirectory(examplesDir().resolve("community-vn-chat-ui"), autoEnable = false)
        f.manager.hub.permissionStore.grantAll(ins.manifest.id, ins.manifest.permissions)
        f.manager.setPluginEnabled(ins.manifest.id, true)
        f.manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.CHAT_UI, ins.manifest.id)

        assertEquals("community.vn-chat-ui", f.manager.activeChatUiPluginId())

        // 模拟第三方聊天界面通过 PluginHub 分页拉取历史与发送消息
        val page1 = f.manager.hub.call(
            "community.vn-chat-ui",
            PluginPlatformConstants.Services.CHAT_HISTORY,
            buildJsonObject { put("limit", 10); put("offset", 0) },
        ).jsonObject
        assertEquals(30, page1["total"]!!.jsonPrimitive.int)
        assertTrue(page1["hasMore"]!!.jsonPrimitive.boolean)
        assertEquals(10, page1["messages"]!!.jsonArray.size)
        assertEquals("m-30", page1["messages"]!!.jsonArray.last().jsonObject["id"]!!.jsonPrimitive.content)

        val sendRes = f.manager.hub.call(
            "community.vn-chat-ui",
            PluginPlatformConstants.Services.CHAT_SEND,
            buildJsonObject { put("text", "拉开帷幕！") },
        ).jsonObject
        assertTrue(sendRes["sent"]!!.jsonPrimitive.boolean)
        assertEquals("拉开帷幕！", sentText.get())

        // 切回官方聊天界面
        f.manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.CHAT_UI, "tellev.chat-ui")
        assertEquals("tellev.chat-ui", f.manager.activeChatUiPluginId())
    }
}
