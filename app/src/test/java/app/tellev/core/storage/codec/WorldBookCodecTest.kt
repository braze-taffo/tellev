package app.tellev.core.storage.codec

import app.tellev.core.model.WorldBook
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldBookCodecTest {
    @Test
    fun `edited budget flag synchronizes the extension and preserves nullable flags`() {
        val raw = Json.parseToJsonElement(
            """
            {"entries":{"0":{
              "ignoreBudget":true,
              "extensions":{"ignore_budget":true,"custom":"keep","case_sensitive":true},
              "matchWholeWords":null,"caseSensitive":null,"useGroupScoring":null
            }}}
            """.trimIndent(),
        ).jsonObject
        val entry = WorldBookCodec.parseWorldBookEntries(raw).single()
        assertTrue(entry.ignoreBudget)
        assertFalse(entry.caseSensitive)

        val book = WorldBook("book", "Book", listOf(entry.copy(ignoreBudget = false)), raw)
        val serialized = WorldBookCodec.serializeWorldBook(book)
        val savedEntry = serialized.getValue("entries").jsonObject.getValue("0").jsonObject
        val extensions = savedEntry.getValue("extensions").jsonObject
        val inheritableKeys = listOf("matchWholeWords", "caseSensitive", "useGroupScoring")
        assertEquals(JsonPrimitive(false), savedEntry["ignoreBudget"])
        assertEquals(JsonPrimitive(false), extensions["ignore_budget"])
        assertEquals(JsonPrimitive("keep"), extensions["custom"])
        for (key in inheritableKeys) assertEquals(JsonNull, savedEntry[key])
        assertFalse(WorldBookCodec.parseWorldBookEntries(serialized).single().ignoreBudget)

        val enabled = entry.copy(matchWholeWords = true, caseSensitive = true, useGroupScoring = true)
        val enabledRaw = WorldBookCodec.serializeWorldBook(book.copy(entries = listOf(enabled)))
        val enabledEntry = enabledRaw.getValue("entries").jsonObject.getValue("0").jsonObject
        for (key in inheritableKeys) assertEquals(JsonPrimitive(true), enabledEntry[key])
    }

    @Test
    fun `decimal probabilities are rounded clamped and saved`() {
        val raw = Json.parseToJsonElement(
            """{"entries":{"0":{"probability":"12.5"},"1":{"probability":12.6},"2":{"probability":-1},"3":{"probability":101},"4":{"probability":"invalid"}}}""",
        ).jsonObject
        val entries = WorldBookCodec.parseWorldBookEntries(raw)
        val expected = listOf(12, 13, 0, 100, 100)
        assertEquals(expected, entries.map { it.probability })

        val serialized = WorldBookCodec.serializeWorldBook(WorldBook("book", "Book", entries, raw))
        assertEquals(expected, WorldBookCodec.parseWorldBookEntries(serialized).map { it.probability })
    }

    @Test fun standaloneProbabilityUsesTopLevelAndRoundsTiesToEven() {
        val raw = Json.parseToJsonElement(
            """{"entries":{"0":{"probability":50.5},"1":{"extensions":{"probability":"51.5"},"probability":20}}}"""
        ).jsonObject
        assertEquals(listOf(50, 20), WorldBookCodec.parseWorldBookEntries(raw).map { it.probability })
    }
}
