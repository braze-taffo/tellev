package app.tellev.feature.chat

import app.tellev.core.model.CharacterSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class CharacterPickerOrderTest {

    private fun card(id: String, name: String, mtime: Long) =
        CharacterSummary(id = id, name = name, avatarRelativePath = null, lastModifiedMillis = mtime)

    private val cards = listOf(
        card("b", "白露", 200L),
        card("a", "阿狸", 300L),
        card("c", "长夜", 100L),
    )

    @Test
    fun `import newest sorts by mtime descending`() {
        assertEquals(
            listOf("a", "b", "c"),
            sortChatPickerCharacters(cards, emptySet(), ChatPickerSort.IMPORT_NEWEST).map { it.id },
        )
    }

    @Test
    fun `import oldest sorts by mtime ascending`() {
        assertEquals(
            listOf("c", "b", "a"),
            sortChatPickerCharacters(cards, emptySet(), ChatPickerSort.IMPORT_OLDEST).map { it.id },
        )
    }

    @Test
    fun `equal mtime falls back to name order`() {
        val tied = listOf(card("b", "白露", 100L), card("a", "阿狸", 100L))
        assertEquals(
            listOf("a", "b"),
            sortChatPickerCharacters(tied, emptySet(), ChatPickerSort.IMPORT_NEWEST).map { it.id },
        )
    }

    @Test
    fun `pinyin order is consistent for both name and import sorts`() {
        val sameTime = listOf(card("a", "白露", 100L), card("z", "阿狸", 100L), card("b", "林雨", 100L))
        val ascending = listOf("z", "a", "b")
        for (sort in ChatPickerSort.entries) {
            val expected = if (sort == ChatPickerSort.NAME_DESC) ascending.reversed() else ascending
            assertEquals(sort.name, expected, sortChatPickerCharacters(sameTime, emptySet(), sort).map { it.id })
        }
    }

    @Test
    fun `pinned cards stay first under every sort`() {
        for (sort in ChatPickerSort.entries) {
            val result = sortChatPickerCharacters(cards, setOf("c"), sort)
            assertEquals("sort=$sort", "c", result.first().id)
        }
    }

    @Test
    fun `pinned cards among themselves follow the rule`() {
        val result = sortChatPickerCharacters(
            cards,
            setOf("c", "a"),
            ChatPickerSort.IMPORT_NEWEST,
        ).map { it.id }
        assertEquals(listOf("a", "c", "b"), result)
    }

    @Test
    fun `unknown stored name falls back to name ascending`() {
        assertEquals(ChatPickerSort.NAME_ASC, parseChatPickerSort("whatever"))
        assertEquals(ChatPickerSort.NAME_ASC, parseChatPickerSort(null))
    }
}
