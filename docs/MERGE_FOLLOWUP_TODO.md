# 合并后续待办（fork 清洗版 × 上游 2.0.1.0）

> 记录 2026-12-29 squash 合并时已确定「暂不改动、以后再处理」的事项。合并本身已通过全量单元测试。

## 1. WechatViewModel.bindTo 双状态机并存（可维护性，非缺陷）

- **现状**：`feature/wechat/WechatViewModel.kt` 的 `bindTo` 里有两套保护机制同时存在——
  - `bindingVersion`（上游 2.0）：递增版本号，快速切会话时只让最后一次生效、旧协程靠版本号自动作废；
  - `boundOnce`（fork）：一次性开关，防止启动期空会话误清数据、以及同会话不重复绑定。
- **影响**：**目前无功能问题，全量测试通过，正常运行。**只是两套逻辑管同一件事、重叠，读代码时容易混淆，边缘竞态更难推理。
- **以后怎么简化**：统一以 `bindingVersion` 为唯一"最新请求说了算"的依据；把 `boundOnce` 承担的「启动期防清空 / 同会话防重绑」用更简单、职责单一的方式表达（例如显式一个 `startupGuard`）。
- **改的时候注意**：必须重跑 `WechatSessionIsolationTest`（尤其 `a pending sync cannot change the next phone clock`）与所有涉及 bindTo 的测试，避免把当前已稳定的时序改坏。

## 2. ChatInputBar 停止键颜色（已按上游 2.0 处理）

- 停止键（AI 生成中出现的圆形按钮）在共享组件 `ChatInputBar.kt` 内，**正文剧情与微信分支剧情共用同一组件**，配色同步，没有哪一处单独不同。
- 已按「非微信以 2.0 为准」**改回上游红色**（`errorContainer` / `onErrorContainer`），撤销 fork 2026-12-27 的「品牌色 + 白方块」变体。
- 两处界面的其他差异（分支版精简：关掉图片选择/附件，只留媒体预览）保持不变。

## 已决策（无需再处理，仅留档）

- ProviderCallLog：保留 fork 版（失败时多记服务器响应体样本，排障更直观）。
- PhoneEdits 时间校验：采用 fork 的 `wxTimeKnown` 口径（`WX_TIME_UNSYNCED = Long.MIN_VALUE` 视为合法的「未同步」）。
- PhoneModuleClient：采用 `tolerantObj`，插件返回缺必需字段时明确报参数错误，不吞成空结果。
- 强调色文案 `setapp_accent_classic`：已改回上游「经典蓝」。
- `AppPreferences`：已恢复上游 ktx `edit { }` 写法（含 `getStringSet(...).orEmpty().toSet()` 的防御性拷贝）。