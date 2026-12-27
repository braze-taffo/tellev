---
name: tellev-plugin-developer
description: 开发、校验、打包并测试 Tellev 插件（插件架构分支，含可替换业务页面、模拟微信、媒体和语音、插槽、事件和消息处理管线）。用于帮助普通用户或开发者从零创建功能插件、自定义服务插件、可替换核心引擎插件（提示词/模型/聊天/主界面）或独立多页面应用插件。
---

# Tellev 官方插件开发 Skill（插件架构分支）

本 Skill 面向 AI Coding Agent（Codex / Claude Code / Antigravity 等）与开发者，用于在不修改 Tellev 主程序、不重新编译 APK 的前提下，独立开发可安装的 Tellev 插件包（`.tvplugin` / `.zip`）。

本版以插件分支第八轮为准。替换现有功能或接入共用存档时，先定位[页面与业务服务](references/modules.md)和[宿主接口](references/host-api.md)。清单的 `minHostVersion` 只比较版本号，同版本的旧构建可能缺少入口。请在目标构建安装验证。需要接入聊天时先读 [事件与管线](references/events.md) 和 [11 个界面插槽](references/ui.md)。

## 一、核心原则

1. **官方插件与第三方插件同等能力**：内置 Kotlin 和外部 JS 插件共用服务、连接和逐项授权规则。外部包用 QuickJS 和 WebView，内置页面也可用 Compose。用户授予的 `service.replace` 只决定能否接管业务入口。
2. **逻辑与 UI 分离**：
   - `main.js` 运行在独立的 QuickJS 沙箱（低内存、无界面常驻/按需唤醒），负责服务提供、事件监听、管线处理与后台逻辑。
   - `ui/index.html` 运行在独立按需隔离 WebView 中，离开页面即释放内存，通过 `window.tellev` 与宿主及自身 `main.js` 通信。
3. **优先依赖服务接口而非插件 ID**：例如生图依赖 `image.generate`，生成回复依赖 `llm.generate`，由中枢按用户连接配置自动或手动路由。
   - 替换内置功能时，只在 `provides` 或 `serviceSpecs` 声明实际实现的服务，依赖写在 `requires`。声明 `service.replace` 及服务所需权限，页面还需要 `ui` 和 `ui.register`。支持「授权并应用」的宿主会在安装确认后设为当前方案的默认提供者。验收时直接返回原页面验证效果，并检查停用后能恢复。仅旧版宿主需要另外授权和选择连接。
4. **允许自由声明新服务与新事件**：若现有服务不满足需求（如好感度、修仙境界、背包系统），可直接定义新命名空间服务与事件，无需修改宿主。
5. **最小必要权限原则**：只申请实际使用的权限；绝不尝试读取 API Key、用户凭据或其他插件私有存储。

## 二、标准开发流程（10 步闭环）

1. **明确用户需求与插件形态**：
   - 仅后台监听/统计/插槽动作 → 使用 `templates/basic-plugin/`
   - 提供新服务或替换提示词/模型服务 → 使用 `templates/service-plugin/`
   - 拥有独立多页交互界面（如社交、RPG 面板、第二套主界面）→ 使用 `templates/app-plugin/`
2. **查阅已有服务与事件目录**：先读 [references/services.md](references/services.md) 与 [references/events.md](references/events.md)，优先复用已有接口。涉及共享数据、文件、联网、受控面板或兼容引擎时，先查 [宿主接口与最小示例](references/host-api.md)。`host.*` 只能调用，不能声明为提供者。
3. **确定所需权限**：对照 [references/permissions.md](references/permissions.md)，仅列出必需权限；说明每项权限的用途和拒绝后的行为。只默认开启清单里声明的四种基础权限，其他权限由用户在「插件中心 → 权限」选择。
4. **设计自定义服务与事件（按需）**：使用 `<domain>.<action>` 命名规范（支持 `camelCase`，如 `affection.getScore`、`affection.onLevelUp`）。
5. **遵循公共数据类型**：对照 [references/data-types.md](references/data-types.md) 使用 `Character`, `Persona`, `Session`, `Message`, `WorldBook`, `Prompt`, `GenerationRequest`, `GenerationResult`, `Image`, `Audio`, `Video`, `Resource`。
6. **编写 `manifest.json`**：对照 [references/manifest.md](references/manifest.md)，确保 `id` 全局唯一（推荐 `community.<name>`）、版本号为 SemVer、所有入口均为相对路径且无 `..`。
7. **实现 `main.js`（与可选 `ui/index.html`）**：对照 [references/api.md](references/api.md) 与 [references/ui.md](references/ui.md) 实现业务逻辑、声明式 UI 插槽或独立页面。
8. **运行离线校验器修正至零错误**：
   ```bash
   node skills/tellev-plugin-developer/scripts/validate-plugin.mjs <插件目录>
   ```
9. **打包为可安装插件包（`.tvplugin`）**：
   ```bash
   node skills/tellev-plugin-developer/scripts/package-plugin.mjs <插件目录> ./dist/<id>-<version>.tvplugin
   ```
10. **安装与验收指引**：告知用户在 Tellev「扩展 → 插件中心 → 安装插件包」选择生成的 `.tvplugin` 文件，并说明需要开启的高风险权限、界面入口及服务连接切换位置。

## 三、交付前的运行检查

- 在实际使用的界面点击入口，检查草稿、返回页面或横幅。需要动态入口或管线时在 `activate` 注册。不要按首次启动的授权状态永久跳过注册。
- 在未授权、已授权、撤权后三种状态分别验证。把 `chat.read`、`chat.write`、`character.read`、`prompt.modify` 的用途列清楚，未获授权时仍保留可用功能。
- 同时看保存后的原文和屏幕上的文字。流式更新是累计快照。订阅事件要处理重复启用、页面关闭与取消，不要用 `message.render` 持久化或发通知。
- 仓库中 `examples/plugins/community-story-markers` 覆盖全部插槽和四个文本阶段，`community-mini-social` 演示页面关闭后的通知、会话定位与提示词注入。只有 Skill 时可从 `templates/basic-plugin` 直接开始。

## 四、参考文档索引

- [架构与运行环境](references/architecture.md)
- [Manifest 清单规范](references/manifest.md)
- [JavaScript SDK API](references/api.md)
- [宿主接口、数据版本与错误处理](references/host-api.md)
- [公共服务目录（可自动生成）](references/services.md)
- [公共事件目录](references/events.md)
- [UI 插槽与独立 WebView 页面](references/ui.md)
- [权限清单与安全边界](references/permissions.md)
- [酒馆兼容性与内容归属规则](references/compatibility.md)
- [公共数据类型定义](references/data-types.md)
