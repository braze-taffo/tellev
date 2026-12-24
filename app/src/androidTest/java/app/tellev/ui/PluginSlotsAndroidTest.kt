package app.tellev.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.tellev.feature.settings.SettingsViewModel
import app.tellev.feature.settings.SettingsViewModelFactory
import kotlinx.coroutines.flow.first
import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.MainActivity
import app.tellev.R
import app.tellev.core.extension.awaitScriptHost
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxPendingCall
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermissionStore
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.PipelineStages
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDirectoryLayout
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Installs the unmodified public example and exercises the real activity, popups, QuickJS and WebView. */
class PluginSlotsAndroidTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = instrument.targetContext
    private val id = "community.story-markers"
    private lateinit var activity: MainActivity

    @Test fun publicExampleWorksInAllElevenNativeSlots() = runBlocking {
        check(context.packageName.endsWith(".mvuvalidation"))
        val disk = FileStDataStore(StDirectoryLayout.fromRoot(context.filesDir.toPath().resolve("st-data")))
        val key = UUID.randomUUID().toString()
        val name = "灯塔来信"
        val text = "天台的风停了。[[star]]"
        val displayed = "天台的风停了。★"
        val session = ChatSession("story-" + key, name, key, null,
            listOf(ChatMessage("page-one", MessageRole.Character, name, text, 1000L)))
        disk.bootstrap()
        disk.saveCharacter(CharacterCard(key, name, firstMessage = text))
        disk.saveChatSession(session)
        val prefs = context.getSharedPreferences("tellev_prefs", 0)
        val previous = prefs.all
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        val options = mapOf(
            "auto_update_check" to false, "onboarding_guide_shown" to true, "qq_group_notice_handled" to true,
            "preset_limits_1_5_1_notice_handled" to true, "update_guide_shown_version" to version,
            "language_tag" to "zh-CN", "interface_style" to "Classic", "theme_mode" to "Light",
        )
        prefs.edit().apply {
            options.forEach { (k, v) -> if (v is String) putString(k, v) else putBoolean(k, v as Boolean) }
        }.commit()
        activity = instrument.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        val graph = activity.graph
        val manager = graph.pluginManager
        val hub = graph.pluginHub
        val events = CopyOnWriteArrayList<String>()
        val spy = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { hub.events.collect { events.add(it.name) } }
        var installed = false
        try {
            graph.awaitScriptHost()
            check(manager.getPluginManifest(id) == null) { "Use a clean validation profile" }
            val result = example(id).use { manager.installZip(it, autoEnable = true) }
            installed = true
            assertEquals(id, result.manifest.id)
            hub.permissionStore.grantAll(id, result.manifest.permissions)
            await("registration") { hub.uiContributionsSnapshot.value.count { it.pluginId == id } == 11 }
            tap("故事标记")
            page("app.navigation")
            screenshot("journal")
            val web = view()!!
            evaluate(web, "window.tellev.on('ui.notification', ev => window.notice = ev.payload); " +
                "window.tellev.ui.notify('书签提醒','回到本章',{actionPage:'ui/index.html',sessionId:'story'})")
            await("WebView notification") { evaluate(web, "window.notice && Object.keys(window.notice).sort().join(',')") == "\"id,pluginId\"" }
            tap("回到本章")
            await("notification navigation") { view()?.let { evaluate(it, "window.tellev?.plugin.params.sessionId") } == "\"story\"" }
            closePage()
            tap(R.string.nav_tab_settings)
            tap("标记设置")
            page("app.settings")
            closePage()
            tap(R.string.nav_tab_characters)
            await("character library") { matches(activity.getString(R.string.chars_import_cd)).isNotEmpty() }
            tap(name)
            tap("角色标记")
            page("character.detail")
            assertEquals(JsonPrimitive(key).toString(), evaluate(view()!!, "window.tellev.plugin.params.characterId"))
            closePage()
            tap(R.string.chars_back_cd)
            await("return to character library") { matches(activity.getString(R.string.chars_import_cd)).isNotEmpty() }
            // The library and the chat picker use the same card, with different click targets.
            // Wait for the outgoing destination to leave the accessibility tree before tapping.
            instrument.uiAutomation.waitForIdle(450, 6_000)
            tap(R.string.nav_tab_chat)
            instrument.uiAutomation.waitForIdle(450, 6_000)
            await("chat picker") {
                val visible = nodes().flatMap { listOfNotNull(it.text?.toString(), it.contentDescription?.toString()) }
                name in visible && activity.getString(R.string.nav_tab_chat) in visible &&
                    activity.getString(R.string.chars_import_cd) !in visible &&
                    activity.getString(R.string.chars_new_character) !in visible && "角色标记" !in visible
            }
            tap(name)
            await("display transformation") { matches(displayed).isNotEmpty() && editor() != null }
            screenshot("chat")
            assertEquals(text, disk.readChatSession(session.id).messages.single().content)
            tap("章节进度")
            page()
            closePage()
            tap("查看楼层")
            page("chat.message.before")
            assertEquals("\"page-one\"", evaluate(view()!!, "window.tellev.plugin.params.messageId"))
            val privatePage = view()
            hub.permissionStore.revoke(id, PluginPermission.CHAT_READ)
            await("rebuild page without revoked context") {
                val page = view() ?: return@await false
                page !== privatePage && evaluate(page, "window.tellev?.plugin.params.slot === 'chat.message.before' && " +
                    "!('messageId' in window.tellev.plugin.params) && !('sessionId' in window.tellev.plugin.params)") == "true"
            }
            closePage()
            hub.permissionStore.grant(id, PluginPermission.CHAT_READ)
            await("resume display") { matches(displayed).isNotEmpty() }
            tap(R.string.chat_actions)
            await("message menu") { matches("标记本楼").isNotEmpty() }
            screenshot("menu")
            tap("标记本楼")
            await("bookmark") { hub.storageManager.get(id, "bookmark")?.jsonObject?.get("messageId") == JsonPrimitive("page-one") }
            await("close menu") { matches(activity.getString(R.string.chat_actions)).isNotEmpty() }
            val header = Rect().also(matches(activity.getString(R.string.chat_actions)).first()::getBoundsInScreen)
            val center = activity.resources.displayMetrics.widthPixels / 2
            val row = header.centerY()
            ParcelFileDescriptor.AutoCloseInputStream(instrument.uiAutomation.executeShellCommand(
                "input swipe $center $row $center $row 850",
            )).use { it.readBytes() }
            await("long press menu") { matches("标记本楼").isNotEmpty() }
            tap("标记本楼")
            tap(R.string.chat_more_options)
            tap("暮色纸张")
            page("chat.background")
            closePage()
            tap("引用本楼")
            await("quote") { editor()?.text?.contains(text) == true }
            val quoted = editor()?.text.toString()
            select(1, 1)
            tap("插入场记")
            await("insert at cursor") { editor()?.text.toString() == quoted.take(1) + "[[scene]] " + quoted.drop(1) }
            assertEquals(1, disk.readChatSession(session.id).messages.size)
            // A wrapped draft changes the height of both Compose tool strips.
            instrument.waitForIdleSync()
            delay(400)
            tap("下一幕")
            await("custom event emitted") { "markers.advance" in events }
            await("custom event handled") { hub.storageManager.get(id, "act") == JsonPrimitive(2) }
            tap("第 2 幕 · 0 次保存")
            page()
            closePage()
            tap("章节摘要")
            await("overlay menu") { nodes().any { it.text?.toString() == "章节摘要" } }
            tap("章节摘要")
            await("overlay") { matches("第 2 幕 · 0 次保存").isNotEmpty() }
            screenshot("banner")
            tap("第 2 幕 · 0 次保存")
            page()
            evaluate(view()!!, "document.getElementById('toggle').click()")
            await("config") { hub.storageManager.getConfig(id)["enabled"] == JsonPrimitive(false) }
            closePage()
            await("restore original") { matches(text).isNotEmpty() }
            hub.invokeUiContribution(id, "toggle")
            await("live render refresh") { matches(displayed).isNotEmpty() }
            hub.permissionStore.revoke(id, PluginPermission.CHAT_READ)
            await("withdraw read") { matches(text).isNotEmpty() }
            val before = editor()?.text.toString()
            tap("引用本楼")
            delay(300)
            assertEquals(before, editor()?.text.toString())
            hub.permissionStore.grant(id, PluginPermission.CHAT_READ)
            await("allow read") { matches(displayed).isNotEmpty() }
            hub.permissionStore.revoke(id, PluginPermission.UI_REGISTER)
            await("hide entries") { matches("查看楼层").isEmpty() && matches("故事标记").isEmpty() && matches("插入场记").isEmpty() }
            assertTrue(matches(displayed).isNotEmpty())
            hub.permissionStore.grant(id, PluginPermission.UI_REGISTER)
            await("restore entries") { matches("插入场记").isNotEmpty() }
            withContext(Dispatchers.Main) { graph.interfaceStyleFlow.value = app.tellev.ui.theme.InterfaceStyle.Dsh }
            instrument.waitForIdleSync()
            await("DSH composer") {
                editor()?.text?.toString() == before && matches("引用本楼").isNotEmpty() &&
                    matches(activity.getString(R.string.setscreen_title_provider)).isNotEmpty()
            }
            select(0, 1)
            tap("插入场记")
            await("DSH selection replacement") { editor()?.text.toString() == "[[scene]] " + before.drop(1) }
            if (args.getString("captureRound7") == "true") {
                delay(1_500)
                screenshot("selection")
                withContext(Dispatchers.Main) {
                    activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
                }
                delay(450)
                screenshot("dsh")
            }
            manager.setPluginEnabled(id, false)
            await("disable") { matches("插入场记").isEmpty() && matches(text).isNotEmpty() }
            assertEquals(1, disk.readChatSession(session.id).messages.size)
            assertTrue(Events.CONFIG_CHANGED in events && Events.UI_NOTIFICATION in events && "markers.advance" in events)
            verifySocialNotification(disk, "side-" + key)
        } catch (e: Throwable) {
            screenshot("failure")
            val act = runCatching { hub.storageManager.get(id, "act") }.getOrNull()
            throw AssertionError("events=" + events.takeLast(16) + " act=" + act +
                " violations=" + hub.getViolationCount(id) + " " + e.message, e)
        } finally {
            spy.cancelAndJoin()
            if (installed) manager.uninstallPlugin(id, keepData = false)
            withContext(Dispatchers.Main) { activity.finish() }
            instrument.waitForIdleSync()
            disk.listChatSessionSummaries(characterId = key).forEach { disk.deleteChatSession(it.id) }
            disk.deleteCharacter(key)
            prefs.edit().apply {
                options.keys.forEach { k -> when (val old = previous[k]) {
                    is String -> putString(k, old)
                    is Boolean -> putBoolean(k, old)
                    else -> remove(k)
                } }
            }.commit()
        }
        Unit
    }

    private fun launchValidationActivity(): () -> Unit {
        check(context.packageName.endsWith(".mvuvalidation"))
        val prefs = context.getSharedPreferences("tellev_prefs", 0)
        val previous = prefs.all
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        val options = mapOf(
            "auto_update_check" to false, "onboarding_guide_shown" to true, "qq_group_notice_handled" to true,
            "preset_limits_1_5_1_notice_handled" to true, "update_guide_shown_version" to version,
            "language_tag" to "zh-CN", "interface_style" to "Classic", "theme_mode" to "Light",
        )
        prefs.edit().apply {
            options.forEach { (k, v) -> if (v is String) putString(k, v) else putBoolean(k, v as Boolean) }
        }.commit()
        activity = instrument.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        return {
            prefs.edit().apply {
                options.keys.forEach { k -> when (val oldValue = previous[k]) {
                    is String -> putString(k, oldValue)
                    is Boolean -> putBoolean(k, oldValue)
                    else -> remove(k)
                } }
            }.commit()
        }
    }

    private suspend fun activateStory(key: String, sessionId: String) {
        val graph = activity.graph
        if (graph.liveChatState.current().session?.id == sessionId) return
        await("chat engine") { graph.liveChatState.current().engineHandler != null }
        graph.pluginHub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, Services.CHAT_ENGINE, buildJsonObject {
            put("action", "selectCharacter")
            put("characterId", key)
        })
        await("selected fixture") { graph.liveChatState.current().session?.id == sessionId }
    }

    @Test fun twoIndependentJsPluginsCanSaveAndEditWithBundledChatEngineOff() = runBlocking {
        check(context.packageName.endsWith(".mvuvalidation"))
        val restore = launchValidationActivity()
        try {
            val graph = activity.graph
            graph.awaitScriptHost()
            tap(R.string.nav_tab_chat)
            await("chat engine") { graph.liveChatState.current().engineHandler != null }
            verifyChatEditors(
                graph, context.cacheDir, ::await, ::screenshot,
                requestRetry = {
                    val send = activity.getString(R.string.chat_send_message)
                    await("long press send") {
                        generateSequence(matches(send).firstOrNull()) { it.parent }
                            .firstOrNull { it.isLongClickable }
                            ?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true
                    }
                    tap(R.string.chat_regenerate)
                },
                checkVisible = { text, streaming ->
                    await("reply $text, streaming=$streaming") {
                        val button = if (streaming) R.string.chat_stop_generation else R.string.chat_send_message
                        matches(activity.getString(button)).isNotEmpty() &&
                            nodes().any { it.text?.toString()?.contains(text) == true }
                    }
                },
                initializeArchive = { tap(R.string.memmod_mode_archive) },
            )
        } finally {
            withContext(Dispatchers.Main) { activity.finish() }
            instrument.waitForIdleSync()
            restore()
        }
    }

    @Test fun selectedDirectoryFiltersOnlyTheRequestedPageAndNeverChangesStoredCards() = runBlocking {
        check(context.packageName.endsWith(".mvuvalidation"))
        val disk = FileStDataStore(StDirectoryLayout.fromRoot(context.filesDir.toPath().resolve("st-data")))
        val id = "fixture.choices"
        val service = Services.CHARACTER_LIST
        val actor = app.tellev.core.plugin.moduleId(Services.CHAT_PICKER_UI)
        val key = UUID.randomUUID().toString()
        val first = CharacterCard("spring-$key", "林澈", firstMessage = "早上好。")
        val second = CharacterCard("summer-$key", "夏岚", firstMessage = "晚上好。")
        disk.bootstrap()
        disk.saveCharacter(first)
        disk.saveCharacter(second)
        val restore = launchValidationActivity()
        val graph = activity.graph
        val hub = graph.pluginHub
        val manager = graph.pluginManager
        val source = context.cacheDir.resolve("choices-$key").apply { mkdirs() }
        var installed = false
        var before: String? = null
        var savedTheme: String? = null
        suspend fun lightBars() = withContext(Dispatchers.Main) {
            androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .isAppearanceLightStatusBars
        }
        try {
            graph.awaitScriptHost()
            savedTheme = hub.profileStore.activeProfile().globalConnections[Services.THEME_CURRENT]
            before = hub.profileStore.activeProfile().consumerConnections[actor]?.get(service)
            check(manager.getPluginManifest(id) == null)
            source.resolve("manifest.json").writeText("""
                {"id":"$id","version":"1.0.0","name":"Local choices","main":"main.js",
                 "permissions":["character.read","settings.read","service.replace"],"provides":["$service","theme.current"]}
            """.trimIndent())
            source.resolve("main.js").writeText("""
                module.exports = {activate(ctx) {
                  ctx.provide("theme.current", p => {
                    if (p.mode !== "Light") throw Error("theme not initialized");
                    return {mode:"Dark",accent:"Forest"};
                  });
                  ctx.provide("$service", (p,meta) => {
                    if (meta.callerPluginId !== "$actor" || p.available.some(row => row.name || row.avatarRelativePath)) throw Error("bad input");
                    const row = p.available.find(item => item.id === "${second.id}");
                    return {characters: [row, row, {id:"fake"}]};
                  });
                }};
            """.trimIndent())
            val pkg = manager.installDirectory(source.toPath(), autoEnable = false)
            installed = true
            hub.permissionStore.grantAll(id, pkg.manifest.permissions)
            manager.setPluginEnabled(id, true)
            hub.profileStore.setConsumerConnection(actor, service, id)
            tap(R.string.nav_tab_chat)
            if (graph.liveChatState.current().session != null) {
                hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, Services.CHAT_ENGINE,
                    buildJsonObject { put("action", "deselectCharacter") })
            }
            fun shown(name: String) = nodes().any { it.text?.toString()?.contains(name) == true || it.contentDescription?.toString()?.contains(name) == true }
            await("cold filtered chat picker") { shown(second.name) && !shown(first.name) }
            assertTrue(graph.dataStore.listCharacters().map { it.id }.containsAll(listOf(first.id, second.id)))
            hub.profileStore.setConsumerConnection(actor, service, before)
            await("native chat picker before filter") { shown(first.name) && shown(second.name) }
            hub.profileStore.setConsumerConnection(actor, service, id)
            assertEquals(id, hub.resolveProviderId(service, actor))
            await("filtered chat picker") { shown(second.name) && !shown(first.name) }
            await("saved light palette") { lightBars() }
            hub.profileStore.setGlobalConnection(Services.THEME_CURRENT, id)
            await("provider dark palette") { !lightBars() && shown(second.name) }
            assertEquals("Light", graph.appPreferences.themeModeName)
            screenshot("picker-filter")
            hub.permissionStore.revoke(id, PluginPermission.SETTINGS_READ)
            await("saved palette restored") { lightBars() && shown(second.name) }
            tap(R.string.nav_tab_characters)
            await("unaffected library") { shown(second.name) && shown(first.name) }
            assertEquals(first.name, disk.readCharacter(first.id).name)
            tap(R.string.nav_tab_chat)
            await("same filter after navigation") { shown(second.name) && !shown(first.name) }
            hub.permissionStore.revoke(id, PluginPermission.CHARACTER_READ)
            await("revoked directory") { !shown(first.name) && !shown(second.name) }
            hub.profileStore.setConsumerConnection(actor, service, before)
            await("native catalogue restored") { shown(first.name) && shown(second.name) }
        } catch (error: Throwable) {
            screenshot("picker-failure")
            throw error
        } finally {
            hub.profileStore.setGlobalConnection(Services.THEME_CURRENT, savedTheme)
            hub.profileStore.setConsumerConnection(actor, service, before)
            if (installed) manager.uninstallPlugin(id, keepData = false)
            withContext(Dispatchers.Main) { activity.finish() }
            instrument.waitForIdleSync()
            listOf(first, second).forEach { disk.deleteCharacter(it.id) }
            source.deleteRecursively()
            restore()
        }
        Unit
    }

    @Test fun searchAndBindGestureForOneConsumerThenFixMissingPermission() = runBlocking {
        val plugin = "fixture.gestures"
        val title = "轻触助手"
        val consumer = "tellev.chat-ui"
        val service = Services.CHAT_GESTURE
        val restore = launchValidationActivity()
        val graph = activity.graph
        val manager = graph.pluginManager
        val hub = graph.pluginHub
        var installed = false
        var previous: String? = null
        suspend fun search(term: String) {
            await("connection search") { editor() != null }
            val input = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, term)
            }
            assertTrue(editor()!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, input))
            await("search for $term") { editor()?.text?.contains(term) == true }
        }
        try {
            graph.awaitScriptHost()
            val profile = hub.profileStore.activeProfile()
            previous = profile.consumerConnections[consumer]?.get(service)
            check(previous == null && manager.getPluginManifest(plugin) == null)
            val bytes = java.io.ByteArrayOutputStream()
            ZipOutputStream(bytes).use { zip ->
                fun item(name: String, contents: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(contents.toByteArray())
                    zip.closeEntry()
                }
                item("manifest.json", """
                    {"id":"$plugin","name":"$title","version":"1.0.0","main":"main.js",
                     "permissions":["chat.read","ui.register","service.replace"],"provides":["$service"]}
                """.trimIndent())
                item("main.js", """
                    module.exports = { activate(ctx) { ctx.provide("$service", () => ({action:"handled"})) } };
                """.trimIndent())
            }
            val pkg = manager.installZip(bytes.toByteArray().inputStream(), autoEnable = false)
            installed = true
            hub.permissionStore.grantAll(plugin, pkg.manifest.permissions)
            manager.setPluginEnabled(plugin, true)
            val global = hub.resolveProviderId(service)
            assertNotEquals(plugin, global)
            tap(R.string.nav_tab_extensions)
            tap(R.string.plugins_center_card_manage)
            tap(R.string.plugins_tab_connections)
            search("找不到这个服务")
            await("empty results") { matches(activity.getString(R.string.plugins_conn_empty)).isNotEmpty() }
            search("长按发送")
            tap(R.string.plugins_follow_global)
            tap(title)
            await("per-consumer binding") { hub.resolveProviderId(service, consumer) == plugin }
            assertEquals(global, hub.resolveProviderId(service))
            search(service)
            await("search by service ID") { matches(title).isNotEmpty() }
            screenshot("connections")
            hub.permissionStore.revoke(plugin, PluginPermission.CHAT_READ)
            await("explain missing permission") {
                matches(activity.getString(R.string.plugins_conn_missing, activity.getString(R.string.plugins_perm_chat_read))).isNotEmpty()
            }
            assertNull(hub.resolveProviderId(service, consumer))
            screenshot("connections-revoked")
            tap(R.string.plugins_conn_check)
            await("permission focus") { matches("$title ($plugin)").isNotEmpty() }
            tap(R.string.plugins_perm_chat_read)
            await("user granted access") { hub.permissionStore.isGranted(plugin, PluginPermission.CHAT_READ) }
            tap(R.string.plugins_tab_connections)
            await("provider restored") { matches(title).isNotEmpty() && hub.resolveProviderId(service, consumer) == plugin }
            assertEquals(global, hub.resolveProviderId(service))
            assertTrue(matches(activity.getString(R.string.plugins_conn_check)).isEmpty())
        } catch (error: Throwable) {
            screenshot("connections-failure")
            throw error
        } finally {
            if (installed) {
                hub.profileStore.setConsumerConnection(consumer, service, previous)
                manager.uninstallPlugin(plugin, keepData = false)
            }
            withContext(Dispatchers.Main) { activity.finish() }
            instrument.waitForIdleSync()
            restore()
        }
        Unit
    }

    @Test fun thirdPartyHomeReopensLocalizedGuideWithoutConsumingStartupNotice() = runBlocking {
        val plugin = "community.alt-shell"
        val restore = launchValidationActivity()
        val graph = activity.graph
        val manager = graph.pluginManager
        val hub = graph.pluginHub
        var installed = false
        val services = listOf(Services.APP_HOME, Services.APP_GUIDE_UI)
        var previous = emptyMap<String, String>()
        suspend fun shown(code: String) = view(top = true)?.let { evaluate(it, code) } == "true"
        try {
            graph.awaitScriptHost()
            previous = hub.profileStore.activeProfile().globalConnections
            check(manager.getPluginManifest(plugin) == null)
            val pkg = example(plugin).use { manager.installZip(it, autoEnable = false) }
            installed = true
            hub.permissionStore.grantAll(plugin, pkg.manifest.permissions)
            manager.setPluginEnabled(plugin, true)
            services.forEach { hub.profileStore.setGlobalConnection(it, plugin) }
            val home = "window.tellev?.plugin.id === 'community.alt-shell' && document.querySelector('#home')?.hidden === false"
            await("external home") { shown(home) }
            for (language in listOf("zh-CN", "en", "ja", "ko")) {
                graph.appPreferences.languageTag = language
                val expected = checkNotNull(app.tellev.core.guide.loadGuide(
                    context.assets, app.tellev.core.guide.GuideKind.Update, language,
                ))
                graph.appPreferences.updateGuideShownVersion = "before-manual"
                evaluate(checkNotNull(view(top = true)), "document.querySelector('#updates').click()")
                await("guide snapshot") {
                    shown("window.tellev?.plugin.params.route === 'guide/update' && document.querySelector('#next')?.disabled === false")
                }
                val reader = checkNotNull(view(top = true))
                val lang = evaluate(reader, "document.documentElement.lang")
                check(Json.parseToJsonElement(lang).jsonPrimitive.content.startsWith(language.substringBefore('-'))) { lang }
                val title = evaluate(reader, "document.querySelector('#title').textContent")
                check(Json.parseToJsonElement(title).jsonPrimitive.content == expected.pages.first().title) { title }
                screenshot("guide-$language")
                if (expected.pages.size > 1) {
                    evaluate(reader, "document.querySelector('#next').click()")
                    val next = evaluate(reader, "document.querySelector('#title').textContent")
                    check(Json.parseToJsonElement(next).jsonPrimitive.content == expected.pages[1].title) { next }
                }
                evaluate(reader, "document.querySelector('#close').click()")
                await("return to home") { shown(home) }
                check(graph.appPreferences.updateGuideShownVersion == "before-manual")
            }
        } catch (error: Throwable) {
            screenshot("guide-failure")
            throw error
        } finally {
            if (installed) {
                services.forEach { hub.profileStore.setGlobalConnection(it, previous[it]) }
                manager.uninstallPlugin(plugin, keepData = false)
            }
            withContext(Dispatchers.Main) { activity.finish() }
            instrument.waitForIdleSync()
            restore()
        }
        Unit
    }

    @Test fun pocketUsesSameLibraryInExternalTabAndWidgetAndObeysRevocation() = runBlocking {
        check(context.packageName.endsWith(".mvuvalidation"))
        val plugin = "community.pocket"
        val disk = FileStDataStore(StDirectoryLayout.fromRoot(context.filesDir.toPath().resolve("st-data")))
        val key = UUID.randomUUID().toString()
        val name = "相册验收" + key.take(5)
        val session = ChatSession("album-" + key, name, key, null, listOf(
            ChatMessage("page", MessageRole.Character, name, "窗外有一片海。", 1000L),
        ))
        disk.bootstrap()
        disk.saveCharacter(CharacterCard(key, name, firstMessage = "窗外有一片海。"))
        disk.saveChatSession(session)
        val media = MediaGenerationStore(disk.layout)
        val relative = "user/images/album-$key.png"
        val file = disk.layout.root.resolve(relative).toFile()
        file.parentFile!!.mkdirs()
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(63, 128, 151))
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        media.upsert(MediaRecord("photo", session.id, "page", 1, "revision", "sea",
            status = MediaGenStatus.DONE, relativePath = relative, createdAtMillis = 1_700_000_000_000L))
        val restorePreferences = launchValidationActivity()
        val graph = activity.graph
        val manager = graph.pluginManager
        val hub = graph.pluginHub
        val connections = listOf(Services.APP_TABS, Services.MEDIA_LIBRARY_UI)
        val old = hub.profileStore.activeProfile().globalConnections
        var installed = false
        suspend fun pageIsReady() = view()?.let {
            evaluate(it, "window.tellev?.plugin.id === 'community.pocket' && document.querySelectorAll('.row').length === 1")
        } == "true"
        try {
            graph.awaitScriptHost()
            check(manager.getPluginManifest(plugin) == null)
            tap(R.string.nav_tab_chat)
            activateStory(key, session.id)
            await("active album") { graph.liveChatState.current().session?.id == session.id }
            val result = example(plugin).use { manager.installZip(it, autoEnable = false) }
            installed = true
            hub.permissionStore.grantAll(plugin, result.manifest.permissions)
            manager.setPluginEnabled(plugin, true)
            connections.forEach { hub.profileStore.setGlobalConnection(it, plugin) }
            await("selected album and tab") { connections.all { hub.resolveProviderId(it) == plugin } }
            tap("相册")
            await("external tab") { pageIsReady() }
            val album = checkNotNull(view())
            evaluate(album, "document.querySelector('.row').click()")
            await("preview without file path") { evaluate(album,
                "document.querySelector('img')?.naturalWidth === 96 && document.querySelector('img').src.startsWith('blob:')") == "true" }
            screenshot("pocket")
            hub.permissionStore.revoke(plugin, PluginPermission.MEDIA)
            await("permission revoked") {
                val now = view() ?: return@await false
                now !== album && evaluate(now,
                    "!document.querySelector('img') && document.getElementById('status')?.textContent.includes('权限')") == "true"
            }
            closePage()
            hub.permissionStore.grant(plugin, PluginPermission.MEDIA)
            tap("悬浮相册")
            await("widget menu") { nodes().any { it.text?.toString() == "悬浮相册" } }
            tap("悬浮相册")
            await("expanded widget") { pageIsReady() }
            assertEquals("\"app.overlay\"", evaluate(view()!!, "window.tellev.plugin.params.slot"))
            screenshot("pocket-widget")
            hub.permissionStore.revoke(plugin, PluginPermission.UI_REGISTER)
            await("revoked widget") { view() == null && matches("悬浮相册").isEmpty() && matches("相册").isEmpty() }
            assertEquals(1, disk.readChatSession(session.id).messages.size)
            check(file.isFile)
        } catch (error: Throwable) {
            screenshot("pocket-failure")
            throw error
        } finally {
            connections.forEach { hub.profileStore.setGlobalConnection(it, old[it]) }
            if (installed) manager.uninstallPlugin(plugin, keepData = false)
            withContext(Dispatchers.Main) { activity.finish() }
            instrument.waitForIdleSync()
            media.remove(session.id, "photo")
            file.delete()
            disk.listChatSessionSummaries(characterId = key).forEach { disk.deleteChatSession(it.id) }
            disk.deleteCharacter(key)
            restorePreferences()
        }
        Unit
    }

    @Test fun nativePhoneCommandsShareStateAndFollowConsumerSelection() = runBlocking {
        check(context.packageName.endsWith(".mvuvalidation"))
        val key = UUID.randomUUID().toString()
        val session = ChatSession("actions-$key", "灯影", key, null, listOf(
            ChatMessage("one", MessageRole.Character, "灯影", "信已送到", 1000L),
        ))
        val disk = FileStDataStore(StDirectoryLayout.fromRoot(context.filesDir.toPath().resolve("st-data")))
        disk.bootstrap()
        disk.saveCharacter(CharacterCard(key, "灯影"))
        disk.saveChatSession(session)
        val restore = launchValidationActivity()
        val graph = activity.graph
        val enabled = graph.wechatEnabledFlow.value
        try {
            graph.awaitScriptHost()
            graph.setWechatEnabled(true)
            activateStory(key, session.id)
            exercisePhoneCommands(graph, session, context.cacheDir)
        } finally {
            graph.setWechatEnabled(enabled)
            withContext(Dispatchers.Main) { activity.finish() }
            instrument.waitForIdleSync()
            disk.deleteChatSession(session.id)
            disk.deleteCharacter(key)
            graph.wechatStore.delete(session.id)
            restore()
        }
        Unit
    }

    @Test fun nativePhoneUsesInstalledCallProviderAndRejectsReplayedCommands() = runBlocking {
        val key = UUID.randomUUID().toString()
        val sid = "external-$key"
        val disk = FileStDataStore(StDirectoryLayout.fromRoot(context.filesDir.toPath().resolve("st-data")))
        disk.bootstrap()
        disk.saveCharacter(CharacterCard(key, "青石"))
        disk.saveChatSession(ChatSession(sid, "青石", key, null, listOf(
            ChatMessage("one", MessageRole.Character, "青石", "山中来信", 1000L),
        )))
        val restore = launchValidationActivity()
        val graph = activity.graph
        val manager = graph.pluginManager
        val hub = graph.pluginHub
        val backend = "fixture.calls"
        val phone = "tellev.wechat"
        val service = Services.WECHAT_CALL
        val source = context.cacheDir.resolve("call-$key").apply { mkdirs() }
        val enabled = graph.wechatEnabledFlow.value
        graph.awaitScriptHost()
        val old = hub.profileStore.activeProfile().globalConnections[service]
        val builtin = checkNotNull(hub.resolveProviderId(service, phone))
        var installed = false
        try {
            source.resolve("manifest.json").writeText("""
                {"id":"$backend","name":"Call control","version":"1.0.0","main":"main.js",
                 "permissions":["storage","wechat.read","wechat.write","service.replace","service.call","chat.read",
                    "worldbook.read","character.read","llm.invoke","network"],
                 "provides":["social.wechat.call"]}
            """.trimIndent())
            source.resolve("main.js").writeText("""
                module.exports = {activate(ctx) {
                  ctx.provide("social.wechat.call",async (p,meta) => {
                    if (meta.sessionId !== "$sid" || !meta.callToken) throw Error("Missing command");
                    const apply = () => ctx.call("host.wechat",{action:"call.apply",callToken:meta.callToken});
                    const result = await apply();
                    if (p.action !== "read") {
                      await ctx.storage.set(p.action,meta.callerPluginId);
                      try { await apply(); await ctx.storage.set("replay","allowed"); }
                      catch (e) { await ctx.storage.set("replay",e.code); }
                    }
                    return result;
                  });
                }};
            """.trimIndent())
            graph.setWechatEnabled(true)
            val pkg = manager.installDirectory(source.toPath(), autoEnable = false)
            installed = true
            hub.permissionStore.grantAll(backend, pkg.manifest.permissions)
            manager.setPluginEnabled(backend, true)
            hub.profileStore.setGlobalConnection(service, backend)
            manager.setPluginEnabled(builtin, false)
            await("external call service") { hub.resolveProviderId(service, phone) == backend }
            assertEquals(phone, hub.resolveProviderId(Services.WECHAT_UI))
            activateStory(key, sid)
            suspend fun command(action: String, callId: String? = null) = hub.call(phone, service, buildJsonObject {
                put("action", action); put("sessionId", sid)
                if (callId != null) put("callId", callId)
            }, sid).jsonObject
            await("native phone ready") { runCatching { command("read")["active"] == JsonPrimitive(false) }.getOrDefault(false) }
            graph.wechatStore.patch(sid) { it.copy(
                nowMillis = 1770000000000L, clockMigrated = true,
                contacts = listOf(WxContact("guest", "青石")),
                chats = listOf(WxChat("inbox", WX_CHAT_SINGLE, "guest")),
                pendingVideoCall = WxPendingCall("one", "guest", 1770000000000L),
            ) }
            await("native incoming") { matches(activity.getString(R.string.wx_call_accept)).isNotEmpty() }
            tap(R.string.wx_call_accept)
            await("JS handled accept") { hub.storageManager.get(backend, "accept") != null }
            await("native call active") { matches(activity.getString(R.string.wx_call_minimize)).isNotEmpty() }
            assertEquals(JsonPrimitive("PERMISSION_DENIED"), hub.storageManager.get(backend, "replay"))
            val active = command("read")
            val callId = active.getValue("callId").jsonPrimitive.content
            assertEquals("guest", active.getValue("contactId").jsonPrimitive.content)
            assertTrue(graph.wechatStore.read(sid).chats.single().messages.isEmpty())
            screenshot("phone-external")
            tap(R.string.wx_call_minimize)
            await("JS minimized") { hub.storageManager.get(backend, "minimize") == JsonPrimitive(phone) }
            assertEquals(JsonPrimitive(true), command("read")["minimized"])
            command("expand", callId)
            await("expanded call") { command("read")["minimized"] == JsonPrimitive(false) }
            tap(R.string.wx_call_hangup)
            await("JS ended") { hub.storageManager.get(backend, "hangup") == JsonPrimitive(phone) }
            await("one completed call") { graph.wechatStore.read(sid).videoCalls.singleOrNull()?.let {
                it.id == callId && it.endedAtMillis > 0L
            } == true }
            try {
                hub.call(backend, Services.HOST_WECHAT, buildJsonObject {
                    put("action", "call.apply"); put("callToken", "expired")
                }, sid)
                fail("forged receipt")
            } catch (e: app.tellev.core.plugin.PluginException) {
                assertEquals("PERMISSION_DENIED", e.code)
            }
        } catch (e: Throwable) {
            screenshot("external-failure")
            throw e
        } finally {
            manager.setPluginEnabled(builtin, true)
            hub.profileStore.setGlobalConnection(service, old)
            if (installed) manager.uninstallPlugin(backend, keepData = false)
            graph.setWechatEnabled(enabled)
            withContext(Dispatchers.Main) { activity.finish() }
            instrument.waitForIdleSync()
            disk.deleteChatSession(sid)
            disk.deleteCharacter(key)
            graph.wechatStore.delete(sid)
            source.resolve("manifest.json").delete()
            source.resolve("main.js").delete()
            source.delete()
            restore()
        }
        Unit
    }

    /** Use a separate QuickJS synchronizer, a UI-only phone and both incoming surfaces. No provider calls. */
    @Test fun replacementPhoneGetsAutomaticSyncNativeAndJsIncomingAndSharedWallet() = runBlocking {
        check(context.packageName.endsWith(".mvuvalidation"))
        val disk = FileStDataStore(StDirectoryLayout.fromRoot(context.filesDir.toPath().resolve("st-data")))
        val key = UUID.randomUUID().toString()
        val sid = "calls-$key"
        val text = "远处响起了电话。"
        val name = "青邮验收" + key.take(5)
        disk.bootstrap()
        disk.saveCharacter(CharacterCard(key, name, firstMessage = text))
        disk.saveChatSession(ChatSession(sid, name, key, null, listOf(
            ChatMessage("one", MessageRole.Character, name, text, 1000L),
        )))
        val restore = launchValidationActivity()
        val graph = activity.graph
        val manager = graph.pluginManager
        val hub = manager.hub
        val phone = "community.phone"
        val sync = "fixture.phone-sync"
        val source = context.cacheDir.resolve("sync-$key").apply { mkdirs() }
        val original = "tellev.wechat"
        val originalEnabled = graph.wechatEnabledFlow.value
        val installed = mutableListOf<String>()
        val bindings = listOf(Services.WECHAT_UI, Services.SOCIAL_WECHAT_SYNC, Services.WECHAT_INCOMING_UI, Services.LLM_GENERATE)
        val notices = CopyOnWriteArrayList<String>()
        val events = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            hub.events.collect { if (it.sessionId == sid) notices.add(it.name) }
        }
        graph.awaitScriptHost()
        val old = hub.profileStore.activeProfile().globalConnections
        val originalOn = manager.isPluginEnabled(original)
        try {
            check(listOf(phone, sync).none { manager.getPluginManifest(it) != null })
            val image = java.io.ByteArrayOutputStream()
            val swatch = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
            swatch.eraseColor(android.graphics.Color.rgb(17, 85, 116))
            check(swatch.compress(Bitmap.CompressFormat.PNG, 100, image))
            swatch.recycle()
            val png = java.util.Base64.getEncoder().encodeToString(image.toByteArray())
            source.resolve("manifest.json").writeText("""
                {"id":"$sync","name":"Sync fixture","version":"1.0.0","main":"main.js",
                 "permissions":["storage","wechat.read","wechat.write","chat.read","chat.write","media","service.call",
                    "character.read","worldbook.read","llm.invoke","network","service.replace"],
                 "serviceSpecs":[{"name":"llm.generate","streaming":true}],
                 "provides":["social.wechat.sync","llm.generate","chat.engine","image.generate","fixture.session","social.wechat.chat"]}
            """.trimIndent())
            source.resolve("main.js").writeText("""
                module.exports = { activate(ctx) {
                  ctx.provide("fixture.session", (p,meta) => ({session:meta.sessionId}));
                  ctx.provide("social.wechat.chat", (p,meta) => {
                    if (p.action !== "contacts.generate" || p.mode !== "APPEND_NEW" ||
                        meta.sessionId !== "$sid" || meta.callerPluginId !== "$phone") throw Error("Unexpected request");
                    return {ok:true, contacts:[{id:"guide",nickname:"远舟"},{id:"duplicate",nickname:"云笺"}]};
                  });
                  ctx.provide("chat.engine", async (p,meta) => {
                    if (p.action !== "replaceText" || meta.sessionId !== "$sid") throw Error("Unexpected edit");
                    const result = await ctx.call("host.conversation", {action:"apply",command:p});
                    await ctx.storage.set("timeWriter",meta.callerPluginId);
                    return result;
                  });
                  ctx.provide("image.generate", async (p,meta) => {
                    const preview = meta.callerPluginId === "tellev.settings" && meta.sessionId === "media-test" && p.prompt === "preview";
                    if (!preview && (meta.sessionId !== "$sid" || p.prompt !== "portrait")) throw Error("Unexpected image");
                    const file = await ctx.call("host.resources",{action:"create",mime:"image/png",base64:"$png"});
                    await ctx.call("host.resources",{action:"grant",pluginId:meta.callerPluginId,handle:file.handle});
                    return {resourceHandle:file.handle};
                  });
                  ctx.provideStream('llm.generate', async (p,emit,signal,meta) => {
                    if (meta.sessionId !== '$sid' || p.apiKey || p.baseUrl) throw Error("Unexpected model request");
                    if (p.verifySession) {
                      emit({type:"done",done:true,text:meta.sessionId});
                      return;
                    }
                    await ctx.storage.set('connected',meta.sessionId);
                    emit({type:"done",done:true,text:"[文本]云笺: 我在花园里。"});
                  });
                  ctx.provide('social.wechat.sync', async (p, meta) => {
                    if (p.sessionId !== '$sid' || !p.messages.some(m => m.content === '$text')) return {synced:false};
                    const n = (await ctx.storage.get('hits') || 0) + 1;
                    const current = await ctx.call('host.wechat',{action:'read'});
                    if (current.sessionId !== p.sessionId) return {synced:false};
                    if (n === 1) {
                      await ctx.call('host.wechat',{action:'update',revision:current.revision,patch:{
                        contacts:[{id:'visitor',nickname:'云笺'}],
                        chats:[{id:'inbox',type:'single',contactId:'visitor'}],
                        nowMillis:1770000000000,wallet:{openingCents:1250},
                        pendingVideoCall:{id:'first',contactId:'visitor',createdAtMillis:1770000000000}
                      }});
                    }
                    await ctx.storage.set('consumer',meta.callerPluginId);
                    await ctx.storage.set('hits',n);
                    return {synced:true};
                  });
                }};
            """.trimIndent())
            graph.setWechatEnabled(true)
            val first = example(phone).use { manager.installZip(it, autoEnable = false) }
            installed += phone
            val second = manager.installDirectory(source.toPath(), autoEnable = false)
            installed += sync
            for (result in listOf(first, second)) {
                hub.permissionStore.grantAll(result.manifest.id, result.manifest.permissions)
                manager.setPluginEnabled(result.manifest.id, true)
            }
            hub.profileStore.setGlobalConnection(Services.LLM_GENERATE, sync)
            hub.profileStore.setGlobalConnection(Services.SOCIAL_WECHAT_SYNC, sync)
            hub.profileStore.setGlobalConnection(Services.WECHAT_UI, phone)
            manager.setPluginEnabled(original, false)
            await("page and synchronizer") {
                hub.resolveProviderId(Services.WECHAT_UI) == phone &&
                    hub.resolveProviderId(Services.SOCIAL_WECHAT_SYNC, phone) == sync
            }
            activateStory(key, sid)
            await("automatic sync") { hub.storageManager.get(sync, "consumer") == JsonPrimitive(phone) }
            await("first incoming") { matches(activity.getString(R.string.wx_call_decline)).isNotEmpty() }
            screenshot("phone-native")
            tap(R.string.wx_call_decline)
            await("native rejection persisted") {
                val state = graph.wechatStore.read(sid)
                state.pendingVideoCall == null && state.chats.singleOrNull()?.messages?.isNotEmpty() == true
            }
            hub.profileStore.setGlobalConnection(Services.WECHAT_INCOMING_UI, phone)
            await("incoming provider") { hub.resolveProviderId(Services.WECHAT_INCOMING_UI) == phone }
            suspend fun call(action: String, extras: JsonObjectBuilder.() -> Unit = {}) =
                hub.call(phone, Services.HOST_WECHAT, buildJsonObject {
                    put("action", action); put("sessionId", sid); extras()
                }, sid).jsonObject
            val revision = call("read").getValue("revision")
            call("update") {
                put("revision", revision)
                putJsonObject("patch") { putJsonObject("pendingVideoCall") {
                    put("id", "second"); put("contactId", "visitor"); put("createdAtMillis", 1770000001000L)
                } }
            }
            await("JS incoming") { view()?.let { evaluate(it,
                "window.tellev?.plugin.params.pendingId === 'second' && document.getElementById('decline')?.disabled === false")
            } == "true" }
            screenshot("phone-incoming")
            evaluate(view()!!, "document.getElementById('decline').click()")
            await("JS rejection persisted") {
                val state = graph.wechatStore.read(sid)
                view() == null && state.pendingVideoCall == null && state.chats.single().messages.size == 2
            }
            assertTrue(Events.WECHAT_CALL_CHANGED in notices && Events.WECHAT_WALLET_CHANGED in notices)
            tap(R.string.nav_tab_wechat)
            await("JS phone shares wallet") { view()?.let { evaluate(it,
                "document.getElementById('balance')?.textContent.includes('12.50')") } == "true" }
            screenshot("phone-wallet")
            val page = checkNotNull(view())
            evaluate(page, """
                (() => {
                  const opts = {sessionId:"$sid"};
                  tellev.call("fixture.session",{},opts).then(v=>window.receivedSession=v.session);
                  tellev.stream("llm.generate",{verifySession:true},{onChunk:chunk=>window.streamSession=chunk.text},opts);
                  return true;
                })()
            """.trimIndent())
            await("WebView RPC and stream share explicit session") {
                evaluate(page, "window.receivedSession === '$sid' && window.streamSession === '$sid'") == "true"
            }
            val hits = hub.storageManager.get(sync, "hits")!!.jsonPrimitive.int
            evaluate(view()!!, "document.getElementById('sync').click()")
            await("manual sync routed") { hub.storageManager.get(sync, "hits")!!.jsonPrimitive.int > hits }
            assertTrue(!manager.isPluginEnabled(original))
            assertEquals(1250L, graph.wechatStore.read(sid).wallet!!.openingCents)
            evaluate(checkNotNull(view()), "window.tellev.ui.close()")
            await("phone page left") { view() == null }
            val current = call("read").getValue("revision")
            call("update") {
                put("revision", current)
                putJsonObject("patch") { putJsonObject("pendingVideoCall") {
                    put("id", "third"); put("contactId", "visitor"); put("createdAtMillis", 1770000002000L)
                } }
            }
            suspend fun presented(check: String) = view(top = true)?.let { evaluate(it, check) } == "true"
            suspend fun press(id: String) {
                evaluate(checkNotNull(view(top = true)), "document.getElementById('$id').click()")
            }
            await("JS call to accept") {
                presented("window.tellev?.plugin.params.pendingId === 'third' && document.getElementById('answer')?.disabled === false")
            }
            press("answer")
            await("connected call appears in selected phone") {
                presented("document.getElementById('live')?.hidden === false && document.getElementById('liveName')?.textContent === '云笺'")
            }
            await("offline opening turn") { hub.storageManager.get(sync, "connected") == JsonPrimitive(sid) }
            suspend fun live() = hub.call(phone, Services.WECHAT_CALL, buildJsonObject {
                put("action", "read"); put("sessionId", sid)
            }, sid).jsonObject
            val callId = live().getValue("callId").jsonPrimitive.content
            screenshot("phone-active")
            press("minCall")
            await("minimized") { live()["minimized"] == JsonPrimitive(true) && presented("document.getElementById('live').classList.contains('compact')") }
            press("minCall")
            await("expanded") { live()["minimized"] == JsonPrimitive(false) && presented("!document.getElementById('live').classList.contains('compact')") }
            press("muteCall")
            await("muted") { live()["muted"] == JsonPrimitive(true) }
            press("endCall")
            await("ended in same story") {
                val saved = graph.wechatStore.read(sid)
                saved.pendingVideoCall == null && saved.videoCalls.any { it.id == callId && it.endedAtMillis > 0L } &&
                    presented("document.getElementById('live').hidden")
            }
            verifyClockAndAvatar(disk, sid, phone, sync)
            verifySettingsPreview(sync)
            hub.permissionStore.revoke(phone, PluginPermission.WECHAT_WRITE)
            try {
                call("sync")
                error("revoked phone still synchronized")
            } catch (failure: app.tellev.core.plugin.PluginException) {
                assertEquals("PERMISSION_DENIED", failure.code)
            }
        } catch (error: Throwable) {
            screenshot("phone-failure")
            throw AssertionError("events=" + notices.takeLast(10) + ", failure=" + error.message, error)
        } finally {
            events.cancelAndJoin()
            if (originalOn) manager.setPluginEnabled(original, true)
            bindings.forEach { hub.profileStore.setGlobalConnection(it, old[it]) }
            installed.asReversed().forEach { manager.uninstallPlugin(it, keepData = false) }
            graph.setWechatEnabled(originalEnabled)
            withContext(Dispatchers.Main) { activity.finish() }
            instrument.waitForIdleSync()
            disk.deleteChatSession(sid)
            disk.deleteCharacter(key)
            graph.wechatStore.delete(sid)
            source.resolve("manifest.json").delete()
            source.resolve("main.js").delete()
            source.delete()
            restore()
        }
        Unit
    }

    private suspend fun verifySettingsPreview(tools: String) {
        val graph = activity.graph
        val hub = graph.pluginHub
        val actor = "tellev.settings"
        val service = Services.IMAGE_GENERATE
        val previous = hub.profileStore.activeProfile().consumerConnections[actor]?.get(service)
        val owner = ViewModelStore()
        val layout = graph.dataStore.layout
        val records = MediaGenerationStore(layout)
        try {
            hub.profileStore.setConsumerConnection(actor, service, tools)
            val editor = withContext(Dispatchers.Main) {
                val factory = SettingsViewModelFactory(
                    graph.dataStore, graph.providerRegistry, graph.secretStore, graph.appPreferences,
                    graph.themeModeFlow, graph.themeAccentFlow, graph.chatBubbleAlphaFlow,
                    graph.chatFontSizeSpFlow, graph.chatImmersiveFlow, graph.interfaceStyleFlow, hub,
                )
                ViewModelProvider(owner, factory)[SettingsViewModel::class.java].also {
                    assertTrue(it.mediaTestReady("image", false))
                    it.runMediaTest("preview", "image")
                }
            }
            val saved = withTimeout(10_000) { editor.mediaTestRun.first { it?.running == false }?.record }!!
            try {
                assertEquals(saved.error, MediaGenStatus.DONE, saved.status)
                assertEquals("png", saved.format)
                assertTrue(records.read(saved.sessionId).any { it.id == saved.id })
                assertTrue(layout.root.resolve(checkNotNull(saved.relativePath)).toFile().isFile)
            } finally {
                records.remove(saved.sessionId, saved.id)
                saved.relativePath?.let { path ->
                    val file = layout.root.resolve(path).normalize()
                    if (file.parent == layout.userImages && file.fileName.toString().startsWith("mag-")) {
                        java.nio.file.Files.deleteIfExists(file)
                    }
                }
            }
        } finally {
            withContext(Dispatchers.Main) { owner.clear() }
            hub.profileStore.setConsumerConnection(actor, service, previous)
        }
    }

    private suspend fun verifyClockAndAvatar(disk: FileStDataStore, sid: String, phone: String, tools: String) {
        val graph = activity.graph
        val hub = graph.pluginHub
        val before = hub.profileStore.activeProfile().consumerConnections[phone].orEmpty()
        val media = graph.sharedMediaSettingsStore
        check(media.loadForEdit().enabled)
        val stale = mutableSetOf<String>()
        suspend fun request(service: String, action: String, extra: JsonObjectBuilder.() -> Unit = {}) =
            hub.call(phone, service, buildJsonObject {
                put("sessionId", sid); put("action", action); extra()
            }, sid).jsonObject
        try {
            hub.profileStore.setConsumerConnection(phone, Services.CHAT_ENGINE, tools)
            hub.profileStore.setConsumerConnection(phone, Services.IMAGE_GENERATE, tools)
            val time = 1770037200000L
            val original = disk.readChatSession(sid).messages.first()
            val snapshot = request(Services.WECHAT_CLOCK, "read")
            suspend fun set(millis: Long, tag: Boolean) = request(Services.WECHAT_CLOCK, "set") {
                put("millis", millis)
                put("targetVersion", snapshot.getValue("targetVersion"))
                put("writeStory", tag)
            }
            assertEquals(JsonPrimitive(false), set(time - 60_000, false)["written"])
            assertEquals(original, disk.readChatSession(sid).messages.first())
            assertEquals(JsonPrimitive(true), set(time, true)["written"])
            assertEquals(JsonPrimitive(phone), hub.storageManager.get(tools, "timeWriter"))
            val changed = disk.readChatSession(sid).messages.first()
            assertTrue(changed.content.startsWith(original.content))
            assertEquals(time, app.tellev.core.wechat.WechatReplyParser.extractCurrentTime(changed.content))
            assertEquals(changed.content, changed.swipes[changed.swipeIndex])
            await("live clock target refreshed") { graph.liveChatState.current().session?.messages?.firstOrNull()?.content == changed.content }
            try {
                set(time + 60_000, true)
                fail("stale clock version")
            } catch (e: app.tellev.core.plugin.PluginException) {
                assertEquals("CONFLICT", e.code)
            }
            assertEquals(time, graph.wechatStore.read(sid).nowMillis)
            assertEquals(JsonPrimitive(true), request(Services.WECHAT_AVATAR, "ready")["ready"])
            val result = request(Services.WECHAT_AVATAR, "generate") {
                put("contactId", "visitor")
                put("prompt", "portrait")
            }
            assertEquals(JsonPrimitive(true), result["ok"])
            assertFalse("avatars/" in result.toString())
            val visitor = graph.wechatStore.read(sid).contacts.single { it.id == "visitor" }
            stale.add(visitor.avatarPath)
            stale.add(visitor.avatarOriginalPath)
            assertEquals("portrait", visitor.avatarPrompt)
            assertEquals(2, stale.size)
            assertTrue(stale.all { it.startsWith("user/avatars/") && disk.layout.root.resolve(it).toFile().isFile })
            for (full in listOf(false, true)) {
                val row = request(Services.HOST_WECHAT, "media.read") {
                    put("kind", "avatar"); put("contactId", "visitor"); put("original", full)
                }
                assertTrue(row["handle"]!!.jsonPrimitive.content.startsWith("res://"))
            }
            hub.profileStore.setConsumerConnection(phone, Services.WECHAT_CHAT, tools)
            val contacts = request(Services.HOST_WECHAT, "read")
            val proposal = request(Services.HOST_WECHAT, "contacts.generate") { put("mode", "APPEND_NEW") }
            assertNull(graph.wechatStore.read(sid).contact("guide"))
            val applied = request(Services.HOST_WECHAT, "contacts.merge") {
                put("mode", "APPEND_NEW")
                put("revision", contacts.getValue("revision"))
                put("contacts", proposal.getValue("contacts"))
            }
            assertEquals(JsonPrimitive(1), applied["applied"])
            val data = graph.wechatStore.read(sid)
            assertEquals("远舟", data.contact("guide")?.nickname)
            assertEquals(visitor, data.contact("visitor"))
            assertNull(data.contact("duplicate"))
            hub.permissionStore.revoke(phone, PluginPermission.MEDIA)
            try {
                request(Services.WECHAT_AVATAR, "ready")
                fail("revoked media")
            } catch (e: app.tellev.core.plugin.PluginException) {
                assertEquals("PERMISSION_DENIED", e.code)
            }
        } finally {
            for (service in listOf(Services.CHAT_ENGINE, Services.IMAGE_GENERATE, Services.WECHAT_CHAT)) {
                hub.profileStore.setConsumerConnection(phone, service, before[service])
            }
            if (stale.isNotEmpty()) {
                graph.wechatStore.patch(sid) { data ->
                    data.copy(contacts = data.contacts.map { it.copy(avatarPath = "", avatarOriginalPath = "") })
                }
                graph.wechatStore.pruneMedia(stale)
            }
        }
    }

    private suspend fun verifySocialNotification(disk: FileStDataStore, sid: String) {
        val manager = activity.graph.pluginManager
        val hub = manager.hub
        val social = "community.mini-social"
        check(manager.getPluginManifest(social) == null)
        val install = example(social).use { manager.installZip(it, autoEnable = true) }
        try {
            assertEquals(social, install.manifest.id)
            val permission = PluginPermission.PROMPT_MODIFY
            val stage = PipelineStages.PROMPT_WORLDBOOK
            val input = buildJsonObject { put("sessionId", sid); put("injections", JsonArray(emptyList())) }
            hub.permissionStore.grant(social, PluginPermission.CHAT_READ)
            hub.storageManager.setSessionValue(social, sid, "social", Json.parseToJsonElement("""
                {"contacts":[{"name":"海风"}],"moments":[],"messages":[{"sender":"我","text":"灯塔见"}]}
            """.trimIndent()))
            assertFalse(hub.runPipeline(stage, input).toString().contains("灯塔见"))
            hub.permissionStore.grant(social, permission)
            assertTrue(hub.runPipeline(stage, input).toString().contains("灯塔见"))
            hub.permissionStore.revoke(social, permission)
            assertFalse(hub.runPipeline(stage, input).toString().contains("灯塔见"))
            disk.saveChatSession(ChatSession(sid, "远洋", null, null, emptyList()))
            suspend fun call(input: String) = hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER,
                Services.HOST_CONVERSATION, Json.parseToJsonElement(input).jsonObject).jsonObject
            val rev = call("""{"action":"history","sessionId":"$sid"}""").getValue("revision")
            call("""{"action":"message.append","sessionId":"$sid","revision":$rev,"name":"海风","role":"character","content":"夜航船已到港。"}""")
            tap("海风 同步了一条剧情动态")
            await("open social activity in original conversation") {
                val page = view() ?: return@await false
                evaluate(page, "window.tellev?.plugin.params.sessionId") == JsonPrimitive(sid).toString() &&
                    evaluate(page, "document.getElementById('pageTitle')?.textContent === '轻聊 · 动态' && " +
                        "document.getElementById('view')?.textContent.includes('夜航船已到港。')") == "true"
            }
            screenshot("social")
            closePage()
        } finally {
            manager.uninstallPlugin(social, keepData = false)
            if (disk.listChatSessionSummaries().any { it.id == sid }) disk.deleteChatSession(sid)
        }
    }

    private suspend fun select(from: Int, to: Int) {
        val selection = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, from)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, to)
        }
        // Android can report the selection before dispatching IME insets. Do not
        // tap a moving or outgoing node. Verify the selection again after layout.
        var bounds: Rect? = null
        var stableSince = 0L
        await("editor selection $from..$to") {
            val field = editor() ?: return@await false
            if (field.textSelectionStart != from || field.textSelectionEnd != to) {
                bounds = null
                field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection)
                return@await false
            }
            val chip = matches("插入场记").singleOrNull() ?: return@await false
            val position = Rect().also(chip::getBoundsInScreen)
            if (position.isEmpty || position != bounds) {
                bounds = position
                stableSince = SystemClock.uptimeMillis()
                return@await false
            }
            SystemClock.uptimeMillis() - stableSince >= 450
        }
    }

    private fun example(pluginId: String): java.io.InputStream {
        val assets = instrument.context.assets
        if (args.getString("packagedExample") == "true") return assets.open("$pluginId.tvplugin")
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            val entries = when (pluginId) {
                "community.phone" -> listOf("manifest.json", "index.html", "phone.js")
                "community.alt-shell" -> listOf("manifest.json", "ui/index.html")
                else -> listOf("manifest.json", "main.js", "ui/index.html")
            }
            for (file in entries) {
                zip.putNextEntry(ZipEntry(file))
                assets.open(pluginId.replace('.', '-') + "/" + file).use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        return bytes.toByteArray().inputStream()
    }

    private fun nodes(): List<AccessibilityNodeInfo> = buildList {
        fun visit(node: AccessibilityNodeInfo) {
            if (node.isVisibleToUser) add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        instrument.uiAutomation.rootInActiveWindow?.let(::visit)
    }

    private fun editor() = nodes().firstOrNull { it.isEditable && it.refresh() }
    private fun matches(text: String) = nodes().filter { it.text?.toString() == text || it.contentDescription?.toString() == text }
    private suspend fun tap(resource: Int) = tap(activity.getString(resource))
    private suspend fun tap(label: String) {
        var target: AccessibilityNodeInfo? = null
        await("tap " + label) {
            target = matches(label).firstOrNull { it.refresh() && it.isVisibleToUser }
            target != null
        }
        val leaf = checkNotNull(target)
        val node = generateSequence(leaf) { it.parent }.firstOrNull { it.isClickable } ?: leaf
        if (!node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            val bounds = Rect().also(node::getBoundsInScreen)
            val command = "input tap " + bounds.centerX() + " " + bounds.centerY()
            ParcelFileDescriptor.AutoCloseInputStream(instrument.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
        }
        instrument.waitForIdleSync()
        delay(150)
    }

    private suspend fun view(top: Boolean = false): WebView? = withContext(Dispatchers.Main) {
        fun find(v: View): WebView? {
            if (v is WebView) return v
            if (v is ViewGroup) {
                val indices = 0 until v.childCount
                for (i in if (top) indices.reversed() else indices) find(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        find(activity.window.decorView)
    }

    private suspend fun evaluate(view: WebView, code: String): String {
        return withContext(Dispatchers.Main) {
            if (!view.isAttachedToWindow) return@withContext "null"
            val result = CompletableDeferred<String>()
            // Closing a page or accepting a call can detach its WebView before Chromium
            // delivers the callback. The next assertion still checks the actual destination.
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) { result.complete("null") }
            }
            view.addOnAttachStateChangeListener(listener)
            try {
                view.evaluateJavascript(code) { result.complete(it ?: "null") }
                withTimeout(4_000) { result.await() }
            } finally {
                view.removeOnAttachStateChangeListener(listener)
            }
        }
    }

    private suspend fun page(slot: String? = null) {
        await("open page " + slot) {
            val web = view() ?: return@await false
            evaluate(web, "document.getElementById('status')?.textContent.includes('幕')") == "true"
        }
        if (slot != null) assertEquals(JsonPrimitive(slot).toString(), evaluate(view()!!, "window.tellev.plugin.params.slot"))
    }

    private suspend fun closePage() {
        evaluate(view()!!, "window.tellev.ui.close()")
        await("close page") { view() == null }
    }

    private suspend fun await(label: String, predicate: suspend () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < deadline) {
            // A cached virtual Compose node can keep the previous text even after the IME
            // and the screen show the replacement. Read the current window on every poll.
            if (android.os.Build.VERSION.SDK_INT >= 34) instrument.uiAutomation.clearCache()
            if (predicate()) return
            delay(100)
        }
        error(label + " — " + nodes().mapNotNull { it.text ?: it.contentDescription }.joinToString(" | ").take(750))
    }

    private fun screenshot(name: String) {
        if (args.getString("captureRound7") != "true" && args.getString("captureRound8") != "true") return
        SystemClock.sleep(320)
        val shot = instrument.uiAutomation.takeScreenshot() ?: return
        context.cacheDir.resolve("slot-" + name + ".png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shot.recycle()
    }
}
