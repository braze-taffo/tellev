package app.tellev.core.quickreply

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickReplyInsertTest {

    @Test
    fun `insert into blank input fills fixed content`() {
        assertEquals("hello", QuickReplyInsert.insertToInput("", "hello"))
        assertEquals("hello", QuickReplyInsert.insertToInput("   ", "hello"))
    }

    @Test
    fun `insert into existing input appends with newline`() {
        assertEquals("old\nnew", QuickReplyInsert.insertToInput("old", "new"))
    }

    @Test
    fun `prompt result replaces every input placeholder`() {
        assertEquals("写一段关于海的描述，要求：海",
            QuickReplyInsert.buildPromptResult("写一段关于%input%的描述，要求：%input%", "海"))
    }

    @Test
    fun `prompt result appends after fixed content by default`() {
        assertEquals("prefix\n海", QuickReplyInsert.buildPromptResult("prefix", "海"))
    }

    @Test
    fun `prompt result with blank fixed content is the input alone`() {
        assertEquals("海", QuickReplyInsert.buildPromptResult("", "海"))
    }

    @Test
    fun `tree navigation and updates work by id path`() {
        val tree = listOf(
            QuickReplyNode(id = "a", name = "A", folder = true, children = listOf(
                QuickReplyNode(id = "a1", name = "A1"),
            )),
            QuickReplyNode(id = "b", name = "B"),
        )
        assertEquals(listOf("a1"), QuickReplyTree.childrenAt(tree, listOf("a"))?.map { it.id })
        assertNull(QuickReplyTree.childrenAt(tree, listOf("zzz")))
        assertEquals("B", QuickReplyTree.find(tree, "b")?.name)

        val updated = QuickReplyTree.updateChildren(tree, listOf("a")) { it + QuickReplyNode(id = "a2", name = "A2") }
        assertEquals(2, QuickReplyTree.childrenAt(updated, listOf("a"))?.size)
        // Root untouched by a nested update.
        assertEquals(2, updated.size)
        assertTrue(QuickReplyTree.find(updated, "a1") != null)
        assertFalse(QuickReplyTree.childrenAt(tree, listOf("a"))?.size == 2)
    }
}
