# Tellev 插件公共事件与处理管线目录

## 一、标准事件（Pub/Sub）

通过 `ctx.on(eventName, handler)` 订阅（需 `events` 权限），通过 `ctx.emit(eventName, payload)` 发布：

| 事件名 | 触发时机 | 常见 Payload 字段 |
| --- | --- | --- |
| `chat.message.saved` | 聊天回复或消息保存落盘后（需 `events` + `chat.read`） | `sessionId`, `messageId`, `role`, `name`, `content`, `isRegeneration` |
| `chat.message.edited` | 消息内容被编辑后（需 `events` + `chat.read`） | `sessionId`, `messageId`, `content` |
| `chat.message.deleted` | 消息被删除后（需 `events` + `chat.read`） | `sessionId`, `messageId` |
| `chat.session.changed` | 切换聊天会话或角色后 | `sessionId`, `characterId` |
| `chat.session.deleted` | 聊天会话被删除后 | `sessionId` |
| `character.changed` | 活跃角色卡发生变化（需 `events` + `character.read`） | `characterId` |
| `generation.started` / `generation.delta` / `generation.ended` | 模型生成开始、流式增量（需 `chat.read`）与结束 | `sessionId`, `text`, `reasoning`, `messageCount` |
| `plugin.enabled` / `plugin.disabled` | 插件启用/禁用 | `pluginId` |
| `plugin.installed` / `plugin.uninstalled` | 插件安装/卸载 | `pluginId`, `version` / `keepData` |
| `config.changed` | 插件或宿主配置变化 | `pluginId`, `key` |

## 二、标准处理管线阶段（Pipeline）

通过 `ctx.pipeline.register(stage, priority, handler)` 参与（数字越小越先执行；`prompt.*` 阶段需 `prompt.modify` 权限）：

| 阶段名 | 用途 | 读写字段约定 |
| --- | --- | --- |
| `prompt.before_build` | 提示词组装前调整输入 | `sessionId`, `characterId`, `characterName`, `userInput`, `providerType` |
| `prompt.worldbook` | 注入世界书或插件背景条目 | `sessionId`, `characterId`, `characterName`, `userInput`, `injections: [{ role, content }]` |
| `prompt.memory` | 注入长期记忆上下文 | `sessionId`, `characterId`, `characterName`, `userInput`, `injections: [{ role, content }]` |
| `prompt.after_build` | 审阅或改写完整提示词消息序列（完整保真附件与元数据） | `sessionId`, `messages: [{ _tellevIndex, role, name?, content, channel?, attachments?, wireFields?, chatMessageId? }]` |
| `prompt.tail` | 附加请求最末尾协议/时间提醒 | `sessionId`, `characterId`, `tailPrompt: string` |
| `message.before_send` | 用户发送前预处理 | `text`, `sessionId` |
| `message.after_receive` | 模型回复落盘后处理 | `text`, `sessionId` |
| `message.render` | 消息展示层转换 | `text` |
| `regex.apply` | 正则替换阶段 | `text`, `placement` |
