# 第八轮验收 · 1.7.3 业务服务与插件授权

## 本轮结论

基于 `codex/plugin-architecture` 的 `b8765eb`，包含主线 `c33205f` 的 1.7.3 更新，版本码保留 58。使用原有仓库、数据模型和贡献历史。变更范围见[模块对照](MODULE-MAPPING.md)，对接方法见[插件开发手册](../../skills/tellev-plugin-developer/references/modules.md)。

| 接口范围 | 合入主线时 | 本轮 |
| --- | ---: | ---: |
| 用户能够指定提供者的标准业务服务 | 37 | 65 |
| 通过权限检查调用的宿主接口 | 12 | 15 |
| 标准事件 | 15 | 21 |
| 界面插槽 | 11 | 11 |
| 处理阶段 | 9 | 9 |

服务名共 80 个。一个插件可以同时提供多个服务。授权后可以全局选择，也可以只为微信、正文等调用方单独选择。应用安装的 JS 插件、随包原生插件都需要声明能力、启用和用户授权。标准服务需要 `service.replace`，具体读写、模型、联网和媒体另行检查。插件来源用于展示、默认排序和原有页面的故障恢复。预留 `tellev.` 名称避免外部包冒充内置提供者。

[Android 服务目录测试](../../app/src/androidTest/java/app/tellev/ui/PluginCatalogueAndroidTest.kt)在真实应用依赖图中读取 SDK 目录，检查服务名与“连接”页、可替换集合完全对应。测试安装一个没有官方身份的 JS 包，给它分配全部业务服务并逐项发起调用，另验流式分发。撤销 `service.replace` 后逐项检查该插件已退出路由。宿主服务不允许注册同名替代者。该测试证明可以接管服务入口。具体业务行为由下面的独立用例验证。

## 从原有功能到可替换服务

| 用户操作 | 生效的服务和数据边界 |
| --- | --- |
| 正文变化后同步微信，收到通知或来电 | `social.wechat.sync` 同时承接自动和手动同步，状态维护和临时世界书分别走 `social.wechat.status` 与 `social.wechat.story`。微信页面、来电层和横幅可分别选择提供者。授权的页面共用手机存档。 |
| 接听、拒接、静音、切换小窗、挂断、回放 | `social.wechat.call` 接收通话命令。自建服务可在本次操作内使用一次性凭证请求原生通话控制，旧凭证、重复提交和跨会话操作会失败。帧和背景使用资源句柄。 |
| 发送红包、转账、领取或退回 | `social.wechat.wallet` 支持初始化、余额和资产管理。官方交易在同一份最新存档上检查可用金额并记账。授权写入手机文档受版本与字段校验约束。余额是剧情数据。 |
| 角色回复、代发、朋友圈、攻略和联系人 | `social.wechat.chat`、`social.wechat.proxy`、`social.wechat.relationship` 分开选择。页面负责显示进度和消费回执。自动分析只有在记录向前推进后才继续。联系人先生成候选，再核对版本合并。时钟与头像也可单独更换。 |
| 试听音色、消息自动预生成、通话语音 | `audio.tts` 处理音色和合成，`host.audio` 负责设备播放、排队与缓存等操作。语音配置和凭据按权限管理。 |
| 微信独立 API、预设与模型 | `host.wechat` 管理配置档和预设副本。正文、微信预设回复、代发都按用户选择进入 `prompt.build` 和 `llm.generate`。模型列表使用 `llm.models`。单次请求可携带授权的临时世界书、预设及附件，不交付密钥和本地路径。 |
| 预览和删除媒体，管理 ComfyUI | `media.library.ui` 和 `media.library` 可分别替换，关闭微信仍可从正文进入。删除前重查引用和版本。`host.settings` 提供配置档、工作流、风格和轮换设置。`media.connect` 负责连接检查和查询，生成使用 `image.generate` 或 `media.generate`。 |
| 改首页、导航、角色库、世界书、扩展、设置、创作、日志和选择器 | 页面可单独换用 WebView 实现。主题、置顶、排序、列数、卡片视口、长按发送、全局悬浮组件有各自的接口。启动、指南和版本查询也能替换。安装确认仍受宿主管理。 |
| 发送正文，管理消息、候选、角色和会话 | 普通文本先经 `chat.send`，可以直接处理、拒绝，或转交原调用方的 `chat.engine` 一次。含附件、编辑目标或系统角色的请求直接进入引擎。引擎可按本次授权将命令交给共享会话。 |
| 处理开场白、正文、回复和编辑 | `chat.text.process` 在保存前接收文字与有权读取的上下文，可以同时提交局部变量变更。第三方聊天引擎委托应用写入时，按该引擎的连接执行。 |
| 读取剧情、记忆、扩展和变量 | 微信读取所选的会话、角色和历史服务。原生选择器使用用户指定的角色、世界书及预设列表。记忆的检索、整理、管理和向量计算可以分开选择。扩展管理涵盖启停、设置、正则和诊断。异步酒馆命令的全局变量、条件、增减与删除使用 `variables.get` 和 `variables.set`。 |

新增事件覆盖微信数据、通话、钱包、攻略、语音和媒体库变动。完整名字与参数见[事件手册](../../skills/tellev-plugin-developer/references/events.md)。[宿主接口速查](HOST-API.md)列出各项操作、授权和错误。

## 并发、权限和迁移

- 实际复现过两个页面同时调用同一个 JS 插件，微信撤销媒体权限后设置预览也失败的情况。中枢现在为每次调用保存独立身份、授权链和会话，跨异步等待、资源访问、进度与流式回调继续沿用。原请求结束会取消它仍在等待的下游任务。
- 按需启用插件时允许加载其他服务，遇到依赖循环会给出实际经过的插件。首次加载被打断后可重试。已显式指定的服务不可用时，连接页显示缺少的授权，避免误发给另一个服务。
- 插件配置从版本 1 迁移到 2。标准方案补入新模块，旧微信默认连接迁往对应模块。聊天页沿用旧引擎指定的记忆管理和状态服务，优先保留已经指定的页面连接。保留用户明确选择的其他提供者、既有拒绝和自定义方案。升级和恢复方法见[交接说明](HANDOFF.md)。
- 权限弹窗、凭据保管、文件与资源隔离、共享存档的冲突检查、系统安装确认、插件管理和故障恢复留在宿主。已完成的写入和已经交付的数据无法通过事后撤权收回。

## 不改主程序的复核办法

在插件中心启用示例、授予清单中相应权限，进入“连接”选择服务和提供者。只想改变某一处时指定调用方。替代插件接管原生功能时，原本的业务权限要求仍然适用。清除单独选择后会恢复全局连接。下面的示例都使用独立插件 ID 和公开接口。

### 先试一种改动

1. 在测试会话启用模拟微信，保留主页、钱包和通话服务的原连接。安装并启用 `community.phone.tvplugin`，在插件权限页核对“向界面插槽添加入口”和“调用其他插件服务”。再授权“替换已有业务服务”和“读取模拟微信数据”。该读取权限覆盖模拟微信数据，请在测试存档中试用。
2. 进入“插件中心 → 连接”，搜索 `social.wechat.incoming.ui`，将全局提供者选为“青邮 · 模拟微信”。等剧情触发来电时，核对接听页与下图。只查看来电无需授权密钥管理或联网。
3. 拒接还需写入微信。接听会触发会话操作，可能调用模型，需要额外授权读取聊天、角色和世界书以及调用模型与联网。可先拒接验证记录。试用后把同一连接切回原来的提供者。

| 复核对象 | 操作与预期 | 现场截图 |
| --- | --- | --- |
| [手机页](../../examples/modules/phone) | 选择 `community.phone` 接管微信页面。单独更换来电层，分别接听和拒接。切回原生实现后核对通话与钱包记录 | [内置接听层](screenshots/round8/phone-native.png) · [JS 接听层](screenshots/round8/phone-incoming.png) · [接通](screenshots/round8/phone-active.png) · [钱包](screenshots/round8/phone-wallet.png) |
| [媒体库与导航](../../examples/plugins/community-pocket) | 让 `community.pocket` 同时提供媒体库和底栏，从标签或悬浮组件打开相同的媒体。撤销媒体授权后重试 | [图库](screenshots/round8/pocket.png) · [组件](screenshots/round8/pocket-widget.png) |
| [首页与指南](../../examples/plugins/community-alt-shell) | 给 `community.alt-shell` 选择首页与更新指南，在第三方首页再次打开指南，切换语言 | [简中](screenshots/round8/guide-zh-CN.png) · [英文](screenshots/round8/guide-en.png) · [日文](screenshots/round8/guide-ja.png) · [韩文](screenshots/round8/guide-ko.png) |
| 针对一个调用方设置连接 | 给聊天页指定长按动作，撤销必需权限后查看缺失项。只给选角页指定过滤服务，返回角色库确认数据仍在 | [选择](screenshots/round8/connections.png) · [撤权](screenshots/round8/connections-revoked.png) · [过滤](screenshots/round8/picker-filter.png) |

下列场景使用测试包临时安装的合成插件，在应用实际的依赖、页面和存储上运行。金额仅限模拟剧情。

- [原生手机命令](../../app/src/androidTest/java/app/tellev/ui/PhoneCommandChecks.kt)从余额 2.50 开始，官方服务改到 3.00。JS 服务收到 7.00 后有意写入 7.25。撤权后尝试改到 9.00，存档保持 7.25。换回官方服务设为 8.00，再撤销官方存储权限，尝试改到 11.00 仍为 8.00。此用例还检查不授予联网权限时，离线模型只处理一次原生微信的回复请求。
- [手机、媒体与插槽](../../app/src/androidTest/java/app/tellev/ui/PluginSlotsAndroidTest.kt)验证正文触发手机同步、两套来电界面、[外部通话提供者](screenshots/round8/phone-external.png)、重复提交被拒绝、头像和时钟、授权后预览生图结果及 11 个公共插槽。关掉微信页面不会连带删除媒体。
- [双插件会话与记忆](../../app/src/androidTest/java/app/tellev/ui/ChatTextChecks.kt)停用官方聊天引擎，给独立 JS 引擎单独连接另一个 JS 文本处理器。正文页面创建会话，选择柏宝书式记忆，再编辑开场白。处理器检查请求的上游名单。会话和记忆档案分别读回，验证消息正文与两次变量写入。[页面结果](screenshots/round8/delegated-text.png)
- 接着长按发送键，选择重新生成。JS 引擎通过中枢分两次发送[预览](screenshots/round8/stream-draft.png)，确认磁盘仍是原文后再提交 `message.swipe`。[新回复显示为 2/2](screenshots/round8/stream-saved.png)。重新选择第一条，核对存档中仍保留两个版本。JVM 另测取消、重复发送、回执缺失、旧版本写入、拒绝与撤权。接收方暂停时同步发送 600 段文字，确认队列溢出会返回明确错误。
- [平板创作问答](../../app/src/androidTest/java/app/tellev/CreationTabletAndroidTest.kt)复现连续两次提问时键盘挤掉下一题。提交自定义答案后清理焦点，视图跟随问题内容，再点选已有选项。两次回答均记录成功。[完成截图](screenshots/round8/tablet-03-question-completed.png)

## 复核命令

在仓库根目录执行。Android 构建前先将示例放进测试 APK 的资产目录。日常应用包不包含这些测试包。Node 测试读取 JVM 测试生成的 `app/build/compat-host.html`。

```powershell
node --check examples/modules/phone/phone.js
node plugin-sdk/tools/package-plugin.mjs examples/modules/phone app/build/mvu-fixtures/community.phone.tvplugin
node plugin-sdk/tools/package-plugin.mjs examples/plugins/community-pocket app/build/mvu-fixtures/community.pocket.tvplugin
node plugin-sdk/tools/package-plugin.mjs examples/plugins/community-alt-shell app/build/mvu-fixtures/community.alt-shell.tvplugin
node plugin-sdk/tools/package-plugin.mjs examples/plugins/community-mini-social app/build/mvu-fixtures/community.mini-social.tvplugin
node plugin-sdk/tools/package-plugin.mjs examples/plugins/community-story-markers app/build/mvu-fixtures/community.story-markers.tvplugin

.\gradlew.bat --console=plain --max-workers=3 :app:verifyUpdateGuides :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:compileMvuValidationAndroidTestKotlin :app:assembleMvuValidation :app:assembleMvuValidationAndroidTest
npm --prefix tools/mvu ci --offline --no-audit --no-fund
npm --prefix tools/mvu test
node skills/tellev-plugin-developer/scripts/generate-service-catalog.mjs
node --test plugin-sdk/tools/contract.test.mjs
npm exec --offline --yes --package=typescript@5.9.3 -- tsc --strict --noEmit --lib ES2021,DOM plugin-sdk/tools/contract.types.ts
py -3 -m unittest discover -s tools -p test_repository_checks.py
py -3 tools/i18n_consolidate.py --check
py -3 tools/check_repository.py --base (git rev-parse HEAD) --official-debug
# 用 Android SDK Build Tools 36.0.0 检查调试包，按本机 SDK 位置设置 $sdkRoot
$apk = 'app/build/outputs/apk/debug/app-debug.apk'
& (Join-Path $sdkRoot 'build-tools/36.0.0/apksigner.bat') verify --verbose $apk
& (Join-Path $sdkRoot 'build-tools/36.0.0/aapt.exe') dump badging $apk
git diff --check
git status --short --branch --untracked-files=all
git diff --cached --stat
```

离线安装和类型检查使用已缓存的依赖。另用 Skill 开发工具的 `quick_validate.py` 检查 `skills/tellev-plugin-developer`。

在独立的 API 34 测试环境安装 `app/build/outputs/apk/mvuValidation/app-mvuValidation.apk` 和 `app/build/outputs/apk/androidTest/mvuValidation/app-mvuValidation-androidTest.apk`。使用新的模拟器或测试快照，按组从空白验证环境开始，不要清空个人设备。测试内首次授权只在验证包提交，使用产品提供的权限确认接口。将 `$serial` 设为测试模拟器的序列号。

```powershell
$runner = 'app.tellev.mvuvalidation.test/androidx.test.runner.AndroidJUnitRunner'
$ui = 'app.tellev.ui.PluginSlotsAndroidTest,app.tellev.ui.TopLevelNavigationAndroidTest,app.tellev.ui.InterfaceStyleAndroidTest,app.tellev.ui.InterfaceStyleStreamingAndroidTest,app.tellev.ui.LocaleResourcesTest,app.tellev.ui.UpdateGuideAndroidTest,app.tellev.ui.PluginCatalogueAndroidTest'
$compat = 'app.tellev.core.extension.PluginRuntimeAndroidTest,app.tellev.MemoryDialogAndroidTest,app.tellev.core.extension.CharacterScriptWebViewTest,app.tellev.core.prompt.WebViewTemplateTest,app.tellev.core.prompt.MvuRuntimeTest#bundledMvuAppliesPatchToNewReplyOnly,app.tellev.WechatInjectionPreviewTest,app.tellev.core.tts.TtsAudioPlayerAndroidTest,app.tellev.WechatPhoneAndroidTest,app.tellev.TavernPanelSizingTest,app.tellev.TavernPanelInputShimTest,app.tellev.TavernMixedRenderingTest#mixedCardsRenderLogsAndInheritReadableLightAndDarkColors,app.tellev.TavernScrollRegressionTest,app.tellev.TavernFrontendLifecycleTest'
$tablet = 'app.tellev.CreationTabletAndroidTest#multiWorldBooksAndCastUseVisiblePickerAndSurviveReopen,app.tellev.CreationTabletAndroidTest#savedCardDetailCanChangeAndClearCastThroughUi,app.tellev.CreationTabletAndroidTest#worldCardWorkflowUsesUiAndExportsEmbeddedBook,app.tellev.CreationTabletAndroidTest#freeInputAndExistingOptionBothResumeVisibleQuestions,app.tellev.NovelAiRelayTabletAndroidTest'
adb -s $serial shell am instrument -w -e class $ui -e packagedExample true -e captureRound8 true $runner
adb -s $serial shell am instrument -w -e class $compat -e packagedExample true -e captureRound8 true $runner
# 平板组使用 1200 × 1920、240 dpi。前两组使用 1080 × 2340、440 dpi。
adb -s $serial shell am instrument -w -e class $tablet -e packagedExample true -e captureRound8 true $runner
```

## 本地验证结果

| 项目 | 结果 |
| --- | --- |
| JVM 完整套件 | 214 组共 2,260 项，失败、错误和跳过均为 0。其中 `core.plugin` 158 项，`RoundEight*` 16 组 47 项。后两组是总数的子集。 |
| Android 14 模拟器 | 共选跑 62 项。手机页面、连接、授权和目录 23 项，兼容脚本、记忆、微信、语音和卡片 34 项，平板创作与生图设置 5 项。均通过。使用 `mvuValidation` 验证包，本次仅运行上面列明的设备用例。 |
| 酒馆助手、MVU 和桥接脚本 | 55 项通过，跳过 0 项。 |
| SDK 与 Skill | 6 项契约检查通过。严格 TypeScript 检查及独立 Skill 结构校验通过。对照模块表、SDK、Kotlin 和开发手册，65 个业务服务均能对应。 |
| 资源与仓库 | 6 项 Python 测试、四语资源同步、更新指南、仓库和正式渠道 Debug 包检查通过。资源表共 2,450 项，按项目约定有 2,449 项翻译。 |
| 构建 | 生成 Debug、验证应用和验证测试三个 APK。Debug 包为 `app.tellev.debug`，`1.7.3-debug`，版本码 58。包内清单和 v2 调试签名核验通过，未混入 MNN 组件、示例插件或测试目录。 |
| Android Lint | 未发现新增问题。沿用原基线，已有 152 个错误和 9 条提示被过滤，另有 1 条旧记录未再出现。没有改动基线。 |

### 复测说明

- 资源同步首次复核发现，界面有新增的生图连接、记忆向量化和文本处理三项名称，按名称查找的索引未同步。用 `py -3 tools/i18n_consolidate.py` 重新生成，再运行 `--check`。目录测试对每个服务同时检查可显示的文本、资源 ID 和离线回退。
- 复核 DSH 会话切换时，有一次界面测试仍停留在原来的会话。测试工具现会刷新控件缓存并点击当前节点，保留原有断言，额外核对会话 ID 和抽屉关闭状态。
- JVM 进程收尾时有 `Cannot get jni env because the vm is not cached` 提示。已在仅用于 JVM 测试的 `quickjs-jvm.jar` 中定位到该文本。Android APK 使用另一套 QuickJS 库，未在包内原生库找到该文本。未关闭提示。
- 比对了测试 APK 内的 5 个插件包及 SDK 目录。内容与本次从示例源码生成的文件一致。报告中的 18 张图来自同一轮的模拟器测试，时间及示例名称会随测试不同而变化。

## 适用范围

- “可替换”指用户在应用里授权、选定提供者，调用方按中枢连接收发请求，并且撤权后不能继续使用对应接口。测试覆盖 65 个业务服务的提供者选择、调用与撤权。不同提供者的界面、功能完整度、模型质量和速度仍由各自实现决定。
- 官方 Kotlin 模块随 APK 分发。原有 Compose 组件、宏与脚本求值、本地文件和设备对象仍可在内置实现中使用。中枢选择内置实现时，可在权限检查后使用进程内对象，避免反复序列化长聊天、大图和音频。外部插件通过 QuickJS、WebView、标准服务、资源句柄和受控操作实现功能，不能加载任意原生类或接管宿主权限弹窗。目前没有把每个 Kotlin 类转换成可单独卸载的 JS 文件。
- 选择列表服务可以筛选、排序已有角色、预设和世界书。变更原始资料需要调用授权写入接口。局部选择不会修改底层资料。同步宏展开仍在当前执行环境中进行，异步全局变量服务和消息存储前的处理可以替换。
- 验证未使用个人存档。用户可见文本、联系人、余额、通话、卡片与图片均为合成测试数据。模型、TTS 和媒体使用离线服务、测试数据或本机回环服务。没有验证真实供应商的音质、网络表现、真机硬件、正式签名升级或发布。
