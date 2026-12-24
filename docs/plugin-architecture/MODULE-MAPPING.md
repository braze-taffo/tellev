# 模块与插件映射对照表

按原有代码位置查找默认提供者和 65 个可替换业务服务。路径相对 `app/src/main/java/app/tellev`。服务名对应“插件中心 → 连接”的项目。提供者之间的交互、实际验证范围和宿主边界见[第八轮验收](ROUND8-FIX-REPORT.md)。

| 原有模块 / 文件 | 默认插件 ID | 提供服务 / 插槽 / 区域 | 当前实现方式 | 可被第三方替换 |
| --- | --- | --- | --- | --- |
| `ui/TellevRoot.kt` | `tellev.shell` | `app.home` | 可切换首页，插件管理和故障恢复始终可达 | 是（已用 `community.alt-shell` 验证） |
| `feature/chat/ChatScreen.kt` | `tellev.chat-ui` | `chat.ui`；宿主提供 `chat.header` / `chat.input.tools` 插槽 | 可接入动态插槽，也可更换整页 | 是 |
| `feature/chat/ChatGenerationCoordinator.kt` | `tellev.chat-engine` | `chat.engine`；消费 `prompt.build` / `llm.generate` | 会话、消息、重新生成和候选操作统一分发，支持流式预览 | 是 |
| `core/prompt/PromptEngine.kt` | `tellev.prompt-engine` | `prompt.build` | 经 `PluginAwarePromptEngine` 传递本轮获权的预设与世界书 | 是（已用 `community.dramatic-prompt` 验证） |
| `core/provider/*Adapter.kt` | `tellev.provider.<id>` | `llm.generate` (RPC+Stream), `llm.models` | `ProviderBuiltinPlugin` 批量注册（凭据仍走 `SecretStore`） | 是（已用 `community.offline-llm` 验证） |
| `core/quickreply/QuickReplyStore.kt` & `feature/chat/QuickReply*.kt` | `tellev.quick-reply` | `quickreply.list`、`quickreply.save`、`quickreply.execute`，插槽 `chat.input.tools` | 首批真实功能插件化迁移，受插件开关实时控制 | 是 |
| `feature/settings/MediaDirectory.kt` | `tellev.module.media.connect` | `media.connect` | ComfyUI 刷新、NovelAI 检查和配置档查询可单独换用离线实现 | 是 |
| `core/memory/MemoryEmbedding.kt` | `tellev.module.memory.embed` | `memory.embed` | 整理、检索及重建向量共用选中服务，来源不同则重新索引 | 是 |
| `core/memory/MemoryService.kt` | `tellev.memory` | `memory.retrieve`、`memory.record`、`memory.status`、`memory.manage`，管线 `prompt.memory` | 原生适配 + 中枢门控，禁用后聊天独立运行 | 是 |
| `core/media/MediaGenerationRunner.kt` | `tellev.media` | `image.generate`, `media.generate` | 聊天和微信按连接选用生成器，使用授权资源句柄 `res://` | 是 |
| `feature/wechat/WechatScreen.kt` | `tellev.wechat` | `social.wechat.ui` | 微信页可独立更换。授权决定是否能参与正文联动 | 是 |
| `feature/wechat/PhoneSurfaces.kt` | `tellev.module.<服务名>` | `social.wechat.banner.ui`、`social.wechat.incoming.ui` | 横幅和来电接听层独立解析 | 是 |
| `core/plugin/capabilities/Phone*.kt` | `tellev.module.<服务名>` | `social.wechat.status`、`social.wechat.sync`、`social.wechat.story` | 手机状态、剧情同步与临时世界书 | 是 |
| `core/plugin/capabilities/PhoneActions.kt` | `tellev.module.<服务名>` | `social.wechat.wallet`、`social.wechat.relationship`、`social.wechat.call`、`social.wechat.proxy`、`social.wechat.chat` | 钱包、攻略、通话、代发和回复，存档由 `host.wechat` 共用 | 是 |
| `core/plugin/capabilities/PhoneClock.kt`、`PhoneAvatars.kt` | `tellev.module.<服务名>` | `social.wechat.clock`、`social.wechat.avatar` | 剧情时间和头像 | 是 |
| `core/tts/*` | `tellev.module.audio.tts` | `audio.tts` | 音色与合成服务，播放和缓存经 `host.audio` | 是 |
| `feature/plugins/GalleryModule.kt` | `tellev.module.<服务名>` | `media.library`、`media.library.ui` | 正文和手机都可访问媒体库，共享引用通过 `host.gallery` 管理 | 是 |
| `feature/plugins/Launch*.kt` | `tellev.module.<服务名>` | `app.startup`、`app.guide.ui`、`app.update.check` | 启动顺序、指引和更新检查独立连接。安装确认归宿主 | 是 |
| `feature/plugins/BusinessPages.kt` | `tellev.module.<服务名>` | `app.tabs`、`character.ui`、`worldbook.ui`、`extensions.ui`、`chat.picker.ui`、`settings.logs.ui` | 各页面和导航独立连接 | 是 |
| `feature/extensions/ExtensionActions.kt` | `tellev.module.extensions.manage` | `extensions.manage` | 扩展启停、配置、正则和诊断，权限决定归用户 | 是 |
| `core/plugin/builtin/ChatTextModule.kt` | `tellev.module.chat.text.process` | `chat.text.process` | 保存前的正文、回复、编辑和开场白处理，变量与消息一并提交 | 是 |
| `feature/chat/ChatPresentationModules.kt` | `tellev.module.<服务名>` | `chat.gesture`、`chat.card.layout` | 长按和内嵌卡片的显示策略 | 是 |
| `core/storage/repository/CharacterRepository.kt` | `tellev.character` | `character.current`, `character.list` | 经 `LiveChatStateBridge` + `StDataStore` 提供受权查询 | 是 |
| `core/storage/repository/ChatRepository.kt` | `tellev.session` | `chat.session.current`, `chat.history`, `chat.send` | 分页读取 + 受权发送 | 是 |
| `core/storage/repository/WorldBookRepository.kt` | `tellev.worldbook` | `worldbook.list` | 世界书库和编辑器的可选范围 | 是 |
| `core/storage/repository/PresetRepository.kt` | `tellev.preset` | `preset.list` | 预设选择、过滤与排序 | 是 |
| `feature/plugins/PluginTheme.kt` | `tellev.theme` | `theme.current` | 界面主题及配色 | 是 |
| `core/extension/VariableStore.kt` | `tellev.variables` | `variables.get`、`variables.set` | 异步命令的全局变量操作 | 是 |
| `feature/settings/*` | `tellev.settings` | `settings.ui`、`settings.read`、`settings.write` | 页面、共享配置与凭据面板逐项授权 | 是 |
| `feature/creation/*` | `tellev.creation` | `creation.ui`、`creation.generate` | 独立于聊天预设和提示词引擎 | 是 |
| `core/extension/*`、`core/prompt/*` 和 `assets/compat/*` | `tellev.compat.*` | `compat.st`、`compat.tavern-helper`、`compat.mvu`、`compat.ejs` | 受控运行时和 JS 服务提供者 | 是 |
| `core/plugin/capabilities/*` | 宿主 | [`host.*`](HOST-API.md) | 对共享数据、设备、面板和兼容引擎执行权限检查 | 允许调用，保留注册权 |
| `feature/plugins/*` | 宿主 | 插件中心、故障恢复 | 无插件也可访问 | 保留 |
