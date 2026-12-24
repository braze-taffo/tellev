# 第六轮修复与验收

本轮在 `codex/plugin-architecture` 的第五轮提交 `bed3b77` 上继续开发。显示行为对照主线 `3537761`（1.7.2.3）。保留插件权限、用户连接选择、原始提交历史和现有发布配置。调试包仍使用 `app.tellev.debug` 和 `1.7.2.1-debug`。

## 对照结果

| 检查 | 修复前 | 第六轮 |
| --- | --- | --- |
| 补建三轮对话，每次模型响应等 11 秒 | 30.014 秒超时，仅存 2 条，状态停在第 3 段 | 两次分别用时 33.158 秒和 33.261 秒，均存入 3 条，状态为就绪 |
| 从存档读取三条摘要 | 每条在磁盘上有 2 个消息编号，界面收到 0 个 | 三条都能对应原来的两条消息 |
| 从第五轮中断的位置重试 | 尚有 1 条待处理 | 只请求 1 次补齐缺失摘要。再次重试已完成的存档，新增请求为 0 |
| 建立向量 | 随摘要生成的两个向量都没报告进度 | 首次生成和手动重建都报告第 1 条和第 2 条 |
| 第三方调用 | 后台 JS 收不到进度。WebView 强制使用 30 秒 | JS 和页面都能收到本次调用的进度。页面在服务完成前就收到了更新，实际超时参数为 300 秒 |
| 角色卡图标 | 缺少本地样式表和字体 | 本地加载三套 Font Awesome 字体。禁用脚本兼容服务时图标仍可用，已关闭的 MVU 脚本继续被拦截 |
| 可滚动的角色卡 | 滚动页绘制检查超过 15 秒仍未满足条件 | 可滚动时关闭背景模糊，内容收起后恢复。保留按钮原有的普通滤镜 |
| 按屏幕高度布局的开场白 | 高度实测为 0 | 360 dp 容器里的 90vh 内容达到预期的 324 CSS 像素（允许 2 像素测量差），列表可滚动，按钮可点中 |

慢回复对照使用同一份合成数据和本地延迟模型。固定三轮一问一答，选择按角色回复整理的模式。补建后从 `memory.status` 回读并逐一比对当前会话的 6 个消息编号。每次只等 20 毫秒的对照组也保存了 3 条。测试耗时仅用于复现原来的整批超时。

## 行为和兼容性

- 中枢对 `memory.record` 及 `memory.manage` 的补建、重试、恢复和重建向量按进度计时。默认连续 5 分钟没有非空进度才超时。普通 RPC 仍默认 30 秒，显式超时保持为整次调用的上限。单次模型请求的限制仍生效。
- 用户切换会话后，旧任务不能把进度或摘要写到新会话的界面。取消调用、撤销权限和服务超时有各自的错误处理。内置和第三方服务的进度接口见 [插件 SDK](PLUGIN-SDK.md#8-长期记忆)。
- 摘要通过 `sourceIds` 传递来源，界面按当前会话取原文，无需重复传输原文或向量。旧版单条 `sourceMessageId` 仍可用。用户手动修改后清除公开来源。找不到原消息的自动摘要显示来源不可用。存档无需转换。
- 移植主线 `dc5e794`、`43522d1` 的相关显示修复。保留等待脚本加载后再读取运行实例的已有实现。字体、样式和授权文件与对照主线逐字节一致。
- 首次全量运行有 1 项失败。会话管理测试释放主线程时，后台读写尚未退出。后面的流式文字测试捕获了遗留异常。两组测试联合复跑，改动前 8 轮有 7 轮出现后台异常。现在清理时等待 ViewModel 协程退出，连续 12 轮均正常。所有原有断言保留。

## 验证范围

| 环境 | 结果 |
| --- | --- |
| JVM | 共 1,802 项通过，含主线 152 个测试类的 1,715 项及插件分支新增的 87 项。无失败或跳过 |
| Android | 在隔离的 API 34 模拟器通过 34 项，覆盖真实 WebView、QuickJS、记忆管理窗口、脚本、模板、导航、存储、界面切换和创作问答。另用简中、英、日、韩分别核对窗口中的三种来源显示 |
| JavaScript 与脚本 | 55 项 MVU 测试及 5 项仓库工具测试通过。四语资源生成结果一致 |
| 插件开发 | TypeScript 严格检查通过。两套校验器均接受 17 个示例插件，17 个安装包内 39 个文件与源码一致 |
| 构建 | Debug、隔离验证包和对应测试包构建成功。Debug 的包名、签名和 ZIP 内容已核验，无 MNN 推理库或转换资源。全新安装后冷启动进入插件权限选择页。Lint 无新增问题，原基线中的 152 个错误和 10 条提示仍保留 |
| 真实模型 | 桌面 JVM 通过记忆服务向 DeepSeek 发出 1 次合成对话请求，HTTP 200，接口报告 256 个 token。3 条记录均保留两条来源，重新读取结果一致，约定的时间和地点正确 |

本轮未在实体手机上做长时间性能测试。没有使用用户存档或在线账号验收语音识别、图片视频生成、完整制卡与微信自动回复等流程。上述结果仅覆盖表内场景。

## 复验入口

在仓库根目录用 PowerShell 运行以下命令。JVM 套件会生成后续 MVU 测试需要的宿主文件。

```powershell
.\gradlew.bat :app:verifyUpdateGuides :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleMvuValidation :app:assembleMvuValidationAndroidTest
npm.cmd --prefix tools/mvu ci
npm.cmd --prefix tools/mvu test
py -3 -m unittest discover -s tools -p test_repository_checks.py
py -3 tools/i18n_consolidate.py --check
py -3 tools/check_repository.py --base (git rev-parse bed3b77) --official-debug
git diff --check
```

- `MemoryRoutingTest` 用虚拟时间覆盖长任务推进、停滞、显式截止时间、取消和撤权，用真实文件存储检查来源和会话隔离。`MemoryFeatureTest` 用本地 HTTP 服务检查向量进度。
- `PluginRound2ArchitectureTest.memoryRealPluginizationAndThirdPartyReplacement` 安装实际示例插件，检查手动纠正、去重和回读。
- 隔离包使用 `app.tellev.mvuvalidation`。用 AndroidJUnitRunner 运行 `MemoryDialogAndroidTest`、`PluginRuntimeAndroidTest` 和 `TavernScrollRegressionTest` 可复验本轮核心界面行为。记忆对话框的截图仅在传入 `-e captureMemory true` 时保存到验证包缓存。
