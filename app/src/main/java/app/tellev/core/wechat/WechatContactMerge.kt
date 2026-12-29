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
     * 转正衔接 / 作息镜像（V4 docs/WECHAT_NEARBY_V4_DESIGN.md §2.4；2026-12-28 改覆盖语义）：
     * 已转正陌生人的三档作息（[WxNearbyPerson.routine]）是权威，**覆盖写**联系人的保底作息表
     * （[WxMapData.contactDefaults]）——那张表从此是档案作息派生出的缓存，供仍在读它的提示词
     * 材料 / 住户分组使用。homeStatus 等三句状态文案是陌生人档案私有，不迁移（联系人状态另有
     * 体系）。幂等：值没变时返回原数据。
     */
    fun withNearbyRoutineDefaults(data: WechatData): WechatData {
        val map = data.map ?: return data
        var changed = false
        val merged = LinkedHashMap(map.contactDefaults)
        for (person in data.nearbyPeople) {
            val routine = person.routine ?: continue
            val contactId = person.promotedContactId ?: continue
            val derived = WxContactPlaces(
                home = routine.home.takeIf { it.isNotBlank() },
                work = routine.work.takeIf { it.isNotBlank() },
                hangouts = routine.hangouts.filter { it.isNotBlank() }.distinct(),
            )
            if (merged[contactId] == derived) continue
            merged[contactId] = derived
            changed = true
        }
        if (!changed) return data
        return data.copy(map = map.copy(contactDefaults = merged))
    }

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
                    // 关联了附近档案（转正 promotedContactId / 世界书档案 worldBookRef）的联系人：
                    // 附近档案是统一档案的权威，重生成只刷新生成字段，底色与结构化档案
                    // 保留关联时写回的值，不被 AI 新档覆盖（否则关联会再分叉成两份不一致的档案）。
                    val linked = old.worldBookRef != null ||
                        current.nearbyPeople.any { it.promotedContactId == old.id }
                    old.copy(
                        nickname = fresh.nickname,
                        remark = fresh.remark,
                        gender = fresh.gender,
                        // 人群底色随重生成刷新（2026-12-26）；已关联附近档案时以档案为准。
                        shade = if (linked) old.shade else fresh.shade,
                        relation = fresh.relation,
                        persona = fresh.persona,
                        // 统一档案：未关联时结构化档案随重生成刷新；avatarPrompt 是用户可改字段，保留。
                        profile = if (linked) old.profile else fresh.profile,
                    )
                } ?: old
            }
        }
        val added = incoming.values.filter { fresh -> kept.none { it.id == fresh.id } }
        return linkWorldBookNearbyArchives(current.copy(contacts = kept + added))
    }

    /**
     * 增量添加：现有联系人完全不动（同名的也不刷新、不覆盖），只把本次结果里
     * 名字（归一化）/ id 都不冲突的新联系人追加到末尾（结果内部也去重）。
     * V5 §4.3 同名关联：附近的人 / 世界书档案里有同名且尚未关联任何联系人的——
     * 新建的联系人也挂上它；被跳过的同名把档案挂到既有同名联系人。不生成独立的一份。
     */
    fun appendNewContacts(current: WechatData, generated: List<WxContact>, nowMillis: Long = 0L): WechatData {
        val takenIds = current.contacts.mapTo(HashSet()) { it.id }
        val takenNames = current.contacts
            .flatMap { listOf(mergeNameKey(it.nickname), mergeNameKey(it.displayName())) }
            .filter { it.isNotEmpty() }
            .toMutableSet()
        val added = mutableListOf<WxContact>()
        // personId → contactId：本轮要建立的关联（新联系人 + 被跳过的同名既有联系人）。
        val links = mutableListOf<Pair<String, String>>()
        val linkedPersons = mutableSetOf<String>()
        for (fresh in generated) {
            val name = fresh.nickname.trim()
            val key = mergeNameKey(name)
            if (name.isEmpty() || fresh.id in takenIds || key.isEmpty() || key in takenNames) continue
            added += fresh
            takenIds += fresh.id
            takenNames += key
            mergeNameKey(fresh.displayName()).takeIf { it.isNotEmpty() }?.let { takenNames += it }
            unlinkedNearbyWithName(current, key, linkedPersons)?.let { person ->
                links += person.id to fresh.id
                linkedPersons += person.id
            }
        }
        // 同名被跳过的：把未关联的同名附近档案挂到既有联系人上（头像按 V5 §4.4 覆盖）。
        for (fresh in generated) {
            val key = mergeNameKey(fresh.nickname)
            if (key.isEmpty() || added.any { it.id == fresh.id }) continue
            val existing = findSameNameContact(current, fresh.nickname) ?: continue
            unlinkedNearbyWithName(current, key, linkedPersons)?.let { person ->
                links += person.id to existing.id
                linkedPersons += person.id
            }
        }
        var next = current.copy(contacts = current.contacts + added)
        for ((personId, contactId) in links) next = linkPersonToContact(next, personId, contactId, nowMillis)
        if (next == current) return current
        return linkWorldBookNearbyArchives(next)
    }

    /** 名字 key 归一化（trim + 去内部空白）+ 大小写折叠（英文名，V5 §4.1）：所有同名比较共用。 */
    fun mergeNameKey(name: String): String = WechatNearbyScan.normalizeName(name).lowercase()

    /**
     * 同名联系人（V5 §4.2）：昵称或显示名归一化后与 [name] 相等；[excludeContactId] 不参与
     * （转正场景排除自己）。找不到返回 null。
     */
    fun findSameNameContact(data: WechatData, name: String, excludeContactId: String? = null): WxContact? {
        val key = mergeNameKey(name)
        if (key.isEmpty()) return null
        return data.contacts.firstOrNull {
            it.id != excludeContactId &&
                (mergeNameKey(it.nickname) == key || mergeNameKey(it.displayName()) == key)
        }
    }

    /** 尚未关联任何联系人、名字 key 相同的附近档案（每个 person 一轮只挂一次）。 */
    private fun unlinkedNearbyWithName(
        data: WechatData,
        key: String,
        alreadyLinked: Set<String>,
    ): WxNearbyPerson? = data.nearbyPeople.firstOrNull {
        it.promotedContactId == null && it.id !in alreadyLinked && mergeNameKey(it.name) == key
    }

    /**
     * 同名合并落档（V5 §4.2，与 [app.tellev.core.wechat.WechatGreetingOps.promoteToContact] 的新建路径
     * 同一套迁移口径，只是不新建联系人）：附近档案 [personId] 挂到既有联系人 [contactId]——
     * 保留原联系人 id / 备注 / 聊天记录；头像一律覆盖（person 没出过图则保留联系人现有头像，
     * V5 §4.4）；临时会话原地改挂联系人（消息不搬、id 不重写）；陌生人朋友圈迁入主流；
     * 三档作息写进联系人保底表。幂等：档案或联系人不在档返回原数据。
     */
    fun linkPersonToContact(data: WechatData, personId: String, contactId: String, nowMillis: Long = 0L): WechatData {
        val person = data.nearbyPeople.firstOrNull { it.id == personId } ?: return data
        val contact = data.contacts.firstOrNull { it.id == contactId } ?: return data
        // 头像覆盖规则：person 为空时保留联系人现有头像（不清空）。
        // 裁剪图与原图必须成对取值：旧档 person 只有裁剪图、没有原图时，不能把联系人
// 上一张头像的原图配给这张裁剪图（点开看大图会看到上一个头像）。
        val usePersonAvatar = !person.avatarPath.isNullOrBlank()
        val avatarPath = if (usePersonAvatar) person.avatarPath.orEmpty() else contact.avatarPath
        val avatarOriginalPath = if (usePersonAvatar) person.avatarOriginalPath else contact.avatarOriginalPath
        val avatarPrompt = person.avatarPrompt.ifBlank { contact.avatarPrompt }
        val updatedContact = contact.copy(
            avatarPath = avatarPath,
            avatarOriginalPath = avatarOriginalPath,
            avatarPrompt = avatarPrompt,
            // 附近档案是统一档案的权威：底色非白时覆盖联系人自带的值（2026-12-26）。
            shade = person.shade.takeIf { it != WX_SHADE_NONE } ?: contact.shade,
            // 统一档案（2026-12-26）：附近档案有内容就写回 contact.profile——头像生成 / 关系提示词
            // 等直接读 contact.profile 的入口不再拿到关联前的旧档；person 档案为空保留原值。
            profile = person.profile.takeIf { it.hasContent() } ?: contact.profile,
            worldBookRef = contact.worldBookRef ?: person.worldBookRef,
        )
        var no = WechatMomentsOps.nextNo(data)
        val migratedMoments = person.moments.map { post ->
            post.copy(id = "wxp-link-" + java.util.UUID.randomUUID().toString().take(8), no = no++, contactId = contact.id)
        }
        val nearbyChat = NearbyChatStore.chat(data, personId)
        return withNearbyRoutineDefaults(
            data.copy(
                contacts = data.contacts.map { if (it.id == contact.id) updatedContact else it },
                chats = if (nearbyChat == null) data.chats else data.chats.map {
                    if (it.id != nearbyChat.id) it
                    else it.copy(contactId = contact.id, nearbyPersonId = "", nearbyMeta = null)
                },
                moments = data.moments + migratedMoments,
                nearbyPeople = data.nearbyPeople.map {
                    if (it.id != personId) it
                    else it.copy(interacted = true, persisted = true, promotedContactId = contact.id, moments = emptyList())
                },
            ),
        )
    }

    /**
     * 附近的人出图后回写关联联系人（V5 §4.4，单向：附近 → 联系人）；
     * [contactId] 为空或与档案的 promotedContactId 对不上时不动。
     */
    fun withAvatarFromNearby(
        data: WechatData,
        personId: String,
        contactId: String?,
        avatarPath: String,
        avatarOriginalPath: String = "",
    ): WechatData {
        if (contactId == null || avatarPath.isBlank()) return data
        if (data.nearbyPeople.firstOrNull { it.id == personId }?.promotedContactId != contactId) return data
        return data.copy(
            contacts = data.contacts.map {
                if (it.id != contactId) it
                else it.copy(
                    avatarPath = avatarPath,
                    // 成对更新：新裁剪图对应不到原图时宁可为空，不保留上一张头像的原图。
                    avatarOriginalPath = if (avatarOriginalPath.isNotBlank()) avatarOriginalPath
                    else if (it.avatarPath == avatarPath) it.avatarOriginalPath
                    else "",
                )
            },
        )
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
        return linkWorldBookNearbyArchives(cleaned.copy(contacts = generated.distinctBy { it.id }))
    }

    // ------------------------------------------------------------------
    // 删除联系人 / 换联系人后的附近档案收口（2026-12-28）
    // ------------------------------------------------------------------

    /** [removeContact] 的结果：清理后的数据 + 可以删盘的头像路径（仍被档案引用时不删）。 */
    data class ContactRemoval(
        val data: WechatData,
        val avatarPathsToDelete: List<String> = emptyList(),
    )

    /**
     * 删除联系人（纯函数，2026-12-28）：联系人会话 / 朋友圈 / 关系按旧口径清理；关联的附近
     * 档案**解绑**成普通陌生人（`promotedContactId=null`、招呼状态复位，见 [detachMissingContacts]）——
     * 档案、人设、位置、头像引用全部保留，可以重新打招呼 / 加好友。
     * [ContactRemoval.avatarPathsToDelete] = 旧头像里不再被任何联系人 / 附近档案引用的路径；
     * 文件删除由调用方执行（共用头像仍被附近档案引用时不删，避免附近页头像悬空）。
     */
    fun removeContact(data: WechatData, contactId: String): ContactRemoval {
        val previous = data.contact(contactId)
        val cleaned = with(WechatRelationshipOps) {
            WechatMomentsOps.cleanupRemovedContacts(
                data.copy(
                    contacts = data.contacts.filterNot { it.id == contactId },
                    chats = data.chats.filterNot { chat ->
                        chat.type == WX_CHAT_SINGLE && chat.contactId == contactId
                    },
                ),
                setOf(contactId),
            ).withoutRelationshipsOf(setOf(contactId))
        }
        val unlinked = detachMissingContacts(cleaned)
        val referenced = referencedAvatarPaths(unlinked)
        val stale = listOf(previous?.avatarPath.orEmpty(), previous?.avatarOriginalPath.orEmpty())
            .filter { it.isNotBlank() && it !in referenced }
        return ContactRemoval(unlinked, stale)
    }

    /**
     * 解绑指向不存在联系人的附近档案（旧档 / 换联系人后的遗留；幂等）：
     * `promotedContactId` 清空、`greetedMe` / `greetedByMe` 复位——会话已随联系人删除，
     * 不复位会出现假的「待回复」；档案 / 头像 / 作息引用都保留。顺带清掉 contactDefaults
     * 里已不存在联系人的孤儿条目（地图作息表只对联系人有效）。
     */
    fun detachMissingContacts(data: WechatData): WechatData {
        if (data.nearbyPeople.isEmpty() && data.map == null) return data
        val ids = data.contacts.mapTo(HashSet()) { it.id }
        val hasDangling = data.nearbyPeople.any { person ->
            person.promotedContactId?.let { it !in ids } == true
        }
        val map = data.map
        val hasOrphanDefaults = map != null && map.contactDefaults.keys.any { it !in ids }
        if (!hasDangling && !hasOrphanDefaults) return data
        return data.copy(
            nearbyPeople = if (hasDangling) {
                data.nearbyPeople.map { person ->
                    val contactId = person.promotedContactId
                    if (contactId != null && contactId !in ids) {
                        person.copy(promotedContactId = null, greetedMe = false, greetedByMe = false)
                    } else {
                        person
                    }
                }
            } else {
                data.nearbyPeople
            },
            map = if (hasOrphanDefaults) {
                map?.copy(contactDefaults = map.contactDefaults.filterKeys { it in ids })
            } else {
                map
            },
        )
    }

    /** 仍被联系人 / 附近档案引用的头像路径（非空）；删头像文件前先减掉这一组。 */
    fun referencedAvatarPaths(data: WechatData): Set<String> = buildSet {
        data.contacts.forEach { contact ->
            contact.avatarPath.takeIf { it.isNotBlank() }?.let(::add)
            contact.avatarOriginalPath.takeIf { it.isNotBlank() }?.let(::add)
        }
        data.nearbyPeople.forEach { person ->
            person.avatarPath?.takeIf { it.isNotBlank() }?.let(::add)
            person.avatarOriginalPath.takeIf { it.isNotBlank() }?.let(::add)
        }
    }

    /**
     * 把「已有联系人的世界书附近档案」关联起来（让先联系人后扫描 / 先扫描后联系人的终态一致）：
     *  - 带有 [WxNearbyPerson.worldBookRef] 的附近记录若没有转正但名字对上现有联系人（规范化后
     *    昵称或显示名相等）→ 补 `promotedContactId`，按转正口径标 interacted/persisted；
     *  - 该档案的陌生人朋友圈迁入主流（contactId 改指向联系人、重新编号），person.moments 清空；
     *  - 给联系人补 `worldBookRef`（仅当它为 null）。
     * 非世界书来源的附近记录不自动关联；幂等，没有可关联的返回原数据。
     */
    fun linkWorldBookNearbyArchives(data: WechatData): WechatData {
        if (data.nearbyPeople.isEmpty() || data.contacts.isEmpty()) return data
        val contactByName = HashMap<String, WxContact>()
        for (contact in data.contacts) {
            WechatNearbyScan.normalizeName(contact.nickname)
                .takeIf { it.isNotEmpty() }?.let { contactByName.putIfAbsent(it, contact) }
            WechatNearbyScan.normalizeName(contact.displayName())
                .takeIf { it.isNotEmpty() }?.let { contactByName.putIfAbsent(it, contact) }
        }
        var nextNo = WechatMomentsOps.nextNo(data)
        val migrated = mutableListOf<WxMomentPost>()
        val contactRefs = HashMap<String, WxWorldBookRef>()
        // 关联时把附近档案的底色补进联系人（2026-12-26：附近档案是统一档案的权威）。
        val contactShades = HashMap<String, String>()
        // 统一档案（2026-12-26）：附近档案有内容就写回 contact.profile（同 linkPersonToContact）。
        val contactProfiles = HashMap<String, WxNearbyProfile>()
        // 头像成对同步：世界书档案已有 AI 头像时，联系人也要拿到裁剪图 + 原图
        // （否则联系人资料页 / 媒体库没有原图，档案点开看大图能力丢失）。
        val contactAvatars = HashMap<String, Pair<String, String>>()
        var changed = false
        var chats = data.chats
        val nearby = data.nearbyPeople.map { person ->
            val ref = person.worldBookRef ?: return@map person
            val contact = person.promotedContactId?.let { id -> data.contacts.firstOrNull { it.id == id } }
                ?: contactByName[WechatNearbyScan.normalizeName(person.name)]
                ?: return@map person
            if (contact.worldBookRef == null) contactRefs.putIfAbsent(contact.id, ref)
            if (person.shade != WX_SHADE_NONE && contact.shade != person.shade) {
                contactShades.putIfAbsent(contact.id, person.shade)
            }
            if (person.profile.hasContent()) contactProfiles.putIfAbsent(contact.id, person.profile)
            if (!person.avatarPath.isNullOrBlank()) {
                contactAvatars.putIfAbsent(contact.id, person.avatarPath.orEmpty() to person.avatarOriginalPath)
            }
            if (person.promotedContactId == contact.id && person.interacted && person.persisted && person.moments.isEmpty()) {
                return@map person
            }
            val moved = person.moments.map { post ->
                post.copy(
                    id = "wxp-link-" + java.util.UUID.randomUUID().toString().take(8),
                    no = nextNo++,
                    contactId = contact.id,
                )
            }
            migrated += moved
            changed = true
            // 同一人的临时会话也跟着转正：联系人 id 与 person.id 不同（自动关联命中的是
            // 既有联系人），会话改挂 contactId、清临时标记，旧消息补发送人名（id 不重写）。
            val nearbyChat = chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.nearbyPersonId == person.id }
            if (nearbyChat != null) {
                chats = chats.map { chat ->
                    if (chat.id != nearbyChat.id) chat else chat.copy(
                        contactId = contact.id,
                        nearbyPersonId = "",
                        nearbyMeta = null,
                        messages = chat.messages.map { message ->
                            if (message.senderId == person.id) message.copy(senderName = person.name) else message
                        },
                    )
                }
            }
            person.copy(
                promotedContactId = contact.id,
                interacted = true,
                persisted = true,
                moments = emptyList(),
            )
        }
        if (!changed && contactRefs.isEmpty() && contactShades.isEmpty() && contactProfiles.isEmpty() &&
            contactAvatars.isEmpty()) return data
        val contacts = data.contacts.map { contact ->
            val ref = contactRefs[contact.id]
            val shade = contactShades[contact.id]
            val profile = contactProfiles[contact.id]
            val avatar = contactAvatars[contact.id]
            when {
                ref == null && shade == null && profile == null && avatar == null -> contact
                else -> contact.copy(
                    worldBookRef = if (ref != null && contact.worldBookRef == null) ref else contact.worldBookRef,
                    shade = shade ?: contact.shade,
                    profile = profile ?: contact.profile,
                    avatarPath = avatar?.first ?: contact.avatarPath,
                    avatarOriginalPath = avatar?.second ?: contact.avatarOriginalPath,
                )
            }
        }
        return withNearbyRoutineDefaults(
            data.copy(
                nearbyPeople = nearby,
                contacts = contacts,
                chats = chats,
                moments = if (migrated.isEmpty()) data.moments else data.moments + migrated,
            ),
        )
    }
}
