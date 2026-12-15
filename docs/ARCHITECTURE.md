# tellev Architecture

## Non-Negotiable Decisions

- The app is native Android, not a WebView wrapper around SillyTavern.
- It does not run local LLMs. Providers are remote APIs or user-hosted LAN services.
- Data compatibility uses SillyTavern file formats as the source of truth.
- SQLite/Room may be added only as a rebuildable index/cache.
- Third-party frontend extensions run in an isolated JS host and talk through bridges.
- Node server plugins are not executed in-process. There is currently no in-app plugin runtime bridge (the early `NativePluginApi` placeholder has been removed); any future plugin support must be permissioned and explicit.
- Public releases must remain AGPL-3.0 and clearly attribute SillyTavern.

## Layers

### UI Layer

Compose screens live under `feature/*` and `ui/*`.

The main shell is `TellevRoot`. It owns navigation shape only. Feature screens
must talk to use cases or core services, not directly to file paths or provider
HTTP payloads.

### Storage Layer

`StDataStore` is the stable boundary for SillyTavern-compatible files.

`FileStDataStore` owns:

- directory bootstrapping
- raw JSON preservation
- import/export paths
- compatibility parsing
- future PNG character-card metadata parsing

Do not hide SillyTavern fields just because tellev does not understand them yet.
Preserve unknown fields in `raw`.

### Prompt Layer

`PromptEngine` converts app state into provider-ready prompt messages.

`DefaultPromptEngine` is the full SillyTavern-style assembler: macros and
per-scope variables, instruct/context templates, lorebook activation and
injection positions, depth/system/post-history prompts, group chat ordering,
token-budget trimming, extension-injected prompts, EJS template processing,
OpenAI preset behaviors, and Normal/Display/Prompt regex stages. Keep new prompt
assembly behavior inside this layer rather than in UI or provider code.

### Provider Layer

Every remote backend implements `ProviderAdapter`.

Adapters should normalize:

- status checks
- model listing
- streaming chunks
- cancellation
- retryable errors
- provider-specific preset fields

`OpenAiCompatibleAdapter` is one concrete adapter among many. The registry also
ships chat adapters for Anthropic, Gemini, OpenRouter, Azure OpenAI, Ollama,
Kobold, KoboldCpp, TextGen, llama.cpp server, NovelAI, Horde, and generic
OpenAI-compatible endpoints, plus ComfyUI, NovelAI image, generic image, speech,
and Google translation adapters. New providers should follow the same
`ProviderAdapter` contract and normalize the same fields.

### Extension Layer

`ExtensionHost` is the compatibility boundary for SillyTavern-style frontend
extensions.

`WebViewJsExtensionHost` is the sandboxed implementation. Each extension runs
in its own WebView with a `tellevNative` bridge plus a **SillyTavern / 酒馆助手
compatibility shim** that exposes the globals real frontend extensions and
JS-Slash-Runner scripts depend on: `SillyTavern`, `getContext`, `eventSource`,
`event_types`, `TavernHelper`, `executeSlashCommandsWithOptions`,
`executeSlashCommands`, and a `fetch` override routing same-origin `/api/`
requests through the native virtual API.

Implemented compatibility scope:
- event bus (`eventSource` + `event_types`) mirroring `StEventCatalog` (all
  108 ST event constants + tellev-specific extensions)
- `SillyTavern.getContext()` backed by a pluggable `ExtensionContextProvider`
  wired from `ChatViewModel` (chat, characters, name1, name2, chatMetadata,
  extensionSettings, tags, etc.)
- `TavernHelper` API: ~140 methods covering generate, character CRUD,
  lorebook CRUD, preset CRUD, persona CRUD, worldbook CRUD, inject prompts,
  regex scripts, macro-like, audio, script trees, extension management,
  variables, slash commands, and version info
- slash commands: built-in `SlashCommandEngine` with 200+ ST built-in
  commands (echo, setvar, getvar, gen, send, if, while, etc.) plus
  extension-registered commands; supports pipe (`|`), named args, and
  quoted strings
- virtual `/api/` routing to `StDataStore`, providers, and secrets —
  includes ST-compatible endpoints: `/api/characters/edit`, `/api/chats/get`,
  `/api/settings/get`, `/api/backends/chat-completions/status`,
  `/api/secrets/write`, `/api/extensions/version`, `/version`, and more
- per-extension settings, capabilities, and permission gating
- async permission request / grant flow closed through the UI layer
- `ExtensionManifest` schema compatible with real ST `manifest.json`
  (`display_name`, `js`, `css`, `requires`, `loading_order`,
  `minimum_client_version`, `i18n`, etc.)

Out of scope (do not assume these work):
- **Message iframe rendering** (`TH-message--<id>--` iframes with
  Tailwind/Vue/jQuery/toastr injection and auto-height adjustment).
  Only script-style extensions are supported — character-card scripts
  that depend on Tailwind classes, Vue components, or `toastr` will not
  render correctly.
- **Per-scope variables** (character, preset, script, extension) in extension
  scripts beyond the local/global/message scopes wired through the host.
- Arbitrary Node server plugins
- Direct filesystem access from JS
- Non-`/api` network fetches (blocked by CSP)
- In-place chat-message field mutation via virtual API (returns 501;
  owned by the UI layer via `ExtensionContextProvider.setChatMessage`)
- CDN-loaded dependencies in extension WebViews (CSP blocks
  `img-src`/`font-src`/`media-src` from external origins)

The host is assembled in `TellevGraph` and wired into `ExtensionsViewModel`,
which scans the `extensions/` directory for installed extensions and drives
real `load` / `unload` through the host.

### Plugin Layer

Not implemented. The earlier `NativePluginApi` placeholder has been removed;
the app has no in-process native plugin API and does not execute Node server
plugins. If plugin support is introduced later, it must stay permissioned and
explicit — do not add arbitrary code execution.

## Data Root

The default app-private SillyTavern-compatible data root is:

```text
context.filesDir/st-data/
```

The directory names intentionally mirror SillyTavern's `USER_DIRECTORY_TEMPLATE`.

