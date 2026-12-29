package app.tellev.core.wechat

import kotlinx.serialization.Serializable
import java.util.UUID

/** 内容版本（提示词档位）：纯文字，不配图不配视频。 */
const val WX_TIER_TEXT = "text"
/** 内容版本（提示词档位）：可以发图片。 */
const val WX_TIER_IMAGE = "image"
/** 内容版本（提示词档位）：可以发视频。 */
const val WX_TIER_VIDEO = "video"

/** 全部内容版本，按选择菜单里的顺序。 */
val WX_TIERS: List<String> = listOf(WX_TIER_TEXT, WX_TIER_IMAGE, WX_TIER_VIDEO)

/**
 * 视频通话提示词可选的档位：文字版（无画面通话）与生图版（带画面帧）；视频版没有通话。
 */
val WX_CALL_TIERS: List<String> = listOf(WX_TIER_TEXT, WX_TIER_IMAGE)

/** A prompt the user wrote for a slot. The built-in text is never one of these (see [WechatPromptSlot]). */
@Serializable
data class WechatPromptPreset(
    /** Fixed for the preset's life; a slot's selection points at it, so renaming changes nothing else. */
    val id: String,
    /** What the slot's picker shows. */
    val name: String,
    /** The text a request is built from. Blank counts as no text: the slot falls back to its built-in one. */
    val text: String,
)

/** A fresh id for a new [WechatPromptPreset]. */
fun newPromptPresetId(): String = "p-${UUID.randomUUID().toString().substring(0, 8)}"

/**
 * The prompt slots of the WeChat module. Each slot offers its built-in text — the same on every
 * phone, read-only — plus whatever presets the user added for it ([WechatSettings.promptPresets]).
 */
enum class WechatPromptSlot(val id: String) {
    /** Prepended to every phone-side request. */
    JAILBREAK("jailbreak"),
    /** Output rules of a one-on-one window. */
    SINGLE("single"),
    /** Output rules of a video call turn (appended after the regular chat reminder). */
    CALL("call"),
    /** How a nearby stranger behaves (attitude / persona rules; shared by greeting chats and calls). */
    NEARBY("nearby"),
    /** How a stranger weighs a friend request (verdict framing; the verdict protocol stays app-side). */
    FRIEND_REQUEST("friendRequest"),
    /** Output rules of a group window. */
    GROUP("group"),
    /** The rules the story chat gets for the WeChat inside it (injected as a world book entry). */
    STORY("story"),
    /** Rules of the request that writes the contacts. */
    AI_CONTACTS("aiContacts"),
    /** Rules of the request that writes the contacts' avatar prompts (single text, no tiers). */
    CONTACT_AVATAR("contactAvatar"),
    /** Rules of the 「AI 代发」 request: writes the user's own outgoing messages. */
    PROXY_SEND("proxySend"),
    /** Rules of the moments requests (refresh / 生成互动). */
    MOMENTS("moments"),
    /**
     * The reminder said once more as the very last line of every story request: the reply
     * must carry a `<CurrentDateTime>` time tag. See [WechatStoryBridge.TIME_TAG_REMINDER]
     * for why it rides the tail instead of a depth entry.
     */
    TIME_TAG("timeTag"),
    /** 剧情分支结算式融入的总结任务（独立调用，不走正文预设；输出契约 app 侧固定）。 */
    STORY_BRANCH_SUMMARY("storyBranchSummary");

    /**
     * Whether the built-in text asks for pictures / videos at all. These slots come in one text
     * per content tier ([WX_TIERS]): the text tier has no picture and no video message, the image
     * tier pictures only, the video tier videos only — the active ComfyUI preset produces one
     * kind of file, so a window cannot be given both. The call slot is tiered too, but only
     * text and image ([WX_CALL_TIERS]): calls exist on those two tiers and nowhere else.
     */
    val tiered: Boolean
        get() = tierChoices.isNotEmpty()

    /** The content tiers this slot's built-in text comes in ([WX_TIERS], or [WX_CALL_TIERS] for CALL). */
    val tierChoices: List<String>
        get() = when (this) {
            SINGLE, GROUP, STORY, MOMENTS, NEARBY -> WX_TIERS
            CALL -> WX_CALL_TIERS
            else -> emptyList()
        }

    /**
     * The built-in text of content tier [tier] ([WX_TIERS]; anything else reads as the text
     * tier). It lives in the app and not on the phone, so a new build's wording reaches every
     * user of the slot, and a user's own presets are never rewritten.
     *
     * [worldBookImageRules] picks the image tier's picture lines: true when the request's world
     * book has image rules of its own ([WechatPromptKit.worldBookHasImageRules]) and the text
     * leaves the wording of the two tags to it. It changes nothing in the other tiers.
     */
    fun defaultText(tier: String, worldBookImageRules: Boolean = false): String = when (this) {
        JAILBREAK -> WechatPromptKit.INITIAL_JAILBREAK_PROMPT
        SINGLE -> WechatPromptKit.initialSingleChatPrompt(normalizeTier(tier), worldBookImageRules)
        CALL -> WechatPromptKit.initialCallPrompt(normalizeTier(tier))
        NEARBY -> WechatPromptKit.initialNearbyPrompt(normalizeTier(tier), worldBookImageRules)
        FRIEND_REQUEST -> WechatPromptKit.initialFriendRequestPrompt()
        GROUP -> WechatPromptKit.initialGroupChatPrompt(normalizeTier(tier), worldBookImageRules)
        STORY -> WechatPromptKit.initialStoryWechatPrompt(normalizeTier(tier), worldBookImageRules)
        AI_CONTACTS -> WechatPromptKit.initialContactPrompt()
        CONTACT_AVATAR -> WechatPromptKit.initialContactAvatarPrompt()
        PROXY_SEND -> WechatPromptKit.initialProxySendPrompt()
        MOMENTS -> WechatPromptKit.initialMomentsPrompt(normalizeTier(tier), worldBookImageRules)
        TIME_TAG -> WechatStoryBridge.TIME_TAG_REMINDER
        STORY_BRANCH_SUMMARY -> WechatPromptKit.initialStoryBranchSummaryPrompt()
    }

    /** The built-in text of the text tier. */
    fun defaultText(): String = defaultText(WX_TIER_TEXT)
}

/** [tier] when it is one of [WX_TIERS]; anything else (an old or damaged settings file) is the text tier. */
fun normalizeTier(tier: String?): String = if (tier in WX_TIERS) tier!! else WX_TIER_TEXT

/**
 * Whether a window on content tier [tier] can hold video calls: the text tier (voice call, no
 * picture frames) and the image tier both can; the video tier has no calls at all.
 */
fun tierSupportsCall(tier: String?): Boolean = normalizeTier(tier) != WX_TIER_VIDEO

/**
 * Whether a call on content tier [tier] generates picture frames: image tier yes, text tier no
 * (the text tier does no image generation, so its call page shows a backdrop instead).
 */
fun tierCallHasFrames(tier: String?): Boolean = normalizeTier(tier) == WX_TIER_IMAGE

/**
 * Whether a slot on content tier [tier] asks the model for media of kind [mediaType]
 * ([WX_MSG_IMAGE] or [WX_MSG_VIDEO]).
 */
fun tierAllows(tier: String, mediaType: String): Boolean = when (normalizeTier(tier)) {
    WX_TIER_TEXT -> false
    WX_TIER_IMAGE -> mediaType != WX_MSG_VIDEO
    else -> mediaType == WX_MSG_VIDEO
}

/**
 * The unrestricted legacy read of a media kind: what a slot on no particular tier (null — the
 * default of the assembly functions, and what old stored data reads as) keeps. Both kinds.
 */
fun tierShows(tier: String?, mediaType: String): Boolean = tier == null || tierAllows(tier, mediaType)

/** The presets a slot has. */
fun WechatSettings.promptPresets(slot: WechatPromptSlot): List<WechatPromptPreset> = promptPresets[slot.id].orEmpty()

/**
 * The preset a slot has picked, or null when it is on its built-in text: nothing is picked, the
 * pick points at a preset that is gone, or the picked preset has no text.
 */
fun WechatSettings.pickedPrompt(slot: WechatPromptSlot): WechatPromptPreset? {
    val pickedId = promptSelection[slot.id] ?: return null
    return promptPresets(slot).firstOrNull { it.id == pickedId && it.text.isNotBlank() }
}

/**
 * The content tier a slot's built-in text is read in ([WechatPromptSlot.tiered] slots; the text
 * tier when nothing was ever chosen).
 */
fun WechatSettings.slotTier(slot: WechatPromptSlot): String = normalizeTier(promptTiers[slot.id])

/**
 * The text a request is built from for [slot]: the picked preset's, else the built-in one of
 * its tier — read with the world book's image rules ([WechatPromptSlot.defaultText]) when
 * [worldBookImageRules] is set. A picked preset is sent as written either way.
 */
fun WechatSettings.promptText(slot: WechatPromptSlot, worldBookImageRules: Boolean = false): String =
    pickedPrompt(slot)?.let { it.text.trim() } ?: slot.defaultText(slotTier(slot), worldBookImageRules)
