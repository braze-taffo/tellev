package app.tellev.core.plugin.capabilities

import app.tellev.core.wechat.*

/** Same check for a new record and for a partial edit. Do not invalidate unrelated legacy data. */
internal fun validatePhoneEdit(previous: WechatData, next: WechatData) {
    // fork 口径：未同步时间是 WX_TIME_UNSYNCED（Long.MIN_VALUE），合法；只有「已同步但为负」才算坏数据。
    if ((wxTimeKnown(next.nowMillis) && next.nowMillis < 0) || next.momentsUnread < 0) invalid("phone")
    if (previous.wallet != next.wallet) next.wallet?.let { wallet ->
        if (wallet.sinceMillis < 0 || wallet.initializedAtMillis < 0 ||
            wallet.openingCents !in -MAX_CENTS..MAX_CENTS || listOf(wallet.debtCents, wallet.totalAssetsCents, wallet.cashAtInitCents)
                .any { it !in 0..MAX_CENTS } || wallet.history.any { it.cents !in 0..MAX_CENTS }
        ) invalid("wallet")
    }
    val ids = next.contacts.mapTo(hashSetOf()) { it.id }
    if (previous.relationships != next.relationships) {
        for ((id, record) in next.relationships) {
            if (previous.relationships[id] == record) continue
            if (id !in ids || id != record.contactId ||
                listOf(record.trust, record.affection, record.intimacy, record.devotion).any { it !in 0..100 }
            ) invalid("relationships")
        }
    }
    if (next.relLogs != previous.relLogs && next.relLogs.size > 100) invalid("relLogs")
    if (next.videoCalls != previous.videoCalls) {
        if (next.videoCalls.count { it.endedAtMillis == 0L } > 1) invalid("videoCalls")
        val retained = previous.videoCalls.associateBy { it.id }
        for (entry in next.videoCalls) {
            if (entry == retained[entry.id]) continue
            if (entry.id.isBlank() || entry.contactId !in ids || entry.durationSec < 0 ||
                entry.startedAtMillis < 0 || (entry.endedAtMillis != 0L && entry.endedAtMillis < entry.startedAtMillis) ||
                entry.direction !in setOf(WX_CALL_DIRECTION_IN, WX_CALL_DIRECTION_OUT)
            ) invalid("videoCalls")
        }
    }
    if (next.pendingVideoCall != previous.pendingVideoCall || next.videoCalls != previous.videoCalls) next.pendingVideoCall?.let {
        if (it.id.isBlank() || it.contactId !in ids || it.createdAtMillis < 0 ||
            next.videoCalls.any { call -> call.id == it.id }
        ) invalid("pendingVideoCall")
    }
}

private const val MAX_CENTS = WechatWalletOps.CENTS_LIMIT
