![Tellev](docs/tellev.svg)

<p align="center">
  <strong>Tellev 2.0.1.0 · 在 Android 上和角色聊天、写故事，用插件定制自己的酒馆。</strong>
</p>
<p align="center">
  <a href="https://github.com/braze-taffo/tellev/releases/latest"><strong>下载 APK</strong></a>　·
  <a href="https://tellev.tellev.click/plugins/"><strong>插件市场</strong></a>　·
  <a href="https://tellev.tellev.click/">官网</a>　·
  <a href="https://tellev.tellev.click/sillytavern-android/">安装与配置教程</a>　·
  <a href="CHANGELOG.md">更新记录</a>
</p>

Tellev 是一款原生 Android AI 角色聊天客户端。导入 SillyTavern 的角色卡、世界书和预设，接上自己的模型服务，就能在手机或平板上开始故事。**无需安装 Termux，也不用运行 SillyTavern 服务器。**

## 开始第一次对话

1. **安装应用**　准备一台 Android 12 或更高版本的设备，从 [GitHub Releases](https://github.com/braze-taffo/tellev/releases/latest) 下载 `tellev-X.Y.Z.apk`。首次启动时，点「详情」查看内置插件申请的权限，按需勾选后继续。
2. **连接模型**　在「设置 → 模型与预设 → 管理模型服务配置」填写 API 地址、密钥和模型名称。可以连接 DeepSeek、Gemini、OpenAI 兼容接口或自建的 Ollama 服务。
3. **选一个角色**　在「聊天」页点「打开角色库」，或直接进入「角色」页。导入 PNG、JSON 等格式的角色卡，也可以点「新建角色」自己写，或让「AI 创建」帮你起草。
4. **开始聊天**　回到「聊天」页，选中角色，输入第一条消息并发送。想让同一个故事换个走向，可以切换候选回复，或在「会话」里另开一条剧情。

角色、会话和世界书保存在本机。Tellev 不内置聊天模型，生成回复时会把所需的对话上下文发送给你选择的模型服务。

## 用插件搭配自己的酒馆

想把聊天窗口换成视觉小说界面，同时保留原来的角色和会话？在「扩展 → 插件中心」安装[视觉小说聊天插件](examples/plugins/community-vn-chat-ui)，核对它要替换的界面和申请的权限，点「授权并应用」。返回聊天即可使用，停用插件可恢复原来的界面。

聊天、提示词、微信、创作和设置等功能都由插件提供。内置插件和第三方插件通过同一个中枢连接，声明自己能提供的服务和需要的能力。通常由中枢自动匹配，你也可以自己选。

| 想做什么 | 在插件中心怎么操作 |
| --- | --- |
| 找插件 | 打开「插件市场」，按名称或作者搜索。点开详情，核对作者、版本和权限后选「下载并启用」。已有新版时可直接更新。 |
| 管理权限 | 安装时一次确认权限和默认功能。已安装的插件可以在插件列表中点「立即应用」。之后仍能在「权限」里逐项调整。 |
| 切换服务 | 在「连接」里搜索聊天界面、提示词引擎等服务。可以更换全局默认提供者，也可以只为某个插件单独指定。 |
| 保存几套搭配 | 在「方案」里点「另存当前方案」，分别保存日常聊天、写作等场景下启用的插件和连接，之后一键切换。 |

也可以直接在浏览器访问 [插件市场](https://tellev.tellev.click/plugins/)。浏览和下载无需注册。要分享自己的作品，登录后点「发布插件」，上传 `.tvplugin` 或 ZIP 包并选一张封面。已发布的作品可以在「我的发布」里单独换封面。

## 从一张角色卡开始写故事

### 适合长对话的原生界面

在「设置 → 外观」里选择经典或 DSH 界面。新版经典界面支持浅色、深色和跟随系统，保留你选过的配色。点聊天角色列表上方的网格按钮可以调整列数和排序，长按角色卡可以置顶。

开启「沉浸式聊天」后，向上滑动时顶栏、导航栏和输入框会自动收起，双击消息区就能恢复。换到平板上，聊天可以用双栏布局，管理角色和资料时可以用三栏布局。

- **读回复** · 文字可以边生成边显示，支持 Markdown 表格、推理内容分区显示和角色卡里的 HTML 片段。
- **改剧情** · 编辑已有消息、重新生成并切换候选回复，或为同一角色另开会话。会话面板可以查看各条剧情的消息数和 Token 用量。
- **少打字** · 把常用动作做成快速回复。例如把「我把 `%input%` 放在桌上」存成模板，点一下再填入物品名就能发送。

### 和 AI 一起写角色卡与世界书

只有一句故事梗概时，可以让 AI 通过对话帮你补全人物关系和开场白。已经有完整设定时，直接生成可编辑的初稿。多人角色卡可以分别填写每个人的身份、彼此的关系，以及你在故事里扮演的角色。

世界书也有两种写法。你可以一次生成整本草稿，也可以和 AI 逐条讨论，确认一条再写入一条。退出后重新打开草稿，还能接着上次的讨论继续改。

### 让背景设定和剧情记忆各有用处

假设你写了一座「雾港」，角色又在那里欠下了一笔人情。

| 想让模型知道什么 | 在 Tellev 里怎么做 |
| --- | --- |
| 雾港每晚十点封港 | 写进**世界书**，用地名触发。可以预览哪些条目会命中，也可以设置常驻、触发概率和插入位置。 |
| 角色上次在码头答应过谁、答应了什么 | 开启**长期记忆**，从已保存的记忆里检索与当前对话相关的往事。本地文本检索即可使用，也可选配向量检索。 |
| 这次你是船长还是乘客 | 在聊天中切换**用户人设**，让模型知道你当前的身份。 |

### 每条剧情都有自己的虚拟手机

在模拟的「微信」里，角色可以发私信、在群里聊天、发朋友圈。每个会话都有独立的联系人和消息记录，同一张卡开两条剧情，手机里的故事也各自发展。

正文和手机可以互通。例如角色在正文里说「地址发你了」，模型可通过 `<wechat>` 标签把消息送到虚拟手机。手机时间跟随正文里的时间标签，剧情跳到三天后，手机里的时间也会跟着走。

在私聊里点「＋ → 视频通话」可以和角色模拟通话，挂断后还能回看。接入 IndexTTS 或 VoxCPM2 后，可以给联系人选音色，听语音消息和通话台词。

### 让插图出现在对应的消息里

配置好 **ComfyUI** 工作流后，Tellev 会从回复的 `[image]` 标签提取画面描述，排队生成图片，再放回对应的消息气泡。可以为人物立绘和场景插图分别保存工作流、采样参数和画风。

手动配图可以选择 **ComfyUI 或 NovelAI**。点开图片能按消息浏览、重新生成或重试失败的任务。想找之前的插图，直接打开当前会话的媒体库即可。

[虚拟手机、配图与聊天功能指南](docs/FEATURES.md) · [移动端酒馆选择指南](https://tellev.tellev.click/mobile-tavern/)

## SillyTavern 兼容到什么程度？

| 内容 | 支持范围 |
| --- | --- |
| 角色卡与聊天记录 | 识别 PNG、JSON、WebP、CHARX 和 BYAF 角色卡，解析 SillyTavern 的 JSONL 聊天记录。应用数据可用 ZIP 备份和恢复。 |
| 预设与提示词 | 支持导入 OpenAI、TextGen、Kobold、NovelAI 类别的 JSON 预设。可调整提示词顺序、采样参数、上下文模板和 Token 预算。 |
| 正则与变量 | 支持全局、角色和预设正则，可分别处理聊天显示与发给模型的文本。可读取角色卡的默认变量，按会话或单条消息保存变量。 |
| 角色卡脚本 | 支持部分 TavernHelper 接口、EJS 模板、斜杠命令和 MVU 变量脚本。扩展权限可以单独管理。 |

**迁移时留意两点**

- 导入预设会应用受支持的生成参数，保留当前连接的服务地址、密钥和模型选择。设置页会标明哪些字段已生效、哪些仅保留。
- 内置脚本支持有范围限制。无法直接安装酒馆助手、ST-Prompt-Template 本体或 Node.js 服务端插件。依赖这些扩展完整运行环境的卡片可能只有部分功能可用。

[格式与扩展兼容范围](docs/COMPATIBILITY.md) · [MVU 兼容说明](docs/MVU-COMPATIBILITY.md)

## 写一个自己的插件

用 JavaScript 写逻辑，用 HTML 和 CSS 做页面，不用修改 Android 主程序。可以先给聊天输入栏加一个按钮，也可以做一整套带独立页面和消息通知的应用。

- **跟着示例改**　从 [聊天工具](examples/plugins/community-chat-tools)、[视觉小说聊天界面](examples/plugins/community-vn-chat-ui) 或 [多页社交应用](examples/plugins/community-mini-social) 选一个起点。
- **让 AI 帮你写**　把 [插件开发 Skill](skills/tellev-plugin-developer/SKILL.md) 交给编程助手，按里面的模板声明服务、权限和页面入口。
- **查接口**　[插件开发指南](docs/plugin-architecture/PLUGIN-SDK.md) · [类型定义](plugin-sdk/tellev-plugin-sdk.d.ts) · [服务与事件目录](plugin-sdk/service-catalog.generated.json)

装好 Node.js 后，在仓库根目录运行下面两条命令，即可校验并打包示例插件。

```sh
node plugin-sdk/tools/validate-plugin.mjs examples/plugins/community-chat-tools
node plugin-sdk/tools/package-plugin.mjs examples/plugins/community-chat-tools app/build/plugin-packages/community-chat-tools.tvplugin
```

把生成的 `.tvplugin` 文件传到手机，在「扩展 → 插件中心 → 安装插件包」里选择它。打开一段对话，点输入栏旁的「插入旁白」就能填入动作描写。允许插件读取聊天后，还能在消息菜单里选「统计本楼字数」。

## 参与主程序开发

项目使用 Kotlin、Jetpack Compose 和 Material 3。准备好 JDK 17 和 Android SDK 36 后，可在仓库根目录运行 `.\gradlew.bat test`。

[构建与测试](docs/BUILD.md) · [项目架构](docs/ARCHITECTURE.md) · [开发约定](AGENTS.md) · [多语言资源](docs/i18n.md) · [发布指南](docs/UPDATE-GUIDE.md) · [MVU 回放工具](tools/mvu/README.md)

---

作者 [迷迭香のねこ](https://space.bilibili.com/499259948) · 开源协议 [AGPL-3.0](LICENSE)

Tellev 与 [SillyTavern](https://github.com/SillyTavern/SillyTavern) 无官方隶属关系。项目名称、图标和作者信息用于识别官方版本，不代表作者为第三方版本背书。
