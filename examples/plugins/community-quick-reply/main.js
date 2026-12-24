module.exports = {
  activate(ctx) {
    const DEFAULT_CONFIG = {
      enabled: true,
      root: [
        {
          id: "cqr-continue",
          name: "推进剧情",
          folder: false,
          promptInput: false,
          fixedContent: "（第 {{turn}} 幕 · 请继续细致描写接下来的对话与神态变化）"
        },
        {
          id: "cqr-whisper",
          name: "低声耳语",
          folder: false,
          promptInput: true,
          fixedContent: "凑近对方耳边轻声说道：「%input%」"
        },
        {
          id: "cqr-actions",
          name: "剧场指令",
          folder: true,
          children: [
            {
              id: "cqr-scene",
              name: "切换场景",
              folder: false,
              promptInput: true,
              fixedContent: "【场景切换：%input% · 第 {{turn}} 幕】"
            },
            {
              id: "cqr-inner",
              name: "心理活动",
              folder: false,
              promptInput: false,
              fixedContent: "（请补充角色此刻内心的真实想法，避免直接说出口）"
            }
          ]
        }
      ]
    };

    function loadConfig() {
      const saved = ctx.storage.get("config");
      if (saved && Array.isArray(saved.root)) return saved;
      return DEFAULT_CONFIG;
    }

    function findNode(nodes, targetId) {
      if (!Array.isArray(nodes)) return null;
      for (const n of nodes) {
        if (n.id === targetId) return n;
        if (n.folder && Array.isArray(n.children)) {
          const hit = findNode(n.children, targetId);
          if (hit) return hit;
        }
      }
      return null;
    }

    ctx.provide("quickreply.list", () => {
      const cfg = loadConfig();
      return {
        provider: "community.quick-reply",
        enabled: cfg.enabled !== false,
        editable: true,
        count: cfg.root.length,
        root: cfg.root,
        items: cfg.root.map((n) => ({
          id: n.id,
          name: n.name,
          label: n.name,
          content: n.fixedContent || "",
          fixedContent: n.fixedContent || "",
          folder: Boolean(n.folder),
          promptInput: Boolean(n.promptInput)
        }))
      };
    }, "列出第三方动态快捷回复菜单树");

    ctx.provide("quickreply.save", async (params) => {
      const current = loadConfig();
      const next = {
        enabled: typeof params.enabled === "boolean" ? params.enabled : current.enabled,
        root: Array.isArray(params.root) ? params.root : current.root
      };
      ctx.storage.set("config", next);
      await ctx.emit("config.changed", { domain: "quickreply", provider: "community.quick-reply" });
      return { saved: true, count: next.root.length };
    }, "保存第三方快捷回复配置");

    ctx.provide("quickreply.execute", (params) => {
      const sid = String((params && params.sessionId) || "default");
      const turn = Number(ctx.storage.session(sid).get("turn") || 0) + 1;
      ctx.storage.session(sid).set("turn", turn);

      const cfg = loadConfig();
      const nodeId = (params && (params.nodeId || params.id)) || "";
      const node = nodeId ? findNode(cfg.root, nodeId) : null;
      let template = String(
        (params && (params.text || params.fixedContent)) ||
        (node && node.fixedContent) ||
        ""
      );
      const userInput = params && typeof params.userInput === "string" ? params.userInput : null;
      if (userInput !== null) {
        if (template.indexOf("%input%") >= 0) {
          template = template.split("%input%").join(userInput);
        } else if (template) {
          template = template + "\n" + userInput;
        } else {
          template = userInput;
        }
      }
      const expanded = template.split("{{turn}}").join(String(turn));
      return {
        handled: expanded.length > 0,
        inserted: expanded.length > 0,
        insertText: expanded,
        provider: "community.quick-reply",
        turn
      };
    }, "执行第三方快捷回复并展开会话轮次变量");
  }
};
