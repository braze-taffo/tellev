# UI 插槽与独立页面开发指南

## 一、标准声明式插槽
- `app.navigation`：应用导航/独立应用入口
- `app.settings`：设置项入口
- `app.overlay`：全局浮层/横幅
- `chat.header`：聊天顶部状态条
- `chat.input.top` / `chat.input.tools`：聊天输入框上方工具胶囊
- `chat.message.before` / `chat.message.after` / `chat.message.menu`：消息前后与长按菜单
- `chat.background`：聊天背景贡献
- `character.detail`：角色详情扩展入口

## 二、动作返回契约 (`UiActionResult`)
声明式按钮点击时，在 `main.js` 的 `ctx.ui.onAction(id, handler)` 中返回：
```js
return {
  handled: true,
  insertText: "安全插入到输入框光标处的文本（绝不自动发送）",
  toast: "简短反馈提示",
  openPluginId: "可选：跳转的目标插件 ID",
  openPage: "ui/index.html"
};
```

## 三、独立 WebView 页面与可替换主界面
- 任何复杂应用（如微信类多 Tab 社交、RPG 背包、图鉴）均可在 `ui/index.html` 中自由使用原生 HTML/CSS/JS 或 Vue/React 打包产物。
- 若需构建**可替换应用主界面**，在 `manifest.json` 中声明 `"provides": ["app.home"]` 与 `"ui": "ui/index.html"`，在页面中通过 `window.tellev.ui.openHostRoute("chat" | "wechat" | "characters" | "world" | "plugins" | "settings" | "recovery")` 与 `window.tellev.ui.openPlugin(id, ui)` 组织应用导航。
- 注意响应式与深浅色模式（推荐使用 CSS `prefers-color-scheme` + `viewport-fit=cover`）。

## 设置与创作

在 `provides` 中声明 `settings.ui` 或 `creation.ui`，指定 `ui` 页面并申请 `ui.register`、`service.replace`。入口可通过 `window.tellev.plugin.params.route` 读取。需要处理已有角色或世界书时申请 `character.read`，检查对应的 `cardId` 或 `bookId`。

外观设置示例见 `examples/modules/appearance`。生成服务与创作页面可以分开选择，页面可用 `window.tellev.stream("creation.generate", params, callbacks)` 发起流式生成。页面和离线生成示例分别见 `examples/modules/creation-notebook` 与 `examples/modules/creation-local`。
