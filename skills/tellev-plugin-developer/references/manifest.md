# `manifest.json` 规范

JSON Schema 权威定义：`plugin-sdk/schemas/manifest.schema.json`。

## 必填字段
- `id`：`^[a-z0-9][a-z0-9._-]{1,63}$`，第三方插件推荐使用 `community.<name>` 或 `<author>.<name>`；严禁冒用 `tellev.*` 官方 ID。
- `name`：1–64 字符的可读名称。
- `version`：SemVer（如 `1.0.0`）。

## 常用可选字段
- `author`, `description`, `category`, `minHostVersion`（默认 `1.7.0`）
- `main`：逻辑入口相对路径（如 `main.js`），严禁绝对路径或 `..`
- `ui`：独立页面入口相对路径（如 `ui/index.html`）
- `provides` / `serviceSpecs`：提供的服务名称列表（无官方白名单，可声明任意自定义服务）
- `requires` / `optional`：必选依赖服务与可选依赖服务
- `publishes` / `listens`：发布和监听的事件
- `uiContributions`：静态声明式 UI 插槽条目
- `contentRegions`：声明独占/非独占内容标签区（如 `<inventory>`），防止正文生图或普通渲染器误处理
- `permissions`：所需权限数组
- `lifecycle`：`on_demand` | `eager` | `background_events`

声明 `host.*` 时放入 `requires` 或 `optional`。禁止在 `provides` 或 `serviceSpecs` 中占用该前缀。 详见 [宿主接口速查](host-api.md)。
