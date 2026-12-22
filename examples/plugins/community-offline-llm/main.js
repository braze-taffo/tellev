module.exports = {
  activate(ctx) {
    function buildOfflineReply(params) {
      const msgs = Array.isArray(params.messages) ? params.messages : [];
      const sysMsg = msgs.find((m) => m.role === "system");
      const lastUser = [...msgs].reverse().find((m) => m.role === "user");
      const userText = (lastUser && lastUser.content) || params.prompt || "(空输入)";
      const promptTag = sysMsg && sysMsg.content && sysMsg.content.includes("[DRAMATIC-ENGINE]")
        ? "（已收到第三方剧场提示词引擎改写后的系统提示词）"
        : "";
      const tailHint = params.tailPrompt ? `\n[收到尾提示词: ${String(params.tailPrompt).slice(0, 40)}]` : "";
      return [
        "【离线测试模型输出 — 非真实大模型回复】",
        promptTag,
        `已接收消息条数：${msgs.length}。`,
        `针对你的输入「${String(userText).slice(0, 80)}」，这是由第三方 JS 插件 community.offline-llm 通过 Tellev 插件中枢流式生成的确定性测试响应。`,
        tailHint
      ].filter(Boolean).join("\n");
    }

    ctx.provide("llm.models", () => ({
      models: [
        { id: "offline-test-v1", displayName: "离线测试模型 v1（非真实 AI）" }
      ]
    }), "返回离线测试模型列表");

    ctx.provide("llm.generate", (params) => {
      const text = buildOfflineReply(params || {});
      return {
        providerId: ctx.plugin.id,
        model: "offline-test-v1",
        offlineTest: true,
        text
      };
    }, "离线测试非流式生成");

    ctx.provideStream("llm.generate", (params, emit, signal) => {
      const fullText = buildOfflineReply(params || {});
      emit({ type: "reasoning", text: "[离线测试思考] 正在验证流式传输与取消信号..." });
      const chunkSize = 12;
      for (let i = 0; i < fullText.length; i += chunkSize) {
        if (signal.aborted) {
          ctx.log.info("离线测试模型流式输出已被上游取消");
          return;
        }
        emit({ type: "delta", text: fullText.slice(i, i + chunkSize) });
      }
      emit({ type: "done", done: true });
    }, "离线测试流式生成（支持取消）");

    ctx.log.info("离线测试模型插件已激活");
  }
};
