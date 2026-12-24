/**
 * Tellev Plugin SDK Type Definitions (Host Protocol v1, plugin architecture round 8)
 * 官方插件与第三方插件完全使用同一套公开接口与公共数据类型契约。
 */

export type PluginPermission =
  | "character.read"
  | "chat.read"
  | "chat.write"
  | "prompt.modify"
  | "llm.invoke"
  | "network"
  | "files"
  | "media"
  | "clipboard"
  | "microphone"
  | "storage"
  | "events"
  | "service.call"
  | "ui.register"
  | "settings.read"
  | "settings.write"
  | "character.write"
  | "worldbook.read"
  | "worldbook.write"
  | "preset.read"
  | "preset.write"
  | "creation.read"
  | "creation.write"
  | "wechat.read"
  | "wechat.write"
  | "settings.manage"
  | "provider.manage"
  | "media.manage"
  | "persona.manage"
  | "secrets.manage"
  | "backup.manage"
  | "compat.invoke"
  | "service.replace";

// ───────────────────── 公共标准数据类型 ─────────────────────

/** 由宿主检查调用链和用户授权。只能调用，不能接管。 */
export type GuideRoute = "guide/update" | "guide/onboarding";
export type LaunchItem = GuideRoute | "notice/preset" | "notice/community" | "welcome";
export type HostRoute = GuideRoute | "chat" | "characters" | "world" | "extensions" | "plugins" | "settings"
  | "wechat" | "recovery" | "characters/create" | "characters/list" | "world/list" | "creation/home"
  | "creation/editor" | "settings/providers" | "settings/imagegen" | "settings/tts"
  | "wechat/wallet" | "wechat/media" | "chat/picker/layout"
  | `characters/detail/${string}` | `world/book/${string}` | `world/book/${string}/entry/${string}`
  | `creation/edit/character/${string}` | `creation/edit/world/${string}` | `creation/from-character/world/${string}`;
export type AppRequest = { action: "startup" | "update.check" }
  | { action: "guide.read"; route: LaunchItem }
  | { action: "update.present"; offerId: string };
export interface GuideDocument {
  version: string;
  languageTag: string;
  route: LaunchItem;
  pages: Array<{ title: string; summary: string; where: string[]; steps: string[] }>;
}
export type UpdateOffer = { available: false } | {
  available: true; offerId: string; version: string; tagName: string; releaseNotes: string;
  apkSize: number; publishedAt: string;
};
export type AttachmentInput = { handle: string; name?: string; mimeType?: string; id?: string };
export type ImageRef = { id: string; name: string; mimeType: string; handle?: string };
export type HostPanelRoute = "settings" | "settings/providers" | "settings/imagegen" | "settings/tts" | "settings/logs"
  | "creation/home" | "wechat" | "wechat/wallet" | "wechat/media" | "wechat/video";
export type HostBytes = { text: string; base64?: never } | { base64: string; text?: never };
export type GalleryRequest = { source?: "story" | "phone" | "avatars" | "all"; sessionId?: string } & (
  | { action: "list"; offset?: number; limit?: number }
  | { action: "read"; id: string; variant?: "media" | "original" | "poster" }
  | { action: "delete"; ids: string[]; confirmed: true }
);
export type ExtensionScope = { scope?: "global" } | { scope: "character"; id: string }
  | { scope: "preset"; id: string; category?: string };
export type ExtensionRequest =
  | { action: "list" | "settings.read" | "diagnostics.read" }
  | { action: "load" | "unload"; id: string }
  | { action: "logs.clear" | "diagnostics.clear"; id?: string; confirmed: true }
  | { action: "settings.update"; patch: { EjsTemplate?: object; tavern_helper?: object }; revision: string }
  | (ExtensionScope & (
      | { action: "regex.list" }
      | { action: "regex.import"; scripts: object | object[]; revision: string }
      | { action: "regex.toggle"; scriptId: string; revision: string }
      | { action: "regex.delete"; scriptId: string; revision: string; confirmed: true }
    ));
export type SpeechInput = {
  voice: string; text: string; cfgValue?: number; inferenceTimesteps?: number; emotion?: number;
};
export type AudioRequest = { action: "recognize" | "voices" | "connect" | "cache.clear" | "state" | "stop" }
  | ({ action: "synthesize" | "play" | "prefetch" | "cached" } & SpeechInput)
  | { action: "settings.read" }
  | { action: "settings.update"; revision: string; patch: {
      enabled?: boolean; provider?: "local" | "voxcpm2"; endpoint?: string; previewVoice?: string;
      previewText?: string; favoriteVoices?: string[]; emotion?: number; cfgValue?: number; inferenceTimesteps?: number;
    } };
export type ChatChange =
  | { action: "selectCharacter"; characterId: string }
  | { action: "deselectCharacter" | "createSession" }
  | { action: "switchSession"; sessionId: string }
  | { action: "renameSession"; sessionId: string; title: string }
  | { action: "deleteSessions"; sessionIds: string[]; confirm: true }
  | { action: "swipeMessage"; messageId: string; direction: 1 | -1 }
  | { action: "editMessage"; messageId: string; content: string }
  | { action: "replaceText"; messageId: string; swipeIndex: number; previousContent: string; content: string }
  | { action: "deleteMessage"; messageId: string; confirm: true }
  | { action: "selectPreset"; presetId: string }
  | { action: "selectPersona"; personaId: string };
export type ChatCommand = ChatChange | { action: "status" | "stop" } |
  { action: "regenerate"; messageId?: string } |
  { action: "send"; text: string; editMessageId?: string; role?: "user" | "system"; attachments?: Array<{
    handle: string; name?: string; mimeType?: string;
  }> };
export type ChatEngineStreamRequest = Extract<ChatCommand, { action: "send" | "regenerate" }>;
export type ChatEngineStreamChunk = string
  | { type: "delta" | "reasoning"; text: string }
  | { type: "error"; error: string }
  | { type: "done"; data: { accepted: boolean } | { started: boolean; messageId?: string } };
export type CallRequest = { sessionId?: string } & (
  | { action: "read" | "cancelDial" }
  | { action: "start"; chatId: string; openingText?: string; autoReply?: boolean }
  | { action: "accept"; pendingId: string; autoReply?: boolean }
  | { action: "decline"; pendingId: string }
  | ({ callId: string } & (
      | { action: "hangup" | "minimize" | "expand" | "screenshot" | "alternate" | "generate" | "stop" }
      | { action: "message"; text: string }
      | { action: "act"; actId: string; text: string }
      | { action: "mute"; muted: boolean }
      | { action: "cover"; covered: boolean }
      | { action: "camera"; rear: boolean; target?: string }
      | { action: "prop"; propId: string; count?: number }
    ))
);
export type WalletRequest = { sessionId?: string; revision?: string } & (
  | { action: "read" | "initialize" }
  | { action: "edit"; field: "balance" | "debt" | "assets"; amount: string }
  | { action: "redpacket" | "transfer"; chatId: string; amount: string; note?: string; target?: string; count?: number }
  | { action: "claim"; chatId: string; messageId: string }
  | { action: "answer"; chatId: string; messageId: string; accept: boolean }
);
export type ContactGenerationMode = "APPEND_NEW" | "REPLACE_ALL";
export type ContactProposal = { id: string; nickname: string; remark?: string; relation?: string; persona?: string;
  avatarPath?: never; avatarOriginalPath?: never; callBackgroundPath?: never; [key: string]: unknown };
export type ContactCommit = { action: "contacts.merge"; sessionId?: string; revision: string;
  contacts: ContactProposal[] } & (
    | { mode: "APPEND_NEW" }
    | { mode: "REPLACE_ALL"; confirmed: true }
  );
export interface ContactOffer { count: number; token?: string }
export interface ContactResult { ok: true; count: number; applied: number; revision: string }

export type MediaListName = "checkpoints" | "samplers" | "schedulers" | "loras" | "upscaleModels";
export type MediaConnectionLists = Partial<Record<MediaListName, string[]>> & {
  checkpointLabels?: Record<string, string>;
  failed?: MediaListName[];
};
export type MediaConnectionStatus = {available: boolean; message?: string};

export type ChoiceId = { id: string; category?: "OpenAi" | "TextGen" | "Kobold" | "NovelAi" };
export interface LibraryChoices { available?: ChoiceId[] }
export interface ThemeChoice {
  mode?: "Light" | "Dark" | "System";
  accent?: "Warm" | "Classic" | "Mono" | "Sakura" | "Forest" | "Ocean" | "Lavender" | "Amber" | "Midnight";
}

/** A storage-time transformation. An absent update preserves all existing variables. */
export interface ChatTextRequest {
  phase: "greeting" | "input" | "reply" | "edit";
  role: "user" | "assistant" | "character" | "system" | "tool";
  text: string;
  sessionId?: string;
  depth?: number;
  expandMacros?: boolean;
  includeNormal?: boolean;
  isEdit?: boolean;
  context?: Record<string, unknown> & {
    userName?: string; characterName?: string; localVariables?: Record<string, unknown>;
  };
  characterData?: Record<string, unknown>;
  presetData?: Record<string, unknown>;
  globalRegexScripts?: unknown[];
  worldEntries?: Array<{ id: string; content: string; bookId?: string | null; bookName?: string | null;
    title: string; comment: string }>;
  messages?: Array<{ id: number; isUser: boolean; isSystem: boolean; name?: string | null; content: string }>;
}
export interface ChatTextResult { text: string; variables?: Record<string, unknown>; unset?: string[] }

/** chat.send providers deliver or reject directly, or request one relay to the consumer's chat.engine. */
export type ChatSendReply = { sent: boolean; forward?: never } | { forward: string; sent?: never };

/** A mutating phone command refreshes the shared document after the acknowledgement. */
export type PhoneActionReceipt = ({ ok: true } | { accepted: true }) & {
  sessionId?: string;
  incomingCall?: boolean;
  sent?: number;
  dropped?: number;
  reasons?: ("NOT_ME" | "BAD_AMOUNT" | "NO_WALLET" | "OVER_BALANCE")[];
  succeeded?: number;
  failed?: number;
  addedPosts?: number;
  addedComments?: number;
  addedLikes?: number;
  unrouted?: number;
  skipped?: { kind: "POST" | "LIKE" | "COMMENT"; name: string; post?: string }[];
};

export interface ModuleRequestMap {
  "app.tabs": { available: string[] };
  "app.startup": { currentVersion: string };
  "app.update.check": { currentVersion: string; automatic: boolean };
  "theme.current": ThemeChoice;
  "character.list": LibraryChoices;
  "worldbook.list": LibraryChoices;
  "preset.list": LibraryChoices;
  "character.current": { characterId?: string; sessionId?: string };
  "chat.session.current": { sessionId?: string; characterId?: string };
  "chat.history": { sessionId?: string; offset?: number; limit?: number; available?: string[] };
  "variables.get": { action?: "get"; key: string } | { action: "list" };
  "variables.set": { action?: "set" | "add"; key: string; value: string } | { action: "delete"; key: string };
  "media.connect": { action: "comfy.lists" | "novelai.test" };
  "memory.embed": { input: string };
  "memory.retrieve": { sessionId?: string; query: string; recentMessageIds?: string[] };
  "memory.record": { sessionId?: string; flushIdle?: boolean; rebuild?: boolean; force?: boolean };
  "memory.status": { sessionId?: string };
  "memory.manage": { sessionId: string } & (
    | { action:"initialize"; mode: MemoryMode }
    | { action:"rebuild" | "retry" | "resume" | "rebuild_vectors" }
    | { action:"correct"; recordId: string; text?: string | null }
    | { action:"add"; text: string; subject?: string }
    | { action:"clear"; confirm: true }
  );
  "llm.models": { action?: "test" | "list"; providerType?: string };
  "prompt.build": PromptInput;
  "chat.send": { text: string };
  "chat.engine": ChatCommand;
  "chat.text.process": ChatTextRequest;
  "chat.gesture": { gesture: "send.longPress"; sessionId: string; messageId: string };
  "chat.card.layout": { widthDp: number; availableHeightDp: number; viewportDependent: boolean };
  "social.wechat.story": { sessionId: string; imageRules: boolean };
  "social.wechat.clock": { sessionId?: string } & (
    | { action: "read" | "infer" }
    | { action: "set"; millis: number; targetVersion?: string; writeStory?: boolean }
  );
  "social.wechat.avatar": { sessionId?: string } & (
    | { action: "ready" }
    | { action: "prompts"; contactIds: string[]; poses?: Record<string, string> }
    | { action: "generate"; contactId: string; prompt?: string }
  );
  "social.wechat.wallet": WalletRequest;
  "social.wechat.call": CallRequest;
  "social.wechat.proxy": { action: "send"; sessionId?: string; chatId: string; instruction: string };
  "social.wechat.status": { action?: "read" | "reconcile"; sessionId?: string };
  "social.wechat.sync": { sessionId?: string; readChatId?: string; messages?: Array<{
    id: string; role: string; name: string; content: string; createdAtMillis: number;
  }> };
  "social.wechat.relationship": { sessionId?: string } & (
    | { action: "read" }
    | { action: "clear" | "preview"; contactId: string }
    | { action: "analyze"; contactId: string; trigger?: "auto" | "manual" }
    | { action: "batch"; contactIds: string[] }
  );
  "social.wechat.chat": { sessionId?: string } & (
    | { action: "reply" | "stop"; chatId: string }
    | { action: "regenerate"; chatId: string; staleIds: string[] }
    | { action: "moments.refresh" | "interactions" }
    | { action: "contacts.generate"; mode?: ContactGenerationMode }
    | { action: "message.media"; chatId: string; messageId: string }
    | { action: "moment.media"; postId: string; imageId: string }
  );
  "audio.tts": { action: "voices" } | ({ action: "synthesize" } & SpeechInput);
  "media.library": GalleryRequest;
  "extensions.manage": ExtensionRequest;
}
export type AppTab = string | { route: string; label?: string } | { page: string; label: string };

export type HostRequestMap = {
  "host.app": AppRequest;
  "host.panel": { route: HostPanelRoute; chatId?: string };
  "host.gallery": GalleryRequest;
  "host.extensions": ExtensionRequest;
  "host.settings": { action:
    "appearance.read" | "appearance.write" | "app.read" | "app.update" |
    "provider.list" | "provider.create" | "provider.update" | "provider.delete" | "provider.select" |
    "provider.test" | "provider.models" | "preset.list" | "preset.select" | "preset.update" |
    "persona.list" | "persona.create" | "persona.update" | "persona.delete" | "media.read" | "media.update" |
    "media.profile.read" | "media.profile.create" | "media.profile.duplicate" | "media.profile.rename" |
    "media.profile.update" | "media.profile.delete" | "media.profile.select" | "media.profile.connect" |
    "picker.read" | "picker.update" | "logs.read" | "logs.clear"
  } & Record<string, unknown>;
  "host.library": { action: `${"character" | "worldbook" | "preset"}.${"list" | "read" | "create" | "import" | "export" | "update" | "delete"}` } & Record<string, unknown>;
  "host.creation": { action: "list" | "read" | "create" | "update" | "delete" | "source.read" | "source.write" |
    "cover.read" | "cover.write" | "fromCharacter" | "fromWorldBook" | "publish" } & Record<string, unknown>;
  "host.conversation": { action: "apply"; command: ChatChange } |
    { action: "message.swipe"; sessionId: string; revision: string; messageId: string; swipeIndex: number;
      content: string; reasoning?: string; finishReason?: string } |
    { action: "memory.select"; sessionId: string; revision: string; mode: MemoryMode; confirm: true } |
    { action: "memory.read"; sessionId: string; offset?: number; limit?: number; includeVectors?: boolean } |
    MemoryCommit | { action: "list" | "current" | "history" | "attachment.read" | "message.edit" | "message.append" |
    "message.delete" | "variable.get" | "variable.set" | "variable.delete" | "rename" } & Record<string, unknown>;
  "host.wechat": ContactCommit |
    { action: "api.test" | "api.models"; id: string; revision?: string } |
    { action: "call.apply"; sessionId?: string; callToken: string; autoReply?: boolean } |
    { action: "contacts.previous"; sessionId?: string } |
    { action: "contacts.inherit"; sessionId?: string; token: string; confirmed: true } |
    { action: "contacts.generate"; sessionId?: string; mode?: ContactGenerationMode } |
    { action: "background.clear"; sessionId?: string; contactId: string; revision: string } |
    { action: "read" | "update" | "settings.read" | "settings.update" | "sync" | "reply" |
    "moments.refresh" | "message.media" | "moment.media" | "avatar.set" | "media.read" |
    "avatar.save" | "background.set" | "call.frame" | "media.attach" | "api.list" | "api.upsert" | "api.remove" | "api.select" |
    "preset.read" | "preset.select" | "preset.toggle" | "archive" | "reconcile" } & Record<string, unknown>;
  "host.files": { action: "open" } | ({ action: "save"; name: string } & HostBytes);
  "host.audio": AudioRequest;
  "host.clipboard": { action: "read" } | { action: "write"; text: string };
  "host.resources": ({ action: "create"; mime: string } & HostBytes) |
    { action: "read"; handle: string; offset?: number; limit?: number } |
    { action: "grant"; handle: string; pluginId: string } | { action: "release"; handle: string };
  "host.network": { url: string; method?: "GET" | "HEAD" | "POST" | "PUT" | "PATCH" | "DELETE";
    headers?: Record<string,string>; mime?: string; format?: "text" | "base64"; text?: string; base64?: string };
  "host.compat": { action: "st.script"; script: string } | { action: "mvu.initialize"; source: string } |
    { action: "ejs.evaluate"; request: Record<string,unknown> };
};
/** Runtime availability and user selection are discoverable with services.list(). */
export type StandardService = HostCapability
  | "app.tabs" | "app.startup" | "app.guide.ui" | "app.update.check" | "character.ui" | "worldbook.ui" | "extensions.ui"
  | "extensions.manage" | "chat.picker.ui" | "chat.text.process" | "chat.gesture" | "chat.card.layout"
  | "media.library.ui" | "settings.logs.ui" | "social.wechat.story" | "social.wechat.wallet"
  | "social.wechat.clock" | "social.wechat.avatar"
  | "social.wechat.relationship" | "social.wechat.call" | "social.wechat.banner.ui" | "social.wechat.incoming.ui"
  | "social.wechat.proxy" | "social.wechat.chat" | "media.library" | "audio.tts"
  | "social.wechat.ui" | "settings.ui" | "settings.read" | "settings.write"
  | "creation.ui" | "creation.generate" | "compat.st" | "compat.tavern-helper"
  | "compat.mvu" | "compat.ejs" | "app.home" | "chat.ui"
  | "chat.engine" | "chat.history" | "chat.session.current" | "chat.send"
  | "character.current" | "character.list" | "prompt.build" | "llm.generate"
  | "llm.models" | "image.generate" | "media.generate" | "media.connect" | "memory.embed" | "memory.retrieve"
  | "memory.record" | "memory.status" | "memory.manage" | "quickreply.list"
  | "quickreply.save" | "quickreply.execute" | "social.wechat.status" | "social.wechat.sync"
  | "worldbook.list" | "preset.list" | "theme.current" | "variables.get"
  | "variables.set";
export type HostCapability = keyof HostRequestMap;

export interface Character {
  active?: boolean;
  id: string;
  name: string;
  description: string;
  personality?: string;
  scenario?: string;
  firstMessage?: string;
}

export interface Persona {
  id: string;
  name: string;
  description: string;
}

export interface Session {
  active?: boolean;
  id: string;
  characterId?: string | null;
  title: string;
  messageCount: number;
}

export interface Message {
  id: string;
  role: "system" | "user" | "assistant" | "tool";
  name?: string;
  content: string;
  createdAtMillis?: number;
  attachments?: ImageRef[];
}

export interface WorldBook {
  id: string;
  name: string;
  entryCount: number;
}

export interface PromptInput {
  characterId?: string;
  character?: Record<string, unknown>;
  characterData?: Record<string, unknown>;
  persona?: Record<string, unknown>;
  supportingCharacters?: Record<string, unknown>[];
  messages?: Array<{ role: string; content: string; id?: string; name?: string; attachments?: (ImageRef | AttachmentInput)[] }>;
  attachments?: (ImageRef | AttachmentInput)[];
  macroMessages?: PromptInput["messages"];
  inputAlreadyInHistory?: boolean;
  userInput?: string;
  quietPrompt?: string;
  sessionId?: string;
  consumer?: string;
  providerType?: string;
  metadata?: Record<string, unknown>;
  continuousChatHistory?: boolean;
  worldBookCount?: number;
  worldBooks?: Array<{ id: string; name: string; entries: Record<string, unknown>[]; [key: string]: unknown }>;
  worldBookIds?: string[];
  includeWorldBooks?: boolean;
  preset?: Record<string, unknown>;
  presetId?: string;
  presetData?: Record<string, unknown>;
  globalRegexScripts?: Record<string, unknown>[];
}

export interface Prompt {
  messages: Array<{ role: "system" | "user" | "assistant" | "tool"; content: string; name?: string; attachments?: ImageRef[] }>;
  stop?: string[];
  tailPrompt?: string;
  maxTokens?: number;
  diagnostics?: { activatedWorldEntryIds?: string[]; estimatedTokenCount?: number; warnings?: string[] };
}

export interface GenerationRequest {
  messages?: Array<{ role: string; content: string; name?: string; attachments?: AttachmentInput[] }>;
  attachments?: AttachmentInput[];
  prompt?: string;
  system?: string;
  model?: string;
  providerType?: string;
  temperature?: number | null;
  maxTokens?: number;
  stop?: string[];
  tailPrompt?: string;
  preset?: Record<string, unknown>;
  stream?: boolean;
  tools?: unknown;
  tool_choice?: unknown;
}

export interface GenerationResult {
  providerId?: string;
  model?: string;
  text: string;
  reasoning?: string;
}

export type MemoryMode = "NONE" | "EPISODIC" | "ARCHIVE";
export interface MemoryPage {
  sessionId: string;
  mode: MemoryMode | null;
  revision: string;
  chatRevision: string;
  baselineIds: string[];
  processedIds: string[];
  needsRebuild: boolean;
  records: MemoryRecord[];
  total: number;
  hasMore: boolean;
}
export type MemoryCommit = { action: "memory.commit"; sessionId: string; revision: string } & (
  | { records: MemoryRecord[]; replace?: false; deleteIds?: never }
  | { records?: MemoryRecord[]; deleteIds: string[]; replace?: false; confirm: true }
  | { records?: MemoryRecord[]; replace: true; deleteIds?: never; confirm: true }
);
/** A memory shown in the chat manager. Message IDs refer to the same session. */
export interface MemoryRecord {
  links?: Array<{ targetId: string; type: string }>;
  supersedes?: string[];
  vector?: number[];
  vectorProvider?: string;
  id: string;
  text: string;
  kind?: string;
  subject?: string;
  tags?: string[];
  sourceIds?: string[];
  /** @deprecated Use sourceIds for single and multi-message sources. */
  sourceMessageId?: string;
  importance?: number;
  active?: boolean;
  manual?: boolean;
  createdAtMillis?: number;
}

export interface Image {
  relativePath?: string;
  resourceHandle: string;
  format?: string;
  width?: number;
  height?: number;
}

export interface Audio {
  resourceHandle: string;
  mimeType: string;
  durationMs?: number;
}

export interface Video {
  relativePath?: string;
  resourceHandle: string;
  posterPath?: string;
  format?: string;
}

export interface Resource {
  handle: string;
  ownerPluginId: string;
  mimeType: string;
  sizeBytes: number;
  fileName: string;
  createdAtMs: number;
}

// ───────────────────── 运行时通信契约 ─────────────────────

export interface PluginCallContext {
  callerPluginId: string;
  serviceName: string;
  sessionId?: string;
  callChain?: string[];
  callerChain?: string[];
  /** A single-use receipt for the current social.wechat.call request with an explicit session. */
  callToken?: string;
  /** Report an actual memory batch step. Explicit caller deadlines still apply. */
  reportProgress?: (stage: string) => void;
}

export interface MemoryProgressOptions {
  /** Receives progress for this memory call only. Render the message as plain text. */
  onProgress?: (stage: string) => void;
}

export interface PageCallOptions extends MemoryProgressOptions {
  timeoutMs?: number;
  sessionId?: string;
}

export interface PluginCallOptions extends PageCallOptions {
  callCtx?: PluginCallContext;
}

export interface PluginEvent<T = Record<string, unknown>> {
  name: string;
  sourcePluginId: string;
  timestampMs: number;
  sessionId?: string | null;
  payload: T;
}

export interface PluginStreamChunk {
  type: "delta" | "reasoning" | "progress" | "meta" | "done" | "error";
  text?: string;
  progress?: number;
  data?: Record<string, unknown>;
  error?: string;
  done?: boolean;
}

export interface StreamAbortSignal {
  readonly aborted: boolean;
  onAbort(callback: () => void): void;
}

export interface StreamHandle {
  cancel(): void;
}

/** Standard host facts. Named custom events keep their own payload types. */
export interface ChatMessageEvent {
  sessionId: string;
  messageId: string;
  role: Message["role"];
  name: string;
  content: string;
  isRegeneration: boolean;
  previousMessageId?: string;
}

export interface PluginEventPayloads {
  "chat.message.saved": ChatMessageEvent;
  "chat.message.edited": ChatMessageEvent;
  "chat.message.deleted": { sessionId: string; messageId: string };
  "chat.session.changed": { sessionId: string; characterId: string };
  "chat.session.deleted": { sessionId: string };
  "social.wechat.changed": { sessionId: string };
  "social.wechat.wallet.changed": { sessionId: string };
  "social.wechat.relationship.changed": { sessionId: string };
  "social.wechat.call.changed": { sessionId: string } & (
    { pending: boolean; records: number } |
    { active: boolean; dialingChatId?: string | null; pendingId?: string | null; callId?: string;
      chatId?: string; contactId?: string; minimized?: boolean; muted?: boolean; rear?: boolean; covered?: boolean; ended?: boolean }
  );
  "media.library.changed": { source: string };
  "audio.tts.changed": { phase: string };
  "character.changed": { characterId: string; previousCharacterId: string };
  "generation.started": { sessionId: string; characterId: string; isRegeneration: boolean };
  /** Throttled cumulative snapshots. */
  "generation.delta": { sessionId: string; text: string; reasoning: string };
  "generation.ended": {
    sessionId: string; status: "completed" | "error" | "cancelled";
    messageId?: string; messageCount?: number; error?: string;
  };
  "plugin.enabled": { pluginId: string };
  "plugin.disabled": { pluginId: string };
  "plugin.installed": { pluginId: string; version: string };
  "plugin.uninstalled": { pluginId: string; keepData: boolean };
  "config.changed": { pluginId?: string; key?: string; domain?: string };
  "ui.notification": { pluginId: string; id: string };
}

/** Reserved platform facts can be subscribed to. Plugins may publish config.changed and custom names. */
type Publishable<K extends string> = K extends Exclude<keyof PluginEventPayloads, "config.changed"> ? never : K;

export type UiSlot =
  | "app.navigation" | "app.settings" | "app.overlay" | "character.detail"
  | "chat.header" | "chat.message.before" | "chat.message.after" | "chat.message.menu"
  | "chat.input.top" | "chat.input.tools" | "chat.background";

export interface UiActionPayload extends Record<string, unknown> {
  slot?: UiSlot;
  contributionId?: string;
  /** Only available with character.read. */
  characterId?: string;
  /** Chat context and message fields require chat.read. */
  sessionId?: string;
  messageId?: string;
  role?: Message["role"];
  content?: string;
}

export interface PluginPageParams extends Record<string, unknown> {
  chatId?: string;
  contactId?: string;
  pendingId?: string;
  slot?: UiSlot;
  contributionId?: string;
  notificationId?: string;
  sessionId?: string;
  characterId?: string;
  messageId?: string;
  role?: Message["role"];
}

/** All four text stages require both chat.read and chat.write. Only text is replaceable. */
export interface MessageTextPayload {
  text: string;
  readonly sessionId: string;
  readonly messageId: string;
  readonly role: Message["role"];
  readonly isRegeneration: boolean;
  readonly isEdit: boolean;
}

export interface PromptStageContext {
  sessionId?: string;
  characterId: string;
  characterName: string;
}

export interface PluginPipelineStages {
  "message.before_send": MessageTextPayload;
  "message.after_receive": MessageTextPayload;
  "message.render": MessageTextPayload;
  "regex.apply": MessageTextPayload & { readonly placement: Message["role"] };
  "prompt.before_build": PromptStageContext & { userInput: string; providerType: string };
  "prompt.worldbook": PromptStageContext & { userInput: string; injections: Prompt["messages"] };
  "prompt.memory": PromptStageContext & { userInput: string; injections: Prompt["messages"] };
  "prompt.after_build": PromptStageContext & {
    messages: Array<Prompt["messages"][number] & {
      _tellevIndex?: number; channel?: string; attachments?: unknown[];
      wireFields?: Record<string, unknown>; chatMessageId?: number;
    }>;
  };
  "prompt.tail": { sessionId?: string; characterId: string; tailPrompt: string };
}

export type PipelineStageHandler<S extends keyof PluginPipelineStages> = (
  input: PluginPipelineStages[S]
) => PipelineResult<S> | Promise<PipelineResult<S>>;
type PipelineResult<S extends keyof PluginPipelineStages> =
  PluginPipelineStages[S] extends MessageTextPayload ? { text: string } : PluginPipelineStages[S];

export interface UiSlotContribution {
  id: string;
  slot: UiSlot;
  type?: "button" | "menu_item" | "nav_item" | "setting" | "status_bar" | "banner" | "page_entry" | "widget";
  label: string;
  icon?: string;
  order?: number;
  action?: "open_ui" | "invoke_action" | "emit_event" | "";
  target?: string;
  description?: string;
  badge?: string;
  metadata?: { color?: string; endColor?: string; [key: string]: unknown };
}

export interface UiActionResult {
  handled?: boolean;
  insertText?: string;
  toast?: string;
  openPluginId?: string;
  openPage?: string;
  data?: unknown;
}

export interface ContentRegionSpec {
  id: string;
  tag: string;
  openPattern?: string;
  closePattern?: string;
  exclusive?: boolean;
  priority?: number;
  description?: string;
}

export interface RegisteredServiceInfo {
  serviceName: string;
  pluginId: string;
  pluginName: string;
  official: boolean;
  streaming: boolean;
  description: string;
}

/** QuickJS 逻辑入口 `activate(ctx)` 接收的统一插件上下文 */
export interface TellevPluginContext {
  readonly plugin: {
    id: string;
    name: string;
    version: string;
    manifest: Record<string, unknown>;
  };
  provide<S extends keyof ModuleRequestMap, R = unknown>(
    serviceName: S,
    handler: (params: ModuleRequestMap[S], callCtx: PluginCallContext) => R | Promise<R>,
    description?: string
  ): void;
  provide<P = Record<string, unknown>, R = unknown>(
    serviceName: string,
    handler: (params: P, callCtx: PluginCallContext) => R | Promise<R>,
    description?: string
  ): void;
  /** Optional live preview. Also register the regular RPC for non-streaming calls and commands. */
  provideStream(
    serviceName: "chat.engine",
    handler: (
      params: ChatEngineStreamRequest,
      emit: (chunk: ChatEngineStreamChunk) => void,
      signal: StreamAbortSignal,
      callCtx: PluginCallContext
    ) => void | Promise<void>,
    description?: string
  ): void;
  provideStream<P = Record<string, unknown>>(
    serviceName: string,
    handler: (
      params: P,
      emit: (chunk: PluginStreamChunk | string) => void,
      signal: StreamAbortSignal,
      callCtx: PluginCallContext
    ) => void | Promise<void>,
    description?: string
  ): void;
  call(serviceName: "host.app", params: { action: "guide.read"; route: LaunchItem },
    options?: PluginCallOptions): Promise<GuideDocument>;
  call<S extends keyof ModuleRequestMap>(serviceName: S, params: ModuleRequestMap[S],
    options?: PluginCallOptions): Promise<Record<string, unknown>>;
  call<S extends HostCapability>(serviceName: S, params: HostRequestMap[S],
    options?: PluginCallOptions): Promise<Record<string, unknown>>;
  call<R = unknown>(
    serviceName: string,
    params?: Record<string, unknown>,
    options?: PluginCallOptions
  ): Promise<R>;
  stream(
    serviceName: string,
    params: Record<string, unknown>,
    callbacks: {
      onChunk?: (chunk: PluginStreamChunk) => void;
      onDone?: () => void;
      onError?: (err: Error) => void;
    },
    options?: { sessionId?: string; callCtx?: PluginCallContext }
  ): StreamHandle;
  on<K extends keyof PluginEventPayloads>(
    eventName: K,
    handler: (event: PluginEvent<PluginEventPayloads[K]>) => void | Promise<void>
  ): () => void;
  on<T = Record<string, unknown>>(
    eventName: string,
    handler: (event: PluginEvent<T>) => void | Promise<void>
  ): () => void;
  emit<K extends string>(
    eventName: Publishable<K>,
    payload?: Record<string, unknown>,
    options?: { sessionId?: string }
  ): Promise<void>;
  pipeline: {
    register<S extends keyof PluginPipelineStages>(stage: S, handler: PipelineStageHandler<S>): void;
    register<S extends keyof PluginPipelineStages>(
      stage: S, priority: number | { priority?: number }, handler: PipelineStageHandler<S>
    ): void;
    /** Support explicit payload type arguments used by existing plugins. */
    register<T>(stage: keyof PluginPipelineStages, handler: (payload: T) => T | Promise<T>): void;
    register<T>(
      stage: keyof PluginPipelineStages, priority: number | { priority?: number }, handler: (payload: T) => T | Promise<T>
    ): void;
  };
  storage: {
    get<T = unknown>(key: string): T | null;
    set(key: string, value: unknown): void;
    remove(key: string): boolean;
    keys(): string[];
    config: {
      get<T = Record<string, unknown>>(): T;
      set(config: Record<string, unknown>): void;
    };
    session(sessionId: string): {
      get<T = unknown>(key: string): T | null;
      set(key: string, value: unknown): void;
    };
  };
  ui: {
    register(descriptor: UiSlotContribution): void;
    onAction(
      actionId: string,
      handler: (payload: UiActionPayload, actionId: string) => UiActionResult | void | Promise<UiActionResult | void>
    ): void;
    open(pagePath?: string, params?: Record<string, unknown>): void;
    notify(title: string, body: string, opts?: { actionPage?: string; sessionId?: string }): void;
  };
  permissions: {
    check(permission: PluginPermission): boolean;
    list(): PluginPermission[];
  };
  regions: {
    claim(spec: ContentRegionSpec): void;
  };
  resources: {
    create(mimeType: string, content: string, opts?: { base64?: boolean; fileName?: string }): Resource;
    grant(handle: string, targetPluginId: string): boolean;
    readText(handle: string): string;
  };
  services: {
    list(): RegisteredServiceInfo[];
    has(serviceName: string): boolean;
  };
  log: {
    info(message: string): void;
    warn(message: string): void;
    error(message: string): void;
  };
}

/** 独立 WebView 页面内全局 `window.tellev` 桥接接口 */
export interface TellevWebUiBridge {
  permissions: { list(): Promise<PluginPermission[]> };
  readonly plugin: {
    id: string;
    name: string;
    version: string;
    params: PluginPageParams;
  };
  call(serviceName: "host.app", params: { action: "guide.read"; route: LaunchItem },
    options?: PageCallOptions): Promise<GuideDocument>;
  call<S extends keyof ModuleRequestMap>(serviceName: S, params: ModuleRequestMap[S],
    options?: PageCallOptions): Promise<Record<string, unknown>>;
  call<S extends HostCapability>(serviceName: S, params: HostRequestMap[S], options?: PageCallOptions): Promise<Record<string, unknown>>;
  call<R = unknown>(serviceName: string, params?: Record<string, unknown>, options?: PageCallOptions): Promise<R>;
  stream(
    serviceName: string,
    params: Record<string, unknown>,
    callbacks: {
      onChunk?: (chunk: PluginStreamChunk) => void;
      onDone?: () => void;
      onError?: (err: Error) => void;
    },
    options?: { sessionId?: string }
  ): StreamHandle;
  emit<K extends string>(eventName: Publishable<K>, payload?: Record<string, unknown>): Promise<void>;
  on<K extends keyof PluginEventPayloads>(
    eventName: K,
    handler: (event: PluginEvent<PluginEventPayloads[K]>) => void | Promise<void>
  ): () => void;
  on<T = Record<string, unknown>>(eventName: string, handler: (event: PluginEvent<T>) => void): () => void;
  storage: {
    get<T = unknown>(key: string): Promise<T | null>;
    set(key: string, value: unknown): Promise<void>;
    remove(key: string): Promise<boolean>;
    session(sessionId: string): {
      get<T = unknown>(key: string): Promise<T | null>;
      set(key: string, value: unknown): Promise<void>;
    };
  };
  ui: {
    invokeAction<R = UiActionResult>(actionId: string, payload?: Record<string, unknown>): Promise<R>;
    notify(title: string, body: string, opts?: { actionPage?: string; sessionId?: string }): void;
    close(): void;
    openHostRoute(route: HostRoute): void;
    openPlugin(targetPluginId: string, targetPage: string): void;
  };
  services: {
    list(): Promise<RegisteredServiceInfo[]>;
  };
  plugins: {
    list(): Promise<Array<{ id: string; name: string; version: string; enabled: boolean; state: string; ui?: string | null }>>;
  };
}

declare global {
  interface Window {
    tellev?: TellevWebUiBridge;
  }
}
