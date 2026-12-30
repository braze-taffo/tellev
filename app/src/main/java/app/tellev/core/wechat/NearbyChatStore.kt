package app.tellev.core.wechat

import java.util.UUID

/**
 * 陌生人临时会话的存取适配（docs/WECHAT_CONVERSATION_UNIFY_DESIGN.md §3.4 硬约束 1）。
 *
 * 会话本体存在 [WechatData.chats] 里（[WxChat.nearbyPersonId] 非空 = 临时）；
 * [WxGreetingChat] 只是纯视图，在读写边界与打招呼纯函数之间转换，不落盘。
 * 旧档的 `greetingChats` key 由 `ignoreUnknownKeys` 静默忽略。
 */
internal object NearbyChatStore {

    /** 某人的临时会话（转正后 `nearbyPersonId` 清空，这里就查不到了）。 */
    fun chat(data: WechatData, personId: String): WxChat? =
        data.chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.nearbyPersonId == personId }

    /** 全部临时会话的打招呼视图（敲门手感 / 未读 / 历史都按它算）。 */
    fun views(data: WechatData): List<WxGreetingChat> = data.chats.mapNotNull(::toView)

    /** 某人的打招呼视图；没有会话返回 null。 */
    fun view(data: WechatData, personId: String): WxGreetingChat? = chat(data, personId)?.let(::toView)

    /** 写入一人的会话（没有则建）：视图 → `chats` + `nearbyMeta`。 */
    fun put(data: WechatData, view: WxGreetingChat): WechatData {
        val existing = chat(data, view.personId)
        val meta = view.toMeta()
        return if (existing == null) {
            data.copy(
                chats = data.chats + WxChat(
                    id = newChatId(data, view.personId),
                    type = WX_CHAT_SINGLE,
                    contactId = view.personId,
                    nearbyPersonId = view.personId,
                    nearbyMeta = meta,
                    messages = view.messages,
                    // 临时会话默认开「AI 帮我想回复」（2026-12-28）：窗口级开关显式置开，
                    // 不落全局默认（false）。用户可 ⋯ 菜单关。
                    topicCards = true,
                ),
            )
        } else {
            data.copy(
                chats = data.chats.map {
                    if (it.id != existing.id) it else it.copy(messages = view.messages, nearbyMeta = meta)
                },
            )
        }
    }

    /**
     * 用一组视图整体替换临时会话（[WechatGreetingOps.applyKnockEvents] / 横幅已读这类
     * 「一次改所有人」的操作）。联系人 / 群聊会话原样保留；会话 id 与其它字段沿用旧行。
     */
    fun replace(data: WechatData, views: List<WxGreetingChat>): WechatData {
        val byPerson = data.chats.mapNotNull { c ->
            c.nearbyPersonId.takeIf { it.isNotBlank() }?.let { it to c }
        }.toMap()
        val others = data.chats.filter { it.nearbyPersonId.isBlank() }
        var chats = others
        for (view in views) {
            val existing = byPerson[view.personId]
            chats = chats + if (existing == null) {
                WxChat(
                    id = newChatId(data.copy(chats = chats), view.personId),
                    type = WX_CHAT_SINGLE,
                    contactId = view.personId,
                    nearbyPersonId = view.personId,
                    nearbyMeta = view.toMeta(),
                    messages = view.messages,
                    // 同 put：临时会话默认开「AI 帮我想回复」。
                    topicCards = true,
                )
            } else {
                existing.copy(messages = view.messages, nearbyMeta = view.toMeta())
            }
        }
        return data.copy(chats = chats)
    }

    /** 删除一人的临时会话（删除 / 拉黑 / 换一批刷掉）。不影响联系人会话。 */
    fun remove(data: WechatData, personId: String): WechatData =
        data.copy(chats = data.chats.filterNot { it.nearbyPersonId == personId })

    /** 批量删除临时会话（世界书条目移除 / 换一批）。 */
    fun removeAll(data: WechatData, personIds: Set<String>): WechatData =
        data.copy(chats = data.chats.filterNot { it.nearbyPersonId in personIds })

    private fun WxGreetingChat.toMeta() = WxNearbyChatMeta(
        ended = ended,
        lastActiveSegment = lastActiveSegment,
        knockReason = knockReason,
        knockFallback = knockFallback,
        knockSeen = knockSeen,
        readMessageCount = readMessageCount,
        pendingFriendRequest = pendingFriendRequest,
        friendRequestReason = friendRequestReason,
        friendRequestSettled = friendRequestSettled,
    )

    private fun toView(chat: WxChat): WxGreetingChat? {
        if (chat.type != WX_CHAT_SINGLE || chat.nearbyPersonId.isBlank()) return null
        val meta = chat.nearbyMeta ?: WxNearbyChatMeta()
        return WxGreetingChat(
            personId = chat.nearbyPersonId,
            messages = chat.messages,
            lastActiveSegment = meta.lastActiveSegment,
            ended = meta.ended,
            knockReason = meta.knockReason,
            knockFallback = meta.knockFallback,
            knockSeen = meta.knockSeen,
            readMessageCount = meta.readMessageCount,
            pendingFriendRequest = meta.pendingFriendRequest,
            friendRequestReason = meta.friendRequestReason,
            friendRequestSettled = meta.friendRequestSettled,
        )
    }

    /** 单聊沿用对端 id（与 `openSingleChat` 一致）；已被占用时用短随机 id。 */
    private fun newChatId(data: WechatData, personId: String): String =
        personId.takeIf { id -> data.chats.none { it.id == id } }
            ?: ("wxc-" + UUID.randomUUID().toString().substring(0, 8))
}