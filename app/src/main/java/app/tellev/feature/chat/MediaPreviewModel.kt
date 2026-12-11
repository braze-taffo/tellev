package app.tellev.feature.chat

import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import app.tellev.core.media.MediaTagScanner
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import app.tellev.core.wechat.WechatReplyParser

/**
 * Display model of the fullscreen media preview (plugin media preview modal, index.js
 * L6076-L6660). Pure data + a pure builder so the grouping/classification is unit-testable;
 * the UI only renders. Two item kinds mirror the plugin's two views:
 *
 * - [MediaPreviewItem.Done] — generated media of a floor (regular view, newest floor first,
 *   in-floor creation order), the plugin's `collectFloorMedia`.
 * - [MediaPreviewItem.Pending] — queued/generating/failed records **plus** bare dormant tags
 *   with no record yet (pending/failed filter view), the plugin's `collectUnfulfilledMedia`.
 *   Bare tags are the rescue path for floors that never triggered (mode flips, imported
 *   chats, cooldown collisions): the user can retry them here.
 */
enum class MediaPreviewItemKind { PENDING, FAILED, GENERATING }

sealed class MediaPreviewItem {
    /** Generated media; everything the meta row / lightbox needs lives on the record. */
    data class Done(
        val record: MediaRecord,
        /** 1-based index among the floor's done items (plugin 第 N 张). */
        val seq: Int,
    ) : MediaPreviewItem()

    /** Not-yet-landed entry: an unfulfilled record or a bare dormant tag. */
    data class Pending(
        /** Existing record slot to retry through; null = bare tag, retried by slot creation. */
        val recordId: String?,
        val messageId: String,
        /** Slot this tag occupies in its floor (full-scan numbering, phone tags included). */
        val occurrence: Int,
        val promptHash: String,
        /** Character-tag-injected prompt; the enqueue input for a bare-tag retry. */
        val modifiedPrompt: String,
        val rawPrompt: String,
        val declare: String?,
        val mediaType: String,
        val kind: MediaPreviewItemKind,
        /** Failure reason when [kind] is FAILED. */
        val error: String?,
        /** 1-based index among the floor's pending items (plugin 第 N 个). */
        val seq: Int,
    ) : MediaPreviewItem()
}

/** One floor's preview entries; floors with no entries are left out entirely. */
data class MediaPreviewFloor(
    val messageId: String,
    /** 0-based floor number = message index (plugin/ST numbering), display only. */
    val index: Int,
    val isLatest: Boolean,
    /** Done items in creation order; rendered by the regular view. */
    val done: List<MediaPreviewItem.Done>,
    /** Pending items in tag order; rendered by the pending/failed filter view. */
    val pending: List<MediaPreviewItem.Pending>,
)

data class MediaPreviewModel(
    /** Floors newest → oldest. */
    val floors: List<MediaPreviewFloor>,
    /** Header badge count: pending + failed entries; generating is transient and not counted. */
    val retryableCount: Int,
) {
    val isEmpty: Boolean get() = floors.isEmpty()
}

/**
 * Builder inputs mirror what the coordinator already knows; see [build]. All scans run on the
 * caller's dispatcher (the coordinator builds off the main thread).
 */
object MediaPreviewModelBuilder {

    /**
     * Group the session's media into preview floors.
     *
     * @param messages current session messages (floor numbering = list index).
     * @param records persisted records of the session; ones whose floor is gone are dropped.
     * @param streamingRecords provisional streaming slots (messageId "streaming"); they hang
     *   off the last message like the plugin's in-flight media.
     * @param sourceMediaTypes media type per entry of [regexSources] (image/video), computed by
     *   the caller from the raw settings so filtered display sources keep their original type.
     * @param generatingHashes prompt hashes with a running job (coordinator processingHashes).
     * @param failedPrompts prompt hash → last failure (coordinator failedPrompts).
     * @param streamActive while a reply is generating, the last floor's bare tags are skipped:
     *   half-written tags fail the scan unstably and writes during streaming would be lost
     *   (plugin collectUnfulfilledMedia's stream guard). Records of that floor still show.
     */
    fun build(
        messages: List<ChatMessage>,
        records: List<MediaRecord>,
        streamingRecords: List<MediaRecord>,
        regexSources: List<String>,
        sourceMediaTypes: List<String>,
        characterTags: Map<String, String>,
        declareTagNames: List<String>,
        generatingHashes: Set<String>,
        failedPrompts: Map<String, String>,
        streamActive: Boolean,
    ): MediaPreviewModel {
        if (messages.isEmpty()) return MediaPreviewModel(emptyList(), 0)
        val messageIds = messages.mapTo(HashSet()) { it.id }
        val byFloor = records.filter { it.messageId in messageIds }.groupBy { it.messageId }
        // Streaming slots ride the last message (plugin inFlightMedia → 最新楼).
        val latest = messages.last()
        val streamingByFloor = if (streamingRecords.isEmpty()) emptyMap() else
            streamingRecords.groupBy { latest.id }

        val floors = mutableListOf<MediaPreviewFloor>()
        var retryable = 0
        for ((index, message) in messages.withIndex()) {
            val isLatest = index == messages.lastIndex
            val floorRecords = byFloor[message.id].orEmpty() + streamingByFloor[message.id].orEmpty()
            val aiFloor = message.role == MessageRole.Assistant || message.role == MessageRole.Character
            // Bare-tag scan only on AI floors (the trigger's own role gate); while streaming,
            // the last floor's text is still growing — its bare tags wait for the final scan.
            val scanText = if (aiFloor && (!isLatest || !streamActive)) message.content else ""

            val done = mutableListOf<MediaPreviewItem.Done>()
            val pending = mutableListOf<MediaPreviewItem.Pending>()
            for (record in floorRecords) {
                when (record.status) {
                    MediaGenStatus.DONE -> done += MediaPreviewItem.Done(record, seq = 0)
                    MediaGenStatus.ERROR -> {
                        pending += pendingItem(
                            record = record,
                            messageId = message.id,
                            kind = MediaPreviewItemKind.FAILED,
                            error = record.error,
                            modifiedPrompt = "",
                        )
                    }
                    MediaGenStatus.GENERATING, MediaGenStatus.QUEUED -> pending += pendingItem(
                        record = record,
                        messageId = message.id,
                        kind = MediaPreviewItemKind.GENERATING,
                        error = null,
                        modifiedPrompt = "",
                    )
                    MediaGenStatus.IDLE -> pending += pendingItem(
                        record = record,
                        messageId = message.id,
                        kind = MediaPreviewItemKind.PENDING,
                        error = null,
                        modifiedPrompt = "",
                    )
                }
            }

            if (scanText.isNotEmpty()) {
                val phoneRanges = WechatReplyParser.phoneBlockRanges(scanText)
                val tags = MediaTagScanner.scanMediaTagsMulti(
                    scanText,
                    regexSources,
                    characterTags,
                    declarePattern = MediaTagScanner.declareRegexOf(declareTagNames),
                ).filter { tag -> phoneRanges.none { tag.matchIndex in it } }
                for (tag in tags) {
                    // Slots with a record were added above (or in the done loop); hash matching
                    // covers streaming slots too (their messageId is still "streaming").
                    if (floorRecords.any { it.promptHash == tag.promptHash }) continue
                    val kind = when {
                        tag.promptHash in generatingHashes -> MediaPreviewItemKind.GENERATING
                        failedPrompts.containsKey(tag.promptHash) -> MediaPreviewItemKind.FAILED
                        else -> MediaPreviewItemKind.PENDING
                    }
                    pending += MediaPreviewItem.Pending(
                        recordId = null,
                        messageId = message.id,
                        occurrence = tag.occurrence,
                        promptHash = tag.promptHash,
                        modifiedPrompt = tag.modifiedPrompt,
                        rawPrompt = tag.rawPrompt,
                        declare = tag.declare,
                        mediaType = sourceMediaTypes.getOrNull(tag.sourceIndex) ?: MEDIA_TYPE_IMAGE,
                        kind = kind,
                        error = if (kind == MediaPreviewItemKind.FAILED) failedPrompts[tag.promptHash] else null,
                        seq = 0,
                    )
                }
            }

            if (done.isEmpty() && pending.isEmpty()) continue
            // In-floor ordering: done by creation time (plugin ts ascending), pending by tag
            // position (plugin pos ascending). seq numbering is per kind (第 N 张 / 第 N 个).
            val orderedDone = done
                .sortedBy { it.record.createdAtMillis }
                .mapIndexed { i, item -> item.copy(seq = i + 1) }
            val orderedPending = pending
                .sortedWith(compareBy({ it.occurrence }, { it.recordId ?: "" }))
                .mapIndexed { i, item -> item.copy(seq = i + 1) }
            retryable += orderedPending.count { it.kind != MediaPreviewItemKind.GENERATING }
            floors += MediaPreviewFloor(
                messageId = message.id,
                index = index,
                isLatest = isLatest,
                done = orderedDone,
                pending = orderedPending,
            )
        }
        return MediaPreviewModel(floors.asReversed(), retryable)
    }

    private fun pendingItem(
        record: MediaRecord,
        messageId: String,
        kind: MediaPreviewItemKind,
        error: String?,
        modifiedPrompt: String,
    ) = MediaPreviewItem.Pending(
        recordId = record.id,
        messageId = messageId,
        occurrence = record.occurrence,
        promptHash = record.promptHash,
        modifiedPrompt = modifiedPrompt,
        rawPrompt = record.rawPrompt,
        declare = record.declare,
        mediaType = record.mediaType,
        kind = kind,
        error = error,
        seq = 0,
    )
}
