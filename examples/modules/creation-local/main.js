module.exports = {
  activate(ctx) {
    ctx.provideStream("creation.generate", (params, emit) => {
      const messages = params.messages || [];
      const source = (messages[1]?.content || "").match(/<source>\n([\s\S]+)\n<\/source>/);
      const reply = "【创作离线测试】已由第三方插件接管本轮生成，未调用外部模型。";
      const text = source ? JSON.stringify({
        assistant_message: reply,
        world_name: "创作离线测试",
        lore: [{ title: "测试摘录", keys: ["测试摘录"], content: source[1].slice(0, 80),
          sourceQuote: source[1].slice(0, 80), sourceOffset: 0 }]
      }) : reply;
      emit({ type: "delta", text });
      emit({ type: "done", done: true });
    });
  }
};
