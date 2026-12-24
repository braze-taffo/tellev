// Compile with tsc --strict --noEmit --lib ES2021,DOM plugin-sdk/tools/contract.types.ts
import type { ChatSendReply, PhoneActionReceipt, ContactCommit, HostRequestMap, HostPanelRoute, ChatCommand, ModuleRequestMap, ChatChange, GalleryRequest, WalletRequest, TellevPluginContext, TellevWebUiBridge, MessageTextPayload } from "../tellev-plugin-sdk";

const callPanel: HostPanelRoute = "wechat/video";
const photo: GalleryRequest = { action: "read", id: "r", source: "story", variant: "poster" };
const send: ModuleRequestMap["chat.send"] = {text:"hello"};
const receipt: ChatSendReply = {forward:send.text};
// @ts-expect-error A provider must not confirm and forward the same message.
const duplicate: ChatSendReply = {sent:true, forward:send.text};
const generated: PhoneActionReceipt = {ok:true, sent:1, dropped:1, reasons:["OVER_BALANCE"]};
// @ts-expect-error Rejections use reason codes rather than discarded messages.
const invalidReason: PhoneActionReceipt = {ok:true, reasons:["discarded-content"]};
const gift: WalletRequest = { action: "transfer", chatId: "a", amount: "5.70" };
const chosenTheme: ModuleRequestMap["theme.current"] = {mode:"Dark",accent:"Forest"};
const roster: ModuleRequestMap["character.list"] = {available:[{id:"a"}]};
const excerpt: ModuleRequestMap["chat.history"] = {sessionId:"A",available:["m1","m2"]};
const changeCounter: ModuleRequestMap["variables.set"] = {action:"add",key:"counter",value:"1"};
// @ts-expect-error an atomic increment needs an amount
const missingAmount: ModuleRequestMap["variables.set"] = {action:"add",key:"counter"};
const mediaCheck: ModuleRequestMap["media.connect"] = {action:"novelai.test"};
// @ts-expect-error secrets are never parameters of the media directory
const noHeaders: ModuleRequestMap["media.connect"] = {action:"comfy.lists", headers:{}};
const embedding: ModuleRequestMap["memory.embed"] = {input:"local"};
const candidate: HostRequestMap["host.conversation"] = {action:"message.swipe", sessionId:"s", messageId:"m",
  revision:"v", swipeIndex:0, content:"second", reasoning:"notes"};
// @ts-expect-error A stale candidate must not replace the latest selected alternative.
const noIndex: HostRequestMap["host.conversation"] = {action:"message.swipe", sessionId:"s", messageId:"m", revision:"v", content:"new"};
const memory: HostRequestMap["host.conversation"] = {action:"memory.commit", sessionId:"s", revision:"r",
  records:[{id:"manual", text:"Known", manual:true, sourceIds:[]}]};
// @ts-expect-error Replacing all shared memories needs confirmation.
const clear: HostRequestMap["host.conversation"] = {action:"memory.commit", sessionId:"s", revision:"r",replace:true};
const applyCall: HostRequestMap["host.wechat"] = {action:"call.apply", callToken:"receipt"};
// @ts-expect-error An operation name cannot substitute for a live delegated call receipt.
const forgedCall: HostRequestMap["host.wechat"] = {action:"call.apply", command:{action:"accept"}};
const proposal = [{id:"c", nickname:"C"}];
const merge: ContactCommit = { action:"contacts.merge", revision:"r", contacts:proposal, mode:"APPEND_NEW" };
const inherit: HostRequestMap["host.wechat"] = {action:"contacts.inherit", token:"t", confirmed:true};
// @ts-expect-error Replacing the whole address book requires confirmation.
const wipe: ContactCommit = { action:"contacts.merge", revision:"r", contacts:proposal, mode:"REPLACE_ALL" };
// @ts-expect-error The plugin must use an opaque resource handle to set avatars.
const paths: ContactCommit = {...merge, contacts:[{id:"c", nickname:"C", avatarPath:"abc"}]};
const edit: ChatChange = { action: "editMessage", messageId: "m", content: "hello" };
// @ts-expect-error Deleting media requires explicit confirmation.
const remove: GalleryRequest = { action: "delete", ids: ["a"] };
// @ts-expect-error Monetary amounts are decimal strings.
const payment: WalletRequest = { action: "transfer", chatId: "a", amount: 0.1 };

function pocket(ctx: TellevPluginContext, page: TellevWebUiBridge) {
  ctx.provideStream("chat.engine", async (params, emit, signal, meta) => {
    if (signal.aborted || !meta.sessionId) return;
    if (params.action === "send") {
      emit(params.text);
      emit({type:"done", data:{accepted:true}});
    } else {
      emit({type:"done",data:{started:true, messageId:params.messageId}});
    }
    // @ts-expect-error A terminal preview needs the command receipt.
    emit({type:"done"});
  });
  ctx.provide("social.wechat.sync", ({ messages }) => {
    messages?.forEach(row => ctx.log.info(row.id));
    return { synced: true };
  });
  page.call("host.app", { action: "guide.read", route: "guide/update" }).then(doc => {
    const first: string = doc.pages[0].title;
    const language: string = doc.languageTag;
  });
  ctx.provide("app.tabs", ({ available }) => ({ tabs: available.slice(0, 5) }));
  ctx.provide("chat.text.process", p => ({
  text: p.phase === "greeting" ? p.text + (p.context?.userName ?? "") : p.text,
  variables: {last: p.phase},
}));
const message: ModuleRequestMap["chat.text.process"] = {phase: "edit", text: "x", role: "user"};
// @ts-expect-error This service does not construct prompts.
const wrongPhase: ModuleRequestMap["chat.text.process"] = {...message, phase: "prompt"};
ctx.provide("chat.gesture", p => ({ action: p.gesture === "send.longPress" ? "handled" : "ignore" }));
  ctx.on("social.wechat.call.changed", event => { const pending: boolean = "pending" in event.payload ? event.payload.pending : !!event.payload.pendingId; });
  page.on("audio.tts.changed", event => { const phase: string = event.payload.phase; });
  ctx.call("host.app", { action: "guide.read", route: "guide/onboarding" });
  ctx.call("host.conversation", { action: "attachment.read", messageId: "m", attachmentId: "a" });
  ctx.call("host.wechat", { action: "media.attach", kind: "message", chatId: "c", messageId: "m", handle: "res://id" });
  ctx.call("host.audio", { action: "settings.update", revision: "v", patch: { emotion: 0.6, favoriteVoices: ["V"] } });
  page.ui.openHostRoute("creation/from-character/world/card");
  page.ui.openHostRoute("world/book/w/entry/item");
  page.call("host.gallery", photo);
  page.call("social.wechat.clock", clock, { sessionId: "s", timeoutMs: 6000 });
  page.stream("llm.generate", { prompt: "test" }, {}, { sessionId: "s" });
  page.call("social.wechat.wallet", gift);
  ctx.call("host.conversation", {action: "apply", command: edit});
  ctx.ui.register({id: "album", label: "Album", slot: "app.overlay", type: "widget", action: "open_ui"});
  // @ts-expect-error System-only events cannot be emitted by plugins.
  page.emit("media.library.changed", {source: "phone"});
}

const lastResponse: ChatCommand = { action: "regenerate" };
const clock: ModuleRequestMap["social.wechat.clock"] = { action: "set", millis: 1770037200000, writeStory: false };
const portrait: ModuleRequestMap["social.wechat.avatar"] = { action: "generate", contactId: "c" };
// @ts-expect-error A raw replacement must name the exact original text and swipe.
const partial: ChatChange = { action: "replaceText", content: "?", messageId: "m" };
const batch: ModuleRequestMap["social.wechat.relationship"] = { action: "batch", contactIds: ["a", "b"] };
// @ts-expect-error A single contact ID cannot identify a batch.
const wrongBatch: ModuleRequestMap["social.wechat.relationship"] = { action: "batch", contactId: "a" };
// @ts-expect-error A moment image needs the post it belongs to.
const wrongFrame: ModuleRequestMap["social.wechat.chat"] = { action: "moment.media", imageId: "m" };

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
