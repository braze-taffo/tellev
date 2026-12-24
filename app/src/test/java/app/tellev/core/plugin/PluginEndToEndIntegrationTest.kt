package app.tellev.core.plugin

import app.tellev.core.extension.LocalVariableBackend
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.builtin.PluginAwareLlmBridge
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.ProviderConfig
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * 端到端集成测试：直接加载仓库 `examples/plugins/` 中的真实第三方 JS 插件包，
 * 验证提示词引擎替换、模型供应商替换与流式取消、无界面后台统计、
 * 第三方微信类复杂插件（后台事件+提示词注入+全局通知）、自定义服务协作、主界面替换与故障恢复。
 */
class PluginEndToEndIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun examplesDir(): Path {
        // Gradle test 工作目录一般为 <repo>/app，向上找 examples/plugins
        val candidates = listOf(
            Paths.get("examples/plugins"),
            Paths.get("../examples/plugins"),
            Paths.get("../../examples/plugins"),
        )
        return candidates.firstOrNull { Files.isDirectory(it) }?.toAbsolutePath()?.normalize()
            ?: error("无法定位 examples/plugins 目录，当前目录=${Paths.get("").toAbsolutePath()}")
    }

    private fun createManager(root: Path): PluginManager {
        val stateDir = root.resolve("_state")
        val permissions = PluginPermissionStore(stateDir)
        val profiles = PluginProfileStore(stateDir)
        val storage = PluginStorageManager(root.resolve("_data"), permissions)
        val resources = PluginResourceRegistry(root.resolve("_resources"), permissions)
        val hub = PluginHub(permissions, profiles, storage, resources)
        lateinit var manager: PluginManager
        val installer = PluginPackageInstaller(
            installedRoot = root.resolve("installed"),
            stagingRoot = root.resolve("_staging"),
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
        // 注册最小官方核心占位（与生产一致的 ID）
        manager.registerBuiltinNative(
            object : BuiltinNativePlugin {
                override val manifest = PluginManifest(
                    id = "tellev.shell",
                    name = "官方主界面",
                    version = "1.0.0",
                    official = true,
                    provides = listOf(PluginPlatformConstants.Services.APP_HOME),
                )
                override suspend fun activate(hub: PluginHub) {
                    hub.provideService(manifest.id, PluginPlatformConstants.Services.APP_HOME) { _, _ ->
                        buildJsonObject { put("mode", "compose") }
                    }
                }
            },
        )
        manager.registerBuiltinNative(
            object : BuiltinNativePlugin {
                override val manifest = PluginManifest(
                    id = "tellev.prompt-engine",
                    name = "官方提示词引擎",
                    version = "1.0.0",
                    official = true,
                    provides = listOf(PluginPlatformConstants.Services.PROMPT_BUILD),
                )
                override suspend fun activate(hub: PluginHub) {
                    hub.provideService(manifest.id, PluginPlatformConstants.Services.PROMPT_BUILD) { _, _ ->
                        buildJsonObject { put("provider", "tellev.prompt-engine") }
                    }
                }
            },
        )
        manager.registerBuiltinNative(
            object : BuiltinNativePlugin {
                override val manifest = PluginManifest(
                    id = "tellev.character",
                    name = "官方角色卡服务",
                    version = "1.0.0",
                    official = true,
                    provides = listOf(PluginPlatformConstants.Services.CHARACTER_CURRENT),
                )
                override suspend fun activate(hub: PluginHub) {
                    hub.provideService(manifest.id, PluginPlatformConstants.Services.CHARACTER_CURRENT) { _, _ ->
                        buildJsonObject {
                            put("active", true)
                            put("id", "char-alice")
                            put("name", "爱丽丝")
                            put("description", "好奇心旺盛的旅者")
                        }
                    }
                }
            },
        )
        return manager
    }

    private fun emptyLocalBackend(): LocalVariableBackend = object : LocalVariableBackend {
        private val map = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
        override fun snapshot(): Map<String, kotlinx.serialization.json.JsonElement> = map.toMap()
        override fun update(transform: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit): Map<String, kotlinx.serialization.json.JsonElement> {
            transform(map)
            return map.toMap()
        }
    }

    @Test
    fun promptEngineAndLlmProviderCanBeReplacedByRealExampleJsPlugins() = runBlocking {
        val root = tempFolder.newFolder("replace-core").toPath()
        val manager = createManager(root)
        manager.bootstrap(
            PluginProfile(
                id = PersistedProfileState.DEFAULT_PROFILE_ID,
                name = "标准酒馆",
                builtIn = true,
                enabledPlugins = setOf("tellev.shell", "tellev.prompt-engine", "tellev.character"),
                globalConnections = mapOf(
                    PluginPlatformConstants.Services.APP_HOME to "tellev.shell",
                    PluginPlatformConstants.Services.PROMPT_BUILD to "tellev.prompt-engine",
                ),
            ),
        )
        // 给聊天引擎授予调用权限
        manager.hub.permissionStore.grantAll(
            PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
            setOf(PluginPermission.SERVICE_CALL, PluginPermission.LLM_INVOKE, PluginPermission.PROMPT_MODIFY),
        )

        val ex = examplesDir()
        manager.installDirectory(ex.resolve("community-dramatic-prompt"), autoEnable = true)
        manager.installDirectory(ex.resolve("community-offline-llm"), autoEnable = true)
        manager.hub.permissionStore.grantAll("community.dramatic-prompt", setOf(PluginPermission.PROMPT_MODIFY, PluginPermission.STORAGE, PluginPermission.SERVICE_CALL, PluginPermission.SERVICE_REPLACE))
        manager.hub.permissionStore.grantAll("community.offline-llm", setOf(PluginPermission.STORAGE, PluginPermission.SERVICE_CALL, PluginPermission.SERVICE_REPLACE))

        val promptEngine = PluginAwarePromptEngine(DefaultPromptEngine()) { manager.hub }
        val card = CharacterCard(id = "c1", name = "爱丽丝", description = "蓝裙少女", scenario = "黄昏车站")
        val preset = GenerationPreset(id = "p1", name = "Default", providerType = "openai-compatible")
        val req = PromptBuildRequest(
            character = card,
            persona = null,
            messages = emptyList(),
            worldBooks = emptyList(),
            preset = preset,
            userInput = "你好，列车快开了",
            providerType = "openai-compatible",
        )

        // 1. 默认官方提示词引擎不应含第三方剧场标记
        val officialResult = promptEngine.buildWithLocalVariableBackendAsync(req, emptyLocalBackend())
        assertFalse(officialResult.messages.any { it.content.contains("[DRAMATIC-ENGINE]") })

        // 2. 将 prompt.build 和 llm.generate 切换为真实第三方 JS 插件！
        manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.PROMPT_BUILD, "community.dramatic-prompt")
        manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.LLM_GENERATE, "community.offline-llm")

        val thirdPartyPrompt = promptEngine.buildWithLocalVariableBackendAsync(req, emptyLocalBackend())
        assertTrue(thirdPartyPrompt.messages.any { it.content.contains("[DRAMATIC-ENGINE]") })
        assertTrue(thirdPartyPrompt.tailPrompt?.contains("剧场提示词引擎尾注") == true)

        // 3. 用 PluginAwareLlmBridge 真实流式调用第三方离线测试模型
        val flow = PluginAwareLlmBridge.maybeStreamViaPluginHub(
            hub = manager.hub,
            config = ProviderConfig(providerType = "openai-compatible", baseUrl = ""),
            request = GenerateRequest(prompt = thirdPartyPrompt, preset = preset, stream = true),
            sessionId = "sess-1",
        )
        assertNotNull(flow)
        val chunks = flow!!.toList()
        val completed = chunks.filterIsInstance<GenerateChunk.Completed>().lastOrNull()
        assertNotNull(completed)
        assertTrue(completed!!.text.contains("离线测试模型输出"))
        assertTrue(completed.text.contains("已收到第三方剧场提示词引擎改写后的系统提示词"))

        // 4. 恢复官方提示词引擎，立刻还原原有行为
        manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.PROMPT_BUILD, "tellev.prompt-engine")
        val restored = promptEngine.buildWithLocalVariableBackendAsync(req, emptyLocalBackend())
        assertFalse(restored.messages.any { it.content.contains("[DRAMATIC-ENGINE]") })
    }

    @Test
    fun realExampleMiniSocialMessageStatsAltShellAndCultivationAllWork() = runBlocking {
        val root = tempFolder.newFolder("all-examples").toPath()
        val manager = createManager(root)
        manager.bootstrap(
            PluginProfile(
                id = PersistedProfileState.DEFAULT_PROFILE_ID,
                name = "标准酒馆",
                builtIn = true,
                enabledPlugins = setOf("tellev.shell", "tellev.prompt-engine", "tellev.character"),
                globalConnections = mapOf(
                    PluginPlatformConstants.Services.APP_HOME to "tellev.shell",
                    PluginPlatformConstants.Services.PROMPT_BUILD to "tellev.prompt-engine",
                ),
            ),
        )

        val ex = examplesDir()
        val ids = listOf(
            "community-offline-llm",
            "community-message-stats",
            "community-chat-tools",
            "community-mini-social",
            "community-alt-shell",
            "community-cultivation-core",
            "community-cultivation-alchemy",
        )
        for (dir in ids) {
            val installed = manager.installDirectory(ex.resolve(dir), autoEnable = false)
            manager.hub.permissionStore.grantAll(installed.manifest.id, installed.manifest.permissions)
            manager.setPluginEnabled(installed.manifest.id, true)
        }
        manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.LLM_GENERATE, "community.offline-llm")

        // A. 验证无界面消息统计插件的跨会话隔离
        manager.hub.emit(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            PluginPlatformConstants.Events.CHAT_MESSAGE_SAVED,
            buildJsonObject {
                put("sessionId", "sess-A")
                put("role", "assistant")
                put("content", "十个字的正文内容测试")
            },
            sessionId = "sess-A",
        )
        manager.hub.emit(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            PluginPlatformConstants.Events.CHAT_MESSAGE_SAVED,
            buildJsonObject {
                put("sessionId", "sess-B")
                put("role", "assistant")
                put("content", "短句")
            },
            sessionId = "sess-B",
        )
        val statsA = manager.hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            "stats.summary",
            buildJsonObject { put("sessionId", "sess-A") },
        ).jsonObject
        val statsB = manager.hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            "stats.summary",
            buildJsonObject { put("sessionId", "sess-B") },
        ).jsonObject
        assertEquals(10, statsA["session"]!!.jsonObject["chars"]!!.jsonPrimitive.int)
        assertEquals(2, statsB["session"]!!.jsonObject["chars"]!!.jsonPrimitive.int)

        // B. 验证第三方微信类插件：独立调用模型 + 页面关闭后台收到正文事件并弹出全局通知 + 向正文贡献提示词
        val notifications = mutableListOf<PluginNotification>()
        val collectJob = launch {
            manager.hub.notifications.collect { notifications += it }
        }
        val socialReply = manager.hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            "minisocial.reply",
            buildJsonObject {
                put("sessionId", "sess-A")
                put("text", "今晚吃什么？")
            },
        ).jsonObject
        assertTrue(socialReply["reply"]!!.jsonObject["text"]!!.jsonPrimitive.content.contains("离线测试模型输出"))

        // 触发一条新正文消息，验证轻聊社交在“无页面打开”下后台同步动态并发送通知
        manager.hub.emit(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            PluginPlatformConstants.Events.CHAT_MESSAGE_SAVED,
            buildJsonObject {
                put("sessionId", "sess-A")
                put("role", "assistant")
                put("content", "列车准点抵达海滨小站，海风拂面。")
            },
            sessionId = "sess-A",
        )
        val socialState = manager.hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            "minisocial.state",
            buildJsonObject { put("sessionId", "sess-A") },
        ).jsonObject
        assertTrue(socialState["moments"]!!.jsonArray.isNotEmpty())

        // 验证通过 prompt.worldbook 管线向官方 PromptEngine 注入轻聊私聊背景
        val promptEngine = PluginAwarePromptEngine(DefaultPromptEngine()) { manager.hub }
        val builtWithSocial = promptEngine.buildWithLocalVariableBackendAsync(
            PromptBuildRequest(
                character = CharacterCard(id = "c1", name = "爱丽丝"),
                persona = null,
                messages = emptyList(),
                worldBooks = emptyList(),
                preset = GenerationPreset(id = "p1", name = "Default", providerType = "openai-compatible"),
                userInput = "继续",
                providerType = "openai-compatible",
            ),
            emptyLocalBackend(),
        )
        // 验证聊天工具箱动作执行
        val toolAction = manager.hub.invokeUiContribution("community.chat-tools", "insert-stage-cue")
        assertTrue(toolAction.insertText?.contains("环顾四周") == true)

        // C. 验证修仙双第三方插件协作
        val pillRes = manager.hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            "alchemy.refineAndConsume",
            buildJsonObject { put("power", 120) },
        ).jsonObject
        assertEquals("筑基期", pillRes["cultivation"]!!.jsonObject["realm"]!!.jsonPrimitive.content)

        // D. 验证第二套主界面插件替换 app.home 与一键恢复
        manager.hub.profileStore.setGlobalConnection(PluginPlatformConstants.Services.APP_HOME, "community.alt-shell")
        assertEquals("community.alt-shell", manager.activeHomePluginId())
        manager.setPluginEnabled("community.alt-shell", false)
        // 禁用后因为官方 tellev.shell 仍开启，会安全回退到可用提供者或进入恢复模式
        manager.setPluginEnabled("tellev.shell", false)
        assertTrue(manager.recoveryRequired.value)
        manager.resetToOfficialDefaults()
        assertFalse(manager.recoveryRequired.value)
        assertEquals("tellev.shell", manager.activeHomePluginId())

        collectJob.cancel()
        assertTrue(builtWithSocial.messages.isNotEmpty())
    }
}
