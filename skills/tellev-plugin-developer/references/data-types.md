# Tellev 插件公共数据类型规范

为保障不同插件（聊天界面、聊天引擎、提示词引擎、模型供应商、社交、媒体、RPG 等）之间的无缝互操作，所有标准服务遵循以下 JSON 数据结构（完整 TS 接口见 `plugin-sdk/tellev-plugin-sdk.d.ts`）：

- **Character**：`{ id, name, description, personality?, scenario?, firstMessage?, active? }`
- **Persona**：`{ id, name, description }`
- **Session**：`{ id, characterId?, title, messageCount, active? }`
- **Message**：`{ id, role: "system"|"user"|"assistant"|"tool", name?, content, createdAtMillis? }`
- **WorldBook**：`{ id, name, entryCount }`
- **Prompt**：`{ messages: [{ role, content, name? }], stop?: string[], tailPrompt?: string }`
- **GenerationRequest**：`{ messages?, prompt?, system?, model?, temperature?, maxTokens?, stream? }`
- **GenerationResult**：`{ providerId?, model?, text, reasoning? }`
- **Image**：`{ relativePath?, resourceHandle, format?, width?, height? }`
- **Audio**：`{ resourceHandle, mimeType, durationMs? }`
- **Video**：`{ relativePath?, resourceHandle, posterPath?, format? }`
- **Resource**：`{ handle: "res://...", ownerPluginId, mimeType, sizeBytes, fileName, createdAtMs }`

> 大体积媒体（图片、音频、视频）严禁在 RPC JSON 中反复传递完整 Base64，优先通过 `ctx.resources.create(...)` 与 `ctx.resources.grant(handle, targetPluginId)` 传递授权资源句柄。
