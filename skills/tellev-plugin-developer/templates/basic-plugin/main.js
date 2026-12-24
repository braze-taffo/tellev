module.exports = {
  activate(ctx) {
    ctx.on("chat.message.saved", (event) => {
      if (!ctx.permissions.check("storage")) return;
      const count = Number(ctx.storage.get("seen") || 0) + 1;
      ctx.storage.set("seen", count);
    });

    ctx.ui.onAction("basic-btn", () => {
      if (!ctx.permissions.check("storage") || !ctx.permissions.check("chat.read") || !ctx.permissions.check("events")) {
        return { insertText: "[示例动作] ", toast: "统计需要插件存储、事件和聊天读取权限" };
      }
      const count = Number(ctx.storage.get("seen") || 0);
      return {
        handled: true,
        insertText: "[示例动作] ",
        toast: `已记录 ${count} 条消息`
      };
    });
  }
};
