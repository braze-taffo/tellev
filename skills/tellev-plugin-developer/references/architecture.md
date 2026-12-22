# Tellev 插件运行架构与生命周期

## 一、混合执行架构（方案 C）
- **逻辑层（QuickJS 独立沙箱）**：`manifest.main` 在独立 QuickJS Isolate 中运行（默认 32MB 内存上限），冷启动 < 10ms，不依赖 WebView。即使界面关闭，插件仍可监听事件、执行管线、调用模型、发送全局通知。
- **共享 UI 层（声明式原生插槽）**：按钮、状态条、菜单项、导航入口通过 `manifest.uiContributions` 或 `ctx.ui.register(...)` 声明，由宿主 Compose 层原生渲染并标明插件来源。
- **独立页面层（按需隔离 WebView）**：`manifest.ui` 在用户打开页面时按需创建独立 WebView（虚拟源 `https://p-<hash>.plugins.tellev.local/`），页面关闭立即销毁回收内存。

## 二、生命周期状态机
`INSTALLED` → `ENABLED` → `LOADED` → `RUNNING` ↔ `UI_VISIBLE` / `PAUSED` → `DISABLED` / `FAILED`

## 三、副作用清理保证
宿主采用可逆作用域账本（DisposableScope）：插件被禁用或卸载时，其注册的全部服务、流式服务、事件监听器、处理管线、UI 贡献、内容归属区、资源句柄与在途协程自动撤销，绝不发生事件重复注册或卸载后迟到回调。
