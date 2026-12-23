package app.tellev.core.wechat

import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.media.MediaRecord
import app.tellev.core.storage.StDataStore
import app.tellev.core.wechat.WechatMediaLibrary.WxMediaEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Joins story media and phone documents without maintaining a second index. */
internal class WechatMediaRepository(
    private val dataStore: StDataStore,
    private val phones: WechatStore,
) {
    private val stories = MediaGenerationStore(dataStore.layout)
    private val root = dataStore.layout.root.toFile()

    suspend fun floors(id: String, title: String) = withContext(Dispatchers.IO) {
        val session = dataStore.readChatSession(id)
        WechatMediaLibrary.collectStoryFloors(stories.read(id), session.messages, id, title)
    }

    suspend fun avatars(id: String, title: String, characterId: String?) = withContext(Dispatchers.IO) {
        val entries = linkedMapOf<String, WxMediaEntry>()
        suspend fun add(session: String, name: String) {
            for (entry in WechatMediaLibrary.collectAvatars(phones.read(session), session, name)) {
                if (WechatMediaFiles.resolve(root, entry.path)?.isFile != true) continue
                val old = entries[entry.path]
                if (old == null || (!old.inUse && entry.inUse)) entries[entry.path] = entry
            }
        }
        add(id, title)
        if (!characterId.isNullOrBlank()) {
            for (sibling in dataStore.listChatSessionSummaries(characterId)) {
                if (sibling.id.isNotBlank() && sibling.id != id) {
                    add(sibling.id, sibling.title.ifBlank { sibling.displayTitle })
                }
            }
        }
        entries.values.toList()
    }

    /** Validate the selection against current documents. Only the avatar album may address
     * sibling sessions of this character. Story records are detached by the chat writer. */
    suspend fun delete(
        id: String,
        characterId: String?,
        entries: List<WxMediaEntry>,
        detachStory: (suspend (List<MediaRecord>) -> List<MediaRecord>)?,
    ) {
        val (story, phone) = entries.partition { it.source == WechatMediaLibrary.SRC_STORY }
        require(story.all { it.sessionId.ifBlank { id } == id && it.recordId.isNotBlank() })
        val grouped = phone.groupBy { it.sessionId.ifBlank { id } }
        if (grouped.keys.any { it != id }) {
            require(!characterId.isNullOrBlank())
            val siblings = dataStore.listChatSessionSummaries(characterId).mapTo(hashSetOf()) { it.id }
            require(grouped.all { (owner, items) ->
                owner == id || (owner in siblings && items.all { it.source in WechatMediaLibrary.AVATAR_SOURCES })
            })
        }
        val candidates = mutableSetOf<String>()
        for ((owner, selection) in grouped) {
            val wanted = selection.mapTo(hashSetOf()) { it.source to it.path }
            phones.update(owner) { document ->
                val available = WechatMediaLibrary.collectAvatars(document) +
                    if (owner == id) WechatMediaLibrary.collectSession(document) else emptyList()
                val found = available.filter { (it.source to it.path) in wanted }
                check(found.size == wanted.size)
                found.forEach {
                    candidates += it.path
                    candidates += it.posterPath
                }
                WechatMediaLibrary.detached(document, found)
            }
        }
        if (story.isNotEmpty()) {
            val selected = story.associate { it.recordId to it.path }
            val records = withContext(Dispatchers.IO) {
                stories.read(id).filter { it.sessionId == id && it.id in selected && it.relativePath == selected[it.id] }
            }
            check(records.size == selected.size)
            val removed = checkNotNull(detachStory)(records)
            check(removed.size == records.size)
            removed.forEach { record ->
                record.relativePath?.let(candidates::add)
                record.posterPath?.let(candidates::add)
            }
        }
        candidates.remove("")
        val unused = withContext(Dispatchers.IO) { stories.unreferenced(candidates) }
        phones.pruneMedia(unused)
    }
}
