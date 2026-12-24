package app.tellev.core.plugin

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.PipelineStages as Stages
import app.tellev.core.plugin.PluginPlatformConstants.Slots
import app.tellev.core.plugin.builtin.OfficialBuiltinPlugins
import app.tellev.core.provider.ProviderAdapter
import app.tellev.core.provider.ProviderRegistry
import app.tellev.feature.chat.insertPluginText
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal const val MARKERS = "community.story-markers"

internal fun examplePlugin(name: String): Path =
    listOf(Path.of("examples/plugins"), Path.of("../examples/plugins"), Path.of("../../examples/plugins"))
        .first { Files.isDirectory(it) }.resolve(name).toAbsolutePath().normalize()

internal suspend fun TemporaryFolder.pluginFixture(vararg adapters: ProviderAdapter): PluginRound2ArchitectureTest.FullPlatformFixture {
    val fixture = PluginRound2ArchitectureTest().createFullFixture(
        newFolder().toPath(), providerRegistry = ProviderRegistry(adapters.toList()),
    )
    fixture.dataStore.bootstrap()
    fixture.manager.bootstrap(OfficialBuiltinPlugins.officialDefaultProfile(fixture.manager))
    return fixture
}

class PluginContractTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun installedExampleUsesAllSlotsAndGrantsWithoutRestart() = runBlocking {
        val manager = temp.pluginFixture().manager
        val hub = manager.hub
        val permissions = hub.permissionStore
        val events = CopyOnWriteArrayList<PluginEvent>()
        val collect = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { hub.events.collect { events.add(it) } }
        val message = ChatMessage("floor", MessageRole.User, "Reader", "quoted", 1L)
        val source = PluginSlotContext("story", "character")
        fun slot(name: String) = hub.uiContributionsForSlot(name).single { it.pluginId == MARKERS }
        var opened: Triple<String, String, JsonObject>? = null
        suspend fun click(name: String): PluginUiActionResult? {
            var result: PluginUiActionResult? = null
            hub.performSlotAction(slot(name), source, message.takeIf { name.startsWith("chat.message.") },
                open = { id, path, payload -> opened = Triple(id, path, payload) }, feedback = { result = it })
            return result
        }
        try {
            val install = manager.installDirectory(examplePlugin("community-story-markers"), autoEnable = true)
            assertTrue(manager.plugins.value.toString(), manager.isPluginRunning(MARKERS))
            val slots = hub.uiContributionsSnapshot.value.filter { it.pluginId == MARKERS }.map { it.contribution.slot }
            assertEquals(setOf(Slots.APP_NAVIGATION, Slots.APP_SETTINGS, Slots.APP_OVERLAY, Slots.CHAT_HEADER,
                Slots.CHAT_INPUT_TOP, Slots.CHAT_INPUT_TOOLS, Slots.CHAT_MESSAGE_BEFORE, Slots.CHAT_MESSAGE_AFTER,
                Slots.CHAT_MESSAGE_MENU, Slots.CHAT_BACKGROUND, Slots.CHARACTER_DETAIL), slots.toSet())
            assertEquals(11, slots.size)
            assertFalse(hub.hasPipelineHandlers(Stages.REGEX_APPLY))
            assertNull(click(Slots.CHAT_MESSAGE_AFTER)?.insertText)
            assertEquals(setOf("slot", "contributionId"), source.payload(hub, slot(Slots.CHAT_MESSAGE_MENU), message).keys)
            assertEquals("[[scene]] ", click(Slots.CHAT_INPUT_TOP)?.insertText)
            permissions.grantAll(MARKERS, install.manifest.permissions)
            assertTrue(hub.hasPipelineHandlers(Stages.MESSAGE_RENDER))
            assertEquals("「quoted」", click(Slots.CHAT_MESSAGE_AFTER)?.insertText)
            click(Slots.CHAT_MESSAGE_MENU)
            assertEquals(JsonPrimitive("floor"), hub.storageManager.get(MARKERS, "bookmark")?.jsonObject?.get("messageId"))
            click(Slots.CHAT_MESSAGE_BEFORE)
            assertEquals(JsonPrimitive("floor"), opened!!.third["messageId"])
            assertFalse("content" in opened!!.third)
            click(Slots.CHARACTER_DETAIL)
            assertEquals(JsonPrimitive("character"), opened!!.third["characterId"])
            click(Slots.CHAT_HEADER)
            assertEquals(Triple(MARKERS, "ui/index.html", buildJsonObject {}), opened)
            click(Slots.CHAT_INPUT_TOOLS)
            assertEquals(JsonPrimitive(2), hub.storageManager.get(MARKERS, "act"))
            assertEquals(setOf("slot", "contributionId"), events.single { it.name == "markers.advance" }.payload.keys)
            val banner = async(start = CoroutineStart.UNDISPATCHED) { hub.notifications.first() }
            click(Slots.APP_OVERLAY)
            assertEquals("ui/index.html", withTimeout(3_000) { banner.await() }.actionPage)
            assertTrue(events.filter { it.name == Events.UI_NOTIFICATION }.all { it.payload.keys == setOf("id", "pluginId") && it.sessionId == null })
            assertEquals(2, events.count { it.name == Events.UI_NOTIFICATION })
            val rev = hub.renderRevision.value
            hub.invokeUiContribution(MARKERS, "toggle")
            assertTrue(hub.renderRevision.value > rev)
            assertEquals("[[star]]", hub.processMessageText(Stages.MESSAGE_RENDER, "[[star]]", "story", "floor", "user"))
            val config = events.single { it.name == Events.CONFIG_CHANGED && it.payload["pluginId"] == JsonPrimitive(MARKERS) }
            assertEquals(setOf("pluginId", "key"), config.payload.keys)
            hub.storageManager.setConfig(MARKERS, hub.storageManager.getConfig(MARKERS))
            assertEquals(1, events.count { it.name == Events.CONFIG_CHANGED && it.payload["pluginId"] == JsonPrimitive(MARKERS) })
            val old = slot(Slots.APP_NAVIGATION)
            permissions.revoke(MARKERS, PluginPermission.UI_REGISTER)
            assertTrue(hub.uiContributionsSnapshot.value.none { it.pluginId == MARKERS })
            assertTrue(runCatching { hub.performSlotAction(old, source, null, { _, _, _ -> fail() }) { fail() } }.exceptionOrNull() is PluginException)
            permissions.grant(MARKERS, PluginPermission.UI_REGISTER)
            assertEquals(11, hub.uiContributionsSnapshot.value.count { it.pluginId == MARKERS })
            manager.setPluginEnabled(MARKERS, false)
            assertFalse(hub.hasPipelineHandlers(Stages.MESSAGE_RENDER))
            assertTrue(hub.uiContributionsSnapshot.value.none { it.pluginId == MARKERS })
            manager.uninstallPlugin(MARKERS, keepData = false)
            assertEquals(listOf(Events.PLUGIN_INSTALLED, Events.PLUGIN_ENABLED, Events.PLUGIN_DISABLED, Events.PLUGIN_UNINSTALLED),
                events.filter { it.name.startsWith("plugin.") }.map { it.name })
        } finally {
            collect.cancelAndJoin()
            if (manager.isPluginEnabled(MARKERS)) manager.setPluginEnabled(MARKERS, false)
        }
    }

    @Test fun pipelineRechecksPermissionsInFlightAndProtectsEnvelope() = runBlocking {
        val manager = temp.pluginFixture().manager
        val hub = manager.hub
        val stage = Stages.REGEX_APPLY
        val install = manager.installDirectory(examplePlugin("community-story-markers"), autoEnable = true)
        val store = hub.permissionStore
        suspend fun run() = hub.processMessageText(stage, "x[[pause]]", "story", "floor", "assistant")
        try {
            store.grant(MARKERS, PluginPermission.CHAT_WRITE)
            assertEquals("x[[pause]]", run())
            store.grantAll(MARKERS, install.manifest.permissions)
            assertEquals("x……", run())
            val start = CompletableDeferred<Unit>()
            hub.registerPipeline(MARKERS, stage, 1, "slow") {
                start.complete(Unit)
                awaitCancellation()
            }
            val inFlight = async { run() }
            withTimeout(2_000) { start.await() }
            store.revoke(MARKERS, PluginPermission.CHAT_READ)
            assertEquals("x[[pause]]", withTimeout(1_000) { inFlight.await() })
            assertEquals(0, hub.getViolationCount(MARKERS))
            hub.registerPipeline(MARKERS, stage, 1, "slow") {
                buildJsonObject { put("text", "a[[pause]]"); put("role", "user"); put("placement", "user"); put("messageId", "other") }
            }
            hub.registerPipeline(MARKERS, stage, 5, "bad") { error("isolated") }
            hub.registerPipeline(MARKERS, stage, 6, "malformed") { buildJsonObject { put("text", 27) } }
            hub.registerPipeline(MARKERS, stage, 7, "empty") { buildJsonObject { put("text", " ") } }
            hub.registerPipeline(MARKERS, stage, 90, "end") { p ->
                buildJsonObject { put("text", listOf("role", "messageId", "placement", "text").joinToString("/") { p.getValue(it).jsonPrimitive.content }) }
            }
            store.grant(MARKERS, PluginPermission.CHAT_READ)
            assertEquals("assistant/floor/assistant/a……", run())
            assertEquals(1, hub.getViolationCount(MARKERS))
            store.revoke(MARKERS, PluginPermission.CHAT_WRITE)
            assertEquals("x[[pause]]", run())
        } finally {
            manager.setPluginEnabled(MARKERS, false)
        }
    }

    @Test fun cursorAndReversedSelectionsArePreservedForPluginInsertion() {
        val middle = TextFieldValue("AC", TextRange(1)).insertPluginText("B")
        assertEquals("ABC", middle.text)
        assertEquals(TextRange(2), middle.selection)
        val replaced = TextFieldValue("ABCD", TextRange(3, 1)).insertPluginText("星")
        assertEquals("A星D", replaced.text)
        assertEquals(TextRange(2), replaced.selection)
    }
}
