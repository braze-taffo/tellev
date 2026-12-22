# 酒馆兼容性与内容归属规则

## 一、保护 SillyTavern 原生兼容
- 插件不要破坏角色卡原始 JSON 的未知字段与扩展数据。
- 若仅需在正文提示词中补充设定，优先使用 `prompt.worldbook`、`prompt.memory`、`prompt.tail` 管线，不要无故整体覆盖官方 `DefaultPromptEngine`，从而完整保留宏、世界书激活顺序、EJS 模板、正则脚本与 Token 预算。
- 默认情况下，角色卡与旧版扩展由内置插件调度到原有的 `WebViewJsExtensionHost`。切换提供者不会给旧脚本新增宿主权限。
- 扩展与命令使用 `compat.st`，角色卡和预设脚本使用 `compat.tavern-helper`。仅宿主可以提交脚本。替换时由新处理器管理装载和清理，不能依赖原生 WebView 的令牌。
- 变量和模板分别使用 `compat.mvu` 与 `compat.ejs`。处理器要区分会话和候选回复。失效的指定连接将阻断调用。
- 具体字段、事件与授权条件见仓库中的 `docs/plugin-architecture/COMPAT-SCRIPTS.md` 和 `docs/plugin-architecture/COMPAT-TEMPLATES.md`。

## 二、内容归属声明（防止跨插件标签冲突）
当插件会在正文回复中引入专用结构块（如 `<wechat>`、`<moments>`、`<inventory>`、`<status>`）时，在 `manifest.json` 声明 `contentRegions` 或运行时调用 `ctx.regions.claim(...)`：
```json
"contentRegions": [
  {
    "id": "rpg.inventory",
    "tag": "inventory",
    "exclusive": true,
    "priority": 160,
    "description": "RPG 背包状态块，避免正文自动生图误扫描其中内容"
  }
]
```
媒体扫描器等消费者会自动通过 `PluginHub.findContentRegions` 避开其他插件独占声明的区域，实现插件零耦合协作。
