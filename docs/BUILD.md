# Tellev 构建与测试

[返回首页](../README.md) · [开发约定](../AGENTS.md)

以下命令在仓库根目录执行。正式版使用 JDK 17 和 Android SDK 36，包名为 `app.tellev`。

## 本地构建

项目已包含 Gradle Wrapper。打开本目录后，可以使用 Android Studio 同步工程，也可以直接运行：

```powershell
.\gradlew.bat assembleRelease
```

构建环境：

- Gradle 8.11.1
- Android Gradle Plugin 8.10.1
- Kotlin 2.1.21
- JDK 17

Release 构建启用 R8 代码/资源缩减（APK 约 15–25 MB），需要 `proguard-rules.pro` 中的 kotlinx-serialization keep 规则，否则 R8 会剥离 `serializer()` 导致运行时崩溃。

签名凭据从 `local.properties`（gitignored）读取：

```properties
tellevStoreFile=.keystore/tellev-release.jks
tellevStorePassword=...
tellevKeyAlias=...
tellevKeyPassword=...
```

Release APK 输出路径：

```text
app/build/outputs/apk/release/app-release.apk
```

生成依赖/许可证报告：

```powershell
.\gradlew.bat dependencyReport
```

输出写入 `DEPENDENCIES.md`。

## 测试

单元测试位于 `app/src/test`，覆盖存储兼容、提示词引擎、provider 适配器、扩展层、regex、聊天渲染等：

```powershell
```

## 项目结构

```text
app/src/main/java/app/tellev/
├── MainActivity.kt              # 入口、角色卡导入 intent
├── TellevGraph.kt               # 依赖图：组装 provider、扩展宿主、密钥存储等
├── core/
│   ├── extension/               # 扩展宿主、slash 引擎、虚拟 API、事件目录
│   ├── guide/                   # 新手引导与更新指引解析
│   ├── i18n/                    # 多语言切换、UiStrings、生成的 S.kt
│   ├── media/                   # 会话媒体生成与媒体库
│   ├── memory/                  # 长期记忆提取、存储与检索
│   ├── model/                   # 核心数据模型
│   ├── prompt/                  # PromptEngine、宏、instruct、上下文模板、token 预算
│   ├── provider/                # ProviderAdapter 及 16+ 个具体适配器
│   ├── quickreply/              # 快速回复
│   ├── regex/                   # 角色正则应用
│   ├── security/                # Keystore、脱敏、隐私保护
│   ├── storage/                 # StDataStore、文件存储、角色卡解析、导入导出
│   ├── update/                  # 渠道锁定更新检查与下载
│   └── wechat/                  # 虚拟微信（联系人、群聊、朋友圈、手机端生成）
├── feature/                     # Compose 屏幕：about / characters / chat / creation / extensions / guide / settings / update / wechat / world
├── ui/                          # 根导航、主题
└── util/                        # 图片下采样、URI 工具
```

架构原则与各层职责详见 [docs/ARCHITECTURE.md](ARCHITECTURE.md)。
