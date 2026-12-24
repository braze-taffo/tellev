module.exports = {
  activate(ctx) {
    const granted = p => ctx.permissions.check(p);
    const page = "ui/index.html";
    const read = (key, fallback) => granted("storage") ? ctx.storage.get(key) || fallback : fallback;
    const status = () => "第 " + read("act", 1) + " 幕 · " + read("saved", 0) + " 次保存";
    const needsRead = { toast: "请先允许故事标记读取聊天记录" };
    let enabled = !granted("storage") || ctx.storage.config.get().enabled !== false;
    const needsStorage = { toast: "请先允许故事标记保存插件数据" };

    // The eleventh contribution is registered at activation, alongside ten static entries.
    ctx.ui.register({ id: "cue", slot: "chat.input.top", type: "button", label: "插入场记",
      action: "invoke_action", target: "insert-cue", order: 30 });
    ctx.ui.onAction("insert-cue", () => ({ insertText: "[[scene]] " }));
    ctx.ui.onAction("quote", p => typeof p.content === "string" && granted("chat.read")
      ? { insertText: "「" + p.content.slice(0, 100) + "」" } : needsRead);
    ctx.ui.onAction("bookmark", p => {
      if (!granted("chat.read") || !p.messageId) return needsRead;
      if (!granted("storage")) return needsStorage;
      ctx.storage.set("bookmark", { sessionId: p.sessionId, messageId: p.messageId });
      return { toast: "已标记本楼" };
    });
    ctx.ui.onAction("progress", () => ({ openPage: page }));
    ctx.ui.onAction("summary", () => {
      ctx.ui.notify("故事标记", status(), { actionPage: page });
      return { handled: true };
    });
    ctx.ui.onAction("overview", () => ({ data: {
      status: status(), bookmark: granted("chat.read") ? read("bookmark", null) : null,
      enabled
    } }));
    ctx.ui.onAction("toggle", () => {
      if (!granted("storage")) return needsStorage;
      ctx.storage.config.set({ enabled: !enabled });
      enabled = !enabled;
      return { toast: enabled ? "已开启标记转换" : "已暂停标记转换" };
    });

    ctx.on("markers.advance", ev => {
      if (ev.sourcePluginId !== ctx.plugin.id || !granted("storage")) return;
      ctx.storage.set("act", read("act", 1) + 1);
      if (granted("ui.register")) ctx.ui.notify("下一幕", status(), { actionPage: page });
    });
    ctx.on("chat.message.saved", () => {
      if (granted("storage")) ctx.storage.set("saved", read("saved", 0) + 1);
    });
    const changeBookmark = ev => {
      const mark = read("bookmark", null);
      const p = ev.payload;
      if (!mark || mark.sessionId !== p.sessionId || mark.messageId !== (p.previousMessageId || p.messageId)) return;
      if (ev.name === "chat.message.deleted") return ctx.storage.remove("bookmark");
      if (p.previousMessageId) ctx.storage.set("bookmark", { sessionId: p.sessionId, messageId: p.messageId });
      if (granted("ui.register")) ctx.ui.notify("书签有更新", "已标记的楼层被编辑了", {
        actionPage: page, sessionId: p.sessionId
      });
    };
    ctx.on("chat.message.edited", changeBookmark);
    ctx.on("chat.message.deleted", changeBookmark);

    // Return only text. Never write to chat history, perform I/O on a network, or emit events from render.
    const replace = (from, to) => p => {
      if (!enabled) return p;
      return { text: p.text.split(from).join(to) };
    };
    ctx.pipeline.register("message.before_send", 80, replace("[[scene]]", "【场景】"));
    ctx.pipeline.register("regex.apply", 80, replace("[[pause]]", "……"));
    ctx.pipeline.register("message.after_receive", 80, replace("[[cut]]", "（转场）"));
    ctx.pipeline.register("message.render", 80, replace("[[star]]", "★"));
  }
};
