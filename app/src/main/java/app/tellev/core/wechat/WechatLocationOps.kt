package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageReasoning
import java.util.UUID

/**
 * 位置标签协议的解析与落档（M2；设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md §2 / §18.5）。
 * 两条入口都被契约预埋进 WechatComms：
 *  - [applyStoryLocations]：正文楼层同步（syncWithStory）时，扫楼层文本里的
 *    `<location>角色=地点</location>`（可嵌在 `<game>` 等包裹标签内），更新角色与「我」的位置、
 *    把生地名增量追加进地点词典（AI 只按名字精确匹配，没有就增量追加）。
 *  - [applyReplyLocations]：微信回复落地后，从回复的 `[定位]` 行更新该窗口联系人的位置。
 * 解析严格校验：烂格式丢弃，不污染词典；没声明就保持原位置或按作息表（[WechatRoutine]）回落。
 */
internal object WechatLocationOps {

    /** `<location>…</location>` 块（忽略大小写、容忍标签两侧空格；正则直接扫全文，嵌套包裹照常命中）。 */
    private val LOCATION_BLOCK = Regex("""<\s*location\s*>([\s\S]*?)<\s*/\s*location\s*>""", RegexOption.IGNORE_CASE)

    /** 「我」的写法之一（另一个是用户昵称本身）。 */
    private const val ME_NAME = "我"

    /** 位置来源（[WxContact.placeSource]）：正文标签。 */
    const val SOURCE_STORY = "story"

    /** 位置来源（[WxContact.placeSource]）：微信 `[定位]` 消息。 */
    const val SOURCE_WECHAT = "wechat"

    /** 地点名的远方区域后缀（`地点@区域`）。 */
    private val REGION_MARKS = charArrayOf('@', '＠')

    private fun newId(prefix: String): String =
        "$prefix-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"

    /**
     * 正文楼层同步时的位置解析钩子。逐层剥掉内嵌思考块（与抽块同一套 [MessageReasoning.block]），
     * 再扫所有 `<location>` 块：块内每行 `角色=地点`（可带 `地点@区域` 标注远方区域）。
     * [data.map] 为 null（地图未初始化）时原样返回，不解析也不建词典。
     */
    fun applyStoryLocations(data: WechatData, messages: List<ChatMessage>): WechatData {
        val map = data.map ?: return data
        // ① 收集全部有效声明（按楼层顺序，同一人后面写的覆盖前面写的）。
        val settings = mutableListOf<StorySetting>()
        for (message in messages) {
            val text = MessageReasoning.block.replace(message.content, " ")
            for (block in LOCATION_BLOCK.findAll(text)) {
                for (line in block.groupValues[1].lines()) {
                    parseSetting(line, data)?.let { settings += it }
                }
            }
        }
        if (settings.isEmpty()) return data
        // ② 逐条落：词典查重（精确同名，忽略首尾空格）→ 没有就增量追加；再挂到角色 / 「我」上。
        var places = map.places
        val byName = HashMap<String, WxPlace>()
        for (place in places) byName.putIfAbsent(place.name.trim(), place)
        val contactUpdates = HashMap<String, ContactPlace>()
        var myPlaceId: String? = null
        var myFogRegion: String? = null
        for (setting in settings) {
            val existing = byName[setting.place]
            val place = existing ?: run {
                val added = WxPlace(
                    id = newId("wxp"),
                    name = setting.place,
                    type = "other",
                    region = setting.region,
                    source = "ai",
                )
                byName[setting.place] = added
                places = places + added
                added
            }
            when (val who = setting.who) {
                is StoryWho.Me ->
                    // 「我」：本地挂地点 id，远方只挂区域（二选一，另一个清空）。
                    if (setting.region.isEmpty()) {
                        myPlaceId = place.id
                        myFogRegion = ""
                    } else {
                        myPlaceId = ""
                        myFogRegion = setting.region
                    }
                is StoryWho.Contact -> contactUpdates[who.contact.id] = ContactPlace(
                    // 远方角色不挂本地地点 id：placeId 置空、只挂区域。
                    placeId = if (setting.region.isEmpty()) place.id else null,
                    region = setting.region,
                )
            }
        }
        if (contactUpdates.isEmpty() && myPlaceId == null && myFogRegion == null && places == map.places) return data
        val newMap = map.copy(
            places = places,
            myPlaceId = myPlaceId ?: map.myPlaceId,
            myFogRegion = myFogRegion ?: map.myFogRegion,
        )
        return data.copy(
            map = newMap,
            contacts = data.contacts.map {
                contactUpdates[it.id]?.let { p ->
                    it.copy(
                        placeId = p.placeId,
                        placeRegion = p.region,
                        placeSource = SOURCE_STORY,
                        placeSetAtMillis = data.nowMillis,
                    )
                } ?: it
            },
        )
    }

    /**
     * 微信回复落地时的位置解析钩子（[lines] 为该窗口解析出的消息行）：`[定位]` 行
     * （[WechatReplyParser.ParsedLine.targetName] = 地点名，note = 地址）更新该窗口联系人的
     * 位置。词典精确同名，没有就追加新地点再挂；其余行不动。
     * [data.map] 为 null 或窗口没有对应联系人（群聊）时原样返回。
     */
    fun applyReplyLocations(data: WechatData, chatId: String, lines: List<WechatReplyParser.ParsedLine>): WechatData {
        val map = data.map ?: return data
        val chat = data.chat(chatId) ?: return data
        val contactId = chat.contactId
        if (contactId.isEmpty() || data.contact(contactId) == null) return data
        var places = map.places
        val byName = HashMap<String, WxPlace>()
        for (place in places) byName.putIfAbsent(place.name.trim(), place)
        var placeId: String? = null
        for (line in lines) {
            if (line.type != WX_MSG_LOCATION) continue
            val name = line.targetName.trim()
            if (name.isEmpty()) continue
            val existing = byName[name]
            val place = existing ?: run {
                val added = WxPlace(id = newId("wxp"), name = name, type = "other", source = "ai")
                byName[name] = added
                places = places + added
                added
            }
            placeId = place.id
        }
        if (placeId == null && places == map.places) return data
        return data.copy(
            map = map.copy(places = places),
            contacts = data.contacts.map {
                if (it.id == contactId && placeId != null) {
                    it.copy(
                        placeId = placeId,
                        placeRegion = "",
                        placeSource = SOURCE_WECHAT,
                        placeSetAtMillis = data.nowMillis,
                    )
                } else it
            },
        )
    }

    // ----------------------------------------------------------------------
    // `<location>` 行的解析
    // ----------------------------------------------------------------------

    /** 一条 `角色=地点[@区域]` 声明（校验通过后才有）。 */
    private data class StorySetting(val who: StoryWho, val place: String, val region: String)

    /** 声明的对象：联系人（已按昵称 / 备注 / 显示名精确匹配上）或「我」。 */
    private sealed class StoryWho {
        data class Contact(val contact: WxContact) : StoryWho()
        object Me : StoryWho()
    }

    /** 一条声明落到联系人身上要写的字段（远方只挂区域，[placeId] 置空）。 */
    private data class ContactPlace(val placeId: String?, val region: String)

    /**
     * 一行声明文本 → [StorySetting]；格式错、角色名 / 地点名为空、角色匹配不上任何人时
     * 返回 null（丢弃该行，不报错、不污染词典）。
     */
    private fun parseSetting(line0: String, data: WechatData): StorySetting? {
        // 行首的列表记号（- / * / •）是模型的排版习惯，不是内容。
        val line = line0.trim().trimStart('-', '*', '•', '·').trim()
        if (line.isEmpty()) return null
        val eq = line.indexOfFirst { it == '=' || it == '＝' }
        if (eq <= 0) return null
        val whoName = line.substring(0, eq).trim()
        val placeRaw = line.substring(eq + 1).trim()
        if (whoName.isEmpty() || placeRaw.isEmpty()) return null
        // `地点@区域`：@ 后是远方区域名；@ 落在开头或结尾（一侧为空）不算远方标注。
        var at = -1
        for (mark in REGION_MARKS) {
            val idx = placeRaw.indexOf(mark)
            if (idx >= 0) {
                at = idx
                break
            }
        }
        val (place, region) = if (at > 0 && at < placeRaw.length - 1) {
            placeRaw.substring(0, at).trim() to placeRaw.substring(at + 1).trim()
        } else {
            placeRaw to ""
        }
        if (place.isEmpty()) return null
        val who = resolveWho(whoName, data) ?: return null
        return StorySetting(who, place, region)
    }

    /** 角色名 → 联系人（昵称 / 备注 / 显示名三者精确匹配，忽略首尾空格）或「我」；匹配不上返回 null。 */
    private fun resolveWho(name: String, data: WechatData): StoryWho? {
        val trimmed = name.trim()
        if (trimmed == ME_NAME) return StoryWho.Me
        val nick = data.userInfo.nickname.trim()
        if (nick.isNotEmpty() && trimmed == nick) return StoryWho.Me
        val contact = data.contacts.firstOrNull {
            it.nickname.trim() == trimmed || it.remark.trim() == trimmed || it.displayName().trim() == trimmed
        } ?: return null
        return StoryWho.Contact(contact)
    }
}
