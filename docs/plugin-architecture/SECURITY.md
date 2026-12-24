# Tellev 插件平台权限与隔离

## 一、核心安全原则

1. **官方与第三方使用同一权限框架**：所有插件（含官方内置插件）均登记在 `PluginPermissionStore`，用户可在「插件中心 → 权限」随时撤销任意插件权限。
2. **安装 / 启用 / 授权严格分离且持久化**：
   - 官方和第三方插件都只默认获得清单声明的 `storage`、`events`、`service.call`、`ui.register`。用户可撤销。
   - 其余权限需要用户选择。`service.replace` 决定是否能提供核心服务，数据读写、网络和设备操作按各自权限独立检查。详见 [宿主接口速查](HOST-API.md)。
   - `PluginPermissionStore` 首次读写前自动从磁盘恢复 `permissions.json`（Journaled 原子写），在冷启动时复用已保存的用户决定。首次启动和升级时先显示内置插件新增的权限，用户可清空、逐项选择或接受建议。未确认时不写入授权。已有拒绝不会因升级或恢复默认连接而改变。损坏的记录备份后按照最小权限恢复。
3. **正文聊天事件权限隔离**：
   - 仅拥有 `events` 权限的插件**无法**收到 `chat.message.saved`、`chat.message.edited`、`chat.message.deleted` 或 `generation.delta` 事件载荷；必须同时持有 `chat.read` 权限。
   - 订阅 `character.changed` 必须同时持有 `character.read` 权限。
   - 该规则在 `PluginHub.emit`（QuickJS 逻辑层）与 `PluginWebViewPage`（WebView 事件桥）双向强制执行。
4. **核心业务服务替换门禁 (`service.replace`)**：
   - 官方和第三方插件提供或替换核心业务服务（`app.home`、`chat.ui`、`chat.engine`、`prompt.build`、`llm.generate`、`image.generate`、`media.generate`、`memory.*`、`quickreply.*`、`social.wechat.*`、`settings.*`、`creation.*`、`compat.*`）必须显式获得 `service.replace` 权限。
   - 第三方自定义全新服务（如 `cultivation.*`、`stats.summary`）无需 `service.replace`，保留完全自由度。
5. **权限撤销即时失效**：
   - 撤销 `events` / `chat.read` → 既有事件监听器立即停止接收后续事件。
   - 撤销 `prompt.modify` / `chat.write` → 已注册的 `prompt.*` / `message.*` 处理管线立即停止执行。
   - 撤销 `ui.register` → 已注册 UI 插槽按钮立即隐藏且禁止触发。
   - 撤销 `media` / `files` → 已签发与被授权的 `res://` 资源句柄立即注销失效。
   - 撤销 `service.replace` 后，该提供者失去接管资格。微信、设置与创作页面可回到已授权的官方页面。创作生成、兼容服务等显式绑定失效时会停止调用。
   - `settings.read/write` 外观设置服务读写分开授权。读取只返回外观白名单中的六个字段，写入只返回本次修改的键值，不会连带返回其它设置。
   - 替换创作页不会获得原生草稿目录。接管生成会收到本轮请求正文。关联来源标识分别检查 `character.read` 和 `worldbook.read`。读写共享草稿需独立授权。
   - 兼容运行时可接收脚本源码、事件或提示词上下文。只把相关服务交给可信的处理器。原生运行时令牌留在宿主。
   - 受控设置面板只按当前调用链的权限显示功能。文件选择、剪贴板和语音识别还会逐次询问用户。页面切换后不把旧请求的结果交给新页面。对已交出的数据或已完成的写入，事后撤权无法回收或撤销。
6. **跨插件调用链防提权（Capability Delegation Audit）**：
   - `PluginHub.call` / `stream` 与 `PluginJsRuntime` 显式透传 `callerChain`（真实上游调用方插件 ID 链）与 `callChain`（循环调用检测跳点链）。
   - 未获敏感权限（如 `character.read` / `chat.read` / `llm.invoke`）的插件 A 即使调用已获权限的代理插件 B，中枢也会在调用链校验中拦截并返回 `PluginPermissionDeniedException`。
7. **命名空间与包体安全**：
   - `PluginPackageInstaller` 拦截 ZIP Slip（`..`）、符号链接、超大包（>32MB / >500 文件）、伪造 `official = true` 以及占用 `tellev.*` 官方命名空间。
   - 升级采用 staging 校验 + 旧版备份 + 失败自动回滚；新版本新增权限不自动授予。
8. **凭据隔离与兼容层边界**：
   - API Key 仅由 `SecretStore` 托管，绝不向插件暴露明文密钥。
   - 既有角色卡 HTML/STScript/MVU/酒馆助手脚本继续受限于原 `WebViewJsExtensionHost` 与 `ExtensionPermissionManager`，绝不自动提升为系统插件权限。
9. **沙箱资源限制**：
   - Android QuickJS 生产引擎对每个活跃插件强制设置 `setMemoryLimit(32MB)` 与 `setMaxStackSize(1MB)`；连续 5 次超时或异常触发熔断降级（`DEGRADED`）。
   - WebView 插件运行在独立虚拟 HTTPS 源 `https://p-<sha256(pluginId)>.plugins.tellev.local/`，禁止 `file://`、禁止混合内容与外部跳出。

## 第八轮的授权边界

- 中枢按每次调用保留独立的身份。QuickJS 异步回调恢复发起请求时的身份，包括流式返回、事件回执和进度回调。服务结束会取消它仍在等待的下游任务。
- 调用链保留原始调用者、服务提供者和原始会话。授权撤销、切换方案或更换提供者时，停止旧请求或拒绝写入。不同动作可在一个服务内嵌套，重复进入同一动作仍按循环处理。
- 权限按动作检查。资料读取、修改、模型调用、凭据管理、媒体访问和联网互相独立。离线 JS 引擎不需要接收原生供应商的端点、密钥或请求头。供应商列表授权不授予文本生成权限。
- 聊天图片经临时资源句柄交接。请求结束、失败或取消时回收临时文件。图库删除须确认并按当前会话、引用与版本重新解析。接口拒绝用任意本地路径替代句柄。
- 首页、来电、通知、日志、扩展和设置可分别替换。旧扩展授权、更新安装确认、插件中心与恢复入口由宿主保管。更新页面只可使用本机检查过的候选版本编号，不接收插件提供的下载地址。
- [接口速查](HOST-API.md)列出每项操作的前置权限、冲突和可恢复错误。通过 `host.panel` 请求受控页面时，调用插件不能读取用户在页面中输入的密钥或越过原调用链的权限。
