/**
 * Tellev Plugin SDK Type Definitions (Host Protocol v1, plugin architecture round 7)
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
export type HostPanelRoute = "settings" | "settings/providers" | "settings/imagegen" | "settings/tts" | "creation/home" | "wechat";
export type HostBytes = { text: string; base64?: never } | { base64: string; text?: never };
export type HostRequestMap = {
  "host.panel": { route: HostPanelRoute };
  "host.settings": { action:
    "appearance.read" | "appearance.write" | "app.read" | "app.update" |
    "provider.list" | "provider.create" | "provider.update" | "provider.delete" | "provider.select" |
    "provider.test" | "provider.models" | "preset.list" | "preset.select" | "preset.update" |
    "persona.list" | "persona.create" | "persona.update" | "persona.delete" | "media.read" | "media.update"
  } & Record<string, unknown>;
  "host.library": { action: `${"character" | "worldbook" | "preset"}.${"list" | "read" | "create" | "import" | "export" | "update" | "delete"}` } & Record<string, unknown>;
  "host.creation": { action: "list" | "read" | "create" | "update" | "delete" | "source.read" | "source.write" |
    "cover.read" | "cover.write" | "fromCharacter" | "fromWorldBook" | "publish" } & Record<string, unknown>;
  "host.conversation": { action: "list" | "current" | "history" | "message.edit" | "message.append" |
    "message.delete" | "variable.get" | "variable.set" | "variable.delete" | "rename" } & Record<string, unknown>;
  "host.wechat": { action: "read" | "update" | "settings.read" | "settings.update" | "sync" | "reply" |
    "moments.refresh" | "contacts.generate" | "message.media" | "moment.media" | "avatar.set" | "media.read" } & Record<string, unknown>;
  "host.files": { action: "open" } | ({ action: "save"; name: string } & HostBytes);
  "host.audio": { action: "recognize" };
  "host.clipboard": { action: "read" } | { action: "write"; text: string };
  "host.resources": ({ action: "create"; mime: string } & HostBytes) |
    { action: "read"; handle: string; offset?: number; limit?: number } |
    { action: "grant"; handle: string; pluginId: string } | { action: "release"; handle: string };
  "host.network": { url: string; method?: "GET" | "HEAD" | "POST" | "PUT" | "PATCH" | "DELETE";
    headers?: Record<string,string>; mime?: string; format?: "text" | "base64"; text?: string; base64?: string };
  "host.compat": { action: "st.script"; script: string } | { action: "mvu.initialize"; source: string } |
    { action: "ejs.evaluate"; request: Record<string,unknown> };
};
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
}

export interface WorldBook {
  id: string;
  name: string;
  entryCount: number;
}

export interface Prompt {
  messages: Array<{ role: "system" | "user" | "assistant" | "tool"; content: string; name?: string }>;
  stop?: string[];
  tailPrompt?: string;
}

export interface GenerationRequest {
  messages?: Array<{ role: string; content: string; name?: string }>;
  prompt?: string;
  system?: string;
  model?: string;
  temperature?: number;
  maxTokens?: number;
  stream?: boolean;
}

export interface GenerationResult {
  providerId?: string;
  model?: string;
  text: string;
  reasoning?: string;
}

/** A memory shown in the chat manager. Message IDs refer to the same session. */
export interface MemoryRecord {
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
  /** Report an actual memory batch step. Explicit caller deadlines still apply. */
  reportProgress?: (stage: string) => void;
}

export interface MemoryProgressOptions {
  /** Receives progress for this memory call only. Render the message as plain text. */
  onProgress?: (stage: string) => void;
}

export interface PluginCallOptions extends MemoryProgressOptions {
  timeoutMs?: number;
  sessionId?: string;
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
  type?: "button" | "menu_item" | "nav_item" | "setting" | "status_bar" | "banner" | "page_entry";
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
  provide<P = Record<string, unknown>, R = unknown>(
    serviceName: string,
    handler: (params: P, callCtx: PluginCallContext) => R | Promise<R>,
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
  call<S extends HostCapability>(serviceName: S, params: HostRequestMap[S]): Promise<Record<string, unknown>>;
  call<R = unknown>(serviceName: string, params?: Record<string, unknown>, options?: MemoryProgressOptions): Promise<R>;
  stream(
    serviceName: string,
    params: Record<string, unknown>,
    callbacks: {
      onChunk?: (chunk: PluginStreamChunk) => void;
      onDone?: () => void;
      onError?: (err: Error) => void;
    }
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
    openHostRoute(route: "chat" | "characters" | "world" | "extensions" | "plugins" | "settings" | "wechat" | "recovery"): void;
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
