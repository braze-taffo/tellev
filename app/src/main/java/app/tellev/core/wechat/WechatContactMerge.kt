package app.tellev.core.wechat

/**
 * Merge of one AI contact generation into the phone's contact list.
 *
 * AI contacts are keyed by name ([aiContactId]), so a character the model produces again is
 * the same contact: it keeps its id, its chats, its group memberships and
 * the user's own edits to it (avatar, character link, blocking). The rules:
 *  - manual contacts always stay, and win over a generated contact with the same name;
 *  - an AI contact that is generated again gets its generated fields refreshed;
 *  - an AI contact that is not generated any more is removed together with its single chat
 *    (group chats stay; they simply no longer list that member as a contact).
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

    fun replaceAiContacts(current: WechatData, generated: List<WxContact>): WechatData {
        val manualNames = current.contacts
            .filter { it.source != "ai" }
            .flatMap { listOf(it.nickname.trim(), it.displayName().trim()) }
            .toSet()
        val incoming = generated
            .filter { it.nickname.isNotBlank() && it.nickname.trim() !in manualNames }
            .associateBy { it.id }
        val kept = current.contacts.mapNotNull { old ->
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
                }
            }
        }
        val added = incoming.values.filter { fresh -> kept.none { it.id == fresh.id } }
        val removedIds = current.contacts
            .filter { it.source == "ai" && it.id !in incoming }
            .map { it.id }
            .toSet()
        val pruned = current.copy(
            contacts = kept + added,
            chats = current.chats.filterNot { it.type == WX_CHAT_SINGLE && it.contactId in removedIds },
        )
        // A contact that left takes its feed presence along: posts, likes, comments (and the
        // replies to those comments).
        return WechatMomentsOps.cleanupRemovedContacts(pruned, removedIds)
    }
}
