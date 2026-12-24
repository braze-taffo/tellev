module.exports = {
  activate(ctx) {
    ctx.provide("affection.getScore", (params) => {
      const sid = (params && params.sessionId) || "default";
      return { score: Number(ctx.storage.session(sid).get("score") || 0) };
    }, "查询当前会话好感度");

    ctx.provide("affection.addScore", async (params) => {
      const sid = (params && params.sessionId) || "default";
      const delta = Number((params && params.delta) || 1);
      const prev = Number(ctx.storage.session(sid).get("score") || 0);
      const next = prev + delta;
      ctx.storage.session(sid).set("score", next);
      if (Math.floor(next / 100) > Math.floor(prev / 100)) {
        await ctx.emit("affection.onLevelUp", { sessionId: sid, score: next });
      }
      return { score: next };
    }, "增加好感度并在跨级时发布事件");
  }
};
