# Tellev 插件公共服务目录

所有 RPC 和流调用都需要 `service.call`。表中列出额外条件。内置与第三方实现均须取得接管授权。第五轮新增的 12 个 `host.*` 接口不参与服务替换，见 [宿主接口](host-api.md)。常量目录由 `scripts/generate-service-catalog.mjs` 从 `PluginPlatformConstants` 生成。

## 一、官方默认提供的标准服务

| 服务名 | 模式 | 说明 | 调用所需权限 | 替换所需权限 |
| --- | --- | --- | --- | --- |
| `settings.ui` / `creation.ui` / `social.wechat.ui` | UI | 接管设置、创作或模拟微信页 | `ui.register` | `service.replace` |
| `settings.read` / `settings.write` | RPC | 只读写允许的外观偏好 | 同名权限 | 同名权限及 `service.replace` |
| `creation.generate` | Stream | 独立创作生成 | `llm.invoke` | `service.replace` |
| `compat.st` / `compat.tavern-helper` | RPC | 处理扩展及角色脚本 | 运行时生命周期限宿主，脚本命令见 `host.compat` | `service.replace, storage` 及下行读写权限 |
| `compat.mvu` / `compat.ejs` | RPC | 变量与模板处理 | 官方执行上下文由宿主管理 | `service.replace`、`chat.read`、`chat.write`、`character.read`、`prompt.modify` |
| `app.home` | RPC / UI | 应用主界面容器（默认 `tellev.shell`） | `ui.register` | `service.replace` |
| `chat.ui` | RPC / UI | 主聊天界面（默认 `tellev.chat-ui`，切换后直接接管聊天 Tab） | `ui.register` | `service.replace` |
| `chat.engine` | RPC | 聊天引擎操作（`action`: `status` / `send` / `stop` / `regenerate` / `selectCharacter` / `switchSession` / `createSession`） | 状态需 `chat.read`，修改需 `chat.write` | `service.replace, chat.read`，修改另需 `chat.write` |
| `prompt.build` | RPC | 完整酒馆提示词组装服务（展开宏、激活世界书、预设排序与 Token 预算） | `prompt.modify`，访问本地数据另需读权限 | `service.replace, prompt.modify` |
| `llm.generate` | RPC + Stream | 大模型文本生成（支持流式与中途取消，支持官方供应商互切与第三方替换） | `llm.invoke` | `service.replace` |
| `llm.models` | RPC | 查询可用模型列表 | `llm.invoke` | `service.replace` |
| `character.current` | RPC | 查询当前活跃角色卡信息 | `character.read` | `service.replace` 加调用所需权限 |
| `character.list` | RPC | 列出已导入角色卡摘要 | `character.read` | `service.replace` 加调用所需权限 |
| `chat.session.current` | RPC | 查询当前活跃会话、生成态与实时流式文本 | `chat.read` | `service.replace` 加调用所需权限 |
| `chat.history` | RPC | 分页查询指定或当前会话消息（`{ sessionId?, limit, offset }`） | `chat.read` | `service.replace` 加调用所需权限 |
| `chat.send` | RPC | 向当前会话发送用户消息（`{ text }`） | `chat.write` | `service.replace` 加调用所需权限 |
| `worldbook.list` | RPC | 列出世界书摘要 | `worldbook.read` | `service.replace` 加调用所需权限 |
| `preset.list` | RPC | 列出生成预设摘要 | `preset.read` | `service.replace` 加调用所需权限 |
| `theme.current` | RPC | 读取当前应用主题模式与配色方案 | `settings.read` | `service.replace` 加调用所需权限 |
| `variables.get` / `variables.set` | RPC | 读写酒馆全局变量 | `chat.read` 或 `chat.write` | `service.replace` 加调用所需权限 |
| `image.generate` / `media.generate` | RPC | 生成图片/视频并返回受控资源句柄 `res://...` | `media` | `service.replace` 加调用所需权限 |
| `memory.retrieve` | RPC | 检索会话相关长期记忆（正文生成前自动经中枢调用） | `chat.read` | `service.replace, storage, chat.read` |
| `memory.record` | RPC | 整理并记录最新对话记忆（正文回复完成后经中枢调用） | `chat.read, chat.write` | `service.replace, storage, chat.read, chat.write` |
| `memory.status` | RPC | 查询当前会话长期记忆状态与记录列表 | `chat.read` | `service.replace, storage, chat.read` |
| `memory.manage` | RPC | 管理长期记忆（`action`: `initialize` / `rebuild` / `retry` / `resume` / `correct` / `rebuild_vectors` / `add` / `clear`） | `chat.read, chat.write` | `service.replace, storage, chat.read, chat.write` |
| `quickreply.list` | RPC | 获取快捷回复配置树（聊天输入栏完全经中枢加载） | `chat.read` | `service.replace, storage` |
| `quickreply.save` | RPC | 保存快捷回复配置树 | `chat.write` | `service.replace, storage` |
| `quickreply.execute` | RPC | 执行快捷回复条目并返回待插入文本 / 发送文本 / 提示 | `chat.read`，写草稿另需 `chat.write` | `service.replace, storage`，写草稿另需 `chat.write` |
| `social.wechat.status` | RPC | 微信状态 | `wechat.read` | `service.replace, wechat.read` |
| `social.wechat.sync` | RPC | 同步正文 | `wechat.read, wechat.write, chat.read` | `service.replace` 加调用所需权限 |

## 二、自定义服务声明规范

自有业务服务可自由声明。保留 `host.*` 名称，新增的自定义服务无需 `service.replace`。
- 命名正则：`^[a-zA-Z0-9][a-zA-Z0-9._-]{1,79}$`
- 推荐格式：`<domain>.<verbOrNoun>`，如 `affection.getScore`、`cultivation.addExperience`、`inventory.addItem`
- 在 `manifest.json` 的 `provides` 中列出，并在 `main.js` 中调用 `ctx.provide(...)` 或 `ctx.provideStream(...)` 注册。
