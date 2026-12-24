# Tellev 插件平台总体架构设计

## 1. 设计目标与硬性原则

1. **Everything is a Plugin**：除极简 Android 原生宿主基础设施（启动器、插件发现/安装器、中枢、QuickJS 逻辑沙箱、按需 WebView 容器、受控系统能力接口、权限与故障恢复界面）外，所有业务功能均可插件化与可替换。
2. **官方插件与第三方插件同等能力**：官方内置插件与第三方安装包共用同一套 `PluginManifest`、服务注册机制、通信协议、权限模型、UI 插槽与独立页面契约。原生实现可继续使用编译进 APK 的 Compose 和存储适配器。JS 经 [受控宿主接口](HOST-API.md) 操作同一份数据。来源用于标识和默认排序，不代替授权。
3. **渐进式演进与零破坏兼容**：保留全部已有 SillyTavern 角色卡/世界书/预设/正则/MVU/酒馆助手/EJS/STScript/微信/记忆/媒体/AI 制卡能力。过渡期内，现有 Kotlin 核心引擎通过标准插件契约注册进 `PluginHub`，同时允许第三方 JS 插件提供相同服务并在用户选择后真实替换之。

## 2. 分层架构

```text
┌────────────────────────────────────────────────────────┐
│                      第三方插件                         │
│   独立主界面 / 提示词引擎 / 模型供应商 / 社交 / RPG ...  │
├────────────────────────────────────────────────────────┤
│                  官方内置插件（默认启用）                │
│  主界面 / 聊天 / 快捷回复 / 提示词 / 供应商 / 记忆 / 微信 │
├────────────────────────────────────────────────────────┤
│          Tellev Plugin SDK (JS + WebView Bridge)       │
├────────────────────────────────────────────────────────┤
│             Tellev PluginHub（核心插件中枢）             │
│  Manifest校验 / 服务发现与连接 / RPC / PubSub / Stream  │
│  Pipeline / 内容归属 / UI插槽 / 权限与委托 / 副作用清理   │
├────────────────────────────────────────────────────────┤
│               Android 原生宿主基础设施                  │
│  QuickJS 逻辑沙箱 / 按需隔离 WebView / 资源句柄 / 恢复页 │
└────────────────────────────────────────────────────────┘
```

## 3. JS 运行时与验证方式

- Android 由 [AndroidQuickJsEngineProvider](../../app/src/main/java/app/tellev/core/plugin/PluginJsRuntime.kt) 使用 `wang.harlon.quickjs:wrapper-android` 执行 `main.js`。默认每个 JS 引擎限制为 32 MiB 内存和 1 MiB 栈。WebView 单独负责 HTML 页面。
- 服务、事件与流式回调用 `PluginHub` 传递。一个插件上同时有多个异步请求时，各自携带上游调用链、会话和授权范围。插件退出或用户撤权会清理未完成的任务。
- JVM 测试通过 `JsEngineProvider` 使用 `io.github.dokar3:quickjs-kt-jvm`。测试包还会在 Android 运行时实际安装插件，对照真实页面、授权和存档。两种运行记录见[第八轮验收](ROUND8-FIX-REPORT.md)。

## 4. 混合 UI 架构方案 C

1. **宿主共享公共壳层（声明式原生插槽）**：
   - 插件在清单或运行时通过 `ctx.ui.register(descriptor)` 向公共插槽注册按钮、菜单项、导航入口、设置项、状态条、通知横幅与页面入口。
   - 插槽包括：`app.navigation`、`app.settings`、`app.overlay`、`chat.header`、`chat.message.before`、`chat.message.after`、`chat.message.menu`、`chat.input.top`、`chat.input.tools`、`chat.background`、`character.detail`。在原生界面添加入口时请从这 11 个位置中选择。插件自有 HTML 页可以自行布局。
   - 宿主用 Compose 渲染入口，并显示插件来源。声明 `widget` 后，用户可点击打开插件的 WebView 组件。具体规则见[界面手册](../../skills/tellev-plugin-developer/references/ui.md)。
2. **复杂插件独立按需 WebView**：
   - 声明 `"ui": "ui/index.html"` 的插件可拥有完全自定义的 HTML/CSS/JS（支持任意前端框架）交互界面。
   - 每个页面加载在独立隔离的虚拟 HTTPS 源 `https://p-<sha256(pluginId)>.plugins.tellev.local/` 下，由宿主按白名单拦截仅提供插件包内静态资产，严禁越权访问本地文件或外部任意导航。
   - 页面关闭时立即销毁 WebView 释放内存；其 `main.js` 逻辑仍在独立 QuickJS 沙箱中响应事件和任务。
3. **可替换主界面 (`app.home`) 与聊天界面 (`chat.ui`)**：
   - 默认指向官方 Compose 壳层（`tellev.shell` / `tellev.chat-ui`）。
   - 当用户将 `app.home` 或 `chat.ui` 服务连接切换为第三方插件时，宿主加载对应插件提供的独立 WebView，同时保留原生安全退出与故障恢复入口。

## 5. 插件中枢（PluginHub）通信原语

业务服务通过连接选择提供者。宿主操作经 `HostCapabilities` 直接分发，不接受业务插件重定向。`ActivePluginCalls` 跟踪调用方、上游和目标实现。授权、方案和连接变化时重新校验在途调用。前台面板额外绑定页面实例，页面退出后旧请求失效。

1. **服务注册与双层连接（自动发现 + 手动覆盖）**：
   - 保留 `host.*` 给宿主操作。插件可声明自有业务命名空间服务（如 `cultivation.getRealm`）。
   - 连接解析优先级：`consumerPluginId` 专属覆盖绑定 → 全局服务绑定 → 默认可用且健康提供者（官方优先度可被用户随时覆盖）。
2. **RPC（请求/响应）**：携带调用方插件 ID、超时控制、Kotlin 协程取消传播与权限校验。
3. **Pub/Sub（事件发布/订阅）**：单监听器异常隔离、防重复注册、插件卸载/禁用时自动清理。
4. **Stream（流式数据）**：基于 Kotlin `Flow<PluginStreamChunk>`，支持增量 `delta` / `reasoning` / `progress` / `meta` / `done` / `error` 与主动取消。
5. **Pipeline（有序处理管线）**：支持 `prompt.before_build`、`prompt.worldbook`、`prompt.memory`、`prompt.after_build`、`prompt.tail`、`message.before_send`、`message.after_receive`、`message.render`、`regex.apply` 等明确阶段，按 `priority` 确定性执行，并支持用户调整排序。
6. **ContentRegionRegistry（通用内容归属）**：插件声明独占或非独占内容块（如 `<wechat>`、`<moments>`、`[image]`、`<inventory>`），媒体扫描、渲染等消费者通过中枢查询排除区间，消除业务间硬编码依赖。
7. **可逆副作用账本（DisposableScope）**：借鉴 Cordis 模型，每个插件注册的所有服务、流、监听、管线、插槽、内容区、资源句柄与协程均绑定在其作用域，禁用或卸载时原子撤销。

### 第八轮的业务调用

1. `PluginHub` 按消费方专属连接、全局连接和合适的默认实现解析服务。已指定的写入或生成服务失效时停止操作。页面允许回到已授权的内置页面，避免加载用户没有选择的其他页面。提示词引擎在撤销替换权时沿用已有的官方回退规则。
2. 原生模块通过 `registerModule` 独立注册。同步按钮、实时 UI 状态和带本地资源的请求可以保留 Kotlin 类型，在解析提供者、检查调用者和目标授权以后执行。切换成外部提供者时经 `call`、`stream` 或 `ModulePage` 分发。自动同步、定时分析和正文联动也要使用相同选择。
3. `host.*` 提供共享存档、权限审查、设备和兼容能力。替换业务使用 `provides` 声明服务，操作公用记录时调用受控接口。例子是 `social.wechat.wallet` 提供交易逻辑，`host.wechat` 提供按剧情隔离的文档。用户可以独立选择钱包服务和手机页。
4. 原生业务实现随 APK 编译，外部 JS 在独立运行时和 WebView 执行。能否互换应以公开操作、可见入口、授权撤销及切换回原实现后数据能否继续使用为准。服务清单只用于发现。已验证范围见[第八轮报告](ROUND8-FIX-REPORT.md)。

## 6. 故障恢复机制

原生宿主内建零业务插件依赖的 `RecoveryScreen`：
- 自动触发条件：所有业务插件关闭、`app.home` 指向的插件缺失/禁用/加载失败、连续启动失败熔断、或用户主动从恢复入口 / `tellev://recovery` 进入。
- 恢复能力：查看已安装插件、启停插件、安装本地 `.zip`/`.tvplugin` 插件包、查看错误诊断日志、一键恢复官方默认配置（先自动备份用户原配置，绝不清空聊天记录或其他插件数据）。
