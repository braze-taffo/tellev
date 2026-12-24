module.exports = {
  activate(ctx) {
    function getTotals() {
      return ctx.storage.get("totals") || { messages: 0, chars: 0 };
    }

    ctx.on("chat.message.saved", (event) => {
      if (!ctx.permissions.check("storage")) return;
      const payload = event.payload || {};
      const content = String(payload.content || "");
      const sid = String(event.sessionId || payload.sessionId || "default");

      const totals = getTotals();
      totals.messages += 1;
      totals.chars += content.length;
      ctx.storage.set("totals", totals);

      const sess = ctx.storage.session(sid).get("stats") || { messages: 0, chars: 0 };
      sess.messages += 1;
      sess.chars += content.length;
      ctx.storage.session(sid).set("stats", sess);
    });

    ctx.provide("stats.summary", (params) => {
      const totals = getTotals();
      const sid = params && params.sessionId ? String(params.sessionId) : "";
      const sessionStats = sid ? (ctx.storage.session(sid).get("stats") || { messages: 0, chars: 0 }) : null;
      return {
        totals,
        session: sessionStats
      };
    }, "查询全局与单会话消息统计");

    ctx.ui.onAction("show-stats", (payload) => {
      if (!["storage", "chat.read", "events"].every(p => ctx.permissions.check(p))) {
        return { toast: "统计需要插件存储、事件和聊天读取权限" };
      }
      const totals = getTotals();
      const sid = payload && payload.sessionId ? String(payload.sessionId) : "";
      const sess = sid ? (ctx.storage.session(sid).get("stats") || { messages: 0, chars: 0 }) : null;
      const detail = sess
        ? `本会话 ${sess.messages} 条 / ${sess.chars} 字；全局累计 ${totals.messages} 条 / ${totals.chars} 字`
        : `全局累计 ${totals.messages} 条消息，共 ${totals.chars} 字`;
      return { handled: true, toast: detail };
    });
  }
};
