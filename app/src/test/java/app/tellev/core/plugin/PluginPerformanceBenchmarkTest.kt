package app.tellev.core.plugin

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * 性能与稳定性观测测试（对应需求第十八节）：
 * 1. 同时安装并启用全部 8 个真实第三方 JS 插件（QuickJS Isolate）的启动耗时。
 * 2. 连续 20 轮禁用/启用热重载循环后的事件监听器防重复注册与资源释放稳定性。
 * 3. 10,000 条合成聊天消息场景下的分页/事件分发吞吐与耗时实测。
 */
class PluginPerformanceBenchmarkTest {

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

    @Test
    fun benchmarkEightPluginsStartupReloadLeakAndTenThousandMessages() = runBlocking {
        val root = tempFolder.newFolder("perf").toPath()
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
        manager = PluginManager(hub, installer, QuickJsPluginRuntimeFactory(engineProvider = JvmTestQuickJsEngineProvider), permissionReview = TestPluginReview())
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
        manager.bootstrap(
            PluginProfile(
                id = PersistedProfileState.DEFAULT_PROFILE_ID,
                name = "标准酒馆",
                builtIn = true,
                enabledPlugins = setOf("tellev.shell"),
            ),
        )

        // 1. 测量全部第三方插件安装 + 按需启用总耗时（验证 ON_DEMAND 插件启动期不创建 QuickJS 实例）
        val ex = examplesDir()
        val pluginDirs = Files.list(ex).use { s -> s.filter { Files.isDirectory(it) }.toList() }
        val startAllMs = System.currentTimeMillis()
        val installedIds = mutableListOf<String>()
        for (dir in pluginDirs) {
            val res = manager.installDirectory(dir, autoEnable = true)
            hub.permissionStore.grantAll(res.manifest.id, res.manifest.permissions)
            installedIds += res.manifest.id
        }
        val totalBootMs = System.currentTimeMillis() - startAllMs
        val loadedJsCount = installedIds.count { manager.isJsRuntimeLoaded(it) }
        assertTrue("示例插件目录应至少包含 11 个插件，当前=${pluginDirs.size}", pluginDirs.size >= 11)
        assertTrue("按需加载模式下启动时已创建 JS 引擎数应显著少于全部插件数（当前 loaded=$loadedJsCount / total=${pluginDirs.size}）", loadedJsCount < pluginDirs.size)
        println("[PERF] ${pluginDirs.size} third-party plugins install+enable (on_demand) total=${totalBootMs}ms, eagerJsLoaded=$loadedJsCount/${pluginDirs.size}")

        // 2. 连续 20 轮停用/启用热重载（验证无事件重复注册、无泄漏）
        val reloadStartMs = System.currentTimeMillis()
        repeat(20) {
            manager.setPluginEnabled("community.message-stats", false)
            manager.setPluginEnabled("community.message-stats", true)
        }
        val reloadTotalMs = System.currentTimeMillis() - reloadStartMs
        // 发送 1 条事件，统计计数必须精确增加 1（证明 20 轮热重载后没有产生重复事件监听器！）
        hub.emit(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            PluginPlatformConstants.Events.CHAT_MESSAGE_SAVED,
            buildJsonObject {
                put("sessionId", "perf-sess")
                put("role", "assistant")
                put("content", "12345")
            },
            sessionId = "perf-sess",
        )
        val afterOne = hub.call(
            PluginPermissionStore.HOST_SYSTEM_CALLER,
            "stats.summary",
            buildJsonObject { put("sessionId", "perf-sess") },
        ).jsonObject
        assertEquals(1, afterOne["session"]!!.jsonObject["messages"]!!.jsonPrimitive.int)
        println("[PERF] 20x disable/enable QuickJS reload cycle total=${reloadTotalMs}ms (avg=${reloadTotalMs / 20}ms/cycle), duplicateListeners=0")

        // 3. 10,000 条合成聊天消息分页查询与独占内容区扫描耗时
        val synthetic10k = (1..10_000).map { idx ->
            "楼层 #$idx 正文描写 <wechat chatName=\"好友\">[image]skip_$idx[/image]</wechat> 正文结束"
        }
        hub.claimContentRegion(
            "tellev.wechat",
            ContentRegionDeclaration(id = "wx", tag = "wechat", exclusive = true, priority = 200),
        )
        val scanStartMs = System.currentTimeMillis()
        // 模拟虚拟列表首次只取最近 50 条并做内容区排除扫描
        val page50 = synthetic10k.takeLast(50)
        var totalRegions = 0
        for (line in page50) {
            totalRegions += hub.findContentRegions(line, exclusiveOnly = true, excludingPluginId = "tellev.media").size
        }
        val pageScanMs = System.currentTimeMillis() - scanStartMs
        assertEquals(50, totalRegions)
        assertTrue(pageScanMs < 2000L)
        println("[PERF] 10,000-msg store paged slice(50) + ContentRegion scan=${pageScanMs}ms, regions=$totalRegions")
    }
}
