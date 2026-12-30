package app.tellev.core.wechat

/**
 * 对端状态（微信会话统一，docs/WECHAT_CONVERSATION_UNIFY_DESIGN.md §3.1）：
 * 正式联系人 / 临时会话（附近的人）。不落盘，由 [WxChat.nearbyPersonId] 是否为空推导。
 */
enum class ChatPeerStatus { FORMAL, TEMPORARY }

/**
 * 联系人的音色配置（联系人级）。语义与 [WxContact] 的 tts 字段一一对应：
 * 可选项 null = 跟随 App 全局设置。陌生人没有音色（null），语音气泡退化为「点开看文字」。
 */
data class PeerVoiceSettings(
    val voice: String,
    val cfg: Double? = null,
    val timesteps: Int? = null,
    val emotion: Double? = null,
    val autoGenerate: Boolean = false,
    val autoPlay: Boolean = false,
)

/**
 * 单聊对端的身份视图：只做纯解析，不碰 IO / UI 资源。
 * 人设（世界书档案是异步读）与头像按 §3.2 留在策略 / UI 层解析。
 */
data class ChatPeer(
    /** 对端 id：联系人 = contact.id；陌生人 = person.id（同一 id 空间，转正不改）。 */
    val id: String,
    /** 显示名（联系人备注优先；陌生人 person.name）。 */
    val name: String,
    val gender: String,
    /** 提示词里的名字（[contactPromptName] 口径；陌生人 person.name）。 */
    val promptName: String,
    /** 音色配置；陌生人 null。 */
    val voice: PeerVoiceSettings?,
    val status: ChatPeerStatus,
) {
    val isContact: Boolean get() = status == ChatPeerStatus.FORMAL
}

/**
 * 单聊的对端；群聊没有单一对端（走 [WechatPromptKit.chatMembers] + 多联系人解析），返回 null。
 * `nearbyPersonId` 非空 → 临时会话；否则按 `contactId` 查联系人（查不到视为损坏会话，返回 null）。
 */
fun WechatData.peerOf(chat: WxChat): ChatPeer? {
    if (chat.type == WX_CHAT_GROUP) return null
    if (chat.nearbyPersonId.isNotBlank()) {
        val person = nearbyPeople.firstOrNull { it.id == chat.nearbyPersonId } ?: return null
        return ChatPeer(
            id = chat.contactId.ifBlank { person.id },
            name = person.name,
            gender = person.gender,
            promptName = person.name,
            voice = null,
            status = ChatPeerStatus.TEMPORARY,
        )
    }
    val contact = contact(chat.contactId) ?: return null
    return ChatPeer(
        id = contact.id,
        name = contact.displayName(),
        gender = contact.gender,
        promptName = contactPromptName(contact),
        voice = contact.peerVoiceSettings(),
        status = ChatPeerStatus.FORMAL,
    )
}

/** UI 显示名：联系人优先，其次附近档案（临时会话的视频通话 / 头像 / 横幅共用）。 */
fun WechatData.peerDisplayName(id: String): String =
    contact(id)?.displayName() ?: nearbyPeople.firstOrNull { it.id == id }?.name.orEmpty()

/** 临时会话对应的附近人档案（头像 / 档案资源由 UI 层按它解析）；正式会话返回 null。 */
fun WechatData.nearbyPersonOfChat(chat: WxChat): WxNearbyPerson? {
    if (chat.type == WX_CHAT_GROUP || chat.nearbyPersonId.isBlank()) return null
    return nearbyPeople.firstOrNull { it.id == chat.nearbyPersonId }
}

/** 联系人 → 语音气泡的音色配置；没绑定音色返回 null（气泡退化为「点开看文字」）。 */
fun WxContact.peerVoiceSettings(): PeerVoiceSettings? {
    if (ttsVoice.isBlank()) return null
    return PeerVoiceSettings(
        voice = ttsVoice,
        cfg = ttsCfg,
        timesteps = ttsTimesteps,
        emotion = ttsEmotion,
        autoGenerate = ttsAutoGenerate,
        autoPlay = ttsAutoPlay,
    )
}