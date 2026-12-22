module.exports = {
  activate(ctx) {
    ctx.on("chat.message.saved", (event) => {
      const count = Number(ctx.storage.get("seen") || 0) + 1;
      ctx.storage.set("seen", count);
    });

    ctx.ui.onAction("basic-btn", () => {
      const count = Number(ctx.storage.get("seen") || 0);
      return {
        handled: true,
        insertText: "[示例动作] ",
        toast: `已记录 ${count} 条消息`
      };
    });
  }
};
