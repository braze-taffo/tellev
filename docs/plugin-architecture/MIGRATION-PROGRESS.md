# Tellev 插件迁移进度

## 第八轮

当前版本的逐项边界、验收和未覆盖场景见[第八轮报告](ROUND8-FIX-REPORT.md)。[模块映射](MODULE-MAPPING.md)记录实现落点，[开发手册](../../skills/tellev-plugin-developer/references/modules.md)记录调用契约。

| 模块 | 已接入中枢的业务 | 宿主职责 |
| --- | --- | --- |
| 启动和页面 | 指引、版本检查、标签、资料库、编辑器、角色选择、日志、悬浮页 | 活动窗口、权限和恢复入口、安装确认 |
| 正文和微信 | 聊天指令、卡片布局、提示词快照、正文同步、钱包、攻略、视频通话、代发 | 共享存档、版本冲突、附件授权、切换会话时隔离写入 |
| 模型和媒体 | 模型查询、文本生成、音色与合成、媒体库、配置档和工作流 | 凭据、资源句柄、播放设备、文件引用检查 |
| 旧扩展 | 管理与设置、正则编辑、脚本和模板服务 | 权限弹窗、运行时对象和兼容性校验 |

## 第四轮快照

以下状态记录仅用于回溯当时的工作。

> 本表严格区分五个真实阶段，绝不把「清单登记」混同为「业务已插件化」：
> - **清单登记**：已具备标准 `PluginManifest` 并在插件中心可见
> - **实际经中枢调用**：真实生产业务路径已通过 `PluginHub` 路由（非绕过中枢直接调 Kotlin 实现）
> - **独立启停生效**：在插件中心禁用后，对应功能入口与后台任务真正停止且不影响其余核心业务
> - **第三方真实替换**：已有独立可安装的 `.tvplugin` 第三方 JS 插件接管同一服务，且切回官方后原数据完整保留
> - **单测 / 模拟器验收**：已有实质业务结果断言单测与/或模拟器实测证据

| 模块 / 插件 ID | 清单登记 | 实际经中枢调用 | 独立启停生效 | 第三方真实替换 | 验收状态 | 现状说明 |
| --- | :---: | :---: | :---: | :---: | --- | --- |
| `tellev.shell` (`app.home`) | ✅ | ✅ | ✅ | ✅ (`community.alt-shell`) | JVM 单测 + 模拟器实测 | 支持完整替换主界面；全部主界面失效自动进入原生 `RecoveryScreen` |
| `tellev.chat-ui` (`chat.ui`) | ✅ | ✅ | ✅ | ✅ (`community.vn-chat-ui`) | JVM 单测 + 模拟器实测 | 第二轮已接入 `TellevRoot` 真实聊天路由，支持第三方 WebView 聊天页接管与真实收发 |
| `tellev.prompt-engine` (`prompt.build`) | ✅ | ✅ | ✅ | ✅ (`community.dramatic-prompt`) | JVM 单测 | 官方 RPC 已接入真实 `DefaultPromptEngine`（展开宏+世界书）；附件/字段全保真；支持第三方替换 |
| `tellev.provider.*` (`llm.generate`) | ✅ | ✅ | ✅ | ✅ (`community.offline-llm`) | JVM 单测 + 模拟器实测 | 支持官方不同供应商显式互切与第三方流式模型插件替换（含取消） |
| `tellev.quick-reply` (`quickreply.*`) | ✅ | ✅ | ✅ | ✅ (`community.quick-reply`) | JVM 单测 | 第二轮移除 `ChatScreen` 对 `QuickReplyStore` 直接读写，全面经 `PluginHub` (`list`/`save`/`execute`) |
| `tellev.memory` (`memory.*`) | ✅ | ✅ | ✅ | ✅ (`community.keyword-memory`) | JVM 单测 | 第二轮将检索、记录、状态、管理与 60s 空闲整理全部迁入中枢与 `PluginScope`，禁用即停 |
| `tellev.chat-engine` | ✅ | ✅ | ✅ | QuickJS 测试插件 | 第三轮已验证 | 发送、停止、重生成、选角和会话操作服从中枢绑定，详见第三轮报告 |
| `tellev.wechat` | ✅ | ✅ | ✅ | `community.phone` | 第五轮模拟器 | 微信入口可独立接管。共享会话、联系人、记录和头像按授权访问。正文联动跟随所选插件和用户总开关。 |
| `tellev.media` | ✅ | ✅ | ✅ | `community.postcard` | 第五轮 JVM 与模拟器 | 聊天和微信按连接选择生成服务。原生生成流程保留，插件间传递 `res://` 资源句柄。 |
| `tellev.character` / `tellev.session` / `tellev.worldbook` / `tellev.variables` | ✅ | ✅ | 🟡 | ⬜ | JVM 单测 | 真实服务已面向第三方插件开放（分页历史、选角、发送、世界书与变量） |
| `tellev.preset` / `tellev.theme` | ✅ | 🟡 只读 | ⬜ | ⬜ | JVM 单测 | 第二轮补齐只读查询服务 `preset.list` / `theme.current`；主题写入通过外观服务，预设编辑仍在原生设置插件内 |
| `tellev.settings` | ✅ | ✅ | ✅ | `community.appearance` 和 `community.workbench` | 第五轮模拟器 | 入口与配置管理分离。`host.settings` 管理共享选项，凭据和备份用受控面板。 |
| `tellev.creation` | ✅ | ✅ | ✅ | `community.workbench` 和 `community.creation-local` | 第五轮 JVM 与模拟器 | 页面和生成可分别替换。共享草稿有版本检查，发布后更新角色列表。 |
| `tellev.compat.st` / `tellev.compat.tavern-helper` | ✅ | ✅ | ✅ | QuickJS 测试插件 | 见第四轮记录 | 按脚本来源分开装载，独立接管事件、卸载、命令。仅宿主能启动脚本 |
| `tellev.compat.mvu` / `tellev.compat.ejs` | ✅ | ✅ | ✅ | QuickJS 测试插件 | 见第四轮记录 | 控制变量初始化、消息更新、模板计算和注入点。官方 MVU 仍使用角色脚本运行环境 |

插件中心和恢复界面由宿主直接提供。停用任何业务插件后，用户仍可进入这两个界面恢复连接。第三方替换是指实际服务或页面的控制权，第三方作者自行实现其产品功能。

## 总体阶段状态

- **第一阶段（现状调研与基线）**：✅ 完成
- **第二阶段（统一插件中枢 PluginHub + 权限 + 按需加载）**：✅ 完成（第二轮修复持久化顺序、强制 `SERVICE_REPLACE`、`CHAT_READ` 事件边界、跨插件调用链防提权、实时撤销失效、真实 `ON_DEMAND` 懒加载与 32MB QuickJS 内存上限）
- **第三阶段（统一 JS SDK + CLI + AI Agent Skill）**：✅ 完成（17 个示例，含第五轮的 3 个插件）
- **第四阶段（首批真实业务插件化：快捷回复、聊天工具箱、无界面统计）**：✅ 完成
- **第五阶段（复杂业务服务插件化：长期记忆、模型供应商、提示词引擎、微信解耦）**：✅ 核心闭环完成（微信支持外部页面和受控原生面板）
- **第六阶段（混合 UI 方案 C：主界面 + 聊天界面 + 独立 WebView + 原生恢复 + 四语 i18n）**：✅ 完成
- 第七阶段已接入设置、创作及四个兼容服务，物理设备性能对比仍待验证。
