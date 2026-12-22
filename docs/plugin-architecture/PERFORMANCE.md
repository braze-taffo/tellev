# 性能观测与资源治理报告（第二轮实测与边界说明）

> **诚实边界声明**：本报告严格区分「JVM 单元测试基准」「Android 模拟器功能与日志验证」与「真机性能对比」。JVM 端的列表切片与正则扫描耗时**不能**代表 Android Compose / WebView 真实滚动帧率（FPS），更不用于宣称已达到原生滚动性能。

## 一、本轮已落地的性能与资源治理机制

1. **真正按需加载（`ON_DEMAND` vs `EAGER` / `BACKGROUND_EVENTS`）**：
   - `PluginManager.applyProfileLocked` 不再在启动时为所有启用的第三方 JS 插件创建 QuickJS 实例。
   - 仅 `lifecycle = eager / background_events` 或声明了 `listens` 的插件在启动时创建 QuickJS 运行环境；其余 `on_demand` 插件保持 `PluginState.ENABLED`（0 个 QuickJS 实例），仅登记轻量服务占位与静态 UI 插槽，直到首次 `call` / `stream` / UI 点击 / 打开 WebView 时才按需唤醒。
2. **Android 生产环境 QuickJS 真实 32MB 内存硬上限**：
   - 经 `javap` 核实 `com.whl.quickjs.wrapper.QuickJSContext` 提供 `setMemoryLimit(int)`、`setMaxStackSize(int)` 与 `getMemoryUsedSize()`。
   - `AndroidQuickJsEngineProvider.create()` 现已显式调用 `ctx.setMemoryLimit(32 * 1024 * 1024)` 与 `ctx.setMaxStackSize(1024 * 1024)`，不再停留在空参数声明。
3. **无管线插件时零序列化开销**：
   - `PluginAwarePromptEngine` 在 `prompt.before_build` / `prompt.worldbook` / `prompt.memory` / `prompt.after_build` / `prompt.tail` 阶段均先检查 `hub.hasPipelineHandlers(stage)`；无活跃处理器时直接跳过 JSON 序列化与反序列化，既避免附件丢失也消除多余开销。
4. **独立 WebView 按需创建与离开即销毁**：
   - 独立插件页面与第三方聊天界面均在离开组合树（`DisposableEffect.onDispose`）时取消事件流、取消在途 `streamJobs`、解绑 `JavascriptInterface` 并调用 `webView.destroy()`；而 QuickJS 后台逻辑（`main.js`）继续低占用独立运行。
5. **分页历史协议（避免整库传输）**：
   - `chat.history` 服务与第三方聊天界面 `community.vn-chat-ui` 默认每次仅拉取最近 20 条消息，向上翻页按 `offset`/`limit` 增量加载；流式回复通过节流（120ms）`generation.delta` 增量推送。

## 二、JVM 基准测试实测数据（`PluginPerformanceBenchmarkTest`）

运行环境：Windows 11 JVM (`:app:testDebugUnitTest`，使用 `quickjs-kt-jvm` 执行仓库内全部 11 个真实第三方插件包)。

| 测试项 | 实测结果 | 说明与适用边界 |
| --- | --- | --- |
| 11 个真实第三方插件安装 + 按需启用 | **~1.2s**（仅 3 个监听/后台插件创建 QuickJS，8 个 `on_demand` 插件零实例） | 仅反映 JVM 侧解压校验 + 3 个 QuickJS Isolate 初始化耗时，不含 Android 闪存/ART 冷启动 |
| `community.message-stats` 连续 20 轮禁用/启用热重载 | **~1.17s**（均值 **58ms/轮**），重复事件监听器 **0** | 验证卸载清理与重载稳定性，不含 WebView 反复开关内存曲线 |
| 10,000 条合成消息内存切片（取最近 50 条）+ `ContentRegionRegistry` 独占区扫描 | **8ms**（命中 50 处 `<wechat>` 区块） | **仅测量 Kotlin 内存切片与正则扫描耗时，不代表 Android 页面滚动帧率或 WebView DOM 渲染性能** |

## 三、尚未完成的性能实测（留待真机阶段）

以下指标**尚未在物理 Android 真机上完成对比测试**，明确列为后续验收项：
- [ ] `master` 正式版 vs `codex/plugin-architecture` 真机冷启动 TTID 对比（10 次均值）。
- [ ] 10,000 条聊天消息与 200 条朋友圈在物理 Android 设备上的 `gfxinfo` 滚动掉帧率对比（原生 Compose vs `community.vn-chat-ui` WebView）。
- [ ] 反复打开/关闭第三方独立 WebView 页面 20 次后的 `adb shell dumpsys meminfo` Native/Graphics 内存曲线与 `onTrimMemory` 回收策略。
