package app.tellev.feature.wechat

import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxMessage

/**
 * 聊天位置气泡点击的跳转解析（2026-12-29）：不再跳外部地图 app，一律解析成微信地图的
 * 目标——地点词典精确同名（[app.tellev.core.wechat.WechatLocationOps] 落档的同一套口径）。
 */
internal sealed interface WxLocationBubbleJump {
    /** 微信地图还没生成：提示先去生成地图。 */
    data object MapMissing : WxLocationBubbleJump

    /**
     * 地名还没上图：待规划（只有名字，等「规划新地点」增量请求补坐标）或根本不在词典
     * （老消息的地名早于地图 / 手工构造）。提示去地图规划后再点。
     */
    data object Unplanned : WxLocationBubbleJump

    /** 可跳：地点已上图（本地图钉或远方雾团），附带聚焦用的发送者头像 key 与浮条文案。 */
    data class Ready(
        /** 地点名（地图 [app.tellev.core.wechat.WxPlace.name]，跳入后按它找图钉 / 雾团）。 */
        val placeName: String,
        /**
         * 发送者在地图上的头像 key（`contact:<id>` / `nearby:<id>`，与 [wxMapHitKey] 同口径）；
         * null = 发送者是「我」或对不上地图上的人，只亮图章不播头像光圈。
         */
        val personKey: String?,
        /** 顶部浮条文案：「发送人 · 地点」（发送人对不上时只剩地点名）。 */
        val label: String,
    ) : WxLocationBubbleJump
}

/**
 * 解析一条位置消息的点击去向。地名按 trim 后精确匹配地点词典（落档时同名复用，所以
 * AI 写过的地名都在）；没上图（待规划 / 不在词典）→ [WxLocationBubbleJump.Unplanned]。
 */
internal fun wxLocationBubbleJump(data: WechatData, chat: WxChat, message: WxMessage): WxLocationBubbleJump {
    val map = data.map ?: return WxLocationBubbleJump.MapMissing
    val name = message.targetName.trim()
    val place = map.places.firstOrNull { it.name.trim() == name }
    if (name.isEmpty() || place == null || !place.planned) return WxLocationBubbleJump.Unplanned
    val senderLabel = message.senderLabel(data)
    return WxLocationBubbleJump.Ready(
        placeName = place.name,
        personKey = message.senderMapKey(data, chat),
        label = listOf(senderLabel, place.name).filter { it.isNotBlank() }.joinToString(" · "),
    )
}

/** 消息发送者的显示名（浮条用）：联系人displayName / 附近人名 / 群未登记发送者的兜底名；「我」= 我。 */
private fun WxMessage.senderLabel(data: WechatData): String = when {
    senderId == WX_ME -> "我"
    else -> data.contact(senderId)?.displayName()
        ?: data.nearbyPeople.firstOrNull { it.id == senderId }?.name
        ?: senderName.trim()
}

/**
 * 消息发送者在地图上的头像 key：senderId 直对联系人 / 附近的人；对不上（群聊未登记成员，
 * senderName 兜底）再按显示名在该群成员里找一遍；「我」与都对不上 = null。
 * key 口径与 [wxMapResolvePeople] 一致：`contact:<id>` / `nearby:<id>`。
 */
private fun WxMessage.senderMapKey(data: WechatData, chat: WxChat): String? {
    if (senderId == WX_ME) return null
    if (senderId.isNotBlank()) {
        if (data.contacts.any { it.id == senderId }) return "contact:$senderId"
        if (data.nearbyPeople.any { it.id == senderId }) return "nearby:$senderId"
    }
    val name = senderName.trim()
    if (name.isEmpty()) return null
    val contactId = chat.memberIds.firstOrNull { mid ->
        data.contact(mid)?.let { it.displayName().trim() == name || it.nickname.trim() == name } == true
    }
    if (contactId != null) return "contact:$contactId"
    val nearbyId = chat.memberIds.firstOrNull { mid ->
        data.nearbyPeople.firstOrNull { it.id == mid }?.name?.trim() == name
    }
    return nearbyId?.let { "nearby:$it" }
}
