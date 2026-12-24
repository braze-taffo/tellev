package app.tellev.core.wechat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import java.util.UUID

/** Both native gestures and RPC transactions run inside WechatStore.patch, against the latest balance. */
internal sealed class WalletTransaction {
    abstract fun apply(current: WechatData, reject: (String) -> Unit): WechatData

    data class Pay(
        val chatId: String, val cents: Long, val note: String, val type: String,
        val target: String, val packetCount: Int,
    ) : WalletTransaction() {
        override fun apply(current: WechatData, reject: (String) -> Unit): WechatData {
            val chat = current.chat(chatId) ?: return current
            val wallet = current.wallet
            val group = type == WX_MSG_REDPACKET && chat.type == WX_CHAT_GROUP
            val count = if (group) packetCount.coerceIn(1, chat.memberIds.size.coerceAtLeast(1)) else 1
            val balance = WechatWalletOps.balanceCents(current)
            val error = when {
                !current.timeSynced -> UiStrings.get(S.wx_error_time_not_synced)
                wallet == null || balance == null -> UiStrings.get(S.wx_error_wallet_not_initialized)
                cents < count -> UiStrings.get(S.wx_error_redpacket_split, count)
                cents > balance -> UiStrings.get(S.wx_error_insufficient, WechatWalletOps.format(balance))
                else -> null
            }
            if (error != null) { reject(error); return current }
            if (wallet == null) return current
            val message = WxMessage(
                id = newId(), senderId = WX_ME, type = type,
                amount = WechatWalletOps.amountText(cents), note = note.trim(), targetName = target.trim(),
                shares = if (group) WechatWalletOps.luckyShares(cents, count) else emptyList(),
                createdAtMillis = current.nowMillis,
            )
            val baseline = if (wallet.openingMessageIds == null && current.nowMillis == wallet.sinceMillis) {
                wallet.copy(openingMessageIds = WechatWalletOps.openingMessageIds(current, wallet.sinceMillis))
            } else wallet
            return current.copy(wallet = baseline, chats = current.chats.map {
                if (it.id != chatId) it else chat.copy(messages = chat.messages + message)
            })
        }
    }

    data class Edit(val field: String, val cents: Long) : WalletTransaction() {
        override fun apply(current: WechatData, reject: (String) -> Unit): WechatData {
            val wallet = current.wallet ?: return current
            return current.copy(wallet = when (field) {
                "balance" -> WechatWalletOps.withEditedBalance(wallet, current, cents)
                "assets" -> wallet.copy(totalAssetsCents = cents,
                    cashAtInitCents = WechatWalletOps.balanceCents(current) ?: wallet.cashAtInitCents)
                "debt" -> wallet.copy(debtCents = cents)
                else -> return current
            })
        }
    }

    data class Answer(val chatId: String, val messageId: String, val action: String) : WalletTransaction() {
        override fun apply(current: WechatData, reject: (String) -> Unit): WechatData {
            val chat = current.chat(chatId) ?: return current
            val message = chat.messages.firstOrNull { it.id == messageId } ?: return current
            if (message.actionState.isNotEmpty() || message.senderId == WX_ME) return current
            val claim = action == WX_ACTION_CLAIMED
            if (message.type != (if (claim) WX_MSG_REDPACKET else WX_MSG_TRANSFER)) return current
            if (claim && message.shares.isNotEmpty()) {
                return WechatReplyAssembler.claimByMe(current, chatId, messageId,
                    claimedNotice = { sender, cents ->
                        UiStrings.get(S.wx_sys_redpacket_group_claimed, sender, WechatWalletOps.amountText(cents))
                    },
                    missedNotice = { sender -> UiStrings.get(S.wx_sys_redpacket_missed, sender) },
                    nowMillis = current.nowMillis,
                )
            }
            val sender = current.contact(message.senderId)?.displayName() ?: message.senderName
            val notice = when (action) {
                WX_ACTION_CLAIMED -> UiStrings.get(S.wx_sys_redpacket_claimed, sender)
                WX_ACTION_ACCEPTED -> UiStrings.get(S.wx_sys_transfer_accepted, sender)
                else -> UiStrings.get(S.wx_sys_transfer_returned, sender)
            }
            val messages = chat.messages.map { if (it.id == messageId) it.copy(actionState = action) else it } +
                WxMessage(id = newId(), senderId = "", type = WX_MSG_SYSTEM, text = notice, createdAtMillis = current.nowMillis)
            return current.copy(chats = current.chats.map { if (it.id == chatId) chat.copy(messages = messages) else it })
        }
    }

    companion object {
        private fun newId() = "wxm-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(6)}"
        fun parseBalance(text: String) = WechatWalletOps.centsOf(text)
            ?: text.trim().takeIf { it.matches(Regex("""[¥￥]?0+(\.0+)?元?""")) }?.let { 0L }
    }
}
