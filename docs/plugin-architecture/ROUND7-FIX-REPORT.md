# 第七轮验收记录

本轮沿用 `codex/plugin-architecture` 分支第六轮提交 `f93e7c6`，没有修改版本号、签名、升级渠道或正式版包名。调试版为 `app.tellev.debug`。请使用这一轮构建复验，版本号无法区分同版本的旧试验包。

## 交付内容

| 方向 | 这次可用的行为 | 主要复验入口 |
| --- | --- | --- |
| 11 个界面插槽 | 导航、设置、浮层、角色详情、聊天头部、背景、输入区两组按钮、消息前后和长按菜单。支持清单声明与动态注册，按钮按用户权限取得上下文 | `PluginSlotsAndroidTest`、`PluginContractTest` |
| 9 个处理阶段 | 发送前、正则处理后、回复首次保存后、纯文字展示，以及提示词构建前、世界书、记忆、构建后和尾部。可按优先级和用户指定顺序组合 | `PluginChatFlowTest`、`PluginContractTest` |
| 15 个事件 | 消息保存、编辑、删除，会话切换与删除，角色变化，生成开始、更新和结束，插件装卸与启停，配置变更和应用内通知 | `PluginEventDeliveryTest`、`PluginChatFlowTest`、`PluginSdkExamplesTest` |
| 开发工具 | TypeScript、清单规则、SDK 和 Skill 校验脚本、独立示例。自动检查 Kotlin 常量、类型、目录、文档和示例是否一致 | `plugin-sdk/tools/contract.test.mjs`、`contract.types.ts`、`PluginSdkExamplesTest` |

[SDK](PLUGIN-SDK.md) · [开发 Skill](../../skills/tellev-plugin-developer/SKILL.md) · [插槽说明](../../skills/tellev-plugin-developer/references/ui.md) · [事件与管线](../../skills/tellev-plugin-developer/references/events.md)

## 验收重点

- 故事标记是独立插件，清单中声明十项，再由脚本动态注册一项。经典和 DSH 输入框按光标插入或替换选区，不代替用户发送。菜单、按钮与通知可打开隔离的插件页面。
- 正文处理需要 `chat.read` 和 `chat.write`，五个提示词阶段需要 `prompt.modify`。重新生成保留历史候选，只对最终回复发一次保存通知。坏数据、回调故障或处理中撤权均保留上一份有效内容。展示阶段不会改写存档，插件提供的文本不当作可执行网页。
- 聊天、生成和角色事件按权限过滤。点击动作在等待脚本时撤权，宿主丢弃过期结果。WebView 刷新后重新过滤入口参数。横幅事件只含发出插件 ID 和通知 ID，正文与会话不会随事件公开广播。
- `host.conversation` 支持用上次写入返回的版本号继续编辑。旧版本、缺少确认和写入失败都不会广播成功。酒馆接口整段保存保留已有消息标识。角色级联删除只通知已删除的会话。
- 每个插件独立排队。一次提交删除 256 条消息可逐条接收。慢处理器遇到 300 个连续流式快照会收到最新值和结束通知。实时事件没有历史重放，持续积压超过 128 批时允许淘汰旧通知，插件应按需重新读取持久状态。
- 新安装包和动态注册检查插槽、动作、目标页面与权限声明。已安装旧包仍可被识别和管理，新增声明问题作为警告。禁用、更新和卸载会释放原实例注册的入口与处理器。
- 使用应用内横幅，需应用仍在运行。原生界面和默认引擎提供上述处理时机。第三方自建 WebView 和完全替换的聊天引擎负责内部布局与业务流程。

## 验证结果

- `verifyUpdateGuides`、`testDebugUnitTest` 和 `assembleDebug` 成功。172 个 JVM 测试类共 1,816 项全部通过，零跳过。新增的四个测试类覆盖 14 个用例。测试直接读取 Skill 的示例脚本，在 QuickJS 中激活并执行。
- MVU 与酒馆兼容测试 55 项全部通过。SDK 契约测试 4 组通过，TypeScript 5.9.3 严格检查通过。Kotlin 源码再生成的目录含 49 个服务、15 个事件、11 个插槽和 9 个管线阶段。
- 使用 SDK 与 Skill 两套命令各自校验、打包了 18 个示例和 3 个模板。逐个检查 ZIP 目录和解包后的字节，内容与源文件一致。26 段 JavaScript 及内嵌脚本通过语法检查。
- Python 仓库检查器测试 5 项通过。翻译资源一致性与官方调试渠道检查通过。`git diff --check` 无问题。
- 调试 APK 版本 `1.7.2.1-debug`，版本码 54。`apksigner verify` 验证通过，签名证书和第六轮调试包一致。
- `assembleMvuValidation`、`assembleMvuValidationAndroidTest`、`lintDebug` 成功。原有 Lint 基线不变。主应用和验证应用未打入测试专用插件或本地模型资源。
- 在隔离 Android 14 模拟器上完成 34 项原有测试。覆盖真实 Android QuickJS、WebView、记忆进度、兼容引擎替换、滚动、MVU、角色脚本、导航、日志存储、两种界面、前端生命周期及创作。该组为挑选的相关用例。
- 模拟器先安装并启动第六轮调试包，再用 `adb install -r` 覆盖为第七轮。安装成功，首次安装时间保持不变，升级后主 Activity 正常进入插件授权页。未验证跨签名安装、正式版升级或历史用户存档迁移。
- 新增的 `PluginSlotsAndroidTest` 在同一模拟器连续三次通过。第一次安装 SDK 打出的两个 `.tvplugin`，后两次从公开示例源码现场打包。核对过测试 APK 内的包及源码，均与交付文件逐字节一致。三次为同一综合用例的重复验证。
- 综合用例逐个操作 11 个插槽，验证长按菜单、经典界面光标处插入、DSH 选区替换、原始存档和画面差异、撤权后清除页面上下文、动态授权提示词处理及从轻聊社交通知回到正确会话。
- 复跑时曾在切换页面期间误点同名角色卡，另有一次 Android 无障碍树返回旧草稿而截图已正确替换文字。测试现等待页面及选区稳定并刷新节点，继续精确核对替换后的整段草稿。

## 复验命令

在完整工作树根目录执行。先跑 JVM 测试以导出 MVU 所需的宿主文件。

```powershell
.\gradlew.bat :app:verifyUpdateGuides :app:testDebugUnitTest :app:assembleDebug
.\gradlew.bat :app:assembleMvuValidation :app:assembleMvuValidationAndroidTest :app:lintDebug
npm.cmd --prefix tools/mvu test
node skills/tellev-plugin-developer/scripts/generate-service-catalog.mjs
node --test plugin-sdk/tools/contract.test.mjs
tsc --strict --noEmit --lib ES2021,DOM plugin-sdk/tools/contract.types.ts
py -3 -m unittest discover -s tools -p test_repository_checks.py
py -3 tools/i18n_consolidate.py --check
py -3 tools/check_repository.py --base f93e7c6 --official-debug
git diff --check
```

界面测试使用隔离的 `app.tellev.mvuvalidation` 和配套测试 APK。默认从测试资源中的公开源码构建插件。若要验证发布给开发者的包，先用 SDK 把 `community-story-markers` 和 `community-mini-social` 分别打至 `app/build/mvu-fixtures/community.story-markers.tvplugin` 与 `app/build/mvu-fixtures/community.mini-social.tvplugin`，再构建测试 APK。安装两份验证 APK 后运行以下指令。只测内置测试源码时去掉 `-e packagedExample true`。

```powershell
adb shell am instrument -w -e class app.tellev.ui.PluginSlotsAndroidTest -e packagedExample true app.tellev.mvuvalidation.test/androidx.test.runner.AndroidJUnitRunner
```

使用临时角色、会话、模拟模型和独立模拟器。没有使用生产用户数据、真实模型服务、实体手机或正式版签名做验证。未推送或发布。
