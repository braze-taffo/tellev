![Tellev](docs/tellev.svg)

<p align="center">
  <strong>Android 原生 AI 角色聊天客户端，兼容 SillyTavern 角色卡、世界书和预设。</strong>
</p>
<p align="center">
  <a href="https://github.com/braze-taffo/tellev/releases"><strong>下载正式版 APK</strong></a>　·
  <a href="https://tellev.tellev.click/">官网</a>　·
  <a href="https://tellev.tellev.click/sillytavern-android/">安装与配置教程</a>　·
  <a href="CHANGELOG.md">更新记录</a>
</p>

## 开始第一次对话

你需要一台 **Android 12 或更高版本**的设备，以及一个可用的模型服务。Tellev 不内置聊天模型。

1. **安装应用。** 在 [GitHub Releases](https://github.com/braze-taffo/tellev/releases) 选择文件名形如 `tellev-X.Y.Z.apk` 的正式版。带 `-mnn` 后缀的是独立的生图版。
2. **连接模型。** 打开「设置 → 模型服务 → 管理模型服务配置」，新增连接，填写 API 地址、密钥和模型名。支持 DeepSeek、Gemini、OpenAI 兼容接口，也可以连接自建的 Ollama 服务。
3. **选择角色。** 在「角色」页点右上角的「导入角色卡」，选择 PNG 或 JSON 文件。手头没有卡片时，可以点「新建角色」自己写，或用「AI 创建」生成初稿。
4. **发送消息。** 回到「聊天」页，点选角色开始对话。想用同一个角色尝试另一条剧情时，在顶栏「会话」里新建会话即可。

## 聊天与创作

| 想做什么 | 可以怎么做 |
| --- | --- |
| 接着以前的故事聊 | 导入 SillyTavern 角色卡、世界书和预设，用 ZIP 备份迁移数据。 |
| 让角色记住设定 | 用世界书关键词触发背景资料，预览命中的条目。需要回顾过去的对话时，可在聊天中开启长期记忆。 |
| 尝试不同的剧情 | 切换自己的身份设定，编辑消息或重新生成回复，在多个候选回复之间切换。 |
| 在剧情里收发消息 | 打开「微信」，在当前会话的虚拟手机里添加联系人、发起群聊或查看朋友圈。 |
| 为故事配图 | 连接 ComfyUI 自动为回复配图，或用 ComfyUI、NovelAI 手动生成图片，在会话媒体库里回看。 |

[微信与配图操作指南](docs/FEATURES.md) · [移动端酒馆选择指南](https://tellev.tellev.click/mobile-tavern/)

## 从 SillyTavern 迁移

**导入预设后仍需配置模型。** 预设可以调整采样参数和提示词顺序，导入时会保留你当前的服务地址、密钥和模型选择。

**复杂角色卡请先检查脚本依赖。** Tellev 支持部分 TavernHelper 脚本、EJS 模板和斜杠命令。无法直接安装酒馆助手、ST-Prompt-Template 本体或 Node.js 服务端插件。

[格式与扩展兼容范围](docs/COMPATIBILITY.md) · [MVU 兼容说明](docs/MVU-COMPATIBILITY.md)

## 参与开发

项目使用 Kotlin、Jetpack Compose 和 Material 3。准备好 JDK 17 和 Android SDK 36 后，可在仓库根目录运行 `.\gradlew.bat test`。

[构建与测试](docs/BUILD.md) · [项目架构](docs/ARCHITECTURE.md) · [开发约定](AGENTS.md) · [多语言资源](docs/i18n.md) · [发布指南](docs/UPDATE-GUIDE.md) · [MVU 回放工具](tools/mvu/README.md)

---

作者 [迷迭香のねこ](https://space.bilibili.com/499259948) · 开源协议 [AGPL-3.0](LICENSE)

Tellev 与 [SillyTavern](https://github.com/SillyTavern/SillyTavern) 无官方隶属关系。项目名称、图标和作者信息用于识别官方版本，不代表作者为第三方版本背书。
