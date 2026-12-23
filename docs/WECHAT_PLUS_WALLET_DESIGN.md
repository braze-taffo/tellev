# 微信 ·「+」面板（红包 / 转账 / AI 代发）与钱包 — 设计文档

> 状态：**设计中，未实现**。等用户说「开搞」才动手。
> 基准：`master` @ `2d33de7`。动手前先 `git log --oneline -5` 确认现状。
> 现状总览见 `docs/WECHAT_MODULE.md`；实现后要同步更新它的现状章节。
> 表情包（原需求第 3 项）暂不做：候选素材（Fluent Emoji / Kenney）风格不合意，已搁置。

## 0. 已和用户定下的决策

| 点 | 决定 |
| --- | --- |
| AI 代发结果 | 直接发出，不预览。发出后可长按编辑/删除，之后仍需手动点「生成回复」 |
| 代发生图 | 不看窗口的「内容版本」档位。提示词写明「指令明确要发图才写 [图片]」；模型多发了图照常生成 |
| 代发类型 | 文本 / 图片 / 语音 / 红包 / 转账 / 定位 / 引用，全类型 |
| 钱包归属 | 属于「我」（用户扮演的身份）。入口放「我」页，不放个人信息页 |
| 钱包继承 | 按对话存（跟 `WechatData` 一起），新开同角色的对话**不**继承 |
| 零钱不足 | 手发红包/转账时拦截并提示；AI 代发里超额的那一条不发出 |
| 手动记账 | 不做。明细只由红包/转账消息和 AI 初始化产生 |

## 1. 现状速览（别推翻）

- 「+」目前只弹提示：`WechatChatWindow.kt` 的 `onPlusTap = { reportError(wx_plus_unsupported) }`；输入栏 `WxKit.WxInputBar` 内部管着 emoji 面板的开关。
- 红包 / 转账消息类型已存在（`WX_MSG_REDPACKET` / `WX_MSG_TRANSFER`，金额在 `WxMessage.amount` 字符串「66.66」），气泡已支持 `mine`（`WxRedpacketBubble` / `WxTransferBubble`）。只是「我」从没发过：没有任何入口。
- 图片消息：模型写 `[img_Declare]中文[/img_Declare][image]英文[/image]`，`WechatReplyAssembler.messagesFromLines` 拆成 `WX_MSG_IMAGE`（`mediaStatus=pending`），`WechatComms.generateMedia` 后台出图。渲染按 `senderId == WX_ME` 区分左右。
- `WechatPromptKit.latestUserMessages`：最后一次对方回复之后、`senderId == WX_ME` 的消息即「待回复」。代发的消息算在内，所以底部「生成回复」条会照常出现。
- 回复行解析：`WechatReplyParser.parseLines(reply) -> List<ParsedLine>`（无 `<wechat>` 块时逐行解析）。`ParsedLine` 已带 amount/note/targetName/quoteSender/declare/inner。
- 提示词槽位：`WechatPromptSlot` 枚举，`tiered` 的分文字/图片/视频三档；不分档的槽（AI 联系人、头像、朋友圈）是单一文本。设置页 `WechatMePages.WechatPromptSettingsPage` 手工列出每个槽。
- 手机侧请求的通用材料拼装都在 `WechatComms`：`buildStoryContext`（跟随「剧情上下文」设置）、`buildWorldText`（跟随「世界书设置」）、`storyBackground`（角色卡）。分析类请求的范式见 `analyzeRelationship` + `WechatRelationshipOps`（内置中文提示词、JSON 输出、首 `{` 到末 `}` 宽松解析）。
- i18n 数据源是 `_i18n/wechat.tsv`（key + 中文）和 `_i18n/translations.tsv`（key + 英/日/韩），改完跑 `python3 tools/i18n_consolidate.py`。
- 「我」页子页是 `pageState` 字符串 + `WxSlideOver`，必须写在页内主 Box 里（Pager 页只摆放第一个根节点）。

## 2. 功能一：聊天页「+」面板

### 2.1 页面变化

- 点「+」不再弹提示，改为在输入栏上方展开一个面板（和 emoji 面板同一个位置，二者互斥）。面板里三个入口，微信式宫格（每格：56dp 圆角底色块 + 图标 + 名称）：

  | 入口 | 点下去 |
  | --- | --- |
  | 红包 | 关面板，弹「发红包」对话框 |
  | 转账 | 关面板，弹「转账」对话框 |
  | AI 代发 | 关面板，弹「AI 代发」对话框 |

- 面板开着时系统返回键先关面板；有字时「+」位变成「发送」，行为不变。
- **发红包**对话框：金额（数字键盘，必填）、留言（选填，留空用「恭喜发财，大吉大利」）、一行小字「零钱 ¥x.xx」（钱包未初始化显示「零钱：未初始化」）。确认 → 立即以「我」的身份发出红包气泡。
- **转账**对话框：单聊 = 金额 + 说明；群聊多一个「收款人」（从群成员里选，`WxActionSheet`）。确认 → 发出转账气泡（`targetName` = 收款人显示名，单聊留空）。
- **AI 代发**对话框：标题「AI 代发」，多行输入框（占位示例：「生成一张我的证明自拍照发给对方，顺便回复两句」），底下一行灰字「生成的消息直接发出，可长按编辑或删除」。确认「生成」→ 关对话框，输入栏上方出现忙碌条「正在代写…」（复用 `WxNoticeBar`，位置同「待回复」条，优先级更高）。结果落地后消息逐条显示在我方，图片先占位再后台出图。

### 2.2 手发红包 / 转账

`WechatViewModel` 新增：

```kotlin
fun sendRedpacket(chatId: String, amountText: String, note: String)
fun sendTransfer(chatId: String, amountText: String, note: String, targetName: String)
```

- 金额解析到「分」（`WechatWalletOps.centsOf`，最多两位小数），≤ 0 或解不出 → 报错「金额不对」。
- 钱包已初始化且 `零钱 − 金额 < 0` → 报错「零钱不足（当前 ¥x.xx）」，不发。钱包未初始化 → 不校验（初始化时 AI 会看到这条记录并算进初始零钱）。
- 落盘消息：`senderId = WX_ME`、`type = redpacket/transfer`、`amount` 规范化字符串（「66.66」「500」）、`note`、`targetName`、`createdAtMillis = nowMillis`、`fromAi = false`。未同步时间（S0）时与发文字一样拒绝。
- 领取 / 收款流程不变（`claimRedpacket` / `answerTransfer`）。我发的红包/转账气泡本来就不响应点击。

### 2.3 AI 代发请求

**新增提示词槽位** `WechatPromptSlot.PROXY_SEND("proxySend")`：不分档（`tiered = false`），内置文本 `WechatPromptKit.initialProxySendPrompt()`，设置 → 提示词里多一项「AI 代发」，可新建预设替换。

内置规则要点（中文，宏 `{{user}}` `{{chatName}}` `{{chatType}}` 用现有 `buildChatMacros` 展开）：

1. 你在替「{{user}}」代写 TA 要发到这个窗口的消息。只输出要发出的消息，每行一条 `[类型]我: 内容`，不写时间戳，不要前言后语、解释，不要替对方说话。
2. 七种类型的写法与单聊规则一致（文本可带 `[内心]`；图片 = `[img_Declare]中文描述[/img_Declare][image]英文提示词[/image]` 紧挨着；语音写内容；红包 `金额元|留言`；转账 `金额元|说明`；定位 `地点|地址`；引用 `对方名字: 原话|回复`）。
3. 语气、称呼、口头禅、emoji 习惯以【用户描述】和聊天记录里 TA 自己说过的话为准，像 TA 本人发出来的；内容贴合最近的对话。
4. **指令明确要发图（照片 / 自拍 / 截图 / 看看什么）时才写 [图片]**，没要求就只发文字。图片的中文描述和英文提示词以 {{user}} 的外貌、穿着和最近剧情为准，按现有媒体规则写全（人物、发型、服装、在做什么、表情）。
5. 红包 / 转账：指令提到钱才发；金额不超过【基本信息】里的零钱。
6. 条数跟着指令（「回复两句」就两句左右；没说就 1~4 条），像真人打字（复用 `LIVENESS_RULE`）。
7. 输出示例两三行。

**请求拼装** `WechatPromptKit.buildProxySendSystemPrompt(settings, data, chat, worldText, storyContext, characterContext, nowMillis, historyText)`，顺序：

```
{越狱槽} {AI 代发槽}
【基本信息】用户昵称 / 用户描述 / 当前聊天窗口 / 当前时间 / 零钱（¥x.xx 或「未初始化」）；群聊附成员名单
【聊天记录】整窗最近 historyMessageLimit 条（formatHistory）
【聊天对象】对方人设（同 buildChatSystemPrompt 的 personas 段）
【剧情背景】【最近剧情】【世界设定】
```

user turn：`wx_compose_user_turn`（「【代发指令】\n%1$s」）。温度 / maxTokens 用微信设置的通用值。

`WechatComms.composeForMe(sessionId, chatId, instruction, mediaScope, onMediaSettled): ComposeResult`：
- 守卫同 `replyToChat`：总开关、provider、时间已同步。
- 材料拼法同 `buildChatPrompt`（story / background / worldText 都按会话设置）。
- 解析 → 落盘 → 后台出图，同 `appendReply` 的写法，但不改手机时钟（代发不推进时间）、不标记未读。

### 2.4 解析与落盘（纯函数，可测）

新文件 `core/wechat/WechatProxySend.kt`，`object WechatProxySendOps`：

```kotlin
data class Outcome(val messages: List<WxMessage>, val dropped: List<Dropped>)
enum class DropReason { NOT_ME, BAD_AMOUNT, OVER_BALANCE }

fun fromLines(chat: WxChat, data: WechatData, lines: List<ParsedLine>, clock: Long): Outcome
```

- 发送人判定：`line.sender` 为空、等于我的昵称（忽略大小写）、「我」、「{{user}}」→ 算我的；其它名字（模型替对方说话了）→ 丢弃 `NOT_ME`。
- 所有保留行强制 `senderId = WX_ME`、`senderName = ""`、`fromAi = true`。时间：没写时间戳取时钟（全部同一时刻，与手发一致）；写了就按 `messagesFromLines` 的规则解析、不早于窗口最后一条。
- 图片 / 视频：保留原标签，`mediaStatus = pending`，`declare` 照存。**不套内容档位**（`mediaTier = null`）。
- 红包 / 转账：金额解不出或 ≤ 0 → `BAD_AMOUNT`；钱包已初始化时按批次顺序累计校验，超出零钱的那一条 → `OVER_BALANCE`（其余照发）。
- 转账 `targetName` 保留（群里转给某人）。

ViewModel `composeForMe(chatId, instruction)`：
- `_busyChatId` 复用（和「生成回复」互斥，不能并行）；新增 `composingChatId: StateFlow<String?>` 只用于显示「正在代写…」。
- 结果：全部丢弃 → 报错「没有生成可发送的消息」；部分丢弃 → 发出其余并走 `skippedNotice`（「N 条没发出：对方发言 / 金额无效 / 零钱不足」）；成功 → 刷新数据，图片后台生成，每张落地刷新一次。

### 2.5 WxInputBar 改动

`WxInputBar` 去掉 `onPlusTap`，新增 `plusContent: (@Composable () -> Unit)?`。内部面板状态 `panel: String?`（"emoji" / "plus" / null）：点表情键切 emoji（关 plus），点「+」切 plus（关 emoji）；`BackHandler(enabled = panel != null)`。新图标 `WxIcRedpacket`、`WxIcTransfer`、`WxIcSparkle`、`WxIcWallet` 加在 `WxIcons.kt`。

## 3. 功能二：钱包

### 3.1 页面变化

「我」页在个人信息卡下面多一组一行：**钱包**（图标橙色，副标题「零钱 ¥x.xx」或「未初始化」）→ 推入层 `WechatWalletPage`（新文件 `feature/wechat/WechatWalletPage.kt`，`page = "wallet"`，写在主 Box 里）。

页面结构（自上而下）：

1. **资产卡**（绿底卡片，微信「钱包」风）：
   - 大字「零钱 ¥x.xx」；下面三栏小字：总资产 ¥ / 负债 ¥ /（初始化后）AI 的一句话说明。
   - 点零钱 / 总资产 / 负债任一数字 → 编辑对话框（金额输入）→ 保存。
   - 卡下方按钮：未初始化「AI 初始化」；已初始化「重新初始化」（文字按钮，点了先确认「会替换零钱 / 总资产 / 负债和历史明细，之后的红包转账记录保留」）。生成中按钮转圈。
   - 卡下一行灰字：「零钱随红包、转账自动增减；手动修改只调整基数」。
2. **收支明细**：标题 + 列表，最新在前。每行：图标（红包 / 转账）、标题、对方、时间，右侧金额（收入绿色 `+`，支出黑色 `−`）。空状态「还没有资产信息，点 AI 初始化」。

明细行标题（四语言词条）：

| 来源 | 标题 | 对方 | 金额 |
| --- | --- | --- | --- |
| 对方红包 · 已领 | 收到红包 | 发送人 | + |
| 对方红包 · 未领 | 待领取的红包 | 发送人 | （显示原金额，灰色，不计） |
| 我的红包 | 发出红包 | 单聊对方 / 群名 | − |
| 对方转账给我 · 已收 | 收到转账 | 发送人 | + |
| 对方转账给我 · 已退 | 已退回的转账 | 发送人 | （灰色，不计） |
| 对方转账给我 · 未处理 | 待收款 | 发送人 | （灰色，不计） |
| 我的转账 | 转账给 {收款人} / 转账 | 收款人或单聊对方 / 群名 | − |
| 群里别人转给别人 | 不列 | | |
| AI 初始化补的历史 | AI 写的事由（「妈妈给的生活费」） | AI 写的对方 | ± |

### 3.2 数据模型（`WechatModels.kt`）

```kotlin
@Serializable
data class WxWallet(
    /** 初始零钱（分）：AI 初始化写入，或用户手改后的基数。 */
    val openingCents: Long = 0L,
    val totalAssetsCents: Long = 0L,
    val debtCents: Long = 0L,
    /** AI 对资产状况的一句话说明（≤ 80 字，可空）。 */
    val summary: String = "",
    /** 记账起点（手机时钟）：此刻之后的红包 / 转账消息计入零钱增减。 */
    val sinceMillis: Long = 0L,
    val initializedAtMillis: Long = 0L,
    /** AI 补的、故事之前的历史明细（只展示，已含在初始零钱里，≤ 20 条）。 */
    val history: List<WxWalletHistory> = emptyList(),
)

@Serializable
data class WxWalletHistory(
    val title: String = "",
    val counterparty: String = "",
    /** "in" | "out" */
    val direction: String = "in",
    val cents: Long = 0L,
    /** 故事时间；0 = AI 没给，页面排在最后。 */
    val timeMillis: Long = 0L,
)
```

`WechatData` 加 `val wallet: WxWallet? = null`（null = 从未初始化；旧文档缺字段读作 null，不会抛）。金额一律存「分」，展示时格式化。

### 3.3 零钱与明细的推导（纯函数，`core/wechat/WechatWallet.kt` 的 `WechatWalletOps`）

零钱不落盘，每次推导：

```
零钱 = wallet.openingCents + Σ(createdAtMillis > sinceMillis 且影响我的消息)
```

| 消息 | 条件 | 零钱 |
| --- | --- | --- |
| 对方发的红包 | `actionState == claimed` | +金额 |
| 对方发的红包 | 未领 | 0 |
| 我发的红包 | 任意 | −金额 |
| 对方发给我的转账（`targetName` 空） | `accepted` | +金额 |
| 同上 | `returned` / 未处理 | 0 |
| 我发的转账（含群里转给某人） | 任意 | −金额 |
| 群里别人转给别人 | — | 不计、不列 |

- 初始化之前的消息：列在明细里，但不动零钱（AI 已经把它们算进初始零钱）。
- 删除一条消息 = 明细和零钱同步变化（都是推导，不会对不上）。正文楼层重读导致消息重导也一样。
- 接口：`balanceCents(data)`、`rows(data): List<WxWalletRow>`（最新在前，消息行 + 历史行合并；无时间的排最后）、`centsOf(text): Long?`、`format(cents): String`（「¥1,234.56」）、`canAfford(data, cents, alreadySpent)`。

### 3.4 手动修改

- 零钱：用户输入新值 `B` → `openingCents = B − Σ(起点之后的增减)`，展示值立即等于输入。
- 总资产 / 负债：直接写入。
- 历史明细不可增删（用户决定：不做手动记账）。

### 3.5 AI 初始化请求

`WechatComms.initializeWallet(sessionId): WalletResult`：

- 守卫同其它手机侧请求（总开关 / provider / 时间已同步）。
- 材料（全部复用现有拼装，跟随「我」页设置）：
  - 【我】昵称 + 描述（`WxUserInfo`）
  - 【联系人】昵称 + 关系（让历史明细里出现真实的人）
  - 【微信里的收付款】所有窗口的红包 / 转账行（`formatHistory` 过滤出这两类，按时间，最多 100 行；群名标头）——初始化前的这些金额已含在 AI 给的零钱里
  - 【剧情背景】角色卡、【最近剧情】`buildStoryContext`、【世界设定】`buildWorldText`（扫描文本 = 剧情 + 角色卡，同 `generateContacts`）
- 内置提示词 `WechatWalletOps.RULES`（中文常量，不进槽位、不走 i18n，同攻略分析）。要点：
  - 你是「{me}」的账房。按 TA 的身份（职业 / 家境 / 生活状态，以人物描述和剧情为准；没写就按剧情里合理的普通人）给出零钱、总资产、负债。单位元，数字，不要字符串。总资产 ≥ 零钱；负债是欠的钱（房贷 / 花呗 / 借款）。
  - 零钱是**现在的余额**：【微信里的收付款】列出的每一笔都发生在此之前，要已经体现在这个数里。
  - history：5~15 条此前的日常收支（工资 / 生活费 / 房租 / 请客 / 红包 / 网购），金额合理、方向对，counterparty 优先用【联系人】里的名字，没有就用「公司」「房东」这类；time 格式 yyyy-MM-dd，早于当前时间。
  - summary：≤ 40 字，一句话说清 TA 现在的经济状况。
  - 只输出一个 ```json 代码块：
    ```json
    { "balance": 1286.5, "totalAssets": 52000, "debt": 3800,
      "summary": "工资月光，靠花呗周转",
      "history": [ { "title": "12 月工资", "counterparty": "公司", "direction": "in", "amount": 8500, "time": "2026-12-10" } ] }
    ```
- 解析 `WechatWalletOps.parse(reply): ParsedWallet?`：剥 think、首 `{` 到末 `}`、宽松 JSON（同攻略分析）；金额 `BigDecimal → 分`，解不出的条目丢；history 截 20 条；全空返回 null。
- 落盘：`wallet = WxWallet(openingCents, totalAssetsCents, debtCents, summary, sinceMillis = nowMillis, initializedAtMillis = nowMillis, history)`。
- 重新初始化 = 整体替换并把 `sinceMillis` 推到此刻（之前起点后的消息变成「初始化前」，由新零钱兜住——AI 在材料里看得到它们）。
- VM：`initializingWallet: StateFlow<Boolean>`、`initializeWallet()`、`editWallet(field, cents)`。

## 4. 明确不做

- 表情包 / 贴纸。
- 手动添加 / 删除明细；多币种；红包 24 小时退回；转账 24 小时退回。
- 代发结果预览；代发后自动触发对方回复。
- 钱包跨对话继承。
- 正文（故事侧）规则改动：故事楼层里的「我」的红包/转账本来就按 `messagesFromLines` 入库，自然进明细，不需要动 STORY 槽。

## 5. 改动文件清单

| 文件 | 改动 |
| --- | --- |
| `core/wechat/WechatModels.kt` | `WxWallet`、`WxWalletHistory`、`WechatData.wallet` |
| `core/wechat/WechatWallet.kt`（新） | `WechatWalletOps`：推导、格式化、解析、提示词、材料拼装 |
| `core/wechat/WechatProxySend.kt`（新） | `WechatProxySendOps.fromLines`、发送人判定 |
| `core/wechat/WechatPromptSlots.kt` | `PROXY_SEND` 槽 |
| `core/wechat/WechatPromptKit.kt` | `initialProxySendPrompt`、`buildProxySendSystemPrompt` |
| `core/wechat/WechatComms.kt` | `composeForMe`、`initializeWallet` |
| `feature/wechat/WechatViewModel.kt` | `sendRedpacket` / `sendTransfer` / `composeForMe` / `initializeWallet` / `editWallet` 与状态流 |
| `feature/wechat/WxKit.kt` | `WxInputBar` 面板槽与互斥开关；`WxPlusPanel` |
| `feature/wechat/WxIcons.kt` | 红包 / 转账 / AI / 钱包图标 |
| `feature/wechat/WechatChatWindow.kt` | 接「+」面板、三个对话框、「正在代写…」条 |
| `feature/wechat/WechatWalletPage.kt`（新） | 钱包页 |
| `feature/wechat/WechatMePages.kt` | 「钱包」入口 + 子页；提示词设置加「AI 代发」槽 |
| `_i18n/wechat.tsv`、`_i18n/translations.tsv` | 新词条；删 `wx_plus_unsupported` |
| `docs/WECHAT_MODULE.md` | 现状章节补「+」面板与钱包 |

## 6. i18n 词条（四语言同步，`wx_` 前缀）

- 面板：`wx_plus_redpacket` 红包、`wx_plus_transfer` 转账、`wx_plus_ai_compose` AI 代发。
- 红包：`wx_redpacket_send_title`、`wx_redpacket_amount_label`、`wx_redpacket_amount_hint`、`wx_redpacket_note_label`、`wx_redpacket_note_default`、`wx_wallet_balance_short`（「零钱 %1$s」）、`wx_wallet_not_initialized`。
- 转账：`wx_transfer_send_title`、`wx_transfer_note_label`、`wx_transfer_recipient`、`wx_transfer_recipient_pick`。
- 代发：`wx_compose_title`、`wx_compose_hint`、`wx_compose_note`、`wx_compose_running`、`wx_compose_user_turn`、`wx_compose_none`、`wx_compose_dropped`（「%1$d 条没发出：%2$s」）、`wx_compose_drop_not_me`、`wx_compose_drop_amount`、`wx_compose_drop_balance`、`wx_prompt_proxy_send_label`。
- 钱包页：`wx_wallet_entry` 钱包、`wx_wallet_title`、`wx_wallet_balance` 零钱、`wx_wallet_total_assets` 总资产、`wx_wallet_debt` 负债、`wx_wallet_init` AI 初始化、`wx_wallet_reinit` 重新初始化、`wx_wallet_reinit_confirm`、`wx_wallet_init_running`、`wx_wallet_init_failed`、`wx_wallet_manual_note`、`wx_wallet_ledger` 收支明细、`wx_wallet_empty`、`wx_wallet_edit_title`、`wx_wallet_invalid_amount`。
- 明细行：`wx_wallet_in_redpacket`、`wx_wallet_out_redpacket`、`wx_wallet_pending_redpacket`、`wx_wallet_in_transfer`、`wx_wallet_returned_transfer`、`wx_wallet_pending_transfer`、`wx_wallet_out_transfer`、`wx_wallet_out_transfer_to`（「转账给 %1$s」）、`wx_wallet_from_history`（初始）。
- 错误：`wx_error_amount_invalid`、`wx_error_insufficient`（「零钱不足（当前 %1$s）」）。

## 7. 测试

- `WechatProxySendTest`（新）：空发送人 / 我的昵称 /「我」算我的，对方名字丢弃；七种类型落库正确（图片保留标签与 declare、pending）；金额无效丢弃；钱包初始化后按批累计校验超额丢弃；未初始化不校验；`fromAi` 与 `senderId`。
- `WechatWalletTest`（新）：零钱推导表全覆盖（claimed / 未领 / returned / 群里转给别人 / 起点前后）；明细顺序与无时间排尾；`centsOf` 解析；手改零钱调基数；`parse` 的 JSON 宽松解析、坏条目丢弃、截 20；提示词含各材料段。
- `WechatPromptSlotsTest`：新槽不分档、默认文本非空。
- `WechatPromptKitTest`：`buildProxySendSystemPrompt` 的段顺序与零钱行。
- 回归：`./gradlew test` 全绿（已知 flaky：`CreationViewModelPersistenceTest`、`ChatSessionManagementTest`，单独重跑）。

## 8. 提交拆分与验证

1. `docs(wechat):「+」面板与钱包设计文档`
2. `feat(wechat): 聊天「+」面板——红包、转账、AI 代发`
3. `feat(wechat):「我」页钱包——零钱 / 总资产 / 负债、收支明细与 AI 初始化`
4. `docs(wechat): 现状文档同步「+」面板与钱包`

每次改完自动提交并 push（代理不通就直连绕过）。验证：模拟器 `app.tellev.debug` 走一遍——「+」面板三入口、红包 / 转账气泡与零钱变化、代发文字 + 自拍图出图、钱包页 AI 初始化与明细、提示词设置里「AI 代发」槽。需要真机包再打 release 到桌面。

## 9. 风险与边界

- 代发时模型可能替对方写消息：按发送人判定丢弃并提示，不会错发成我的话。
- 代发的图片不看档位：文字档用户如果指令里要了图，会走生图；生图链路没配置时气泡显示失败、可重试，与联系人发图一致。
- 正文楼层的时间被用户改动会让消息时间跨过记账起点，零钱随之变化——可接受，明细和零钱始终一致。
- 模型给的金额荒谬（负数、超大）：解析时丢条目；三项总额做上下限钳制（±10^12 分）。
