module.exports = {
  activate(ctx) {
    function loadState(sessionId) {
      const sid = sessionId || "default";
      return ctx.storage.session(sid).get("social") || {
        contacts: [{ id: "npc-1", name: "林清浅", relation: "好友", persona: "说话简短温柔，常关心你的近况" }],
        messages: [],
        moments: []
      };
    }

    function saveState(sessionId, state) {
      ctx.storage.session(sessionId || "default").set("social", state);
    }

    // 1. 即使独立 WebView 页面已关闭，QuickJS 后台逻辑仍持续接收正文消息事件并推送应用内通知！
    ctx.on("chat.message.saved", async (event) => {
      const payload = event.payload || {};
      const sid = String(event.sessionId || payload.sessionId || "default");
      const content = String(payload.content || "");
      const role = String(payload.role || "");
      if (!content || role === "user" || !ctx.permissions.check("storage")) return;

      const state = loadState(sid);
      const preview = content.replace(/\s+/g, " ").slice(0, 48);
      state.moments.unshift({
        id: "m-" + Date.now(),
        author: state.contacts[0].name,
        text: `刚听闻剧情动向：${preview}`,
        at: Date.now()
      });
      state.moments = state.moments.slice(0, 30);
      saveState(sid, state);

      // 后台推送应用内全局通知横幅（点击可直接回到独立页面）
      if (!ctx.permissions.check("ui.register")) return;
      ctx.ui.notify(
        "轻聊社交 · 新动态",
        `${state.contacts[0].name} 同步了一条剧情动态`,
        { actionPage: "ui/index.html", sessionId: sid }
      );
    });

    // 2. 通过标准 prompt.worldbook 管线向正文贡献社交摘要提示词（若未授予 prompt.modify 权限则优雅跳过，不影响社交独立运行）
    ctx.pipeline.register("prompt.worldbook", 120, (payload) => {
      if (!ctx.permissions.check("storage")) return payload;
      const injections = Array.isArray(payload.injections) ? payload.injections.slice() : [];
      const state = loadState(payload.sessionId || "default");
      const recent = state.messages.slice(-4).map((m) => `${m.sender}: ${m.text}`).join("\n");
      if (recent) {
        injections.push({
          role: "system",
          content: `[轻聊社交插件注入背景]\n最近私聊摘录：\n${recent}`
        });
      }
      return Object.assign({}, payload, { injections });
    });

    // 3. 对外提供状态查询与独立调用模型生成社交回复服务
    ctx.provide("minisocial.state", (params) => {
      const sid = (params && params.sessionId) || "default";
      return loadState(sid);
    }, "读取当前会话的轻聊社交数据");

    ctx.provide("minisocial.reply", async (params) => {
      const sid = (params && params.sessionId) || "default";
      const userMsg = String((params && params.text) || "").trim();
      const state = loadState(sid);
      if (userMsg) {
        state.messages.push({ id: "u-" + Date.now(), sender: "我", text: userMsg, at: Date.now() });
      }

      let charName = state.contacts[0].name;
      try {
        const curChar = await ctx.call("character.current", {});
        if (curChar && curChar.active && curChar.name) {
          charName = curChar.name;
        }
      } catch (_) {}

      const llmResp = await ctx.call("llm.generate", {
        system: `你是 ${charName}，正在通过手机私聊与用户交流，请回复一条简短自然的消息。`,
        prompt: userMsg || "打个招呼",
        maxTokens: 256
      }, { sessionId: sid });

      const replyText = (llmResp && llmResp.text) || "收到啦，稍后联系你。";
      const botMsg = { id: "b-" + Date.now(), sender: charName, text: replyText, at: Date.now() };
      state.messages.push(botMsg);
      saveState(sid, state);
      return { reply: botMsg, state };
    }, "通过中枢 llm.generate 生成轻聊私聊回复");

    ctx.ui.onAction("send-chat", async (payload) => {
      const res = await ctx.call("minisocial.reply", payload || {});
      return { handled: true, data: res };
    });
  }
};
