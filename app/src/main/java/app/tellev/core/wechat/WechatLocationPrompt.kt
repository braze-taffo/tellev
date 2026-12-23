package app.tellev.core.wechat

/**
 * 位置标签协议的提示词侧（M2；设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md §2 / §18.6 / §18.7）。
 * 正文侧教 AI 输出 `<location>角色=地点</location>`（可多行，换地点时输出；允许嵌在
 * `<game>` 等外层包裹里）。规则追加在 STORY 条目内容末尾而不是只改槽位默认文案——
 * 老用户存了槽位文本也收得到新规则。措辞只此一份：[STORY_RULE_BODY] 同时被
 * [WechatPromptKit.initialStoryWechatPrompt] 的规则行引用，两处永远一致。
 */
internal object WechatLocationPrompt {

    /** `<location>` 规则正文（不含编号 / 标题头，各入口自己拼）。 */
    internal const val STORY_RULE_BODY =
        "剧情里有人换了所在地点时，可以在这次回复里另写一个 <location>…</location> 块" +
            "（它不是微信块，与 <wechat> / <moments> 平级，放在正文里；嵌在 <game> 等外层包裹标签里也照常有效）：" +
            "块内每行写「角色=地点」，可写多行。角色用联系人名单里的昵称，{{user}} 自己写「{{wxMe}}」或「我」；" +
            "地点写地点名，人物去了远处别的城市时写成「地点@区域」（如 老家@江城），app 会把 TA 归进那个远方区域。" +
            "只在有人换地点时写，不必每轮都写；这一轮没有人换地点，就不要写这个块。"

    /** 追加在「正文里的微信」规则条目内容末尾的整段（可选项：不带也不影响其它规则）。 */
    internal val STORY_RULE: String = "\n【位置声明（可选）】$STORY_RULE_BODY"

    /** 在「正文里的微信」规则条目内容末尾追加 `<location>` 规则段。 */
    fun withStoryRule(content: String): String = content + STORY_RULE
}
