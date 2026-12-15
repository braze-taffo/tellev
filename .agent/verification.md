# 验证与审查

先读改动涉及的测试。修复缺陷时尽可能先用最小样本重现，再保留能抓住该问题的回归用例。新增行为也要覆盖异常和取消路径。测试数据须可公开分发，公共套件不依赖个人文件、真实账号或在线模型。

## 本地复现

从项目根目录运行。以下命令使用 Python 3.9+、JDK 17、Android SDK 36 和 Node.js 22。Windows 用 `py -3` 和 `.\gradlew.bat`。开发中先跑相关项，交付时说明完整检查的结果或未执行原因。

```sh
python3 -m unittest discover -s tools -p 'test_repository_checks.py'
python3 tools/check_repository.py
python3 tools/i18n_consolidate.py --check
./gradlew :app:verifyUpdateGuides :app:testDebugUnitTest
npm --prefix tools/mvu ci
npm --prefix tools/mvu test
./gradlew :app:lintDebug :app:compileMvuValidationAndroidTestKotlin :app:assembleDebug
python3 tools/check_repository.py --official-debug
git diff --check
```

- JVM 全套测试会导出 `app/build/compat-host.html`，JS 测试使用它。修改桥接代码后重新导出。CI 检查仓库内交付的资产，避免先重建再掩盖哈希差异。
- `--official-debug` 仅用于正式渠道的 Debug 构建，检查 Gradle 输出的包名及 APK 内的 MNN 文件。设备测试只编译时要明确说明。发布验签、首次升级、真实设备和外部模型都需要单独验证。
- `check_repository.py` 按 Git 索引检查文件名。另用 `git status --short` 和 `git diff --cached` 检查新增文件及内容。文件名检查无法识别普通文件里夹带的密钥或私人数据。
- PR 已有 Lint 基线时，`python3 tools/check_repository.py --base <目标提交完整SHA>` 会对比问题类型、消息、文件和数量。首次引入基线须人工审查。禁止用新基线覆盖失败。

## 审查顺序

1. 从目标分支的约定出发，核对实际差异。重点查看 CI、脚本、规则文件、权限、签名、依赖和数据迁移。禁止为运行陌生 PR 提供发布凭据或真实用户数据。
2. 检查测试删除、过滤条件、断言、快照和异常处理。公开 JVM / JS 套件缺少有效通过项、失败或跳过都应查明原因。测试数量无法证明断言仍有效。
3. 说明影响、可复现步骤、实际结果和剩余风险。仅在执行了相应命令且观察到通过时勾选成功。审查请求本身不授权修改远端仓库。
