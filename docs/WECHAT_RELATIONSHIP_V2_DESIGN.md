# 微信 · 攻略功能第二批改动 — 设计文档（已实现）

> 状态：**已实现**（2026-12-14）。单测全绿；设置页、上下文预览、分析记录分组、back 链已装机验证；
> 依赖真实 LLM 轮次的项（新材料段实际效果、增量/全量里程碑落盘、自动分析实跑、日志条目）待实聊验证。
> 现状见 `docs/WECHAT_MODULE.md`（模块现状）和
> `docs/WECHAT_RELATIONSHIP_DESIGN.md`（第一批攻略功能，**已实装**，注意其顶部「修订」块也已被部分推翻——纪念日方案以本文为准）。
> 基准：`master` @ `9995901` 附近。动手前先 `git log --oneline -5` 确认现状。
> **工作方式**：本任务等用户明确说「开搞」才动手；动手前先复述方案、自查所有点是否澄清。

## 0. 现状速览（第一批已实装的内容，别推翻）

- 数据：`WechatData.relationships: Map<contactId, WxRelationship>`；`WxRelationship`（stage/summary/trust/affection/intimacy/devotion + 四个 note + milestones）；`WxRelationshipMilestone(kind,title,timeMillis,detail,quote,source)`。
- 派生：顶层扩展 `heart=(trust+affection)/2`、`body=(intimacy+devotion)/2`、`overall=(heart*60+body*40)/100`、`complete=身心各自>=90`（在 `core/wechat/WechatRelationship.kt`）。
- 请求：`WechatComms.analyzeRelationship(sessionId, contactId)`（单聊最近 300 条 + 该联系人朋友圈足迹 + 正文命中楼层 + 资料段；温度钳 0.6；无材料守卫已删；结果不进任何提示词管道）。
- 纯函数：`WechatRelationshipOps`（contactAliases / floorCount / storyExcerpts / momentsText / buildSystemPrompt / parse / withoutRelationshipsOf / isStale）。
- UI：详情页 `WechatCrushPage` + 总览 `WechatCrushOverviewPage`（`feature/wechat/WechatRelationshipPage.kt`），屏幕级 WxSlideOver×2（`WechatScreen.kt` 的 `crushOverview` / `crushContactId` / `lastCrushContactId`，BackHandler 两条）。入口：聊天窗口 ⋯ 菜单、资料对话框行（`onOpenRelationship`，会先关对话框）、通讯录行尾 ♥%、总览 cell。
- VM：`analyzingContactId: StateFlow<String?>`、`storyFloorCount: StateFlow<Int>`（updateTimeSync 里更新）、`analyzeRelationship(contactId)` / `clearRelationship(contactId)`。
- 内置提示词：`WechatRelationshipOps.RULES_TEMPLATE`（中文原始字符串，不走 i18n；含「资料即权威材料」「纪念日只记关系节点宁缺毋滥」两块已定稿的规则，**别退回去**）。
- i18n：`wx_rel_*` 词条已存在；颜色 `Wx.heart`（WxTokens）。单测 `WechatRelationshipTest`。

## 1. 改动清单（8 项，全部要做）

### 1. 穿透防护：分析必须手动点按钮

现象：从资料对话框点「攻略进度」进详情页时，同一次点击偶发穿透到页面上的「开始分析」按钮（对话框窗口关闭 + 页面滑入同帧，落点正好在按钮上），自动跑了一次分析。

方案：详情页记进入时刻，按钮点击在 **400ms 内直接忽略**（不灰显，点了没反应即可）：

```kotlin
// WechatCrushPage 顶部
val enteredAt = remember { android.os.SystemClock.uptimeMillis() }
fun acceptClicks() = android.os.SystemClock.uptimeMillis() - enteredAt > 400L
```

`EmptyState` 的开始分析按钮与 `AnalysisBody` 的重新分析（页脚按钮 + 过时提示条 action + ⋯ 菜单的重新分析项）统一走 `if (!acceptClicks()) return@...` 的包装。⋯ 菜单是 Dialog window，天然不受穿透影响，可不管。

### 2. 正文材料跟随「剧情上下文」设置（删掉写死的选取）

`WechatRelationshipOps.storyExcerpts` 改签名：

```kotlin
fun storyExcerpts(
    messages: List<ChatMessage>,
    aliases: List<String>,          // 只用于统计 matchedFloors（页脚展示）
    floors: Int,                    // = settings.storyContextFloors
    mode: String,                   // = settings.storyContextFilter
    tags: List<String>,             // = parseStoryFilterTags(settings.storyContextFilterTags)
): StoryExcerpt
```

新选取规则（对齐 `WechatPromptKit.storyLines` 的口径）：
- 最近 `floors` 层非 system 非空楼层（开场白豁免：窗口盖住它就整层带上，与 storyLines 一致——`messages.indexOfFirst { role != System && content.isNotBlank() }`）；
- 每层 `filterStoryFloor(mode, tags)` + `WechatReplyParser.stripWechat`；
- **全部带上**，不再按别名挑楼层、没有「最早 6 层必带」；每层仍截 `STORY_FLOOR_CHARS`(800)；
- 总预算 `STORY_BUDGET_CHARS`(36000) 超出时**从最新往回装**（保留下文，丢更旧的），输出保持楼层顺序；
- 行格式不变：`[第 N 层 · yyyy-MM-dd HH:mm] 名字: 内容`（无时间标签就不写时间）；
- `matchedFloors` = 选中楼层中命中别名的层数（仅页脚展示）；`carriedFloors` = 带上的层数。

Comms 调用处传 `settings.storyContextFloors / settings.storyContextFilter / WechatPromptKit.parseStoryFilterTags(settings.storyContextFilterTags)`（`forSession` 已把 sessionSettings 套上，直接读即可）。设置里的层数在「我」页剧情上下文改，用户自己控制覆盖范围。

对应删除：按别名全量扫描 + KEEP_FIRST/KEEP_LAST 逻辑与其测试用例。

### 3. 群聊材料：TA 在的群整窗注入

新纯函数：

```kotlin
fun groupChatsText(data: WechatData, contactId: String, limit: Int, mediaTier: String?): String
// data.chats 中 type == WX_CHAT_GROUP && contactId in memberIds 的每个群：
//   「【群聊：群名】\n」+ WechatPromptKit.formatHistory(data, chat, limit, mediaTier)
// 多个群空行分隔；TA 不在任何群 → 空串
```

`buildSystemPrompt` 加参数 `groupText: String`，非空时新增一段`【群聊】`（放在【聊天记录】之后）。limit 来自新设置 `relGroupLimit`。

### 4. 世界书（复用现有模块，零新逻辑）

`WechatComms.analyzeRelationship` 里照抄 `generateContacts` 的做法：

```kotlin
val background = storyBackground(sessionId, data.userInfo.nickname)
val worldText = buildWorldText(
    settings.worldBookIds,
    storyText + "\n" + background.characterContext,   // keyed 条目的命中文本
    settings.worldBookCharLimit,
    background,
    settings.worldBookExcludedEntries,
)
```

`buildSystemPrompt` 加参数 `worldText: String`，非空时拼【世界设定】段（放最后，与 contact 系提示词同序）。`storyBackground` / `buildWorldText` 都是 Comms 私有方法，直接调。

### 5. 全局设置（`WechatSettings` 新字段，App 级）

`core/wechat/WechatSettings.kt` 加（`@Serializable`，老 settings.json 缺键自动落默认）：

```kotlin
val relAutoMode: String = WX_REL_AUTO_MANUAL,        // "manual" | "floors"（常量放 WechatModels.kt）
val relAutoFloors: Int = 20,
val relChatLimit: Int = 300,
val relGroupLimit: Int = 200,
val relMomentsLimit: Int = 20,
val relTemperature: Double = 0.6,                    // 分析请求直接用它，不再钳聊天温度
val relMilestoneFullReplace: Boolean = false,        // 纪念日全量替换开关，默认否（增量）
```

Comms 的 `genSettings = settings.copy(temperature = settings.relTemperature)`（替换现在的 `minOf(settings.temperature, 0.6)`）。`relChatLimit` 替换 `CHAT_MESSAGE_LIMIT` 常量的用法（常量保留为默认值）；`relMomentsLimit` 传给 `momentsText`（该函数加 limit 参数，默认 20）。

### 6. 纪念日：增量（默认）/ 全量替换

- `WxRelationshipMilestone` 上限 30 → **50**（`parse` 截断与合并后都按 50）。
- **增量模式**（`relMilestoneFullReplace = false`，默认）：请求前把旧 `rel.milestones` 拼成【已知纪念日】段（每条一行：`N. 「标题」 yyyy-MM-dd HH:mm｜detail 摘要 60 字`，时间不详写「时间不详」），提示词加指令：
  > 【已知纪念日】是已经记录过的事件，**不要再输出它们**；只输出新材料里**新发现**的关系节点；没有新发现就输出空数组。
- **全量模式**（= true）：不注入已知列表，维持现有提示词（输出全部并替换）。
- 落盘合并（Comms，纯函数放 Ops 便于单测）：
  ```kotlin
  fun mergeMilestones(old: List<WxRelationshipMilestone>, fresh: List<WxRelationshipMilestone>, fullReplace: Boolean): List<WxRelationshipMilestone>
  // 全量：fresh
  // 增量：old + fresh，按 (title, timeMillis) 去重，按时间升序（0 排最后）
  // 超 50：优先丢时间不详（0）的，再丢最旧的（保留最新 50）
  ```
- 提示词输出 JSON 的 `milestones` 字段语义随模式变化（增量=新增、全量=全部），模板里按开关拼对应说明文字（`RULES_TEMPLATE` 改成函数或两段字符串拼接）。

### 7. 上下文预览（联系人分析页 ⋯ → 推入子页）

- Comms 加 `suspend fun relationshipPreview(sessionId, contactId): RelationshipPreview`，**与正式请求完全同一条拼装路径**（保证预览=实际），不发请求：
  ```kotlin
  data class RelationshipPreview(val story: String, val world: String, val wechat: String)
  // story  = storyExcerpts(...).text
  // world  = buildWorldText(...)
  // wechat = 单聊段 + 群聊段 + 朋友圈足迹段（与 system prompt 里的三段一致）
  ```
  联系人不存在返回 null 字段或错误（自行定义，页面显示提示即可）。
- UI：详情页 ⋯ 的 `WxActionSheet` 变四项：重新分析 / **上下文预览** / 清除分析。预览打开屏幕级推入子页：`WechatScreen` 加 `crushPreview by rememberSaveable`，`WxSlideOver` **组合在详情层之后**（盖在上面），BackHandler 加在详情那条之后（`enabled = crushPreview`，先关预览再关详情）。
- 子页 `WechatRelPreviewPage`：三段分组（`WxSectionTitle`：「正文 · N 字」「世界书 · N 字」「微信内容 · N 字」），内容用小号等宽观感文本（`fontSize = 12.sp, lineHeight 18.sp, fg1`，`WxCellsGroup` 内 padding），LazyColumn 纵向滚动。

### 8. 分析日志（详情页底部「分析记录」分组）

- 模型：
  ```kotlin
  @Serializable
  data class WxRelLog(
      val contactId: String,
      val atMillis: Long,          // 手机时钟（nowMillis=0 时用 System.currentTimeMillis()）
      val trigger: String,         // WX_REL_TRIGGER_MANUAL / WX_REL_TRIGGER_AUTO（常量进 WechatModels.kt）
      val ok: Boolean,
      val message: String,         // 成功=阶段标签；失败=错误文案（截 60 字）
  )
  // WechatData 加：val relLogs: List<WxRelLog> = emptyList(),
  ```
  纯函数 `WechatRelationshipOps.withRelLog(data, log)`：prepend + cap 100 + 只保留联系人仍存在的条目？不——联系人删除时不清理日志（历史记录无害），只在展示侧按 contactId 过滤。
- `Comms.analyzeRelationship(sessionId, contactId, trigger)`：成功/失败都写一条（`store.update` 失败时日志自然写不进，接受）。
- VM：`analyzeRelationship(contactId)` 默认 `trigger = "manual"`。
- UI：详情页 `FooterBasis` 之下加「分析记录」`WxSectionTitle` + `WxCellsGroup`：该联系人最近 20 条，每行「`MM-dd HH:mm` · 手动/自动 · 成功/失败 · message」，空则一行「还没有分析记录」。无点击行为。

### 9. 自动分析（设置 relAutoMode / relAutoFloors）

- 触发点：`WechatViewModel.syncStory` 末尾（`updateTimeSync(messages)` 之后）和 `bindTo` 完成后调 `maybeAutoAnalyze(floorCount)`：
  ```kotlin
  private fun maybeAutoAnalyze(floorCount: Int) {
      if (_analyzingContactId.value != null) return
      viewModelScope.launch {
          val s = settingsStore.load()
          if (s.relAutoMode != WX_REL_AUTO_FLOORS) return@launch
          val data = _data.value
          val due = data.relationships.values.firstOrNull { rel ->
              floorCount - rel.storyFloorCount >= s.relAutoFloors
          } ?: return@launch
          analyzeRelationship(due.contactId, trigger = WX_REL_TRIGGER_AUTO)
      }
  }
  ```
  - **只重新分析已有分析结果的联系人**（没有记录的不自动跑，避免惊喜开销）——设计定稿。
  - 单飞由 `analyzeRelationship` 现有 `_analyzingContactId` 守卫保证；一次 sync 至多触发一个，其余等分析完成后的下一次 sync。可在 `analyzeRelationship` 完成回调末尾再调一次 `maybeAutoAnalyze` 让队列排干。
  - `analyzeRelationship` 改签名 `fun analyzeRelationship(contactId: String, trigger: String = WX_REL_TRIGGER_MANUAL)`；完成后 `if (_sessionId.value == id) { _data.value = readPhone(id) }` 照旧。

### 10. UI：总览页 ⋯ → 攻略分析设置页

- `WechatCrushOverviewPage` 的 `WxTopBar` 加 `actions` ⋯ 按钮（`WxIcMore`），点击置屏幕级 `crushSettings = true`。
- `WechatScreen` 加 `crushSettings` 状态 + `WxSlideOver`（组合在总览层之后、详情层之前均可，注意 BackHandler 链：设置页最优先关闭）。
- 新页面 `WechatRelSettingsPage(viewModel, onBack)`（放 `WechatRelationshipPage.kt` 或新文件）：
  - 「自动分析」行：当前值描述（手动 / 每 20 层），点击 `WxActionSheet` 选「手动」「每 N 层」；选后者后出现数字输入框（`WxTextField`，键盘数字）。
  - 「单聊注入条数」「群聊注入条数」「朋友圈足迹条数」「分析温度」：`WxTextField` 直接编辑。
  - 「纪念日全量替换」：M3 `Switch`（微信页允许残留 M3 组件，`toMaterialScheme` 会跟随微信色板），下方灰色说明：「关 = 注入已有纪念日，AI 只输出增量，不删除现有条目；开 = 不注入，AI 输出全部并替换」。
  - 页顶说明文案：「正文范围跟随『我』页的剧情上下文设置（层数 / 标签过滤）」。
  - 保存：照 `WechatMePages.kt` 的 `DebouncedAutoSaveEffect` + `viewModel.saveSettings` 模式，改动防抖落盘。

## 2. i18n 新词条（`_i18n/wechat.tsv` + `_i18n/translations.tsv`，跑 `python3 tools/i18n_consolidate.py`）

```
wx_rel_settings_title	攻略分析设置
wx_rel_auto_mode	自动分析
wx_rel_auto_manual	手动
wx_rel_auto_floors	每 N 层自动分析
wx_rel_auto_floors_hint	正文每新增 N 层，自动重新分析已分析过的联系人
wx_rel_auto_floors_value	每 %1$d 层
wx_rel_chat_limit	单聊注入条数
wx_rel_group_limit	群聊注入条数
wx_rel_moments_limit	朋友圈足迹条数
wx_rel_temperature	分析温度
wx_rel_milestone_replace	纪念日全量替换
wx_rel_milestone_replace_hint	关 = 注入已有纪念日，AI 只输出增量，不删除现有条目；开 = 不注入，AI 输出全部并替换
wx_rel_follow_story_hint	正文范围跟随「我」页的剧情上下文设置
wx_rel_preview	上下文预览
wx_rel_preview_story	正文
wx_rel_preview_world	世界书
wx_rel_preview_wechat	微信内容
wx_rel_preview_chars	%1$d 字
wx_rel_logs	分析记录
wx_rel_logs_empty	还没有分析记录
wx_rel_log_manual	手动
wx_rel_log_auto	自动
wx_rel_log_ok	成功
wx_rel_log_fail	失败
```
（en/ja/ko 自己补进 translations.tsv；键名可微调，保持 `wx_rel_` 前缀。）

## 3. 单测（`WechatRelationshipTest` 增补 / 修改）

1. `storyExcerpts` 新签名：跟随层数（floors=3 只带最近 3 层）、过滤模式生效（inside 只留标签内）、预算从最新往回装、开场白豁免、matchedFloors 统计；删除旧「最早 6 层必带」用例。
2. `groupChatsText`：TA 在的群整窗带（含别人发言）、不在的群不带、limit 生效、不在任何群返回空串。
3. `mergeMilestones`：增量合并 + (title,time) 去重（新旧措辞不同的事件共存）+ 排序；全量直接替换；超 50 先丢时间不详再丢最旧。
4. `buildSystemPrompt` 新段：groupText / worldText 非空出段、空不出；【已知纪念日】段拼装（Comms 层的拼装函数若在 Ops 里则直接测）。
5. 日志：`withRelLog` prepend + cap 100。
6. 既有用例回归（派生值 / parse / 不注入 / 老存档兼容）不动。

## 4. 实施顺序

1. 设置字段 + Ops（storyExcerpts 重写 / groupChatsText / mergeMilestones / withRelLog）+ 提示词增量段 + 单测
2. Comms（世界书 / 群聊 / 预览入口 / 日志写入 / trigger 参数）+ VM（trigger / 自动分析）
3. UI：设置页 + 总览 ⋯ + 详情页 ⋯ 预览项 + 预览子页 + 分析记录分组 + 穿透防护
4. i18n 词条 + 生成
5. `./gradlew test` 全绿（`CreationViewModelPersistenceTest` / `ChatSessionManagementTest` 并行下偶发 flaky，单跑即过）→ `assembleDebug` → 装模拟器（`app.tellev.debug`）回归

## 5. 模拟器验收清单

- [ ] 详情页进入后 400ms 内点「开始分析」无效（不被穿透触发）；400ms 后正常
- [ ] 总览页右上 ⋯ → 设置页：五项设置 + 开关可改、防抖落盘、重进回显
- [ ] 自动分析=每 N 层（临时设 N=1 验证）：正文聊一轮后已分析过的联系人自动重跑，日志出现「自动」条目；没分析过的不被自动跑
- [ ] 上下文预览：三段字数与内容正常；正文段层数 = 剧情上下文设置值；改设置里的层数/标签后预览跟着变
- [ ] 增量模式：同一联系人分析两次，第二次里程碑不重复、旧条目保留；全量模式开：里程碑被替换
- [ ] 群聊：把 TA 拉进一个群发几条消息 → 预览的微信内容段出现该群 200 条窗口
- [ ] 世界书：选中的世界书常驻条目出现在预览世界书段
- [ ] 分析记录：手动/自动、成功/失败（可临时断 API 验证失败记录）
- [ ] back 链：预览 → 详情 → 总览逐层退

## 6. 环境与坑（Mac，本仓库）

- 构建：`JAVA_HOME=~/tools/jdk17/Contents/Home ./gradlew test` / `assembleDebug`；adb 在 `~/tools/android-sdk/platform-tools`（记得 export PATH）。
- 装包对象是模拟器 `emulator-5554` 的 `app.tellev.debug`；用户实际数据在「熟女双人的夜恋」会话（`sess-e9f745e9-…`，联系人 江棠阿姨 / 妈(林芝夏)，已有分析结果和日志可当回归样本）。
- **正文聊天页沉浸态**：底部导航栏默认隐藏，要 `input tap 540 1500 && input tap 540 1500` 双击消息区才唤出，再点微信 tab (264,2293)；点坐标一律先 uiautomator dump 拿 bounds。
- i18n 改 `_i18n/*.tsv` 再跑生成脚本，别直接改 strings.xml / S.kt。
- 微信 tab 页只摆第一个根节点；新增推入层一律挂 `WechatScreenContent` 最外层 Box（屏幕级状态 + WxSlideOver + BackHandler 后组合者优先）。
- 分析结果/日志只给用户看：任何提示词拼装不得读 `relationships` / `relLogs`（已有单测守 markers，新字段也要纳入该测试）。
- 提交信息 Conventional Commits（`feat(wechat): …`），提交只挑自己改的文件；push 失败报 127.0.0.1:7897 连不上时用 `git -c http.proxy= -c https.proxy= push`。
- **等用户说「开搞」再动手；动手前复述方案并确认所有点已澄清。**
