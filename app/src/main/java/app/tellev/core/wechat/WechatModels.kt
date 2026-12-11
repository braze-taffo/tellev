package app.tellev.core.wechat

import kotlinx.serialization.Serializable

/**
 * WeChat module data model (native WeChat-like phone, original design — no third-party plugin
 * code). Persisted per chat session as one JSON document under `<root>/wechat/<sessionId>.json`;
 * media files live under `user/images/` and only their relative paths are stored here.
 */

/** Contact gender values. */
const val WX_GENDER_UNKNOWN = "unknown"
const val WX_GENDER_MALE = "male"
const val WX_GENDER_FEMALE = "female"

/** Chat types. */
const val WX_CHAT_SINGLE = "single"
const val WX_CHAT_GROUP = "group"

/** Story-floor filters for [WechatSettings.storyContextFilter]. */
const val WX_STORY_FILTER_ALL = "all"
const val WX_STORY_FILTER_INSIDE = "inside"
const val WX_STORY_FILTER_OUTSIDE = "outside"

/** Message types. Text messages carry the raw content; media messages keep [WxMessage.text] as
 *  the original prompt tag so the model context keeps seeing it (media-auto-gen parity).
 *  Voice: [WxMessage.text] is what was said. Red packet / transfer / location: the payload
 *  sits in [WxMessage.amount] / [WxMessage.note] / [WxMessage.targetName]. Quote: a text reply
 *  carrying [WxMessage.quoteText]. */
const val WX_MSG_TEXT = "text"
const val WX_MSG_IMAGE = "image"
const val WX_MSG_VIDEO = "video"
const val WX_MSG_SYSTEM = "system"
const val WX_MSG_VOICE = "voice"
const val WX_MSG_REDPACKET = "redpacket"
const val WX_MSG_TRANSFER = "transfer"
const val WX_MSG_LOCATION = "location"
const val WX_MSG_QUOTE = "quote"

/** User actions on a red packet / transfer ([WxMessage.actionState]); "" = not acted on yet. */
const val WX_ACTION_CLAIMED = "claimed"
const val WX_ACTION_ACCEPTED = "accepted"
const val WX_ACTION_RETURNED = "returned"

/**
 * The declare block in front of a picture / video: the model's one-sentence Chinese summary
 * of what the media shows, written `[img_Declare]…[/img_Declare]` right before the
 * `[image]…[/image]` tag (same notation as the story chat, see MediaTagScanner).
 */
const val WX_DECLARE_IMAGE = "[img_Declare]"
const val WX_DECLARE_VIDEO = "[video_Declare]"

/** The declare block's opening tag for a `WX_MSG_IMAGE` / `WX_MSG_VIDEO` item. */
fun declareOpenTag(type: String): String = if (type == WX_MSG_VIDEO) WX_DECLARE_VIDEO else WX_DECLARE_IMAGE

/** The declare block's closing tag for a `WX_MSG_IMAGE` / `WX_MSG_VIDEO` item. */
fun declareCloseTag(type: String): String = if (type == WX_MSG_VIDEO) "[/video_Declare]" else "[/img_Declare]"

/** Media delivery states for [WxMessage.mediaStatus]. */
const val WX_MEDIA_PENDING = "pending"
const val WX_MEDIA_GENERATING = "generating"
const val WX_MEDIA_DONE = "done"
const val WX_MEDIA_ERROR = "error"

/** Sender id used for the user's own messages. */
const val WX_ME = "me"

@Serializable
data class WxContact(
    val id: String,
    /** Display name (WeChat shows the remark when set). */
    val nickname: String,
    /** User-assigned remark; wins over [nickname] in lists. */
    val remark: String = "",
    val gender: String = WX_GENDER_UNKNOWN,
    /** Relationship description fed to the model as persona context. */
    val relation: String = "",
    /** Free-form persona description fed to the model. */
    val persona: String = "",
    /** Avatar path relative to the data root; blank = initials fallback. */
    val avatarPath: String = "",
    /** Linked app character card id; when set, the card file doubles as the avatar. */
    val characterId: String = "",
    /**
     * AI 头像的提示词（「角色特征提示词」栏）：头像批量/单发生成时写在这里，用户可改，
     * 重新生成按它出图。空 = 还没生成过。
     */
    val avatarPrompt: String = "",
    /**
     * AI 头像的原图（裁剪前）路径，相对数据根；点头像可拿它重新裁剪。空 = 头像不是
     * AI 生成的（上传或角色卡），没有原图可裁。
     */
    val avatarOriginalPath: String = "",
    val blocked: Boolean = false,
    /** "manual" | "ai" */
    val source: String = "manual",
) {
    fun displayName(): String = remark.ifBlank { nickname }
}

@Serializable
data class WxMessage(
    val id: String,
    /** [WX_ME] or a contact id; [senderName] is the fallback display for unlisted group senders. */
    val senderId: String,
    val senderName: String = "",
    val type: String = WX_MSG_TEXT,
    /** Text content; for media messages the original `[image]…`/`[video]…` tag. */
    val text: String = "",
    /** Text messages: the thought the model wrote after `[内心]` — words nobody in the story hears. Blank on everything else. */
    val inner: String = "",
    /** Picture / video: the Chinese summary the model wrote in front of the tag; shown and fed back, never generated from. */
    val declare: String = "",
    val mediaStatus: String = "",
    /** Generated media path relative to the data root (see [WX_MEDIA_DONE]). */
    val mediaPath: String = "",
    /** "png" | "mp4" | … */
    val mediaFormat: String = "png",
    /** First-frame poster for videos, path relative to the data root. */
    val posterPath: String = "",
    val mediaError: String = "",
    val createdAtMillis: Long = 0L,
    /** Floor index of the story message that produced this entry (-1 = user/phone-side). */
    val floorIndex: Int = -1,
    val fromAi: Boolean = false,
    /** Red packet / transfer amount in yuan as written ("66.66"); blank when unparsable. */
    val amount: String = "",
    /** Red packet greeting, transfer description or the location's street address. */
    val note: String = "",
    /** Transfer recipient (blank = the user) or the location's place name. */
    val targetName: String = "",
    /** Voice message length in seconds (derived from the transcript length). */
    val durationSec: Int = 0,
    /** Quote reply: the quoted message's sender and text ([senderId] may be blank). */
    val quoteSenderId: String = "",
    val quoteSenderName: String = "",
    val quoteText: String = "",
    /** Red packet / transfer state after the user tapped it (see [WX_ACTION_CLAIMED]). */
    val actionState: String = "",
)

@Serializable
data class WxChat(
    val id: String,
    /** [WX_CHAT_SINGLE] or [WX_CHAT_GROUP]. */
    val type: String,
    /** Single chat: the peer contact id. */
    val contactId: String = "",
    /** Group chat fields. */
    val groupName: String = "",
    val memberIds: List<String> = emptyList(),
    val unread: Int = 0,
    val pinned: Boolean = false,
    val messages: List<WxMessage> = emptyList(),
)

@Serializable
data class WxUserInfo(
    val nickname: String = "",
    val avatarPath: String = "",
    /**
     * 「我」的角色描述。微信自有存档：跟随正文身份拷贝而来，或用户在「我」页手填。
     * 填什么注入什么（聊天与朋友圈 prompt 的「用户描述」段），不再隐式继承。
     */
    val description: String = "",
)

/** Moments author id for the user's own posts, likes and comments ([WX_ME]). */
const val WX_MOMENT_ME = WX_ME

/** One picture slot of a moments post; generated through the shared media pipeline. */
@Serializable
data class WxMomentImage(
    val id: String,
    /** English image prompt; the only thing stored until the picture exists. */
    val prompt: String,
    /** Generated file path relative to the data root; blank until [WX_MEDIA_DONE]. */
    val path: String = "",
    /** [WX_MEDIA_PENDING] / GENERATING / DONE / ERROR. */
    val status: String = WX_MEDIA_PENDING,
    val error: String = "",
    /** [WX_MSG_IMAGE] (default) or [WX_MSG_VIDEO]: pictures and videos share the slot. */
    val type: String = WX_MSG_IMAGE,
    /** The Chinese summary in front of the prompt ([WxMessage.declare]). */
    val declare: String = "",
    /** "png" | "mp4" | … */
    val format: String = "png",
    /** First-frame poster for videos, path relative to the data root. */
    val posterPath: String = "",
)

/**
 * One comment (or reply to another comment) under a moments post. [replyToId] is blank for a
 * direct comment on the post; otherwise the id of the comment being answered.
 */
@Serializable
data class WxMomentComment(
    val id: String,
    /** A contact id, or [WX_MOMENT_ME] for the user. */
    val authorId: String,
    val text: String,
    val replyToId: String = "",
    val createdAtMillis: Long = 0L,
    val fromAi: Boolean = false,
    /** Story floor that produced this comment; blank = not from the story. */
    val storyMessageId: String = "",
    /**
     * The user commented under a contact's post and the post's author still owes a reply; set
     * for the user's own comments only, cleared when the author answers.
     */
    val awaitingReply: Boolean = false,
    /**
     * The comment's stable number within its post (1-based, gaps kept after deletions): the
     * model references it as `动态号.序号` (`id="3.2"` / `replyTo="3.2"`). Zero on data written
     * before the field existed; [WechatMomentsOps.withCommentNos] backfills those by position.
     */
    val no: Int = 0,
)

/**
 * One moments post. [no] is the stable number the model references (`#no` in the injected
 * text, `post="no"` in likes/comments) — it is assigned once at creation and never changes.
 * [contactId] is blank for the user's own posts. Stories from a regenerated floor are
 * withdrawn through [storyMessageId].
 */
@Serializable
data class WxMomentPost(
    val id: String,
    val no: Int,
    /** Author contact id; blank = the user. */
    val contactId: String,
    val text: String = "",
    val images: List<WxMomentImage> = emptyList(),
    val createdAtMillis: Long = 0L,
    /** From the phone-side requests or the story floors; the user's own writes are false. */
    val fromAi: Boolean = false,
    /** Story floor that produced this post; blank = not from the story. */
    val storyMessageId: String = "",
    /** Liker ids in like order: contact ids or [WX_MOMENT_ME]. */
    val likes: List<String> = emptyList(),
    val comments: List<WxMomentComment> = emptyList(),
    /**
     * The user's own post that no contact has liked or commented on yet; shown as the
     * 「待互动」 bar until an interaction arrives (and kept when a round produced none).
     */
    val awaitingInteractions: Boolean = false,
)

/**
 * Settings that belong to one conversation's phone rather than to the phone as a device: which
 * world books (and entries) ride along and how story floors are filtered. A new conversation of
 * the same character starts from a copy of the previous one's values, then goes its own way.
 */
@Serializable
data class WechatSessionSettings(
    val worldBookIds: List<String> = emptyList(),
    /** Entries unchecked for the phone, per world book id (absent book = every enabled entry). */
    val worldBookExcludedEntries: Map<String, List<String>> = emptyMap(),
    val storyContextFloors: Int = 10,
    val storyContextFilter: String = WX_STORY_FILTER_ALL,
    val storyContextFilterTags: String = "",
)

/**
 * The filter pair that carries no story at all, put back to whole floors (the defaults):
 *  - the seeded default of the 12-07 build (whole floors + the example tag `content`), which is
 *    the app's example and not a user choice;
 *  - 「只保留标签内的内容」 with no tag, which an earlier migration wrote for the pair above.
 *    It used to fall back to whole floors; since 「空标签不留层」 it keeps nothing but the
 *    greeting, so a phone migrated then sends its requests without any recent story.
 * A pair the user deliberately chose is left alone.
 */
fun WechatSessionSettings.withoutEmptyStoryFilter(): WechatSessionSettings =
    if ((storyContextFilter == WX_STORY_FILTER_ALL && storyContextFilterTags == "content") ||
        (storyContextFilter == WX_STORY_FILTER_INSIDE && storyContextFilterTags.isBlank())
    ) {
        copy(storyContextFilter = WX_STORY_FILTER_ALL, storyContextFilterTags = "")
    } else {
        this
    }

/**
 * One story floor's contribution to the phone: the floor is identified by its message id and
 * the time it carried at import, so a floor whose time the user changed (or that is deleted)
 * has the messages it produced removed before it is read again. Edits that leave the time
 * alone never touch the phone — not even to redo WeChat-side edits.
 */
@Serializable
data class WxStoryImport(
    val storyMessageId: String,
    /**
     * The floor's resolved time (tag, or block-inferred) as it stood at import. Default 0
     * covers documents written before this field existed (they carried `contentHash`
     * instead): 0 never matches a real floor time, so those records re-import once — the
     * documented upgrade behaviour for the hash → time switch. Without the default, reading
     * an old document would throw and every phone write would report 数据不可读.
     */
    val floorTime: Long = 0L,
    /** Ids of the phone messages created from this floor. */
    val messageIds: List<String> = emptyList(),
    /** Ids of the moments posts created from this floor (withdrawn with the floor). */
    val momentPostIds: List<String> = emptyList(),
    /** Comments this floor created, as `postId:commentId`. */
    val momentCommentIds: List<String> = emptyList(),
    /** Likes this floor created, as `postId:likerId` (withdrawn by removing the liker). */
    val momentLikes: List<String> = emptyList(),
)

/** One session's whole phone state. */
@Serializable
data class WechatData(
    val userInfo: WxUserInfo = WxUserInfo(),
    val contacts: List<WxContact> = emptyList(),
    val chats: List<WxChat> = emptyList(),
    val moments: List<WxMomentPost> = emptyList(),
    /**
     * The clock when the moments were last refreshed: the earliest time a refreshed post may
     * carry (a floor of the timeline the feed has already covered). 0 = never refreshed; the
     * first refresh then reaches one day back.
     */
    val momentsRefreshedAt: Long = 0L,
    /** Posts that arrived while the moments page was closed; cleared when it is opened. */
    val momentsUnread: Int = 0,
    /**
     * The phone's "now" in epoch millis: the one clock the phone and the story share. Every
     * reply starts from it and names the time it ends at. 0 = not synced yet — nothing on the
     * phone may be dated, so sending and generating are refused until the story (or the user,
     * by hand) names a time.
     */
    val nowMillis: Long = 0L,
    /**
     * Where the story's timeline has reached: the newest valid time tag across its AI floors.
     * Recomputed on every sync and allowed to move backwards (a regenerated floor can take the
     * story back in time). 0 = the story carries no time tag.
     */
    val storyTimeMillis: Long = 0L,
    /**
     * Whether the clock has been realigned to the story once (older builds seeded it with the
     * real clock, which must not survive as a seemingly-synced time). Set by the first sync.
     */
    val clockMigrated: Boolean = false,
    /** This conversation's own settings; null = not initialized yet (see WechatViewModel). */
    val sessionSettings: WechatSessionSettings? = null,
    /** What the story's floors have added to the phone, per floor. */
    val storyImports: List<WxStoryImport> = emptyList(),
    /**
     * 微信身份的拷贝来源：上次「跟随正文身份」时拷贝的身份 id（null = 还没拷贝过）。
     * 微信的用户信息是自有存档（[WxUserInfo]），从不实时读 App；这个字段只用于检测
     * 正文选择的身份是否已经换人——换了就进「我」页时询问是否跟随。
     */
    val personaSourceId: String? = null,
) {
    fun contact(id: String): WxContact? = contacts.firstOrNull { it.id == id }

    /** False until the clock has a time to stand on (S0 — the phone is read-only then). */
    val timeSynced: Boolean get() = nowMillis > 0L

    fun chat(id: String): WxChat? = chats.firstOrNull { it.id == id }

    fun momentPost(id: String): WxMomentPost? = moments.firstOrNull { it.id == id }

    /** Author display name of a moments post / comment / like: contact, or the user's nickname. */
    fun momentAuthorName(authorId: String): String = when {
        authorId == WX_ME || authorId.isBlank() ->
            userInfo.nickname.ifBlank { app.tellev.core.i18n.UiStrings.get(app.tellev.core.i18n.S.wx_me_default_nickname) }
        else -> contact(authorId)?.displayName() ?: authorId
    }

    /** Chat display name: peer remark/nickname, or the group name. */
    fun chatDisplayName(chat: WxChat): String = when (chat.type) {
        WX_CHAT_GROUP -> chat.groupName
        else -> contact(chat.contactId)?.displayName() ?: ""
    }
}

/**
 * Copy a persona into the phone's own user info: the one-shot "跟随正文身份" action. The
 * phone keeps this snapshot afterwards — nothing re-reads the app, so edits on either side
 * stay independent until the user follows again.
 */
fun WechatData.withPersonaCopied(persona: app.tellev.core.model.Persona?): WechatData {
    if (persona == null) return this
    return copy(
        userInfo = userInfo.copy(
            nickname = persona.name.trim(),
            description = persona.description.trim(),
        ),
        personaSourceId = persona.id,
    )
}

/**
 * Whether the story's persona has drifted from the phone's own copy: another persona was
 * picked (different id), or the current persona's name/description was edited so the
 * snapshot in the phone no longer matches. A hand-edited nickname on the phone counts too
 * — following is always an explicit choice, never silent.
 */
fun WechatData.personaDiffersFromPhone(persona: app.tellev.core.model.Persona?): Boolean {
    persona ?: return false
    return persona.id != personaSourceId ||
        userInfo.nickname != persona.name.trim() ||
        userInfo.description != persona.description.trim()
}
