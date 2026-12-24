# 第八轮业务服务

从清单的 `provides` 声明接管项。申请 `service.replace`，让用户在连接页选择提供者。页面在 `ui` 声明包内 HTML，服务处理器在 `main.js` 的 `activate(ctx)` 里用 `ctx.provide(name, handler)` 注册。调用端需要 `service.call` 和相应的业务权限。调用链的中间插件同样要有读取和写入本次数据的权限。宿主保留接口见[宿主接口](host-api.md)。

同一插件可并发处理多个请求。每次 `ctx.provide` 或 `ctx.provideStream` 调用各自继承发起方的权限和会话。处理器要用 `await` 或返回 Promise 等待它发起的调用、发出的事件和消费的流结束。处理器退出或请求被取消时，中枢会取消仍在等待的下游任务，已经完成的写入会保留。不要把会话、附件授权或操作凭证放进插件全局变量供下一次请求使用。

## 页面和导航

页面接管需要 `ui.register`。从 `window.tellev.plugin.params` 读取 `route` 及获准的上下文。打开系统选择器、密钥编辑器、导入导出或完整面板保留用户确认过程。

| 服务 | 入口和行为 |
| --- | --- |
| `app.startup` | `settings.read`。冷启动时接收 `currentVersion`。返回 `{items:["guide/onboarding","guide/update","notice/preset","notice/community","welcome"]}` 的有序子集。参考 `host.app` 的 `startup`，上限 5 项，空数组可跳过 |
| `app.guide.ui` | 接管上列页面以及手动重看。通过 `host.app` 的 `guide.read` 获取当前应用语言的内容。使用 `languageTag` 选择界面文案，使用 `pages` 构建分页。关闭启动页时授予 `settings.write` 才会记为已读。手动重看不会更改标记 |
| `app.update.check` | `network`。接收 `currentVersion, automatic`。返回 `host.app` 的 `update.check` 结果，或按用户偏好隐藏提示并返回 `{available:false}`。只有本机检查过的 `offerId` 能打开安装确认 |
| `app.tabs` | 申请 `ui.register`。输入 `{available:string[]}`，返回 `{tabs:[...]}`。每项可用已有路由、`{route,label}` 或自己包内的 `{page:"ui/index.html",label}`。去重后最多 7 个，移除扩展标签会保留插件管理 |
| `character.ui` / `worldbook.ui` | 列表、详情和编辑入口。传入 ID 时分别需 `character.read` 或 `worldbook.read`，优先用 `host.library` 读写 |
| `chat.picker.ui` | 只替换选角页面。在 `chat.engine` 选择角色，排序、列数和置顶通过 `host.settings` 保存 |
| `extensions.ui` / `settings.logs.ui` | 扩展管理和调用统计。分别调用 `extensions.manage` 和 `host.settings` 的 `logs.read` |
| `media.library.ui` | 接管正文预览和模拟微信的媒体库。使用 `media.library`，不依赖官方微信页面 |
| `social.wechat.ui` | 路由包括 `wechat`、`wechat/chat` 和 `wechat/moments`。聊天有 `chatId` 时申请 `wechat.read`。要绑定通话控制器和自动同步，需开启微信且具备 `storage, service.call, wechat.read, wechat.write, chat.read, character.read` |
| `social.wechat.incoming.ui` | 还需 `wechat.read`。接收 `wechat/incoming, pendingId, contactId`。用 `social.wechat.call` 接听或拒接。只关闭页面会隐藏当前弹窗 |
| `social.wechat.banner.ui` | 还需 `wechat.read`。接收 `wechat/banner, title, preview, count, chatId?`，可用 `ui.openHostRoute('wechat')` 进入对应聊天或动态 |

`chat.gesture` 用 `ui.register, chat.read` 接收 `{gesture:"send.longPress",sessionId,messageId}`。返回 `{action:"confirmRegenerate"}` 延用原确认框，`handled` 表示已接管，`ignore` 忽略。`chat.card.layout` 使用 `ui.register` 接收 `widthDp, availableHeightDp, viewportDependent`，返回 `{mode:"viewport"|"content",maxHeightDp}`。无需发送角色卡 HTML。

用 `window.tellev.ui.openHostRoute(route)` 打开当前选中的提供者。支持原有顶层路由，也支持 `characters/create`、`characters/detail/<id>`、`world/book/<id>`、`world/book/<id>/entry/<id>`、`creation/home`、`creation/editor`、`creation/edit/character/<id>`、`creation/edit/world/<id>`、`creation/from-character/world/<id>`、`guide/onboarding`、`guide/update`、`settings/tts`、`settings/imagegen`、`settings/providers`、`wechat/wallet`、`wechat/media`、`chat/picker/layout`。ID 用单个未经 URL 编码的路径段。另见 SDK 的 `HostRoute`。宿主面板 `host.panel` 只打开受控的内置界面。

## 列表、主题与剧情来源

- `character.list` 决定角色库、聊天选角和附属角色候选。`worldbook.list` 决定世界书列表、角色绑定和微信候选。`preset.list` 决定聊天、设置及微信的预设候选。页面向所选提供者传 `available:[{id,category?}]`。按展示顺序返回 `characters`、`worldBooks` 或 `presets` 数组，元素可用 ID 或 `{id,category?}`。同名预设用 `OpenAi, TextGen, Kobold, NovelAi` 区分。页面忽略重复及未知 ID，保留本地原件，筛选不会删除存档或更改已选预设。直接调用可不传 `available`，需要资料摘要时通过 `host.library` 或 `host.settings` 查询。
- `theme.current` 接收保存的 `mode` 和 `accent`，例如返回 `{mode:"Dark",accent:"Forest"}`。全局连接控制应用及跟随主题的微信窗口。模式为 `Light, Dark, System`，配色取值见 SDK 的 `ThemeChoice`。退出服务或进入恢复模式后使用原设置。主题服务只影响显示，持久化变更需另获写入权限。
- 微信使用 `chat.session.current` 确定请求所属剧情。对传入的 `sessionId` 返回 `{active:true,id:sessionId,characterId}`，也可用 `{active:false}` 不提供剧情。`character.current` 根据 `characterId` 返回 `{active:true,id,name,description?,scenario?}`。ID 必须与请求一致。
- `chat.history` 的 `offset` 从最新消息往前算。微信按每页至多 200 条发送 `{sessionId,offset,limit,available:[消息ID]}`，页内按时间从早到晚。返回 `{sessionId,messages:[{id,content?}]}`。一个 ID 只能来自本页且只出现一次。省略 `content` 时保留原文，返回文本只在请求和预览中使用。需要原数据时调用 `host.conversation` 的 `history`，该接口的 `offset` 从最早一条算起。两者的分页方向不同。
- 直接调用 `character.current`、`chat.session.current`、`chat.history` 时可以省略筛选字段。来自已有会话的嵌套调用继承会话，显式冲突会被拒绝。

## 酒馆全局变量

在 `tellev.compat.st` 下连接 `variables.get` 和 `variables.set`。全局变量命令、列举和条件读取会遵循连接。脚本本地变量保留各自作用域，提示词的同步宏解析仍使用其输入快照。

- 读 `{action:"get",key}` 返回 `{exists:true,value:"2"}`。不存在时返回 `{exists:false,value:""}`，也可返回 `{value:null}`。列举 `{action:"list"}` 返回 `{keys:["score"]}`。
- 写入 `{action:"set",key,value}` 与删除 `{action:"delete",key}` 返回 `{ok:true}`。原先省略 `action` 的单键读写仍有效。加减用 `{action:"add",key,value:"-1"}`，在提供者内一次完成并返回 `{ok:true,value:"1"}`，要同时授予 `chat.read` 和 `chat.write`。
- 提供者可以使用自己的存储或调用 `host.conversation` 的 `variable.get, variable.set, variable.delete` 并传 `scope:"global"`。不要在同一个变量处理器里回调自身。

## 保存前处理文本

要替换原生正则及宏展开步骤，在 `provides` 声明 `chat.text.process` 并获得 `service.replace, prompt.modify, chat.read, chat.write, character.read`。保持原生处理，只需在处理前后调整文字时，使用 [消息管线](events.md)。

```js
ctx.provide("chat.text.process", p => {
  const text = p.phase === "greeting"
    ? p.text.replaceAll("{{user}}", () => p.context?.userName ?? "")
    : p.text
  return { text, variables: { lastPhase: p.phase } }
})
```

- `phase` 分为 `greeting`（首次处理所选开场白）、`input`（写入输入）、`reply`（模型回复）和 `edit`（编辑已有消息）。同时提供 `role, text, sessionId, depth, isEdit, includeNormal, expandMacros`。重选已处理且内容未变的开场白会复用保存结果。处理范围不包括只用于屏幕显示的正则。
- `context` 包含宏可用的姓名和本次局部变量等数据。`messages` 是当前会话的文字快照。`characterData` 去掉了头像路径和原始卡片副本。参与方获 `preset.read`、`worldbook.read`、`settings.read` 时分别提供 `presetData`、`worldEntries`、`globalRegexScripts`。不转发实时变量存储或脚本执行器。
- 必须返回字符串 `text`。`variables` 按顶层键写入会话变量，`unset` 为删除键名数组，不能与写入键重复。省略两者可保留所有原值。对不可公开字段的改动和错误格式会中止处理。输出直接供保存流程使用，后续 `regex.apply` 等已有管线仍可运行。
- 调用方需 `service.call, chat.read, chat.write, character.read`。默认按聊天引擎的连接选择处理器。引擎委托 `host.conversation.apply` 创建会话、切换开场白或编辑消息时继续使用它自己的连接。发起方和受托插件都应具备所需权限。要按原文替换指定候选，使用 `replaceText` 并带上原文和候选编号。
- 单独调用原生处理器时，至少传 `{phase:"input",role:"user",text:"Hi {{user}}",context:{userName:"Alice"}}`，会返回处理后的文字和会话变量变化。独立调用只对传入的快照执行正则和宏展开，不会访问当前会话的实时脚本环境或自动保存。

## 记忆管理的调用方

内置聊天页使用 `tellev.chat-ui` 的 `memory.status` 和 `memory.manage` 连接，处理模式初始化、状态、重建和纠错。单独替换聊天引擎时仍可管理记忆。读取权限被撤销时清空页面上的旧记录。正文引擎使用自己的 `memory.retrieve` 和 `memory.record`。延迟整理保留发起插件和上游授权，到期重新检查连接。要直接管理共享记忆档案，见[共享长期记忆](host-api.md#共享长期记忆)。

## 聊天命令

原生输入框发送普通文本时先调用 `chat.send`，参数为 `{text}`。替代服务可自行处理后返回 `{sent:boolean}`。若要继续交给原调用方选定的 `chat.engine`，请只返回 `{forward:"处理后的文本"}`，由中枢转发一次，并给调用者返回 `{sent:boolean}`。转发需要 `service.call`、`chat.write` 和发起时的 `sessionId`。调用时请在选项里传入会话编号。包含附件、系统消息或编辑目标的发送直接使用 `chat.engine`。

`chat.engine` 对状态使用 `chat.read`，改动需 `chat.write`。确认真实操作成功后再给回执。引擎收到下表中的选择和编辑命令时，可在处理器内调用 `ctx.call("host.conversation", {action:"apply",command:p})`，把命令交给活动聊天的同一写入队列。外部页面和普通服务没有这项临时委托。不要回调同一个 `chat.engine`。

| action | 传入 | 成功字段 |
| --- | --- | --- |
| `status` | 无 | `sessionId, isGenerating` 等 |
| `send` | `text`、可选 `role, editMessageId, attachments`。编辑用户消息并重生成使用该命令。图片使用 `handle`，需 `media` | `accepted:true` |
| `stop` / `regenerate` | 后者可带 `messageId` | `stopped:true` / `started:true` |
| `selectCharacter` / `switchSession` / `createSession` | `characterId` / `sessionId` / 无 | `selected`、`switched` 可返回所选 ID 或 true，新建用 `created:true` |
| `deselectCharacter` / `renameSession` / `deleteSessions` | 无 / `sessionId,title` / `sessionIds,confirm:true` | `accepted:true` |
| `swipeMessage` / `editMessage` / `deleteMessage` | `messageId` 和 `direction:1或-1` / `content` / `confirm:true` | `accepted:true` |
| `replaceText` | `messageId, previousContent, swipeIndex, content`，调用上下文必须有当前 `sessionId`。按原文和候选编号比对，原样写入，不重跑正则与宏。额外要求 `chat.read` | `accepted:true`，冲突时 false |
| `selectPreset` / `selectPersona` | `presetId` 或 `personaId`。前者加 `preset.read, preset.write`，后者加 `persona.manage` | `accepted:true` |

### 原生聊天页的流式预览

需要逐段显示文字时，在清单中同时声明 `"provides":["chat.engine"]` 和 `"serviceSpecs":[{"name":"chat.engine","streaming":true}]`。调用 `ctx.provide` 注册常规命令，再用 `ctx.provideStream("chat.engine", async (p, emit, signal, call) => { ... })` 注册预览。聊天页仅对当前会话的 `send` 和 `regenerate` 使用所选引擎的流。其他命令和普通 `ctx.call` 继续走常规处理器。

1. 用 `emit("一段正文")` 追加文字，用 `emit({type:"reasoning", text:part})` 追加模型另行提供的说明。两项共用 2,097,152 个 UTF-16 单元的限制。请按段发送，持续超出接收队列将得到 `STREAM_OVERFLOW`。
2. 预览与存档分开。引擎决定何时写入。需要共用历史时，申请 `service.call, chat.read, chat.write`，用 `host.conversation` 的 `history` 核对会话与版本，再用 `message.append` 添加消息，或用 `message.swipe` 给末条回复新增候选。读取最后一页时留意 `total` 和 `hasMore`。
3. 发送结束调用 `emit({type:"done",data:{accepted:true}})`，重新生成结束调用 `emit({type:"done",data:{started:true,messageId:p.messageId}})`。错误、缺少回执、拒绝和超时均不会再次调用常规引擎。没有注册流时仍按原来的方式调用。
4. 用户停止或切换会话时，用 `signal.onAbort` 取消下游工作，写入前检查 `signal.aborted`。中枢不会撤回已经提交的消息。流只展示本次请求的进度，插件仍负责管理自己的状态。

### 提示词输入

`prompt.build` 在正文、微信预设回复和 AI 代发中按消费者连接运行。额外授权 `worldbook.read`、`preset.read` 时可读取 `worldBooks`（含本轮临时世界书）和 `presetData`。不能假设这些字段总存在。处理消息和时间提醒前先读[处理阶段](events.md)。

- 传入 `worldBooks`、`presetData` 时官方引擎按本轮快照处理，尤其要区分空列表与未传列表。快照不会保存回资料库。`characterData`、`supportingCharacters` 需要 `character.read`。`macroMessages` 需要 `chat.read`，用于宏处理。`inputAlreadyInHistory:true` 时避免重复添加本轮输入。全局正则 `globalRegexScripts` 另需 `settings.read`。不传本地文件路径或密钥。
- 返回 `{messages:[{role:"user",content:"…"}]}`，可包含 `stop,tailPrompt,maxTokens` 和 `diagnostics:{activatedWorldEntryIds,estimatedTokenCount,warnings}`。没有有效消息或消息不完整会得到 `INVALID_RESULT`。

### 模型查询

声明 `llm.models` 后可单独接管连接测试和模型列表。接收 `{action:"test"|"list",providerType}`。前者返回 `{available:true,message:"Offline"}`，后者返回 `{models:[{id:"small",displayName:"Small"}]}`，列表也可使用字符串。兼容旧版只返回 `models` 的处理器。每次最多 1024 个模型。调用者需 `llm.invoke` 或 `provider.manage`。管理权限不能发起文本生成。联网仍需授权，禁止在回执中包含供应商密钥或原始响应头。

微信独立接口的目录也使用 `llm.models`。第三方页面可按保存的档案 ID 在 `host.wechat` 调用 `api.test` 或 `api.models`，提供者只收到动作和提供商类型。用户配置的独立地址、密钥和请求体不会传给目录插件。

### 生图连接与测试

`media.connect` 给服务提供者的参数只有动作。内置服务使用当前保存的配置，原生设置页还可在本机检查尚未保存的草稿。第三方实现可以使用自己的配置或离线列表，不能向调用者索要供应商密钥。

- `{action:"comfy.lists"}` 返回至少一个列表。示例为 `{checkpoints:["a"],checkpointLabels:{a:"Model A"},samplers:["euler"],failed:["loras"]}`。还支持 `schedulers` 和 `upscaleModels`，每类至多 4096 项，每个文件名或标签最多 1024 个字符。标签的键须在 `checkpoints` 中。`failed` 仅列举失败的类别。刷新配置档会沿用相同地址下已有的未更新类别。
- `{action:"novelai.test"}` 返回 `{available:true,message:"Offline"}`。`message` 可省略。
- 若要选定某个已有配置档并持久化刷新结果，使用 `host.settings` 的 `media.profile.connect` 并提供 `name` 和 `revision`。用户切换或修改配置后，发生冲突须重新读取。
- 设置页的生成测试通过 `image.generate` 或 `media.generate` 请求，使用单独的 `media-test` 标识。选用第三方时不依赖内置工作流是否已配置。

## 长期记忆

`memory.record` 在回复后运行，`memory.retrieve` 在下次发言前检索，`memory.status` 与 `memory.manage` 管理同一会话。`memory.embed` 仅接收 `{input}` 和调用上下文。返回非空、长度不超过 65536 的有限数值数组 `{vector:[0.5,0.1]}`。用户可以只换向量计算。内置索引与不同提供者之间不混用向量。更换后执行 `memory.manage` 的 `rebuild_vectors`。

共用存档时先用 `host.conversation` 读取 `memory.read` 返回的 `revision`，生成后带回同一版本，遇到冲突刷新。`memory.select` 仅供用户初次选定模式，使用另一字段 `chatRevision`。删除、批量覆盖及修正要求见[共享记忆](host-api.md#共享长期记忆)。

## 模拟微信

使用 `sessionId` 绑定会话，换会话后停止旧操作。对接共用存档使用 `host.wechat` 的 `read`、`update` 和 `revision`。下表默认读需要 `wechat.read`，改变状态另需 `wechat.write`。调用模型的操作还需 `chat.read, character.read, worldbook.read, llm.invoke`。内置联网模型另需 `network`。可按消费方或全局明确选择离线 JS 流式 `llm.generate`，无需原生密钥。插件通过 `host.network` 联网仍检查调用链。微信预设回复和代发另需 `preset.read, prompt.modify`。请求前告知可能的费用。操作回执用 `{ok:true}` 或 `{accepted:true}`，异步通话状态以读取或事件为准。

| 服务 | 参数与结果 |
| --- | --- |
| `social.wechat.sync` | 再需 `chat.read`。自动同步和手动同步都传 `sessionId,messages,readChatId?`。每楼有 `id,role,name,content,createdAtMillis`。提交后返回 `{synced:true}`。读取存档用 `host.wechat` 的 `read`，再次发起 `sync` 会触发循环检查 |
| `social.wechat.status` | 默认读状态。带 `action:"reconcile"` 时另需 `storage, chat.read, wechat.write`。替换生命周期服务时可监听 `chat.session.deleted`，用 `host.wechat` 的 `archive` 归档已删除会话 |
| `social.wechat.story` | 还需 `chat.read, prompt.modify`。`{sessionId,imageRules}` 返回 `{book}` 或空对象，使用世界书结构，限定本轮 |
| `social.wechat.clock` | 要求 `chat.read`。`read` 返回 `millis,targetVersion,synced,canWriteStory`。`infer` 调用模型推断时间，返回 `millis,targetVersion` 或失败 `reason`。`set` 传 `millis,targetVersion?,writeStory?`。开启正文写回另需 `chat.write`，由所选 `chat.engine` 处理 `replaceText`。返回 `ok,writeRequested,written`，时钟保存与正文写回分别确认。版本冲突时重读 |
| `social.wechat.avatar` | 需要 `media`。`ready` 返回 `{ready}`。`prompts` 调用模型，传 `contactIds,poses?`，返回 `{prompts:{联系人的ID:"提示词"}}`。`generate` 传 `contactId,prompt?`，成功保存后返回 `{ok:true}`。缺省使用联系人的提示词。第三方头像插件可通过 `host.wechat` 的 `avatar.set` 交付，避免返回路径。批量任务逐人生成并分别统计 |
| `social.wechat.wallet` | `read` 返回 `balanceCents,wallet,revision`。`initialize` 调用模型。`edit` 带 `field:balance/debt/assets` 和十进制金额字符串 `amount`。`redpacket/transfer` 带 `chatId,amount,note?,target?,count?`。`claim/answer` 带 `chatId,messageId`，后者传 `accept`。写入建议带 `revision` |
| `social.wechat.relationship` | `read` 返回 `relationships,relLogs`。`clear/analyze/preview` 带 `contactId`。预览需要 `chat.read, character.read, worldbook.read`，返回 `story,world,wechat` 或空对象。`batch` 带 `contactIds`，返回 `succeeded,failed`。分析和批量分析调用模型 |
| `social.wechat.proxy` | `send` 带 `chatId,instruction`，调用模型并直接代发。成功时 `dropped` 表示过滤掉的数量 |
| `social.wechat.chat` | `reply,regenerate,stop` 带 `chatId`，重新生成要有 `staleIds`。`moments.refresh,interactions,contacts.generate` 触发生成。`message.media` 带 `chatId,messageId`，`moment.media` 带 `postId,imageId`，媒体操作另需 `media` |
| `social.wechat.call` | `read` 返回通话快照。`start` 带 `chatId,openingText?`，取消拨号用 `cancelDial`。`accept/decline` 必须带事件对应的 `pendingId`。拨号、接听、生成按模型调用授权 |

原生微信页的回复、重新生成、停止、朋友圈、通话、钱包、攻略和代发使用相同的服务。完成操作后返回 `{ok:true}` 或 `{accepted:true}`。页面会重读对应存档。变更请通过受控接口落盘，返回成功本身不改余额或聊天记录。可按动作增加以下字段。

- 回复可返回 `incomingCall:true`。重新生成携带 `staleIds`，先核对消息归属。停止会取消原来的等待，再发送 `stop`。
- 代发可返回 `sent,dropped,reasons`。`reasons` 依次填写 `NOT_ME`、`BAD_AMOUNT`、`NO_WALLET` 或 `OVER_BALANCE` 对应的原因代码。请勿在原因中重复消息正文。
- 朋友圈可返回 `addedPosts,addedLikes,addedComments,unrouted` 和 `skipped:[{kind,name,post?}]`，其中 `kind` 为 `POST`、`LIKE` 或 `COMMENT`。攻略自动分析会检查保存的分析进度，避免无进展时重复发起请求。

`contacts.generate` 可带 `mode:"APPEND_NEW"` 或 `"REPLACE_ALL"`，提供者返回 `{ok:true,contacts:[{id,nickname,...}]}` 供调用者选择，生成阶段不要写通讯录。页面先在 `host.wechat` 读 `revision`，再调用生成服务，把确认的候选交给 `contacts.merge`。跨会话复用同角色联系人用 `contacts.previous` 和 `contacts.inherit`。旧版本冲突后先刷新，让用户重新确认。头像和通话背景只用资源句柄，详见[写入约定](host-api.md)。

通话接通后的请求必须带 `callId`。可执行 `hangup,minimize,expand,stop,generate,screenshot,alternate`，发言用 `message(text)`，动作用 `act(actId,text)`，静音用 `mute(muted)`，镜头用 `camera(rear,target?)`，遮挡用 `cover(covered)`，道具用 `prop(propId,count?)`。括号内均为同一请求对象上的字段。使用 `social.wechat.call.changed` 刷新。后端服务、微信主页、来电和横幅可以分别由不同插件接管。

### 在原生页面使用第三方通话服务

调用 `social.wechat.call` 时带上 `sessionId`。处理器可以完全自行维护通话，也可以在返回前使用 `call.callToken`，把本次原始操作交给共享的通话界面及记录。每个凭证只对当前调用、会话和提供者有效，最多用一次。不要保存、记录或发给其他插件。`read` 的同一接口可读回小窗、静音和通话编号。

```js
ctx.provide("social.wechat.call", async (request, call) => {
  if (!call.callToken) throw Error("需要在调用时指定会话");
  return ctx.call("host.wechat", {
    action: "call.apply", callToken: call.callToken
  });
});
```

`call.apply` 只执行用户发起的原指令，不能更改操作、接听对象或消息。转交通话接通指令时默认由插件安排开场白。需要自动调用已选模型时，转交方显式传 `autoReply:true`，且原请求没有禁用自动回复。`accepted:true` 仅表示受理，请再监听 `social.wechat.call.changed` 并读取状态。直接使用内置通话服务时沿用自动开场，原请求传 `autoReply:false` 可关闭。

## 资料和播放

- `media.library` 的 `list,read,delete` 参数与 `host.gallery` 一致。可在服务中调用后者筛选宿主媒体，原生展示器根据 ID 映射到已授权的存档记录。跨插件传递自有资源时通过 `host.resources` 授权读取。自建媒体源可配合 `media.library.ui` 自行展示。
- `audio.tts` 需 `media`。`voices` 返回 `{voices:string[]}`，`synthesize` 接收 `voice,text,cfgValue?,inferenceTimesteps?,emotion?`，返回 `{handle}` 或 `{base64}`。句柄由提供者拥有，内容为 WAV。终端播放、缓存和预生成使用 `host.audio`。语音服务内部不要递归调用宿主合成。
- `extensions.manage` 与 `host.extensions` 共用以下操作和授权，详见[宿主接口](host-api.md)。提供者需要 `settings.manage, storage`。保留用户权限弹窗，不接收安装目录、任意脚本或密钥。
