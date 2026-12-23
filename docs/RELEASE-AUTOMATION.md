# 正式版发行草稿操作手册

适用于 [braze-taffo/tellev](https://github.com/braze-taffo/tellev) 的 `master`、`app.tellev`。工作流只做试编译或创建草稿，**最终发布必须由人点击 Publish release**。不要给 `mnn-image-gen`、`app.tellev.mnn`、`-mnn` 标签或其他仓库复用此环境和密钥。

第一次启用时，所有者先读第 1 至 4 节。日常操作直接看第 5 至 7 节。客户端风险另见[更新安全审查](UPDATE-SECURITY-REVIEW.md)。

## 1. 三台一次性运行器分别做什么

| 阶段 | 权限 | 工作内容 |
| --- | --- | --- |
| build | actions 和 contents 只读 | 确认 master 顶端及其 push CI，按完整提交检出。JDK 17、SDK 36、Gradle 8.11.1、AGP 8.10.1，在没有本地签名配置的环境运行 verifyUpdateGuides 和 assembleRelease。检查未签名包后只上传该文件。 |
| inspect | actions 和 contents 只读 | 重新检出同一提交，下载本次运行的未签名 APK，复查 CI、包内清单、文件、四语指引、历史正式 APK 及远端版本。Summary 列出提交、CI、版本、未签名 SHA-256 与上版证书。 |
| sign | actions 只读、contents 写入 | 仅勾选 create_draft 时进入 production，审批后再次核对所有者、分支、CI、包摘要和完整发行历史。签名，验签，比对 ZIP 内容，创建禁止发布的临时草稿。验证附件后改为正式标题，仍保留 Draft。 |

- [日常 CI](../.github/workflows/ci.yml) 继续验证仓库、翻译、JVM、JS、指引、Lint、仪器测试编译、Debug APK，并增加离线发行测试。发行流程查询指定工作流 ID `454620174`、路径、同仓库、push、master、完整 SHA、运行结论和关键步骤。拒绝同名状态、PR 检查、其他 SHA、未完成和跳过的检查。未通过时先修复 CI。
- [发行工作流](../.github/workflows/release-draft.yml) 只接受手动触发。默认 `create_draft=false` 可复核已发布版本，不进入 production、不用签名凭据、不写发行记录或标签。它不会证明版本可以发布。正式构建要求两个版本号都递增。
- [APK 检查](../tools/release_apk.py) 使用 SDK Build Tools 36.0.0 的 aapt2、zipalign、apksigner。校验包内版本与 Gradle 一致，排除调试、测试、已签名、MNN 清单组件、已知推理库和模型资产。比对源码资产、四语版本标记及首屏、检查 ZIP 文件允许列表。新增合法资产或依赖须审阅清单，文件名和特征检查无法证明所有代码安全。
- [发行控制](../tools/release_control.py) 以数字比较 2 至 4 段版本，缺段补零。分页查普通版本标签和发行，排除 -mnn。下载版本最高的已公开非预发布正式 APK，比对 GitHub 摘要，验签，读取真实清单。以 1.7.2.3（56）为最低历史基准。前版缺失、多个候选包、标签与包不符、证书不符或无摘要均停止。假定既有正式版本单调递增、历史记录未被删除或回滚。不会遍历所有曾上架、已删除或线下分发的包。若历史失真，先独立核对用户实际安装包并经审查修复基准。
- 只有具写权限的调用者能可靠[列出未公开草稿](https://docs.github.com/en/rest/releases/releases#list-releases)。审批后用本次任务的短期 GITHUB_TOKEN 再查一次，包括签名前和创建前。相同或更高的正式数字标签、发行或草稿都会阻止创建。工作流不调用标签写接口，草稿指定完整 SHA，已有标签不复用、不移动、不删除。
- 公开仓库的 [Actions Artifacts](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts) 对拥有读权限的登录用户可见。未签名 APK 保留一天，审批超时请发起新运行。签名任务不 checkout、不缓存、不执行 Gradle 或附件内代码。审批及上传逻辑只取本次 SHA 下经独立 SHA-256 固定的单个控制程序，以 Python 隔离模式运行。只有中间的 SDK 签名步骤得到四项机密，使用权限受限的临时目录、退出清理及一次性运行器。签名包只进入草稿，不上传 Actions Artifacts。
- 工作流核对部署审批记录、受保护分支标记和签名者数量。等待时 master 前进须重新构建。同一时间只允许一条正式流水线运行。GitHub 不提供跨分支、审批、草稿及附件的原子事务，管理员仍需管控并发改动。

## 2. 所有者先保护仓库

**Environment 本身不能限定只有某一个工作流使用。** 允许 master 部署后，该分支上的其他工作流也可以请求 production。只批准审阅过的 Tellev Release Draft 运行。不要给不明请求放行，不要在分支、审批和审查规则生效前上传密钥。

1. 审阅本 PR，尤其是 `.github/`、控制程序及其固定哈希、Gradle、依赖和测试。首次合入前由所有者人工把关。工作流需要进入默认分支才会出现在手动触发入口。
2. 仓库 **Settings → Rules → Rulesets → New ruleset → New branch ruleset**。设为 Active，目标精确选择 `master`。要求走 PR、至少一次批准、代码所有者审查、推新提交后撤销旧批准，要求最新提交获批，阻止强推和删除，限制绕过名单。必需检查选择来自 GitHub Actions 的 `Android Build & Tests`，要求合并前同步目标分支。不要将手动发行任务设为 PR 必需检查。
3. [.github/CODEOWNERS](../.github/CODEOWNERS) 指定所有者审阅工作流、构建、工具、更新等敏感文件。仅提交文件不会强制审查。用一次测试 PR 验证审批者确实必需。作者不能批准自己的 PR，只有一位代码所有者时让协作者提交这些变更，或安排另一位可信代码所有者。另见 [Code Owners](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/about-code-owners)。
4. **Settings → Actions → General** 保持默认令牌只读，禁止 Actions 批准 PR。检查仓库或组织策略允许经审查的官方 Actions 和签名任务的 contents 写权限。工作流按任务申请短期权限，无需配置长期 PAT。新流程的官方 Actions 均固定完整提交，日常 CI 仍有版本标签引用，开启全库强制固定前单独审阅。
5. **Settings → Rules → Rulesets → New tag ruleset**。用包含 `v[0-9]*`、排除 `*-mnn` 和 `*-beta*` 的规则，预览命中结果，确保不覆盖 MNN 或其他非正式渠道。启用 Restrict updates、Restrict deletions，勿直接限制创建。新标签可能在点击发布时才创建，Restrict creations 会阻止没有绕过权限的发布者。若必须限定创建者，须先设计登记审批和最小绕过名单并验证发布权限。参见[规则差异](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets)。
6. 在 **Settings → Collaborators** 核对指定协作者身份、邀请状态和权限。[手动运行](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow)和管理发行需要写权限。若决定授权，先完成保护设置，再邀请对方并确认其已接受。无需授予管理员权限。

**剩余风险**　有写权限的协作者仍可手动替换草稿附件、创建同名标签、另建发行或自行发布。审批不能保证待签代码无恶意逻辑。若不能接受该风险，保留所有者人工发布或另设受控发行仓库。不要把工作流的检查当作 GitHub 全站的权限约束。

## 3. 建立 production 并固定历史证书

1. **Settings → Environments → New environment**，输入 `production`，点 Configure environment。启用 **Required reviewers**，仅添加 `braze-taffo`。多人名单中只需一人批准，因此不要加协作者。启用 Prevent self-review，关闭允许管理员绕过保护规则的选项，保存。启用后由协作者发起正式运行，所有者审批。所有者自己可以做试编译。
2. **Deployment branches and tags → Selected branches and tags → Add deployment branch or tag rule**，类型选 Branch，规则只写 `master`。不添加任何 Tag、通配分支、PR 引用或 MNN。核对保存后的列表。若界面缺少相关保护能力，停止配置密钥，检查权限、可见性和计划。参见[部署环境](https://docs.github.com/en/actions/reference/workflows-and-actions/deployments-and-environments)。
3. 从可信备份或[历史发行](https://github.com/braze-taffo/tellev/releases/tag/v1.7.2.3)取已知能覆盖旧用户的正式 APK，用第二份可信历史样本交叉核验。以下命令在已安装 Android SDK Build Tools 36.0.0 并设置 ANDROID_HOME 的本地终端执行。

Windows PowerShell

```powershell
$bt = Join-Path $env:ANDROID_HOME 'build-tools\36.0.0'
$apk = '.\tellev-1.7.2.3.apk'
& "$bt\aapt2.exe" dump badging $apk | Select-Object -First 1
& "$bt\apksigner.bat" verify --verbose --print-certs $apk
if ($LASTEXITCODE) { throw '验签失败' }
```

Linux / macOS（Bash）

```bash
bt="$ANDROID_HOME/build-tools/36.0.0"
apk=./tellev-1.7.2.3.apk
"$bt/aapt2" dump badging "$apk" | head -1
"$bt/apksigner" verify --verbose --print-certs "$apk" || exit 1
```

确认包名 app.tellev、versionCode 56、版本 1.7.2.3、Number of signers 为 1。取 `Signer #1 certificate SHA-256 digest` 后的值，勿使用文件摘要或公钥摘要。回到 **Settings → Environments → production → Environment variables → Add environment variable**，名称 `TELLEV_CERT_SHA256`，值为该指纹。允许大小写、冒号和空白，去分隔符后必须正好 64 个十六进制字符。错误时查明原因，禁止把本次待发布包的指纹直接填回。

## 4. 仅由所有者写入 Environment secrets

确认已有原正式版 JKS 及备份，保持离线备份。不要新建密钥顶替。不要在聊天、Issue、脚本参数、Actions 日志、普通 Repository secrets、仓库文件或缓存里保存 JKS、Base64 或密码。Base64 可逆。关闭终端转录、命令追踪和调试，使用可信本机的交互终端。先用 `gh auth login` 登录并用 `gh api user --jq .login` 核对账号。

| Environment secret | 内容 |
| --- | --- |
| TELLEV_KEYSTORE_BASE64 | 原正式版 JKS 完整二进制转换成单行 Base64 |
| TELLEV_STORE_PASSWORD | 密钥库密码 |
| TELLEV_KEY_ALIAS | 历史正式版对应的别名 |
| TELLEV_KEY_PASSWORD | 该条目的密码，即使与库密码相同也要单独设置 |

也可在 **Settings → Environments → production → Environment secrets → Add environment secret** 逐项添加。建议用以下 [GitHub CLI](https://cli.github.com/manual/gh_secret_set) 管道直接转换并写入，避免将结果打印、复制到剪贴板或写入文件。仅填你自己的文件路径，其他三个值按提示隐蔽输入。若编码后超过 GitHub [单个机密 48 KB 限制](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets#storing-large-secrets)，停止并单独评审密钥托管方案。

Windows PowerShell

```powershell
$repo = 'braze-taffo/tellev'
$jks = Read-Host '原正式版 JKS 的绝对路径'
if ((Get-Item -LiteralPath $jks).Length -gt 36864) { throw '编码后超过 48 KB' }
[Convert]::ToBase64String([IO.File]::ReadAllBytes($jks)) |
    gh secret set TELLEV_KEYSTORE_BASE64 --env production --repo $repo
if ($LASTEXITCODE) { throw '写入失败' }
foreach ($name in 'TELLEV_STORE_PASSWORD','TELLEV_KEY_ALIAS','TELLEV_KEY_PASSWORD') {
    gh secret set $name --env production --repo $repo
    if ($LASTEXITCODE) { throw '写入失败' }
}
gh secret list --env production --repo $repo
```

Linux / macOS（Bash）

```bash
set +x
set -euo pipefail
repo=braze-taffo/tellev
read -r -p '原正式版 JKS 的绝对路径: ' jks
test -f "$jks" && test -s "$jks" && test "$(wc -c < "$jks")" -le 36864 || exit 1
base64 < "$jks" | tr -d '\r\n' | gh secret set TELLEV_KEYSTORE_BASE64 --env production --repo "$repo"
for name in TELLEV_STORE_PASSWORD TELLEV_KEY_ALIAS TELLEV_KEY_PASSWORD; do
  gh secret set "$name" --env production --repo "$repo"
done
gh secret list --env production --repo "$repo"
```

最后只核对名称。不要添加同名仓库或组织机密、变量，以免配置缺失时误用其他作用域。

## 5. 试编译、申请和批准

1. 合入默认分支后，等 **Actions → Tellev CI** 对 master 当前提交的 **push** 运行成功。打开 **Actions → Tellev Release Draft → Run workflow**，选 master，保持复选框不勾选，点击 Run workflow。查看 Summary 和三个任务状态。前两项应通过，sign 应跳过。现有版本已发布时会提示不能再次发行。
2. 需要发布新版本时，协作者通过 PR 更新真实版本号及四种语言的[更新指引](UPDATE-GUIDE.md)，确保两项版本均增长。合并且该提交 CI 通过后，在同一入口勾选 create_draft。无需输入版本、分支名之外的目标、机密或标签。也可在 PowerShell 或 Bash 执行 `gh workflow run release-draft.yml -R braze-taffo/tellev --ref master -f create_draft=false`，正式请求才改为 `true`。
3. 所有者打开该次运行，核对发起人、仓库、文件路径、完整提交、CI 链接、代码差异、前版证书、版本号和未签名摘要。重点检查工作流、控制程序固定值、构建脚本、依赖和 APK 内容。确认无异常再点 **Review deployments → production → Approve and deploy**。有疑问选 Reject。不接受其他工作流借用环境。
4. 绿色完成后从 Summary 进入草稿，核对标题 `Tellev v1.8.0`、标签 `v1.8.0`（示例）、目标完整 SHA、非预发布和两个附件 `tellev-1.8.0.apk`、`tellev-1.8.0.apk.sha256`。Summary 保存工作流核对的文件摘要和大小。禁止从 Actions Artifacts 取未签名包发布。

## 6. 覆盖安装验收

从草稿下载两个附件到同一空目录。与该次成功运行的 Summary 独立核对，防止草稿和校验文件同时被改动。下例用已设置的 `bt` 路径和示例版本。

```powershell
$apk = 'tellev-1.8.0.apk'
(Get-FileHash $apk -Algorithm SHA256).Hash
Get-Content "$apk.sha256"
& "$bt\apksigner.bat" verify --verbose --print-certs $apk
if ($LASTEXITCODE) { throw '验签失败' }
& "$bt\aapt2.exe" dump badging $apk | Select-Object -First 1
```

```bash
apk=tellev-1.8.0.apk
shasum -a 256 -c "$apk.sha256" || exit 1  # Linux 也可用 sha256sum -c
"$bt/apksigner" verify --verbose --print-certs "$apk" || exit 1
"$bt/aapt2" dump badging "$apk" | head -1
```

签名者必须唯一，与历史证书一致，包名 app.tellev，两个版本号高于已安装版。准备独立 Android 12+ 测试设备，备份后安装上一正式版，留下可公开的测试数据。确认只连接目标设备，在两种终端均可执行 `adb install -r tellev-1.8.0.apk`。禁止卸载、清空数据、强制降级或以 Debug 替代。检查旧数据保留、首次升级四语指引、翻页、关闭、重启不重复弹出，在设置中能重看。模拟器与真机分别验收。出现签名冲突立即停止。

## 7. 编辑与发布

协作者在 **Releases → Draft → Edit** 填写更新日志，保留构建信息和升级说明，核实与指引一致。未验收完成只点 **Save draft**。发布前再比对本次 Summary、附件、签名、目标提交及当前 master，核对没有同名标签或并发发行，不勾选预发布。若网页将目标切回分支或提交已变，停止并重新核验。通过后人工点击 **Publish release**，回读标签指向和公开附件。不要为了替换文件而移动标签。若未来增加 MNN 发行，需要独立的工作流、环境、包名、证书、版本基准、文件规则和升级验收。

## 8. 故障、维护和停用

| 现象 | 处理 |
| --- | --- |
| 没有按钮或全跳过 | 确认已进入默认分支、Actions 启用、具备写权限、选择上游 master。从 Run workflow 新开运行，禁止重跑旧审批。 |
| CI 缺失、失败、取消、同名检查、master 移动 | 核对准确 SHA 的 push 运行。修复并等待绿色结果，在最新提交重新申请。不要用其他分支、手动 CI 或 PR 替代。 |
| 基准异常、重复标签或草稿 | 检查全部历史、APK 命名、摘要和 versionCode。协调处理已有草稿，已公开版本另升版。勿覆盖历史、删除或挪动标签。 |
| 构建失败、指引过期、额外文件 | 看首个失败任务，核对 SDK、四语内容及打包差异。修复来源后重新走 CI。 |
| 审批、哈希或签名失败 | 核对保护规则、审批人、环境名称、指纹与四项机密，确保密钥库为单行 Base64。只核对是否存在，不在日志打印值。 |
| 附件上传失败、网络中断或任务取消 | 草稿创建即带“禁止发布”标记。禁止发布任何未获得成功 Summary 的草稿，即使标题已改。按本次 SHA、版本、时间及 ID 定位，核实仍是本次未发布草稿后，由所有者手动处理该草稿，再新开运行。不要动其他发行。 |
| API 权限不足 | 检查 Actions 和仓库策略、环境与短期令牌权限。不要改为长期个人令牌。 |

修改控制脚本须重新审阅，按 Git 中 LF 字节用 `(Get-FileHash tools/release_control.py).Hash.ToLowerInvariant()` 或 `shasum -a 256 tools/release_control.py` 计算摘要，同一 PR 更新工作流的 CONTROL_SHA256。CI ID、关键步骤名、SDK 构建工具或依赖内容发生变化时同步审阅规则。执行 `python3 -m unittest discover -s tools -p 'test_release*.py'`、`actionlint` 及[仓库验证](../AGENTS.md)。本地构建用独立干净检出及无正式凭据的 Gradle 用户目录，确保未加载个人 local.properties。可运行 `python3 tools/release_apk.py app/build/outputs/apk/release/app-release-unsigned.apk local` 只验包。

**立即暂停**　在 Actions → Tellev Release Draft → 右上角菜单 → Disable workflow，取消进行中的任务、拒绝待审批部署。必要时在 production 移除四项机密，保留保护规则，勿只删除环境。疑似泄露时暂停发布并进行密钥事件处置。**回滚**通过 PR 撤销本功能改动，保留原日常 CI，复查规则和残留草稿。现有 Release、标签和签名备份不受回滚影响。
