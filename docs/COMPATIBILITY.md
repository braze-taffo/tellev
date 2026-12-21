# 功能与兼容性参考

[返回首页](../README.md) · [MVU 兼容性](MVU-COMPATIBILITY.md)

兼容基线为 SillyTavern 1.18.0（51ad27fb86d39a3daca3adaa970375c9670c12df）。

## 主要功能

### 原生 UI

- 纯原生 Android / Jetpack Compose + Material 3 界面，非 WebView 套壳
- 聊天：流式生成、停止生成、重试、swipes、编辑、删除、收藏、附件（图像下采样为 base64，不落盘）、推理块（reasoning）渲染、TavernHelper 风格的 HTML 片段渲染、Markdown 渲染（commonmark + GFM 表格，AI 消息按需走 WebView）；流式回复同样实时套用正则与富文本渲染
- 角色：列表、标签、导入、编辑、复制、导出、删除（含关联变体与内嵌世界书清理）
- 世界书：条目管理、搜索、激活预览、常驻/排他激活，以及 ST 对齐的高级特性——8 种注入位置、4 种选择性逻辑（AND/NOT）、概率触发、递归扫描、正则/全词/大小写匹配、@depth 注入
- 人格（Persona）：列表、创建/编辑/删除、运行时切换
- 扩展：已安装扩展列表、加载/卸载、权限授予状态
- 设置：provider 配置、预设、密钥、主题、备份、扩展管理
- 平板与大屏：双栏聊天、三栏管理布局（基于 AndroidX Window）

### 模型与服务接入

内置 16+ 个 provider 适配器，统一实现 `ProviderAdapter`：

- **OpenAI 兼容**：通用 OpenAI 兼容接口、DeepSeek、tellevclick、火山引擎 Coding Plan
- **聊天补全**：Anthropic、Gemini、OpenRouter、NovelAI、Azure OpenAI
- **本地/自托管**：Ollama、Kobold、KoboldCpp、TextGen (ooba)、llama.cpp server、Horde
- **图像生成**：Stable Diffusion 兼容 API、OpenAI 兼容图像 API
- **语音**：OpenAI 兼容 Speech
- **翻译**：Google 翻译

适配器规范化处理：状态检查、模型列表、流式分块、取消、可重试错误、provider 特定预设字段。

SillyTavern JSON 预设可按 OpenAI / TextGen / Kobold / NovelAI 类别导入，导入后自动成为当前预设。采样参数、提示词顺序、预设正则等受支持字段会进入运行链路；服务商、接口、密钥和模型字段仅原样保留，避免预设意外切换连接配置。设置页会区分已应用、仅保留和暂未支持的字段。

### 提示词引擎

`DefaultPromptEngine` 已实现 SillyTavern 风格的提示词组装：

- 宏展开：`{{char}}`、`{{user}}`、日期/时间、`{{random}}`/`{{roll}}`、`{{newline}}`/`{{space}}`/`{{reverse}}`、`{{greeting::N}}`、`{{model}}`/`{{persona}}`/`{{input}}`、变量宏（`{{getvar::}}` / `{{setvar::name::value}}` / `{{incvar::}}` 等，local/global 分流）与变量简写（`{{.name}}` / `{{$name}}` 及 `++`/`--`/`=`/`+=`/`==`/`!=`/`>`/`<`/`||`/`??`/`||=`/`??=` 等操作符）、扩展提供的宏
- Instruct 模式与上下文模板（Context Template）
- 世界书激活引擎：关键词匹配、selectiveLogic 四逻辑、概率触发、递归扫描、8 种注入位置（before/after/ANTop/ANBottom/atDepth/EMTop/EMBottom/outlet）、@depth 消息注入、优先级与插入顺序排序
- Per-scope 变量：local（`chat_metadata.variables`，随对话持久化）与 global（全局持久化），character（`tavern_helper.variables`，角色卡默认值只读），message（`chat[i].variables[swipe_id]`），斜杠命令/宏/EJS 三处分流一致
- 角色卡深度提示（`data.extensions.depth_prompt`）：按指定 depth 和 role 注入聊天历史
- 角色卡系统提示词（`data.system_prompt`）与越狱提示（`data.post_history_instructions`）
- 群聊发言人排序
- Token 预算感知的上下文裁剪
- ST-Prompt-Template 兼容的 EJS 模板处理（`<%= ... %>` / `<% ... %>`）
- 扩展注入提示（`injectPrompts`，支持 BEFORE_PROMPT / IN_PROMPT / IN_CHAT depth）
- OpenAI 预设行为：`names_behavior`、`squash_system_messages` 与 `assistant_prefill`
- 角色卡与预设正则按 Normal / Display / Prompt 阶段执行，支持 depth、`runOnEdit` 与宏替换，并避免同一 swipe 的 Normal 规则重复运行

### 数据兼容

- 角色卡导入/导出：JSON、PNG、WebP、CHARX、BYAF 元数据解析与写入
- SillyTavern chat JSONL 解析为类型化 `ChatMessage`，保留未知字段
- 世界书解析：条目标志、优先级、depth、order、选择性关键字
- SillyTavern 预设导入/导出：保留未知字段和连接路由字段，运行时只应用明确支持的生成字段
- ZIP 备份导入/导出，含路径遍历防护
- 数据根目录镜像 SillyTavern 的 `USER_DIRECTORY_TEMPLATE`：`context.filesDir/st-data/`

### 扩展运行环境

`WebViewJsExtensionHost` 是 SillyTavern / 酒馆助手（JS-Slash-Runner）兼容层的脚本风格子集实现：

- 每个扩展运行在独立沙盒 WebView，提供 `tellevNative` 桥接
- 兼容 shim 暴露：`SillyTavern`、`getContext`、`eventSource`、`event_types`、`TavernHelper`、`executeSlashCommandsWithOptions`、`executeSlashCommands`、`fetch` 覆写
- 事件总线：108 个 ST 事件常量 + tellev 扩展事件
- `TavernHelper` API：约 140 个方法（generate、角色/世界书/预设/人格 CRUD、注入提示、regex、变量、消息读取/更新、slash 命令等）
- Slash 命令引擎：200+ ST 内建命令，支持管道 `|`、命名参数、引号字符串
- 虚拟 `/api/` 路由：`/api/characters/edit`、`/api/chats/get`、`/api/settings/get`、`/api/secrets/write` 等兼容端点
- 每扩展设置、能力令牌、权限门控与异步请求/授予流程

### 安全

- `AndroidKeystoreSecretStore` 使用 Android Keystore 管理的密钥加密凭据，密文保存在应用私有偏好设置中
- 角色导出和默认备份使用 `SensitiveFieldScanner` 遮盖 JSON 对象中匹配规则的敏感字符串。导出文件仍可能含有个人数据。
- WebView 扩展宿主强化：origin 校验、能力令牌、每扩展权限
- 为兼容自建服务，`network_security_config.xml` 允许明文 HTTP 连接

## 兼容性范围说明

tellev 的扩展运行环境是 SillyTavern / 酒馆助手兼容层的一个**脚本风格子集**实现，并非完整复刻。当前兼容范围：

- **支持**：角色卡内嵌的 TavernHelper 脚本（`data.extensions.tavern_helper.scripts`），包括 ES Module 语法（`import`/`export`）的脚本（如 MVU/ZOD 框架），通过 `<script type="module">` 加载并允许 HTTPS CDN 导入；EJS 模板语法（`<%= ... %>` / `<% ... %>`）、`eventSource` 事件总线、`TavernHelper.*` API、slash 命令、虚拟 `/api/` 路由。
- **不支持**：直接安装酒馆助手（JS-Slash-Runner）本体或提示词模板（ST-Prompt-Template）本体——这两个扩展依赖大量 SillyTavern 内部模块，tellev 的兼容 shim 无法提供完整运行时。tellev 已内置 `TavernHelper` / `EjsTemplate` 兼容 shim 提供等价的脚本能力。
- **不支持**：需要 Tailwind / Vue / jQuery UI 渲染的消息 iframe 扩展、Node 服务端插件、直接文件系统访问。
