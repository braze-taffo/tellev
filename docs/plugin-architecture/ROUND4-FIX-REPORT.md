# 第四轮插件迁移与验收

本轮在原仓库的 `codex/plugin-architecture` 工作树中完成，基线是 `ebc7c2e`（1.7.2.1）。调试版与正式版分别使用 `app.tellev.debug` 和 `app.tellev`。保留现有原生实现、数据格式、许可证和贡献历史。没有发布或合并。

## 六个内置插件与九个服务

| 默认插件 | 中枢服务 | 用户可以调整的内容 |
| --- | --- | --- |
| `tellev.settings` | `settings.ui`、`settings.read`、`settings.write` | 设置主页、模型配置页、图片配置页可整体换用 WebView。第三方读写外观需要分别授权。 |
| `tellev.creation` | `creation.ui`、`creation.generate` | 创作入口和编辑器可替换，也能只替换生成逻辑。可为每个调用方单独选择生成服务。 |
| `tellev.compat.st` | `compat.st` | 处理安装的 SillyTavern 扩展、事件与命令。 |
| `tellev.compat.tavern-helper` | `compat.tavern-helper` | 处理角色卡与预设中的脚本及事件。 |
| `tellev.compat.mvu` | `compat.mvu` | 处理变量初始化、解析与回复更新。 |
| `tellev.compat.ejs` | `compat.ejs` | 处理模板求值与提示词注入。 |

插件中心和恢复界面由宿主保留，业务插件全部停用时仍可以恢复。官方插件随 APK 分发。用户可通过中枢切换服务、撤销授权或停用插件。切换页面提供者会释放旧页面对应的运行状态。原生创作过程使用独立的提示词、模型参数与草稿，切换提供者、撤销关键权限、停用或变更配置方案会取消正在进行的任务。用户已保存的草稿保留。

## 安装与操作

1. 首次安装保留官方默认组合。从早期插件版本升级时，已保存的权限和连接优先。打开「扩展 → 插件中心」，在对应插件上点「查看未授权的权限」审阅新增权限。没有相应授权时，部分服务可能暂时不可用。
2. 在插件中心安装本地 `.tvplugin`，检查申请的权限。要允许第三方接管服务，需授权 `service.replace`。页面另需 `ui.register`。在连接页可以更改全局提供者，也可以为声明了依赖的某个插件单独绑定。失效的绑定可以清除。
3. 设置示例 [阅读外观](../../examples/modules/appearance/) 只接管 `settings.ui`。保留官方读写服务，授权后可更改主题、字号和沉浸模式。
4. 创作示例 [创作手记](../../examples/modules/creation-notebook/) 接管 `creation.ui`。将它的 `creation.generate` 单独指定为 [创作离线测试](../../examples/modules/creation-local/)，其余调用方保留原连接。也可只绑定生成服务，继续使用原生编辑器。离线示例返回测试文本，不会访问外部模型。
5. 恢复原界面时选择对应的官方提供者，清除对第三方服务的指定。页面绑定失效会优先尝试原生页。显式指定的创作生成或兼容服务失效时停止调用，避免把数据发向其他提供者。

## 复现中修复的问题

- 原生角色脚本加载失败时，中枢曾把 `ScriptModulesFailed` 转换成一般服务错误，连续遇到坏脚本还可能误停整个引擎。现在保留原错误类型，脚本自身加载失败不计入提供者故障次数。取消、重新加载和其它脚本正常执行均有测试。
- 主数据目录扫描与插件状态写入并发时，`Files.walk` 会先读取已被替换的临时文件，再应用过滤条件。模拟器实测曾触发 `NoSuchFileException` 并显示空角色列表。现改为在进入日志目录前跳过它，识别已被原子替换的临时文件，并避免无变化时重写配置。新增并发测试在修复前失败，修复后连续写入 48 次仍保留角色、配置与正确版本号。
- 连接页原先仅为模型和图片展示单独的提供者选择。现在根据 `requires` 和 `optional` 显示选项，仍可清除已保存的失效连接。
- DSH 抽屉中同名会话难以区分，删除按钮的无障碍操作也可能落在图标上。现在同名会话显示自定义副标题，并支持按副标题搜索。删除操作和无障碍说明绑定在同一个按钮上，原有删除确认保留。
- 创作问答的自动化用例在输入自定义答案后偶现超时。模拟器触摸可正常进入下一题，日志显示自动化读取的父按钮仍缓存为禁用状态。现在点击前刷新实际按钮，再按原坐标触摸。未改变超时、输入内容或任何结果断言。该用例已连续单独通过三次。
- 后续主分支 `dc5e794` 也改动了角色脚本初始化。这里已适配其等待加载完成后再读取脚本归属的逻辑。未整体合入 1.7.2.2 的其它改动。

## 实现边界

- 官方页面仍使用 Compose，第三方页面使用 JS 和 WebView。界面替换不会取得宿主文件、模型密钥、备份或草稿目录的访问权。设置读写接口目前仅覆盖主题、强调色、界面风格、气泡透明度、字号和沉浸模式。第三方页面还不能通过这组接口复制全部原生设置操作。
- 官方 MVU 依赖角色卡的脚本运行环境。关闭兼容服务会停止相应的宿主入口和内置资源，不会修改卡片文件或扫描任意内嵌脚本。脚本替换插件按授权接收源码和上下文，不会得到原生 WebView 的令牌。
- 设计与调用约定见 [设置与 SDK](PLUGIN-SDK.md)、[创作](CREATION.md)、[脚本](COMPAT-SCRIPTS.md)、[模板与变量](COMPAT-TEMPLATES.md)。开发者可在仓库根目录用 `node plugin-sdk/tools/package-plugin.mjs examples/modules/creation-notebook app/build/plugin-packages/community.creation-notebook.tvplugin` 打包。

## 实际验证

### Android 离线操作

使用独立的 Android 14（API 34）模拟器和测试数据，未操作个人设备。调试版用于试用插件，自动化测试使用独立的 `app.tellev.mvuvalidation` 包。

- 新装时六个插件按默认组合启用，设置和 AI 创作均可打开。使用旧权限记录模拟升级，确认没有自动补发新增敏感权限。停用六个插件后，两处页面都能进入插件中心，再恢复官方组合。
- 将预置的「阅读外观」绑定到设置页，在真实 WebView 切换沉浸模式，核对持久化结果。撤销接管权限后，设置恢复为官方页面。把预置的「创作离线测试」连接到原生编辑器后，它的测试文本显示在原生对话区。
- 从系统文件选择器安装「创作手记」。授权接管和调用生成服务，未授予读取角色。通过插件中心只为手记绑定离线生成，全局生成仍指向官方插件。切换创作页面、输入文字、生成提纲并保存，结束进程再冷启动后，手记和离线结果仍可读取。用最终调试 APK 覆盖安装后，手记、离线结果和单独连接也都保留。
- 在设备测试中将临时 JS 插件打成 ZIP 安装，分别验证两类脚本的来源、命令输出、EJS 渲染和 MVU 变量初始化。撤销 `service.replace` 后检查四项服务停止路由，卸载测试插件并恢复原连接。另验证官方插件的 WebView 释放与重载，以及本地 MVU 和 Zod 对新回复的处理。
- 未用真机、付费模型或私人角色卡与预设做验收。测试中的离线回复仅用于核对路由和界面，不能评估模型输出质量或真实网络下的性能。

### 可复跑的检查

- 在仓库根目录运行 `./gradlew --offline --continue :app:verifyUpdateGuides :app:assembleMvuValidation :app:assembleMvuValidationAndroidTest :app:assembleDebug :app:testDebugUnitTest :app:compileMvuValidationAndroidTestKotlin :app:lintDebug`。构建和更新指南检查通过。1,777 项 JVM 测试全部通过，无跳过，其中 `core.plugin` 包 58 项，另有创作插件专项 4 项。Lint 无新增问题，原基线仍过滤 152 项错误和 10 项提示。
- `npm --prefix tools/mvu test` 通过 55 项。运行服务目录生成脚本后，用 SDK 逐个打包 14 个示例，核对归档清单和入口内容，用 Node 检查 17 段 JS 和 HTML 内联脚本。
- 仓库检查及 5 项对应单测、多语言检查、官方 Debug 渠道检查、APK 验签及 `git diff --check` 通过。体验包内的 APK 与 3 个示例已逐项核对文件哈希及 ZIP 完整性。

本次选择的 24 项 Android 回归在同一次运行中全部通过，无跳过。在 PowerShell 中设置 `$serial` 为专用测试模拟器编号，运行下面的设备回归。测试会生成本地角色、会话、插件和草稿数据。

```powershell
$tests = @(
    'app.tellev.core.extension.PluginRuntimeAndroidTest',
    'app.tellev.core.prompt.MvuRuntimeTest#bundledMvuAppliesPatchToNewReplyOnly',
    'app.tellev.core.extension.CharacterScriptWebViewTest',
    'app.tellev.core.prompt.WebViewTemplateTest',
    'app.tellev.ui.TopLevelNavigationAndroidTest',
    'app.tellev.JournaledStorageTest',
    'app.tellev.ui.InterfaceStyleAndroidTest',
    'app.tellev.TavernFrontendLifecycleTest',
    'app.tellev.CreationTabletAndroidTest#freeInputAndExistingOptionBothResumeVisibleQuestions'
) -join ','
adb -s $serial install -r app/build/outputs/apk/mvuValidation/app-mvuValidation.apk
adb -s $serial install -r app/build/outputs/apk/androidTest/mvuValidation/app-mvuValidation-androidTest.apk
adb -s $serial shell am instrument -w -e class $tests app.tellev.mvuvalidation.test/androidx.test.runner.AndroidJUnitRunner
```
