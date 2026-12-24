# Tellev 插件架构交接

在分支 `codex/plugin-architecture` 上继续开发。该分支从 `ebc7c2e` 建立，第七轮后合入 `master` 的 `c33205f`（1.7.3）。

## 从第七轮升级

- 微信新增 `chat.write`、`preset.read` 和 `preset.write`，分别用于写回正文、选取预设和迁移旧版微信预设。用户可以分别拒绝。迁移还需要 `settings.manage`，缺少授权时保留旧预设和未迁移状态。
- 官方插件和第三方插件都能通过 `host.panel` 打开微信和 `settings/tts`。调用者的授权决定可用功能，详见[面板权限](HOST-API.md)。微信播放与预取语音需要 `media` 和 `network`。
- 回归时检查长按重新生成能否交给已选聊天引擎、修改当前媒体配置是否影响其他配置，以及新版微信读写旧记录是否保留扩展字段。对应测试见 `ChatEngineRoutingTest`、`MediaGenSettingsStoreTest`、`SharedPluginDataTest` 和 `WechatSessionIsolationTest`。

## 第七轮进展

[第七轮验收](ROUND7-FIX-REPORT.md) 覆盖 11 个公共插槽、9 个处理阶段与 15 个事件。开发入口见 [SDK](PLUGIN-SDK.md) 和 [Skill](../../skills/tellev-plugin-developer/SKILL.md)。后续更改事件、处理阶段或插槽时请同步宿主、SDK、Skill 和示例，并运行 `node --test plugin-sdk/tools/contract.test.mjs`。原生发送和重新生成统一在最终回复保存后发出一次消息事件。直接编辑历史请保留原消息 ID。

## 第六轮进展

[本轮验收记录](ROUND6-FIX-REPORT.md) 对照了主线至 `3537761` 的角色卡显示修复。保留 `ChatTavernAdapter` 等待脚本加载后再获取运行实例的逻辑，以及 `CompatAssets` 对已停用 MVU 的拦截。长期记忆回归重点见 `MemoryRoutingTest`、`MemoryDialogAndroidTest` 和 [SDK 的记忆接口](PLUGIN-SDK.md#8-长期记忆)。

## 第五轮进展

请先读 [本轮验收记录](ROUND5-FIX-REPORT.md) 和 [宿主接口速查](HOST-API.md)。第三方通过 `host.*` 操作共享数据，业务服务仍由用户指定提供者。首次启动须提交用户选择。恢复连接不能重授拒绝过的权限。使用 `examples/modules/phone`、`workbench` 和 `postcard` 验证独立接管。请保留 `.mvuvalidation` 测试包与用户数据的隔离。

## 第四轮进展

[本轮验收记录](ROUND4-FIX-REPORT.md) 覆盖设置、创作、SillyTavern 扩展、酒馆助手、MVU 和 EJS。请区分权限、页面接管和服务接管。内置业务仍保留原生实现，替换页可使用 JS 与 WebView。旧用户升级后的新增敏感权限需要手动授权。

[第三轮](ROUND3-FIX-REPORT.md) 记录模型、聊天引擎、权限和任务取消方面的修复。

## 第二轮关键交付摘要

1. **四项独立审查回归缺陷全部修复并纳入 `ReviewRegressionTest.kt`**（权限重启持久化、无插件历史附件保真、官方不同模型供应商互切、`community.mini-social` 会话上下文注入与隔离）。
2. **权限与生命周期彻底加固**（`chat.message.*` 需 `chat.read`、`service.replace` 强制门禁、撤销即时失效、跨插件调用链防提权、Android QuickJS 显式 `setMemoryLimit(32MB)`、真正 `ON_DEMAND` 懒加载、微信插件不覆盖用户原有关闭偏好）。
3. **真实业务插件化完成**：快捷回复（`quickreply.*`）、长期记忆（`memory.*` + `PluginScope` 后台任务自动取消）、聊天界面路由接管（`chat.ui`）、官方 `prompt.build` 真实 `DefaultPromptEngine` RPC、新增 3 个可安装第三方替换插件（共 11 个 `.tvplugin` 包）。
4. **四语多语言补齐**：`_i18n/plugins.tsv` + `_i18n/translations.tsv`（109 新键全部覆盖 zh-CN/en/ja/ko，`i18n_consolidate.py --check` 零警告通过）。
5. **诚实文档更新**：详见 [ROUND2-FIX-REPORT.md](ROUND2-FIX-REPORT.md)、[MIGRATION-PROGRESS.md](MIGRATION-PROGRESS.md)、[PERFORMANCE.md](PERFORMANCE.md)、[SECURITY.md](SECURITY.md)、[TEST-REPORT.md](TEST-REPORT.md)。

## 后续接手建议

1. 设置、创作及四个兼容模块的接入与验证范围见 [第四轮报告](ROUND4-FIX-REPORT.md)。正文和模拟微信的生图路由见第五轮报告，付费模型调用与真机性能需要另行验收。
2. **真机性能与内存基线**：在实体 Android 设备上对比 `master` 与本分支的冷启动 TTID、万条消息滚动 `gfxinfo` 与反复开关 WebView 的 `dumpsys meminfo`，按需补充 `onTrimMemory` 后台空闲 WebView 回收。
3. **用户授权后的 Git 提交拆分**：按 `core/plugin` → `builtin & chat/root wiring` → `feature/plugins & i18n` → `sdk/skill/examples/docs` 合理拆分提交，保持贡献者历史清晰可追踪。
