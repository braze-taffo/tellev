# Tellev Plugin JavaScript SDK 参考

完整 TypeScript 定义见 `plugin-sdk/tellev-plugin-sdk.d.ts`。

`minHostVersion` 使用三段版本号。宿主取应用版本的前三段，忽略调试后缀和第四段修订号。要求打开语音设置面板 `settings/tts` 的插件应声明 `"minHostVersion": "1.7.3"`，同时检查面板权限。

## 一、逻辑入口 (`main.js`，运行于 QuickJS 独立沙箱)

下面是一组配套文件。按钮插入草稿，获得事件和聊天读取权限后会统计保存次数。处理器在启用时注册，读取数据时再检查授权。

`manifest.json`

```json
{
  "id": "community.counter",
  "name": "场记计数",
  "version": "1.0.0",
  "minHostVersion": "1.7.2",
  "main": "main.js",
  "lifecycle": "background_events",
  "permissions": ["events", "storage", "ui.register", "chat.read"],
  "listens": ["chat.message.saved"]
}
```

`main.js`

```js
module.exports = {
  activate(ctx) {
    const ready = () => ["storage", "events", "chat.read"].every(p => ctx.permissions.check(p));
    const count = () => Number(ctx.storage.get("saved") || 0);
    ctx.on("chat.message.saved", () => {
      if (ready()) ctx.storage.set("saved", count() + 1);
    });
    ctx.ui.register({ id: "cue", slot: "chat.input.tools", label: "插入场记" });
    ctx.ui.onAction("cue", () => ({
      insertText: "【场景】 ",
      toast: ready() ? "已保存 " + count() + " 次" : "统计需要存储、事件和聊天读取权限"
    }));
  }
};
```

服务注册示例见 Skill 的 `templates/service-plugin`。处理器可在用户点击后使用 `await ctx.call(serviceName, params)`，需 `service.call` 及目标服务权限。事件与管线的输入、返回和授权见 [事件与管线](events.md)。宿主会释放注册项。可选的 `deactivate()` 适合做简短的本地收尾。

### 长期记忆的进度和来源

`memory.record` 和 `memory.manage` 的 `rebuild`、`retry`、`resume`、`rebuild_vectors` 默认按连续 5 分钟无进度判定超时。每开始一段实际工作，可调用 `callCtx.reportProgress?.(阶段说明)`。例如处理第 3 段时传入 `"整理第 3/8 段"`。只报告实际进度，省略原消息、模型请求和凭据。

页面和后台的 `call` 共用默认超时。普通调用为 30 秒，模型生成、网络、文件选择和剪贴板为 120 秒，语音、微信对话、同步、代发、时钟推断、钱包初始化、头像提示词和单次攻略分析为 180 秒。图片与媒体生成、头像生成和批量攻略分析为 300 秒。显式给出的 `timeoutMs` 限制整次调用。

记忆服务在 `records` 中返回 [MemoryRecord](data-types.md)。用 `sourceIds` 引用同一会话的原消息，手动修正的记录应标记 `manual` 并清空引用。

调用方可向 `ctx.call` 或 `window.tellev.call` 的第三个参数传入 `onProgress`。它只接收这次调用的进度。不同插件的进度文字应作为纯文本显示，结果以最终返回值为准。普通调用可省略此参数。

```js
const result = await window.tellev.call("memory.manage", { action: "retry", sessionId }, {
  onProgress(stage) { progressLabel.textContent = stage; }
});
```

## 二、独立页面入口 (`ui/index.html`，运行于隔离 WebView)

宿主自动注入全局 `window.tellev`：
- `await window.tellev.call(serviceName, params, { sessionId, timeoutMs, onProgress })`，第三个参数可选
- `window.tellev.stream(serviceName, params, { onChunk, onDone, onError }, { sessionId })`，第四个参数可选，返回 `{ cancel() }`
- `await window.tellev.emit(eventName, payload)` / `window.tellev.on(eventName, cb)`
- `await window.tellev.storage.get/set/remove` 与 `window.tellev.storage.session(sid).get/set`
- `await window.tellev.ui.invokeAction(actionId, payload)`
- `window.tellev.ui.notify(title, body, opts)` / `window.tellev.ui.close()`
- `window.tellev.ui.openHostRoute("chat" | "wechat" | "characters" | "world" | "extensions" | "plugins" | "settings" | "recovery")`
- `window.tellev.ui.openPlugin(pluginId, pagePath)`

`ctx.permissions.list()` 同步返回当前权限，`await window.tellev.permissions.list()` 返回页面所属插件的权限。`call` 失败时可按 `error.code` 处理。 详见 [宿主接口速查](host-api.md)。
