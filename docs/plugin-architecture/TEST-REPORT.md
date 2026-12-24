# Tellev 插件架构测试与验收报告（第二轮更新）

第四轮的新增模块、模拟器记录与验证边界见 [第四轮验收](ROUND4-FIX-REPORT.md)。本页保留早期轮次的验证结果。


> 本报告严格区分：**构建通过**、**JVM 单元测试通过**、**Lint/静态仓检通过**、**Android 模拟器实机交互验证**、**物理真机验证**与**真实模型供应商验证**，绝不混用。

最新的 1.7.3 测试、包和复核步骤见[第八轮报告](ROUND8-FIX-REPORT.md)。本文件以下记录对应第二轮。

## 一、构建与静态检查（✅ 已通过）

| 检查项 | 命令 | 结果 |
| --- | --- | --- |
| Debug APK 构建 | `.\gradlew.bat :app:assembleDebug --no-daemon` | ✅ PASS (`app/build/outputs/apk/debug/app-debug.apk`, `app.tellev.debug`) |
| Android Lint | `.\gradlew.bat :app:lintDebug --no-daemon` | ✅ PASS (`Lint found no new issues`，零新增错误与提示，16KB 对齐检查通过，未扩大 baseline) |
| 更新说明校验 | `.\gradlew.bat :app:verifyUpdateGuides --no-daemon` | ✅ PASS |
| 仓库规范检查 | `py -3 tools/check_repository.py --official-debug` | ✅ PASS |
| 四语多语言校验 | `py -3 tools/i18n_consolidate.py --check` | ✅ PASS (`1844 keys, 1843 translated`，109 个 `plugins_*` 键四语全覆盖) |
| 工具脚本单测 | `py -3 -m unittest discover -s tools -p 'test_repository_checks.py'` | ✅ PASS (`5/5 OK`) |
| Git 空白检查 | `git diff --check` | ✅ PASS |
| 11 个示例插件校验打包 | `validate-plugin.mjs` + `package-plugin.mjs` | ✅ PASS (11/11 零错误打包至 `app/build/plugin-packages/*.tvplugin`) |

## 二、JVM 单元测试与回归测试（✅ 已通过）

| 测试套件 | 测试内容 | 结果 |
| --- | --- | --- |
| `ReviewRegressionTest` (4 项) | 权限重启持久化、无插件保留历史图片附件、显式切换其他官方模型供应商、`community.mini-social` 会话私聊注入 | ✅ 4/4 PASS |
| `PluginRound2ArchitectureTest` (13 项) | 权限授予/撤销重启保留、管线附件与扩展字段全保真、跨会话隔离、`chat.message.*` 强校验 `CHAT_READ`、核心服务强校验 `SERVICE_REPLACE`、撤销即时失效、跨插件调用链防提权、真正 `ON_DEMAND` 懒加载、微信不覆盖用户关闭设置、快捷回复真实经中枢与替换、长期记忆真实经中枢与替换、官方 `prompt.build` 真实宏+世界书构建、第三方 `chat.ui` 接管与分页收发 | ✅ 13/13 PASS |
| `PluginPlatformCoreTest` (5 项) | 清单校验、ZIP Slip/官方命名空间冲突拦截、双第三方修仙插件协作、流式取消与按消费者绑定、内容归属区与故障恢复 | ✅ 5/5 PASS |
| `PluginEndToEndIntegrationTest` (2 项) | 真实第三方示例提示词/模型替换、轻聊社交+消息统计+工具箱+修仙+主界面替换与恢复 | ✅ 2/2 PASS |
| `PluginPerformanceBenchmarkTest` (1 项) | 11 插件按需安装启用、20 轮热重载无重复监听、10,000 消息内存切片与内容区扫描（仅 JVM 侧） | ✅ 1/1 PASS |
| 既有核心回归测试 | `core.wechat.*`、`core.prompt.*`、`core.quickreply.*`、`core.memory.*`、`core.extension.*`、`feature.chat.*` | ✅ 全部通过（零新增失败） |

## 三、Android 模拟器真实交互验收（✅ 已通过，AVD `tellev_ui_20261001` API 34）

1. **包共存验证**：`adb shell pm list packages app.tellev` 证实 `app.tellev`（正式版）与 `app.tellev.debug` 同时存在，未清理正式版数据。
2. **不重编 APK 本地安装新插件**：通过系统文件选择器真实安装第二轮新增的 `community-keyword-memory.tvplugin`、`community-quick-reply.tvplugin`、`community-vn-chat-ui.tvplugin`（插件总数 `39 → 42`，见 `screenshots/r2-01-plugin-center-third-party.png`）。
3. **权限最小化与冷重启持久化实测**：
   - 验证 `community.vn-chat-ui` 初装默认拒绝 `character.read`、`chat.read`、`chat.write`、`service.replace`；
   - 在权限页逐项授权（`screenshots/r2-02-permissions-granted.png`）并切换 `chat.ui -> community.vn-chat-ui`；
   - 执行 `adb shell am force-stop app.tellev.debug` 冷重启后，核查 `permissions.json` 与 `profiles.json` 均完整保留，应用启动即直接由第三方 `community.vn-chat-ui` 接管聊天 Tab（`screenshots/r2-03-vn-chat-ui-after-cold-restart.png`）。
4. **第三方聊天界面 + 第三方离线模型端到端真实对话**：
   - 在 `community.vn-chat-ui` 中点击 `道渊 · 月下问道` 进入会话（`screenshots/r2-04-vn-chat-ui-live-conversation.png`）；
   - 绑定 `llm.generate -> community.offline-llm` 后，在第三方 WebView 中发送 `Round2 Plugin Chat Verify`，`community.offline-llm` 按需唤醒 Android QuickJS（32MB 内存上限）并流式返回完整带思考过程的回复（`screenshots/r2-05-third-party-chat-with-offline-llm.png`）；
   - 顺带捕获并修复了「未配置旧 OpenAI 模型名时 `ChatCompletionEvents.prepare` 提前抛错阻断第三方模型插件」的真实集成缺陷。
5. **一键恢复官方默认配置且保留数据**：
   - 在「插件中心 → 方案」点击恢复官方默认后，聊天 Tab 无缝切回原生 Compose `ChatScreen`，且刚刚在第三方聊天界面发出的消息与离线测试模型生成的回复（含可展开思考过程）100% 完整保留（`screenshots/r2-06-restored-official-chat-with-data-intact.png`）。
6. **日志检查**：`AndroidRuntime:E` 零崩溃。

## 四、尚未执行的验证项（明确标注）

- ⬜ **物理 Android 真机验证**：尚未在实体真机上执行 TTID 冷启动对比、万条消息滚动 `gfxinfo` 帧率对比及 WebView 长期内存压测。
- ⬜ **真实外部付费模型供应商验证**：未在无授权条件下使用私人 API Key 请求真实外部商业模型接口，模型路由链路基于离线测试模型插件与单元测试验证。
