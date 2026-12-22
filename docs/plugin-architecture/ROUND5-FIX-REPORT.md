# 第五轮插件授权与替换验收

## 范围

在现有仓库的 `codex/plugin-architecture` 工作树继续修改，保留 `ebc7c2e` 及之前的贡献历史。调试版仍为 `app.tellev.debug` 1.7.2.1-debug，versionCode 54。未变更发布渠道、正式签名、版本或迁移用户存档。

**插件身份不决定权限。** 内置与外部插件都要声明能力并取得用户授权，用户分别选择连接和权限。编译进应用的 Kotlin/Compose 仍负责原生界面和适配器。外部 JS 使用 QuickJS、WebView 和 [12 个受控宿主接口](HOST-API.md)。两者可以提供同名业务服务和使用共享数据。主程序仍负责授权、恢复、设备交互、凭据和运行时管理。这里的同等能力限定在公开业务接口，不能由外部包加载任意 Kotlin、访问宿主文件目录或获得用户密钥。

## 已交付

| 场景 | 实现及约束 |
| --- | --- |
| 首次启动、升级和恢复 | 默认仅授予清单中声明的 `storage`、`events`、`service.call` 和 `ui.register`。其余权限由用户确认。升级保留旧决定。恢复连接不会覆盖拒绝记录。首次拒绝后可从恢复页重新选择。 |
| 业务服务与委托 | 核心服务提供者均需 `service.replace`。调用时检查上游授权和所选提供者。切换连接、停用或撤权会中止失效调用，前台请求另绑定页面实例。已产生的外部费用和完成的写入无法靠撤权撤销。 |
| 创作与设置 | `community.workbench` 接管 `creation.ui` 和 `settings.ui`。与内置编辑器共享草稿、版本、角色库和外观。控制面板按实际授权显示。创作使用独立生成服务，继续与聊天预设和提示词引擎分开。 |
| 微信与媒体 | `community.phone` 接管 `social.wechat.ui`，在当前会话管理联系人、消息和头像。用户可让它单独选用 `community.postcard` 的 `image.generate` 服务。正文联动取决于所选页面、微信总开关及读微信、读聊天、修改提示词等授权。 |
| 开发资料 | `plugin-sdk`、`skills/tellev-plugin-developer` 和 `examples` 已同步。目录有 49 个服务名，其中 12 个是宿主操作，另有 15 个事件、11 个插槽、9 个管线阶段。33 种权限。`host.*` 仅允许调用，禁止插件注册。 |

## 实际走过的路径

以下截图和运行记录放在验收包中。全部使用隔离 API 34 模拟器及合成数据。

1. 从第四轮调试 APK 覆盖升级。升级前 35 个内置插件的启用状态和连接配置在升级后保持一致。原先拒绝的聊天引擎事件权限、新拒绝的网络权限均未开启。另用验证包首次启动，全部取消后进入恢复页，重新选择进入主页。
2. 使用 Android 文件选择器安装三个包。三者的网络权限均保持关闭。设定页面连接，分别关闭 `tellev.settings`、`tellev.creation` 和 `tellev.wechat`，重启仍能使用选中的页面。受控面板能打开，未授权的设置项保持隐藏。
3. 在第三方页面创建 Rowan，在原生编辑器补充性格与场景。用旧版本提交，提示冲突。另存和发布 Rowan II 后，无需重启即在角色列表看到两张卡，原稿附加字段保留。第三方将字号改为 19，原生外观页读取相同值。取消剪贴板请求，用文件选择器导出文本并回读一致。
4. 在青邮创建 Mira 和本地消息，只为青邮绑定山色。原生微信与第三方均能展示同一条消息和离线头像。未开会话时提示先选对话。撤销微信读取后，页面仍能显示，数据和完整微信面板调用被拒。重新授权后原记录恢复。
5. 青邮从 1.0.1 升级到 1.0.2，新增的 `prompt.modify` 保持关闭。以测试专用的离线 JS 提供者检查模型实际收到的 `messages`。对相同输入依次允许、撤销、恢复该权限，测试标记出现、消失、再次出现。该提供者只回报有无标记，不回显消息，不包含在试用包中。见 `story-probe-3.png`。
6. **真实供应商单独验收**。在电脑端用独立 JVM 测试入口、生产中枢和 DeepSeek 适配器，模型为 `deepseek-v4-flash`。以内置聊天引擎身份、安装的外部 JS 插件身份各提交同一短合成请求，每次最多输出 128 token。两次 HTTP 200，均返回预期 `OK`。外部插件只收到 `model`、`providerId`、`text`。授权前和撤销 `llm.invoke` 后的调用均被拦截，实际网络请求总数为 2。该测试没有把用户数据发给模型，日常测试不访问真实供应商。见 `deepseek-test.txt`。

## 验证记录

在 Windows 工作树根目录执行。设备测试使用独立的 `app.tellev.mvuvalidation`，按 [第四轮设备命令](ROUND4-FIX-REPORT.md) 选择同一批类与方法。`PluginRuntimeAndroidTest` 新增从真实 QuickJS 插件调用配置、独立 WebView EJS 和微信接口的授权回归。

| 检查 | 结果 |
| --- | --- |
| `.\gradlew.bat --offline --continue :app:verifyUpdateGuides :app:assembleMvuValidation :app:assembleMvuValidationAndroidTest :app:assembleDebug :app:testDebugUnitTest :app:compileMvuValidationAndroidTestKotlin :app:lintDebug` | 通过。JVM 1,796 项，含 `core.plugin` 77 项，零失败、零跳过。Lint 无新增问题，原基线仍过滤 152 个错误和 10 条提示。 |
| `adb install -r` 后运行 `am instrument` | 25 项选定 Android 回归通过。 |
| `npm.cmd --prefix tools/mvu test` | 55 项通过。 |
| `py -3 -m unittest discover -s tools -p test_repository_checks.py` | 5 项通过。 |
| `py -3 tools/check_repository.py` 及 `--official-debug`、`py -3 tools/i18n_consolidate.py --check`、`git diff --check` | 通过。 |
| `node skills/tellev-plugin-developer/scripts/generate-service-catalog.mjs`、TypeScript 5.9.3 `tsc --strict --noEmit --lib ES2021,DOM` | 通过。SDK 权限集合与客户端一致。 |
| Node 语法检查、两套校验器、`package-plugin.mjs`、ZIP 文件及源文件逐项比较 | 17 个插件包通过。文档最小示例通过，声明提供 `host.settings` 的反例均被拒绝。 |
| `apksigner verify --verbose` 和 `aapt dump badging` | 调试签名校验和包名校验通过。 |

验证中还修复了原生列表未实时刷新、过期草稿错误不可读、无会话时误用默认手机、已移除的引擎与未配置引擎共用错误提示的问题。聊天生图保留原测试断言。首次 Lint 在同步编辑文件时报告一处缩进问题，稳定源码完整重跑通过，未调整基线。

## 边界

未做实体手机性能与长期压力测试、真实语音识别、付费图片或视频生成、在线全流程制卡及微信回复验收。真实 DeepSeek 调用覆盖桌面 JVM 的短文本生成链路。模拟器上的正文权限切换使用离线检测插件。第三方示例展示关键路径，复杂编辑功能可调用宿主受控面板。没有发布、推送或合并。
