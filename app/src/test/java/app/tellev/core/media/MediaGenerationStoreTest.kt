package app.tellev.core.media

import app.tellev.core.storage.StDirectoryLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class MediaGenerationStoreTest {

    private fun newStore(): Pair<MediaGenerationStore, java.nio.file.Path> {
        val root = Files.createTempDirectory("tellev-media-gen-")
        return MediaGenerationStore(StDirectoryLayout.fromRoot(root)) to root
    }

    private fun record(
        sessionId: String = "s1",
        messageId: String = "m1",
        occurrence: Int = 0,
        status: MediaGenStatus = MediaGenStatus.QUEUED,
        relativePath: String? = null,
        error: String? = null,
    ) = MediaRecord(
        id = MediaRecord.slotKey(sessionId, messageId, occurrence),
        sessionId = sessionId,
        messageId = messageId,
        occurrence = occurrence,
        promptHash = "hash$occurrence",
        rawPrompt = "raw",
        finalPrompt = "final",
        status = status,
        relativePath = relativePath,
        error = error,
        createdAtMillis = 1000L + occurrence,
    )

    @Test
    fun `upsert and read round trip preserves fields`() {
        val (store, _) = newStore()
        store.upsert(record(status = MediaGenStatus.DONE, relativePath = "user/images/mag-a.png"))
        val loaded = store.read("s1")
        assertEquals(1, loaded.size)
        assertEquals(MediaGenStatus.DONE, loaded[0].status)
        assertEquals("user/images/mag-a.png", loaded[0].relativePath)
        assertEquals("final", loaded[0].finalPrompt)
    }

    @Test
    fun `upsert replaces by id`() {
        val (store, _) = newStore()
        store.upsert(record())
        store.upsert(record(status = MediaGenStatus.GENERATING))
        val loaded = store.read("s1")
        assertEquals(1, loaded.size)
        assertEquals(MediaGenStatus.GENERATING, loaded[0].status)
    }

    @Test
    fun `remove drops one record and empties the file when last`() {
        val (store, _) = newStore()
        store.upsert(record(occurrence = 0))
        store.upsert(record(occurrence = 1))
        assertEquals(record(occurrence = 0), store.remove("s1", MediaRecord.slotKey("s1", "m1", 0)))
        assertEquals(1, store.read("s1").size)
        assertEquals(record(occurrence = 1), store.remove("s1", MediaRecord.slotKey("s1", "m1", 1)))
        assertEquals(0, store.read("s1").size)
        assertNull(store.remove("s1", MediaRecord.slotKey("s1", "m1", 0)))
    }

    @Test
    fun `removeForMessages clears records of deleted floors`() {
        val (store, _) = newStore()
        store.upsert(record(messageId = "m1", occurrence = 0))
        store.upsert(record(messageId = "m1", occurrence = 1))
        store.upsert(record(messageId = "m2"))
        store.removeForMessages("s1", setOf("m1"))
        val loaded = store.read("s1")
        assertEquals(listOf("m2"), loaded.map { it.messageId })
    }

    @Test
    fun `delete drops the whole session index`() {
        val (store, _) = newStore()
        store.upsert(record())
        store.delete("s1")
        assertEquals(0, store.read("s1").size)
    }

    @Test
    fun `readAll aggregates sessions`() {
        val (store, _) = newStore()
        store.upsert(record(sessionId = "s1"))
        store.upsert(record(sessionId = "s2"))
        assertEquals(setOf("s1", "s2"), store.readAll().map { it.sessionId }.toSet())
    }

    @Test
    fun `store survives recreation from disk`() {
        val (store, root) = newStore()
        store.upsert(record(status = MediaGenStatus.DONE, relativePath = "user/images/x.png"))
        val reopened = MediaGenerationStore(StDirectoryLayout.fromRoot(root))
        val loaded = reopened.read("s1")
        assertEquals(1, loaded.size)
        assertTrue(loaded.all { it.status == MediaGenStatus.DONE })
    }
}
