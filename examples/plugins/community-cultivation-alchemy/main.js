module.exports = {
  activate(ctx) {
    ctx.on("cultivation.onBreakthrough", (event) => {
      const logs = ctx.storage.get("logs") || [];
      logs.unshift(`突破至 ${event.payload.realm}（总修为 ${event.payload.exp}）`);
      ctx.storage.set("logs", logs.slice(0, 20));
      ctx.ui.notify("境界突破！", `恭喜道友晋升至 ${event.payload.realm}`);
    });

    ctx.provide("alchemy.refineAndConsume", async (params) => {
      const power = Number((params && params.power) || 60);
      const res = await ctx.call("cultivation.addExperience", { amount: power });
      return {
        pillName: power >= 100 ? "筑基灵丹" : "聚气丹",
        power,
        cultivation: res,
        logs: ctx.storage.get("logs") || []
      };
    }, "炼制并服下丹药，调用 cultivation.addExperience 增长修为");
  }
};
