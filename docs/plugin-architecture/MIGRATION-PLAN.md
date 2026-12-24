# Tellev 渐进式插件化迁移计划

## 一、迁移策略

遵循**插件化与编程语言迁移解耦**的渐进原则：
- **不删除既有功能、不重写历史贡献**：所有既有 Kotlin 业务逻辑、测试和酒馆兼容代码保持完整。
- **双轨过渡机制**：先将现有 Kotlin 核心引擎以统一 `BuiltinNativePlugin` 契约注册进 `PluginHub`，主业务流程改由 `PluginHub` 路由解析；同时允许第三方 JS 插件实现相同服务接口并在用户切换连接后真实替换之。

## 二、既有高风险耦合点分析与治理方案

| 高风险耦合点 | 现状问题 | 新架构解耦方案 | 当前状态 |
| --- | --- | --- | --- |
| 微信块与正文生图耦合 | `MediaGenerationCoordinator` 与 `MediaPreviewModel` 静态导入 `WechatReplyParser.phoneBlockRanges` | 通过 `PluginHub.claimContentRegion` 声明独占 `<wechat>` / `<moments>` 区域，媒体扫描通过 `excludedRangesProvider` 通用查询排除区 | 已完成（保留兼容回退） |
| 媒体运行器重复构造 | `TellevGraph`、`ChatViewModel`、`SettingsViewModel`、`SettingsScreen` 各自构造独立实例 | 在 `TellevGraph` 收敛共享 `sharedMediaRunner` 与 `sharedMediaSettingsStore` 并暴露 `image.generate` / `media.generate` 服务 | 已完成核心收敛 |
| 提示词引擎紧耦合 | `ChatPromptBuilder` 直接调用 `DefaultPromptEngine`，无第三方替换或管线扩展点 | `PluginAwarePromptEngine` 包装原有引擎，默认保持 100% 酒馆兼容，同时支持 `prompt.build` 第三方整体替换与 `prompt.*` 管线注入 | 已完成并实测 |
| 模型生成直连原生适配器 | `ChatGenerationCoordinator` 直接调用 `ProviderRegistry` 适配器，第三方模型无法接入 | `PluginAwareLlmBridge` 在生成前路由 `llm.generate` 连接，支持第三方 JS 流式模型与中途取消 | 已完成并实测 |
| 快捷回复 UI 写死在聊天页 | `ChatScreen` 直接读取 `QuickReplyStore`，无法作为独立插件启停/替换 | 迁入 `tellev.quick-reply` 官方插件，禁用后聊天输入栏快捷回复入口隐藏，并支持第三方插件通过 `chat.input.tools` 扩展 | 已完成 |
| 记忆系统硬侵入聊天流程 | `ChatGenerationCoordinator` 无条件调用 `MemoryService` | 接入 `tellev.memory` 插件服务门控，禁用后正文独立运行；通过 `prompt.memory` 管线支持第三方记忆替换 | 已完成门控与服务注册 |
| 会话生命周期桥接散落 | `TellevRoot` 用回调属性 `onSessionDeleted` 和 `LaunchedEffect` 直连微信 | 同步向 `PluginHub` 派发 `chat.session.changed` / `chat.session.deleted` / `chat.message.saved` 标准事件 | 已接入事件总线（过渡保留原微信完整链路） |

## 三、七阶段演进路线

1. **阶段 1：基线调查与独立工作树** — 完成架构调研、耦合清单、`codex/plugin-architecture` 独立工作树与基线测试记录。
2. **阶段 2：统一插件中枢 (`core/plugin/`)** — 完成 Manifest 校验、权限、隔离存储、资源句柄、Profile/连接持久化、Cordis 风格 `PluginHub`、安全安装器与 `PluginManager`。
3. **阶段 3：独立 JS 运行时与 SDK** — 集成 QuickJS (`quickjs-kt`) 非阻塞 Event Loop 沙箱，交付完整 `ctx.*` SDK、TS 类型、JSON Schema、离线校验/打包 CLI 与 Agent Skill。
4. **阶段 4：第三方插件能力与首批官方迁移** — 交付 8 个可安装第三方插件与 `tellev.quick-reply` 首批迁移。
5. **阶段 5：核心业务服务化与可替换** — 完成 `prompt.build`、`llm.generate`、`image.generate`、`memory.retrieve`、`wechat` 内容归属与会话/角色基础服务接入。
6. **阶段 6：混合 UI 方案 C 与故障恢复** — 完成声明式 UI 插槽、按需隔离 WebView 页面容器、`app.home` 第三方主界面替换、全局通知横幅、插件管理中心与零依赖原生 `RecoveryScreen`。
7. **阶段 7（后续演进）**：
   - 将更多内置业务（微信 UI、世界书管理、预设编辑器、主题系统）逐步拆分为纯独立 JS/WebView 或可热更官方插件包。
   - 完善 `chat.ui` 第三方全屏聊天界面挂载与流式虚拟列表协议。
   - 在插件中心增加可视化节点连接编辑视图与社区插件源签名校验。
