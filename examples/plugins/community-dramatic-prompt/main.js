module.exports = {
  activate(ctx) {
    ctx.provide("prompt.build", (params) => {
      const character = params.character || {};
      const persona = params.persona || { name: "旅人" };
      const history = Array.isArray(params.messages) ? params.messages : [];
      const userInput = params.userInput || "";

      const systemPrompt = [
        "[DRAMATIC-ENGINE] 你正在参与由第三方提示词引擎 community.dramatic-prompt 编排的沉浸式舞台演出。",
        `角色：${character.name || "未知角色"}`,
        character.description ? `人设：${character.description}` : "",
        character.scenario ? `场景：${character.scenario}` : "",
        `对话者：${persona.name || "User"}`,
        "输出要求：以紧凑的剧本感描写环境光影、神态与台词。"
      ].filter(Boolean).join("\n");

      const messages = [
        { role: "system", content: systemPrompt },
        ...history.slice(-16).map((m) => ({
          role: m.role === "character" ? "assistant" : (m.role || "user"),
          name: m.name || undefined,
          content: String(m.content || "")
        }))
      ];

      if (userInput) {
        messages.push({ role: "user", name: persona.name || "User", content: String(userInput) });
      }

      const count = Number(ctx.storage.get("buildCount") || 0) + 1;
      ctx.storage.set("buildCount", count);

      return {
        messages,
        stop: [],
        tailPrompt: "[剧场提示词引擎尾注：保持角色口吻一致]"
      };
    }, "第三方剧场风格提示词引擎");

    ctx.log.info("剧场风格提示词引擎已就绪");
  }
};
