package app.tellev.core.wechat

/**
 * 主动敲门（设计纪要 §8）的契约缝：懒刷新一次调用做三件事（心情近况 + 氛围事件 + 敲门），
 * 请求在 M4 的懒刷新处拼装，敲门的一节由这里出；解析出的 [KnockEvent] 由
 * [WechatGreetingOps.applyKnockEvents] 落进打招呼会话（M4 调）。频率上限（每刷新段最多 1 人，
 * 可配 0~3）与资格判断都在 [WechatGreetingOps.knockEligible] / [WechatGreetingOps.knockCandidates]。
 */
internal object WechatNearbyKnock {

    /** 一个敲门事件：某人主动给用户发了临时会话打招呼。 */
    data class KnockEvent(val personId: String, val text: String, val name: String = "")

    /**
     * 懒刷新请求里「主动敲门」的一节：资格 = 心情非「戒备 / 烦躁」、未被拒满 3 次、
     * 本刷新段还没敲过；人数按 [maxPerSegment]（设置项 `WechatSettings.knockMaxPerSegment`，
     * 0~3，默认 [WechatGreetingOps.MAX_KNOCKS_PER_SEGMENT]；0 = 关闭）。
     * 没有合格的人返回空串（这节整段不进请求，不教 AI 写敲门行）。
     */
    fun promptSection(
        data: WechatData,
        segmentKey: String,
        nowMillis: Long,
        maxPerSegment: Int = WechatGreetingOps.MAX_KNOCKS_PER_SEGMENT,
    ): String {
        val people = WechatGreetingOps.knockCandidates(data, segmentKey, maxPerSegment)
        if (people.isEmpty()) return ""
        val myName = data.userInfo.nickname.ifBlank { "User" }
        if (people.size == 1) {
            val person = people.first()
            val place = data.map?.places?.firstOrNull { it.id == person.placeId }?.displayName.orEmpty()
            return knockSectionText(
                person = person,
                profileText = WechatGreetingOps.profileText(person),
                placeName = place,
                myName = myName,
                nowMillis = nowMillis,
                segmentKey = segmentKey,
            )
        }
        return buildString {
            append("【主动敲门】这个刷新段（")
            append(segmentKey)
            append("）里，下面 ")
            append(people.size)
            append(" 人会各自主动给用户（")
            append(myName)
            append("）发一条打招呼开场，替他们每人写一条：\n")
            people.forEachIndexed { index, person ->
                val place = data.map?.places?.firstOrNull { it.id == person.placeId }?.displayName.orEmpty()
                append("【第 ").append(index + 1).append(" 人】").append(person.name).append("\n")
                append("【他的档案】").append(
                    WechatGreetingOps.profileText(person).ifBlank { "（世界观里的普通路人，按名字贴合普通人）" },
                )
                person.mood?.let { mood ->
                    append("\n【他此刻心情】").append(mood.mood)
                    if (mood.reason.isNotBlank()) append("（${mood.reason}）")
                }
                if (person.statusText.isNotBlank()) append("\n【他最近在干啥】").append(person.statusText)
                if (person.recentNotes.isNotEmpty()) {
                    append("\n【他最近的小动态】").append(person.recentNotes.take(3).joinToString("；"))
                }
                if (place.isNotBlank()) append("\n【他此刻的位置】").append(place)
                append("\n")
            }
            append("【输出要求】每条开场要贴合各自的身份、人设、时段和地点（陌生人第一次搭话的分寸），")
            append("只写下面这些人的敲门行，一人一行：\n")
            people.forEach { person ->
                append("[敲门]").append(person.name).append(": 内容\n")
            }
            append("名单外的人不要写，已经写过的人不要重复，不要多写。")
        }
    }

    /** 敲门一节的正文（[promptSection] 组装、单测直接打这里）。 */
    internal fun knockSectionText(
        person: WxNearbyPerson,
        profileText: String,
        placeName: String,
        myName: String,
        nowMillis: Long,
        segmentKey: String,
    ): String = buildString {
        append("【主动敲门】这个刷新段（")
        append(segmentKey)
        append("）里，")
        append(person.name)
        append(" 会主动给用户（")
        append(myName)
        append("）发一条打招呼开场，替他写这一条：\n")
        append("【他的档案】").append(profileText.ifBlank { "（世界观里的普通路人，按名字贴合普通人）" })
        person.mood?.let { mood ->
            append("\n【他此刻心情】").append(mood.mood)
            if (mood.reason.isNotBlank()) append("（${mood.reason}）")
        }
        if (person.statusText.isNotBlank()) append("\n【他最近在干啥】").append(person.statusText)
        if (person.recentNotes.isNotEmpty()) {
            append("\n【他最近的小动态】").append(person.recentNotes.take(3).joinToString("；"))
        }
        if (placeName.isNotBlank()) append("\n【他此刻的位置】").append(placeName)
        append("\n【输出要求】开场要贴合他的身份、人设、时段和地点（陌生人第一次搭话的分寸），只输出一行：\n")
        append("[敲门]")
        append(person.name)
        append(": 内容\n")
        append("没有别的人在这一段主动打招呼，不要多写、不要写别人的敲门行。")
    }

    /**
     * 解析懒刷新回复里的敲门行：`[敲门]人物名: 内容`，一行一个。给了 [data] 时按名字
     * （昵称精确匹配，其次包含）对回 [WechatNearbyPerson.id]，匹配不到的整行丢弃；
     * 没给 data 只解析出行（调用方自行对 id）。[WechatGreetingOps.MARK_KNOCK] 全角 / 半角
     * 括号都认。
     */
    fun parseEvents(reply: String, data: WechatData? = null): List<KnockEvent> {
        val regex = Regex("""[【\[]\s*${WechatGreetingOps.MARK_KNOCK}\s*[】\]]\s*([^\s:：\n]{1,24})\s*[:：]\s*(.+)""")
        val events = mutableListOf<KnockEvent>()
        for (raw in reply.lines()) {
            val line = raw.trim().trim('*', '`', '"', '“', '”').trim()
            val match = regex.find(line) ?: continue
            val name = match.groupValues[1].trim()
            val text = match.groupValues[2].trim()
            if (name.isEmpty() || text.isEmpty()) continue
            if (data == null) {
                events += KnockEvent(personId = "", text = text, name = name)
                continue
            }
            val person = data.nearbyPeople.firstOrNull { it.name == name }
                ?: data.nearbyPeople.firstOrNull { it.name.contains(name) || name.contains(it.name) }
                ?: continue
            events += KnockEvent(personId = person.id, text = text, name = name)
        }
        return events
    }
}
