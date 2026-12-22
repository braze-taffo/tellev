package app.tellev

import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.core.storage.JournaledFileWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

/** Exercises the Android filesystem provider (including directory fsync), in isolated test data. */
class JournaledStorageTest {
    @Test fun startupSweepCanRunWhilePluginStateIsBeingCommitted() = runBlocking {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath()
        val root = Files.createTempDirectory(cache, "plugin-startup-")
        try {
            val parent = JournaledFileWriter(root)
            val card = root.resolve("characters/fixture.json")
            parent.write(card, "saved".toByteArray())
            val state = root.resolve("plugins/_state")
            val plugin = JournaledFileWriter(state)
            val profile = state.resolve("profiles.json")
            val started = CompletableDeferred<Unit>()
            val writes = launch(Dispatchers.IO) {
                started.complete(Unit)
                repeat(48) { i -> plugin.write(profile, """{"revision":$i}""".toByteArray()) }
            }
            started.await()
            try {
                do {
                    parent.sweep()
                } while (!writes.isCompleted)
            } finally {
                writes.join()
            }
            assertEquals("saved", String(Files.readAllBytes(card)))
            assertEquals("""{"revision":47}""", String(Files.readAllBytes(profile)))
            assertEquals(48L, plugin.revision(profile))
            assertTrue(plugin.recover().isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test fun acceptedJournalRecoversWithoutDuplicatingTheOperation() {
        val root = Files.createTempDirectory(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(), "journal-validation-")
        try {
            for (stage in JournaledFileWriter.Stage.entries) {
                val directory = Files.createDirectory(root.resolve(stage.name))
                val target = directory.resolve("chat.jsonl")
                Files.write(target, "original".toByteArray())
                val interrupted = JournaledFileWriter(directory) { if (it == stage) throw IOException("injected at $stage") }
                val failure = runCatching { interrupted.write(target, "next".toByteArray(), "accepted") }.exceptionOrNull()
                assertEquals("injected at $stage", failure?.message)
                val recovered = JournaledFileWriter(directory)
                val receipts = recovered.recover()
                if (stage == JournaledFileWriter.Stage.PAYLOAD_SYNCED) {
                    assertTrue(receipts.isEmpty())
                    assertEquals("original", String(Files.readAllBytes(target)))
                } else {
                    assertEquals(1, receipts.size)
                    assertEquals("next", String(Files.readAllBytes(target)))
                    assertEquals(1L, recovered.write(target, "next".toByteArray(), "accepted").revision)
                    assertTrue(recovered.recover().isEmpty())
                }
            }
        } finally { root.toFile().deleteRecursively() }
    }
}
