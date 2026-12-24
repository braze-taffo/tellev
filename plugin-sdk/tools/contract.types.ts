// Compile with tsc --strict --noEmit --lib ES2021,DOM plugin-sdk/tools/contract.types.ts
import type { HostPanelRoute, TellevPluginContext, TellevWebUiBridge, MessageTextPayload } from "../tellev-plugin-sdk";

const voicePanel: HostPanelRoute = "settings/tts";
// @ts-expect-error A panel route is not a free-form Android navigation path.
const unsupportedPanel: HostPanelRoute = "settings/tts/secret";

export function checkContract(ctx: TellevPluginContext, page: TellevWebUiBridge) {
  ctx.ui.register({id: "button", slot: "chat.header", label: "Hi", action: "invoke_action"});
  ctx.ui.onAction("button", p => ({insertText: p.content?.slice(0, 24)}));
  ctx.pipeline.register("regex.apply", 50, p => ({text: p.placement === "user" ? p.text.trim() : p.text}));
  ctx.pipeline.register("message.render", async p => ({text: p.text.replace("!", "★")}));
  ctx.pipeline.register<MessageTextPayload>("message.before_send", p => p);
  ctx.pipeline.register("message.after_receive", {priority: 80}, p => {
    // @ts-expect-error The host controls message identity.
    p.messageId = "other";
    return {text: p.text};
  });
  ctx.pipeline.register("prompt.tail", p => ({...p, tailPrompt: p.tailPrompt + "end"}));
  ctx.pipeline.register("prompt.worldbook", p => {
    p.injections.push({role: "system", content: "sample"});
    return p;
  });
  const unsubscribe = ctx.on("generation.ended", event => {
    const status: "completed" | "error" | "cancelled" = event.payload.status;
    ctx.log.info(status);
  });
  unsubscribe();
  ctx.on("chat.message.edited", event => { event.payload.previousMessageId?.trim(); });
  ctx.on<{value: number}>("example.changed", event => { event.payload.value.toFixed(1); });
  page.on("ui.notification", event => {
    event.payload.id.trim();
    // @ts-expect-error Broadcasts do not expose private notification text.
    event.payload.body.trim();
  });
  page.plugin.params.sessionId?.trim();
  page.emit("demo.pressed", {slot: "app.overlay"});
  ctx.emit("config.changed", {key: "demo"});
  // @ts-expect-error Use a host-defined slot.
  ctx.ui.register({id: "a", label: "x", slot: "demo.missing"});
  // @ts-expect-error The host requires a handler.
  ctx.pipeline.register("message.render", 3);
  // @ts-expect-error Only the nine declared stages run.
  ctx.pipeline.register("message.unknown", () => ({text: "wrong"}));
  // @ts-expect-error Cannot impersonate a committed write.
  ctx.emit("chat.message.saved", {});
  // @ts-expect-error Same restriction in WebView.
  page.emit("ui.notification", {});
}
