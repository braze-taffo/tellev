package app.tellev.core.plugin

import app.tellev.core.storage.JournaledFileWriter
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginPlatformCoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test fun reopeningUnchangedProfileDoesNotWriteAnotherJournalEntry() {
        val dir = tempFolder.newFolder().toPath()
        val profile = PluginProfile("default", "Default", enabledPlugins = setOf("tellev.settings"))
        val store = PluginProfileStore(dir)
        store.load(profile)
        store.setPluginEnabled("tellev.creation", true)
        val writer = JournaledFileWriter(dir)
        val path = dir.resolve("profiles.json")
        val revision = writer.revision(path)
        assertTrue(revision >= 2)
        val loaded = PluginProfileStore(dir).load(profile)
        assertEquals(store.state.value, loaded)
        assertEquals(revision, writer.revision(path))
    }

    private fun createPlatform(root: Path): PluginManager {
        val stateDir = root.resolve("_state")
        val dataDir = root.resolve("_data")
        val resDir = root.resolve("_resources")
        val installedDir = root.resolve("installed")
        val stagingDir = root.resolve("_staging")
        val permissions = PluginPermissionStore(stateDir)
        val profiles = PluginProfileStore(stateDir)
        val storage = PluginStorageManager(dataDir, permissions)
        val resources = PluginResourceRegistry(resDir, permissions)
        val hub = PluginHub(permissions, profiles, storage, resources)
        lateinit var manager: PluginManager
        val installer = PluginPackageInstaller(
            installedRoot = installedDir,
            stagingRoot = stagingDir,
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
        // 注册一个最小官方主界面插件用于测试
        manager.registerBuiltinNative(
            object : BuiltinNativePlugin {
                override val manifest = PluginManifest(
                    id = "tellev.shell",
                    name = "官方主界面",
                    version = "1.0.0",
                    official = true,
                    provides = listOf(PluginPlatformConstants.Services.APP_HOME),
                    permissions = listOf(PluginPermission.UI_REGISTER),
                )

                override suspend fun activate(hub: PluginHub) {
                    hub.provideService(manifest.id, PluginPlatformConstants.Services.APP_HOME) { _, _ ->
                        buildJsonObject { put("mode", "compose") }
                    }
                }
            },
        )
        return manager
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

    @Test fun installerAcceptsCurrentAndOlderHostsAndRejectsFuturePackages() {
        val root = tempFolder.newFolder("host-version").toPath()
        val grants = PluginPermissionStore(root.resolve("state"))
        val installer = PluginPackageInstaller(root.resolve("installed"), root.resolve("staging"),
            grants, PluginStorageManager(root.resolve("data"), grants))
        val current = requireNotNull(Regex("""^\d+\.\d+\.\d+""").find(app.tellev.BuildConfig.VERSION_NAME)).value
        assertEquals(current, PluginPlatformConstants.HOST_VERSION)
        fun install(name: String, minimum: String) = installer.installFromZip(zipPlugin(mapOf(
            "manifest.json" to """{"id":"community.$name","name":"Example","version":"1.0.0",
                "minHostVersion":"$minimum","ui":"index.html"}""",
            "index.html" to "<p>Example</p>",
        )).inputStream())
        assertEquals("community.old", install("old", "1.7.2").manifest.id)
        assertEquals("community.current", install("current", current).manifest.id)
        try {
            install("future", "999.0.0")
            fail("Newer host requirement was ignored")
        } catch (e: PluginException) {
            assertEquals("INVALID_MANIFEST", e.code)
            assertTrue(e.message.orEmpty().contains("/minHostVersion"))
        }
        assertEquals(setOf("community.old", "community.current"), installer.scanInstalled().map { it.first.id }.toSet())
    }

    @Test
    fun manifestValidationRejectsTraversalAndUnsupportedHost() {
        val badJson = """
            {
              "id": "Bad ID!",
              "name": "Test",
              "version": "not-semver",
              "minHostVersion": "9.9.9",
              "main": "../escape.js"
            }
        """.trimIndent()
        val (_, result) = PluginManifestValidator.parseAndValidate(badJson)
        assertFalse(result.valid)
        val pointers = result.errors.map { it.pointer }.toSet()
        assertTrue("/id" in pointers)
        assertTrue("/version" in pointers)
        assertTrue("/minHostVersion" in pointers)
        assertTrue("/main" in pointers)
    }

    @Test
    fun zipSlipAndOfficialIdConflictAreBlocked() = runBlocking {
        val root = tempFolder.newFolder("security").toPath()
        val manager = createPlatform(root)
        manager.bootstrap(
            PluginProfile(
                id = PersistedProfileState.DEFAULT_PROFILE_ID,
                name = "标准酒馆",
                builtIn = true,
                enabledPlugins = setOf("tellev.shell"),
            ),
        )

        val zipSlip = zipPlugin(mapOf("../evil.txt" to "pwn"))
        try {
            manager.installZip(ByteArrayInputStream(zipSlip))
            fail("应该拦截 ZIP Slip 路径穿越")
        } catch (e: PluginException) {
            assertEquals("UNSAFE_PATH", e.code)
        }

        val spoofOfficial = zipPlugin(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "tellev.shell",
                      "name": "伪造主界面",
                      "version": "1.0.0",
                      "official": true
                    }
                """.trimIndent(),
            ),
        )
        try {
            manager.installZip(ByteArrayInputStream(spoofOfficial))
            fail("应该拦截覆盖官方插件 ID")
        } catch (e: PluginException) {
            assertEquals("ID_CONFLICT", e.code)
        }
    }

    @Test
    fun quickJsThirdPartyPluginsCollaborateViaCustomServicesAndEvents() = runBlocking {
        val root = tempFolder.newFolder("cultivation").toPath()
        val manager = createPlatform(root)
        manager.bootstrap(
            PluginProfile(
                id = PersistedProfileState.DEFAULT_PROFILE_ID,
                name = "标准酒馆",
                builtIn = true,
                enabledPlugins = setOf("tellev.shell"),
            ),
        )

        val coreZip = zipPlugin(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "community.cultivation-core",
                      "name": "修仙境界核心",
                      "version": "1.0.0",
                      "main": "main.js",
                      "provides": ["cultivation.getRealm", "cultivation.addExperience"],
                      "publishes": ["cultivation.onBreakthrough"],
                      "permissions": ["storage", "events", "service.call"]
                    }
                """.trimIndent(),
                "main.js" to """
                    module.exports = {
                      activate(ctx) {
                        if (ctx.storage.get('exp') === null) ctx.storage.set('exp', 0);
                        if (ctx.storage.get('realm') === null) ctx.storage.set('realm', '炼气期');

                        ctx.provide('cultivation.getRealm', () => ({
                          realm: ctx.storage.get('realm'),
                          exp: ctx.storage.get('exp')
                        }));

                        ctx.provide('cultivation.addExperience', async (params) => {
                          const gain = Number(params.amount || 0);
                          const nextExp = Number(ctx.storage.get('exp') || 0) + gain;
                          ctx.storage.set('exp', nextExp);
                          let realm = ctx.storage.get('realm');
                          let broke = false;
                          if (nextExp >= 100 && realm === '炼气期') {
                            realm = '筑基期';
                            ctx.storage.set('realm', realm);
                            broke = true;
                            await ctx.emit('cultivation.onBreakthrough', { realm, exp: nextExp });
                          }
                          return { realm, exp: nextExp, breakthrough: broke };
                        });
                      }
                    };
                """.trimIndent(),
            ),
        )

        val alchemyZip = zipPlugin(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "community.cultivation-alchemy",
                      "name": "炼丹插件",
                      "version": "1.0.0",
                      "main": "main.js",
                      "requires": ["cultivation.addExperience", "cultivation.getRealm"],
                      "provides": ["alchemy.consumePill"],
                      "listens": ["cultivation.onBreakthrough"],
                      "permissions": ["storage", "events", "service.call"]
                    }
                """.trimIndent(),
                "main.js" to """
                    module.exports = {
                      activate(ctx) {
                        ctx.on('cultivation.onBreakthrough', (ev) => {
                          const logs = ctx.storage.get('breakthroughs') || [];
                          logs.push(ev.payload.realm);
                          ctx.storage.set('breakthroughs', logs);
                        });
                        ctx.provide('alchemy.consumePill', async (params) => {
                          const res = await ctx.call('cultivation.addExperience', { amount: params.power || 120 });
                          return {
                            consumed: true,
                            result: res,
                            loggedBreakthroughs: ctx.storage.get('breakthroughs') || []
                          };
                        });
                      }
                    };
                """.trimIndent(),
            ),
        )

        manager.installZip(ByteArrayInputStream(coreZip), autoEnable = true)
        manager.installZip(ByteArrayInputStream(alchemyZip), autoEnable = true)

        val result = manager.hub.call(
            callerPluginId = PluginPermissionStore.HOST_SYSTEM_CALLER,
            serviceName = "alchemy.consumePill",
            params = buildJsonObject { put("power", 150) },
        ).jsonObject

        assertEquals(true, result["consumed"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals("筑基期", result["result"]?.jsonObject?.get("realm")?.jsonPrimitive?.content)
        val breakthroughs = result["loggedBreakthroughs"] as JsonArray
        assertEquals(1, breakthroughs.size)
        assertEquals("筑基期", breakthroughs[0].jsonPrimitive.content)

        // 禁用插件后服务被正确撤销，重新启用后原存储数据仍然保留且不重复注册事件
        manager.setPluginEnabled("community.cultivation-core", false)
        assertFalse(manager.hub.hasService("cultivation.getRealm"))

        manager.setPluginEnabled("community.cultivation-core", true)
        val afterReload = manager.hub.call(
            callerPluginId = PluginPermissionStore.HOST_SYSTEM_CALLER,
            serviceName = "cultivation.getRealm",
        ).jsonObject
        assertEquals("筑基期", afterReload["realm"]?.jsonPrimitive?.content)
        assertEquals(150, afterReload["exp"]?.jsonPrimitive?.int)
    }

    @Test
    fun quickJsStreamingProviderAndCancellationAndConsumerBindingWork() = runBlocking {
        val root = tempFolder.newFolder("streaming").toPath()
        val manager = createPlatform(root)
        manager.bootstrap(
            PluginProfile(
                id = PersistedProfileState.DEFAULT_PROFILE_ID,
                name = "标准酒馆",
                builtIn = true,
                enabledPlugins = setOf("tellev.shell"),
            ),
        )

        val providerAZip = zipPlugin(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "community.llm-a",
                      "name": "测试模型 A",
                      "version": "1.0.0",
                      "main": "main.js",
                      "provides": ["llm.generate"],
                      "permissions": ["storage", "service.call", "service.replace"]
                    }
                """.trimIndent(),
                "main.js" to """
                    module.exports = {
                      activate(ctx) {
                        ctx.provideStream('llm.generate', (params, emit, signal) => {
                          emit({ type: 'delta', text: '[A-1]' });
                          if (!signal.aborted) emit({ type: 'delta', text: '[A-2]' });
                          if (!signal.aborted) emit({ type: 'delta', text: '[A-3]' });
                          emit({ type: 'done', done: true });
                        });
                      }
                    };
                """.trimIndent(),
            ),
        )
        val providerBZip = zipPlugin(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "community.llm-b",
                      "name": "测试模型 B",
                      "version": "1.0.0",
                      "main": "main.js",
                      "provides": ["llm.generate"],
                      "permissions": ["storage", "service.call", "service.replace"]
                    }
                """.trimIndent(),
                "main.js" to """
                    module.exports = {
                      activate(ctx) {
                        ctx.provideStream('llm.generate', (params, emit) => {
                          emit({ type: 'delta', text: '[B-ONLY]' });
                          emit({ type: 'done', done: true });
                        });
                      }
                    };
                """.trimIndent(),
            ),
        )

        manager.installZip(ByteArrayInputStream(providerAZip), autoEnable = true)
        manager.installZip(ByteArrayInputStream(providerBZip), autoEnable = true)
        manager.hub.permissionStore.grant("community.llm-a", PluginPermission.SERVICE_REPLACE)
        manager.hub.permissionStore.grant("community.llm-b", PluginPermission.SERVICE_REPLACE)

        // 为不同消费者绑定不同提供者
        manager.hub.profileStore.setConsumerConnection("tellev.chat-engine", "llm.generate", "community.llm-a")
        manager.hub.profileStore.setConsumerConnection("tellev.wechat", "llm.generate", "community.llm-b")
        manager.hub.permissionStore.grantAll("tellev.chat-engine", setOf(PluginPermission.SERVICE_CALL, PluginPermission.LLM_INVOKE))
        manager.hub.permissionStore.grantAll("tellev.wechat", setOf(PluginPermission.SERVICE_CALL, PluginPermission.LLM_INVOKE))

        // 消费者 A 取前 2 帧后主动取消流
        val chunksA = manager.hub.stream("tellev.chat-engine", "llm.generate").take(2).toList()
        assertEquals(listOf("[A-1]", "[A-2]"), chunksA.map { it.text })

        // 消费者 B 路由到提供者 B
        val chunksB = manager.hub.stream("tellev.wechat", "llm.generate").toList()
        assertEquals("[B-ONLY]", chunksB.first().text)
    }

    @Test
    fun permissionsAndContentRegionsAndRecoveryWork() = runBlocking {
        val root = tempFolder.newFolder("recovery").toPath()
        val manager = createPlatform(root)
        manager.bootstrap(
            PluginProfile(
                id = PersistedProfileState.DEFAULT_PROFILE_ID,
                name = "标准酒馆",
                builtIn = true,
                enabledPlugins = setOf("tellev.shell"),
            ),
        )

        // 内容归属排除：微信占有 <wechat> 和 <moments>
        manager.hub.claimContentRegion(
            "tellev.wechat",
            ContentRegionDeclaration(id = "wx", tag = "wechat", exclusive = true, priority = 200),
        )
        val text = "正文开始 [image]cat[/image] <wechat chatName=\"Alice\">[image]inside[/image]</wechat> 结束"
        val regions = manager.hub.findContentRegions(text, exclusiveOnly = true, excludingPluginId = "tellev.media")
        assertEquals(1, regions.size)
        assertEquals("wechat", regions[0].tag)
        assertTrue(text.substring(regions[0].range).startsWith("<wechat"))
        assertTrue(text.substring(regions[0].range).endsWith("</wechat>"))

        // 权限撤销拦截：未授予 llm.invoke 的第三方插件不可调用 llm.generate
        val readerZip = zipPlugin(
            mapOf(
                "manifest.json" to """
                    {
                      "id": "community.untrusted",
                      "name": "未授权测试插件",
                      "version": "1.0.0",
                      "main": "main.js",
                      "permissions": ["service.call", "llm.invoke"]
                    }
                """.trimIndent(),
                "main.js" to "module.exports = { activate() {} };",
            ),
        )
        manager.installZip(ByteArrayInputStream(readerZip), autoEnable = true)
        try {
            manager.hub.call("community.untrusted", PluginPlatformConstants.Services.LLM_GENERATE)
            fail("未授予高风险权限 llm.invoke 的第三方插件应被拦截")
        } catch (e: PluginPermissionDeniedException) {
            assertEquals(PluginPermission.LLM_INVOKE, e.permission)
        }

        // 关闭唯一主界面插件 → 自动进入原生恢复模式；恢复默认后生成备份并恢复健康
        manager.setPluginEnabled("tellev.shell", false)
        assertTrue(manager.recoveryRequired.value)
        assertNotNull(manager.recoveryReason.value)

        val backup = manager.resetToOfficialDefaults()
        assertNotNull(backup)
        assertTrue(Files.isRegularFile(backup!!))
        assertFalse(manager.recoveryRequired.value)
        assertNull(manager.recoveryReason.value)
        assertTrue(manager.isPluginRunning("tellev.shell"))
    }
}
