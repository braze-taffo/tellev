const REALMS = [
  { name: "炼气期", minExp: 0 },
  { name: "筑基期", minExp: 100 },
  { name: "金丹期", minExp: 300 },
  { name: "元婴期", minExp: 700 },
  { name: "化神期", minExp: 1500 }
];

module.exports = {
  activate(ctx) {
    function currentState() {
      return ctx.storage.get("cultivation") || { exp: 0, realmIndex: 0 };
    }

    ctx.provide("cultivation.getRealm", () => {
      const s = currentState();
      const realm = REALMS[s.realmIndex] || REALMS[0];
      const next = REALMS[s.realmIndex + 1] || null;
      return { realm: realm.name, exp: s.exp, nextRealm: next ? next.name : "大圆满", nextNeed: next ? next.minExp : s.exp };
    }, "查询当前修仙境界与灵力值");

    ctx.provide("cultivation.addExperience", async (params) => {
      const amount = Math.max(0, Number((params && params.amount) || 0));
      const s = currentState();
      s.exp += amount;
      let broke = false;
      while (s.realmIndex + 1 < REALMS.length && s.exp >= REALMS[s.realmIndex + 1].minExp) {
        s.realmIndex += 1;
        broke = true;
      }
      ctx.storage.set("cultivation", s);
      const realmName = REALMS[s.realmIndex].name;
      if (broke) {
        await ctx.emit("cultivation.onBreakthrough", { realm: realmName, exp: s.exp });
      }
      return { realm: realmName, exp: s.exp, breakthrough: broke };
    }, "增加修为并在满足条件时自动触发突破事件");

    ctx.provide("cultivation.breakthrough", async () => {
      const s = currentState();
      const next = REALMS[s.realmIndex + 1];
      if (!next) return { ok: false, reason: "已达最高境界" };
      if (s.exp < next.minExp) return { ok: false, reason: `灵力不足，尚需 ${next.minExp - s.exp}` };
      s.realmIndex += 1;
      ctx.storage.set("cultivation", s);
      await ctx.emit("cultivation.onBreakthrough", { realm: next.name, exp: s.exp });
      return { ok: true, realm: next.name, exp: s.exp };
    }, "主动尝试境界突破");
  }
};
