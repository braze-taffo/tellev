package app.tellev.feature.creation

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.WorldBook
import app.tellev.core.storage.CharacterExporter
import app.tellev.core.storage.CharacterImporter
import app.tellev.core.storage.StDataStore
import java.util.UUID

internal fun checkedCharacterCard(session: CreationSession): CharacterCard {
    require(session.card.name.isNotBlank()) { UiStrings.get(S.crvm_error_name_required) }
    require(session.lore.all { it.content.isNotBlank() && (it.constant || it.keys.any(String::isNotBlank)) }) {
        UiStrings.get(S.crvm_error_lore_empty)
    }
    val issues = portableFrontendIssues(session.card.frontendHtml)
    require(issues.isEmpty()) { UiStrings.get(S.crvm_error_frontend_portable, issues.joinToString()) }
    return session.toCharacterCard()
}

internal fun checkedWorldBook(session: CreationSession): WorldBook {
    require(session.worldName.isNotBlank() && session.lore.isNotEmpty()) {
        UiStrings.get(S.crvm_error_worldbook_required)
    }
    require(session.lore.all { it.content.isNotBlank() && (it.constant || it.keys.any(String::isNotBlank)) }) {
        UiStrings.get(S.crvm_error_lore_empty)
    }
    return session.toWorldBook()
}

internal suspend fun CreationRepository.characterExportBytes(session: CreationSession, format: CharacterExportFormat): ByteArray {
    val card = checkedCharacterCard(session)
    val exporter = CharacterExporter()
    return when (format) {
        CharacterExportFormat.Json -> exporter.exportToJson(card).toByteArray(Charsets.UTF_8)
        CharacterExportFormat.Png -> {
            require(session.coverSha256.isNotBlank()) { UiStrings.get(S.crvm_error_cover_required_for_png) }
            val cover = readCover(session.id, session.coverSha256)
            exporter.exportToPng(card, cover).also { bytes ->
                val imported = CharacterImporter().importFromBytes(bytes, "character.png")
                require(imported.name == card.name && imported.firstMessage == card.firstMessage) {
                    UiStrings.get(S.crvm_error_png_export_roundtrip)
                }
            }
        }
    }
}

internal fun CreationSession.withArtifactId(): CreationSession = if (savedArtifactId.isBlank()) copy(
    savedArtifactId = "${if (kind == CreationKind.Character) "char" else "wb"}_${UUID.randomUUID()}",
) else this

/** Both the native editor and plugin calls use the same round-trip checks before committing. */
internal suspend fun CreationRepository.publishArtifact(
    prepared: CreationSession,
    store: StDataStore,
    checkWrite: suspend () -> Unit,
): String {
    return if (prepared.kind == CreationKind.Character) {
        val card = checkedCharacterCard(prepared)
        val json = CharacterExporter().exportToJson(card)
        val imported = CharacterImporter().importFromJson(json)
        require(imported.name == card.name && imported.firstMessage == card.firstMessage) {
            UiStrings.get(S.crvm_error_card_export_roundtrip)
        }
        if (prepared.coverSha256.isNotBlank()) {
            val cover = readCover(prepared.id, prepared.coverSha256)
            val png = CharacterExporter().exportToPng(card, cover)
            val pngCard = CharacterImporter().importFromBytes(png, "character.png")
            require(pngCard.name == card.name && pngCard.firstMessage == card.firstMessage) {
                UiStrings.get(S.crvm_error_cover_card_roundtrip)
            }
            checkWrite()
            store.importCharacter(card, cover, "character.png")
        } else {
            checkWrite()
            store.saveCharacter(card)
        }
        card.id
    } else {
        val book = checkedWorldBook(prepared)
        checkWrite()
        store.saveWorldBook(book)
        book.id
    }
}
