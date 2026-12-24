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

### 让声明实际生效

- `uiContributions` 中每项都要填写独立的 `id`、已支持的 `slot` 和 `label`，清单声明 `ui.register`。位置和示例见 [界面插槽](ui.md)。
- `invoke_action` 需要 `main` 中匹配的 `ctx.ui.onAction`，省略 `target` 时使用 `id`。选择 `open_ui` 必须有实际存在的页面。选择 `emit_event` 需要 `events` 和自定义事件名。
- `listens` 影响加载时机，必须实际调用 `ctx.on`。事件、权限和处理管线见 [事件与管线](events.md)。`publishes` 描述自定义事件，不能冒用宿主事件名。
- 动态按钮和管线请在脚本启用时注册。没有静态入口且需要自启动时指定 `"lifecycle": "eager"`。插件声明权限后仍需用户授权。
