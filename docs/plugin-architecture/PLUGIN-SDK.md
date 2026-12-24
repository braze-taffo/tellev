# Tellev Plugin SDK 与工具链文档

## 1. 目录结构

- `plugin-sdk/schemas/manifest.schema.json`：清单 JSON Schema 权威定义
- `plugin-sdk/tellev-plugin-sdk.d.ts` 提供 TypeScript API 与公共数据类型定义
- `plugin-sdk/service-catalog.generated.json`：由 `PluginModels.kt` 自动提取的公共服务/事件/插槽/管线目录
- `plugin-sdk/tools/validate-plugin.mjs`：零依赖离线校验器（与 Kotlin `PluginManifestValidator` 规则对齐）
- `plugin-sdk/tools/package-plugin.mjs`：零依赖 `.tvplugin`（ZIP）打包器
- `skills/tellev-plugin-developer/`：面向 AI Agent（Codex / Claude Code / Antigravity）的官方插件开发 Skill、11 份参考手册与 3 套最小模板

## 2. 快速验证与打包命令

```bash
# 校验单个插件目录
node plugin-sdk/tools/validate-plugin.mjs examples/plugins/community-mini-social

# 打包为可安装的 .tvplugin 包
node plugin-sdk/tools/package-plugin.mjs examples/plugins/community-mini-social app/build/plugin-packages/community-mini-social.tvplugin

# 从 Kotlin 源码重新生成服务目录 JSON
node skills/tellev-plugin-developer/scripts/generate-service-catalog.mjs
```

## 3. 独立示例插件清单（`examples/plugins/`）

| 目录 | 插件 ID | 验证的核心能力 |
| --- | --- | --- |
| `community-alt-shell` | `community.alt-shell` | 替换首页、四语指引与公告（`app.home` 和 `app.guide.ui` 可分别指定） |
| `community-dramatic-prompt` | `community.dramatic-prompt` | 第二套可替换提示词引擎（替换 `prompt.build`） |
| `community-offline-llm` | `community.offline-llm` | 第二套模型供应商（明确标识离线测试模型，流式+取消） |
| `community-chat-tools` | `community.chat-tools` | 聊天输入栏与消息菜单动态扩展按钮 |
| `community-message-stats` | `community.message-stats` | 零 WebView 后台统计插件（QuickJS 事件监听 + 会话隔离存储 + 状态条） |
| `community-mini-social` | `community.mini-social` | 第三方微信类复杂应用验证（多 Tab 独立 WebView + QuickJS 后台同步 + 提示词注入 + 全局通知） |
| `community-cultivation-core` | `community.cultivation-core` | 声明官方未预料的自定义服务与事件 (`cultivation.*`) |
| `community-cultivation-alchemy` | `community.cultivation-alchemy` | 消费另一第三方插件自定义服务 + 监听突破事件 + 独立页面 |
| `community-pocket` | `community.pocket` | 媒体库页面、底部标签与悬浮相册（`media.library.ui`、`app.tabs`、`app.overlay`） |
| `community-story-markers` | `community.story-markers` | 11 个插槽，消息保存与展示，自定义事件和横幅跳转 |
| `community-keyword-memory` | `community.keyword-memory` | 关键词记忆 |
| `community-quick-reply` | `community.quick-reply` | 快捷回复 |
| `community-vn-chat-ui` | `community.vn-chat-ui` | 替换聊天界面 |

## 4. 替换聊天引擎

插件在 `provides` 中声明 `chat.engine`，申请 `service.replace`、`chat.read` 和 `chat.write`。用户授权并在中枢选择该插件后，原生聊天页和 `chat.send` 的转发请求会使用选中的引擎。消费方专属绑定优先于全局绑定。目标不可用时调用失败，恢复官方引擎需重新选择 `tellev.chat-engine` 或清除失效绑定。

原生输入框发送普通文本时先调用 `chat.send`，参数为 `{text}`。替代服务可自行处理后返回 `{sent:boolean}`。若要继续交给原调用方选定的 `chat.engine`，请只返回 `{forward:"处理后的文本"}`，由中枢转发一次，并给调用者返回 `{sent:boolean}`。转发需要 `service.call`、`chat.write` 和发起时的 `sessionId`。调用时请在选项里传入会话编号。包含附件、系统消息或编辑目标的发送直接使用 `chat.engine`。

用 `ctx.provide("chat.engine", async (params, call) => { ... })` 注册处理器。`call.sessionId` 是请求发起时的会话，未选会话时为空。`params.action` 和返回对象遵循下表。插件应在受理后尽快返回，等待中的请求可以收到独立的停止命令。

| action | 输入 | 返回 |
| --- | --- | --- |
| `send` | `text`，原生界面还可传 `role`、`attachments` 和被编辑的 `editMessageId` | `{ accepted: true }` |
| `stop` | 无 | `{ stopped: true }` |
| `regenerate` | `messageId`，缺省取最后一条回复。长按发送键时，如果最后一条是可见的用户输入，则传入它的 ID，仅补一条回复 | `{ started: true, messageId }` |
| `selectCharacter` | `characterId` | `{ selected: characterId }` |
| `switchSession` | 目标 `sessionId` | `{ switched: sessionId }` |
| `createSession` | 无 | `{ created: true }` |
| `deselectCharacter` | 无 | `{ accepted: true }` |
| `renameSession`、`deleteSessions` | 前者传 `sessionId, title`，后者传 `sessionIds, confirm:true` | `{ accepted: true }` |
| `swipeMessage`、`editMessage`、`deleteMessage` | `messageId` 加 `direction`（1 或 -1）、`content` 或 `confirm:true` | `{ accepted: true }` |
| `replaceText` | 在当前会话传入 `messageId, previousContent, swipeIndex, content`，只修改匹配的候选原文。需要 `chat.read, chat.write` | `{ accepted: true }` |
| `selectPreset`、`selectPersona` | `presetId` 或 `personaId` | `{ accepted: true }` |
| `status` 或省略 | 无 | 当前 `active`、`sessionId`、`characterId`、`isGenerating`、`streamingText` 等状态 |

请求方需有 `service.call`。状态查询要求 `chat.read`，其余操作要求 `chat.write`。引擎拒绝操作时把对应结果字段设为布尔值 `false`，原生界面会保留草稿。发送可指定 `user` 或 `system` 角色。编辑时仅支持已有用户消息。发送已有附件要提供有权限的资源句柄，文件路径无效。

`chat.send({ text })` 保留 `{ sent: boolean }` 返回格式，并沿用原调用方的引擎绑定。引擎处理器内再调用 `chat.send` 会形成循环。需要生成文本时，可按权限调用 `llm.generate`。接管引擎后，插件自行负责处理指令及其状态，返回 `accepted` 仅确认受理，不会自动写入官方会话、调用官方模型或向原生聊天页追加回复。

原生聊天页可选择同一引擎的[流式预览](../../skills/tellev-plugin-developer/references/modules.md#原生聊天页的流式预览)。在清单 `serviceSpecs` 将 `chat.engine` 的 `streaming` 设为 `true`，同时注册 `ctx.provide` 和 `ctx.provideStream`。在流的 `done.data` 返回上表的发送或重新生成回执。向共用会话添加新的候选回复请用 [`message.swipe`](HOST-API.md#新增候选回复)。切换既有候选仍用 `swipeMessage`。

`chat.text.process` 负责保存前的开场白、输入、回复和编辑。第三方引擎委托 `host.conversation.apply` 触发这一步时，使用委托方的服务连接。处理请求和可选变量更新见[保存前处理文本](../../skills/tellev-plugin-developer/references/modules.md#保存前处理文本)。

## 5. 模型调用和权限变更

主聊天、辅助生成、微信文本和记忆摘要优先使用消费方的 `llm.generate` 绑定，再使用全局绑定。两项都没指定时沿用当前模型配置。已绑定模型不可用时，请提示用户恢复目标或清除绑定。不要在失败后自行重发。

调用方需要 `service.call` 与 `llm.invoke`。模型插件可读取 `messages`、`attachments`、`stream`、`stop`、`preset` 中的采样设置等请求字段。流式服务用 `done` 或 `error` 明确结束，缺失终止信号会报告失败。

只接管模型列表或连接测试时，提供 `llm.models` 并处理 `{action: "list" | "test", providerType}`，返回 `{models:[{id,displayName}]}` 或 `{available,message}`。设置页和微信可分别指定提供者。用户可以单独授权 `provider.manage` 用于查询，生成仍需 `llm.invoke`。内置服务使用宿主保管的连接凭据。见[模型查询](../../skills/tellev-plugin-developer/references/modules.md#模型查询)。

调用 `prompt.build` 需要 `prompt.modify`。使用官方构建器读取本地会话、角色等数据还需 `chat.read` 和 `character.read`。升级时新增敏感权限需要用户在插件权限页授权。

## 6. 第五轮共享接口

优先查看 [宿主接口速查](HOST-API.md)。`host.settings`、`host.library`、`host.creation`、`host.conversation`、`host.wechat` 等接口与具体页面插件独立。停用内置页面后仍可使用。页面只需声明要接管的服务。`social.wechat.ui`、`creation.ui`、`settings.ui` 可分别替换。页面授权不会自动开放相关数据。

可安装示例为 `examples/modules/phone`、`examples/modules/workbench` 和 `examples/modules/postcard`。插件开发 Skill 收录同一份速查。更新接口后运行 `node skills/tellev-plugin-developer/scripts/generate-service-catalog.mjs` 同步目录。

## 7. 设置和创作页面

第三方页面在清单的 `ui` 指定 HTML，在 `provides` 声明 `settings.ui` 或 `creation.ui`，申请 `ui.register` 和 `service.replace`。用户可为设置与创作分别选择页面提供者。页面从 `window.tellev.plugin.params.route` 取得入口名称。

设置入口为 `settings`、`settings/providers`、`settings/imagegen`、`settings/tts`。页面替换权限不包含凭据读取、模型连接管理或导出备份。第四轮外观接口继续兼容。接入以下服务时需 `service.call` 和所选实现，独立操作共享偏好可改用 `host.settings`。

- `settings.read` 需要同名权限，返回允许共享的六项外观偏好。
- `settings.write` 需要同名权限，每次提交一个 `{key, value}`，只返回已修改的字段。允许的键包括 `themeMode`、`themeAccent`、`interfaceStyle`（枚举名称）、`chatBubbleAlpha`（0 到 1）、`chatFontSizeSp`（整数 14 到 20）和 `chatImmersive`（布尔值）。其他键与非法类型会被拒绝。
- 可安装示例见 `examples/modules/appearance`、`examples/modules/creation-notebook` 和 `examples/modules/creation-local`。创作参数与分段流式生成见 [创作服务](CREATION.md)。兼容服务分为 [脚本运行](COMPAT-SCRIPTS.md) 与 [变量和模板](COMPAT-TEMPLATES.md)。

### 生图连接

`media.connect` 负责 `comfy.lists` 和 `novelai.test`，独立于 `llm.models`。设置页和 `host.settings` 的配置档刷新使用同一服务。外部实现只接收动作，要求 `service.replace, media.manage, provider.manage`。生图设置里的测试生成跟随 `image.generate` 和 `media.generate` 的选择。见[请求和响应](../../skills/tellev-plugin-developer/references/modules.md#生图连接与测试)。

## 8. 长期记忆

`memory.embed` 可独立替换。服务接收 `{input}` 和调用上下文，返回 `{vector:number[]}`。用户启用长期记忆及向量检索后，内置的整理、检索和重建会使用为 `tellev.memory` 选定的提供者。离线提供者无需绑定网络端点。切换后应重新索引，未重建时原记录保留，关键词检索可继续工作。

`host.conversation` 的 `memory.select/read/commit` 允许不同插件共用会话记忆。写入需检查原文与记忆版本。接口和确认要求见[共享长期记忆](HOST-API.md#共享长期记忆)。

在 `memory.record`、`memory.status` 和 `memory.manage` 的结果中，`records` 可包含如下记录。

```json
{"id":"memo-1","text":"约好明天下午三点见面","sourceIds":["msg-1","msg-2"],"manual":false}
```

- `sourceIds` 按顺序引用当前会话的消息。界面从当前会话取原文。旧插件只返回 `sourceMessageId` 也能显示来源。显式传入空数组会清除引用。
- 用户手动新增或纠正后应设置 `manual: true`，清空来源。自动提取的记录找不到原消息时会显示来源不可用。
- `memory.record` 及 `memory.manage` 的 `rebuild`、`retry`、`resume`、`rebuild_vectors` 默认连续 5 分钟没有进度才超时。实现服务的 JS 插件可在实际进入下一步时调用 `callCtx.reportProgress?.("整理第 2/3 段")`。进度文字最多保留 256 个字符，请勿放入对话原文、模型请求或密钥。
- 调用方可使用 `ctx.call(service, params, { onProgress })` 或 `window.tellev.call(service, params, { onProgress })` 监听当前任务。把进度当作纯文本显示，最终结果以返回的对象为准。
- 同一插件可并发处理多个请求。每次 `ctx.provide` 或 `ctx.provideStream` 调用各自继承发起方的权限和会话。处理器要用 `await` 或返回 Promise 等待它发起的调用、发出的事件和消费的流结束。处理器退出或请求被取消时，中枢会取消仍在等待的下游任务，已经完成的写入会保留。不要把会话、附件授权或操作凭证放进插件全局变量供下一次请求使用。
- 页面和后台的 `call` 共用默认超时。普通调用为 30 秒，模型生成、网络、文件选择和剪贴板为 120 秒，语音、微信对话、同步、代发、时钟推断、钱包初始化、头像提示词和单次攻略分析为 180 秒。图片与媒体生成、头像生成和批量攻略分析为 300 秒。显式给出的 `timeoutMs` 限制整次调用。取消、撤销权限及模型请求本身的超时仍然生效。
- WebView 可用 `window.tellev.call(service, params, {sessionId, timeoutMs, onProgress})` 与 `window.tellev.stream(service, params, callbacks, {sessionId})`。提供者从调用上下文读取会话 ID。委托业务操作时保留原会话，切换后拒绝迟到的写入。

同一套规则适用于内置服务和第三方服务。可安装的例子见 [第三方关键词记忆插件](../../examples/plugins/community-keyword-memory/)。

## 9. 第七轮的聊天插件

本版已合入主线 1.7.3。安装器用应用版本的前三段判断 `minHostVersion`，例如 1.7.3-debug 和 1.7.3.1 都按 1.7.3 检查。需要 `settings/tts` 的插件请声明最低版本 1.7.3。旧试验包的版本号可能相同，使用可选服务前仍须检查它是否可用。详见 [11 个界面插槽和跳转条件](../../skills/tellev-plugin-developer/references/ui.md)、[21 个标准事件与 9 个管线阶段](../../skills/tellev-plugin-developer/references/events.md) 和 [权限组合](../../skills/tellev-plugin-developer/references/permissions.md)。

```bash
node plugin-sdk/tools/validate-plugin.mjs examples/plugins/community-story-markers
node plugin-sdk/tools/package-plugin.mjs examples/plugins/community-story-markers app/build/plugin-packages/community.story-markers.tvplugin
node --test plugin-sdk/tools/contract.test.mjs
```

1. 安装「故事标记」，启用后在聊天页点「插入场记」。检查光标位置与选区，草稿由用户确认发送。
2. 允许聊天读取、写入后，输入 `[[scene]] A[[pause]][[star]]`。保存内容应为 `【场景】 A……[[star]]`，原生聊天界面显示 `【场景】 A……★`。收到的回复中如有 `[[cut]]`，保存后转换成「（转场）」。
3. 用消息菜单标记本楼。点「下一幕」触发自定义事件，点击横幅打开插件页。切换「暂停转换」检查原文，再撤回权限检查数据和入口是否按授权收起。
4. 自定义引擎和独立页面负责内部业务处理。通过 `host.conversation` 写入既有历史只发出提交成功后的消息事件。应用内横幅需应用进程运行。

普通用户无需安装示例即可使用原有功能。此示例覆盖所有位置以方便验收，实际插件宜只选择必要入口。

## 10. 第八轮的业务模块

原生选择器支持按调用方连接资料列表。微信的剧情读取按请求固定会话，主题服务直接影响页面配色，全局变量命令可单独替换。见[列表和剧情](../../skills/tellev-plugin-developer/references/modules.md#列表主题与剧情来源)及[脚本变量](../../skills/tellev-plugin-developer/references/modules.md#酒馆全局变量)。

[业务服务手册](../../skills/tellev-plugin-developer/references/modules.md)列出了可替换的页面、命令、参数和回执。[宿主接口](HOST-API.md)说明如何沿用同一份数据。共用存档允许用户换回其他插件后继续使用。只需改变某项行为时，只声明该项 `provides`，不要另外维护一套存档。

- `social.wechat.chat` 的 `contacts.generate` 返回候选联系人。调用方使用生成前的版本号，经 `host.wechat` 的 `contacts.merge` 追加或确认替换。继承其他会话的联系人用 `contacts.previous / contacts.inherit`。通话背景有 `background.set / background.clear`，读取使用 `media.read`。详见[共享存档接口](HOST-API.md)。
- 页面独立于后台服务。可以保留原生微信页，只换 `social.wechat.sync`、`social.wechat.proxy` 或 `audio.tts`。也可以只替换来电接听页或横幅。主界面与媒体库页面也可单独选择。
- `prompt.build` 对本轮世界书、预设快照、同场角色、消息和图片分别检查授权。插件返回的 `messages` 至少有一条可解析消息。空结果以 `INVALID_RESULT` 结束，不调用后续模型。
- 聊天引擎可以用 `host.conversation.apply` 执行当前委托的编辑命令。传入的临时图片只能在本次调用中读取。持久保存须通过受权写入接口。
- 在项目根目录运行以下命令生成三个独立包。安装后打开「扩展 → 插件中心 → 连接」，按服务、接口名或提供者查找。优先试用「为不同插件单独选择」，保留原有全局选择。连接卡列出注册所需的缺失权限。具体操作还需对应数据授权。

```sh
node plugin-sdk/tools/package-plugin.mjs examples/modules/phone community.phone.tvplugin
node plugin-sdk/tools/package-plugin.mjs examples/plugins/community-pocket community.pocket.tvplugin
node plugin-sdk/tools/package-plugin.mjs examples/plugins/community-alt-shell community.alt-shell.tvplugin
node --test plugin-sdk/tools/contract.test.mjs
```

- [模拟手机](../../examples/modules/phone)演示自动同步、钱包、代发和来电。只接管 `social.wechat.ui` 时仍可配合内置来电界面。再绑定 `social.wechat.incoming.ui` 可以在 WebView 接听、拒接、收起、恢复、静音和挂断。调用模型会使用所选提供者。
- [随身相册](../../examples/plugins/community-pocket)在独立页面、导航标签和悬浮窗口读取同一份媒体库。
- [工作台](../../examples/plugins/community-alt-shell)可用 `app.home` 打开四语指引。将 `app.guide.ui` 绑定至同一插件可查看 HTML 版本。启动后手动重看不会改写已读版本。

测试与已知边界见[第八轮报告](ROUND8-FIX-REPORT.md)。
