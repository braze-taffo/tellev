package app.tellev.core.wechat

/**
 * Merge of one AI contact generation into the phone's contact list.
 *
 * AI contacts are keyed by name ([aiContactId]), so a character the model produces again is
 * the same contact: it keeps its id, its chats, its group memberships and
 * the user's own edits to it (avatar, character link, blocking). The rules:
 *  - manual contacts always stay, and win over a generated contact with the same name;
 *  - an AI contact that is generated again gets its generated fields refreshed;
 *  - an AI contact that is not generated any more stays as it is: a generation only ever
 *    adds and refreshes, it never removes. Keyword-triggered world books reveal the cast
 *    gradually, so a later generation sees only part of the story and must not wipe the
 *    contacts an earlier one produced. Taking a contact off the phone is a manual act.
 */
object WechatContactMerge {

    /**
     * Id of an AI-generated contact: its nickname. The model only ever names contacts, so the
     * name is the identity and a regenerated character is the same contact. `me` is the user's
     * own sender id and stays reserved.
     */
    fun aiContactId(nickname: String): String {
        val name = nickname.trim()
        return if (name == WX_ME) "wxa-$name" else name
    }

    fun mergeAiContacts(current: WechatData, generated: List<WxContact>): WechatData {
        val manualNames = current.contacts
            .filter { it.source != "ai" }
            .flatMap { listOf(it.nickname.trim(), it.displayName().trim()) }
            .toSet()
        val incoming = generated
            .filter { it.nickname.isNotBlank() && it.nickname.trim() !in manualNames }
            .associateBy { it.id }
        val kept = current.contacts.map { old ->
            when {
                old.source != "ai" -> old
                else -> incoming[old.id]?.let { fresh ->
                    old.copy(
                        nickname = fresh.nickname,
                        remark = fresh.remark,
                        gender = fresh.gender,
                        relation = fresh.relation,
                        persona = fresh.persona,
                    )
                } ?: old
            }
        }
        val added = incoming.values.filter { fresh -> kept.none { it.id == fresh.id } }
        return current.copy(contacts = kept + added)
    }

    /**
     * 增量添加：现有联系人完全不动（同名的也不刷新、不覆盖），只把本次结果里
     * 名字/ id 都不冲突的新联系人追加到末尾（结果内部也去重）。
     */
    fun appendNewContacts(current: WechatData, generated: List<WxContact>): WechatData {
        val takenIds = current.contacts.mapTo(HashSet()) { it.id }
        val takenNames = current.contacts
            .flatMap { listOf(it.nickname.trim(), it.displayName().trim()) }
            .filter { it.isNotEmpty() }
            .toMutableSet()
        val added = mutableListOf<WxContact>()
        for (fresh in generated) {
            val name = fresh.nickname.trim()
            if (name.isEmpty() || fresh.id in takenIds || name in takenNames) continue
            added += fresh
            takenIds += fresh.id
            takenNames += name
            fresh.displayName().trim().takeIf { it.isNotEmpty() }?.let { takenNames += it }
        }
        if (added.isEmpty()) return current
        return current.copy(contacts = current.contacts + added)
    }

    /**
     * 全量替换：清空全部现有联系人（含手动添加）——对应的单聊、朋友圈内容、攻略记录
     * 一并清理（与单个删除联系人同口径），再按本次 AI 结果重建联系人列表。
     */
    fun replaceAllContacts(current: WechatData, generated: List<WxContact>): WechatData {
        val removed = current.contacts.mapTo(HashSet()) { it.id }
        val withoutChats = current.copy(
            chats = current.chats.filterNot { it.type == WX_CHAT_SINGLE && it.contactId in removed },
        )
        val cleaned = with(WechatRelationshipOps) {
            WechatMomentsOps.cleanupRemovedContacts(withoutChats, removed)
                .withoutRelationshipsOf(removed)
        }
        return cleaned.copy(contacts = generated.distinctBy { it.id })
    }
}
