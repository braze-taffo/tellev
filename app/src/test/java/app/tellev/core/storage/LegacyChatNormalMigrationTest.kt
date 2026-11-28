package app.tellev.core.storage

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.feature.chat.ChatSessionInit
import app.tellev.feature.chat.ChatSessionInit.withCharacterGreetingSwipes
import app.tellev.feature.chat.ChatSessionInit.withProcessedGreeting
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Imported SillyTavern JSONL and pre-marker tellev chats already went through the Normal regex
 * phase, but carry no `tellev_regex_normal_versions` metadata. Reading such a chat must backfill
 * the marker for every swipe slot; otherwise display/prompt rendering applies non-idempotent
 * Normal rules a second time.
 */
class LegacyChatNormalMigrationTest {
    private fun legacyMessage(
        swipes: List<String> = emptyList(),
        swipeIndex: Int = 0,
        content: String = swipes.getOrElse(swipeIndex) { swipes.firstOrNull().orEmpty() },
    ) = ChatMessage(
        id = "legacy-message",
        role = MessageRole.Character,
        name = "Alice",
        content = content,
        createdAtMillis = 1L,
        swipes = swipes,
        swipeIndex = swipeIndex,
    )

    private fun legacySession(vararg messages: ChatMessage) =
        ChatSession("legacy-chat", "Legacy", "alice", null, messages.toList())

    private fun assertAllSlotsMarked(message: ChatMessage) {
        val slots = message.swipes.size.coerceAtLeast(1)
        for (slot in 0 until slots) {
            assertTrue(
                "swipe slot $slot must be marked",
                CharacterRegexApplier.isNormalProcessed(message.copy(swipeIndex = slot)),
            )
        }
    }

    @Test
    fun `unmarked message with two swipes marks every slot without touching content`() {
        val original = legacyMessage(swipes = listOf("one", "two"), swipeIndex = 1, content = "two")

        val migrated = migrateLegacyNormalProcessing(legacySession(original))

        val migratedMessage = migrated.messages.single()
        assertAllSlotsMarked(migratedMessage)
        // Only metadata is extended; the lossless ST message is untouched.
        assertEquals("two", migratedMessage.content)
        assertEquals(listOf("one", "two"), migratedMessage.swipes)
        assertEquals(1, migratedMessage.swipeIndex)
        assertEquals(original.raw, migratedMessage.raw)
    }

    @Test
    fun `message without swipes is marked as a single slot`() {
        val migrated = migrateLegacyNormalProcessing(
            legacySession(legacyMessage(content = "plain body")),
        )

        assertTrue(CharacterRegexApplier.isNormalProcessed(migrated.messages.single()))
    }

    @Test
    fun `already marked session is returned as the same instance`() {
        val marked = CharacterRegexApplier.markNormalProcessed(
            legacyMessage(swipes = listOf("one", "two")),
        )
        val session = legacySession(marked)

        assertSame(session, migrateLegacyNormalProcessing(session))
    }

    @Test
    fun `migration keeps markers that already exist on some slots`() {
        val slotZeroMarked = CharacterRegexApplier.markNormalProcessed(
            legacyMessage(swipes = listOf("one", "two"), swipeIndex = 0),
        )
        // Slot 0 is marked but the selected slot 1 is not: legacy-chat shape, must be backfilled.
        val selectedUnmarked = slotZeroMarked.copy(swipeIndex = 1, content = "two")

        val migratedMessage = migrateLegacyNormalProcessing(legacySession(selectedUnmarked)).messages.single()

        assertAllSlotsMarked(migratedMessage)
        assertEquals(1, migratedMessage.swipeIndex)
    }

    @Test
    fun `display and prompt apply a non idempotent normal rule only once after migration`() {
        val card = CharacterImporter().importFromJson(
            """{
              "spec":"chara_card_v3",
              "spec_version":"3.0",
              "data":{
                "name":"Normal Card",
                "extensions":{"regex_scripts":[{
                  "id":"double-a",
                  "scriptName":"double a",
                  "findRegex":"/a/g",
                  "replaceString":"aa",
                  "placement":[2],
                  "disabled":false
                }]}
              }
            }""".trimIndent(),
        )
        // ST/old tellev already normalized "a" to "aa". An unmarked message would run the same
        // Normal rule again and end up as "aaaa" on every render.
        assertEquals(
            "aaaa",
            CharacterRegexApplier.applyForDisplay(
                "aa", MessageRole.Character, card, includeNormal = true,
            ),
        )

        val migratedMessage = migrateLegacyNormalProcessing(
            legacySession(legacyMessage(swipes = listOf("aa"), content = "aa")),
        ).messages.single()
        val includeNormal = !CharacterRegexApplier.isNormalProcessed(migratedMessage)

        assertEquals(
            "aa",
            CharacterRegexApplier.applyForDisplay(
                migratedMessage.content,
                migratedMessage.role,
                card,
                includeNormal = includeNormal,
            ),
        )
        assertEquals(
            "aa",
            CharacterRegexApplier.applyForPrompt(
                migratedMessage.content,
                migratedMessage.role,
                card,
                depth = 0,
                includeNormal = includeNormal,
            ),
        )
    }

    @Test
    fun `repository read backfills the in-memory marker while the saved ST jsonl stays clean`() = runBlocking {
        val root = Files.createTempDirectory("tellev-normal-migration-")
        try {
            val layout = StDirectoryLayout.fromRoot(root)
            val store = FileStDataStore(layout)
            store.bootstrap()
            val chatDir = layout.chats.resolve("alice")
            Files.createDirectories(chatDir)
            val chatFile = chatDir.resolve("legacy.jsonl")
            chatFile.writeText(
                """{"user_name":"You","character_name":"Alice","chat_metadata":{}}
{"name":"Alice","is_user":false,"is_system":false,"mes":"aa","send_date":"2025-01-01T00:00:00Z","swipe_id":0,"swipes":["aa","bb"],"extra":{"note":"keep"}}""",
            )

            val loaded = store.readChatSession("legacy")
            val loadedMessage = loaded.messages.single()
            assertAllSlotsMarked(loadedMessage)
            assertEquals("keep", loadedMessage.metadata.getValue("note").jsonPrimitive.content)

            // The marker is memory-only: saving must not leak the private key into the ST JSONL,
            // while all real `extra` fields are preserved.
            store.saveChatSession(loaded)
            val savedText = chatFile.readText()
            val extra = Json.parseToJsonElement(savedText.lineSequence().last()).jsonObject
                .getValue("extra").jsonObject
            assertEquals(setOf("note"), extra.keys)
            assertEquals("keep", extra.getValue("note").jsonPrimitive.content)
            assertFalse(savedText.contains("tellev_regex_normal_versions"))

            // A fresh store re-derives the marker on read; nothing needs to be on disk.
            val reread = FileStDataStore(layout).readChatSession("legacy")
            assertAllSlotsMarked(reread.messages.single())
            Unit
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `unvisited alternate greetings stay unmarked after reload so normal regex still runs on swipe`() = runBlocking {
        val root = Files.createTempDirectory("tellev-greeting-migration-")
        try {
            val layout = StDirectoryLayout.fromRoot(root)
            val store = FileStDataStore(layout)
            store.bootstrap()
            val card = CharacterImporter().importFromJson(
                """{
                  "spec":"chara_card_v3",
                  "spec_version":"3.0",
                  "data":{
                    "name":"Greeter",
                    "first_mes":"Hello {{user}} [RAW]",
                    "alternate_greetings":["Alt {{user}} [RAW]"],
                    "extensions":{"regex_scripts":[{
                      "id":"raw-to-done",
                      "scriptName":"raw to done",
                      "findRegex":"/\\[RAW\\]/g",
                      "replaceString":"DONE",
                      "placement":[2],
                      "disabled":false
                    }]}
                  }
                }""".trimIndent(),
            )

            // createSessionForCharacter saves and immediately re-reads from disk.
            val created = ChatSessionInit.createSessionForCharacter(card, "Alice", store)
            val first = created.messages.single()
            assertEquals("Hello Alice DONE", first.content)
            assertTrue(CharacterRegexApplier.isNormalProcessed(first.copy(swipeIndex = 0)))
            assertFalse(
                "unvisited alternate greeting slot must remain unmarked until swiped",
                CharacterRegexApplier.isNormalProcessed(first.copy(swipeIndex = 1)),
            )

            // Swiping to slot 1 must run Normal regex once, not skip it.
            val swiped = created.copy(
                messages = listOf(first.copy(swipeIndex = 1, content = first.swipes[1])),
            ).withProcessedGreeting(card, "Alice", DefaultPromptEngine())
            assertEquals("Alt Alice DONE", swiped.messages.single().content)
            assertTrue(CharacterRegexApplier.isNormalProcessed(swiped.messages.single()))

            // Saving and reloading must keep both visited slots marked and never re-run Normal.
            store.saveChatSession(swiped)
            val reloaded = FileStDataStore(layout).readChatSession(swiped.id)
            assertAllSlotsMarked(reloaded.messages.single())
            assertEquals("Alt Alice DONE", reloaded.messages.single().content)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `new alternate greeting added to a saved chat still runs normal regex on first swipe`() = runBlocking {
        val root = Files.createTempDirectory("tellev-greeting-upgrade-")
        try {
            val layout = StDirectoryLayout.fromRoot(root)
            val store = FileStDataStore(layout)
            store.bootstrap()
            val card = CharacterImporter().importFromJson(
                """{
                  "spec":"chara_card_v3",
                  "spec_version":"3.0",
                  "data":{
                    "name":"Greeter",
                    "first_mes":"Hello [RAW]",
                    "alternate_greetings":["Second [RAW]"],
                    "extensions":{"regex_scripts":[{
                      "id":"raw-to-done",
                      "scriptName":"raw to done",
                      "findRegex":"/\\[RAW\\]/g",
                      "replaceString":"DONE",
                      "placement":[2],
                      "disabled":false
                    }]}
                  }
                }""".trimIndent(),
            )
            val created = ChatSessionInit.createSessionForCharacter(card, "Alice", store)
            val third = "Third [RAW]"
            val updatedCard = card.copy(alternateGreetings = card.alternateGreetings + third)
            val engine = DefaultPromptEngine()
            val upgraded = created.withCharacterGreetingSwipes(updatedCard)
            assertSame(upgraded, upgraded.withProcessedGreeting(updatedCard, "Alice", engine))
            assertEquals(JsonPrimitive(3), upgraded.messages.single().metadata["tellev_greeting_source_count"])
            store.saveChatSession(upgraded)

            val reloaded = FileStDataStore(layout).readChatSession(upgraded.id)
            val first = reloaded.messages.single()
            assertEquals("Hello DONE", first.content)
            assertEquals(third, first.swipes[2])
            val selectedThird = first.copy(swipeIndex = 2, content = first.swipes[2])
            assertFalse(CharacterRegexApplier.isNormalProcessed(selectedThird))
            val swiped = reloaded.copy(messages = listOf(selectedThird)).withProcessedGreeting(updatedCard, "Alice", engine)
            assertEquals("Third DONE", swiped.messages.single().content)
            assertTrue(CharacterRegexApplier.isNormalProcessed(swiped.messages.single()))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `legacy greeting upgrade marks existing swipes and leaves appended ones unvisited`() {
        val card = CharacterCard("alice", "Alice", firstMessage = "one", alternateGreetings = listOf("two", "three"))
        val original = legacySession(legacyMessage(swipes = listOf("one", "two")))

        val first = original.withCharacterGreetingSwipes(card).messages.single()

        assertEquals(listOf("one", "two", "three"), first.swipes)
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(1))), first.metadata["tellev_greeting_macro_versions"])
        assertEquals(JsonPrimitive(3), first.metadata["tellev_greeting_source_count"])
    }
}
