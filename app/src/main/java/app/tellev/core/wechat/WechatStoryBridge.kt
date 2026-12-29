package app.tellev.core.wechat

import app.tellev.core.model.WorldBook
import app.tellev.core.model.WorldBookEntry
import app.tellev.core.storage.StDataStore
import app.tellev.core.prompt.WorldInfoPosition

/**
 * Hands the story chat the phone's WeChat side, as world book entries the main chat adds to
 * its active books for every request (see GenerationRuntimeResolver):
 *  - the rules: the user's 「正文微信提示词」 with the phone's facts filled into its story
 *    variables ([WechatPromptKit.storyEntryContent]), as one constant entry — so the story's
 *    model knows who is on the phone, what was said in every window, what is still unanswered
 *    — and can answer in `<wechat>` blocks, which the phone then imports
 *    ([WechatComms.syncWithStory]);
 *  - the time tag, said once more as the very last line of the request
 *    ([WorldBook.tailPrompt]; the user-editable text of [WechatPromptSlot.TIME_TAG],
 *    falling back to [TIME_TAG_REMINDER]) — since 2026-12-24 the `<location>` rule
 *    ([WechatLocationPrompt.storyTailSection], with the place dictionary) rides ahead of it
 *    in the same tail message;
 *  - with the 「微信内容贴近回复注入」 switch ([WechatSettings.storyTailInject]) the rules
 *    entry is not rendered at all: its content moves to [WorldBook.tailContextPrompt], a
 *    system message the request tail inserts right before the time tag.
 */
class WechatStoryBridge(
    private val store: WechatStore,
    private val settingsStore: WechatSettingsStore,
    /**
     * App 数据仓库：读世界书条目正文（附近的人第 2 类角色实时读条目作档案）。null = 未接线
     * （测试），此时档案条目注入走不了实时读取，M4 需自备兜底。
     */
    private val stDataStore: StDataStore? = null,
    /**
     * App 级「使用微信」开关。false 时正文上下文不注入任何微信内容（这是微信进
     * 正文的唯一通道），返回 null 即可整体跳过。默认恒真。
     */
    private val enabled: () -> Boolean = { true },
) {
    /** The conversation whose phone the story is told about; the phone sets it as it binds. */
    @Volatile
    var sessionId: String? = null

    /**
     * The world book to inject; null when there is no phone (yet) to tell the story about.
     * [worldBookImageRules] is whether the story's own world books carry image-prompt rules
     * ([booksHaveImageRules]): the rules entry then leaves the wording of a picture's two tags
     * to them instead of teaching the built-in English-prompt one.
     */
    suspend fun storyWorldBook(requestSessionId: String? = sessionId, worldBookImageRules: Boolean = false): WorldBook? {
        if (!enabled()) return null
        val id = requestSessionId ?: return null
        // 用户信息是微信自有存档（跟随正文身份拷贝一次），不实时读 App。
        val data = runCatching { store.read(id) }.getOrNull() ?: return null
        val settings = runCatching { settingsStore.load() }.getOrNull() ?: return null
        // 未合并的剧情分支（2026-12-27 拍板；2026-12-29 修正起点）：进行中的分支把主角的
        // 微信聊天从「最后一次并入正线的楼层时刻」起藏起来（已总结给主线听过的时间段保持
        // 可见），从未并入过回落创建时刻；并入完或分支被结束（2026-12-29）后 mute 消失、
        // 按通用条数/天数规则继续注入。查不到（无数据层）不静音。
        val branchMutes = stDataStore?.let { data ->
            runCatching { data.listWechatBranchSessions(id) }.getOrDefault(emptyList())
                .mapNotNull { branch ->
                    if (!branch.branchStoryMuted()) return@mapNotNull null
                    val status = branch.wechatBranchStatus() ?: return@mapNotNull null
                    val meta = branch.wechatBranchMeta() ?: return@mapNotNull null
                    WxStoryBranchMute(status.protagonistKind, status.protagonistId, branch.branchMuteCutoffMillis(meta))
                }
        }.orEmpty()
        // Null when the phone has nobody on it: nothing to tell the story then.
        val content = WechatPromptKit.storyEntryContent(
            settings.promptText(WechatPromptSlot.STORY, worldBookImageRules), data, settings.storyInjectMaxMessages, settings.storyInjectMaxMoments,
            settings.slotTier(WechatPromptSlot.STORY), settings.storyInjectMaxGroupMessages,
            settings.effectiveMediaPromptFullCount,
            settings.storyInjectDays, settings.storyInjectHours,
            contactChars = settings.storyContactChars,
            branchMutes = branchMutes,
        ) ?: return null
        // A routing or permission change may have happened while loading the phone.
        if (!enabled()) return null
        val storyContent = content
        // 位置声明（2026-12-24 改版）：不再追加进条目（条目离生成点太远正文常忽略），
        // 改拼进尾部消息——位置规则在前、时间标签文本在后，时间标签仍是最后一句。
        val locationTail = WechatLocationPrompt.storyTailSection(data)
        val timeTag = settings.promptText(WechatPromptSlot.TIME_TAG)
        // 古代/架空纪年说明是**代码侧常量**（2026-12-27）：不改 TIME_TAG 槽位默认文本——
        // 老用户已固化旧文本，改默认对他们无效；这里拼在时间标签提醒之前，时间标签仍是最后一句。
        val tail = listOfNotNull(locationTail, ANCIENT_TIME_NOTE, timeTag.takeIf { it.isNotBlank() })
            .joinToString("\n\n").takeIf { it.isNotBlank() }
        // 「微信内容贴近回复注入」开关（storyTailInject，默认关）：开 = 聊天记录 / 朋友圈大块
        // 不再渲染进世界书，改作独立 system 消息贴在请求末尾（位置声明 + 时间标签之前），
        // squash 折叠折不到，正文必然读到。
        val entry = WorldBookEntry(
            id = STORY_ENTRY_ID,
            keys = emptyList(),
            content = storyContent,
            enabled = !settings.storyTailInject,
            constant = true,
            insertionOrder = STORY_INSERTION_ORDER,
            // ↓Char (after the character definitions): cards keep personas at ↑Char
            // and their deeper lore at ↓Char, and a position bucket always renders
            // before any ↓Char entry — this must join the card's deeper lore for the
            // big order below to put it last (verified with the 熟女双人的夜恋 card).
            position = WorldInfoPosition.AFTER.value,
            // The user asked for this injection; the world-info budget must not drop it.
            ignoreBudget = true,
            comment = "正文里的微信",
        )
        return WorldBook(
            id = STORY_BOOK_ID,
            name = STORY_BOOK_NAME,
            // 规则条目之外追加：转正世界书角色的条目 + 第 1/3 类档案条目（WechatModuleHooks，
            // 设计纪要 §5；不写用户的世界书数据本身）。没有附近的人时为空列表。
            entries = listOf(entry) + WechatModuleHooks.storyArchiveEntries(data) { ref ->
                // 第 2 类角色实时读条目正文（条目被改跟着变）；读不到 = 不注入该条。
                stDataStore?.let { store ->
                    runCatching { store.readWorldBook(ref.bookId) }.getOrNull()
                        ?.entries?.firstOrNull { it.id == ref.entryId }
                        ?.takeIf { it.content.isNotBlank() }?.content
                }
            },
            tailPrompt = tail,
            tailContextPrompt = if (settings.storyTailInject) {
                listOfNotNull(storyContent, locationTail).joinToString("\n\n").takeIf { it.isNotBlank() }
            } else {
                null
            },
        )
    }

    companion object {
        const val STORY_BOOK_ID = "__wechat_story"
        const val STORY_BOOK_NAME = "微信（正文）"
        const val STORY_ENTRY_ID = "rules"

        /**
         * Whether any enabled entry of the story's active world books has image-prompt rules
         * ([WechatPromptKit.worldBookHasImageRules]). Read over every enabled entry and not
         * only the ones a request fires: the phone's rules entry is built before the story's
         * world info is activated, and a keyed rule book must not flip the picture wording
         * from one turn to the next.
         */
        fun booksHaveImageRules(books: List<WorldBook>): Boolean =
            books.any { book -> book.entries.any { it.enabled && WechatPromptKit.worldBookHasImageRules(it.content) } }

        /**
         * After the card's own entries: world info sorts ascending by order within one
         * position bucket, so a large order only helps once this entry sits in the last
         * bucket (↓Char) — cards commonly keep their personas at ↑Char and everything else
         * at ↓Char, and order alone would then leave it stuck mid-lore. This entry — the
         * one block whose chat records and moments change every turn — ends up the last
         * thing read before the chat history. Only a card entry at ↓Char with a yet larger
         * order would come after it.
         */
        private const val STORY_INSERTION_ORDER = 100_000

        /**
         * The one thing every story reply owes the phone, said right before the reply.
         * The rules entry sits with the rest of the world info, far above the chat; after a
         * long floor of story the model now and then drops the `<CurrentDateTime>` tag on
         * the way from the narrative to whatever format follows it — most often on floors
         * that had no WeChat in them — and the phone then cannot date the floor.
         *
         * This is the last line of the request, added after scripts ran: a depth entry was
         * not enough. With a preset that folds the chat (`squash_system_messages`,
         * `{{压缩相邻消息}}`), a depth-1 line lands inside the folded assistant message,
         * tens of thousands of characters from the reply, behind whatever world book sat at
         * depth 0. It rides whatever text the story slot uses, the user's own included. It
         * is a reminder, not the rule: the format and the reasoning stay in the rules entry.
         *
         * 2026-12-24 改版：位置声明段（[WechatLocationPrompt.storyTailSection]）拼在它前面、
         * 同一条尾部消息里；微信大块（storyTailInject 开关）在其前的另一条 system 消息。
         * 本段收掉顺序示例、补了「怎么用微信内容」（近新远旧）与格式示例。
         */
        const val ANCIENT_TIME_NOTE =
            "【纪年】时间标签的年份按这段剧情所在世界的纪年写：现代世界是四位公历年；古代或架空世界用世界自己的数字年" +
                "（如 698-03-07 16:00），公元前写成「前108」；不要一律套用现实公历的今年。"

        const val TIME_TAG_REMINDER =
            "【时间标签 · 每次回复必有】这次回复要带一个 <CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>，" +
                "表示这段正文结束时的时间（如 <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>）。" +
                "它放在回复里所有微信块（<wechat>…</wechat>、<moments>…</moments>）的后面；" +
                "这一轮没有微信块就放在正文后面。一次都不能漏，只写正文时也必须写。\n" +
                "【怎么用微信内容】正文要接住微信里的事：越新的聊天与朋友圈越要跟进——人物在剧情里提起、" +
                "延续它的情绪或后果；越久远的微信内容参考价值越低，几天前的旧消息和旧动态只当背景，" +
                "不强行呼应，也别当成正在发生的事。\n" +
                "【时间线】时间按剧情自己的时间线写，不能早于微信聊天记录里最晚一条消息的时间。"
    }
}
