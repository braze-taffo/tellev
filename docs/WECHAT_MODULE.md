# 微信手机模块 — 现状参考

> 给接手的人（或换了会话的模型）看的**现状文档**。读完这一份就能接着干活，不需要重新翻代码。
> 待实现的功能另有设计文档：`WECHAT_RELATIONSHIP_DESIGN.md`（联系人攻略进度与纪念日，2026-12-14 定稿）。
> 时间模型与朋友圈两份设计文档已实现完毕并**合并进本文**（原 `WECHAT_TIME_SYNC_DESIGN.md` / `WECHAT_MOMENTS_DESIGN.md` 已删除），设计理由随各节内嵌。
> 基准：`master`，微信全部改动已提交（地图 / 附近的人至 `00763e9`，2026-12-22）。工作区里可能残留用户自己的未提交改动（如视频通话相关），不属于本文描述范围、也不要替用户提交。

## 0. 一句话模型

微信是 App 里的一个原生「手机」：每个聊天会话各有一部独立手机（一份 JSON 文档），联系人/群聊由 AI 或用户创建，聊天回复由 LLM 生成并解析成带类型的消息；正文聊天可以把微信消息写进回复（`<wechat>` 块）由手机导入，手机状态也注入正文（变量替换成一条常驻世界书条目）。手机还有朋友圈（`<moments>` 块同样可导入，见 7.5 节）。2026-12-22 起手机多了**地图 / 附近的人**（发现页两个入口：程序自绘平面地图 + 世界观内的附近的人 + 打招呼闭环 + 同城动态与活动；设计全文 `WECHAT_MAP_NEARBY_DESIGN.md` §19 有实装纪事与遗留清单，函数级落点 `WECHAT_MAP_RESEARCH.md`）。**正文和微信共用一个「当前时间」**：手机没有自己的钟，时间完全来自正文楼层的时间标签（或用户手动设置），见第 6 节的时钟规则。

## 1. 文件地图

| 文件 | 职责 |
|---|---|
| `core/wechat/WechatModels.kt` | 常量 + 全部数据类（`WechatData` / `WxChat` / `WxMessage` / `WxContact` / `WxMomentPost` / `WxMomentComment` / `WxMomentImage` / `WechatSessionSettings` / `WxStoryImport`） |
| `core/wechat/WechatSettings.kt` | `WechatSettings`（App 级设置）+ `WechatSettingsStore`（读写） |
| `core/wechat/WechatStore.kt` | 每会话手机文档的读写/原子更新/回收站 |
| `core/wechat/WechatReplyParser.kt` | 解析模型输出：`<wechat>` 块、行、八种消息类型、`<moments>` 块（`<post>/<like>/<comment>`）、`<CurrentDateTime>`、联系人行 |
| `core/wechat/WechatReplyAssembler.kt` | **纯函数**：解析结果 → 存储消息、路由、正文楼层合并（聊天+朋友圈）、用户的编辑/删除/引用消息 |
| `core/wechat/WechatMomentsOps.kt` | **纯函数**：朋友圈逻辑全集——`<moments>` 块合并、用户操作（发布/点赞/评论/编辑/删除）、联系人变动的级联清理、`{{wxMoments}}` 注入文本 |
| `core/wechat/WechatPromptKit.kt` | 内置提示词文本、宏展开、聊天记录格式化、世界书选取、剧情过滤、正文变量、朋友圈系统提示词 |
| `core/wechat/WechatPromptSlots.kt` | 六个提示词槽（`WechatPromptSlot`）+ 用户的自定义提示词（`WechatPromptPreset`）+ 「槽当前用哪段文本」的统一取法（`promptText`） |
| `core/wechat/WechatComms.kt` | 手机侧 LLM 请求（聊天/联系人/朋友圈刷新/生成互动）+ 媒体生成 + 持久化（依赖多，**JVM 单测建不出来**） |
| `core/wechat/WechatStoryBridge.kt` | 把手机状态做成世界书（`rules` 规则条目 + 请求末尾的时间标签提醒 `tailPrompt`），供正文聊天注入 |
| `core/wechat/WechatMapModels.kt` | 地图 / 附近的人 / 打招呼 / 动态 / 活动的全部持久化模型（`WechatData` 的 map/nearbyPeople/greetingChats/localFeed/activities 等字段都在这定义） |
| `core/wechat/WechatLocationOps.kt` / `WechatRoutine.kt` / `WechatLocationPrompt.kt` | 位置标签协议：正文 `<location>` 与 `[定位]` 解析落档、保底作息表、`<location>` 规则文案（`WechatComms` 已预埋调用） |
| `core/wechat/map/` | 地图引擎（`WxMapEngine` validate/layout、`WxMapLayoutMath` 路网算法、`WxMapGenerator` 初始化/反馈重生成提示词与解析） |
| `core/wechat/WechatNearbyGenerator.kt` / `WechatNearbyScan.kt` / `WechatGreetingOps.kt` / `WechatNearbyKnock.kt` / `WechatLocalFeedOps.kt` / `WechatActivityOps.kt` / `WechatModuleHooks.kt` | 附近的人与扩展模块的**纯函数层**（生成/扫描/打招呼闭环/敲门/动态墙/活动，都可 JVM 单测）；`WechatModuleHooks` 是正文/微信注入的接缝 |
| `core/wechat/WechatContactMerge.kt` | AI 联系人与现有联系人合并的纯函数（末尾接朋友圈的联系人清理） |
| `core/wechat/WechatTimeFormat.kt` | **纯函数**：微信式分级时间（列表「下午 3:20 / 昨天 / 星期几 / 12月5日」、窗口分隔条、`yyyy-MM-dd HH:mm` 全时间） |
| `feature/wechat/WechatViewModel.kt` | 状态与动作（绑定会话、同步正文、发送/生成、朋友圈动作、设置） |
| `feature/wechat/WxTokens.kt` | 微信调色板（亮/暗两套 WeUI token）+ `Wx` 取色门面 + `WxDim` 尺寸字号常量 + `toMaterialScheme()`；feature/wechat 里唯一允许 `Color(0x...)` 的文件 |
| `feature/wechat/WxIcons.kt` | 35 个微信风格图标（WeUI Icon v1.0.0 路径，MIT；「微信」tab 双气泡为原创绘制） |
| `feature/wechat/WxKit.kt` | 原子组件：44dp 顶栏、tab 栏、白底分组单元格、搜索框、徽标、头像（含群九宫格/「我」头像）、按钮/输入框/对话框、深色长按菜单、提示条、系统栏接管、带尾巴气泡形状、聊天输入栏 |
| `feature/wechat/WechatScreen.kt` | 根页面：四个 tab、聊天列表、新消息横幅、时钟三态、时间设置对话框 |
| `feature/wechat/WechatChatWindow.kt` | 聊天窗口：带尾巴气泡、待回复条、深色长按菜单、引用栏、时间标签、语音/表情/＋ 输入栏、⋯ 菜单（资料/时间/删聊天） |
| `feature/wechat/WechatMomentsPage.kt` | 朋友圈页：浮层顶栏（滚过封面变实底）+发布、渐变封面头、PullToRefreshBox 下拉刷新、待互动条、动态卡片（图片网格/···♡操作条/点赞评论链）、长按编辑删除、S0 只读 |
| `feature/wechat/WechatContactsPages.kt` | 通讯录、联系人编辑、建群 |
| `feature/wechat/WechatMePages.kt` | 发现页（朋友圈入口+红点）、我页及全部设置子页 |
| `feature/wechat/WechatRelationshipPage.kt` | 攻略进度页 + 攻略总览页（见 `WECHAT_RELATIONSHIP_DESIGN.md`） |

**分层规则**：需要单测的逻辑放 `WechatReplyAssembler` / `WechatMomentsOps` / `WechatPromptKit` / `WechatReplyParser` / `WechatRelationshipOps`（纯函数，object）；`WechatComms` 和 `WechatViewModel` 只做编排和持久化。新增逻辑请沿用这个划分。

单测在 `app/src/test/java/app/tellev/core/wechat/`：`WechatReplyAssemblerTest`、`WechatReplyParserTest`、`WechatPromptKitTest`、`WechatMomentsTest`、`WechatStoryBridgeTest`、`WechatStoreTest`、`WechatSettingsStoreTest`、`WechatContactMergeTest`、`WechatRelationshipTest`。`WechatViewModel` 没有单测（需要 Android 环境）。

## 2. 数据模型

```
WechatData（一个会话的整部手机，存 wechat/<sessionId>.json）
 ├─ userInfo（我）            ← nickname 昵称 / avatarPath 头像
 ├─ contacts（联系人）        ← WxContact：id、nickname、remark（备注，显示优先）、gender、relation、persona、characterId、blocked、source("manual"|"ai")
 ├─ chats（聊天窗口）         ← WxChat：id、type(single|group)、contactId、groupName、memberIds、unread、pinned、messages
 ├─ moments（朋友圈动态列表）  ← WxMomentPost，按 no 降序展示；最多保留 200 条（超出连评论一起丢）
 ├─ momentsRefreshedAt（上次刷新时的时钟）← 新动态时间下限；首次刷新用 时钟 − 24h
 ├─ momentsUnread（未看过的动态数）       ← 发现 tab 红点；进朋友圈页清零（mergeStory 导入新动态时累加，下拉刷新不累加）
 ├─ nowMillis（共享时钟）     ← 微信「现在」；0 = 未同步（S0，界面锁定输入）；旧版本曾用系统时间种子，首同步时被 clockMigrated 退役
 ├─ storyTimeMillis（正文时间）← 最近一次同步读到的正文标签；每次同步重算，可来回移动
 ├─ clockMigrated（迁移标记）  ← 首次同步置 true：把旧版本写进 nowMillis 的系统时间种子退役，改由正文时间接管
 ├─ sessionSettings（本会话的设置）← worldBookIds、worldBookExcludedEntries、storyContextFloors/Filter/FilterTags；null = 未初始化
 └─ storyImports（正文楼层的记账）← WxStoryImport(storyMessageId, contentHash, messageIds, momentPostIds, momentCommentIds("postId:commentId"), momentLikes("postId:likerId"))：某楼层产生了哪些聊天消息和朋友圈内容，楼层重生成时据此撤回
```

`wallet`（2026-12-14 起，「我」的钱包，`WxWallet`）：`openingCents` / `totalAssetsCents` / `debtCents`（金额一律存**分**）、`summary`（AI 的一句话说明）、`sinceMillis`（**记账起点**：此刻之后的红包/转账计入零钱增减，之前的已含在基数里）、`history`（AI 补的故事前明细，≤20 条）、`initializedAtMillis`。null = 从未初始化：不校验不记账。**零钱不落盘**，由 `WechatWalletOps.balanceCents` 推导（基数 ± 起点后已计账的收付），删消息、楼层改时间都会自动反映；按对话存、不跨对话继承。推导规则与明细见 `core/wechat/WechatWallet.kt`，设计文档 `docs/WECHAT_PLUS_WALLET_DESIGN.md`。

朋友圈三条数据结构（设计理由：编号与待互动机制是为了让正文/AI 能稳定引用和感知义务）：
```
WxMomentPost（一条动态）
 ├─ id
 ├─ no（稳定编号）               ← 创建时 = 现有最大 no+1，注入正文显示 #no，永不改变（<like post="4"> 用它引用）
 ├─ contactId（作者）            ← 联系人 id 或 WX_ME("me")；【坑】用户自己 ≠ 空串
 ├─ text / createdAtMillis / fromAi / storyMessageId（来源楼层，""=非正文来源）
 ├─ images（配图）               ← WxMomentImage(id, prompt, path, status, error)，复用 WX_MEDIA_* 状态，最多 4 张
 ├─ likes（点赞者 id 列表）      ← 不记时间；重复点赞幂等
 ├─ comments                     ← WxMomentComment(id, authorId, text, replyToId, createdAtMillis, fromAi, storyMessageId, awaitingReply, no=动态内稳定序号)
 └─ awaitingInteractions（待互动）← 仅用户自己的动态：发出后 true，AI 或正文点赞/评论后清除
```
`awaitingReply`（待回复）仅标在用户于联系人动态下的评论上：动态**作者**回复后清除（作者回复才清，别人回复不清）；用户删掉评论或评论的动态，义务随之消失。

`timeSynced` 是 `nowMillis > 0` 的派生属性。`WechatViewModel.timeSync` 暴露四态：`UNSYNCED`（未同步，S0）→ `STALE`（最新正文楼层既没有标签、块里也拼不出完整时间，S1）/ `INFERRED`（最新楼层缺标签，但时钟已按其块内最晚完整时间推定，内容正常导入）→ `SYNCED`（正常，S2）。

`WxMessage` 要点：`senderId`（`me` 或联系人 id）、`type`（`WX_MSG_*` 九种）、`text`（文本/语音稿/媒体原始标签/引用的回复正文）、`inner`（文本消息的内心描写，2026-12-09 起，见第 7 节）、`amount`/`note`/`targetName`（红包转账定位的载荷）、`quoteSenderId`/`quoteSenderName`/`quoteText`、`createdAtMillis`、`fromAi`、`mediaStatus`/`mediaPath`/`posterPath`、`actionState`（红包领取/转账收退）。

`WechatSettings`（App 级，存扩展设置 `extensions/wechat/settings.json` 的 `settings` 键）分四组：
- 接口：`apiMode`（`main` 沿用主设置当前选中服务 / `custom` 独立 API——`customBaseUrl` + `customModel` 存设置 json，密钥存 SecretStore `wechat-custom-api-key`，按 openai-compatible 发请求；`customProviderId` 为废弃字段仅保数据兼容）、`temperature`、`maxTokens`（默认 20000）
- 提示词槽：六个槽（`WechatPromptSlot`：破限 / 单聊 / 群聊 / 正文微信 / AI 联系人 / 朋友圈）。存档只存用户自己的提示词 `promptPresets`（槽 id → `WechatPromptPreset(id, name, text)` 列表）、各槽选中的 id `promptSelection`、以及带档位的槽当前选的内置版本 `promptTiers`（槽 id → `WX_TIERS` 之一，见 7.5 节「内容版本」）；**内置默认文本不进存档**，升级后自动用新版。取文本一律走 `settings.promptText(slot)`：选中的自定义（文本非空）> 内置默认（按 `promptTiers` 取那一版）。「内容版本」单选的最后一次选择存 `contentTier`，只用于回显
- 手机全局：`worldBookCharLimit`、`includeStoryContext`、`historyMessageLimit`(40)、`storyInjectMaxMessages`(200)、`storyInjectMaxMoments`(10，注入正文的朋友圈上限)
- 仅作首次种子（之后读 `sessionSettings`）：`worldBookIds`、`worldBookExcludedEntries`、`storyContextFloors/Filter/FilterTags`
- 种子状态：`legacySessionSettingsMigrated`（提示词种子机制 `promptsInitialized` / `promptSeedVersion` 已随槽位改造删除；旧存档里的提示词文本字段按未知键忽略，不做迁移——模块发布前改的）

## 3. 存储与生命周期

- 文档：`<st-data 根>/wechat/<sessionId>.json`；删除会话 → 移到 `wechat/.deleted/`（`WechatStore.delete`），会话回来时 `restoreFromTrash` 自动恢复
- **手机跟随会话**（`WechatViewModel.bindTo`）：聊天页切会话，微信跟着换；没打开会话时兜底显示最近修改的会话。所以「微信页是空的」多半是当前/最近的会话是新建的，不是数据丢了
- 绑定时还会：迁入旧的 `wechat/default.json`（`adoptLegacyDefault`）、初始化 `sessionSettings`、把会话已不存在的手机移进回收站（`collectOrphanPhones`）、同步一次正文
- **会话设置继承**：同一角色卡新建会话时，`sessionSettings` 复制自该角色上一个会话，之后各走各的；提示词等仍是全局
- 会话删除：`ChatViewModel.onSessionDeleted` → `WechatViewModel.deletePhone`
- `WechatStore.update` 遇到读不出的文档会抛 `WechatDocumentUnreadable` 中止，不会用空文档覆盖

## 4. 手机侧请求链路

`generateReply(chatId)` → `WechatComms.replyToChat`：
1. 取手机数据、设置（`forSession` 把会话级世界书/过滤套到旧字段上）、provider
2. `systemPrompt` = 破限 + 单聊/群聊规则 + 【基本信息】+ 联系人人设 + 【世界设定】+ 【最近剧情】+ 【剧情背景】+ 【聊天记录】（见 `WechatPromptKit.buildChatSystemPrompt`）；user 轮 = 用户待回复的那几条（`latestUserMessages`）+ 格式提醒（`chatUserTurn`，把「时间标签 + `<wechat>` 块 + `</wechat>` 不能省略」放到模型最后读到的地方）
3. `runGeneration`（非流式，一次 system + 一次 user）
4. `WechatReplyParser` 解析 → `WechatReplyAssembler.messagesFromLines` → `appendReply` 落盘；配图/视频**后台逐张生成**（ViewModel 传 `mediaScope`，busy 锁在文字落地时即解除，期间可继续发消息/点下一次生成；每张落定回调刷新数据；不传 scope 则保持旧的同步等待语义）。模型漏写 `</wechat>`（或闭合写坏）时，有起始标签就把起始标签之后当块正文照常解析，裸块标签行丢弃，标签不会变成消息气泡
5. 时钟跟随本轮回复：手机轮的时间全部按共享时钟（`nowMillis`）解析，不碰系统时间；回复结束时间若晚于当前时钟则推进（**手机轮只进不退**，倒退只会来自正文标签变化）。行级戳超前时钟 6 小时内按原样保留（回复自然往后走几分钟），超过才回拨「昨天/去年」或钉回时钟。未同步（nowMillis=0）时直接拒绝生成，绝不把系统时间戳进剧情

要点：
- **发消息只存库不请求**（`sendMessage`），回复靠「生成回复」按钮或正文
- 世界书：常驻条目全带、关键词条目命中才带，再按 `worldBookCharLimit` 预算从高优先级保留；条目可在「世界书设置 → 选择条目」逐条勾选
- 剧情上下文：最近 N 层，按标签过滤（`all` / `inside` 只保留标签内 / `outside` 去掉标签内；标签**照用户填写的原样带括号**，如 `[img_Declare]`、`<dream_summary>`、`【正文】`），「只保留」时没匹配到的楼层整层不要；楼层里的微信块和朋友圈块会先被 `stripWechat` 去掉
- AI 联系人：入口在「我」页，一键生成；**联系人 id = 昵称**（用户要求，不加前缀；昵称恰好是 `me` 时用 `wxa-me`）；重新生成同名联系人保留其聊天，手动联系人永远保留，已有 AI 联系人时重新生成先弹确认；联系人消失时朋友圈的足迹级联清理（见第 6 节）

### 4.1 朋友圈的两个手机侧入口

共用背景块（`WechatPromptKit.buildMomentsSystemPrompt`）：破限 + 朋友圈提示词（`momentsPrompt` 槽）+ 联系人及人设（复用 `storyContacts`）+ 【朋友圈现状】（`injectText`，上限 `MOMENTS_FEED_LIMIT`=30）+ 世界书 + 【最近剧情】。两条都要求 `timeSynced`，未同步直接报错。

| 入口 | 触发 | user 轮指令 | 结果处理 |
|---|---|---|---|
| **刷新** `refreshMoments` | 朋友圈页下拉 | 挑 1~3 位此刻有内容可发的联系人发新动态（不必人人发），也可顺带给已有动态点赞评论 | 内容入库；`momentsRefreshedAt = 时钟`；时钟按时间标签只进不退；不累加 momentsUnread（只从页面触发） |
| **生成互动** `generateMomentInteractions` | 待互动条按钮 | 逐项列出待互动内容（`awaitingSummary`）：(a) 用户刚发的动态 → 挑合适联系人点赞/评论；(b) 用户在别人动态下的评论 → **该动态作者必须回复** | 入库并清除对应标记；没产生任何互动时报错提示可重试（标记保留） |

块解析为空（只有时间标签）是合法结果，不算失败；解析不出块才算 `parse_failed`。模型漏写 `</moments>`（或起始标签带属性）时，`extractMomentsBlocks` 回退取起始标签之后到结尾为块体，`stripWechat` 也把未闭合块剥掉，post/like/comment 照常解析。新动态的配图走共享的 `MediaGenerationRunner` 生图管线（`generateMomentMedia` / `retryMomentMedia`），**后台逐张生成、不阻塞请求返回**（2026-12-09 起，与聊天回复同规则）。

### 4.2 「+」面板：红包 / 转账 / AI 代发（2026-12-14 起；群红包统一拼手气 2026-12-16 起）

聊天窗口「＋」展开面板（`WxInputBar.plusContent`，与 emoji 面板互斥，返回键先关面板），三个入口：
- **红包 / 转账**：`sendRedpacket` / `sendTransfer` 手动发出，立即落库为我的消息（金额解析到分；钱包已初始化且零钱不足 → 拦截报错；未初始化不校验，初始化时 AI 会看到这些记录）。群聊转账多一个收款人选择（`targetName`）。领取/收退流程不变。
- **AI 代发** `composeForMe(chatId, instruction)`：按指令以「我」的身份生成要发出的消息并**直接入库**（不预览、不标记未读、**不推进手机时钟**；发完可长按编辑/删除；之后仍由用户点「生成回复」）。材料 = 破限 + `proxySend` 槽（新提示词槽，不分档）+ 基本信息（**含当前零钱**）+ 整窗聊天记录 + 对方人设 + 剧情/世界书（同回复请求，跟随会话设置）；user 轮 = 「【代发指令】」+ 指令。解析走 `WechatProxySendOps.fromLines`：只收「我」说的话（空发送人/我的昵称/「我」/{{user}}，替对方写的行丢弃）；图片**不看内容档位**（指令要了图就生图，后台逐张）；红包/转账金额无效或按批次累计超出零钱的那条丢弃，其余照发；丢弃明细经 skippedNotice 提示。生成期间输入栏上方显示「正在代写…」（`composingChatId`，与「生成回复」共用 busy 锁互斥）。

**群红包统一拼手气**（2026-12-16 起，设计见 `docs/WECHAT_GROUP_REDPACKET_DESIGN.md`）：
- `shares` 非空 = 拼手气（群聊，**不限发送人**）；为空 = 整额（单聊、旧数据）。群红包落库瞬间由 `messagesFromLines` → `packetShares` 随机拆份额（份数写行里 `金额元|份数|留言`，带「份/个」才认；没写 = 1 份，夹在群人数内）——联系人回复、正文楼层、AI 代发、我手发四条路都拆。
- 抢：AI 成员写 `[抢红包]名字…`（`actionsFromLines` 群聊分支取最新一条没抢完的，已抢过的人、{{user}} 跳过）；**我点红包领一份**（`claimByMe`：追加 `WxPacketClaim(WX_ME, …)`，领满标 `actionState = claimed`，插系统行「你领取了X的红包，抢到 n」；被抢完点开只插一次「X的红包已被抢完，你手慢了」）。同一回复「发红包 → 抢」能命中（`appendReply` 用带上新消息的窗口解析动作行）。
- 领取详情：点拼手气红包气泡（谁抢到多少、手气最佳）；我的结果（「你抢到 n」/「手慢了」）在列表上方。钱包只记我抢到的那一份；被抢完没份不列明细。
- 行尾状态（`moneyStateText`）按发送人区分：{{user}} 发的整额「待领取」、自己发的「{昵称}还没点开」；拼手气带份额与已抢名单，标「还没人抢 / 还剩 n 份 / 已抢完（，{昵称}没抢到）」。联系人转给联系人的转账不标状态。群窗口有没抢完的拼手气红包时，`CHAT_REPLY_FORMAT_REMINDER` 追加一句 `[抢红包]` 提醒（不进槽位，自存预设也生效）。

### 4.3 钱包初始化

`initializeWallet()`（「我」→ 钱包页）：基于【用户描述】+【联系人】+【微信里的收付款】（全部窗口的红包/转账行，最多 100 行）+ 剧情背景 + 【最近剧情】（跟随剧情上下文设置）+【世界设定】（跟随世界书设置），让模型输出 JSON（balance/totalAssets/debt 元、summary、history 5~15 条）。解析 `WechatWalletOps.parse`（宽松 JSON，balance 解不出=失败；totalAssets 缺失按 balance 兜底、debt 按 0；坏的历史条目丢弃，截 20 条）。落盘整体替换旧档案、记账起点推到此刻（重新初始化前起点后的消息变成「初始化前」，由新零钱兜住——材料里看得到它们）。内置规则是中文常量（同攻略分析，不进提示词槽、不走 i18n）。

## 5. 微信 → 正文（注入）

`WechatStoryBridge.storyWorldBook()` 生成一本世界书：id `__wechat_story`，一条条目 `rules`（`constant` + `enabled` + `ignoreBudget`、位置 ↓Char、`insertionOrder = 100000`），外加一个不落盘的 `tailPrompt`（时间标签提醒）。经 `GenerationRuntimeResolver(extraActiveWorldBooks = …)` 并入主聊天的世界书，**不受聊天里的世界书开关影响**。手机上没有联系人、没有群、朋友圈也空时不注入。

- `rules`（位置 ↓Char，角色定义之后、排在卡片世界书后面）：正文微信提示词，手机事实填进正文变量（见下表）
- 时间标签提醒（`WorldBook.tailPrompt`，**整个请求的最后一条消息**，2026-12-10 起；此前是 `time-tag` 条目，@D 深度 1）：起因：规则条目离生成点很远，模型写完长篇正文切到预设的附加格式段时偶发漏掉 `<CurrentDateTime>`，纯正文楼层尤其容易漏，手机就没法给楼层定时间。深度 1 不够的原因：预设开了 `squash_system_messages` 并用 `{{压缩相邻消息}}` 之类的脚本折叠聊天时，深度注入会被卷进折叠后的那条 assistant 消息中段，离生成点几万字，后面还压着深度 0 的世界书。所以改成在脚本全部跑完之后、发请求之前追加（`ChatGenerationCoordinator` 只给正文回复请求带上，脚本的总结/标题等后台请求不带；`ChatCompletionEvents.prepare` 追加，末尾是 assistant 预填时插在它前面）。提醒不经过提示词槽（用户自定义了正文提示词也照样带），讲「每次必有 / 纯正文也要写 / 微信块是什么、放在所有微信块之后（带两种情况的顺序示例） / 不早于聊天记录最晚一条」，格式与理由仍留在规则条目里。示例只写顺序、不写完整的 `<wechat>` 块，免得模型照抄出一个本轮不该有的块。`rules` 条目的三段结构：**时间标签（无条件，放最前 + 结尾自查）→ 微信内容取舍（有待回复/待互动必须写；没有则按剧情，整轮不写微信是正常的）→ 块格式**；示例里时间标签在最后一个块之后

内容 = 用户的「正文微信提示词」，其中的**正文变量**在注入时被替换（`WechatPromptKit.storyEntryContent` / `expandStoryMacros`）：

| 变量 | 内容 |
|---|---|
| `{{wxMe}}` | 用户的微信昵称 |
| `{{wxNow}}` | （已随时间模型改造移除——正文自己有 `CurrentDateTime`，不该被微信的钟反向污染） |
| `{{wxContacts}}` | 联系人 + 关系 + 人设（人设截 120 字） |
| `{{wxGroups}}` | 群 + 成员 |
| `{{wxChats}}` | 各窗口最近 `storyInjectMaxMessages` 条，行格式 `[月-日 时:分] [类型]昵称: 内容`；有待回复的窗口标「（最后 N 条是 xx 发出、尚未回复的消息）」 |
| `{{wxMoments}}` | 朋友圈现状（最近 `storyInjectMaxMoments` 条 + 所有带待互动标记的动态，见 7.5 节的渲染格式） |
| `{{wxStatus}}` | 以上全部拼成的【微信当前状态】整块（朋友圈非空时含「朋友圈现状：」段） |

提示词里一个变量都没写 → 自动把整块接在末尾（兼容旧文本）。`{{user}}` 等正则宏由主聊天引擎展开，桥不碰。

**预算**：世界书预算 = 最大上下文 tokens × 25%（`worldInfoBudgetFor`，预设没填时按 100 万算）。条目按 `insertionOrder` **降序**计入预算，微信这条排在最前，先吃预算；预算溢出后后面的普通条目全丢。所以「提示词设置」页实时显示「正文微信注入约 N tokens（世界书预算 M）」，N > M 标红。实测约 57 tokens/条消息。

## 6. 正文 → 手机（导入）

`WechatComms.syncWithStory` → `WechatReplyAssembler.mergeStory(data, messages)`（纯函数）：
- 每个正文楼层只读一次，按 `(楼层 id, 导入时的楼层时间)` 记在 `storyImports.floorTime`（2026-12-08 起，取代旧的正文 hash 规则）。重读触发条件**只有时间变化**：楼层时间被用户改了（含改动导致块内推定时间变化）、或时间标签被删（楼层已无时间 → 只撤回不再读）、或楼层被删/重生成后消失 → 先撤回它产生的全部内容再重读。**只改正文文字（时间没动）什么都不做**——哪怕微信侧这条已被用户改过；200 层扫描窗口之外的旧记录视为未变不撤回。旧 `contentHash` 数据会在升级后重导一次。重读时图片仍从上一轮结果回填（`reusePicture`/`reusePostPictures`）。设计定稿：只看时间、豁免开场白（3c 方案 a）
- 楼层里每个 `<wechat>` 块按 `chatName` 路由：`私聊` → 备名或昵称匹配的联系人（没有窗口就新建，窗口 id = 联系人 id）；`群聊` → 群名；没写类型先试联系人再试群。路由不到的块计入 `unrouted`，不误投，提示「有 N 个块没找到窗口」
- **时钟规则**（`scanStoryTime` + `mergeStory`，纯函数、有单测）：**楼层时间 = max(本楼最大的有效 `<CurrentDateTime>`，本楼块里能拼出的最晚完整时间)**。完整时间的来源（`latestBlockTime`）：微信块 `date=` + 行时分、行自带日期（年份借块的 `date`）、朋友圈的完整 `time`；朋友圈裸时分借同一楼微信块的日期，块没写 `date=` 不参与。从最新 AI 楼层往回扫，第一个**有时间的**楼层决定正文时间（无时间的楼层不挡扫描）；最新楼层两样都没有 = `STALE`，整层不导入（补上标签后重读）；只有块内时间可推 = `INFERRED`，内容照常导入、横幅注明时间是推定的。时钟迁移一次（退役系统时间种子）之后跟着正文时间走——**正文前进、倒退、甚至退到「无」都照跟**；正文时间没动时保留手机自己走到的时间（手动设置的时间不会被冲掉）
- 用户手动设置时间：横幅/时钟头的「手动设置时间」对话框，格式 `yyyy-MM-dd HH:mm`（也收 `/`），填错红框报错不关对话框；正文下次给出**不同**时间时以正文为准（可能回拨，对话框里有提示）
- **朋友圈导入**：有时间的楼层（标签或块内推得，见时钟规则）里的 `<moments>` 块用 `WechatMomentsOps.applyMomentsBlocks` 合并，`clock = 该楼层的合成时间`、`earliest = 0`（正文楼层的时间下界不钳到刷新水位）；产生的动态/评论/点赞记进 `WxStoryImport` 三字段；楼层重生成 → 先撤回再重读（撤评论连带其回复；同提示词的图片从上一轮读取的结果里拿回，不重跑生图）；新增动态累加 `momentsUnread`。多楼层导入时用 `feedMoments` 变量贯穿楼层循环——**后面的楼层可以互动前面楼层刚发的动态**，但同一楼层的规则见 7.5 节硬规则。被跳过的行（作者不是联系人、或替 `{{user}}` 互动）以明细计入提示：`「名字」给 #N 的点赞` 这类，常驻横幅、点击消失
- **联系人变动的级联清理**（`WechatMomentsOps.cleanupRemovedContacts`，`replaceAiContacts` 和 `deleteContact` 都接）：被删联系人的动态（连带评论）、他在别人动态下的点赞和评论一并删除，对被删评论的回复也级联删；导入记账同步擦除防止楼层重读带回。被拉黑的联系人：已有动态保留，但不再产生新互动（合并时名字过滤）
- 回到微信前台、正文流式结束 800ms 后、进入微信页时各同步一次；非当前窗口有新消息 → 未读 + 顶部横幅（5 秒自动消失，点击跳转）。**联系人回复**（微信里点「生成回复」）落地时人不在该窗口（已退回列表或切走）也计未读红点并发同样的顶部横幅；看着窗口来的算已读、不打扰

**时间模型的设计理由**（原时间同步文档的决策，改代码前别推翻）：角色卡时间线与真实时间无关，旧版把微信时钟种子取系统时间并注入正文「不能早于它」，实测剧情在 2025-10 而时钟 2026-12、差 13 个月，正文标签被「只进不退」丢弃。所以：D1 初始为空、未同步只读；D2 允许手动设置但正文下次给时间以正文为准；D3 最新楼层缺标签用前一轮的（S1）；D4 无标签楼层不注入剧情上下文、块不导入不记账（补上标签后重读）；D5 允许回拨（删楼层/重生成时时钟跟着退、该楼层导入的内容撤回）；D6 正文不接收微信时间（`{{wxNow}}` 已删），靠聊天记录每行自带时间自行判断。老数据迁移靠 `clockMigrated`：首次同步无条件对齐一次（正文无标签就是 0 → 回 S0），退役系统时间种子。
**2026-12-07 修订**：D3/D4 的「缺标签整层不导入」放宽为「块内最晚完整时间顶上」（INFERRED，内容照常导入）——微信块自带 `date=`，`date+时分` 就能拼出完整时间，整层丢弃太伤；楼层时间一律取标签与块内时间的最大值。D4 的「两样都没有才整层跳过」和其余决策不变。代价：块内写错时分（如 `01:12` 写成 `13:12`）会把时钟带偏，靠下一楼标签纠正。
**2026-12-08 补漏**：D4 的「不注入剧情上下文」同步放宽——`WechatPromptKit.storyLines` 原先仍按「有没有标签」过滤，推定楼层（INFERRED）的正文进不了微信请求的【最近剧情】；现在与导入同一口径：标签或块内时间有其一就保留正文，两样都没有才整层跳过。
**2026-12-08 跨午夜块修正**：模型常把块的 `date=` 写成入夜那天、行时分却已过午夜（`date="10-30"` 配 `[00:03]`），整块落在它所回复消息的前一天。导入时 `midnightShiftMs` 判定：块首行带日期时间早于窗口最后一条、**且**加一天后落在 [最后一条, 楼层时间] 区间内，整块带戳行平移一天；倒叙块（平移后仍早于最后一条）不动。

## 7. 回复格式（现行）

手机和正文共用时间标签，**解析器位置不限（提示词要求正文写在所有块之后）**；正文楼层缺它时，块内最晚的完整时间会顶上（时钟标记为 INFERRED 推定），两样都没有的楼层整层不导入：
```
<CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>
```
解析器容忍 `current_time` / `currenttime`、`/` 或 `-` 分隔的日期、可选秒；年份早于 2001 或不是真实日期视为没有。

微信块：
```
<wechat date="yyyy-mm-dd" chatType="私聊|群聊" chatName="窗口名">
[HH:mm] [类型]发送人: 内容
</wechat>
```
| 类型 | 内容写法 |
|---|---|
| `[文本]` | 直接写（可夹 emoji）；后面可以跟 `[内心]心里话`（见下） |
| `[语音]` | 只写说出口的话并写全标点（句中 `，`、句末 `。？！`、迟疑 `……`、拖长 `——`、拖尾 `～`；顿号/冒号/分号写成 `，`，禁 `...`/半角 `~`/堆叠）；不带 emoji、星号动作、引号、说话人前缀或语气说明；括号里只允许写语气（如 `（轻声）`），不写角色动作（App 显示时长 = 字数/4 秒，点击展开文字并合成播放） |
| `[图片]` | `[img_Declare]图片的中文简述[/img_Declare][image]英文提示词[/image]`（简述可省；没包标签的裸提示词、`[img]…[/img]` 也收） |
| `[视频]` | `[video_Declare]视频的中文简述[/video_Declare][video]英文提示词[/video]` |
| `[红包]` | `金额元\|留言`；群聊拼手气 `金额元\|份数\|留言`（份数带「份/个」，可省 = 1 份） |
| `[转账]` | `金额元\|说明`，群里转给别人写 `收款人\|金额元\|说明` |
| `[定位]` | `地点\|地址` |
| `[引用]` | `被引用人: 原话\|回复` |

2026-12-14 起「我」也能发红包/转账（聊天窗口「＋」面板，见 4.2 节），消息结构与上表同源；AI 代发的输出不走 `<wechat>` 块，每行一条「`[类型]我: 内容`」（`WechatProxySendOps` 强制归为「我」的消息）。

`chatType`/`chatName` 属性是用户坚持保留的：正文里的块必须自带窗口信息才能路由。正文一次回复可以带多个块。单聊/群聊提示词里对三个属性有逐项说明和完整示例。

**媒体只认一种写法**（2026-12-09 起）：微信是公共平台，不绑定某一本世界书，解析端不再折叠 `[图片]（中文描述）（英文提示词）` 这类记法——除上面的 app 格式外，`[图片]` 行的内容原样当提示词。简述（Declare，与主聊天 media-auto-generation 的 `[img_Declare]` 同一名法）解析后单独存 `WxMessage.declare`，不进 `text`、不进生图提示词；聊天气泡/朋友圈格右下角的「简述」角标点开大图查看器看全文。楼层重读时只有类型和提示词决定是否复用旧图，只改简述不重跑 ComfyUI。

**内心描写**（2026-12-09 起）：文本消息说出口的话后面跟 `说出口的话[内心]没说出口的话`，只教给 `[文本]`——口是心非或情绪起伏大才写，一轮最多 1~2 条，不能单独成条。解析（`splitInnerThought`）认 `[内心]`/`[内心描写]`/`[内心独白]`/`[心声]`/`[OS]`/`[内心：`/`（内心：` 各写法，剥习惯性 `[/内心]`；内心自成一行时并入上一条**同发送人**的文本消息（名字对不上、或前面没有文本消息则整行丢弃）；一轮硬上限 2 条（`MAX_INNER_PER_REPLY`，超出只留说出口的话，标记也剥掉）。语音/引用行里的 `[内心]` 原样保留不解析。存 `WxMessage.inner` 独立字段：列表预览、横幅、引用摘要都只读 `text` 不外泄。气泡默认折叠（下方灰色思考泡+「内心」标记），点气泡展开（虚线下淡色斜体），编辑对话框有选填内心栏（清空即删）；展开状态按消息 id 记在窗口级，离开窗口恢复折叠。`formatHistory` 回灌拼回 `内容[内心]心里话`（只对文本消息），模型记得自己上次的口是心非。约束：只解析 AI 发的消息，「我」发的消息不解析；群聊规则是成员看不见彼此的内心，正文规则是 {{user}} 和别的角色不能像是听见了它。

**不催睡**（2026-12-10 起）：用户反馈联系人一到晚上就催睡觉、拿晚安收尾，九、十点也催，扫兴。成因不在提示词（没有任何一句提睡觉），是模型的习惯：训练出来的「夜间 = 关心作息」套路，加上「晚安」是给一轮回复收尾最省事的办法；微信时钟一晚上停在深夜不动，每轮都在触发。处理分四层：
- 单聊/群聊第 12 条（`NO_NAG_RULE`，三个内容版本共用）：纠正它的假设（{{user}} 习惯晚睡，夜里正是聊天的时候）→ 禁令（「早点睡」「早点休息」「不许熬夜」「去睡吧」一句不说，人设再体贴也不说；自己也不动不动说困）→ 唯一例外（{{user}} 自己说要睡了或结束话题才道晚安，仍然不叮嘱；剧情里明早有要紧事最多提一句）→ 替代做法（一轮结尾留钩子不替对话收尾；想表现在乎换成吃醋、占有欲、撒娇）
- 同一禁令的短版放进 `CHAT_REPLY_FORMAT_REMINDER`（user 轮末尾，模型动笔前最后读到的位置；不属于任何提示词槽，选了自定义提示词也生效）
- 正文微信提示词【二】第 5 条、朋友圈提示词第 5 条（评论里不催）
- 示例不再示范错误的东西：去掉送客话（「你先忙」「你忙你的吧」）和累垮的角色（「累死了」、`tired`）——一个深夜累瘫的角色，下一步就是去睡

只能压到很低，不是硬闸门；实测仍有漏网再考虑解析器兜底（会改模型原话，暂不做）。

**历史回灌**（`formatHistory` / 朋友圈现状 `injectText` 共用 `mediaHistoryText`）：简述永远完整；提示词只对本次请求里最新的 2 个图片/视频（`HISTORY_FULL_MEDIA_COUNT`）保留全文，更早的截前 80 字加 `…`，没有提示词显示 `（已发送）`。

手机提示词可用宏：`{{user}}`（微信昵称）、`{{chatName}}`、`{{chatType}}`、`{{date}}`、`{{now}}`/`{{time}}`、`{{members}}`。

### 7.5 朋友圈块（`<moments>`）

手机侧请求（刷新/生成互动）和正文共用同一个块格式，解析器只有一个（`extractMomentsBlocks`，先剥 think 和时间标签）。动态和评论都带数字 id，**同一次回复可以对自己新发的动态点赞、评论、回复**，互动紧跟所属动态：
```
<moments>
<post id="7" author="江棠阿姨" time="2026-12-05 22:10">下班了，一杯酒[img_Declare]吧台上的威士忌[/img_Declare][image]英文提示词1[/image][video_Declare]车流[/video_Declare][video]英文视频提示词[/video]</post>
<like post="7" by="林芝夏"/>
<comment id="7.1" post="7" by="林芝夏" time="22:15">又喝上了</comment>
<comment id="7.2" post="7" by="江棠阿姨" time="22:16" replyTo="7.1">就一杯</comment>
<like post="4" by="林芝夏"/>
<comment id="4.3" post="4" by="林芝夏" time="22:20" replyTo="4.2">周末同去</comment>
</moments>
```
- id 规则：动态 id 是它的编号——已有的用快照里 `#` 后的数字，**新发的由快照末尾预先告知起始编号**（`injectText` 表头「本次新发的动态编号从 #几 起」），依次递增；评论 id 是「动态编号.序号」，接着该动态下已有序号往后排。`post`/`replyTo` 一律写 id，全部是数字
- `author`/`by` 只能是联系人名单里的名字（按 displayName 或昵称匹配；**AI 不替用户发动态/点赞/评论**，且联系人不能赞自己的动态）；匹配不到整行丢弃计 `unrouted`
- 解析顺序：**① 建全部新动态 → ② 点赞 → ③ 评论（按书写顺序）**。引用解析优先级：本批次声明的 id > 已有动态编号 > 新动态真实编号；声明的 id 写错时入库用真实编号、声明作为别名保留，模型自己的 `replyTo` 仍能命中；`replyTo` 落空的评论保留为普通评论（只丢回复关系）
- `time` 缺省取时钟；`yyyy-MM-dd HH:mm` 或 `HH:mm`（同日）。钳制（只钉正、不丢弃）：动态 ∈ [刷新水位(手机侧)/不钳(正文), 时钟]，**没有聊天的「超前即昨天」解读，超前一律钳到 now**；评论 ≥ max(所属动态时间，被回复评论时间，同动态下本批次上一条评论时间)，≤ 时钟
- 评论稳定序号：`WxMomentComment.no` 按动态内递增（删除留空洞不重排），`injectText`/`awaitingSummary` 的标签用真实序号；旧数据 `no = 0` 在读取时按位置补号（`withCommentNos`，`WechatStore` 读路径接线）
- 上限：单次最多 5 条新动态（`MAX_NEW_POSTS_PER_REPLY`）、4 个图/视频（`MAX_IMAGES_PER_POST`）、动态总量 200 条（`MAX_POSTS`）
- 动态配图/视频（2026-12-09 起）：与聊天同一种写法，写在动态文字后面——`[img_Declare]简述[/img_Declare][image]提示词[/image]`、`[video_Declare]简述[/video_Declare][video]提示词[/video]`，解析器 `parseInlineMedia` 把它们取出，剩下的文字是动态正文；**动态必须有文字，只有图没有文字的整条丢弃**。内置提示词要求每条动态配 1~3 个不等（代码上限仍是 4），多个**一组接一组直接挨着写、不需要分隔符**；中文描述要求写全画面（人物是谁、发型发色、穿着与暴露程度、在做什么、表情神态；纯风景/宠物/物品写画面本身，40~80 字），英文提示词同样把要素写全——app 靠它生成图，写得笼统人就面目模糊；聊天窗口的 `[图片]`/`[视频]` 规则同此要求。模型照旧习惯在两组之间写的 `|`/`｜` 会被解析器丢弃，不进动态文字。朋友圈由此支持视频（`WxMomentImage.type/format/posterPath`）。旧的 `images="a|b"` 属性仍解析（老的自定义提示词可能还在写），内置提示词已不再提它
- 义务清结：互动落在 `contactId == WX_ME` 的动态上 → 清 `awaitingInteractions`；动态**作者**回复用户评论（`replyTo` 命中且作者 = 动态作者；作者无 replyTo 直接评论且有待回复评论时也按回复处理）→ 清该评论 `awaitingReply`
- 提示词槽改造（2026-12-08，取代旧的「内置文本复制进存档 + 恢复默认 + 种子轮次」）：内置默认只读、随版本更新；每个槽有下拉框选「默认」或自己的某一条，「新增」建空白一条、「复制」拷贝当前这版再改、「删除」只对自定义可用（有确认），自定义的标题就是下拉框里显示的名字。所有改动点「保存」后生效。朋友圈提示词与正文微信提示词的协议变更今后直接改内置文本即可
- 内容版本（2026-12-09 起）：单聊、群聊、正文、朋友圈四个槽的内置文本各有**文字版 / 生图版 / 视频版**三版（`WX_TIERS`）——文字版六种消息类型不教图视频，生图版只教 `[图片]`，视频版只教 `[视频]`；默认文字版（新装与老数据都是）。原因：激活的 ComfyUI 预设一次只能产一种文件（`MediaGenerationRunner` 只用 mediaType 选超时，产出类型由 workflow 决定），旧默认「图视频都教」必有一边产出类型错位。设置入口：「提示词设置」页顶部「内容版本」三选一（一键把四格全换成那版，自定义提示词被换下不删除，选择记 `contentTier` + `promptTiers`），每格选择单里也可单独换；选择用新的 `WxActionSheet`（微信式底部弹出选择单，取代该页原来的 WxDarkMenu 浮层）。运行时配套（`tierShows`/`tierAllows`）：聊天解析（`messagesFromLines`）、朋友圈块应用（`applyMomentsBlocks`）、正文导入（`mergeStory`）按各槽档位把越界的媒体降级/丢弃——聊天里降成文字消息（内容用中文简述）、朋友圈里直接丢弃（动态必须有文字，纯媒体动态本就被解析器丢弃）；聊天记录回灌（`formatHistory`/`mediaHistoryText`/`injectText`）里档位外的媒体行只留「（简述）」不带标签，不给模型可模仿的写法。档位只作用于内置文本；选了自定义提示词的槽，档位仍约束媒体降级与历史回灌

`{{wxMoments}}` 渲染格式（`WechatMomentsOps.injectText`）：
```
朋友圈（最近 N 条，# 后的编号供你引用；本次新发的动态编号从 #6 起）：
#5 zyy 2026-12-05 23:40：今天生日过得真好
（zyy 刚发的动态，还没有人评论点赞）
#4 江棠阿姨 2026-12-05 22:10：下班了，一杯酒 [图片: a glass of whisky…]
赞：林芝夏、zyy
评论：
4.1 林芝夏 22:15: 又喝上了
4.2 江棠阿姨 22:16 回复 林芝夏: 就一杯
4.3 zyy 23:50: 生日快乐姐（江棠阿姨 尚未回复）
```
待互动的动态即使超出条数上限也必带（正文不知道要回应谁就没人回应）。生成互动的 user 轮用 `awaitingSummary`（同样的义务清单）。朋友圈提示词（`momentsPrompt` 槽）可用自己的宏组：`{{user}}`、`{{contacts}}`、`{{moments}}`、`{{now}}`、`{{lastRefresh}}`——与正文变量表分开。

## 8. 界面现状

- **聊天列表**：顶部时钟头（S2 灰色居中「微信时间 …」；S0/S1/INFERRED 是横幅——S0「微信时间未同步：先回正文聊一轮…」、S1「最新一条正文回复没有时间标签，微信时间停留在 …」（均带「手动设置时间 / 重新同步」），INFERRED「…微信时间按其中最后一条消息推定为 …」）、置顶排序、未读徽标（头像右上角、白描边、压角露出 3dp）、橙色「待回复 N」、底栏未读角标。**页面切换是微信式推入过渡**（`WxSlideOver`：280ms 右侧滑入/滑出）：聊天窗口、朋友圈、「我」页五个子页、世界书条目页、剧情预览都走它
- **聊天窗口**：同款时钟头；S0 时输入框禁用（提示「时间未同步，暂时不能发消息」），生成回复按钮同样拒绝；有待回复消息时底部橙色条 + 绿色「生成回复」，生成中橙条文字换成「对方正在输入…」、按钮位换成转圈（不可再点），列表底部出现对方侧「输入中」气泡（头像 + 三个跳动小点），并自动滚到该气泡；**新消息逐条揭示**——进窗口带着未读时从「总数 − 未读」开始每 0.9~1.5s 随机放出一条，看着窗口时新到达的同样逐条播（纯显示层，数据始终整批入库）；每轮联系人回复下方显示完整时间 `yyyy-MM-dd HH:mm`，首条或间隔 ≥5 分钟有居中的完整时间线（回复上方不重复）；**内心折叠**：带内心描写的文本气泡默认只显示正文，下方灰色思考泡+「内心」小字标记，点气泡展开（180ms 动画，虚线下淡色斜体显示没说出口的话），再点收起；长按菜单/多选/引用不受影响
- **手动设置时间对话框**：输入框 + 校验（错误红框不关窗）+ 回拨提示；列表页和聊天窗口都能开
- **长按气泡** → 真微信样式深色横条菜单（`WxBubbleMenu`：贴气泡上方、自己右对齐/对方左对齐、指向三角、折行、气泡加深为选中态）：引用 / 编辑（仅文本、语音、引用类）/ 多选 / 删除（红）。**多选**：勾选框在头像对侧、顶栏「已选 N 项」、底部删除操作条（确认后逐条 `deleteMessage`，导入消息同步清 `storyImports` 记录不导回）。AI 生成的消息也可编辑删除；来自正文楼层的消息只在楼层**时间**变化时撤回重读（见第 6 节）
- **全局横幅**：不在微信 tab 时，新单聊/群聊消息与朋友圈生成成功走 app 根层的 `WxGlobalBannerHost`（微信样式 `WxBanner`，5 秒自动消失，队列 FIFO、同聊天合并计数）；点聊天横幅跳微信开窗、点朋友圈横幅跳微信进朋友圈。人在微信 tab 时聊天新消息仍走页内横幅；朋友圈横幅页内也渲染同款
- **遮罩**：App 设置「使用微信」总开关关闭 → 整页 `WxBlockMask`（去设置按钮）；没有打开任何正文对话 → 整页遮罩提示先打开对话（不再回退显示最近会话的手机）。开关闸门三处：`WechatStoryBridge` 不注入、`WechatComms` 全部入口不请求（在途结果落盘前丢弃 = 数据冻结）、重开时 `resyncStory()` 补读关闭期间的楼层
- **我页**：头像（上传裁剪或 8 个内置默认头像，`builtin:<n>` 存 `avatarPath`，`WxMeAvatar` 统一解析：builtin → 上传文件 → 角色卡图 → 首字）、角色描述（留空继承当前聊天选中的 persona，填了永久覆盖；继承源已从「第一个 persona」改为正文聊天选中的）、**钱包**（2026-12-14 起，`WechatWalletPage.kt`：绿卡显示零钱/总资产/负债——点数字手改，零钱改的是基数；AI 初始化/重新初始化（重新有确认）；收支明细 = 全部窗口红包转账的推导行 + AI 初始化的历史，时间倒序、无时间排最后，未计账的（待领取/已退还/初始历史）灰色；入口行副标题显示「零钱 ¥x」或「资产未初始化」）、AI 生成联系人（入口行转圈，完成/失败弹窗，切出微信暂存回来即弹）、API 设置、提示词设置（顶部「内容版本」三选一 + 每槽选择单（`WxActionSheet`，底部弹出）；正文栏下方列了变量并显示朋友圈注入条数输入框，注入条数下方显示 token 与预算，随档位变化）、世界书设置、剧情上下文（带过滤预览）
- **发现页**：「朋友圈」入口行，有未看动态时红点（`momentsUnread`）
- **朋友圈页**（`WechatMomentsPage.kt`）：深色顶栏（返回 + 相机=发布，S0 时置灰）、封面头（用户角色卡头像+昵称）、`PullToRefreshBox` 下拉刷新、橙色待互动条（「N 处待互动」+「生成互动」）、动态卡片（头像/蓝名字/文字/92dp 图片网格——pending spinner、error 点击重试、done 点开 `MediaLightbox`/完整时间 `yyyy-MM-dd HH:mm`/心形点赞切换/评论气泡按钮 → 底部行内输入框带「回复 X」提示）、灰色赞+评论块（评论行「名字 回复 名字：内容」，待回复的标橙色「待回复」）、长按动态/评论 → 深色菜单（编辑/删除，AI 和用户的都可，删除带确认并级联）、S0/S1 沿用时间横幅（S0 整页只读：相机置灰、下拉不请求、互动按钮禁用）；进页面清 `momentsUnread`
- **攻略进度**（`WechatRelationshipPage.kt`，设计文档 `WECHAT_RELATIONSHIP_DESIGN.md` + `WECHAT_RELATIONSHIP_V2_DESIGN.md`）：只给用户看的 AI 关系分析（手动或自动触发），**任何提示词管道不读 `relationships` / `relLogs`**（单测守 markers）。入口四处：通讯录顶部「攻略总览」cell、聊天窗口 ⋯ 菜单「攻略进度」（单聊）、联系人资料对话框的「攻略进度」行、通讯录联系人行尾 `♥ 百分比`（有新进展变橙）。屏幕级 `WxSlideOver` 四层：总览 → 分析设置（总览 ⋯）→ 详情 → 上下文预览（详情 ⋯），back 逐层退（设置页最优先关）。详情页：进度环（总进度 = 心 60% + 身 40%；已攻略 = 身心各自 ≥ 90）、四维分项、纪念日时间线（上限 50）、页脚依据 + 重新分析、底部「分析记录」分组（`WxRelLog`，最近 20 条：时间 · 手动/自动 · 成功/失败 · 结果，存档上限 100，联系人删除不清理）；详情页进入后 400ms 内忽略分析按钮点击（资料对话框关窗 + 页面滑入同帧的点击穿透防护）。⋯ 菜单：重新分析 / 上下文预览 / 清除分析。**上下文预览**与正式请求同一条拼装路径（`relationshipMaterial`），三段展示：正文（跟随「我」页剧情上下文的层数/标签过滤，预算 36000 字超出从最新往回装）/ 世界书（与联系人生成同口径）/ 微信内容（单聊 + TA 所在群的整窗记录 + 朋友圈足迹）。**材料**：资料 + 单聊（300）+ 群聊（TA 在的每个群 200 条）+ 朋友圈足迹（20）+ 正文 + 世界书。**纪念日两模式**（设置开关，默认增量）：增量 = 请求注入【已知纪念日】、AI 只输出新节点、落盘按 (标题, 时间) 去重合并，超 50 先丢时间不详再丢最旧；全量 = 不注入、AI 输出全部并替换。**攻略分析设置页**（总览 ⋯）：自动分析（手动 / 每 N 层——正文每新增 N 层自动重跑**已分析过的**联系人，触发点在 `syncStory` 末尾与分析完成回调，单飞由 `analyzingContactId` 守卫）、单聊/群聊/足迹注入条数、分析温度（直接用，不再钳聊天温度）、纪念日全量替换开关；改动防抖落盘。新增调色板 token `Wx.heart`（爱心粉）。**未实测（要真实 LLM 轮次）**：分析全链路的新材料段实际效果、增量/全量里程碑落盘、自动分析实跑、日志成功/失败条目——设置页、预览、back 链、记录分组已装机验证（2026-12-14）。

## 9. 约定与坑

**提示词种子**：内置文本只在首次写进设置槽（`promptsInitialized`），之后槽里的文本算用户的，内置默认更新**不会覆盖**。用户侧靠「恢复默认」；新增槽靠 `promptSeedVersion` 加轮次（轮 1=storyWechatPrompt，轮 2=momentsPrompt，当前 2）。设置槽为空时运行时回退内置默认。调试设备上想重看新默认：只清空对应槽不够，还要把 `promptsInitialized` 置 false、`promptSeedVersion` 归零，**不要删整个 settings.json**（会丢世界书勾选）。

**朋友圈实现时修掉的三个坑**（测试覆盖了，改代码别退回去）：①用户动态/评论的 `contactId` 是 `WX_ME`("me") 不是空串——判断「用户自己的动态」要用 `== WX_ME`，`isBlank()` 永远不成立（曾导致待互动标记清不掉、自己动态下评论误标待回复）；②`replyTo` 写的是**用户昵称**，用户不在联系人表里，普通 `contactOf` 解析不到——要用 `targetIdOf`（昵称 → WX_ME）；③昵称为空时 `momentAuthorName` 回退显示 `wx_me_default_nickname`（「我」），不是英文 "User"。Kotlin 2.1 的坑：`run {}`/lambda 里不能 `break`/`continue`（2.2 才有），循环里直接用 `if (x == null) { …; continue }`。

**i18n**：四语言同步。词条在 `_i18n/wechat.tsv`（`键\t中文`）和 `_i18n/translations.tsv`（`键\ten\tja\tko`），键前缀 `wx_`；跑 `python tools/i18n_consolidate.py` 生成 `strings.xml` ×4 和 `S.kt`（生成文件不要手改）。`&` 等保持原字符。Composable 里 `stringResource`，纯类里 `UiStrings.get(S.x)`，composable 文件的 lambda 里先 hoist `LocalContext.current`。

**「+」面板与钱包实现时实炸的两个坑**（2026-12-14，改代码别退回去）：①`WxSubPage` 的内容列**自带 `verticalScroll`**——子页内容再套 `verticalScroll` / 可滚动容器会直接崩溃（"infinity maximum height constraints"，钱包页首版实炸）；子页只管往里铺 `Column(Modifier.fillMaxWidth())`。②微信色板 `Wx.brand / Wx.red / Wx.fg0` 等都是 `@Composable get()`，**纯函数里取不了色**——数据行里存类别枚举，画的时候在 Composable 里再取色（钱包明细行的 `WalletRowTone` 就是这么做的）。

**改代码的手法**：长片段用 Python 脚本做精确匹配替换（`assert s.count(old) == 1`），脚本放在 `F:/ai/tellev/dev-env/wx-dbg/`。两个实炸过的坑：bash heredoc 传 Python 时 `\\` 会被折叠成 `\`（含反斜杠的脚本改用 Write 工具写成文件再跑）；Kotlin 的 `//` 注释不要放进 heredoc 脚本。控制台是 GBK，打印中文会乱码，中文输出落到文件再读。

**构建与测试**：
```bash
export JAVA_HOME="F:/ai/tellev/dev-env/jdk/jdk-17.0.13+11" GRADLE_USER_HOME="F:/ai/tellev/dev-env/gradle-home"
"F:/ai/tellev/dev-env/gradle-dist/gradle-8.11.1/bin/gradle.bat" :app:testMvuValidationUnitTest --tests "app.tellev.core.wechat.*"
… :app:testMvuValidationUnitTest      # 全量；CreationViewModelPersistenceTest 是已知 flaky，单跑即绿
… :app:assembleDebug && adb install -r app/build/outputs/apk/debug/app-debug.apk
```
包名 `app.tellev.debug`。模拟器 `PixelTest`（`F:/ai/tellev/dev-env/avd/`），adb 在 `F:/android-sdk/platform-tools/`。

**adb 操作**：`input text` 遇空格截断；长按 = `input swipe X Y X Y 900`；截图 `exec-out screencap -p`；读应用私有文件用 `adb shell "run-as app.tellev.debug cat <path>"` 再重定向到文件（别用 subprocess 传引号）。

**调试设备数据**：改设备上用户的微信数据前先确认；自己发的测试消息测完删掉。

## 10. 模拟器当前状态（2026-12-06，时间模型+朋友圈验收后）

- 提示词槽改造后存档不再存内置文本，「正文微信提示词」等六个槽一律默认选中「默认」（2026-12-08）
- 角色卡「熟女双人的夜恋」下有十几个同名会话；有微信数据的是 `sess-d6f8462a-…`（会话列表第 6 个，验收时删了一个测试会话），其余几个空会话各有一部空手机
- `sess-d6f8462a` 的手机已完成时钟迁移：剧情时间 2025-10-23 19:12（旧消息当年按系统时间 2026-12 记，正好是时间模型解决的那类错位）；验收时的改动（标签增删/改时间）都已恢复原状，仅消息 id 因楼层重读而重新生成过、江棠阿姨窗口残留 6 条未读
- 验收中删掉的测试会话 `sess-bcf7ee46`（含其手机 JSON）已清理
- **朋友圈快验**（2026-12-06，装 debug 包）：在会话列表第一个的空手机上做的——入口红点行、页面渲染（封面头像取会话角色卡）、发布对话框（空文本置灰）、发布→待互动条、点赞切换、长按菜单、级联删除，全部通过；两条测试动态已删除，数据干净。该手机无联系人，刷新/生成互动/正文 `<moments>` 导入没走通（见 §12）

## 11. 接口速查

**WechatViewModel（公开）**
- 绑定与同步：`bindTo(session)`、`onStoryChanged(session)`、`resyncStory()`、`deletePhone(sessionId)`
- 状态流：`data`、`settings`、`busyChatId`、`busyMoments`、`error`、`generatingContacts`、`openChatId`、`notice`、`timeSync`（三态时钟状态）、`sessionInfo`、`setTimeManually(millis)`
- 聊天：`openChat`、`closeChat`、`openSingleChat(contactId, onOpened)`、`sendMessage(chatId, text, quote?, quoteText?)`、`editMessage`、`deleteMessage`、`generateReply(chatId)`、`retryMedia`、`claimRedpacket`、`answerTransfer`、`deleteChat`、「+」面板：`sendRedpacket(chatId, amount, note)` / `sendTransfer(chatId, amount, note, targetName)` / `composeForMe(chatId, instruction)`（状态流 `composingChatId`）
- 联系人：`saveContact`、`deleteContact`、`createGroup`、`regenerateContacts`、`setNickname`
- 朋友圈：`markMomentsSeen()`、`publishMoment(text)`、`toggleMomentLike(postId)`、`commentMoment(postId, text, replyTo?)`、`editMomentPost` / `deleteMomentPost` / `editMomentComment` / `deleteMomentComment`、`refreshMoments()`、`generateMomentInteractions()`（无互动报 `wx_moments_no_interaction`）、`retryMomentMedia(postId, imageId)`；companion `newMomentPostId()` / `newMomentCommentId()`
- 设置：`saveSettings`、`listWorldBookOptions`、`updateSessionSettings`、`setWorldEntryExcluded`、`storyContextSizes`、`storyPreview`、`listProviderOptions`
- 钱包：`initializeWallet()`（状态流 `initializingWallet`）、`editWallet(field, amount)`（`WalletField.BALANCE/ASSETS/DEBT`，零钱改的是基数）
- 构造参数 `storyWorldInfoBudget: () -> Int?`（预算标红用）

**纯函数入口（都在 object 里，可直接单测）**
- `WechatReplyAssembler`：`messagesFromLines`、`mergeStory`（返回 `StoryMerge(data, changed, addedPerChat, unrouted, media, momentMedia, unroutedMoments)`）、`routeBlock`、`scanStoryTime`（返回 `StoryTimeScan(latestTag, latestFloorHasTag, floorTimes, untagged)`，只扫最新 200 个 AI 楼层）、`userMessage`、`editedMessage`、`deletedMessage`
- `WechatMomentsOps`：常量 `MAX_POSTS`(200)/`MAX_IMAGES_PER_POST`(4)/`MAX_NEW_POSTS_PER_REPLY`(5)、`nextNo`、`awaitingCount`、`applyMomentsBlocks`（返回 `MomentApply`，含 created 三列表供记账）、`resolveMomentTime`、用户操作 `userPost`/`toggleMyLike`/`userComment`/`editedPost`/`deletedPost`/`editedComment`/`deletedComment`、`cleanupRemovedContacts`、`injectText(data, maxMoments)`、`awaitingSummary`
- `WechatReplyParser`：`extractReplyBlock` / `extractReplyBlocks`、`parseLines` / `parseBlock`、`extractMomentsBlocks`（`MomentsBlock(posts, likes, comments)`）、`extractCurrentTime`、`stripWechat`（同时剥 `<moments>`）、`parseContacts`、`resolveMessageTime`
- `WechatProxySendOps`（AI 代发）：`fromLines(chat, data, lines, clock)` → `Outcome(messages, dropped)`（`DropReason.NOT_ME / BAD_AMOUNT / OVER_BALANCE`）、`isMine(sender, myName)`
- `WechatWalletOps`（钱包）：`centsOf` / `amountText` / `format` / `balanceLabel`、`entries` / `entryOf` / `balanceCents` / `withEditedBalance`、`moneyLines` / `contactsText` / `parse` / `buildSystemPrompt`；常量 `CENTS_LIMIT` / `HISTORY_LIMIT`(20) / `MONEY_LINE_LIMIT`(100)
- `WechatPromptKit`：`buildChatSystemPrompt`、`buildChatMacros`、`formatHistory`、`latestUserMessages`、`storyLines` / `storySizes` / `filterStoryFloor`、`storyEntryContent` / `expandStoryMacros` / `storyStatusBlock`（都带 `maxMoments` 参数，默认 10）、`buildMomentsSystemPrompt` / `buildMomentsMacros`、`momentsRefreshUserTurn` / `momentsInteractionsUserTurn(summary)`、`initialMomentsPrompt`、`storyContacts` / `storyGroups` / `storyChats`、各 `initial*Prompt`
- `WechatComms`（公开 suspend）：`replyToChat`、`appendReply`、`syncWithStory`、`generateMedia`、`generateContacts`、`refreshMoments`、`generateMomentInteractions`、`generateMomentMedia`

**主聊天接线（`ui/TellevRoot.kt`）**
- `ChatViewModelFactory(extraActiveWorldBooks = { wechatStoryBridge.storyWorldBook() })`
- `WechatViewModelFactory(…, storyBridge, storyWorldInfoBudget = { 主聊天当前预设的最大上下文经 worldInfoBudgetFor })`
- `LaunchedEffect`：按当前会话调 `bindTo`；按（会话 id、消息数、末条 id、末条内容 hash）调 `onStoryChanged`；`chatViewModel.onSessionDeleted = { deletePhone(it) }`
- `ChatTavernStorage.activeWorldBooks` 是 `(active + bound)`，所以注入条目不受聊天内世界书开关影响
- 媒体：`WechatComms.generateMedia` 走共享的 `MediaGenerationRunner`，提示词经 `MediaPromptPipeline.injectCharacterTags`；朋友圈配图要复用这条路

**扩展模块接缝（地图 / 附近的人，2026-12-22 起）**
- 模块只经 `WxModuleHost`（`feature/wechat/WxModuleHost.kt`）拿依赖；四个模块类在 `feature/wechat/{map,nearby,greeting,feed}/`，`WechatViewModel` 实现宿主并暴露 `mapModule/nearbyModule/greetingModule/feedModule`
- AI 调用统一 `WechatComms.runModuleGeneration(systemPrompt, userTurn)`；头像/配图出图走 `generateAvatarImage(sessionId, key, prompt)`
- 位置解析钩子已预埋：`syncWithStory` → `WechatLocationOps.applyStoryLocations`（正文 `<location>`），`appendReply` → `applyReplyLocations`（`[定位]`）；作息回落 `WechatRoutine.effectivePlace`
- 注入：`WechatModuleHooks.storyArchiveEntries`（进 `storyWorldBook()` 同一本书）+ `forcedWorldEntries`（微信请求 `extra`）
- 偶遇/「去现场」开场回正文：写 `TellevGraph.wechatEncounterOpening` → `TellevRoot` 关微信层切聊天 tab → `ChatScreen(pendingInput)` 预填输入框

## 12. 未完成事项

| 事项 | 状态 |
|---|---|
| 时间模型改造 | **已实现并通过装机验收**：纯函数层 + VM 守卫 + UI 三态 + 手动设置对话框 + 四语言 i18n；设计理由见第 6 节。**未在设备上跑过的**：真实 LLM 轮次下的标签变化场景（验收是用正文文件编辑模拟的，走的同一条 mergeStory 路径）和微信轮推进时钟跨 tab 持久化（逻辑有单测）——要烧 API 配额，留待用户下次实聊时顺带验证 |
| 朋友圈 | **手机侧+正文侧已实现**（2026-12-06）：数据/解析/合并/用户操作/注入/页面/设置/种子轮 2/i18n/17 个单测（微信包共 111 全绿）；装机快验过入口、发布、待互动条、点赞、长按编辑删除、级联删除。**未验（要真实会话+API 配额）**：下拉刷新/生成互动的真 LLM 轮、评论回复链、S0 只读态、正文 `<moments>` 块导入与撤回、配图生成 |
| 朋友圈暂缓项 | 发布对话框的「帮我写」（AI 代写，用户明确以后再做） |
| 「尚未回复 → 正文必须回应」路径 | 单测覆盖了状态块文字；设备上**没有实测过** |
| 预算标红的红字状态 | 逻辑是简单比较；设备上只见过灰字（该预设预算 50 万，触发不了） |
| 聊天暂缓项 | 撤回、表情包、拍一拍（用户明确暂不做） |
| 体验轮（2026-12-08） | 九项已实现：无会话遮罩、App 级开关+三道闸门、长按菜单改横条+多选删除、导入只看时间（3c 方案 a）、AI 联系人行转圈+暂存弹窗、朋友圈横幅、默认剧情上下文 all、「我」头像上传+8 默认头像、角色描述继承/覆盖。**未做模拟器 E2E 验收**——APK 已构建，待装机逐条过验收清单 |
| 地图 / 附近的人 | **已实装并装机验收**（2026-12-22，多 agent 分模块；设计 `WECHAT_MAP_NEARBY_DESIGN.md`，实装纪事与遗留清单见其 §19，任务队列 `AI_TASKS.md` §7）：地图初始化/路网引擎/图钉卡片/偶遇回正文、附近的人三类来源+心情懒刷新+主动敲门、打招呼临时会话+加好友转正、同城动态墙+活动群全链路实测通过。遗留 5 项已修（2026-12-23，`AI_TASKS.md` §7）；剩余 TODO 见 `AI_TASKS.md` §7.1（发版更新指引门禁、动态配图端到端验收、全量单测） |
