package app.tellev.core.storage

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.WorldBook
import app.tellev.core.model.WorldBookEntry
import app.tellev.core.storage.coordinator.EmbeddedAssetsCoordinator
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * The card-embedded world book is a one-shot import snapshot in SillyTavern: once
 * `worlds/<characterId>_character_book.json` exists it belongs to the user, and later character
 * saves must not rewrite it with the card's (possibly stale) snapshot.
 */
class EmbeddedCharacterBookMaterializationTest {
    private lateinit var root: Path
    private lateinit var layout: StDirectoryLayout
    private lateinit var coordinator: EmbeddedAssetsCoordinator
    private var saveWorldBookCalls = 0
    private var lastSavedBookId: String? = null

    @Before
    fun setUp() {
        root = Files.createTempDirectory("tellev-embedded-book-")
        layout = StDirectoryLayout.fromRoot(root)
        layout.worlds.createDirectories()
        saveWorldBookCalls = 0
        lastSavedBookId = null
        val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
        coordinator = EmbeddedAssetsCoordinator(
            layout = layout,
            json = json,
            durableFiles = JournaledFileWriter(root),
            characterImporter = CharacterImporter(json),
            saveWorldBook = { book ->
                saveWorldBookCalls++
                lastSavedBookId = book.id
                // Mirror WorldBookRepository.saveWorldBook's filename rule so a second call
                // observes the materialized target exactly like production does.
                layout.worlds.resolve("${book.id}.json").writeText(
                    """{"name":"${book.name}","entries":{}}""",
                )
            },
        )
    }

    @After
    fun tearDown() {
        root.toFile().deleteRecursively()
    }

    private fun cardWithBook(id: String = "booky") = CharacterCard(
        id = id,
        name = "Booky",
        characterBook = WorldBook(
            id = "card-snapshot",
            name = "Card Snapshot",
            entries = listOf(WorldBookEntry(id = "0", keys = listOf("key"), content = "stale snapshot")),
        ),
    )

    @Test
    fun `existing user edited embedded world book is never overwritten`() = runBlocking {
        val bookId = StDataStore.embeddedCharacterBookId("booky")
        val worldBookFile = layout.worlds.resolve("$bookId.json")
        val userEdited =
            """{"name":"User Edited","entries":{"0":{"uid":0,"key":["key"],"content":"user edit","disable":false}}}"""
        worldBookFile.writeText(userEdited)
        val cardFile = layout.characters.createDirectories().resolve("booky.json")
        cardFile.writeText("""{"spec":"chara_card_v2","data":{"name":"Booky"}}""")
        val cardBytesBefore = Files.readAllBytes(cardFile)

        coordinator.saveEmbeddedCharacterAssets(cardWithBook())

        assertEquals("saving a character must not rewrite an existing world book", 0, saveWorldBookCalls)
        assertEquals(userEdited, worldBookFile.readText())
        assertTrue(cardBytesBefore.contentEquals(Files.readAllBytes(cardFile)))
        // The rest of the character assets are still refreshed.
        assertTrue(layout.extensions.resolve("character-assets/booky/manifest.json").exists())
    }

    @Test
    fun `missing embedded world book is materialized only on the first save`() = runBlocking {
        coordinator.saveEmbeddedCharacterAssets(cardWithBook())

        assertEquals(1, saveWorldBookCalls)
        assertEquals("booky_character_book", lastSavedBookId)
        val worldBookFile = layout.worlds.resolve("booky_character_book.json")
        assertTrue(worldBookFile.exists())

        // A later character save (or the boot-time rebuild) sees the file and keeps it as-is.
        val materializedBytes = Files.readAllBytes(worldBookFile)
        coordinator.saveEmbeddedCharacterAssets(cardWithBook())
        assertEquals(1, saveWorldBookCalls)
        assertTrue(materializedBytes.contentEquals(Files.readAllBytes(worldBookFile)))
    }
}
