package app.tellev.core.storage

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.core.storage.codec.ChatJsonlCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The generating session holds a stale base while another writer (TavernHelper extension or a
 * queued local write) inserted/deleted floors on the stored session. Simple tail appends and
 * deletions must merge; ambiguous local structure must stay a conflict.
 */
class ChatSessionMutationStructuralMergeTest {
    private fun message(id: String, content: String = "body-$id"): ChatMessage =
        ChatMessage(id, MessageRole.Character, "Fixture", content, 0)

    private fun session(vararg messages: ChatMessage): ChatSession =
        ChatSession("chat", "Fixture", "character", null, messages.toList())

    private fun ids(session: ChatSession): List<String> = session.messages.map { it.id }

    private fun roundTrip(session: ChatSession): ChatSession {
        val lines = ChatJsonlCodec.serializeChatSessionJsonl(session, Json)
        val messages = lines.drop(1).mapIndexed { index, line ->
            ChatJsonlCodec.parseStChatMessage(line, session.id, index, Json)
        }
        return migrateLegacyNormalProcessing(session.copy(messages = messages))
    }

    private fun conflict(base: ChatSession, desired: ChatSession, current: ChatSession): String {
        val error = assertThrows(IllegalStateException::class.java) {
            applyChatSessionMutation(base, desired, current)
        }
        return error.message.orEmpty()
    }

    @Test fun `extension insert in the middle is kept before the local tail append`() {
        val base = session(message("a"), message("b"))
        val desired = base.copy(messages = base.messages + message("reply", "generated"))
        val current = session(message("a"), message("x", "extension"), message("b"))

        val merged = applyChatSessionMutation(base, desired, current)

        assertEquals(listOf("a", "x", "b", "reply"), ids(merged))
        assertEquals("extension", merged.messages[1].content)
        assertEquals("generated", merged.messages.last().content)
    }

    @Test fun `extension insert at the head is kept before the local tail append`() {
        val base = session(message("a"), message("b"))
        val desired = base.copy(messages = base.messages + message("reply"))
        val current = session(message("x", "extension"), message("a"), message("b"))

        assertEquals(listOf("x", "a", "b", "reply"), ids(applyChatSessionMutation(base, desired, current)))
    }

    @Test fun `extension deletion is not resurrected by a local tail append`() {
        val base = session(message("a"), message("b"), message("c"))
        val desired = base.copy(messages = base.messages + message("reply"))
        val current = session(message("a"), message("c"))

        val merged = applyChatSessionMutation(base, desired, current)

        assertEquals(listOf("a", "c", "reply"), ids(merged))
        assertEquals("body-c", merged.messages[1].content)
    }

    @Test fun `extension insert and delete both survive a local tail append`() {
        val base = session(message("a"), message("b"), message("c"))
        val desired = base.copy(messages = base.messages + message("reply"))
        val current = session(message("x", "extension"), message("a"), message("c"))

        assertEquals(listOf("x", "a", "c", "reply"), ids(applyChatSessionMutation(base, desired, current)))
    }

    @Test fun `local deletion merges with an extension insert in the middle`() {
        val base = session(message("a"), message("b"), message("c"))
        val desired = session(message("a"), message("c"))
        val current = session(message("a"), message("x", "extension"), message("b"), message("c"))

        assertEquals(listOf("a", "x", "c"), ids(applyChatSessionMutation(base, desired, current)))
    }

    @Test fun `local deletion merges with an extension append`() {
        val base = session(message("a"), message("b"), message("c"))
        val desired = session(message("a"), message("c"))
        val current = session(message("a"), message("b"), message("c"), message("x", "extension"))

        assertEquals(listOf("a", "c", "x"), ids(applyChatSessionMutation(base, desired, current)))
    }

    @Test fun `local delete plus append merges with an extension insert`() {
        val base = session(message("a"), message("b"), message("c"))
        val desired = session(message("a"), message("c"), message("reply", "merged reply"))
        val current = session(message("a"), message("x", "extension"), message("b"), message("c"))

        val merged = applyChatSessionMutation(base, desired, current)

        assertEquals(listOf("a", "x", "c", "reply"), ids(merged))
        assertEquals("merged reply", merged.messages.last().content)
    }

    @Test fun `concurrent tail appends keep the stored order and append local replies last`() {
        val base = session(message("a"))
        val desired = session(message("a"), message("r1"), message("r2"))
        val current = session(message("a"), message("x1", "extension"), message("x2", "extension"))

        val merged = applyChatSessionMutation(base, desired, current)

        assertEquals(listOf("a", "x1", "x2", "r1", "r2"), ids(merged))
        assertEquals("body-r2", merged.messages.last().content)
    }

    @Test fun `repeated stale generation saves keep appending after extension floors`() {
        val base = session(message("a"))
        val first = applyChatSessionMutation(
            base,
            session(message("a"), message("r1", "first reply")),
            session(message("a"), message("x", "extension")),
        )
        assertEquals(listOf("a", "x", "r1"), ids(first))

        // A second write still starts from the same stale base; the first merged result is
        // now the stored session and no conflict may poison the remaining saves.
        val second = applyChatSessionMutation(
            base,
            session(message("a"), message("r2", "second reply")),
            first,
        )
        assertEquals(listOf("a", "x", "r1", "r2"), ids(second))
    }

    @Test fun `first reply merges after floors inserted by an extension`() {
        val base = session()
        val desired = session(message("reply", "first reply"))
        val current = session(message("x", "extension"))

        val merged = applyChatSessionMutation(base, desired, current)

        assertEquals(listOf("x", "reply"), ids(merged))
        assertEquals("first reply", merged.messages.last().content)
    }

    @Test fun `local middle insertion still conflicts with a concurrently changed structure`() {
        val base = session(message("a"), message("b"))
        val desired = session(message("a"), message("inserted"), message("b"))
        val current = session(message("a"), message("b"), message("y", "extension"))

        val error = conflict(base, desired, current)
        assertTrue(error, error.contains("Concurrent message insertion, deletion or reordering in chat chat"))
    }

    @Test fun `local reorder of surviving messages still conflicts with a concurrently changed structure`() {
        val base = session(message("a"), message("b"), message("c"))
        val desired = session(message("b"), message("a"), message("c"))
        val current = session(message("a"), message("b"), message("c"), message("x", "extension"))

        val error = conflict(base, desired, current)
        assertTrue(error, error.contains("Concurrent message insertion, deletion or reordering in chat chat"))
    }

    @Test fun `duplicate stable ids are still rejected`() {
        val base = session(message("a"), message("b"))
        val desired = session(message("a"), message("a"))

        assertThrows(IllegalArgumentException::class.java) {
            applyChatSessionMutation(base, desired, base)
        }
    }

    @Test fun `deleting a concurrently edited floor still conflicts`() {
        val base = session(message("a"), message("b"))
        val desired = session(message("a"))
        val current = session(message("a"), message("b", "edited"))

        val error = conflict(base, desired, current)
        assertTrue(error, error.contains("Message changed before deletion: b"))
    }

    @Test fun `optimistic character and system floors can be deleted after their JSONL round trip`() {
        val reply = CharacterRegexApplier.markNormalProcessed(message("reply"))
        val narrator = CharacterRegexApplier.markNormalProcessed(message("narrator").copy(role = MessageRole.System))
        val base = session(reply, narrator)
        val current = roundTrip(base)

        assertTrue(base.messages.all { it.raw.isEmpty() })
        assertTrue(current.messages.all { it.raw.isNotEmpty() })
        assertEquals(JsonPrimitive("narrator"), current.messages.last().metadata["type"])
        assertTrue(applyChatSessionMutation(base, session(), current).messages.isEmpty())

        val edited = current.copy(messages = listOf(current.messages.first().copy(content = "edited"), current.messages.last()))
        assertEquals("Message changed before deletion: reply", conflict(base, session(), edited))
    }

    @Test fun `deletion still detects changes to unknown round tripped message fields`() {
        val original = message("reply").copy(raw = JsonObject(mapOf("custom" to JsonPrimitive("original"))))
        val base = session(original)
        val saved = roundTrip(base).messages.single()
        val edited = saved.copy(raw = JsonObject(saved.raw + ("custom" to JsonPrimitive("edited"))))

        assertTrue(applyChatSessionMutation(base, session(), session(saved)).messages.isEmpty())
        assertEquals("Message changed before deletion: reply", conflict(base, session(), session(edited)))
    }

    @Test fun `editing a floor deleted by the other side still conflicts`() {
        val base = session(message("a"), message("b"))
        val desired = session(message("a"), message("b", "locally edited"))
        val current = session(message("a"))

        val error = conflict(base, desired, current)
        assertTrue(error, error.contains("Message was removed before modification: b"))
    }

    @Test fun `untouched message list keeps the current list identity`() {
        val base = session(message("a"), message("b"))
        val desired = base.copy(title = "renamed")
        val current = base.copy(messages = listOf(message("b"), message("a")), storageRevision = 7)

        val merged = applyChatSessionMutation(base, desired, current)

        assertSame(current.messages, merged.messages)
        assertEquals("renamed", merged.title)
        assertEquals(7L, merged.storageRevision)
    }
}
