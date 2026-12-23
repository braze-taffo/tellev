# 微信 · 联系人攻略进度与纪念日 — 设计文档

> 状态：**设计定稿，待实现**。实现前先读 `docs/WECHAT_MODULE.md`（模块现状、分层规则、坑）。
> 基准：`master` @ `2c24682`。本文里提到的行号以该提交为准，动手前重新 grep 确认。

## 0. 需求与已定决策

用户要的功能：在微信联系人上加一个 **AI 分析「联系人与『我』当前关系」** 的页面，给出攻略进度条，并能查看与该联系人之间有纪念价值的关键事件（第一次见面、第一次发生关系……）。

已和用户确认的决策（不要推翻）：

| 决策 | 结论 |
|---|---|
| 分析对象 | 联系人 ↔ **「我」（user 扮演的身份，即微信的 `userInfo`）**。不是联系人与角色卡主角 |
| 攻略完成的定义 | **身心都完全属于「我」才算**。发生性关系 ≠ 完成，它只是「身」上的一个节点 |
| 总进度算法 | **加权：心 60% + 身 40%**（用户否决了短板 min 方案） |
| 纪念日 | **不预设固定节点清单**，每个人的纪念日不一样，完全由模型按剧情判断什么有纪念价值。没有「已解锁 5/10」这类清单 |
| 攻略总览 | **要做**：通讯录里一个入口，一列出所有联系人的进度 |
| 可见性 | 结果**只给用户看**，绝不进入任何提示词（聊天请求、朋友圈请求、正文注入 `{{wxStatus}}`） |
| 触发 | 手动点击才分析，不自动跑（省 token） |
| 范围 | 只做单聊联系人；群不做 |

> **修订 2026-12-14（实装当日反馈，已按此实现，与下文冲突处以代码为准）：**
> ① 「攻略建议」整体删除（提示词、`WxRelationship.hints`、页面、词条都移除）。
> ② 纪念日判定收紧：只记**关系节点**（第一次类 / 质变时刻 / 承诺信物 / 共同重大经历），日常小动作不算，宁缺毋滥、没有够格的输出空数组——见 `WechatRelationship.kt` 的 `RULES_TEMPLATE`【纪念日】段。
> ③ 「无材料」守卫删除：只要联系人存在就能分析——资料的关系 / 人设本身就是材料，且是**权威材料**：资料写明关系现状（恋人、旧情人等）必须如实给高分，不能因聊天/正文情节少就按陌生处理；资料没写且无任何相处情节才是初识低分，里程碑可为空。
> ④ 聊天窗口资料对话框的入口必须先 `profileContact = null` 关掉对话框再开页面——对话框是独立窗口，不关会浮在攻略页上面（实测踩过）。

v1 不做（留作后续）：增量分析（只传上次之后的新内容）、纪念日手动增删 / 置顶、点纪念日跳转到原消息或正文楼层、总览的「全部重新分析」、可自定义的攻略提示词槽、从页面直接改备注 / 关系。

## 1. 一句话模型

每个联系人可有一份 **`WxRelationship`**（存进手机存档 `WechatData.relationships`），由一次手机侧 LLM 请求生成：输入 = TA 的资料 + 和 TA 的单聊记录 + 正文里提到 TA 的楼层 + TA 的朋友圈足迹，输出 = 固定结构的 JSON（阶段标签、一句话现状、四个维度分、攻略建议、纪念日列表）。UI 把它画成进度环 + 分项条 + 纪念日时间线。存档里另记分析时的消息数 / 楼层数，用来判断「有新进展」。

## 2. 数据模型（`core/wechat/WechatModels.kt`）

```kotlin
/** 一条有纪念价值的事件。kind 只决定时间线上的图标，不限定内容。 */
@Serializable
data class WxRelationshipMilestone(
    val kind: String = WX_MS_OTHER,   // 见下表
    val title: String = "",           // ≤ 12 字，如「第一次见面」
    val timeMillis: Long = 0L,        // 剧情时间；0 = 材料里定不出时间
    val detail: String = "",          // 一两句经过
    val quote: String = "",           // 原话摘录（≤ 40 字），没有则空
    val source: String = "",          // "wechat" | "story"
)

@Serializable
data class WxRelationship(
    val contactId: String = "",
    val stage: String = "",           // 当前阶段标签，≤ 8 字，如「暧昧期」
    val summary: String = "",         // 一句话现状
    val trust: Int = 0,               // 信任 0-100
    val affection: Int = 0,           // 动情 0-100
    val intimacy: Int = 0,            // 亲密 0-100
    val devotion: Int = 0,            // 独占 0-100
    val trustNote: String = "",
    val affectionNote: String = "",
    val intimacyNote: String = "",
    val devotionNote: String = "",    // 四条各一句依据
    val hints: List<String> = emptyList(),          // 攻略建议 1-5 条
    val milestones: List<WxRelationshipMilestone> = emptyList(),  // ≤ 30，按时间升序
    val analyzedAtMillis: Long = 0L,  // 分析时的手机时钟（nowMillis）
    val messageCount: Int = 0,        // 分析时该单聊的消息数
    val storyFloorCount: Int = 0,     // 分析时正文的楼层数
    val storyMentionCount: Int = 0,   // 其中提到 TA 的层数（只用于页脚展示）
)
```

`kind` 常量（纯图标分类，模型选最接近的，选不出就 `other`）：
`WX_MS_MEET`("meet" 初遇) / `WX_MS_CHAT`("chat" 第一次联系) / `WX_MS_DATE`("date" 约会出游) / `WX_MS_GIFT`("gift" 送礼收礼) / `WX_MS_KISS`("kiss" 亲吻) / `WX_MS_NIGHT`("night" 同房) / `WX_MS_CONFESS`("confess" 表白定情) / `WX_MS_FIGHT`("fight" 争执决裂) / `WX_MS_PROMISE`("promise" 承诺约定) / `WX_MS_OTHER`("other")。

`WechatData` 加一个字段（有默认值，老存档直接可读）：

```kotlin
/** 联系人 id → 该联系人的攻略分析；只给用户看，任何提示词拼装都不读它。 */
val relationships: Map<String, WxRelationship> = emptyMap(),
```

**派生值不落盘**，放在 `WxRelationship` 的扩展属性或 `object WechatRelationshipOps` 里：

```kotlin
val WxRelationship.heart: Int  get() = (trust + affection) / 2            // 心
val WxRelationship.body: Int   get() = (intimacy + devotion) / 2          // 身
val WxRelationship.overall: Int get() = (heart * 60 + body * 40) / 100     // 总进度
val WxRelationship.complete: Boolean get() = heart >= 90 && body >= 90    // 已攻略：身心都属于
```

注意 `complete` 不是 `overall >= 90`：必须是身、心**各自** ≥ 90，这正是「上床 ≠ 完成」的落点。

**是否过时**（`stale`）：`chat(contact).messages.size != messageCount || 正文楼层数 != storyFloorCount`。正文楼层数取 `dataStore.readChatSession(sessionId).messages` 里非 system 的数量；读失败时只比消息数。

**级联删除**：联系人没了，它的分析也删。两处都要接：
- `WechatViewModel.deleteContact`（约 1001 行）
- AI 联系人重新生成后消失的联系人（`WechatContactMerge.replaceAiContacts` 的调用处，`regenerateContacts`）

建议写一个纯函数 `WechatRelationshipOps.withoutContacts(data, removedIds)` 在两处调用，并单测。

**R8**：`app/proguard-rules.pro` 已有 `-keep … app.tellev.**$$serializer { *; }`，新 `@Serializable` 类自动覆盖；打 release 包后仍按 `docs/RELEASE-SIGNING.md` 的流程确认一次不崩。

## 3. 请求链路

### 3.1 文件与分层

沿用模块规则「需要单测的逻辑放纯函数 object，`WechatComms` / `WechatViewModel` 只做编排和持久化」：

| 文件 | 职责 |
|---|---|
| **新建** `core/wechat/WechatRelationship.kt` | 纯函数：`object WechatRelationshipOps`（派生值、过时判断、级联清理、输入材料拼装 `buildSystemPrompt` / `buildUserTurn`、输出解析 `parse`）。文件太长可拆成 `WechatRelationshipPrompt.kt` + `WechatRelationshipParser.kt` |
| `WechatComms.kt` | 加 `suspend fun analyzeRelationship(sessionId, contactId): RelationshipResult`，复用私有 `runGeneration` |
| `WechatViewModel.kt` | 加 `analyzingContactId: StateFlow<String?>`、`fun analyzeRelationship(contactId)`、`fun clearRelationship(contactId)` |
| **新建** `feature/wechat/WechatRelationshipPage.kt` | 攻略进度页 + 攻略总览页 + 共用的小组件 |
| `WechatScreen.kt` | 屏幕级状态 + 两个推入层 + BackHandler |
| `WechatContactsPages.kt` | 总览入口 cell、列表行尾进度、资料对话框入口、删除级联 |
| `WechatChatWindow.kt` | ⋯ 菜单加「攻略进度」 |
| `WxTokens.kt` / `WxIcons.kt` | 新 token `heart`；需要的话加图标 |
| `_i18n/wechat.tsv` + `_i18n/translations.tsv` | 新词条（见第 7 节） |

### 3.2 输入材料（全部由纯函数拼装，便于单测）

请求 = 一条 system + 一条 user，非流式，和 `generateContacts` 同一条路。system 依次是：

1. **规则**（内置中文提示词，见 3.4）。和其它内置提示词一样是 `WechatPromptKit` 风格的 Kotlin 原始字符串，**不走 i18n、不进提示词槽**（现有的 `initialContactPrompt()` 等也都是中文原始字符串，只有 user 轮和报错文案走 i18n）
2. **【TA 的资料】**：昵称、备注、关系（`relation`）、人设（`persona`）
3. **【我】**：`userInfo.nickname` + `description`（模型要判断「是否属于我」，得知道我是谁）
4. **【TA 的朋友圈】**：TA 发的动态（文字 + 时间，最多 20 条）、TA 在别人动态下的评论、TA 点过赞的动态。新建纯函数 `momentsText(data, contactId, limit = 20)`，没有就整段不出
5. **【聊天记录】**：`WechatPromptKit.formatHistory(data, chat, limit = 300, mediaTier)`——它已经带时间、带 `[内心]`、媒体只留简述。内心描写对口是心非的判断很关键，不要自己另写格式化
6. **【正文剧情】**：见下

**正文楼层选取** `storyExcerpts(messages, aliases, perFloorChars = 800, budgetChars = 36000)`：
- 遍历会话全部非 system 楼层，`WechatReplyParser.stripWechat(content)` 后按 `filterStoryFloor` 无过滤保留；**不走** `storyLines`（它只取最近 N 层，而「第一次见面」通常在最早的楼层）
- 别名 `aliases` = 昵称、备注、`displayName()` 去重去空白，**长度 ≥ 2** 才参与匹配（单字名误伤太多）
- 命中 = 该层文本包含任一别名。每层截到 `perFloorChars`
- 总量 ≤ `budgetChars` 全带；超了则 **最早的 6 层必带**（起点），其余从最新往回装到预算用完。输出保持楼层顺序
- 行格式：`[第 N 层 · yyyy-MM-dd HH:mm] 名字: 内容`。楼层时间取 `WechatReplyParser.extractCurrentTime(content)`，没有就不写时间。模型给纪念日定时间全靠这个
- 另外无论是否命中，**最近 6 层**也带（让模型知道现状），已在命中集合里的不重复
- 没有任何命中且聊天记录为空 → 不发请求，直接返回错误 `wx_rel_no_material`

**预算量级**：300 条聊天 + 3.6 万字正文 ≈ 1~3 万 tokens 输入，输出约 1~2 千。手动触发，可接受。

**参数**：provider / apiMode 沿用 `resolveProviderConfig(settings)`；`maxTokens = settings.maxTokens`；**温度取 `min(settings.temperature, 0.6f)`**（要稳定输出 JSON，别跟着 1.2 的聊天温度跑）。`enabled()` 总开关关闭时和其它入口一样拒绝（`disabledError`）。**不要求 `timeSynced`**：分析不写时钟，S0 也能看。

### 3.3 输出解析 `parse(reply): WxRelationship?`

- 先剥 think 块（`WechatReplyParser` 里已有 `THINK_BLOCK`，复用或抽成 internal），再去掉 ```` ```json ```` / ```` ``` ```` 围栏
- 取**第一个 `{` 到最后一个 `}`** 之间的文本用 kotlinx `Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }` 解析成 `WxRelationship`。所有字段都有默认值，模型漏字段不崩
- 解析后规整：四个分 `coerceIn(0, 100)`；`stage` / `summary` / note 去首尾空白并截断（stage 16 字、summary 120 字、note 80 字、hint 120 字、title 24 字、detail 160 字、quote 80 字）；`hints` 取前 5；`milestones` 按时间升序、`timeMillis = 0` 的排最后，取前 30；`source` 不是 `wechat` / `story` 的置空
- 围栏外一个 `{` 都没有、或 JSON 解析失败 → 返回 null，上层报 `wx_rel_parse_failed`
- 联系人 id 由代码填（不信模型）

### 3.4 内置提示词草案（放 `WechatRelationship.kt`，可按实测微调）

```
你是「{{nick}}」的攻略观察员。材料是「{{me}}」与 TA 之间的聊天记录、朋友圈足迹和正文剧情。
你的任务：客观评估 TA 对「{{me}}」的攻略进度，并整理两人之间有纪念价值的事件。结果是给玩家看的攻略面板，不进入任何角色扮演。

【评分】四个维度各 0-100，衡量的是 TA 对「我」的单向状态（不是关系亲密度，也不是「我」对 TA 的态度）：
- trust 信任：愿意对「我」说真话、暴露弱点、把秘密交给「我」。0 戒备；40 普通朋友；70 交心；90+ 毫无保留。
- affection 动情：在意、想念、吃醋、离不开。0 无感；40 有好感；70 明显喜欢；90+ 非你不可。
- intimacy 亲密：身体上的进度与默契（牵手、拥抱、接吻、同房、主动索取）。0 无接触；40 牵手拥抱；70 接吻以上；90+ 身体完全接纳并主动。
- devotion 独占：身心是否只属于「我」——排他、占有欲、愿意为「我」拒绝别人、以「我」为重心。0 随时可以走；40 认定了「我」；70 明确排他；90+ 完全属于「我」。

【铁律】
1. 攻略的完成标准是「身心都完全属于我」。发生性关系只是亲密维度的一个节点，不代表动情和独占；肉体关系先行、心不在这儿的，affection / devotion 必须给低分。
2. 只依据材料评分。材料没写的不猜，分数宁低不高；每个维度的 note 用一句话点出依据（引用事实，不空泛）。
3. 材料里 TA 的「内心」是 TA 没说出口的真实想法，权重高于嘴上说的。
4. 倒退也算：争吵、疏远、被发现脚踏两条船之后分数要降。

【阶段】stage：≤ 8 字概括当前关系阶段（如「初识」「暧昧期」「恋人」「貌合神离」）。summary：≤ 60 字，一句话说清现在卡在哪、TA 的真实态度。

【攻略建议】hints：1~5 条，基于材料里最近的线索给玩家可执行的下一步（TA 在意什么、有什么没接住的话、什么时机推进），不要泛泛而谈。

【纪念日】milestones：由你判断哪些事件对两人有纪念价值，不限于固定类型——第一次类（第一次见面 / 第一次聊天 / 第一次约会 / 第一次接吻 / 第一次发生关系）、转折类（关系升温或破裂的那一刻）、承诺类（表白、约定、定情信物）、冲突与和解、有象征意义的小事（一句让 TA 动摇的话、一件留下的东西）。每人每段关系都不一样，按材料里真实发生的写，最多 30 条，按时间先后。
每条：kind 从 meet / chat / date / gift / kiss / night / confess / fight / promise / other 里选最接近的；title ≤ 12 字；time 取材料里该事件的时间（格式 yyyy-MM-dd HH:mm，定不出就省略）；detail 一两句经过；quote 原话摘录 ≤ 40 字（没有就省略）；source 为 "wechat"（聊天记录 / 朋友圈）或 "story"（正文）。

【输出】只输出一个 JSON 对象，放在 ```json 代码块里，不要任何解释：
{
  "stage": "暧昧期",
  "summary": "嘴上不承认，但每天等我的消息",
  "scores": { "trust": 80, "affection": 62, "intimacy": 71, "devotion": 55 },
  "notes": { "trust": "把和前任的事只告诉了我", "affection": "…", "intimacy": "…", "devotion": "…" },
  "hints": ["她提过下周五生日", "…"],
  "milestones": [
    { "kind": "meet", "title": "第一次见面", "time": "2025-10-12 20:15", "detail": "自习室借笔，她先开的口", "quote": "…", "source": "story" }
  ]
}
```

说明：`scores` / `notes` 在 JSON 里是嵌套对象（模型写嵌套更稳），解析 DTO 与落盘模型分开：`parse` 先解到一个私有 `@Serializable` DTO，再映射成扁平的 `WxRelationship`（`time` 字串用 `SimpleDateFormat("yyyy-MM-dd HH:mm")` 解析，失败置 0）。user 轮是一句 i18n 文案（`wx_rel_user_turn`）：「请按规则输出分析结果。」

## 4. ViewModel 与 Comms

```kotlin
// WechatComms
data class RelationshipResult(val ok: Boolean, val error: String? = null)
suspend fun analyzeRelationship(sessionId: String, contactId: String): RelationshipResult
// 流程：enabled → readPhone → 找 contact / single chat → 组材料（WechatRelationshipOps）
//      → runGeneration → parse → store.update { relationships + (contactId to result) }

// WechatViewModel
private val _analyzingContactId = MutableStateFlow<String?>(null)
val analyzingContactId: StateFlow<String?>
fun analyzeRelationship(contactId: String)   // 同一时间只跑一个；失败走 reportError；成功后 _data.value = readPhone(id)
fun clearRelationship(contactId: String)     // store.update { relationships - contactId }，无确认弹窗以外的副作用
```

- 分析期间 busy 只锁这一个联系人；页面显示转圈，已有旧结果时保留旧结果压暗
- 结果里的 `analyzedAtMillis = data.nowMillis`（展示用「基于 微信时间 …」），`messageCount` / `storyFloorCount` / `storyMentionCount` 由 Ops 在拼材料时一并返回（`storyExcerpts` 返回一个带计数的小 data class）

## 5. UI

### 5.1 入口

| 位置 | 改动 |
|---|---|
| 通讯录 · 顶部功能入口组（`WechatContactsPage` 约 95-110 行，`WxCellsGroup`） | 加第三行 cell「攻略总览」，`WxIconChip(WxIcLikeFilled, Wx.heart)`，点开总览页 |
| 通讯录 · 联系人行尾 | 已分析：`♥ 62%`（`WxIcLikeFilled` 12dp `Wx.heart` + 12sp `Wx.fg1`）；**有新进展时百分比改 `Wx.orange`**；没分析过不显示。被拉黑的仍按原样显示「已拉黑」 |
| 联系人资料对话框（`ContactEditDialog`） | 头像下方两行蓝字之下再加一行可点的整行：`♥ 攻略进度  62% ›`（未分析显示「攻略进度  未分析 ›」）。仅编辑已有联系人时出现（`onOpenRelationship != null` 时渲染）。点击 = 关对话框 + 打开页面 |
| 聊天窗口 ⋯ 菜单（`WechatChatWindow.kt` 约 278 行，「联系人资料」之后） | 单聊且有联系人时加「攻略进度」。需要给 `WechatChatWindow` 加参数 `onOpenRelationship: (String) -> Unit` |
| 聊天窗口点头像进资料 | 不改，走对话框里的入口即可 |

### 5.2 屏幕级状态与推入层（`WechatScreen.kt`）

```kotlin
var crushOverview by rememberSaveable { mutableStateOf(false) }
var crushContactId by rememberSaveable { mutableStateOf<String?>(null) }
```

两个页面都是 **`WxSlideOver` 推入层，挂在 `WechatScreenContent` 最外层 `Box` 里**（和聊天窗口、朋友圈同级，约 364-387 行的位置），**不要**放进 pager 的页内——pager 页只摆第一个根节点，页内再叠层会静默不显示（「我」页踩过，见 `WECHAT_MODULE.md` 第 8 节）。

```kotlin
WxSlideOver(visible = crushOverview && crushContactId == null) { WechatCrushOverviewPage(...) }
WxSlideOver(visible = crushContactId != null) { crushContactId?.let { data.contact(it)?.let { c -> WechatCrushPage(...) } } }
```

退场动画期间目标已清空要用 `lastCrushContactId` 撑住（照抄聊天窗口的 `lastChatId` 写法）。

**BackHandler**：在朋友圈那条之后再加两条（后组合的优先响应）：
```kotlin
BackHandler(enabled = crushContactId != null) { crushContactId = null }
BackHandler(enabled = crushOverview) { crushOverview = false }
```
这样从聊天窗口 ⋯ 菜单进页面时 back 先关页面、再关窗口。

### 5.3 攻略进度页 `WechatCrushPage`

```
┌──────────────────────────────────────┐
│ ‹  攻略进度                       ⋯  │  ⋯ → WxActionSheet：重新分析 / 清除分析（危险项）
├──────────────────────────────────────┤
│ [橙色条] 有新进展，结果可能过时  重新分析 │  ← 仅 stale 时
│                                      │
│   (头像64)  林芝夏        〔暧昧期〕  │  ← stage chip：heart 色 12% 底 + heart 色字，圆角 4dp
│            备注：隔壁班的 · 同事       │  ← remark（有则显示）· relation（有则显示），没有就不出行
│                                      │
│    ╭────────╮   攻略进度              │
│    │  62%   │   ▓▓▓▓▓▓▓▓░░░░          │  ← 环 96dp / 线宽 10dp / 轨道 Wx.line / 进度 Wx.heart
│    │ 攻略进度 │   身 71  ▓▓▓▓▓▓▓░░░   │     中心 24sp Bold 百分比 + 10sp fg2「攻略进度」
│    ╰────────╯   心 71  ▓▓▓▓▓▓▓░░░   │     身 / 心 迷你条宽 72dp 高 6dp
│                 「嘴上不承认，但每天   │  ← summary，fg1 14sp，最多 3 行，长了点击展开
│                   等我的消息」          │
├─ 分项 ───────────────────────────────┤  ← WxSectionTitle
│ 信任            80                   │
│ ▓▓▓▓▓▓▓▓░░░                          │  ← 标签 14sp fg0 行尾分值；条高 8dp
│ 把和前任的事只告诉了我                 │  ← note，12sp fg2，最多 2 行
│ …（动情 / 亲密 / 独占 同上）           │
├─ 纪念日 ─────────────────────────────┤
│ ●─ 2025-10-12 20:15                  │  ← 图标圆点 20dp（底 heart 12%，图标 12dp heart 色）+ 竖线连到下一条
│ │  初遇 · 第一次见面                   │     kind 的中文名 12sp fg2 · title 15sp fg0
│ │  自习室借笔，她先开的口               │     detail 13sp fg1
│ │  「同学，借支笔」          来自正文    │     quote 灰底气泡（Wx.bg2，12sp fg1）+ source 标签 11sp fg3
│ ●─ 2025-11-02                        │
│ │  亲吻 · 初吻 …                       │
│ ○─ 时间不详                           │  ← timeMillis = 0 的排最后
├─ 攻略建议 ───────────────────────────┤
│ 1  她提过下周五生日                    │  ← 序号圆片（heart 12% 底）+ 文本 14sp fg1
└──────────────────────────────────────┘
  基于 12-10 23:40 的 143 条聊天 · 正文提到 37 层   [重新分析]
```

状态：
- **未分析**：顶栏 + 居中空态卡片（头像、名、「还没有分析过」、说明文案 `wx_rel_empty_hint`：AI 会读你和 TA 的聊天记录与正文剧情，生成攻略进度与纪念日；只给你看，不会进入对话上下文）+ 绿色 `WxPrimaryButton`「开始分析」
- **分析中**（无旧结果）：同上布局，按钮位换转圈，文案「正在翻聊天记录…」
- **分析中**（有旧结果）：旧结果整体 alpha 0.5 + 顶部一条 `WxNoticeBar(busy = true)`「正在重新分析…」
- **有结果**：如上图；已攻略时环内百分比分下方加一枚小徽标「已攻略」（heart 色实底白字），页脚按钮变次级样式
- **失败**：走现有 `reportError` → snackbar，页面保持原状态
- **无材料**（没聊天也没正文命中）：空态卡片换成 `wx_rel_no_material` 文案，不出「开始分析」按钮

组件都用 `WxKit` 现成的：`WxTopBar` / `WxSectionTitle` / `WxNoticeBar` / `WxPrimaryButton` / `WxTextButton` / `WxActionSheet` / `WxAvatar` / `WxContactAvatar`。列表用 `LazyColumn` + `WxCellsGroup`（分项、纪念日、建议各一组白底），外层 `Wx.bg0`。

**颜色**：`WxTokens.kt` 加 `heart: Color`（亮色 `0xFFFA5A7A` 一类的粉红，暗色调亮一些），亮 / 暗两套 palette 都要填，`Wx` 门面加对应 getter。`feature/wechat` 里只有 `WxTokens.kt` 可以写 `Color(0x…)`。不要用微信绿——要的是攻略味。

**图标**（kind → `WxIcons.kt`）：meet→`WxIcLocation`，chat→`WxIcComment`，date→`WxIcTime`，gift→`WxIcTransfer`，kiss / night→`WxIcLikeFilled`，confess→`WxIcInner`，fight→`WxIcClose`，promise→`WxIcLink`，other→`WxIcNote`。觉得不贴切可以在 `WxIcons.kt` 按 WeUI 路径补几个。

时间格式：有年月日时分的用 `yyyy-MM-dd HH:mm`；只有日期精度时模型自然会给 `00:00`，照常显示即可。

### 5.4 攻略总览页 `WechatCrushOverviewPage`

```
┌──────────────────────────────────────┐
│ ‹  攻略总览                           │
│  已攻略 1 / 3 人 · 2 人未分析           │  ← 灰色副标题（12sp fg2），全是未分析时只显示「还没有分析过」
├──────────────────────────────────────┤
│ (头像40) 林芝夏              ♥ 62%   │
│          暧昧期           ▓▓▓▓▓░░░   │  ← desc = stage；行尾百分比 15sp + 迷你条 56×6dp
│ (头像40) 江棠阿姨            ♥ 88%   │     有新进展 → 百分比橙色
│          恋人             ▓▓▓▓▓▓▓░  │
│ (头像40) 周叙                 —      │  ← 未分析的排最后，desc「未分析」
└──────────────────────────────────────┘
```

- 数据 = `data.contacts`（含拉黑的，行尾按原样加「已拉黑」），排序：已分析按 `overall` 降序 → 未分析按原顺序
- 用 `WxCell`（`leading` = `WxContactAvatar`，`desc` = stage，`trailing` = 百分比 + 迷你条竖排），放在一个 `WxCellsGroup` 里
- 点行 → `crushContactId = id`（总览层 `visible` 变 false、详情层滑入；back 回总览）
- 没有联系人：`EmptyHint(wx_empty_contacts)`
- v1 不做批量分析；每行点进去再分析

## 6. 「不注入」的保证

- `relationships` 只被 `WechatRelationshipOps`、Comms 的 `analyzeRelationship`、VM 和 UI 读取。**`WechatPromptKit` / `WechatStoryBridge` / `WechatMomentsOps.injectText` 一行都不许碰它**
- 必须有一条单测守住：构造 `WechatData(relationships = 含唯一标记串 "REL_MARK_xyz")`，断言 `WechatPromptKit.storyStatusBlock(data, …)`、`buildChatSystemPrompt(…)`、`buildMomentsSystemPrompt(…)`、`formatHistory(…)` 的输出都不含该标记

## 7. i18n 词条（四语言同步）

词条源是 `_i18n/wechat.tsv`（`键\t中文`）和 `_i18n/translations.tsv`（`键\ten\tja\tko`），改完跑 `python3 tools/i18n_consolidate.py` 生成 `strings.xml` ×4 与 `S.kt`。**不要直接改 `strings.xml` / `S.kt`**（会被覆盖）。内置提示词不走 i18n（见 3.2）。

| 键 | 中文 |
|---|---|
| `wx_rel_title` | 攻略进度 |
| `wx_rel_overview_title` | 攻略总览 |
| `wx_rel_overview_entry` | 攻略总览 |
| `wx_rel_entry` | 攻略进度 |
| `wx_rel_unanalyzed` | 未分析 |
| `wx_rel_progress` | 攻略进度 |
| `wx_rel_body` | 身 |
| `wx_rel_heart` | 心 |
| `wx_rel_complete_badge` | 已攻略 |
| `wx_rel_dims` | 分项 |
| `wx_rel_dim_trust` | 信任 |
| `wx_rel_dim_affection` | 动情 |
| `wx_rel_dim_intimacy` | 亲密 |
| `wx_rel_dim_devotion` | 独占 |
| `wx_rel_milestones` | 纪念日 |
| `wx_rel_milestones_empty` | 还没有识别到有纪念价值的事件 |
| `wx_rel_hints` | 攻略建议 |
| `wx_rel_hints_empty` | 暂时没有建议 |
| `wx_rel_empty_hint` | AI 会读你和 TA 的聊天记录与正文剧情，生成攻略进度与纪念日。只给你看，不会进入对话上下文。 |
| `wx_rel_no_material` | 还没有能分析的内容：先和 TA 聊几句，或等正文里出现 TA |
| `wx_rel_start` | 开始分析 |
| `wx_rel_reanalyze` | 重新分析 |
| `wx_rel_analyzing` | 正在翻聊天记录… |
| `wx_rel_reanalyzing` | 正在重新分析… |
| `wx_rel_stale` | 有新进展，结果可能过时 |
| `wx_rel_menu_clear` | 清除分析 |
| `wx_rel_clear_confirm` | 清除「%1$s」的攻略分析？之后可以重新分析。 |
| `wx_rel_basis` | 基于 %1$s 的 %2$d 条聊天 · 正文提到 %3$d 层 |
| `wx_rel_basis_no_story` | 基于 %1$s 的 %2$d 条聊天 |
| `wx_rel_overview_summary` | 已攻略 %1$d / %2$d 人 · %3$d 人未分析 |
| `wx_rel_ms_meet` | 初遇 |
| `wx_rel_ms_chat` | 第一次联系 |
| `wx_rel_ms_date` | 约会 |
| `wx_rel_ms_gift` | 送礼 |
| `wx_rel_ms_kiss` | 亲吻 |
| `wx_rel_ms_night` | 同房 |
| `wx_rel_ms_confess` | 表白 |
| `wx_rel_ms_fight` | 争执 |
| `wx_rel_ms_promise` | 承诺 |
| `wx_rel_ms_other` | 纪念 |
| `wx_rel_ms_no_time` | 时间不详 |
| `wx_rel_source_wechat` | 来自微信 |
| `wx_rel_source_story` | 来自正文 |
| `wx_rel_user_turn` | 请按规则输出分析结果。 |
| `wx_rel_error_parse` | 分析结果解析失败，请重试 |
| `wx_rel_error_no_chat` | 没有找到这个联系人的聊天 |

错误路径沿用现有键：`wx_error_no_provider` / `wx_error_empty_reply` / `wx_error_generation_failed`。

约定照旧：Composable 里 `stringResource(R.string.x)`；纯类 / VM / Comms 用 `UiStrings.get(S.x)`；composable 文件的 lambda 里先 hoist `LocalContext.current`；插值用位置占位符 `%1$s`。

## 8. 单测（`app/src/test/java/app/tellev/core/wechat/WechatRelationshipTest.kt`）

1. 派生值：`heart` / `body` / `overall` 的加权（心 60 身 40，各给一组数）；`complete` 需身、心各自 ≥ 90——给一组「身 95 心 70」断言 `complete == false`（守住「上床 ≠ 完成」）
2. `parse`：带围栏、带前后废话、带 think 块、分值越界（-5 / 180）、缺字段、嵌套 `scores` / `notes` → 都能解出规整后的结果；没有 JSON → null；里程碑排序（时间升序、0 排最后）与上限 30
3. `storyExcerpts`：别名命中（昵称 / 备注 / displayName 三者任一）、单字别名不参与、每层截断、超预算时最早 6 层必带 + 从最新往回装、最近 6 层无论是否命中都带且不重复、楼层时间前缀
4. `momentsText`：只含该联系人的动态 / 评论 / 点赞，别人的不出
5. `buildSystemPrompt`：四段材料齐全、空材料段不出、`{{nick}}` / `{{me}}` 宏已展开
6. `withoutContacts`：级联删除只动指定联系人
7. 过时判断：消息数或楼层数变了 → stale；都没变 → 不 stale
8. 「不注入」：第 6 节那条
9. 老存档兼容：不含 `relationships` 键的 JSON 能读成空 map（参考 `WechatStoreTest` 的写法）

`./gradlew test` 提交前必跑（`CreationViewModelPersistenceTest` / `ChatSessionManagementTest` 并行下偶发 flaky，单跑即过不算失败）。

## 9. 实施顺序

1. 模型 + Ops（派生 / 过时 / 级联 / 材料拼装 / 解析）+ 单测 —— 纯 Kotlin，先把逻辑钉死
2. `WechatComms.analyzeRelationship` + VM 两个动作
3. `WxTokens.heart` + 攻略进度页 + 屏幕级推入层 + 聊天窗口菜单入口
4. 攻略总览页 + 通讯录入口 / 行尾进度 / 资料对话框入口
5. i18n 词条四语言 → 跑生成脚本
6. `docs/WECHAT_MODULE.md` 补一节（文件地图加新文件、数据模型加 `relationships`、界面现状加两页）
7. 自测：单测全绿 → `assembleDebug` 装模拟器（`app.tellev.debug`）走第 10 节清单

## 10. 模拟器验收清单

- [ ] 通讯录顶部有「攻略总览」；无联系人时显示空提示
- [ ] 资料对话框（编辑已有联系人）出现「攻略进度」行；新建联系人的对话框不出现
- [ ] 聊天窗口 ⋯ 菜单单聊有「攻略进度」，群聊没有
- [ ] 没聊天 + 正文没提到的联系人：空态显示「没有能分析的内容」，无按钮
- [ ] 开始分析：转圈 → 出结果；环 / 身心 / 四分项 / 纪念日 / 建议渲染正确，长文本截断与展开正常
- [ ] 页面 back 先关页面；从聊天窗口进时 back 先关页面再关窗口；总览 → 详情 → back 回总览
- [ ] 深色模式下颜色可读（两套 palette 的 `heart`）
- [ ] 发一条新消息后回到通讯录：该联系人百分比变橙；页面顶部出现过时条；重新分析后恢复
- [ ] ⋯ → 清除分析：确认弹窗 → 回到空态
- [ ] 删除已分析的联系人 → 重新加同名联系人：没有残留结果
- [ ] 没分析过的联系人在通讯录行尾不显示任何进度
- [ ] 分析后正文聊一轮：正文回复里不出现分析结果的措辞（粗验不注入）

## 11. 实现时注意

- **提交只挑自己的文件**：用户常并行开多个会话改同一仓库，工作区可能有别处未提交的改动；半成品不要带进提交
- **多步改动先说明方案再动手**：说明按「App 页面上有什么变化」讲，不给用户看代码细节
- **不要为这个功能建议改角色卡 / 预设数据**，app 层通用生效
- 模拟器 UI 自动化：点坐标前用 `uiautomator dump` 解析 bounds，不要按截图估算；惯性滚动停稳 1-2s 再截图
- 交付 release APK 前验签名：`JAVA_HOME=~/tools/jdk17/Contents/Home ~/tools/android-sdk/build-tools/35.0.0/apksigner …`（不要用 36.0.0，会报 Unsupported command）
