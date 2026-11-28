package app.tellev.core.storage

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.regex.CharacterRegexApplier
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

private const val GREETING_VERSIONS_KEY = "tellev_greeting_macro_versions"
private const val GREETING_COUNT_KEY = "tellev_greeting_source_count"

/**
 * Backfill [CharacterRegexApplier]'s Normal-phase marker on chats whose text was already
 * normalized elsewhere but carries no `tellev_regex_normal_versions` metadata:
 *
 *  - SillyTavern JSONL imported into tellev (ST ran Normal regex when the message arrived), and
 *  - chats written by tellev releases that predate the marker.
 *
 * Display and prompt building treat an unmarked message as "Normal not applied yet" and run the
 * Normal phase again; for a non-idempotent rule (`/a/g` -> `aa`) that turns a legacy `aa` into
 * `aaaa` on every render. Marking the message keeps the future generation/edit paths untouched:
 * they still run Normal exactly once and then mark the slot they wrote.
 *
 * Tellev's lazily initialized greeting floors carry `tellev_greeting_macro_versions`: unvisited
 * alternate-greeting slots (`0 until tellev_greeting_source_count` whose version entry is not `1`)
 * have not run `withProcessedGreeting` yet and must stay unmarked so Normal regex still runs once
 * when the user swipes to them.
 *
 * Only `metadata` is extended. `content`, `swipes`, `raw` and every other field are preserved, so
 * the lossless ST round-trip is unaffected. The marker is deliberately **memory-only**:
 * [app.tellev.core.storage.codec.ChatJsonlCodec] strips the private key from the written ST
 * `extra`, and this read-time backfill re-derives it on every load, keeping the JSONL clean and
 * the marker in sync without a storage-format change. When nothing needs migration the original
 * [session] instance is returned, keeping identity/equality for callers comparing cached models.
 */
internal fun migrateLegacyNormalProcessing(session: ChatSession): ChatSession {
    var migrated = false
    val messages = session.messages.map { message ->
        // The selected swipe is the marker the display/prompt paths consult. A legacy message has
        // no mark at all, so this also identifies messages whose other slots still need filling.
        if (CharacterRegexApplier.isNormalProcessed(message)) return@map message
        val marked = markProcessedSwipeSlots(message)
        if (marked !== message) migrated = true
        marked
    }
    return if (migrated) session.copy(messages = messages) else session
}

/**
 * Mark already-normalized swipe slots of [message], leaving slots that already carry a marker
 * (and unvisited tellev alternate-greeting slots) untouched.
 *
 * [CharacterRegexApplier.markNormalProcessed] addresses the slot selected by `swipeIndex`, so the
 * index is walked over eligible slots and restored afterwards. A message without swipes is treated
 * as one slot, mirroring how ST keeps the selected text in `mes`.
 */
private fun markProcessedSwipeSlots(message: ChatMessage): ChatMessage {
    val slotCount = message.swipes.size.coerceAtLeast(1)
    val greetingVersions = message.metadata[GREETING_VERSIONS_KEY] as? JsonArray
    val greetingCount = (message.metadata[GREETING_COUNT_KEY] as? JsonPrimitive)?.intOrNull
        ?: greetingVersions?.size
        ?: 0
    var marked = message
    var changed = false
    for (slot in 0 until slotCount) {
        if (greetingVersions != null && slot < greetingCount) {
            val visited = (greetingVersions.getOrNull(slot) as? JsonPrimitive)?.intOrNull == 1
            if (!visited) continue
        }
        val candidate = marked.copy(swipeIndex = slot)
        if (CharacterRegexApplier.isNormalProcessed(candidate)) continue
        marked = CharacterRegexApplier.markNormalProcessed(candidate)
        changed = true
    }
    // Restore the caller-visible selection; only metadata was meant to change.
    return if (changed) marked.copy(swipeIndex = message.swipeIndex) else message
}
