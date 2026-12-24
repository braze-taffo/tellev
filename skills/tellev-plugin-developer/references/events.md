# 事件与处理管线

以下约定适用于插件分支第八轮。`ctx` 在 QuickJS 的 `main.js` 中可用，`window.tellev` 在插件页面可用。替换聊天引擎或界面后，替代实现自行负责其内部的发送、生成和显示。下文的处理时机以自带的聊天引擎和界面为准。

## 订阅与发布

- 订阅和发布都要 `events`。在 `activate(ctx)` 里用 `ctx.on(name, fn)`，页面用 `window.tellev.on(name, fn)`。返回值是取消当前订阅的函数。`"*"` 只接收已获授权的事件。页面关闭后请依靠已启用的后台脚本。
- `listens` 写在清单里会让脚本随启用加载，仍需在脚本中注册处理器。没有事件监听但要从第一次发消息就处理管线的插件，请使用 `"lifecycle": "eager"`。
- 回调接收 `{name, sourcePluginId, timestampMs, sessionId?, payload}`。宿主的来源为 `__host__`。检查 `sourcePluginId` 后再处理其他插件的自定义事件。用 `await ctx.emit("myplugin.progress", {step: 2})` 发布自定义事件，页面对应 `window.tellev.emit`。下表除 `config.changed` 外的名称由宿主保留，冒用会返回 `RESERVED_EVENT`。勿广播正文、密钥或私有标识。
- 宿主按每个插件的队列异步送达。事件用于实时更新，没有历史重放。发送和送达均检查权限。连续流式快照可合并，积压超过 128 批可能跳过旧通知。持久状态请通过相应服务重新读取，勿依赖通知计数恢复历史。

| 事件 | 除 `events` 外的权限 | 触发时机与 `payload` |
| --- | --- | --- |
| `chat.message.saved` | `chat.read` | 消息保存成功，含 `sessionId, messageId, role, name, content, isRegeneration`。普通发送与回复各一次，重新生成沿用回复 ID |
| `chat.message.edited` | `chat.read` | 正文编辑或切换候选回复提交后，字段同上。编辑用户消息重发时额外给出 `previousMessageId`，随后新楼触发保存 |
| `chat.message.deleted` | `chat.read` | 删除提交后给出 `sessionId, messageId`，不附原正文 |
| `chat.session.changed` | `chat.read` | 活跃会话或其角色 ID 改变，含 `sessionId, characterId`，未选择时为空字符串 |
| `chat.session.deleted` | `chat.read` | 整个会话删除后给出 `sessionId` |
| `character.changed` | `character.read` | 活跃角色卡切换、更新或清空，含 `characterId, previousCharacterId`。两 ID 可能相同 |
| `generation.started` | `chat.read` | 生成开始，含 `sessionId, characterId, isRegeneration` |
| `generation.delta` | `chat.read` | 流式快照 `sessionId, text, reasoning`。用新值覆盖旧值，不能不断拼接。只返回最终结果的服务可能没有快照 |
| `generation.ended` | `chat.read` | 一次开始对应一次结束，含 `sessionId, status`。`completed` 可带 `messageId, messageCount`，`error` 可带错误类别 `EMPTY_REPLY`、`STREAM_ENDED_WITHOUT_RESULT`、`PROVIDER_FAILED` 或 `GENERATION_FAILED`，停止为 `cancelled` |
| `plugin.installed` | 无 | 安装或更新完成，含 `pluginId, version` |
| `plugin.enabled` / `plugin.disabled` | 无 | 实际启用或停用，含 `pluginId`。监听其他插件的状态，自己的停用清理写在 `deactivate()` |
| `plugin.uninstalled` | 无 | 卸载完成，含 `pluginId, keepData` |
| `config.changed` | 无 | `ctx.storage.config.set` 的值确实改变、连接调整或支持的设置保存后，含 `pluginId, key`。快捷回复可带 `domain`，插件自行发出的事件请校验来源。宿主不广播配置值 |
| `ui.notification` | 无 | 横幅发出，只有 `pluginId, id`。没有标题、正文和会话信息。请勿在此事件中再发通知 |

`host.conversation` 的 `message.append`、`message.edit`、`message.delete` 在提交后也会触发相应消息事件。酒馆兼容接口追加、插入、删除和整段保存也按真实变更通知。新建会话的非空开场白在首次保存时通知。删除角色时，已被连带删除的会话分别发出会话删除事件。直接写历史不会调用模型，也不会对导入内容重复执行发送管线。

## 手机、媒体和语音

以下事件只能订阅。清单的 `listens` 和 `permissions` 需要同时声明。在回调中按需重读当前会话，处理切换、撤权和事件合并。事件只提供更新提示。

| 事件 | 除 `events` 外还需要 | payload |
| --- | --- | --- |
| `social.wechat.changed` | `wechat.read` | 手机存档提交后的 `sessionId` |
| `social.wechat.wallet.changed` | `wechat.read` | 钱包或推算余额变化的 `sessionId` |
| `social.wechat.relationship.changed` | `wechat.read` | 关系或分析日志变化的 `sessionId` |
| `social.wechat.call.changed` | `wechat.read` | `sessionId, pending, records` 描述存档。实时状态为 `sessionId, active, pendingId, dialingChatId`，接通后另带 `callId, minimized, muted` 等字段 |
| `media.library.changed` | `media` | `source` 提示媒体来源，重新列出当前页面 |
| `audio.tts.changed` | `media` | `phase` 提示播放阶段，无语音文本和路径 |

## 文本处理

在 `activate(ctx)` 中注册。`ctx.pipeline.register(stage, handler)` 默认优先级 100，可用数字或 `{priority: 80}` 作为第二个参数，第三个参数传处理器。先按用户指定顺序，再按优先级从小到大和插件 ID 排序。一个处理器返回的对象是下一个的输入。

四个阶段都需同时获得 `chat.read` 和 `chat.write`。输入包含 `text, sessionId, messageId, role, isEdit, isRegeneration`。只返回 `{text: "新正文"}` 即可。宿主保留身份和其他字段。空白、非字符串、异常及处理过程中失去权限均保留上一份有效文字。每个文本处理器的异步等待上限为 3 秒，避免在管线中执行网络请求。

| 阶段 | 时机和效果 |
| --- | --- |
| `message.before_send` | 用户发送或编辑重发时，先于原生宏和普通正则。重新生成助手回复时不重复改写用户输入 |
| `regex.apply` | 已选的 `chat.text.process` 返回后，作用于输入、回复和消息编辑。额外字段 `placement` 为 `user`、`assistant`、`system` 或 `tool` |
| `message.after_receive` | 助手回复首次保存成功后，只有内容确实改变才更新当前候选。最终保存事件报告处理后的内容。失败保留已保存的回复 |
| `message.render` | 原生聊天页展示已完成的纯文本片段，可多次调用。不会写回聊天、加入提示词或执行插件返回的 HTML。媒体、独立脚本面板、推理区和生成中的预览不走此阶段 |

```js
module.exports = {
  activate(ctx) {
    ctx.pipeline.register("message.before_send", 80, p => ({
      text: p.text.split("[[scene]]").join("【场景】")
    }));
    ctx.pipeline.register("message.render", p => ({
      text: p.text.split("[[star]]").join("★")
    }));
  }
};
```

## 提示词处理

以下五个阶段需要 `prompt.modify`，单个处理器的异步等待上限为 15 秒。返回完整对象，例 `return { ...p, tailPrompt: p.tailPrompt + "\n请保持角色语气" }`。`sessionId` 在没有会话时可缺省。

| 阶段 | 可用字段和写法 |
| --- | --- |
| `prompt.before_build` | `sessionId, characterId, characterName, userInput, providerType`，修改 `userInput` |
| `prompt.worldbook` / `prompt.memory` | `sessionId, characterId, characterName, userInput, injections`，向 `injections` 追加 `{role, content}` |
| `prompt.after_build` | `sessionId, characterId, characterName, messages`。保留原消息的 `_tellevIndex`、名称、附件、`channel`、`wireFields` 和 `chatMessageId`，避免丢失上下文 |
| `prompt.tail` | `sessionId, characterId, tailPrompt`，在末尾追加提示文本 |

完整例子见仓库 `examples/plugins/community-story-markers`。先启用再授权，输入 `[[scene]] A[[pause]][[star]]`，聊天页应显示「【场景】 A……★」，保存的原文保留 `[[star]]`。
