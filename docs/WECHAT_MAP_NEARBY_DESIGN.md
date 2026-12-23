# 微信「地图 / 附近的人」设计纪要

状态：**已实装并装机验收**（2026-12-22 设计定稿，同日多 agent 实装合并，master 至 `00763e9`）。
实现要点与遗留问题见 §19；扩展模块开发约定见 §17 / §18。
来源：2026-12-22 会话讨论整理。§0–§10 为功能设计，§11 为决策清单（已全部拍板），
§13 起为迷雾 / 底图路网 / UI / 互动细则 / 实现与多 agent 流程，§18 为契约设计稿。
执行方式：多 agent 分模块并行，先契约后并行再串行合并，流程与授权见 §17。
阶段 0 调研的函数级落点清单在 `docs/WECHAT_MAP_RESEARCH.md`（行号以 `717c4eb` 为准）。

## 0. 定位

- 微信始终是线上内容；「偶遇」等线下事情落到**正文**生成，微信地图只提供位置数据和触发入口。
- 地图是**程序自绘平面示意图**（Compose Canvas）。不用 AI 生图（位置不可控），也不用真实地图瓦片（虚构地名对不上）。
- 「附近的人」都是世界观内的人（世界书角色 / 按世界观生成的 / 用户创建的），不是泛泛阿猫阿狗。
- 原则：功能都要**通过 API 互动**，不做纯装饰。
- token 消耗用户明确说不用考虑；第一期不考虑性能，真卡了以后再优化。

## 1. 地图主体

- 「发现」页新增「地图」「附近的人」两个**同层入口**；地图页顶栏也有进「附近的人」的入口。
- **初始化**（首次进「地图」或「附近的人」任一触发一次，两者共用同一份世界/地点词典）：
  - 输入：角色卡 scenario/description；世界书地名/场所条目；正文采样（**开头 1 层 + 最近 12 层**，外加地点关键词命中抓取：世界书地名词在正文命中时带首尾各 1 层；12 为可调常量）；微信联系人 persona/relation；已有朋友圈定位、位置消息；「我」的身份。
  - 产出：世界/城市名与风格；**地点词典**（名称 / 类型 / 归一化坐标 / **所在道路**（可空）/ **片区**（本地 or 远方·区域名）/ 描述）；**`districts` 片区列表**（基于世界观的片区名 + 大致方位 / 覆盖哪些地点；AI 没给就不画片区名，**不用通用名兜底**）；各联系人默认位置（家/工作或学校/常去地点）；「我」的默认位置。
  - 之后剧情出现的新地名增量追加进词典，不推翻初稿：AI 返回结构化「新增 / 已存在」，app 只按名字精确匹配，不做模糊匹配。
- 底图绘制：路网由地点坐标**数据驱动**派生，河 / 绿地 / 片区种子随机但避让合理，详见 §14。
- 坐标：AI 给归一化坐标（或相对关系），app 校验并做确定性布局；校验不过先让用户「重新生成」，兜底只作保底，详见 §14。
- 交互：地点图钉 + 人物头像堆（含心情状态）+「我」标记 + 边缘雾团；点击弹底部卡片（地点描述、谁在这里、看档案 / 发消息 / 打电话 / 去这里·偶遇）；简单捏合缩放 + 拖动，不做 3D/分级瓦片。详见 §15。
- 远方区域（别的城市 / 仙城 / 秘境）不进主图，画成边缘**迷雾带上的雾团**，详见 §13。
- 存档按微信会话（=正文会话）各存一份；换卡/换会话对应各自地图。
- **编辑模型：用户只改名**（地图名、地点名）。不拖图钉、不增删地点、不改片区。发现任何问题走「告诉 AI 哪里有问题」（文本反馈，如「缺少医院」「家和公司挨太近」「这条河不该穿过学校」）→ AI 重生成该部分 → 校验 → 可反复直到正常。「重新生成地图」只重算 AI 产出部分（坐标 / 路名 / 片区 / 环境），用户改过的名字保留，操作前弹确认说明。
- 「我」的位置：**纯虚拟**，从词典手选；**不接真实定位**，不新增任何权限。

## 2. 位置如何更新（不额外调 API）

- 两条输出协议本来就是 app 自己教 AI 的（正文注入的「正文微信提示词」世界书 + 微信自己的聊天提示词槽位），在这两处加可选声明：
  - **正文**：规则里加一行可选 `<location>角色=地点</location>`（拟用格式，**实现前先把最终格式贴给用户看**；须允许嵌在外层 `<game>` / `<think_nya>` 包裹里，和现有微信标签嵌套兼容）；换地点时输出。顺带可给生地名写城市/坐标信息供词典增量。
  - **微信**：聊天回复协议加可选位置字段；朋友圈发帖协议加可选「定位」；已有位置消息气泡（`WX_MSG_LOCATION`）复用。
  - 以上字段都是**可选**，旧预设 / 旧世界书不带也能跑。
- **保底作息模拟**（零调用）：每个联系人一张默认地点表（家/工作/常去地点），按微信时间小时段 + 少量随机决定默认位置。剧情标签为覆盖层，过期/没标签时回落到作息表。
- 触发：每次正文楼层生成完（`WechatComms.syncWithStory` 入口）解析一次；每次微信回复/朋友圈生成后解析；作息位置本地算。
- 解析严格校验，烂格式丢弃不污染词典；没声明就保持原位置或按作息。

## 3. 附近的人：三种来源与生命周期

三种来源：

1. **世界观衍生路人**：初始化地图时**不生成**；用户主动触发（打开附近的人首次 / 换一批）才按世界观 + 当前地点 + 最近剧情临时生成一批。**首批 6~8 人、换一批 4~6 人**（常量可调）。未互动可在换批时刷掉。**只出在本地主城，不进远方雾团。**
2. **世界书角色**：世界书精心创建的角色，但平时只注入活动条目所以没全进联系人。**临时打开世界书全部条目注入做一次扫描**，识别出这些角色。存一条引用（`bookId + entryId`），显示时实时读条目内容作档案；条目被改也跟着变。**永不消失**。
   - 再扫描时机：首次自动扫一次；之后世界书条目数变化时自动再扫；附近页给手动「重新扫描」。
   - 打招呼加正式好友后：联系人挂该世界书引用（类比现有 `characterId` 挂角色卡）；微信侧已加好友的世界书角色视同「在手机上的人」，其条目走 `WechatPromptKit.activeWorldEntries` 的 `extra` 参数**强制注入**（不看勾选、不看关键词，复用现有「全量 / 关键词触发」两档机制）；正文侧作为 `WechatStoryBridge.storyWorldBook()` 这本书的条目强制注入（见 §5），**不改用户的世界书数据本身**。
3. **用户自己创建**：用户输入提示词指定想要什么样、多少个附近的人，AI 生成。从创建起持久化，不消失（不白花 token）。可指定在远方区域（进雾团）。

生命周期：

- 附近池（未互动，可被换一批刷掉；第 3 类创建即持久）→ 已互动（永久保留：打过招呼、发过好友申请、被拒、聊过；互动史不刷掉不冷却过期，删不删由用户决定）→ 正式联系人（永久，按现有删除逻辑）。
- 用户可手动删除某个人：**连同打招呼记录 / 档案 / 印象一起清掉**；他发的动态保留并显示「已注销」；活动群里移出。可清理附近历史。
- 附近的人档案/头像/近况/心情在附近页展示。
- **雾团里的人不算「附近的人」列表**：列表只含「我」当前位置（主城）周围的人。

**头像**：生成档案时写 `avatarPrompt`（同联系人「角色特征提示词」）；配置了生图档位/引擎就后台批量出头像（复用现有联系人头像管线 + 数据目录），没配置就用首字母占位。头像落盘存档案，转正沿用，不重生成。

## 4. 心情与近况

- **时间永远以微信时间为准**（共享时钟 `nowMillis` / `timeSynced`），不做真实时间兜底；`nowMillis=0` 时只能看不能生成/打招呼（同现有规则）。
- 每人档案含：**心情**（档次：愉悦/平静/低落/烦躁/戒备 等 + 一句原因）；**最近在干啥**（一句话近况 + 可回看最近几条小动态）。
- **刷新分段定稿：4 段固定**（0–6 凌晨 / 6–12 上午 / 12–18 下午 / 18–24 晚上），按微信时间。打开「附近的人」时**懒刷新**：**一次调用全量**（不分批，用户明确说人数不多），为过期者按人设/世界书/当前地点/时段重生成心情+近况+最近小动态，记刷新时间；**同城氛围事件（§8）和主动敲门（§8）合并进同一次调用**。已互动者的档案和互动史不因刷新改变。
- 微信时间没跨段时心情保持不变；用户推进正文/聊天让时间流逝后回来能看到刷新。
- 心情影响：临时会话的回复态度 + 同意加好友的成功概率（心情差概率明显低，拒绝理由贴心情）；聊得好可以缓和。
- 档案卡直接显示当前心情，用户可自行判断值不值得现在打招呼。

## 5. 打招呼与加好友

**打招呼 = 半临时会话**（非正式私聊）：

- 入口在附近的人里；不进微信主聊天列表、不挂正式未读角标、无朋友圈/红包/转账/语音视频通话/通讯录功能。
- 聊天记录单独存（「打招呼记录」），可随时回看，不算正式私聊。
- 消息类型：**文字 / 语音（现有 TTS）/ 图片**都可以发，给 API 的就是 `[文本]`/`[语音]`/`[图片]` 流，复用现有私聊解析管线。不单独做「语音招呼」功能。
- **API 档位复用现有微信档位**，不另开。
- 提示词明确这是陌生人/半临时会话：可冷淡、警惕、不透露隐私、不秒回；可有限制（聊几轮没兴趣就结束）。

**加好友**（单独动作）：

- 在临时会话里发起「加好友」请求（可带验证语），由 AI 根据人设、世界观状态、聊天表现、当前心情、历史印象裁决：同意 / 婉拒 / 拒绝（回复协议里带结构化结果）。
- 解析失败：重试一次，仍失败按「婉拒」处理并给提示，不吞掉（用户预期不会发生，允许兜底）。
- 同意 → 建档转正：临时会话内容迁入正式私聊，成为正式联系人，有完整微信功能；若来源世界书则挂条目引用、正文强制注入；从此能进正文/登场。
- 拒绝 → 给理由；互动记录保留，可以以后再申请：**被拒后同一人冷 1 个刷新段；累计被拒 3 次后不再主动申请**（用户仍可自己发起）。
- 只有正式转正才触发正文注入/世界书登场；打招呼阶段不污染正文。

**第 1/3 类（非世界书角色）上下文稳定性**：

- 原则：只生成一次，落成结构化角色档案（姓名、身份、外貌、性格、说话方式、和世界/其他角色关系、当前常驻地点等），之后所有上下文都从这份档案读，不让 AI 现编。
- 微信侧：档案存进联系人（现有 persona/relation 或扩隐藏档案字段），聊天提示词本来注入联系人档案。
- 正文侧：**同一份档案作为 `WechatStoryBridge.storyWorldBook()` 这本书的新条目**（和现有「正文里的微信」规则条目同一本书；常驻或按名字/别名关键词，复用该书条目机制），正文和微信看到同一份档案。**不写用户的世界书。**
- 后续只增量追加、不重写；用户可手动改名；生成时避开已有联系人重名/重关系。
- 第 1 类未打招呼只在附近池，打招呼加好友后走同一档案流程；第 3 类创建即持久，加好友同样转正。

## 6. 偶遇（线下，落正文）

- 偶遇对象范围：**只限正式好友**（已定）。未加好友的附近的人不开放偶遇（会绕过「打招呼 → 加好友 → 转正」闭环，且要额外做未转正档案的临时注入）。
- 流程：点地图地点（有人的地点）→ 底部卡片「去这里 / 偶遇」→ 选偶遇对象（那里不止一人时）→ 选开场方式 → 生成开场**进正文输入框**（可编辑修改）→ 用户发送 → 正文 AI 正常生成这一幕。
- **开场只预填输入框，用户确认后自己发**；不另给「直接发送」旁路。
- 生成时注入：临时把「此刻 X 在 Y 地点」作为注入条目送进这次请求（`WechatStoryBridge` 同类通道），并带上当前微信时间；平时也可把联系人/角色当前位置作为常驻小条目注入正文，位置不漂移（拟定）。
- **开场三档**（产出都是可编辑、放入输入框的文本；真正生成的是发送后的正文一幕）：

  1. **本地模板**：零调用，按地点类型（咖啡店/学校/公司/公园…）出句式，填时间、地点、对象名，只写用户动作，如「（傍晚，我推门进了滨江路的猫咖啡）」。
  2. **AI 设计**：一次调用，喂世界观/世界书 + 最近剧情推进 + 双方人设 + 此刻谁在该地点信息，写一段贴当前剧情的偶遇引子。
  3. **用户点题让 AI 补全**：用户写一句想法（「下雨天她忘带伞」），AI 结合人设世界观扩成具体开场。

  - 第 2/3 档只写用户侧动作 + 碰见谁/氛围钩子，**不替对方写台词和反应**（不抢正文 AI 的活）。
- 回写闭环：正文生成后同套位置解析更新「我」和角色位置（我在该地点、对方确认在那）；关系页记录见面（已有 `WX_MS_MEET` 类事件）；后续朋友圈/微信可呼应（如对方发消息/发带定位动态）。
- 远方雾团**没有偶遇**（太远，只能剧情前往）。

## 7. 附近动态 / 同城信息流

- **同城信息流（= 动态墙，同一套，BBS/微博感）**：人群限定为附近的人——AI 按人设/世界书/微信时间发小动态（可配 AI 生图），用户自己也能发帖（例如求助/提问）。用户可点赞、评论，**AI 回复评论**；互动影响好感/心情；动态上可直接打招呼或加好友。附近的人和联系人都会回应——点赞、评论、私聊解答，甚至「我在那，要一起吗」触发偶遇。
- **正文注入规则**：默认**不注入正文**；只注入 (a) 用户自己发的帖和其下回复、(b) 正文已认识的角色（联系人/世界书角色）发的帖；路人帖只有被用户互动建档后才可能进正文（同打招呼转正逻辑）。
- **提醒**：轻量提示——发现页「附近的人」入口（及信息流「我的互动」入口）挂小红点/数字角标（同朋友圈未读规格）；点进看完清除；角标在懒刷新时计算，不额外轮询。
- 位置（按倾向采用）：附近动态做成「附近的人」页顶部的第二段 tab（附近的人 | 附近动态）。

## 8. 陌生人主动动作与其他 AI 互动

- **主动来敲门**：陌生人主动给用户发临时会话打招呼（不只用户单方面找别人）。懒刷新时按心情/世界观生成事件并存入附近存档；用户进「附近的人」看到（列表标记「给你打过招呼」并排在前面），可回复/忽略。
  - **频率定稿：每刷新段最多 1 人**（可配 0~3），且该人心情须非「戒备 / 烦躁」。
  - 明确：**不实时通知、不弹横幅、不系统推送**，让用户自己发现；只在「附近」入口保留轻量提示（见 §7）。
- **搭讪辅助**：打招呼输入框里的「AI 帮我想开场白」，读对方档案/心情/最近动态/地点生成 2~3 条不同风格开场白，可改可换（视频通话里已有类似机制可复用）。
- **印象标签**：每次临时会话结束，AI 分析并给印象标签/评分存档案（「诚恳」「有点冒昧」「聊得来」），影响后续回复态度与加好友成功率——是状态不是纯展示。
- **同城氛围/事件**：AI 按微信时间和世界观生成当天本地事件（「今晚广场有夜市」「地铁停运」），写进地图状态，实际影响心情刷新、动态内容、打招呼话题、偶遇开场；去对应地点可触发相关偶遇。生成**合并进懒刷新那一次调用**。

## 9. 活动 / 临时群聊

- 用户或附近的人（AI 生成）发布活动：地点 + 时间（微信时间）+ 主题 + 人数上限；附近的感兴趣者报名成为参与者。
- **人数上限默认 6（含发起人），发起时可调 2~10。**
- 落地为一个**微信群**（复用现有群聊能力）：成员 = 发起人 + 用户 + 参与者，有群名和活动信息；群里 AI 角色按人设互动，可邀请/拉人（微信群里本身就可以拉陌生人）。
- 到活动时间提供「去现场」入口，走偶遇同一套正文触发（**多角色版**）：注入参与者档案 + 「此刻都在某地点参加活动」，由正文 AI 生成多人线下场景。**「去现场」是到点后在活动卡片上手动点，不做到点提醒 / 推送。**
- 状态：报名中 / 进行中 / 已结束；结束后群保留（可继续聊或解散）；参与者是持久角色，不消失。

## 10. 已明确砍掉

- 朋友圈足迹地图。
- 跳转外部地图（现有位置气泡跳外部 app 不必强化；本次不做）。
- 用户拖图钉 / 增删地点 / 改片区（编辑只留改名，其余走 AI 反馈重生成）。
- 真实定位。
- 通用名片区兜底。

## 11. 决策清单（2026-12-22 第二次会话全部拍板）

| # | 事项 | 结论 |
|---|---|---|
| 1 | 「附近的人」入口形态 | 发现页同层独立入口；地图页顶栏也有入口 |
| 2 | 初始化正文采样 | 开头 1 层 + 最近 12 层 + 地点关键词命中带首尾各 1 层 |
| 3 | 底图布局与兜底 | AI 坐标为主；重叠阈值 5%、地点上限 16、非法 >1/3 整图兜底否则局部兜底；校验不过先「重新生成」可反复直到零错误，自动布局只作保底（§14） |
| 4 | 心情/近况刷新分段 | 4 段：0–6 / 6–12 / 12–18 / 18–24，微信时间，懒刷新一次全量不分批 |
| 5 | 偶遇对象范围 | 只限正式好友 |
| 6 | 偶遇开场 | 只预填输入框，用户自己发 |
| 7 | 活动 | 上限默认 6（2~10 可调）；「去现场」到点手动点 |
| 8 | 主动敲门 / 被拒 | 每段最多 1 人（0~3 可配）；被拒冷 1 段；累计 3 次不再主动 |
| 9 | 1/3 类档案注入正文 | `storyWorldBook()` 这本书加条目；微信侧复用全量/关键词两档，转正世界书角色走 `extra` 强制注入 |
| 10 | 「我」的位置 | 纯虚拟手选，不接真实定位 |
| 11 | 初始化触发 | 首次进地图或附近的人任一触发，共用词典 |
| 12 | 附近的人一批 | 首批 6~8，换一批 4~6 |
| 13 | 雾团里的人 | 不算附近的人列表；只有第 2/3 类 + 默认位置在远方的联系人 |
| 14 | 迷雾形态 | 方案 A：边缘迷雾带，一区域一雾团，分散在「我」周围；我在远方时标记贴雾团、主图不变（§13） |
| 15 | 道路 | 数据驱动路网 + AI 给每地点「所在道路」；片区名 AI 基于世界观给；河/绿地随机但避让（§14） |
| 16 | 支路加密 | 要，但别太密：短边 <20%、抽约 1/5 |
| 17 | 编辑模型 | 只改名；问题反馈 → AI 重生成该部分 |
| 18 | 交付 | 一次做完，多 agent 分模块并行，最后合并校验（§17） |
| 19 | 重新生成与手改 | 只重算 AI 产出部分，用户改的名保留，弹确认 |
| 20 | 增量地名去重 | AI 返回新增/已存在，app 精确匹配 |
| 21 | 世界书再扫描 | 首次自动 + 条目数变化自动 + 手动 |
| 22 | 删附近的人 | 记录/档案/印象一起清；动态显示「已注销」；活动群移出 |
| 23 | 临时会话档位 | 复用微信档位 |
| 24 | 加好友裁决解析失败 | 重试一次，仍失败按婉拒并提示 |
| 25 | 性能 | 第一期不分批、不优化，真卡再优化 |

UI 取向按我方倾向采用、用户未明确反对的四条（有异议随时改）：扁平浅色示意图风格；地图头像堆显示附近池的人 + 联系人（未互动虚线描边、正式好友实线）；附近动态做附近的人页第二段 tab；偶遇开场三档放一个弹层。

## 12. 现有代码落点（调研用）

- `feature/wechat/`
  - `WechatScreen.kt`：tab（微信/通讯录/发现/我）、`pageState` 子页推入、顶部栏显隐。
  - `WechatMePages.kt`：`WechatDiscoverPage`（当前只有朋友圈 + 媒体库入口）、我 tab。
  - `WechatContactsPages.kt` / `WechatContactProfilePage.kt`（persona/relation 编辑、头像裁剪）、`WechatMomentsPage.kt`、`WechatVideoCallPage.kt`（视频通话；已有 `callTopicCards`/`CallTopicCardsRow` 话题卡建议机制可参考）、`WechatViewModel.kt`、`WxGlobalBannerHost.kt`（全局横幅）、`WxKit.kt`/`WxTokens.kt`/`WxIcons.kt`（组件/主题/图标；`WxTokens.kt` 是微信页唯一允许 `Color(0x...)` 字面量的地方）。
- `core/wechat/`
  - `WechatModels.kt`：`WxContact`、`WxMomentPost`/`WxMomentComment`、`WxData.nowMillis`（与正文共享时钟）/`storyTimeMillis`/`timeSynced`、`relationships`、`videoCalls` 等。
  - `WechatStore.kt`（按会话存档）、`WechatComms.kt`（`syncWithStory`、回复解析、时间推进 `nowMillis`、消息获取）、`WechatReplyParser.kt` / `WechatReplyAssembler.kt`（结构化回复协议）。
  - `WechatStoryBridge.kt`：`storyWorldBook()` 返回一本 `WorldBook`（当前只有一个 constant 规则条目 + `tailPrompt` 时间标签）；正文侧的位置/档案注入就往这本书加条目。`GenerationRuntimeResolver` 把它加进正文的活动世界书。
  - `WechatPromptKit.kt`：`activeWorldEntries(entries, excluded, extra)` = 全量档（所有勾选条目每次都带）；`keyedWorldEntries(...)` = 关键词档（扫正文楼层命中才注入）；`extra` = 强制带上的条目。开关在 `WechatSettings.kt`（「勾了就全注入；false = 关键词」）。
  - `WechatPromptSlots.kt` / `WechatSettings.kt`（提示词槽位与档位）。
  - `WechatMomentsOps.kt`、`WechatRelationship.kt`（`WX_MS_MEET` 等见面事件）、`WechatAvatarImages.kt`（头像生成）、`WechatMediaLibrary.kt`、`WechatWallet.kt`、`WechatComms.kt` 内位置消息处理。
- 位置消息气泡：`WechatChatWindow.kt` 的 `WxLocationBubble`（`WX_MSG_LOCATION`，点击跳外部地图）。
- 正文注入贴近生成点：`feature/chat/ChatCompletionEvents.kt` 的 `prepare` 里 `finalPrompt` 之后（历史沉淀：预设 squash/MVU 时 depth 注入在扩展脚本之后追加）。
- 未读角标：`WxBadge` / `data.momentsUnread` 规格。
- 世界观/人设来源：角色卡（scenario/description）、世界书条目（`WorldBook`/`WorldBookEntry`）、`PromptEngine` 关键词激活、`WechatStoryBridge.storyWorldBook`。

## 13. 迷雾与远方区域（方案 A）

问题：同一世界观里地点有远近层级，一块城市画布装不下。要分开两种「远」：

| 类型 | 例子 | 处理 |
|---|---|---|
| 同城远 | 城市这头到那头、郊区 | 仍在主图内，图上离得远，照常可「走过去」 |
| 异域远 | 别的城市、仙城、秘境、海外 | 不进主图坐标，归入**迷雾 / 远方区域** |

- 地点词典每个地点带**片区**字段：`本地主城` / `远方·区域名`。AI 初始化时判，用户不改（有问题反馈给 AI 重生成）。
- 主图只画本地地点；远方地点**不参与主图坐标布局、不占 N=16 名额、不进路网**，数据仍存词典。
- 地图边缘画**迷雾带**（羽化半透明雾层压在画布四周）；**每个远方区域一个雾团**，分散在「我」当前位置的周围；雾团 = 区域名 + 该区域的人头像堆。
- 点雾团 → 底部卡片（区域描述、谁在这里、看档案 / 发消息 / 打电话），**没有「走过去 / 偶遇」**。
- 雾团里的人**不算「附近的人」列表**；只在雾团卡片里出现。
- **雾团成员范围**：第 2 类（世界书角色）、第 3 类（用户创建，可指定在远方）、以及**默认位置被 AI 判到远方的微信联系人**。第 1 类（世界观衍生路人）只在本地主城生成，不进雾团。
- **「我」正文里去了异域**：位置标记贴在对应雾团上，主图不变（不切换主图、不重新布局）。

## 14. 底图与路网（数据驱动）

### 14.1 输入

AI 初始化产出：每个本地地点的**归一化坐标**（0..1）、**所在道路**（可空）、**片区**；以及 `districts`（基于世界观的片区名 + 大致方位 / 覆盖地点）。

### 14.2 坐标校验与兜底

| 情况 | 处理 |
|---|---|
| 全部有坐标、互不重叠、数量 ≤16 | 直接用 AI 坐标 |
| 1~2 个缺坐标 / 越界 / 重叠 | **局部兜底**：越界夹回 2%~98%、重叠沿连线推开到 ≥ 阈值、缺坐标由自动布局补位 |
| 缺坐标 / 非法比例 > 1/3 | **整图兜底**：放弃 AI 坐标，自动布局重排 |
| 本地地点数 > 16 | 整图兜底（提示用户太多，可反馈 AI 精简） |

常量（可调）：重叠阈值 = 画布 5%；地点上限 N = 16（只计本地地点）；整图触发线 = 非法 > 1/3。

**校验不过不直接兜底**：弹层列出具体错误（「2 处坐标重叠」「公园越界」）+「重新生成」（把校验错误回喂 AI 重调）；用户可反复手刷直到拿到零错误结果；自动布局兜底只作为放弃重试时的保底，或初始化失败 / 没配 API 时的保底模板（现代都市：家/公司/咖啡店）。

### 14.3 路网构建（确定性，种子 = mapId）

```
① 同名成路（主路）：同 roadName 的地点 → 按主方向排序 → Catmull-Rom 平滑曲线过所有点，两端外延 6~10%
   只有 1 个地点的路名：也画一小段过该点的路（方向取就近主路平行或种子）
② 连通补路（连接路）：同名路各为一个连通块；孤立地点 / 独立块之间按最近点距做 Kruskal 最小生成树连起来
   → 保证每个本地地点都通到路网
③ 支路加密（小巷）：对全部地点做 Delaunay 三角，取边长 < 画布 20% 的边，按种子抽约 1/5 → 别太密
```

线宽：主路 6~7dp（浅灰描边 + 更浅路面）；连接路 3~4dp；小巷 1.5dp。

### 14.4 环境要素（种子随机 + 避让）

- 先建**禁区网格**（12×12）：距任意地点 <6%、距任意道路 <3% 的格标脏。
- **河**：候选若干（方向 × 位置），整条须离所有地点 ≥8%（可跨路，交点画桥：路面盖过河 + 两侧细栏）；通过的候选用种子挑一条；没有合法候选就不画河。
- **公园**：1~3 块，从不脏格里找连续 ≥2 格的簇，圆角多边形 + 小树点，半径 4%~8%；挤不下就少放。
- **片区**：道路围出的空块填极浅米色 + **AI 给的片区名**（按 `districts` 的方位 / 覆盖地点落位）；AI 没给就不画片区名。

### 14.5 稳定与重算

- 所有随机出自 `seed = mapId + 要素序号` 的确定性伪随机；几何算一次缓存，绘制只读缓存。
- 坐标全在 0..1 归一化空间算，捏合缩放只变换视口矩阵。
- 用户改名不重算；AI 重生成 / 坐标变化后路网与避让区自动重算。

## 15. UI 设计

**风格**：浅色微信配色的扁平平面示意图——米白纸面底 + 浅灰道路 + 浅蓝河 + 浅绿公园，细线圆角轻阴影；配色走 `WxTokens.kt`（新增地图色：纸面 / 路 / 水 / 绿 / 雾，暗色一套）。

### 15.1 地图页

```
┌────────────────────────────────────┐
│ ←   地图                 〔附近的人〕 ⋮ │ ← 顶栏：返回 / 标题 / 附近的人入口 / 菜单（重新生成·告诉 AI 哪里有问题）
├────────────────────────────────────┤
│ ☁ 青云宗·仙城 ☁      ☁ 魔都·外滩 ☁   │ ← 雾团：1 个远方区域 1 团，分散在我周围
│ ᘛ░░░░░░ 云梦泽 ░░░░░░ᘜ              │ ← 边缘迷雾带：羽化白雾压在四周
│   ╭──────────────────────────────╮  │
│   │ ～～～～ 江 ～～～～～～～～～～  │  │ ← 底图（§14）：片区 / 道路 / 河 / 绿地
│   │  🌳 滨江公园   │ 街道A   🏫 一中  │  │
│   │      🏠家───路───🏢公司       │  │ ← 地点图钉：白底圆章 + 类别图标 + 名字标签
│   │        ☕猫咖啡 (头像)(头像)+2  │  │ ← 人物头像堆：贴在地点上，头像 + 剩余人数
│   │              ◉ 我              │  │ ← 我的位置：品牌色圆点 + 呼吸光环
│   ╰──────────────────────────────╯  │
│ ☁ 海外·樱岛 ☁                       │
│                              [◎]    │ ← 右下悬浮钮：回到我的位置
└────────────────────────────────────┘
```

- 底图四件套：纸面底；圆角浅色街区块 + 细分隔线；两档道路；贝塞尔浅蓝河带 + 桥；浅绿圆角公园。
- **图钉三层**（自下而上）：
  1. 地点图钉：32dp 白底圆章 + 类别图标（家绿 / 公司蓝 / 咖啡橙 / 学校蓝 / 公园绿 / 医院红 / 其它紫）+ 名字标签药丸（半透明白底）。
  2. 人物头像堆：贴在地点右上，24dp 圆头像叠摞，超过 2 个显示 `+N`；头像右下**心情小色点**（愉悦绿 / 平静灰 / 低落蓝灰 / 烦躁橙 / 戒备红）。未互动附近的人虚线描边，正式好友实线描边。
  3. 「我」标记：品牌色圆点 + 白边 + 缓慢扩散光环。
  4. 雾团：白色半透明药丸 `☁ 区域名 (头像堆)`；「我」在远方时标记改贴对应雾团。
- 交互：捏合缩放 + 拖动，双击放大；右下「回到我的位置」；点空白关卡片。
- 绘制顺序（自下而上）：纸面 → 片区 → 公园 → 河 → 道路描边 → 路面 → 桥 → 地点图钉 + 标签 → 头像堆 → 「我」→ 雾带 / 雾团 → 顶栏 / 卡片。

### 15.2 底部卡片

```
─ 本地地点 ──                        ─ 远方雾团 ──
☕ 猫咖啡 · 咖啡店                    ☁ 青云宗 · 仙城（远在千里外）
描述：滨江路拐角的小店……              描述：……
谁在这里：                            谁在这里：
 (头像) 林夏 · 愉悦 · 在等人             (头像) 苏清 · 戒备 · 巡视宗门
 (头像) 陈默 · 平静 · 赶稿
[看档案] [发消息] [去这里·偶遇]         [看档案] [发消息] [打电话]（无「去这里」）
```

点某个头像 → **个人卡**（档案 / 心情 / 最近在干啥 / 最近小动态 + 打招呼，或发消息 / 打电话 / 加好友）。

### 15.3 偶遇流程

本地地点卡片点「去这里·偶遇」→ 选人（多人时）→ 弹层三选一：「本地模板」/「AI 设计」/「我来点题」（输入一句想法）→ 生成的开场**写进正文输入框并跳到聊天页**，用户可改、自己发。

### 15.4 「附近的人」页

```
┌────────────────────────────────┐
│ ←   附近的人          [换一批 ↻] │
│ 当前位置：滨江市·滨江路 · 傍晚     │ ← 以「我」位置 + 微信时间段为准
│ [ 附近的人 | 附近动态 ]           │ ← 第二段 tab
│ ┌ ⚠ 3 人给你打过招呼 ─────────┐  │ ← 主动敲门置顶区
│ │ (头像) 林夏 · 猫咖啡         │  │
│ │ 心情:愉悦 · 刚在等人          │  │
│ │                          [打招呼] │
│ └────────────────────────────┘  │
│ (头像) 陈默 · 学校 · 平静 · 赶稿   │
│ ＋ 想让附近有谁？（输入提示词创建）│ ← 第 3 类用户创建入口；另有「重新扫描世界书」
└────────────────────────────────┘
```

### 15.5 特殊状态

- 首次初始化：全屏轻量 loading「正在绘制地图…」；失败 / 校验不过 → 弹层列错误 +「重新生成」/「用保底模板」。
- 菜单里「告诉 AI 哪里有问题」：文本框 + 提交 → AI 重生成该部分 → 校验 → 结果回来后地图重算。
- 打开附近的人跨了时段：卡片打一行「刷新心情中…」细进度，不阻塞。

## 16. 刷新 / 互动细则

- **懒刷新**一次调用做三件事：过期者的心情 + 近况 + 小动态；当天同城氛围事件；主动敲门事件（每段 ≤1 人，可配 0~3）。人数不分批。
- **加好友**：被拒冷 1 段；累计被拒 3 次后不再主动申请；裁决解析失败重试一次，仍失败按婉拒处理并提示。
- **活动**：默认上限 6，发起时 2~10 可调；「去现场」到点后卡片手动点。
- **删除附近的人**：打招呼记录 / 档案 / 印象一起清；动态显示「已注销」；活动群移出。
- **世界书角色再扫描**：首次自动；世界书条目数变化自动；附近页手动「重新扫描」。
- **临时会话**：复用微信档位；不进主列表、不挂角标。
- **增量地名**：AI 返回「新增 / 已存在」，app 按名字精确匹配。

## 17. 实现与执行备忘

### 17.1 实现侧约定（按现有惯例）

- **存档**：地图 / 附近池 / 第 3 类档案 / 打招呼记录 / 印象 / 活动 / 动态全部进 `WechatStore` 按会话存，`@Serializable` 字段带默认值，旧存档缺地图时首次进地图触发初始化；新增序列化类同步 `app/proguard-rules.pro` keep。
- **协议兼容**：正文 `<location>` 与微信回复 / 朋友圈的位置字段都是可选；最终标签格式实现前贴给用户看。
- **导航**：地图 / 附近的人走 `WechatScreen.pageState` 推子页，和朋友圈同级。
- **i18n**：四语言同步。源是 `_i18n/wechat.tsv`（key→中文）+ `_i18n/translations.tsv`（key→en/ja/ko），`strings.xml` 与 `S.kt` 都是 `python tools/i18n_consolidate.py` 的产物，不手改（详见 §18.8）；字符串键按模块前缀：`wx_map_*` / `wx_nearby_*` / `wx_hi_*`（打招呼）/ `wx_feed_*`、`wx_activity_*`（动态与活动）。
- **调色**：地图色只加在 `WxTokens.kt`，暗色一套。
- **权限**：不新增。
- **单测**：路网（MST / Delaunay / 避让 / 确定性种子）、坐标校验兜底、标签解析、档案合成、刷新分段——纯算法全部 JVM 测。
- **门禁**：发版按四语言更新指引 + `verifyUpdateGuides` 走。
- **性能**：第一期不分批、不优化。

### 17.2 多 agent 执行流程

```
阶段 0 调研（只读 agent × 4，并行）→ 函数级落点清单
阶段 1 契约（主会话，一个 commit）
 ├─ 数据模型（一次加齐）/ 存档 schema（带默认值）/ R8 keep
 ├─ 模块宿主接口 + 四个空壳模块类 + runModuleGeneration（模块不碰 Comms / ViewModel）
 ├─ 页面路由 + 导航桩 + ViewModel 状态桩（各模块状态放自己的 holder 文件）
 ├─ WxMapEngine 接口签名 + 桩实现（M3 对着桩开发，合并时换真实现）
 ├─ 预埋钩子（syncWithStory 里调位置解析等一行）
 └─ 共享文件归属表 + 字符串键前缀
阶段 2 并行实现（worktree 隔离，每 agent 一个分支 agent/mX-*）
 第一波：M1 地图核心 | M2 位置协议 | M4 附近的人 | M5 打招呼闭环 | M3 地图 UI（对桩）
 第二波：M6 动态与活动（等 M4/M5 合并后用真接口）
阶段 3 合并与校验（主会话）：M1 → M2 → M4 → M5 → M3 → M6 串行合并 → 四语言 i18n
 → 全量单测 → assembleDebug → 装模拟器 app.tellev.debug 走场景
```

模块划分：

| 模块 | 内容 |
|---|---|
| M1 地图核心 | 存档读写、初始化 / 反馈重生成的 prompt、坐标校验与兜底、路网与环境布局算法（纯算法可单测） |
| M2 位置协议 | 正文 `<location>` 解析、微信回复 / 朋友圈位置字段、作息表、`syncWithStory` 接线 |
| M3 地图 UI | Canvas 分层绘制、图钉 / 雾团 / 底部卡片、偶遇流程、发现页入口 |
| M4 附近的人 | 三类来源生成、世界书扫描、附近页、心情懒刷新、档案合成与注入 |
| M5 打招呼闭环 | 临时会话、加好友裁决、转正、印象标签、主动敲门 |
| M6 动态与活动 | 同城动态墙、活动 / 活动群、氛围事件 |
| M7 收尾 | 四语言 i18n、更新指引、单测补齐、合并校验（主会话做） |

共享文件归属：

| 文件 | 谁改 | 其它 agent |
|---|---|---|
| `WechatModels.kt` / `WechatStore.kt` / `WxTokens.kt` | 只契约阶段改 | 要新字段回报主会话 |
| `WechatComms.kt` / `WechatStoryBridge.kt` | **只契约阶段改**（§18.5 / §18.6 预埋钩子） | 任何 agent 都不碰；AI 调用走 `runModuleGeneration`，注入走 `WechatModuleHooks` 桩 |
| `WechatPromptSlots.kt` / `WechatPromptKit.kt` | **不新增槽位**；只 M2 改两个默认文案函数（§18.10） | 各模块提示词写在自己文件的 internal 纯函数里 |
| `WechatViewModel.kt` / `WechatScreen.kt` | 契约阶段预埋路由与状态桩 | 各模块一行接线已预埋 |
| `strings.xml`（zh） | 每个 agent 只加自己前缀的键 | 合并冲突主会话解；四语言最后统一生成 |

每个 agent 的任务包：纪要相关章节 + 契约文件路径 + 落点清单 + 允许改的文件白名单 + 验收（自己模块单测跑绿、`compileDebugKotlin` 过）+ 回报格式（改了哪些文件 / 新增字符串键 / 需要契约改动的点）。

### 17.3 模型与授权

- 贵模型只做到「契约设计稿」（纪要落盘 → 调研 → §18），之后停下让用户切便宜模型再做契约代码与实现。
- 用户已一次授权（不再逐个问）：派发调研 / 实现 agent；在 `agent/mX-*` worktree 分支上 commit；串行合并进本地 `master` 并打合并 commit；跑 gradle 构建 / 单测 / `assembleDebug` / 装模拟器 `app.tellev.debug`。
- 仍需停下来问：`push`、打 tag、GitHub Release、`force push`、删用户数据。
- 子 agent 不单独指定模型，一律继承会话模型。

## 18. 契约设计稿（阶段 0 调研后定稿，供便宜模型照抄成代码）

调研纠正的三个假设：① i18n 源是 `_i18n/wechat.tsv` + `_i18n/translations.tsv`，`strings.xml`/`S.kt` 都是脚本产物（CLAUDE.md 那句「由 strings.xml 生成」已过时）；② 没有 sealed `pageState`，子页是 `rememberSaveable` 状态位 + `WxSlideOver` 全屏层；③ 微信回复协议**已有** `[定位]名|地址` 消息类型，聊天侧位置字段不用新造。另外：项目里零「好友申请」概念；`app/proguard-rules.pro` 是 `app.tellev.**` 通配，新 `@Serializable` 类不用加规则。

### 18.1 页面层（契约阶段一次做完）

- 地图、附近的人都做**全屏 `WxSlideOver` 层**（照朋友圈，盖住 tab），状态位 `showMap` / `showNearby` 加在 `WechatScreenContent` 的状态位区（`WechatScreen.kt:180` 附近），`BackHandler` 链加两条，根 Box 尾部各加一条 `WxSlideOver { WechatMapPage(viewModel) }` / `{ WechatNearbyPage(viewModel) }`，内容是契约建好的**空壳 composable**（`feature/wechat/map/WechatMapPage.kt`、`feature/wechat/nearby/WechatNearbyPage.kt`），M3/M4 填。
- `WechatDiscoverPage` 签名加 `onOpenMap` / `onOpenNearby`，新增两条 `WxCell`（`WxIconChip(WxIcMap, …)`、`WxIconChip(WxIcNearby, …)`，「附近的人」trailing 挂 `WxBadge(data.nearbyUnread, dot = true)`）；`WxIcons.kt` 新增 `WxIcMap` / `WxIcNearby`（`wxIcon("outlined-map", "<24 视口 path>")`）。
- 附近的人页内部的子页（个人卡、打招呼会话、动态、活动）由各模块在自己层内再推 `WxSlideOver`，**不碰 `WechatScreen.kt`**。
- `WxTokens.kt` 新增地图色（唯一允许 `Color(0x…)` 的文件）：
  ```kotlin
  @Immutable data class WxMapColors(paper, block, blockLine, roadCase, roadFill, water, waterEdge, park, parkTree, fog, pinBg, labelBg, labelFg, meDot, moodJoy, moodCalm, moodLow, moodAnnoy, moodGuard, pinHome, pinWork, pinCafe, pinSchool, pinPark, pinHospital, pinOther)
  val WxMapLight: WxMapColors; val WxMapDark: WxMapColors
  @Composable @ReadOnlyComposable fun wxMapColors(): WxMapColors = if (LocalWxPalette.current.isDark) WxMapDark else WxMapLight
  ```
  亮色按 §15（纸面 `#F7F5EF`、路 `#E3E1DC`、水 `#CDE4F2`、公园 `#DCEBD5`），暗色一套深灰蓝；心情五色与 §15.1 一致。

### 18.2 模块宿主（各模块不碰 `WechatViewModel` 的捷径）

`WechatViewModel` 是 3000+ 行单类、无 per-page holder；为让五个模块各写各的文件，契约让它实现一个宿主接口，模块只拿接口：

```kotlin
// feature/wechat/WxModuleHost.kt
internal interface WxModuleHost {
    val scope: CoroutineScope                      // viewModelScope
    val data: StateFlow<WechatData>                // 存档即真相
    val sessionId: StateFlow<String?>              // 当前绑定的正文会话
    val comms: WechatComms
    val store: WechatStore
    val settingsStore: WechatSettingsStore
    val dataStore: StDataStore                     // 读角色卡 / 世界书条目
    val storyBridge: WechatStoryBridge?
    suspend fun updatePhone(transform: (WechatData) -> WechatData): Boolean
    fun reportError(message: String)
}
```

- `WechatViewModel : WxModuleHost`，把 `comms` / `store` / `settingsStore` / `dataStore` / `storyBridge` / `_sessionId` 的可见性从 private 放宽到 `internal` 并 `override`。
- 四个空壳模块类，构造只收宿主：`feature/wechat/map/WxMapModule.kt`、`nearby/WxNearbyModule.kt`、`greeting/WxGreetingModule.kt`、`feed/WxFeedModule.kt`，各为 `internal class WxXxxModule(private val host: WxModuleHost)`；`WechatViewModel` 加 `internal val mapModule by lazy { WxMapModule(this) }` 等四个属性。模块状态 = 模块类自己的 `MutableStateFlow`，不进 `WechatData`。

### 18.3 数据模型（新文件 `core/wechat/WechatMapModels.kt`，全部 `@Serializable` + 默认值）

```kotlin
// —— 地图 ——
WxMapData(
  id,                       // 地图 id = 布局随机种子来源
  worldName, style,         // 世界/城市名、一句话风格
  places: List<WxPlace>,
  districts: List<WxDistrict>,          // AI 给的片区名（基于世界观，不兜底通用名）
  fogRegions: List<WxFogRegion>,        // 远方区域（描述）
  contactDefaults: Map<String, WxContactPlaces>,  // contactId → 家/工作/常去（作息表）
  myPlaceId, myFogRegion,   // 「我」的默认位置 / 在远方时的区域
  lastValidation: WxMapValidation?,     // 最近一次校验结果
  createdAtMillis, updatedAtMillis)
WxPlace(id, name, type,     // type ∈ home|work|school|cafe|park|hospital|shop|road|other
  x = -1f, y = -1f,         // 归一化 0..1；<0 = 缺坐标
  road = "",                // 所在道路（可空）
  region = "",              // "" = 本地主城；否则远方区域名
  description = "", manualName: String? = null,   // 用户改名
  source = "ai",            // ai | fallback
  fixed = false)            // 坐标被兜底修正过
WxDistrict(name, placeIds: List<String> = emptyList(), side = "")
WxFogRegion(name, description = "")
WxContactPlaces(home: String? , work: String?, hangouts: List<String>)
WxMapValidation(errors: List<WxMapIssue>, severe: Boolean)   // severe = 该走整图兜底
WxMapIssue(placeId = "", code, message = "")  // code ∈ overlap|outOfBounds|missingCoord|tooMany|badRegion|badRoad

// —— 附近的人 ——
WxNearbyPerson(
  id, name,
  source,                   // "worldbook" | "generated" | "user"
  worldBookRef: WxWorldBookRef?,   // 第 2 类；档案实时读条目
  region = "",              // "" 本地；远方区域名（进雾团）
  placeId,                  // 当前地点
  profile: WxNearbyProfile,  // 第 1/3 类结构化档案；第 2 类留空
  avatarPrompt = "", avatarPath: String? = null,
  mood: WxMoodState?,       // mood ∈ 愉悦|平静|低落|烦躁|戒备 + reason
  statusText = "",          // 最近在干啥
  recentNotes: List<String>,// 最近小动态
  impressions: List<String>,// 印象标签
  greetedByMe, greetedMe,   // 我打过招呼 / 对方来敲过门
  friendRequestCount, rejectedCount, rejectedSegment,   // 被拒冷 1 段、累计 3 次
  interacted,               // 已互动 → 永久保留
  persisted,                // 第 3 类 / 已互动 → 换一批不刷
  moodSegment,              // 心情所属刷新段 key
  promotedContactId: String?,   // 转正后的联系人
  createdAtMillis)
WxNearbyProfile(identity, appearance, personality, speechStyle, relations, bio)
WxMoodState(mood, reason)
WxWorldBookRef(bookId, entryId)
WxGreetingChat(personId, messages: List<WxMessage>, lastActiveSegment, ended)   // 打招呼记录，不进 chats
WxWorldBookScan(bookId, entryCount, characterRefs: List<WxWorldBookRef>, scannedAtMillis)

// —— 同城动态 / 活动 / 氛围 ——
WxLocalFeed(posts: List<WxFeedPost>)
WxFeedPost(id, authorId, authorKind /* nearby|contact|me */, text, imagePrompt, imagePath, createdAtMillis, placeId, likes: List<String>, comments: List<WxFeedComment>, fromAi)
WxFeedComment(id, authorId, authorKind, text, createdAtMillis, fromAi)
WxActivity(id, title, description, placeId, startMillis, organizerId, organizerKind, maxPeople = 6, participantIds, status /* open|live|ended */, groupId)
WxLocalEvent(text, placeId, segment)   // 同城氛围事件
```

`WechatData` 新顶层字段（`WechatModels.kt:714` 前，全部带默认值，旧档免迁移）：

```kotlin
map: WxMapData? = null
nearbyPeople: List<WxNearbyPerson> = emptyList()
greetingChats: List<WxGreetingChat> = emptyList()
nearbyUnread: Int = 0                  // 发现页「附近的人」红点，照 momentsUnread
nearbyRefreshedSegment: String = ""    // 懒刷新所属段
localEvents: List<WxLocalEvent> = emptyList()
localFeed: WxLocalFeed? = null
activities: List<WxActivity> = emptyList()
worldBookScans: Map<String, WxWorldBookScan> = emptyMap()   // bookId → 扫描结果
```

`WxContact` 新字段：`placeId: String? = null`（当前位置）、`placeRegion = ""`、`placeSource = ""`（story|wechat|routine|manual）、`placeSetAtMillis = 0L`（微信时间）、`worldBookRef: WxWorldBookRef? = null`、`nearbySource: String? = null`（转正来源）。`source` 继续用 `"ai"`，不加新值。

`WxMomentPost` / `ParsedMomentPost` 新字段：`location: String? = null`（朋友圈定位）。

`WechatTimeFormat.kt` 新增（契约阶段**直接实现**，不是桩）：`fun nearbySegmentKey(millis: Long): String` → `"yyyyMMdd#dawn|morning|afternoon|evening"`（0–6 / 6–12 / 12–18 / 18–24）+ `enum class WxDayPart`；附单测。

### 18.4 地图引擎接口（纯函数，M3 对桩开发、M1 填真）

```kotlin
// core/wechat/map/WxMapEngine.kt
interface WxMapEngine {
    fun validate(map: WxMapData): WxMapValidation   // 只挑错，不改数据（本地地点才计）
    fun layout(map: WxMapData): WxMapLayout         // 校验 + 兜底后的最终几何
}
// 几何类型不入存档
WxMapLayout(places: List<WxPlacedPin>, roads: List<WxRoadPath>, river: WxRiverPath?, parks: List<WxParkShape>,
            districts: List<WxDistrictShape>, fogAnchors: List<WxFogAnchor>, corrected: Boolean, wholeFallback: Boolean)
WxPlacedPin(placeId, x, y, road)          // 修正后的最终坐标
WxRoadPath(name, points: List<WxPoint>, kind /* main|link|alley */)
WxRiverPath(points: List<WxPoint>, width: Float)
WxParkShape(center: WxPoint, radius: Float, outline: List<WxPoint>)
WxDistrictShape(name, polygon: List<WxPoint>)
WxFogAnchor(region, cx, cy)               // 雾团锚点：围绕「我」的位置分布在画布边缘
WxPoint(x: Float, y: Float)

object WxMapRules {   // §14 常量，可调
    const val OVERLAP = 0.05f; const val MAX_LOCAL_PLACES = 16; const val ILLEGAL_RATIO = 1f / 3f
    const val PLACE_BUFFER = 0.06f; const val ROAD_BUFFER = 0.03f; const val RIVER_PLACE_BUFFER = 0.08f
    const val ALLEY_MAX_EDGE = 0.20f; const val ALLEY_PICK_RATIO = 0.2f; const val GRID = 12
    const val MARGIN = 0.02f; const val ROAD_EXTEND = 0.08f
}
class WxMapEngineStub : WxMapEngine   // 契约写：validate 永远无错；layout 只把有坐标的地点原样输出、无道路
class WxMapEngineReal : WxMapEngine   // 契约建空壳（TODO），M1 整文件重写：同名成路 / MST / Delaunay 抽边 / 避让 / 确定性种子
```

种子 = `map.id.hashCode()`；所有随机从 `kotlin.random.Random(seed + 要素序号)` 取。

### 18.5 `WechatComms` 钩子（契约阶段一次做完，之后**没有任何 agent 改这个文件**）

1. `internal suspend fun runModuleGeneration(sessionId, systemPrompt, userTurn): WxModuleGeneration`——包 `resolveProviderConfig` + `runGeneration`（非预设路径）；`WxModuleGeneration(ok: Boolean, text: String, error: String?)` 放新文件 `core/wechat/WechatModuleGeneration.kt`。模块的 AI 调用一律走它。
2. `generateContactAvatar` 抽出 `internal suspend fun generateAvatarImage(sessionId, key: String, prompt: String): AvatarImageResult`（落盘 `user/avatars/avai-<key>-<ts>.png` → 裁剪），原函数改为委托；M4 给附近的人生头像用。
3. `syncWithStory`：`store.update` lambda 内、`holder[0] = merged` 之前插一行
   `merged = merged.copy(data = WechatLocationOps.applyStoryLocations(merged.data, messages))`。
4. `appendReply`：解析出 `lines` 之后、`store.update` 之前插 `data = WechatLocationOps.applyReplyLocations(data, chatId, lines)`。
5. `buildWorldText`（:930）：`extra = (settings.worldBookExtraEntries[id]?.toSet().orEmpty()) + WechatModuleHooks.forcedWorldEntries(sessionId, id)`。

桩文件 `core/wechat/WechatLocationOps.kt`（M2 整文件重写）：`applyStoryLocations` / `applyReplyLocations` 先原样返回 data。
桩文件 `core/wechat/WechatModuleHooks.kt`：`forcedWorldEntries` 返回 `emptySet()`（M4 填：读档里 `worldBookRef` 指向该书且已转正的条目）；`storyArchiveEntries(data): List<WorldBookEntry>` 返回 `emptyList()`（M4 填：转正世界书角色条目强制注入 + 第 1/3 类档案条目，名字/别名为 keys）。

### 18.6 `WechatStoryBridge`（契约阶段，之后不改）

- 构造加 `stDataStore: StDataStore? = null`（读世界书条目正文用），`TellevGraph` / `TellevRoot` 接线处传入。
- `storyWorldBook()` 里：`content = WechatLocationPrompt.withStoryRule(storyEntryContent(...))`；`entries = listOf(rules) + WechatModuleHooks.storyArchiveEntries(data)`。桩 `WechatLocationPrompt.withStoryRule` 先原样返回（M2 填：在规则末尾追加 `<location>` 一行规则——进条目而不只改槽位默认文案，老用户存了槽位文本也收得到）。

### 18.7 提示词策略

- **不新增用户可编辑槽位**（设置页不膨胀）。各模块提示词都是模块文件里的 `internal` 纯函数（`buildXxxPrompt(inputs): String` + `parseXxxReply(text): Result`），可 JVM 单测；AI 调用走 `runModuleGeneration`。
- 打招呼临时会话：读 `settings.promptText(WechatPromptSlot.SINGLE)` 作为底（= 复用微信档位），再拼陌生人/半临时框架与对方档案；预设模式下同样只走非预设路径。
- M2 要改的既有文案：`WechatPromptKit.initialStoryWechatPrompt` 加 `<location>` 规则行；`initialMomentsPrompt` 的 `<post>` 加可选 `location="…"` 属性；STORY 槽朋友圈块同款。聊天侧不改（`[定位]` 已存在）。
- `<location>` 最终格式（实现前贴给用户看）：`<location>角色=地点</location>`，可多行；地点不在词典时写作 `角色=地点@城市`；正则扫整层正文（嵌在 `<game>` 等包裹里照样匹配），先按 `MessageReasoning.block` 剥思考块再扫。

### 18.8 i18n 流程（所有 agent 统一）

- 新键只追加到 `_i18n/wechat.tsv`（`key<TAB>中文`）；能翻的顺手追加 `_i18n/translations.tsv`（`key<TAB>en<TAB>ja<TAB>ko`），不能翻的留给 M7。**禁止手改 `strings.xml` / `S.kt`**。
- 跑 `python tools/i18n_consolidate.py` 生成；缺翻译只 WARN 回退中文，不阻塞。
- 键前缀：`wx_map_*`（M1/M3）、`wx_nearby_*`（M4）、`wx_hi_*`（M5）、`wx_feed_*` / `wx_activity_*`（M6）、`wx_discover_map_entry` / `wx_discover_nearby_entry`（契约）。
- 合并时 TSV 按文本解冲突，生成文件（四套 `strings.xml`、`S.kt`）**不合并、直接重跑脚本再生成**。

### 18.9 构建与验收命令（所有 agent 统一）

```
export JAVA_HOME=F:/ai/tellev/dev-env/jdk/jdk-17.0.13+11
export GRADLE_USER_HOME=F:/ai/tellev/dev-env/gradle-home
./gradlew :app:compileMvuValidationKotlin                       # 编译（任务名契约阶段核实一次）
./gradlew :app:testMvuValidationUnitTest --tests "app.tellev.core.wechat.map.*"   # 只跑自己模块
```

已知 flaky：`CreationViewModelPersistenceTest`、`ChatSessionManagementTest`。契约阶段核实：编译任务名、worktree 下 gradle 能否共用 `GRADLE_USER_HOME`（能则并行；不能则串行跑构建）。

### 18.10 模块任务包与白名单

| 模块 | 新文件（随便写） | 允许改的既有文件 | 禁止 |
|---|---|---|---|
| M1 地图核心 | `core/wechat/map/**`（EngineReal、Rules、Generator=初始化/反馈重生成 prompt+解析、LayoutMath）、对应测试 | `feature/wechat/map/WxMapModule.kt`（初始化/重新生成/反馈/改名） | 其它一切 |
| M2 位置协议 | `core/wechat/WechatLocationOps.kt`（重写桩）、`WechatLocationPrompt.kt`、作息表 `WechatRoutine.kt`、测试 | `WechatPromptKit.kt` 仅 `initialStoryWechatPrompt` / `initialMomentsPrompt` 两函数；`WechatReplyParser.kt` 仅 `ParsedMomentPost.location`；`WechatReplyAssembler.kt` / `WechatMomentsOps.kt` 仅朋友圈 location 落库 | Comms / StoryBridge / Models |
| M3 地图 UI | `feature/wechat/map/**`（MapPage、Canvas、Cards、EncounterSheet）、测试 | 无（导航/入口/图标/颜色契约已做） | WechatScreen / ViewModel / Comms |
| M4 附近的人 | `core/wechat/WechatNearby*.kt`（生成/刷新/扫描/档案合成）、`feature/wechat/nearby/**`、测试 | `WechatModuleHooks.kt`（填两个桩）、`WxNearbyModule.kt` | 其它 |
| M5 打招呼闭环 | `core/wechat/WechatGreeting*.kt`（会话/裁决/印象/敲门）、`feature/wechat/greeting/**`、测试 | `WxGreetingModule.kt` | 其它 |
| M6 动态与活动 | `core/wechat/WechatLocalFeed*.kt`、`WechatActivity*.kt`、`feature/wechat/feed/**`、测试 | `WxFeedModule.kt` | 其它 |
| M7 收尾 | — | 四语言翻译、更新指引、`WechatScreen` 微调、合并校验 | — |

每包内容：纪要对应章节 + §18 + 本模块的调研落点摘录 + 白名单 + 验收（自己模块测试绿、编译过）+ 回报格式（改了哪些文件 / 新增键 / 需要契约改动的点）。

波次：第一波 M1、M2、M3、M4、M5 并行（worktree 分支 `agent/m1-map` … ）；第二波 M6（等 M4/M5 合并后）。合并顺序 M2 → M1 → M4 → M5 → M3 → M6 → M7。

### 18.11 契约阶段的改动清单（便宜模型照做，一个 commit）

- 新建：`core/wechat/WechatMapModels.kt`、`WechatModuleGeneration.kt`、`WechatModuleHooks.kt`、`WechatLocationOps.kt`（桩）、`WechatLocationPrompt.kt`（桩）、`core/wechat/map/WxMapEngine.kt`（接口 + 几何类型 + Rules + Stub + Real 空壳）、`feature/wechat/WxModuleHost.kt`、`feature/wechat/map/{WxMapModule,WechatMapPage}.kt`、`nearby/{WxNearbyModule,WechatNearbyPage}.kt`、`greeting/WxGreetingModule.kt`、`feed/WxFeedModule.kt`。
- 修改：`WechatModels.kt`（新字段）、`WechatViewModel.kt`（实现宿主、四个 lazy 模块、放宽可见性）、`WechatScreen.kt`（状态位、SlideOver、BackHandler、发现页回调）、`WechatMePages.kt`（两条入口）、`WxIcons.kt`（两图标）、`WxTokens.kt`（地图色）、`WechatComms.kt`（§18.5 五处）、`WechatStoryBridge.kt` + `TellevGraph.kt` / `TellevRoot.kt`（§18.6）、`WechatTimeFormat.kt`（段 key）、`_i18n/wechat.tsv`（入口/标题键）。
- 测试：`WechatMapModelsTest`（新字段默认值 round-trip）、`WechatTimeFormatTest` 加段 key 用例；全量 `:app:testMvuValidationUnitTest` 绿后再分发。

## 19. 实装纪事（2026-12-22，后续会话从这里接手）

### 19.1 已落地（master 至 `00763e9`，模拟器 `app.tellev.debug` 全链路实测通过）

- **数据层**：`core/wechat/WechatMapModels.kt` 全部持久化模型；`WechatData` 新顶层字段（map / nearbyPeople / greetingChats / nearbyUnread / nearbyRefreshedSegment / localEvents / localFeed / activities / worldBookScans），`WxContact` 加 placeId/placeRegion/placeSource/placeSetAtMillis/worldBookRef/nearbySource。
- **架构接缝**（扩展模块一律走这些口，不碰 Comms / Models / ViewModel 主体）：
  - `feature/wechat/WxModuleHost.kt`：模块宿主接口，`WechatViewModel` 实现；四个模块类在 `feature/wechat/{map,nearby,greeting,feed}/`。
  - AI 调用统一 `WechatComms.runModuleGeneration(systemPrompt, userTurn)`（非预设路径）；头像出图共享 `generateAvatarImage(sessionId, key, prompt)`。
  - 位置解析钩子已预埋进 `WechatComms`：`syncWithStory` 里调 `WechatLocationOps.applyStoryLocations`（正文 `<location>` 标签，M2 实现），`appendReply` 里调 `applyReplyLocations`（`[定位]` 行）；作息回落 `WechatRoutine.effectivePlace`（过期回落，M3 地图已接）。
  - 注入：`WechatModuleHooks.storyArchiveEntries`（第 1/3 类档案条目 + 转正世界书角色条目，进 `storyWorldBook()` 同一本书）+ `forcedWorldEntries`（微信请求 `extra` 强制注入）；打招呼临时会话闭环在 `WechatGreetingOps` / `WechatNearbyKnock`（M5）。
  - 偶遇 / 「去现场」开场回正文：`WxFeedModule.goOnsite` / 地图偶遇弹层 → `TellevGraph.wechatEncounterOpening` → `TellevRoot` 关微信层切聊天 tab → `ChatScreen(pendingInput)` 预填正文输入框。
- **实测已验证**（勿重复回归）：发现页两入口、地图 AI 初始化（白银市·星河区，路网/河/公园/片区/雾团/我的位置）、图钉底部卡片、附近的人（世界书扫描出角色 + 首批生成 + 心情懒刷新 + **主动敲门置顶区**）、打招呼临时会话、加好友长按删除、附近动态（AI 动态带定位 + **AI 顺带发起活动**）、附近页双 tab。

### 19.2 遗留问题（**2026-12-23 已全部修完**，剩余 TODO 见 `AI_TASKS.md` §7.1）

| # | 遗留 | 现象 | 位置 | 状态 |
|---|---|---|---|---|
| 1 | 雾团锚点未贴边 | 雾团画在画布中部而非「我」周围的边缘带 | `core/wechat/map/WxMapEngine.kt` 的 `WxMapRules.FOG_RADIUS/FOG_EDGE_MARGIN` 与 Real.layout 的 fogAnchors 段 | 已修：`rayToCanvasBorder` 射线贴边 + 药丸向内钳位（`99eea0d`） |
| 2 | 地点标签重叠无消解 | 相邻地点的名字标签互相叠压 | `feature/wechat/map/WxMapCanvas.kt`（几何层可加标签避让或缩放分级显示） | 已修：`wxMapPlaceLabelOffsets` / `wxMapDistrictLabelCenters` 候选位避让（`301789e`） |
| 3 | 动态配图只有占位 | `WxFeedPost.imagePath` 字段留好但生图管线未接，UI 显示「配图待生成」 | `core/wechat/WechatLocalFeedOps.kt` + `WxFeedModule`；接图走 `generateAvatarImage` 同款 MediaGenerationRunner 路径 | 已接：后台 `generateAvatarImage` 回填 `imagePath`；端到端实测待生图通路恢复（`29e1b11`） |
| 4 | 「发消息」「进群」占位 | 动态卡上已是好友的作者点发消息只弹提示；活动建群后无跳转入口 | `WxLocalFeedTab` / `WxFeedModule.requestOpenChat`；要 `WechatScreen` 的 pageState 跳转接线（M6 当时禁改） | 已修：`chatContactIdFor` + `WechatScreen.openChatFromModule`（`36f0431`） |
| 5 | 敲门频率未接设置项 | 设计 §8 允许每段 0~3 可配，现硬编码每段 1 人 | `WechatGreetingOps.MAX_KNOCKS_PER_SEGMENT`；要设置页槽位 | 已修：`WechatSettings.knockMaxPerSegment` + 「我 → 附近的人」设置页（`8ee1d3f`） |

### 19.3 发版前必做

- 本功能新增发现页两个入口 + 全套交互，**发版必须**按 AGENTS.md 门禁更新四语言 `assets/guide/update/{zh-CN,en,ja,ko}.md`（含 `<!-- release-version: X -->`）并跑 `:app:verifyUpdateGuides`。
- i18n：全部新键已在 `_i18n/wechat.tsv` + `translations.tsv`（四语言齐），`strings.xml` / `S.kt` 是脚本产物——**不要手改**，改键后跑 `python tools/i18n_consolidate.py`。
