package app.tellev.core.wechat

/**
 * 位置标签协议的提示词侧（M2；设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md §2 / §18.6 / §18.7）。
 *
 * 2026-12-24 改版：规则段从「正文里的微信」世界书条目末尾 / STORY 槽位默认文本里撤出
 * （老用户存了槽位文本收不到、条目又离生成点太远正文常忽略），改为**请求组装时拼接**
 * 的尾部段落——与时间标签同一注入点（ChatCompletionEvents.withTailPrompt，所有脚本之后、
 * 全请求最末），全体用户生效。措辞只此一份：[storyTailSection] 给正文尾部，
 * [singleChatTailSection] 给微信私聊系统提示词末尾，[groupChatTailSection] 给群聊系统提示词末尾，
 * 三处共用 [placeDictionary]；[branchTailSection] 给剧情分支请求尾部（2026-12-28）。
 */
internal object WechatLocationPrompt {

    /** 新地名的口径（两处共用）：照抄词典优先，真新地点才允许起新名，且写法要稳定。 */
    private const val NEW_PLACE_RULE =
        "人物去了词典里没有的新地方时可以写一个新地名——新名要具体（带主体，如「江棠家」而不是「家」），" +
            "此后每轮沿用同一写法，app 会把它记进地图的待规划列表。"

    /**
     * 地点词典（【地点词典】段）。名字全部来自已解析的 [WxMapData]：本城地点 + 各远方区域
     * 及其下辖地点；待规划的生地名也列（正是 AI 自己起过的名字，给出来才能保持写法一致）。
     * 一场空（既无地点也无区域）返回 null——没有词典就不教位置声明。
     */
    fun placeDictionary(map: WxMapData): String? {
        val local = map.places.filter { it.region.isBlank() && it.name.isNotBlank() }.map { it.name }
        val regionLines = map.fogRegions.mapNotNull { region ->
            val names = map.places.filter { it.region == region.name && it.name.isNotBlank() }.map { it.name }
            if (names.isEmpty()) null else "远方区域「${region.name}」：${names.joinToString("、")}"
        }
        if (local.isEmpty() && regionLines.isEmpty()) return null
        return buildString {
            append("【地点词典】地点必须一字不差照抄下面的名字，不要换说法（「江棠家」不要写成「XX 的公寓」）。")
            append(NEW_PLACE_RULE)
            append('\n')
            if (local.isNotEmpty()) append("本地：${local.joinToString("、")}\n")
            regionLines.forEach { append(it).append('\n') }
        }.trimEnd()
    }

    /**
     * 正文侧尾部位置声明段（WechatStoryBridge 拼进尾部）。[data.map] 为 null 或词典为空返回
     * null：正文不教 `<location>`（微信聊天侧与解析端照常工作，只是不主动教）。
     * 2026-12-28 二期：签名改收 [WechatData]，尾部补「此刻已知」名单（未拉黑联系人 + 「我」，
     * 位置走 [WechatRoutine.effectivePlace]），措辞改「出场过就写（含中途离场）、写正文结束时
     * 的位置」——旧措辞「此刻所在的地点」会让模型把中途离场的人筛掉；不再单列「我此刻在」一行。
     */
    fun storyTailSection(data: WechatData): String? {
        val map = data.map ?: return null
        val dictionary = placeDictionary(map) ?: return null
        val myPlace = map.myPlace.ifBlank { map.myFogRegion }
        val known = buildList {
            add(knownPlaceLine("我", myPlace))
            for (contact in data.contacts) {
                if (contact.blocked) continue
                val place = WechatRoutine.effectivePlace(data, contact, data.nowMillis)
                    ?.let { it.first.ifBlank { it.second } }
                    .orEmpty()
                add(knownPlaceLine(contactPromptName(contact), place))
            }
        }.joinToString("；")
        return buildString {
            appendLine("【位置声明】每次回复都要带一个 <location>…</location> 块" +
                "（它不是微信块，与 <wechat> / <moments> 平级，放在正文里；嵌在 <game> 等外层包裹标签里也照常有效）：")
            appendLine("块内每行「角色=地点」。这轮里任何时段出场过的人都要写——说了话、有动作、被「我」见到或提起，" +
                "包括中途离场 / 睡着的人；地点写 TA 在这段正文结束时所在的地方。" +
                "每次回复必带，一次都不能漏；没出场的人才不写。")
            appendLine("角色用联系人名单里的昵称，用户本人写「我」；人物去了远处别的城市写成「地点@区域」（如 老家@江城），" +
                "app 会把 TA 归进那个远方区域。")
            appendLine("没换地点也要写：下面「此刻已知」里有 TA，就照抄那个地点；挪了才换成词典里的别的地点。")
            appendLine("此刻已知：$known。")
            append(dictionary)
        }.trimEnd()
    }

    /**
     * 微信单聊系统提示词末尾的位置声明段（每轮必带）：正式私聊（普通模式 buildChatSystemPrompt /
     * 预设模式 presetModeTail）与临时会话（附近陌生人，两种模式）都拼它——2026-12-25 之前只有
     * 普通模式私聊拼了，预设模式与临时会话从没收到过这个要求。
     * [peerName] 是窗口对方的显示名；[peerPlace] 对方上一轮已知的位置（空 = 未知）；
     * [myPlace] 「我」此刻的位置（空 = 未知）。[map] 为 null 或词典为空返回 null（不教）。
     * 群聊走 [groupChatTailSection]。
     */
    fun singleChatTailSection(peerName: String, map: WxMapData?, peerPlace: String = "", myPlace: String = ""): String? {
        val dictionary = map?.let { placeDictionary(it) } ?: return null
        if (peerName.isBlank()) return null
        return buildString {
            appendLine("【位置声明】这次回复的最后必须带一个 <location>…</location> 块：块内每行一个「$peerName=地点」，" +
                "地点就是对方此刻所在的地方。app 用它更新对方在地图上的位置；这个块是给 app 读的，不会显示成聊天消息，" +
                "写在所有 <wechat> 块的后面。")
            appendLine("此刻已知：" + knownPlaceLine("我", myPlace) + "；" + knownPlaceLine(peerName, peerPlace) +
                "。对方这轮没挪地方就照抄上面的地点，挪了才换成词典里的别的地点。")
            append(dictionary)
        }.trimEnd()
    }

    /**
     * 微信群聊系统提示词末尾的位置声明段（2026-12-25，M3）：允许块内多行，只写这轮发言 /
     * 被点名的成员与挪了地方的人。「此刻已知」名单 = 群成员（联系人 / 附近的人原 id 经
     * [WechatData.groupMember] 解析，blocked 跳过），「我」单列。没地图 / 没词典 → null。
     */
    fun groupChatTailSection(data: WechatData, chat: WxChat, map: WxMapData?): String? {
        val dictionary = map?.let { placeDictionary(it) } ?: return null
        if (chat.type != WX_CHAT_GROUP) return null
        val myPlace = map.myPlace.ifBlank { map.myFogRegion }
        val known = buildList {
            add(knownPlaceLine("我", myPlace))
            for (id in chat.memberIds) {
                val member = data.groupMember(id)?.takeIf { !it.blocked } ?: continue
                add(knownPlaceLine("「${contactPromptName(member)}」", memberPlace(data, id), quoted = true))
            }
        }.joinToString("；")
        return buildString {
            appendLine("【位置声明】这次回复的最后必须带一个 <location>…</location> 块，写在所有 <wechat> 块的后面：")
            appendLine("块内一行一个「名字=地点」，只写这次回复里发言或被点名的成员，以及挪了地方的人。")
            appendLine("此刻已知：$known。")
            appendLine("没挪地方就照抄上面的地点，挪了才换成词典里的别的地点。")
            append(dictionary)
        }.trimEnd()
    }

    /**
     * 分支请求尾部（2026-12-28 二期）：分支此前从未被教过 `<location>`（微信书不在分支请求
     * 里，AI 写不写全靠模仿前缀楼层），这里补一段只教「分支该写的范围」的位置声明，其后拼
     * 纪年说明 + [timeTag]（TIME_TAG 槽位文本，时间标签仍是最后一句；分支楼层此前也从没被
     * 要求写 `<CurrentDateTime>`）。个人分支只写主角 + 「我」；群聊分支写群成员里这轮出场 /
     * 挪了地方的人 + 「我」，名单取法同 [groupChatTailSection]。词典为空 / 没地图时位置段
     * 省略、只拼时间部分；两者皆空返回 null（调用方回落原 tailPrompt）。
     */
    fun branchTailSection(data: WechatData, meta: WxBranchMeta, timeTag: String): String? {
        val map = data.map
        val dictionary = map?.let { placeDictionary(it) }
        val isGroup = meta.protagonistKind == WX_BRANCH_PROTAGONIST_GROUP
        val location = dictionary?.let {
            val myPlace = map.myPlace.ifBlank { map.myFogRegion }
            val protagonist = data.groupMember(meta.protagonistId)?.takeIf { !it.blocked }
            val known = buildList {
                add(knownPlaceLine("我", myPlace))
                if (isGroup) {
                    val chat = data.chat(meta.protagonistId)?.takeIf { it.type == WX_CHAT_GROUP }
                    for (id in chat?.memberIds.orEmpty()) {
                        val member = data.groupMember(id)?.takeIf { !it.blocked } ?: continue
                        add(knownPlaceLine("「${contactPromptName(member)}」", memberPlace(data, id), quoted = true))
                    }
                } else if (protagonist != null) {
                    add(
                        knownPlaceLine(
                            "「${contactPromptName(protagonist)}」",
                            memberPlace(data, meta.protagonistId),
                            quoted = true,
                        ),
                    )
                }
            }.joinToString("；")
            it to known
        }
        val timePart = listOfNotNull(
            WechatStoryBridge.ANCIENT_TIME_NOTE,
            timeTag.trim().takeIf { it.isNotBlank() },
        ).joinToString("\n\n")
        if (location == null) return timePart.takeIf { it.isNotBlank() }
        val (dict, known) = location
        val protagonistName = data.groupMember(meta.protagonistId)
            ?.takeIf { !it.blocked }?.let { contactPromptName(it) }
            ?: meta.protagonistName.ifBlank { meta.protagonistId }
        return buildString {
            appendLine("【位置声明】每次回复的最后必须带一个 <location>…</location> 块：")
            if (isGroup) {
                appendLine("块内一行一个「名字=地点」，只写群成员里这轮出场 / 挪了地方的人，以及「我」；" +
                    "名字一字不差照抄下面的名单。")
            } else {
                appendLine("块内只写两行：「$protagonistName=地点」「我=地点」，地点写 TA 在这段正文结束时所在的地方；" +
                    "名字一字不差照抄下面的名单。")
            }
            appendLine("此刻已知：$known。")
            appendLine("没挪地方就照抄上面的地点，挪了才换成词典里的别的地点。")
            append(dict)
            append("\n\n")
            append(timePart)
        }.trimEnd()
    }

    /**
     * 一名成员（联系人或附近的人，按 [WechatData.groupMember] 的口径）此刻的位置文案：
     * 联系人走 [WechatRoutine.effectivePlace]（有档案读档案 / 无档案回落作息，2026-12-28
     * 单源）；附近人读档案（作息回落 + 存档地点 + 远方区域）。空白 = 未知。
     */
    private fun memberPlace(data: WechatData, id: String): String {
        val contact = data.contact(id)
        if (contact != null) {
            return WechatRoutine.effectivePlace(data, contact, data.nowMillis)
                ?.let { it.first.ifBlank { it.second } }
                .orEmpty()
        }
        return data.nearbyPeople.firstOrNull { it.id == id }?.let { person ->
            WechatRoutine.effectiveNearby(data, person, data.nowMillis)?.first
                ?: person.placeName.ifBlank { person.region }
        }.orEmpty()
    }

    private fun knownPlaceLine(who: String, place: String, quoted: Boolean = false): String {
        val gap = if (quoted) "" else " "
        return if (place.isBlank()) "$who${gap}的位置未知" else "$who${gap}在「$place」"
    }
}
