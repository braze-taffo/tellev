# 权限清单与安全边界

| 权限名 | 风险级别 | 用户可读说明 |
| --- | --- | --- |
| `storage` | 低 | 读写插件专属私有存储与会话级存储 |
| `events` | 低 | 订阅和发布插件中枢事件（不含敏感正文消息内容） |
| `service.call` | 低 | 调用已注册服务（受目标服务附加权限约束） |
| `ui.register` | 低 | 向公共 UI 插槽注册入口与按钮 |
| `character.read` | 中 | 读取当前活跃角色、角色列表与 `character.changed` 事件 |
| `chat.read` | 中 | 读取当前会话、分页聊天记录、记忆检索与 `chat.message.*` / `generation.delta` 正文事件 |
| `media` | 中 | 调用媒体服务或读取授权资源句柄 `res://...` |
| `chat.write` | 高 | 修改或向当前会话发送聊天消息、记录/管理长期记忆 |
| `prompt.modify` | 高 | 参与 `prompt.*` 管线或改写提示词 |
| `llm.invoke` | 高 | 调用大模型文本生成服务 |
| `network` | 高 | 发起受控网络访问 |
| `files` | 高 | 访问用户授权的文件 |
| `clipboard` | 高 | 访问系统剪贴板 |
| `microphone` | 高 | 请求系统语音识别 |
| `settings.read` | 需授权 | 读取共享外观偏好，不含模型配置和密钥 |
| `settings.write` | 高 | 修改允许的单项外观偏好 |
| `character.write` | 高 | 创建、编辑或删除角色卡 |
| `worldbook.read` / `worldbook.write` | 需授权 | 读取或修改世界书 |
| `preset.read` / `preset.write` | 需授权 | 读取、修改或选用预设 |
| `creation.read` / `creation.write` | 需授权 | 读取或修改创作草稿、原文和封面 |
| `wechat.read` / `wechat.write` | 需授权 | 读取或改动模拟微信记录 |
| `settings.manage` | 高 | 管理语言、微信开关等应用偏好 |
| `provider.manage` | 高 | 管理模型和供应商配置 |
| `media.manage` | 高 | 管理图像与视频配置 |
| `persona.manage` | 高 | 管理用户身份 |
| `secrets.manage` | 高 | 用户在宿主面板内管理凭据，密钥不返回 JS |
| `backup.manage` | 高 | 用户在宿主面板内执行备份和恢复，还需 `files` |
| `compat.invoke` | 高 | 调用 EJS、MVU 初始化和 ST 命令 |
| `service.replace` | 高 | 提供或替换核心业务服务（如 `app.home`、`chat.ui`、`prompt.build`、`llm.generate`、`memory.*`、`quickreply.*`） |

## 硬性安全边界（已在宿主运行时强制执行）

1. **安装 / 启用 / 授权分离并持久化**：内置与外部插件默认仅获得清单已声明的基础权限（`storage` / `events` / `service.call` / `ui.register`），所有中高风险权限默认关闭，且用户授予/撤销的结果经原子日志写入 `permissions.json`，重启后完整保留。
2. **正文事件防泄漏**：仅凭 `events` 权限**无法**收到 `chat.message.saved`、`chat.message.edited`、`chat.message.deleted` 或 `generation.delta` 的正文内容，必须同时获得 `chat.read` 权限（QuickJS 与 WebView 双向执行同一校验）。
3. **核心服务替换门禁**：任一插件若要接管 `app.home`、`chat.ui`、`prompt.build`、`llm.generate`、`memory.*`、`quickreply.*` 等核心服务，必须显式获得 `service.replace` 权限；页面权限撤销后可退回原生界面。已显式绑定的生成、聊天引擎和兼容服务失效时，调用会停止。
4. **撤销即时失效**：撤销 `events` / `chat.read` / `prompt.modify` / `ui.register` / `media` / `files` / `service.replace` 后，既有事件监听、处理管线、UI 插槽按钮、资源句柄（`res://...`）与服务替换立即失效，无需重启应用。
5. **跨插件调用链防提权**：`PluginHub` 与 `PluginJsRuntime` 自动透传 `callerChain`（上游调用方插件 ID 链）与 `callChain`（循环调用检测链）；低权限插件 A 调用高权限插件 B 再间接访问 `character.current` / `chat.history` / `llm.generate` 时会被直接拦截。
6. **凭据与命名空间隔离**：API Key 由宿主 `SecretStore` 托管；第三方包禁止占用 `tellev.*` 官方命名空间或越界访问其他插件目录。
7. **独立沙箱内存上限**：Android 生产环境基于 16KB 页对齐 QuickJS (`wang.harlon.quickjs:wrapper-android:3.2.3`)，为每个活跃 JS 插件实例强制设置 `setMemoryLimit(32MB)` 与 `setMaxStackSize(1MB)`；且 `on_demand` 插件在启动期不创建 QuickJS 实例，仅在首次调用或点击时按需唤醒。

具体组合、字段及冲突恢复见 [宿主接口](host-api.md)。恢复官方连接会保留用户拒绝的权限。
