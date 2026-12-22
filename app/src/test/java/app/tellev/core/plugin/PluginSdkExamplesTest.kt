package app.tellev.core.plugin

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.PipelineStages
import app.tellev.core.plugin.PluginPlatformConstants.Slots
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginSdkExamplesTest {
    @get:Rule val temp = TemporaryFolder()

    private val skill get() = examplePlugin("community-story-markers").parent.parent.parent.resolve("skills/tellev-plugin-developer")
    private fun snippet(guide: String, language: String): String =
        skill.resolve("references/$guide.md").toFile().readText().replace("\r\n", "\n")
            .substringAfter("```$language\n", "").substringBefore("\n```").also { require(it.isNotBlank()) }

    @Test fun actualSkillSnippetsLoadAndHandleClicksEventsAndMessages() = runBlocking {
        val manager = temp.pluginFixture().manager
        val hub = manager.hub
        val dir = temp.newFolder()
        val manifest = dir.resolve("manifest.json")
        val code = dir.resolve("main.js")
        manifest.writeText(snippet("api", "json"))
        code.writeText(snippet("api", "js"))
        val id = manager.installDirectory(dir.toPath(), autoEnable = true).manifest.id
        val grants = hub.permissionStore
        try {
            val message = ChatMessage("m", MessageRole.User, "Reader", "hello", 1L)
            fun saved() = hub.postMessageEvent(Events.CHAT_MESSAGE_SAVED, "test", message)
            saved()
            assertNull(hub.storageManager.get(id, "saved"))
            grants.grant(id, PluginPermission.CHAT_READ)
            saved()
            withTimeout(2_000) { while (hub.storageManager.get(id, "saved") != JsonPrimitive(1)) delay(10) }
            val result = hub.invokeUiContribution(id, "cue")
            assertEquals("【场景】 ", result.insertText)
            assertEquals("已保存 1 次", result.toast)
            assertTrue(hub.uiContributionsForSlot(Slots.CHAT_INPUT_TOOLS).any { it.pluginId == id })
            manager.setPluginEnabled(id, false)
            code.writeText(snippet("ui", "js"))
            manager.installDirectory(dir.toPath(), autoEnable = true)
            assertEquals("【场景】 ", hub.invokeUiContribution(id, "cue").insertText)
            assertTrue(hub.uiContributionsForSlot(Slots.CHAT_INPUT_TOP).any { it.pluginId == id })
            code.writeText(snippet("events", "js"))
            manifest.writeText(manifest.readText().replace("\"chat.read\"", "\"chat.read\", \"chat.write\""))
            val update = manager.installDirectory(dir.toPath(), autoEnable = true)
            assertTrue(update.isUpgrade)
            grants.grantAll(id, update.manifest.permissions)
            val raw = "[[scene]][[star]]"
            val processed = hub.processMessageText(PipelineStages.MESSAGE_BEFORE_SEND, raw, "story", "floor", "user")
            assertEquals("【场景】[[star]]", processed)
            assertEquals("【场景】★", hub.processMessageText(PipelineStages.MESSAGE_RENDER, processed, "story", "floor", "user"))
            assertTrue(hub.uiContributionsSnapshot.value.none { it.pluginId == id })
        } finally {
            manager.uninstallPlugin(id, keepData = false)
        }
    }

    @Test fun upgradePublishesLifecycleOnceAndRestartKeepsRevokedCapabilitiesDormant() = runBlocking {
        val first = temp.pluginFixture()
        val manager = first.manager
        val hub = manager.hub
        val events = CopyOnWriteArrayList<String>()
        val spy = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            hub.events.collect { if (it.name.startsWith("plugin.") && it.payload["pluginId"] == JsonPrimitive(MARKERS)) events.add(it.name) }
        }
        val source = examplePlugin("community-story-markers")
        try {
            manager.installDirectory(source, autoEnable = true)
            assertTrue(manager.installDirectory(source, autoEnable = true).isUpgrade)
            assertEquals(listOf(Events.PLUGIN_INSTALLED, Events.PLUGIN_ENABLED, Events.PLUGIN_DISABLED,
                Events.PLUGIN_INSTALLED, Events.PLUGIN_ENABLED), events.toList())
            assertEquals(11, hub.uiContributionsSnapshot.value.count { it.pluginId == MARKERS })
            hub.emit(MARKERS, "markers.advance")
            assertEquals(JsonPrimitive(2), hub.storageManager.get(MARKERS, "act"))
            val withheld = setOf(PluginPermission.UI_REGISTER, PluginPermission.EVENTS, PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE)
            withheld.forEach { hub.permissionStore.revoke(MARKERS, it) }
            // Re-open the same profile with the plugin enabled but all four grants withheld.
            hub.disposePlugin(MARKERS)
            val next = PluginRound2ArchitectureTest().createFullFixture(first.root).manager
            next.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(next))
            try {
                assertTrue(next.isPluginRunning(MARKERS))
                assertTrue(next.hub.uiContributionsSnapshot.value.none { it.pluginId == MARKERS })
                assertFalse(next.hub.hasPipelineHandlers(PipelineStages.MESSAGE_RENDER))
                assertFalse(next.hub.canReceiveEvent(MARKERS, Events.CHAT_MESSAGE_SAVED))
                withheld.forEach { next.hub.permissionStore.grant(MARKERS, it) }
                assertEquals(11, next.hub.uiContributionsSnapshot.value.count { it.pluginId == MARKERS })
                assertTrue(next.hub.hasPipelineHandlers(PipelineStages.MESSAGE_RENDER))
                next.hub.emit(MARKERS, "markers.advance")
                assertEquals(JsonPrimitive(3), next.hub.storageManager.get(MARKERS, "act"))
            } finally {
                next.setPluginEnabled(MARKERS, false)
            }
        } finally {
            spy.cancelAndJoin()
            manager.setPluginEnabled(MARKERS, false)
        }
    }
}
