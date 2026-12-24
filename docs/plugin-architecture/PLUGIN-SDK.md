# Tellev Plugin SDK 与工具链文档

## 1. 目录结构

- `plugin-sdk/schemas/manifest.schema.json`：清单 JSON Schema 权威定义
- `plugin-sdk/tellev-plugin-sdk.d.ts` 提供 TypeScript API 与公共数据类型定义
- `plugin-sdk/service-catalog.generated.json`：由 `PluginModels.kt` 自动提取的公共服务/事件/插槽/管线目录
- `plugin-sdk/tools/validate-plugin.mjs`：零依赖离线校验器（与 Kotlin `PluginManifestValidator` 规则对齐）
- `plugin-sdk/tools/package-plugin.mjs`：零依赖 `.tvplugin`（ZIP）打包器
- `skills/tellev-plugin-developer/`：面向 AI Agent（Codex / Claude Code / Antigravity）的官方插件开发 Skill、9 份参考手册与 3 套最小模板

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
| `community-alt-shell` | `community.alt-shell` | 第二套可替换应用主界面（替换 `app.home`） |
| `community-dramatic-prompt` | `community.dramatic-prompt` | 第二套可替换提示词引擎（替换 `prompt.build`） |
| `community-offline-llm` | `community.offline-llm` | 第二套模型供应商（明确标识离线测试模型，流式+取消） |
| `community-chat-tools` | `community.chat-tools` | 聊天输入栏与消息菜单动态扩展按钮 |
| `community-message-stats` | `community.message-stats` | 零 WebView 后台统计插件（QuickJS 事件监听 + 会话隔离存储 + 状态条） |
| `community-mini-social` | `community.mini-social` | 第三方微信类复杂应用验证（多 Tab 独立 WebView + QuickJS 后台同步 + 提示词注入 + 全局通知） |
| `community-cultivation-core` | `community.cultivation-core` | 声明官方未预料的自定义服务与事件 (`cultivation.*`) |
| `community-cultivation-alchemy` | `community.cultivation-alchemy` | 消费另一第三方插件自定义服务 + 监听突破事件 + 独立页面 |
| `community-story-markers` | `community.story-markers` | 11 个插槽，消息保存与展示，自定义事件和横幅跳转 |
| `community-keyword-memory` | `community.keyword-memory` | 关键词记忆 |
| `community-quick-reply` | `community.quick-reply` | 快捷回复 |
| `community-vn-chat-ui` | `community.vn-chat-ui` | 替换聊天界面 |

## 4. 替换聊天引擎

插件在 `provides` 中声明 `chat.engine`，申请 `service.replace`、`chat.read` 和 `chat.write`。用户授权并在中枢选择该插件后，原生聊天页和通过 `chat.send` 发送消息的插件都会调用选中的引擎。消费方专属绑定优先于全局绑定。目标不可用时调用失败，恢复官方引擎需重新选择 `tellev.chat-engine` 或清除失效绑定。

用 `ctx.provide("chat.engine", async (params, call) => { ... })` 注册处理器。`call.sessionId` 是请求发起时的会话，未选会话时为空。`params.action` 和返回对象遵循下表。插件应在受理后尽快返回，等待中的请求可以收到独立的停止命令。

| action | 输入 | 返回 |
| --- | --- | --- |
| `send` | `text`，原生界面还可传 `role`、`attachments` 和被编辑的 `editMessageId` | `{ accepted: true }` |
| `stop` | 无 | `{ stopped: true }` |
| `regenerate` | `messageId`，缺省取最后一条回复。长按发送键时，如果最后一条是可见的用户输入，则传入它的 ID，仅补一条回复 | `{ started: true, messageId }` |
| `selectCharacter` | `characterId` | `{ selected: characterId }` |
| `switchSession` | 目标 `sessionId` | `{ switched: sessionId }` |
| `createSession` | 无 | `{ created: true }` |
| `status` 或省略 | 无 | 当前 `active`、`sessionId`、`characterId`、`isGenerating`、`streamingText` 等状态 |

请求方需有 `service.call`。状态查询要求 `chat.read`，其余操作要求 `chat.write`。引擎拒绝操作时把对应结果字段设为布尔值 `false`，原生界面会保留草稿。官方引擎不会把脚本提供的文件路径、系统角色或编辑标记当作受信任的原生输入。

`chat.send({ text })` 保留 `{ sent: boolean }` 返回格式，并沿用原调用方的引擎绑定。引擎处理器内再调用 `chat.send` 会形成循环。需要生成文本时，可按权限调用 `llm.generate`。接管引擎后，插件自行负责处理指令及其状态，返回 `accepted` 仅确认受理，不会自动写入官方会话、调用官方模型或向原生聊天页追加回复。

## 5. 模型调用和权限变更

主聊天、辅助生成、微信文本和记忆摘要优先使用消费方的 `llm.generate` 绑定，再使用全局绑定。两项都没指定时沿用当前模型配置。已绑定模型不可用时，请提示用户恢复目标或清除绑定。不要在失败后自行重发。

调用方需要 `service.call` 与 `llm.invoke`。模型插件可读取 `messages`、`attachments`、`stream`、`stop`、`preset` 中的采样设置等请求字段。流式服务用 `done` 或 `error` 明确结束，缺失终止信号会报告失败。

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

## 8. 长期记忆

在 `memory.record`、`memory.status` 和 `memory.manage` 的结果中，`records` 可包含如下记录。

```json
{"id":"memo-1","text":"约好明天下午三点见面","sourceIds":["msg-1","msg-2"],"manual":false}
```

- `sourceIds` 按顺序引用当前会话的消息。界面从当前会话取原文。旧插件只返回 `sourceMessageId` 也能显示来源。显式传入空数组会清除引用。
- 用户手动新增或纠正后应设置 `manual: true`，清空来源。自动提取的记录找不到原消息时会显示来源不可用。
- `memory.record` 及 `memory.manage` 的 `rebuild`、`retry`、`resume`、`rebuild_vectors` 默认连续 5 分钟没有进度才超时。实现服务的 JS 插件可在实际进入下一步时调用 `callCtx.reportProgress?.("整理第 2/3 段")`。进度文字最多保留 256 个字符，请勿放入对话原文、模型请求或密钥。
- 调用方可使用 `ctx.call(service, params, { onProgress })` 或 `window.tellev.call(service, params, { onProgress })` 监听当前任务。把进度当作纯文本显示，最终结果以返回的对象为准。
- 普通 RPC 仍默认 30 秒。后台脚本显式指定的 `timeoutMs` 限制整次调用。取消、撤销权限及模型请求本身的超时仍然生效。

同一套规则适用于内置服务和第三方服务。可安装的例子见 [第三方关键词记忆插件](../../examples/plugins/community-keyword-memory/)。

## 9. 第七轮的聊天插件

本版已合入主线 1.7.3。安装器用应用版本的前三段判断 `minHostVersion`，例如 1.7.3-debug 和 1.7.3.1 都按 1.7.3 检查。需要 `settings/tts` 的插件请声明最低版本 1.7.3。旧试验包的版本号可能相同，使用可选服务前仍须检查它是否可用。详见 [11 个界面插槽和跳转条件](../../skills/tellev-plugin-developer/references/ui.md)、[15 个事件与 9 个管线阶段](../../skills/tellev-plugin-developer/references/events.md) 和 [权限组合](../../skills/tellev-plugin-developer/references/permissions.md)。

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
