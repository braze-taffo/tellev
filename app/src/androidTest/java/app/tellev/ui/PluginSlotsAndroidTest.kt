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
import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.MainActivity
import app.tellev.R
import app.tellev.core.extension.awaitScriptHost
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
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
            for (file in listOf("manifest.json", "main.js", "ui/index.html")) {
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

    private suspend fun view(): WebView? = withContext(Dispatchers.Main) {
        fun find(v: View): WebView? {
            if (v is WebView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        find(activity.window.decorView)
    }

    private suspend fun evaluate(view: WebView, code: String): String {
        val result = CompletableDeferred<String>()
        withContext(Dispatchers.Main) { view.evaluateJavascript(code) { result.complete(it ?: "null") } }
        return withTimeout(4_000) { result.await() }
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
        if (args.getString("captureRound7") != "true") return
        SystemClock.sleep(320)
        val shot = instrument.uiAutomation.takeScreenshot() ?: return
        context.cacheDir.resolve("slot-" + name + ".png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shot.recycle()
    }
}
