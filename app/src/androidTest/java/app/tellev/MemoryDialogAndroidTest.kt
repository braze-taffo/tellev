package app.tellev

import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.core.extension.awaitScriptHost
import app.tellev.core.memory.MemoryDocument
import app.tellev.core.memory.MemoryMode
import app.tellev.core.memory.MemoryRecord
import app.tellev.core.memory.withMemoryMode
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.feature.chat.ChatUiState
import app.tellev.feature.chat.ChatViewModel
import app.tellev.feature.chat.ChatViewModelFactory
import app.tellev.feature.chat.MemoryChatDialogs
import app.tellev.feature.chat.parseMemoryRecordsFromJson
import app.tellev.ui.theme.TellevTheme
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Test

class MemoryDialogAndroidTest {
    @Test fun automaticManualAndUnavailableSourcesHaveDifferentLabels() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        check(context.packageName.endsWith(".mvuvalidation"))
        val graph = TellevGraph.create(context)
        graph.awaitScriptHost()
        val activity = instrument.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val id = UUID.randomUUID().toString()
        val session = ChatSession(id, "约定", "memory-fixture", null, listOf(
            ChatMessage("q", MessageRole.User, "我", "明天几点见？", 1L),
            ChatMessage("a", MessageRole.Character, "小林", "下午三点，老地方。", 2L),
        )).withMemoryMode(MemoryMode.ARCHIVE)
        val store = graph.sharedMemoryService.store
        try {
            graph.dataStore.saveChatSession(session)
            store.write(id, MemoryDocument(mode = MemoryMode.ARCHIVE.name, records = listOf(
                MemoryRecord("missing", "地点", "街角的咖啡馆", sourceIds = listOf("missing-message")),
                MemoryRecord("manual", "备注", "记得带上画册", manual = true),
                MemoryRecord("auto", "约定", "明天下午三点见面", sourceIds = listOf("q", "a")),
            )))
            val status = graph.pluginHub.call("tellev.chat-engine", Services.MEMORY_STATUS,
                buildJsonObject { put("sessionId", id) }, sessionId = id)
            val records = checkNotNull(parseMemoryRecordsFromJson(status.jsonObject.getValue("records").jsonArray))
            val state = ChatUiState(currentSession = session, messages = session.messages, memoryPluginEnabled = true,
                memoryRecords = records)
            withContext(Dispatchers.Main) {
                val factory = ChatViewModelFactory(graph.dataStore, graph.providerRegistry, graph.promptEngine,
                    graph.secretStore, graph.extensionHost, graph.permissionManager, pluginHub = graph.pluginHub,
                    sharedMemoryService = graph.sharedMemoryService)
                val vm = ViewModelProvider(activity, factory)[ChatViewModel::class.java]
                activity.setContent { TellevTheme { MemoryChatDialogs(state, vm, showManager = true) {} } }
            }
            val expected = listOf("我: 明天几点见？ / 小林: 下午三点，老地方。",
                activity.getString(R.string.chat_memory_source_manual),
                activity.getString(R.string.chat_memory_source_unavailable))
            withTimeout(10_000) {
                while (true) {
                    val texts = mutableListOf<String>()
                    fun visit(node: AccessibilityNodeInfo?) {
                        if (node == null) return
                        node.text?.let { texts.add(it.toString()) }
                        for (index in 0 until node.childCount) visit(node.getChild(index))
                    }
                    visit(instrument.uiAutomation.rootInActiveWindow)
                    if (expected.all { label -> texts.count { label in it } == 1 }) break
                    delay(100)
                }
            }
            if (InstrumentationRegistry.getArguments().getString("captureMemory") == "true") {
                instrument.uiAutomation.waitForIdle(200, 2_000)
                val image = checkNotNull(instrument.uiAutomation.takeScreenshot())
                try {
                    context.cacheDir.resolve("memory-sources.png").outputStream().use {
                        check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally { image.recycle() }
            }
        } finally {
            withContext(Dispatchers.Main) { activity.finish() }
            store.delete(id)
            graph.dataStore.deleteChatSession(id)
        }
    }
}
