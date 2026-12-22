# EJS 和 MVU 插件接入

默认实现为 `tellev.compat.ejs` 和 `tellev.compat.mvu`。替换插件在 `provides` 声明 `compat.ejs` 或 `compat.mvu`，用 `ctx.provide` 注册处理器。所需权限为 `chat.read`、`chat.write`、`character.read`、`prompt.modify`，第三方接管另需 `service.replace`。用户授权后在插件中心选择对应的服务连接。内部使用宿主级路由，处理器不得借用其他插件的 WebView 或凭据。

显式绑定失效、权限撤销或服务禁用时，不会自动换用另一套计算结果。要恢复官方行为，需启用官方插件、授权并重新绑定。关闭 EJS 不改变原有模板开关，也不清空聊天变量。官方 EJS 使用隔离 WebView，停用插件时释放该实例。官方 MVU 由角色卡脚本运行，使用打包的固定资源，停用或接管后禁用这些资源并重建关联的原生运行时。停用插件不承担扫描或改写任意第三方自带脚本的职责。

## compat.ejs

| `params.action` | 输入 | 返回 |
| --- | --- | --- |
| `deactivate` | 新一轮生成开始 | 处理上次的黏性注入，返回 `{ok:true}` |
| `evaluate` | `params.request` 包含 `template`、`local`、`global`、`messageVariables`、`definitions`、`context`、`character`、`chat`、`worldCatalog` 等上下文 | 返回 `{content:"..."}`，可附 `local`、`global`、`message`、`definitions`。提供的对象替换对应作用域，未提供则保持不变 |
| `outlet` | `params.content` 带注入占位符 | 返回 `{content:"..."}` |

提示词构建与脚本处理后的第二次渲染使用同一路由。旧楼层隔离求值仍由原处理器处理。官方 EJS 注册表由提示词流程持有，插件不能从外部 RPC 任意运行其中的模板。

## compat.mvu

| `params.action` | 输入 | 返回 |
| --- | --- | --- |
| `initialize` | `source` 为世界书首个有效的 `[initvar]` 原文 | `{variables:{stat_data:{...}}}`，无初始值时返回 `{variables:null}` |
| `ready` | 消息页等待 MVU 初始化 | 事件名称表 |
| `parseMessage`、`parseMessages` | `args` 为消息页传入的参数数组 | 返回解析结果，保持消息页的接口格式 |
| `updateReply` | 第三方接管时收到 `messageId`、`swipeIndex`、`content` 和 `variables`，第二参数 `call.sessionId` 区分会话 | `{variables:{...}}` 只更新当前候选回复。返回 `{}` 保持原值 |

官方角色卡继续通过原消息事件更新变量，避免重复解析。消息页解析依赖酒馆助手和有效的页面令牌。第三方回复处理失败时保留回复正文与原变量并上报错误。停止原生 MVU 不会删除历史候选回复的变量。

## 验证

`TemplateCompatPluginsTest` 中包含可直接读取的 QuickJS 示例，覆盖真实处理器调用、关闭、用户撤权、恢复、页面控制和候选回复隔离。完整上游角色卡仍需在具有对应资源的 Android 环境另行核验。
