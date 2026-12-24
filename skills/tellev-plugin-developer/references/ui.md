# 公共界面插槽与插件页面

先在清单声明 `ui.register`。使用 `uiContributions` 添加固定入口，也可在 `activate(ctx)` 里调用 `ctx.ui.register(descriptor)` 动态添加。选择 `eager` 能让动态入口随插件启用出现。用户收回权限后入口消失，恢复授权后会重新显示。

## 11 个位置

下表适用于自带界面。插件提供的独立 WebView 自己布局。`slot` 选择位置，`type` 是语义提示，由宿主绘制按钮和菜单。每个插件内 `id` 唯一，`label` 必填。`order` 小的在前，默认 100，同序按插件 ID 排列。`badge` 可在按钮上显示短文字。

| `slot` | 用户在哪里操作 |
| --- | --- |
| `app.navigation` | 主界面导航区的可滚动入口 |
| `app.settings` | 设置页的扩展入口 |
| `app.overlay` | 屏幕边缘拼图按钮内的菜单。恢复、插件管理等页面保留宿主管理空间 |
| `character.detail` | 角色详情。角色上下文需要 `character.read` |
| `chat.header` | 聊天顶栏下方的入口 |
| `chat.background` | 消息列表背景和顶部菜单。第一项的 `metadata.color`、`metadata.endColor` 指定低透明度渐变色，格式 `#RRGGBB`。全部入口可在菜单操作 |
| `chat.message.before` / `chat.message.after` | 各条消息的上方和下方 |
| `chat.message.menu` | 消息的更多菜单，也可长按消息头打开 |
| `chat.input.top` / `chat.input.tools` | 输入区上方和工具区。自带样式与 DSH 均可插入草稿 |

## 选择动作

- `invoke_action` 为默认动作。`target` 省略时使用 `id`。在 `main.js` 用 `ctx.ui.onAction(target, handler)` 注册处理器。参数包含 `slot, contributionId`。有 `chat.read` 时聊天页可附 `sessionId`，消息入口另附 `messageId, role, content`。有 `character.read` 时相关页面可附 `characterId`。请兼容字段缺省。
- `open_ui` 打开本插件的 `target` 相对路径，省略时用清单 `ui`。页面通过 `window.tellev.plugin.params` 读取上述已授权的定位信息，不传正文。
- `emit_event` 将 `target` 作为自定义事件名，还要 `events`。只公开 `slot, contributionId`，不广播聊天和角色上下文。

以下代码放在声明了 `main`、`"lifecycle": "eager"` 和 `"permissions": ["ui.register"]` 的插件里。

```js
module.exports = {
  activate(ctx) {
    ctx.ui.register({id: "cue", label: "插入场记", slot: "chat.input.top"});
    ctx.ui.onAction("cue", () => ({insertText: "【场景】 ", toast: "已插入草稿"}));
  }
};
```

返回值可以包含 `handled`（默认 `true`）、`toast`、`insertText`、`openPage` 和 `openPluginId`。`handled: false` 忽略本次动作。只有聊天页面会把 `insertText` 插入当前光标位置或替换选区，不自动发送。只给 `openPage` 时打开自己的页面。跨插件跳转无需传入聊天正文。`window.tellev.ui.invokeAction` 返回同一对象，独立页面自行使用返回数据。

## 内嵌组件

将 `type` 设为 `widget`，`action` 设为 `open_ui`，由用户点击展开本插件的 HTML。`target` 可指定包内路径，省略时使用 `ui`。`app.overlay` 以悬浮窗呈现，其余可展开区域以内嵌页面呈现。`chat.message.menu` 和 `chat.background` 使用菜单动作，不接受组件。`metadata.heightDp` 控制高度，悬浮窗范围 152–520，内嵌范围 152–360。页面通过 `window.tellev.ui.close()` 收起。

要接管现有标签、编辑页面、媒体库或来电界面，先读[页面与服务](modules.md)。已声明的 `ui`、用户选中的提供者和路由参数共同决定页面，主程序会在撤权后移除对应视图或清掉上下文再加载。

## 通知和独立页面

`ctx.ui.notify("标题", "正文", {actionPage: "ui/index.html", sessionId})` 或 `window.tellev.ui.notify` 在应用内显示约 5 秒的横幅。`sessionId` 为可选字段。点击后打开本插件的 `actionPage`，`plugin.params` 含 `notificationId`，有 `chat.read` 时可附 `sessionId`。通知事件的公开内容见 [事件与管线](events.md)。后台通知逻辑放在已启用的 `main.js` 中。

复杂交互可将 HTML、CSS、JS 或前端框架的打包产物放进插件。声明 `"provides": ["app.home"]` 和 `"ui": "ui/index.html"`，申请 `ui.register` 与 `service.replace`，用户选择后即可接管主页。使用 `window.tellev.ui.openHostRoute` 跳转到 `chat`、`characters`、`world`、`extensions`、`plugins`、`settings`、`wechat`、`recovery`。用 `window.tellev.ui.openPlugin(id, page)` 进入其他插件。

## 设置与创作

在 `provides` 中声明 `settings.ui` 或 `creation.ui`，指定 `ui` 页面并申请 `ui.register`、`service.replace`。入口可通过 `window.tellev.plugin.params.route` 读取。处理已有角色或世界书时申请 `character.read`，检查对应的 `cardId` 或 `bookId`。

外观设置示例见 `examples/modules/appearance`。生成服务与创作页面可以分开选择，页面可用 `window.tellev.stream("creation.generate", params, callbacks)` 发起流式生成。页面和离线生成示例分别见 `examples/modules/creation-notebook` 与 `examples/modules/creation-local`。
