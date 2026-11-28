package app.tellev.core.storage

import app.tellev.core.model.*
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.core.storage.codec.ChatJsonlCodec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ChatMutationPerformanceTest {
    private val message = ChatMessage("m", MessageRole.Character, "C", "body-must-not-enter-patch".repeat(1000), 0,
        raw = buildJsonObject { put("future", "preserve") })
    private val base = ChatSession("s", "chat", "c", null, listOf(message))

    @Test fun `metadata changes keep original message objects and omit all bodies from request`() {
        val desired = base.copy(metadata = buildJsonObject { put("variables", buildJsonObject { put("counter", 1) }) })
        val merged = applyChatSessionMutation(base, desired, base)
        assertSame(base.messages, merged.messages)
        assertSame(message, merged.messages.single())
        val payload = chatSessionMutationPayload(base, desired).toString()
        assertFalse(payload.contains("body-must-not-enter-patch"))
        assertTrue(payload.contains("counter"))
        assertEquals(message.raw, merged.messages.single().raw)
    }

    @Test fun `message variable patch omits unchanged content and fingerprints deletion separately from null`() {
        val desired = base.copy(messages = listOf(message.copy(variables = listOf(buildJsonObject { put("n", 2) }))))
        val payload = chatSessionMutationPayload(base, desired).toString()
        assertFalse(payload.contains("body-must-not-enter-patch"))
        assertTrue(payload.contains("variables"))
        val withValue = base.copy(metadata = buildJsonObject { put("future", 1) })
        assertNotEquals(chatSessionMutationPayload(withValue, base),
            chatSessionMutationPayload(withValue, base.copy(metadata = buildJsonObject { put("future", JsonNull) })))
    }

    @Test fun `nested MVU changes do not serialize unchanged variable trees or swipe slots into fingerprint`() {
        val large = JsonPrimitive("unchanged-large-variable".repeat(10_000))
        val oldVariables = buildJsonObject { put("large", large); put("counter", 0) }
        val newVariables = JsonObject(oldVariables + ("counter" to JsonPrimitive(1)))
        val before = base.copy(messages = listOf(message.copy(variables = listOf(oldVariables))),
            metadata = buildJsonObject { put("variables", oldVariables) })
        val after = before.copy(messages = listOf(before.messages.single().copy(variables = listOf(newVariables))),
            metadata = buildJsonObject { put("variables", newVariables) })
        val payload = chatSessionMutationPayload(before, after).toString()
        assertFalse(payload.contains("unchanged-large-variable"))
        assertTrue(payload.length < 1024)
        assertEquals(newVariables, applyChatSessionMutation(before, after, before).messages.single().variables.single())
    }

    @Test fun `cached JSONL rows remain byte identical through metadata edit and only changed message reencodes`() {
        var rows = emptyMap<String, Pair<ChatMessage, String>>()
        fun encode(session: ChatSession): Pair<List<String>, Int> {
            val next = mutableMapOf<String, Pair<ChatMessage, String>>()
            var encoded = 0
            val lines = ChatJsonlCodec.serializeChatSessionJsonl(session, Json,
                cachedLine = { m -> rows[m.id]?.takeIf { it.first == m }?.second.also { if (it == null) encoded++ } },
                onLine = { m, line -> next[m.id] = m to line },
            )
            rows = next
            assertEquals(ChatJsonlCodec.serializeChatSessionJsonl(session, Json), lines)
            return lines to encoded
        }
        assertEquals(1, encode(base).second)
        assertEquals(0, encode(base.copy(metadata = buildJsonObject { put("new", true) })).second)
        assertEquals(1, encode(base.copy(messages = listOf(message.copy(content = "changed")))).second)
    }

    @Test fun `consecutive commits reuse settled rows and deletion clears both caches`() = runBlocking {
        val root = Files.createTempDirectory("tellev-chat-write-cache-")
        try {
            val layout = StDirectoryLayout.fromRoot(root)
            val store = FileStDataStore(layout)
            store.bootstrap()
            store.saveChatSession(base)
            val initial = store.readChatSession(base.id)
            val narrator = CharacterRegexApplier.markNormalProcessed(
                ChatMessage("new", MessageRole.System, "Narrator", "new floor", 12L),
            )
            val firstCommit = store.commitChatMutation(initial, initial.copy(messages = initial.messages + narrator))
            val firstCached = store.readChatSession(base.id)
            assertEquals(FileStDataStore(layout).readChatSession(base.id), firstCached)
            assertSame(initial.messages.single(), firstCached.messages.first())
            assertEquals(JsonPrimitive("narrator"), firstCached.messages.last().metadata["type"])

            val secondCommit = store.commitChatMutation(firstCommit, firstCommit.copy(messages = firstCommit.messages.dropLast(1)))
            val secondCached = store.readChatSession(base.id)
            assertEquals(firstCommit.storageRevision + 1, secondCommit.storageRevision)
            assertEquals(secondCommit.storageRevision, secondCached.storageRevision)
            assertEquals(FileStDataStore(layout).readChatSession(base.id), secondCached)
            assertSame(initial.messages.single(), secondCached.messages.single())

            store.deleteChatSession(base.id)
            assertFalse(store.chatSessionExists(base.id))
            store.saveChatSession(secondCached)
            val recreated = store.readChatSession(base.id)
            assertEquals(secondCached.copy(storageRevision = secondCached.storageRevision + 2), recreated)
            assertNotSame(secondCached.messages.single(), recreated.messages.single())
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
