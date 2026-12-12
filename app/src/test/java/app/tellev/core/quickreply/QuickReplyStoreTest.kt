package app.tellev.core.quickreply

import app.tellev.core.extension.ExtensionSettingsStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class QuickReplyStoreTest {

    @Test
    fun `nested config round-trips`() = runBlocking {
        val root = Files.createTempDirectory("qr-store")
        val store = QuickReplyStore(ExtensionSettingsStore(root.resolve("extensions")))
        val config = QuickReplyConfig(
            enabled = true,
            root = listOf(
                QuickReplyNode(id = "f1", name = "写作", folder = true, children = listOf(
                    QuickReplyNode(id = "l1", name = "海", promptInput = true, fixedContent = "写一段关于%input%的描述"),
                    QuickReplyNode(id = "l2", name = "早安", fixedContent = "早上好"),
                )),
                QuickReplyNode(id = "l3", name = "继续", fixedContent = "请继续"),
            ),
        )
        store.save(config)
        assertEquals(config, store.load())
    }

    @Test
    fun `missing settings load to empty defaults`() = runBlocking {
        val root = Files.createTempDirectory("qr-store-empty")
        val store = QuickReplyStore(ExtensionSettingsStore(root.resolve("extensions")))
        val loaded = store.load()
        assertTrue(loaded.enabled)
        assertTrue(loaded.root.isEmpty())
    }
}
