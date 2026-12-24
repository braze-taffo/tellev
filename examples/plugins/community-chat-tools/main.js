module.exports = {
  activate(ctx) {
    ctx.provide("chattools.formatAction", (params) => {
      const action = String((params && params.text) || "微微颔首");
      return { formatted: `*${action}*` };
    }, "将动作文本包装为斜体旁白格式");

    ctx.ui.onAction("insert-stage-cue", () => {
      if (!ctx.permissions.check("storage")) return { insertText: "*环顾四周，放轻声音说道：* " };
      const n = Number(ctx.storage.get("usedCount") || 0) + 1;
      ctx.storage.set("usedCount", n);
      return {
        handled: true,
        insertText: "*环顾四周，放轻声音说道：* ",
        toast: `已插入旁白模板（累计使用 ${n} 次）`
      };
    });

    ctx.ui.onAction("count-message-chars", (payload) => {
      if (!ctx.permissions.check("chat.read")) {
        return { handled: true, toast: "请先为聊天输入工具箱允许读取聊天记录" };
      }
      const content = String((payload && payload.content) || "");
      const chars = content.length;
      const lines = content ? content.split(/\r?\n/).filter(Boolean).length : 0;
      return {
        handled: true,
        toast: `本楼共 ${chars} 字，${lines} 个非空段落`
      };
    });
  }
};
