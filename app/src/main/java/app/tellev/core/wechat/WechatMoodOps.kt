package app.tellev.core.wechat

/**
 * 聊天回复里的即时心情回报（2026-12-27）：AI 在消息行之后另起一个 `<moods>` 块，
 * 每行 `名字|心情|一句话原因`，心情取 愉悦 / 平静 / 低落 / 烦躁 / 戒备 之一。
 * app 先把块剥掉（不进气泡），再把心情写回对端（联系人 / 附近的人 / 群成员）——
 * 和 `<location>` 同一套「strip → parse → 同事务写回」的即时反馈，不必等「刷状态」。
 */
object WechatMoodOps {

    private val MOOD_BLOCK = Regex(
        """<\s*moods\s*>(.*?)<\s*/\s*moods\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
private val MOOD_OPEN = Regex("""<\s*moods\s*>""", RegexOption.IGNORE_CASE)

    /** 一条心情回报：谁、什么心情、为什么。 */
    data class MoodEntry(val name: String, val mood: String, val reason: String)

    /** 从回复里剥掉全部 `<moods>` 块（含尾部多余空行），不让它变成气泡。 */
    fun stripMoodBlocks(reply: String): String {
        var out = MOOD_BLOCK.replace(reply, "")
        // 模型漏写 </moods>：闭合块剥完后若还剩起点标签，从它起全算块体（和 topics 同口径），
        // 免得心情行漏成聊天气泡。
        val unclosed = MOOD_OPEN.find(out)
        if (unclosed != null) out = out.substring(0, unclosed.range.first)
        return out.replace(Regex("""\n{3,}"""), "\n\n").trim()
    }

    /** 解析全部 `<moods>` 块；非法心情 / 缺名字的行直接丢弃。 */
    fun parseMoodEntries(reply: String): List<MoodEntry> {
        val out = mutableListOf<MoodEntry>()
        for (block in MOOD_BLOCK.findAll(reply)) {
            for (raw in block.groupValues[1].lines()) {
                val line = raw.trim().trimStart('-', '*', '·').trim()
                if (line.isEmpty()) continue
                val parts = line.split('|', '｜').map { it.trim() }
                if (parts.size < 2) continue
                val name = parts[0]
                val mood = parts[1].takeIf { it in WechatNearbyGenerator.MOODS } ?: continue
                if (name.isBlank()) continue
                out += MoodEntry(name = name, mood = mood, reason = parts.drop(2).joinToString("|").take(60))
            }
        }
        return out.take(12)
    }

    /**
     * 把心情写回当前会话的成员：附近的人写 [WxNearbyPerson.mood]（并带 changeMark，卡片箭头
     * 照常亮），联系人写 [WxContact.mood]；转正者两边都写，读侧优先链接的附近档案。
     * 只在名字能对上会话成员时才写——群聊里别人随口提到的人不会误伤存档。
     */
    fun apply(data: WechatData, chatId: String, entries: List<MoodEntry>): WechatData {
        if (entries.isEmpty()) return data
        val chat = data.chat(chatId) ?: return data
        val memberIds = when {
            chat.type == WX_CHAT_GROUP -> chat.memberIds.toSet()
            chat.nearbyPersonId.isNotBlank() -> setOf(chat.nearbyPersonId)
            chat.contactId.isNotBlank() -> setOf(chat.contactId)
            else -> emptySet()
        }
        if (memberIds.isEmpty()) return data
        // 名字 → 成员 id：模型看到的昵称可能来自联系人昵称（contactPromptName）或备注
        // （displayName），也可能直接照附近档案的名字写——三种都认，避免有备注时心情被丢弃。
        val byName = mutableMapOf<String, String>()
        for (id in memberIds) {
            data.contacts.firstOrNull { it.id == id }?.let { c ->
                byName[c.displayName()] = id
                byName[contactPromptName(c)] = id
                if (c.nickname.isNotBlank()) byName[c.nickname] = id
            }
            data.nearbyPeople.firstOrNull { it.id == id }?.let { p ->
                if (p.name.isNotBlank()) byName[p.name] = id
            }
            data.groupMember(id)?.let { c ->
                byName[c.displayName()] = id
                byName[contactPromptName(c)] = id
            }
        }
        val segment = WechatTimeFormat.nearbySegmentKey(data.nowMillis)
        val now = data.nowMillis
        var nearbyPeople = data.nearbyPeople
        var contacts = data.contacts
        var changed = false
        for (entry in entries) {
            val id = byName[entry.name] ?: continue
            val person = nearbyPeople.firstOrNull { it.id == id || it.promotedContactId == id }
            val contact = contacts.firstOrNull { it.id == id || it.id == person?.promotedContactId }
            if (person != null) {
                val index = nearbyPeople.indexOfFirst { it.id == person.id }
                if (index >= 0) {
                    val old = person.mood?.mood
                    val newMark = if (!old.isNullOrBlank() && old != entry.mood) {
                        val base = person.changeMark
                        (base?.copy(
                            fromMood = base.fromMood.takeIf { it.isNotBlank() } ?: old,
                            atMillis = now,
                        ) ?: WxPersonChangeMark(fromMood = old, atMillis = now))
                    } else {
                        person.changeMark
                    }
                    nearbyPeople = nearbyPeople.toMutableList().also {
                        it[index] = person.copy(
                            mood = WxMoodState(entry.mood, entry.reason),
                            moodSegment = segment,
                            changeMark = newMark.takeUnless { m -> m == null || m.isEmpty },
                        )
                    }
                    changed = true
                }
            }
            if (contact != null) {
                contacts = contacts.map {
                    if (it.id == contact.id) it.copy(mood = WxMoodState(entry.mood, entry.reason)) else it
                }
                changed = true
            }
        }
        if (!changed) return data
        return data.copy(contacts = contacts, nearbyPeople = nearbyPeople)
    }
}