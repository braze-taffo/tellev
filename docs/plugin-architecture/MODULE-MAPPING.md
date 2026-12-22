# 模块与插件映射对照表

本表记录 Tellev 原有模块/文件与下一代插件架构中的插件 ID、服务接口、过渡适配方式及迁移状态，保护所有历史贡献与可追踪性。

| 原有模块 / 文件 | 目标插件 ID | 提供服务 / 插槽 / 区域 | 当前实现方式 | 可被第三方替换 |
| --- | --- | --- | --- | --- |
| `ui/TellevRoot.kt` | `tellev.shell` | `app.home` | 过渡期原生 Compose 壳层 + 支持 `app.home` 切换第三方 WebView 主界面 | 是（已用 `community.alt-shell` 验证） |
| `feature/chat/ChatScreen.kt` | `tellev.chat-ui` | `chat.ui`；宿主提供 `chat.header` / `chat.input.tools` 插槽 | 原生 Compose + 动态插件插槽 | 契约已就绪 |
| `feature/chat/ChatGenerationCoordinator.kt` | `tellev.chat-engine` | `chat.engine`；消费 `prompt.build` / `llm.generate` | 接入 `PluginAwareLlmBridge` 与 `PluginHub` 事件总线 | 契约已就绪 |
| `core/prompt/DefaultPromptEngine.kt` | `tellev.prompt-engine` | `prompt.build` | 经 `PluginAwarePromptEngine` 接入中枢，保留 100% 酒馆兼容 | 是（已用 `community.dramatic-prompt` 验证） |
| `core/provider/*Adapter.kt` | `tellev.provider.<id>` | `llm.generate` (RPC+Stream), `llm.models` | `ProviderBuiltinPlugin` 批量注册（凭据仍走 `SecretStore`） | 是（已用 `community.offline-llm` 验证） |
| `core/quickreply/QuickReplyStore.kt` & `feature/chat/QuickReply*.kt` | `tellev.quick-reply` | `quickreply.list`, `quickreply.execute`；插槽 `chat.input.tools` | 首批真实功能插件化迁移，受插件开关实时控制 | 是 |
| `core/memory/MemoryService.kt` | `tellev.memory` | `memory.retrieve`, `memory.record`；管线 `prompt.memory` | 原生适配 + 中枢门控，禁用后聊天独立运行 | 是 |
| `core/media/MediaGenerationRunner.kt` | `tellev.media` | `image.generate`, `media.generate` | 聊天和微信按连接选用生成器，使用授权资源句柄 `res://` | 是 |
| `core/wechat/*` 与 `feature/wechat/*` | `tellev.wechat` | `social.wechat.ui`、`social.wechat.status`、`social.wechat.sync` | 微信与正文联动、共享数据和媒体 | 第五轮，见 `community.phone` |
| `core/storage/repository/CharacterRepository.kt` | `tellev.character` | `character.current`, `character.list` | 经 `LiveChatStateBridge` + `StDataStore` 提供受权查询 | 是 |
| `core/storage/repository/ChatRepository.kt` | `tellev.session` | `chat.session.current`, `chat.history`, `chat.send` | 分页读取 + 受权发送 | 是 |
| `core/storage/repository/WorldBookRepository.kt` | `tellev.worldbook` | `worldbook.list` | 过渡原生服务包装 | 是 |
| `core/extension/VariableStore.kt` | `tellev.variables` | `variables.get`, `variables.set` | 过渡原生服务包装 | 是 |
| `feature/settings/*` | `tellev.settings` | `settings.ui`、`settings.read`、`settings.write` | 页面、共享配置与凭据面板逐项授权 | 第五轮 |
| `feature/creation/*` | `tellev.creation` | `creation.ui`、`creation.generate` | 独立于聊天预设和提示词引擎 | 第五轮 |
| `core/extension/*`、`core/prompt/*` 和 `assets/compat/*` | `tellev.compat.*` | `compat.st`、`compat.tavern-helper`、`compat.mvu`、`compat.ejs` | 受控运行时和 JS 服务提供者 | 第四轮 |
| `core/plugin/capabilities/*` | 宿主 | [`host.*`](HOST-API.md) | 对共享数据、设备、面板和兼容引擎执行权限检查 | 允许调用，保留注册权 |
| `feature/plugins/*` | 宿主 | 插件中心、故障恢复 | 无插件也可访问 | 保留 |
