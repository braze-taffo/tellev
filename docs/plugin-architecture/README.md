# Tellev 下一代架构重构：Everything is a Plugin

本目录持续记录 Tellev 向 **Everything is a Plugin（万物皆插件）** 架构演进的设计方案、模块映射、迁移进度、SDK 契约、安全模型、性能观测、测试结果与后续交接事项。

## 仓库与工作树基线

本分支 `codex/plugin-architecture` 从 `master` 的 `ebc7c2e`（1.7.2.1）建立。第七轮后已合入 `c33205f`（1.7.3，版本码 58），保留两条分支的提交与贡献者历史。调试包 `app.tellev.debug` 可与正式版 `app.tellev` 共存。升级时的权限变化见[交接说明](HANDOFF.md)。

## 文档索引

| 文档 | 内容 |
| --- | --- |
| [ROUND8-FIX-REPORT.md](ROUND8-FIX-REPORT.md) | 第八轮 1.7.3 业务替换、授权、迁移和实机边界 |
| [业务服务手册](../../skills/tellev-plugin-developer/references/modules.md) | 页面、聊天、模拟微信、媒体与扩展的请求和响应 |
| [ROUND7-FIX-REPORT.md](ROUND7-FIX-REPORT.md) | 第七轮原生插槽、消息管线、事件和开发工具验收 |
| [ROUND6-FIX-REPORT.md](ROUND6-FIX-REPORT.md) | 第六轮长期记忆、角色卡显示及原版对照验证 |
| [ROUND5-FIX-REPORT.md](ROUND5-FIX-REPORT.md) | 第五轮授权、替换示例、证据与验收边界 |
| [HOST-API.md](HOST-API.md) | 15 个受控宿主接口、最小 JS 插件、权限与冲突处理 |
| [ROUND4-FIX-REPORT.md](ROUND4-FIX-REPORT.md) | 第四轮迁移说明、核验记录和升级授权 |
| [CREATION.md](CREATION.md) | 制卡与世界书创作 |
| [COMPAT-SCRIPTS.md](COMPAT-SCRIPTS.md) | ST 扩展与酒馆助手脚本 |
| [COMPAT-TEMPLATES.md](COMPAT-TEMPLATES.md) | MVU 变量与 EJS 模板 |
| [ROUND3-FIX-REPORT.md](ROUND3-FIX-REPORT.md) | 第三轮模型路由、聊天引擎、权限、生命周期修复及验收边界 |
| [ARCHITECTURE.md](ARCHITECTURE.md) | 总体架构、混合 UI 方案 C、中枢通信协议、JS 独立运行时选型与生命周期 |
| [MIGRATION-PLAN.md](MIGRATION-PLAN.md) | 现有耦合分析、高风险点清单与七阶段渐进迁移路线 |
| [MIGRATION-PROGRESS.md](MIGRATION-PROGRESS.md) | 持续更新的已实现能力、已迁移模块、过渡原生适配层与未完成项 |
| [MODULE-MAPPING.md](MODULE-MAPPING.md) | 原有模块/文件 → 插件化服务、插件 ID 与迁移原因对照表 |
| [PLUGIN-SDK.md](PLUGIN-SDK.md) | 统一 JavaScript SDK、Manifest 规范、公共数据类型与工具链说明 |
| [SECURITY.md](SECURITY.md) | 权限模型、存储隔离、凭据托管、资源句柄、安装包安全与故障恢复 |
| [PERFORMANCE.md](PERFORMANCE.md) | 性能观测指标、压测方法、增量渲染/资源引用优化与实测基线 |
| [TEST-REPORT.md](TEST-REPORT.md) | 自动化单测、JS 插件集成测试、Lint/仓库检查与模拟器实测证据 |
| [HANDOFF.md](HANDOFF.md) | 给后续 Agent / 开发者的清晰交接指南与下一步任务 |
