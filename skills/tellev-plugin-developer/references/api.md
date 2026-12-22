# Tellev Plugin JavaScript SDK 参考

完整 TypeScript 定义见 `plugin-sdk/tellev-plugin-sdk.d.ts`。

## 一、逻辑入口 (`main.js`，运行于 QuickJS 独立沙箱)

```js
module.exports = {
  async activate(ctx) {
    // 1. 注册 RPC 服务
    ctx.provide("myplugin.hello", async (params, callCtx) => {
      return { greeting: `Hello ${params.name || "Tellev"}` };
    });

    // 2. 注册流式服务（支持主动取消）
    ctx.provideStream("myplugin.streamDemo", (params, emit, signal) => {
      emit({ type: "delta", text: "第一段" });
      if (!signal.aborted) emit({ type: "delta", text: "第二段" });
      emit({ type: "done", done: true });
    });

    // 3. 调用其他插件服务（自动/手动连接路由）
    const cur = await ctx.call("character.current", {});

    // 4. 订阅与发布事件
    ctx.on("chat.message.saved", (event) => {
      ctx.log.info("收到新消息: " + event.payload.messageId);
    });
    await ctx.emit("myplugin.ready", { ok: true });

    // 5. 注册提示词处理管线
    ctx.pipeline.register("prompt.worldbook", 100, (payload) => {
      const injections = (payload.injections || []).concat([
        { role: "system", content: "[我的插件注入背景]" }
      ]);
      return Object.assign({}, payload, { injections });
    });

    // 6. 隔离存储（私有 / 会话级 / 配置）
    ctx.storage.set("count", 1);
    ctx.storage.session("sess-1").set("mood", "happy");

    // 7. 响应声明式 UI 按钮点击 & 推送后台通知
    ctx.ui.onAction("my-btn", () => ({
      handled: true,
      insertText: "插入输入框的文本",
      toast: "执行成功"
    }));
    ctx.ui.notify("后台提示", "页面关闭后也能发送通知", { actionPage: "ui/index.html" });
  },
  async deactivate() {
    // 宿主会自动清理所有注册的服务/事件/管线/插槽/协程，此处仅做可选收尾
  }
};
```

### 长期记忆的进度和来源

`memory.record` 和 `memory.manage` 的 `rebuild`、`retry`、`resume`、`rebuild_vectors` 默认按连续 5 分钟无进度判定超时。每开始一段实际工作，可调用 `callCtx.reportProgress?.(阶段说明)`。例如处理第 3 段时传入 `"整理第 3/8 段"`。只报告实际进度，省略原消息、模型请求和凭据。普通 RPC 默认 30 秒，调用方明确给出的 `timeoutMs` 始终限制整次调用。

记忆服务在 `records` 中返回 [MemoryRecord](data-types.md)。用 `sourceIds` 引用同一会话的原消息，手动修正的记录应标记 `manual` 并清空引用。

调用方可向 `ctx.call` 或 `window.tellev.call` 的第三个参数传入 `onProgress`。它只接收这次调用的进度。不同插件的进度文字应作为纯文本显示，结果以最终返回值为准。普通调用可省略此参数。

```js
const result = await window.tellev.call("memory.manage", { action: "retry", sessionId }, {
  onProgress(stage) { progressLabel.textContent = stage; }
});
```

## 二、独立页面入口 (`ui/index.html`，运行于隔离 WebView)

宿主自动注入全局 `window.tellev`：
- `await window.tellev.call(serviceName, params, { onProgress })`，第三个参数可选
- `window.tellev.stream(serviceName, params, { onChunk, onDone, onError })`（返回 `{ cancel() }`）
- `await window.tellev.emit(eventName, payload)` / `window.tellev.on(eventName, cb)`
- `await window.tellev.storage.get/set/remove` 与 `window.tellev.storage.session(sid).get/set`
- `await window.tellev.ui.invokeAction(actionId, payload)`
- `window.tellev.ui.notify(title, body, opts)` / `window.tellev.ui.close()`
- `window.tellev.ui.openHostRoute("chat" | "wechat" | "characters" | "world" | "plugins" | "settings" | "recovery")`
- `window.tellev.ui.openPlugin(pluginId, pagePath)`

`ctx.permissions.list()` 同步返回当前权限，`await window.tellev.permissions.list()` 返回页面所属插件的权限。`call` 失败时可按 `error.code` 处理。 详见 [宿主接口速查](host-api.md)。
