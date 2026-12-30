package app.tellev.core.wechat

import app.tellev.core.model.WorldBookEntry
import app.tellev.core.prompt.WorldInfoPosition

/**
 * 微信 / 正文两侧的注入钩子（设计纪要 §18.5 / §18.6），M4（附近的人）实现：
 * WechatComms / WechatStoryBridge 只调这里，附近的人的档案从这里进两边上下文。
 */
internal object WechatModuleHooks {

    /** 转正档案条目的注入参数（与正文里的微信规则条目同款：常驻、贴生成点后、不吃预算）。 */
    private const val ARCHIVE_ORDER = 100_000

    /**
     * 微信请求侧（[WechatComms.buildWorldText] 的 `extra`）要强制带上、不看勾选与关键词的
     * 世界书条目 id：转正后挂了 [WxWorldBookRef] 的世界书角色（其条目归 [bookId]）。
     * 打招呼阶段（未转正）不注入——只有正式好友才进正文/登场（§5）。
     */
    fun forcedWorldEntries(sessionId: String, bookId: String, data: WechatData): Set<String> =
        data.contacts.asSequence()
            .filter { it.nearbySource != null }
            .filter { it.worldBookRef?.bookId == bookId }
            .mapNotNull { it.worldBookRef?.entryId?.takeIf { entryId -> entryId.isNotBlank() } }
            .toSet()

    /**
     * 正文侧注入（[WechatStoryBridge.storyWorldBook] 的 entries 追加）：
     *  - 转正世界书角色：其条目强制注入（不看关键词），条目正文经 [worldEntryContent] 实时读，
     *    读不到 / 为空则跳过该条（条目被删了就不该再出现）；
     *  - 第 1 / 3 类转正档案：以名字为 keys 的档案条目，内容由 [WechatNearbyGenerator.archiveEntryContent]
     *    从存档里的结构化档案合成（同一份档案，正文和微信看到一致）。
     * 不写用户的世界书数据本身，条目全部由 app 合成。
     */
    suspend fun storyArchiveEntries(
        data: WechatData,
        worldEntryContent: suspend (WxWorldBookRef) -> String? = { null },
    ): List<WorldBookEntry> = buildList {
        for (contact in data.contacts) {
            if (contact.nearbySource == null) continue
            val ref = contact.worldBookRef ?: continue
            val content = runCatching { worldEntryContent(ref) }.getOrNull()?.trim().orEmpty()
            if (content.isEmpty()) continue
            val name = contact.displayName().ifBlank { contact.nickname }
            add(
                WorldBookEntry(
                    id = "wx-nearby-wb-${ref.bookId}-${ref.entryId}",
                    keys = listOf(name, contact.remark, contact.nickname)
                        .filter { it.isNotBlank() }.distinct(),
                    content = content,
                    constant = true,
                    position = WorldInfoPosition.AFTER.value,
                    insertionOrder = ARCHIVE_ORDER,
                    ignoreBudget = true,
                    comment = "附近的人·世界书角色（$name）",
                ),
            )
        }
        for (person in data.nearbyPeople) {
            // 转正世界书角色走上面实时读条目的通道；这里只补第 1/3 类的合成档案条目。
            if (person.promotedContactId == null || person.worldBookRef != null) continue
            val content = WechatNearbyGenerator.archiveEntryContent(person)
            if (content.isBlank()) continue
            add(
                WorldBookEntry(
                    id = "wx-nearby-archive-${person.id}",
                    keys = listOf(person.name).filter { it.isNotBlank() },
                    content = content,
                    constant = true,
                    position = WorldInfoPosition.AFTER.value,
                    insertionOrder = ARCHIVE_ORDER,
                    ignoreBudget = true,
                    comment = "附近的人·档案（${person.name}）",
                ),
            )
        }
    }
}
