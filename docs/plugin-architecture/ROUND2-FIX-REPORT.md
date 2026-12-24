# Tellev 第二轮架构重构修复与演进报告

## 一、独立审查 4 项回归缺陷定位与彻底修复

所有 4 项独立回归测试已完整纳入 [ReviewRegressionTest.kt](../../app/src/test/java/app/tellev/core/plugin/ReviewRegressionTest.kt) 并全部通过：

| # | 回归缺陷 | 根因定位 | 修复方案 |
| --- | --- | --- | --- |
| 1 | 插件权限重启后丢失 (`preferenceSurvivesRestart`) | `PluginManager.registerBuiltinNative()` 在 `bootstrap()` 调用 `permissionStore.load()` 之前调用了 `ensureInitialized()`，用空内存表+内置项覆盖了磁盘上的 `permissions.json` | `PluginPermissionStore` 增加首次读写前自动 `ensureLoaded()` 保护与同步锁，升级时不覆盖既有授予/撤销；`PluginManager` 改为在 `bootstrap()` 加载完磁盘权限后再统一初始化内置插件默认权限 |
| 2 | 无第三方插件时历史图片附件丢失 (`noPluginsKeepHistoryImage`) | `PluginAwarePromptEngine` 在无 `prompt.after_build` 处理器时依然往返序列化消息，且 `serializePromptMessages`/`parsePromptMessages` 遗漏了 `attachments`、`channel`、`wireFields`、`chatMessageId` | 1) `PluginHub.hasPipelineHandlers(stage)` 无处理器时零序列化直接透传；2) 完整序列化与还原 `attachments`/`channel`/`wireFields`/`chatMessageId`；3) JS 管线未拷贝未知字段时按 `_tellevIndex` 自动回填原字段 |
| 3 | 忽略手动切换的其他官方模型供应商 (`explicitOfficialOverrideIsRespected`) | `PluginAwareLlmBridge` 对所有 `tellev.provider.*` 一律返回 `null`，导致显式切换到 `tellev.provider.second` 时仍掉回旧适配器 | 仅当解析结果与当前 `tellev.provider.${config.providerType}` 完全一致且无显式改绑时才走原生直连；切换到任意其他官方或第三方模型提供者一律经 `PluginHub.stream` 派发 |
| 4 | `community.mini-social` 无法注入对应会话私聊 (`realExampleMiniSocial...`) | `PluginAwarePromptEngine` 调用提示词管线时未传递 `sessionId`，且 `ChatPromptBuilder.buildPromptMetadata` 未写入 `sessionId` | 从 `metadata.sessionId` / `metadata.chatId` / `liveChatState` 提取真实 `sessionId` 并贯通全部提示词管线与 `prompt.build` RPC；新增跨会话隔离回归验证 (`sess-A` 注入不泄露至 `sess-B`) |

## 二、权限与生命周期边界加固

- **正文事件内容隔离**：`PluginHub.canReceiveEvent` 强制要求接收 `chat.message.*` / `generation.delta` 必须同时持有 `events` + `chat.read`（QuickJS 与 WebView 同步执行）；更新 `community-message-stats/manifest.json` 补齐 `chat.read`。
- **`SERVICE_REPLACE` 真实参与业务校验**：`PluginHub.canProvideService` 强制第三方插件接管核心服务（`app.home`、`chat.ui`、`chat.engine`、`prompt.build`、`llm.generate`、`image.generate`、`memory.*`、`quickreply.*`、`social.wechat.*`）必须持有 `service.replace`，撤销后立刻回退。
- **权限撤销即时失效**：事件分发、处理管线执行、UI 插槽显示/触发、资源句柄（`res://`）与核心服务替换均实时复核权限。
- **跨插件调用链防提权**：修复 `PluginCallContext` 区分 `callChain`（循环检测）与 `callerChain`（上游插件 ID 链），并在 `PluginJsRuntime` 自动跨 JS 异步边界透传，阻断低权限插件借高权限代理提权。
- **Android QuickJS 32MB 内存上限落真**：经 `javap` 核实 `QuickJSContext.setMemoryLimit(int)`，已在 `AndroidQuickJsEngineProvider.create()` 中显式调用。
- **真正 `ON_DEMAND` 按需加载**：`PluginManager` 启动期仅为 `EAGER` / `BACKGROUND_EVENTS` 或声明 `listens` 的 JS 插件创建 QuickJS 实例；其余 `ON_DEMAND` 插件登记轻量服务占位（0 JS 实例），首次调用服务、点击 UI 或打开页面时实时唤醒。
- **微信插件激活不覆盖用户原有关闭设置**：拆分 `appPreferences.wechatEnabled`（用户偏好）与 `TellevGraph.wechatPluginActiveFlow`（插件启用态），最终生效为二者逻辑与。

## 三、真实业务插件化落地

1. **快捷回复完全经中枢**：移除 `ChatScreen` 对 `QuickReplyStore` 的直接依赖，全面通过 `QuickReplyPluginClient` 调用 `quickreply.list` / `quickreply.save` / `quickreply.execute`；新增真实第三方替换插件 `community.quick-reply`。
2. **长期记忆完全经中枢**：`ChatGenerationCoordinator` 与 `ChatMemoryActions` 全面经由 `PluginHub` 调用 `memory.retrieve` / `memory.record` / `memory.status` / `memory.manage`；官方 60s 空闲整理定时任务迁入 `tellev.memory` 专属 `PluginScope`，禁用即取消；新增真实第三方替换插件 `community.keyword-memory`。
3. **第三方 `chat.ui` 真实接管聊天路由**：`TellevRoot` 根据 `activeChatUiPluginId()` 动态切换原生 `ChatScreen` 或第三方 WebView 聊天界面；将 `liveChatState` 收发与控制桥上提至 `TellevRoot`；新增可实际聊天的第三方插件 `community.vn-chat-ui`（含选角、分页历史、流式输出、快捷回复条与发消息）。
4. **官方 `prompt.build` 对外 RPC 真实化**：不再是简单拼接，改为完整调用 `DefaultPromptEngine.build()`，真实展开宏、激活世界书并返回诊断信息。
5. **四语多语言补齐**：新增 `_i18n/plugins.tsv` 与 109 条四语（zh-CN / en / ja / ko）翻译，全面接入 `PluginManagerScreen`、`RecoveryScreen`、`PluginWebViewPage`、`ExtensionsScreen`、`TellevRoot`。

## 四、剩余未完成项（诚实声明）

- `tellev.settings`、`tellev.creation`、`tellev.compat.*` 仍为原生实现（仅目录登记，未宣称已完成业务解耦）。
- 物理 Android 真机冷启动 TTID、万条消息真实滚动帧率与 WebView 长期内存曲线尚未实测。
- 真实付费外部模型供应商（如 OpenAI/DeepSeek/Gemini 真实 API Key）端到端调用未在无凭据环境下执行，当前模型链路验证基于离线测试模型插件与单元测试。
