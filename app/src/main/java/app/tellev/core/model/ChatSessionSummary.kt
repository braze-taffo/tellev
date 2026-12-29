package app.tellev.core.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 会话级私有标记：来源（正文列表据此过滤微信剧情分支）。 */
const val TELLEV_ORIGIN_KEY = "tellev_origin"
const val TELLEV_ORIGIN_WECHAT_BRANCH = "wechat_branch"

/** 分支会话元数据键（见 core/wechat/WechatStoryBranch.kt）。 */
const val TELLEV_BRANCH_META_KEY = "tellev_branch"

/** Navigation data only; never retain other sessions' messages in UI state. */
data class ChatSessionSummary(
    val id: String,
    val title: String,
    val lastMessageAtMillis: Long,
    /** 创建时间；0 = 未知 */
    val createdAtMillis: Long = 0L,
    /** 会话 jsonl 里的消息行数；-1 = 尚未统计 */
    val messageCount: Int = -1,
    /** 会话 jsonl 的字节数；0 = 未知 */
    val fileSizeBytes: Long = 0L,
    /** 会话头里的角色卡名称；空 = 头里没有，展示时回退到 title */
    val characterName: String = "",
    /** 会话文件的最后修改时间；0 = 未知 */
    val modifiedAtMillis: Long = 0L,
    /** header `chat_metadata.tellev_origin`；空 = 普通正文会话。 */
    val tellevOrigin: String = "",
) {
    /** 列表展示名：直接用角色卡名称，title 只在没有角色名时兜底。 */
    val displayTitle: String get() = characterName.ifBlank { title }
}

/** 头里的角色名：character_name → chat_metadata.characterName；没有就空，展示时回退 title。 */
fun headerCharacterName(rawHeader: JsonObject, metadata: JsonObject): String =
    (rawHeader["character_name"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        ?: (metadata["characterName"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        .orEmpty()

fun ChatSession.toSummary() = ChatSessionSummary(
    id = id,
    title = title,
    lastMessageAtMillis = messages.lastOrNull()?.createdAtMillis ?: 0L,
    createdAtMillis = messages.firstOrNull()?.createdAtMillis ?: 0L,
    messageCount = messages.size,
    characterName = headerCharacterName(rawHeader, metadata),
    modifiedAtMillis = messages.lastOrNull()?.createdAtMillis ?: 0L,
    tellevOrigin = (metadata[TELLEV_ORIGIN_KEY] as? JsonPrimitive)?.content.orEmpty(),
)
