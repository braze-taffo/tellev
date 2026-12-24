# 创作插件

内置插件 `tellev.creation` 分别提供创作页面和逐轮文本生成。两项可单独替换。创作首页与编辑器共享当前草稿，角色卡和世界书仍由原有导入、校验、导出和保存逻辑处理。

## 页面与权限

- `creation.ui` 接管创作首页、编辑器和从已有角色或世界书开始创作的入口。第三方页面需声明 `ui`、`ui.register` 和 `service.replace`，接收角色来源标识需 `character.read`，接收世界书来源标识需 `worldbook.read`。页面收到 `route`，按入口可附带 `cardId` 或 `bookId`。
- 共享草稿通过 [`host.creation`](HOST-API.md) 读写。读取需 `creation.read`，保存另需 `creation.write`，发布还需目标库的读写权限。打开完整编辑器时使用 `host.panel` 和 `route:"creation/home"`。两个入口共用版本检查。处理 `CONFLICT` 时保留用户编辑并提供重新载入或另存。
- `creation.generate` 是流式服务。调用方必须具备 `service.call` 和 `llm.invoke`，第三方接管者须获 `service.replace`。生成服务会接收当前轮的创作指令及待处理文本，使用前请确认信任该插件。
- 内置生成器需具备 `network`、`service.call` 和 `llm.invoke`。从旧版本升级后，新增敏感权限需用户在插件权限页授权。

## 单轮生成

在清单的 `provides` 中声明 `creation.generate`，在 `serviceSpecs` 中将对应条目的 `streaming` 设为 `true`。用 `ctx.provideStream("creation.generate", (params, emit, signal) => { ... })` 注册。插件应在 `signal.aborted` 时停止工作，不应重试已提交的生成请求。

| 输入 | 含义 |
| --- | --- |
| `messages` | 本轮的有序消息，使用 `role` 和 `content`。对话、工具反馈和分段提取都经此服务。 |
| `temperature` | 当前创作步骤的采样温度。 |
| `maxTokens` | 创作任务的输出预算。 |
| `tools` | 当前创作工具定义。插件可选择直接返回文本。 |

| 输出帧 | 约定 |
| --- | --- |
| `{ type: "delta", text }` | 增量正文。 |
| `{ type: "reasoning", text }` | 模型实际返回的增量思考内容。无此内容时省略。 |
| `{ type: "done", done: true }` | 本轮结束。可用 `text` 传完整正文，或让宿主拼接已有增量。`data` 可携带 `finishReason`、`toolCalls`、`reasoning`。 |
| `{ type: "error", error, done: true }` | 本轮失败。不得把残缺内容作为成功结果写入。 |

内置页面继续负责创作工具循环、询问用户和保存检查点。世界书分段提取要求按当轮系统指令生成可解析的 JSON，条目需含能在原文定位的 `sourceQuote`。普通消息可直接返回文本。禁用插件、更换页面或生成服务、撤销关键权限时，会取消正在进行的原生创作任务，保留已写入草稿和检查点。

## 模型选择

内置生成器默认沿用选中的连接和模型，使用独立的 `ai-creation-agent` 采样参数、独立创作指令和工具定义。OpenAI 兼容连接继续使用创作专用 HTTP 客户端。创作不读取聊天预设，也不经过聊天提示词引擎。

可对消费者 `tellev.creation` 单独绑定 `llm.generate`，优先级高于全局绑定。失效绑定会阻断生成。第三方生成服务不会收到宿主的密钥、连接地址或自定义请求头。替换 `creation.generate` 后，模型选择由接管插件处理。

## 离线示例

将 [creation-local](../../examples/modules/creation-local/) 中的 `manifest.json` 和 `main.js` 放在 ZIP 根目录，在插件中心安装并启用，授予 `service.replace`。保留官方 `creation.ui`，只把 `creation.generate` 切换到 `community.creation-local`。新建角色卡或世界书草稿发送一句话，应看到明确标注的离线测试回复。导入测试原文并分段提取，可得到原文摘录。恢复时把生成服务切回 `tellev.creation`。

## 第三方创作页

[创作手记](../../examples/modules/creation-notebook/) 仅接管 `creation.ui`，可与官方或第三方生成服务组合。按清单授权后，把 `creation.ui` 绑定到 `community.creation-notebook`。在连接页为该消费者单独指定 `community.creation-local` 提供 `creation.generate`，即可离线测试，其他消费者的模型连接不受影响。

页面读取 `window.tellev.plugin.params`。入口包含 `creation/home`、`creation/editor`、`creation/edit/character`、`creation/edit/world` 和 `creation/from-character/world`。手记按入口和来源标识分开保存，不写入原生草稿、角色库或世界书。手动点击生成才发送输入。绑定真实模型时可能产生费用。
