# 正式版发行草稿操作手册

适用于 [braze-taffo/tellev](https://github.com/braze-taffo/tellev) 的 `master`、`app.tellev`。工作流只做试编译或创建草稿，**最终发布必须由人点击 Publish release**。不要给 `mnn-image-gen`、`app.tellev.mnn`、`-mnn` 标签或其他仓库复用此环境和密钥。

日常发行直接看第 5 至 7 节。两名维护者都可独立操作，无需另一人在线。首次配置看第 1 至 4 节，重试看第 8 节。客户端风险见[更新安全审查](UPDATE-SECURITY-REVIEW.md)。

## 1. 三台一次性运行器分别做什么

| 阶段 | 权限 | 工作内容 |
| --- | --- | --- |
| build | actions 和 contents 只读 | 确认受保护的 master 顶端及其 push CI，检出完整 SHA。JDK 17、SDK 36、Gradle 8.11.1、AGP 8.10.1。只执行一次 `:app:assembleRelease`，由 preReleaseBuild 触发四语指引检查，保留 R8 及资源压缩。验包后上传未签名 APK。 |
| inspect | actions 和 contents 只读 | 重新检出同一提交，下载本次运行的未签名 APK，复查 CI、包内清单、文件、四语指引、历史正式 APK 及远端版本。Summary 列出提交、CI、版本、未签名 SHA-256 与上版证书。 |
| sign | actions 只读、contents 写入 | 仅勾选 create_draft 时进入 production。自动复核发起人、分支、CI、摘要和发行历史。签名、验签并比对 ZIP 内容。用 `gh release create --draft` 上传 APK 和校验文件，核对附件后更新标题和正文，仍保留 Draft。 |

- [日常 CI](../.github/workflows/ci.yml) 继续验证仓库、翻译、JVM、JS、指引、Lint、仪器测试编译、Debug APK，并增加离线发行测试。发行流程查询指定工作流 ID `454620174`、路径、同仓库、push、master、完整 SHA、运行结论和关键步骤。拒绝同名状态、PR 检查、其他 SHA、未完成和跳过的检查。未通过时先修复 CI。
- [发行工作流](../.github/workflows/release-draft.yml) 只接受手动触发。默认 `create_draft=false` 可复核已发布版本，不进入 production、不用签名凭据、不写发行记录或标签。它不会证明版本可以发布。正式构建要求两个版本号都递增。
- [APK 检查](../tools/release_apk.py) 使用 SDK Build Tools 36.0.0 的 aapt2、zipalign、apksigner。校验包内版本与 Gradle 一致，排除调试、测试、已签名、MNN 清单组件、已知推理库和模型资产。比对源码资产、四语版本标记及首屏、检查 ZIP 文件允许列表。新增合法资产或依赖须审阅清单，文件名和特征检查无法证明所有代码安全。
- [发行控制](../tools/release_control.py) 以数字比较 2 至 4 段版本，缺段补零。分页查普通版本标签和发行，排除 -mnn。下载版本最高的已公开非预发布正式 APK，比对 GitHub 摘要，验签，读取真实清单。以 1.7.2.3（56）为最低历史基准。前版缺失、多个候选包、标签与包不符、证书不符或无摘要均停止。假定既有正式版本单调递增、历史记录未被删除或回滚。不会遍历所有曾上架、已删除或线下分发的包。若历史失真，先独立核对用户实际安装包并经审查修复基准。
- 只有具写权限的调用者能可靠[列出未公开草稿](https://docs.github.com/en/rest/releases/releases#list-releases)。签名前及创建前使用短期 GITHUB_TOKEN 复核。同版本或更高版本的正式数字标签、发行和草稿会阻止创建。更新时同时写入原 tag_name、完整目标 SHA、draft=true 和 prerelease=false，再回读核对。工作流不创建、移动或删除 Git 标签。
- 仅 build 缓存 Gradle 模块依赖和任务输出（modules-2、build-cache-1），按平台、JDK、构建配置与提交区分，不缓存整个用户目录、密码或密钥。公开仓库的 [Actions Artifacts](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts) 对登录且具读权限的用户可见，只保留未签名 APK 三天。
- 签名任务不检出源码、不缓存、不运行 Gradle 或附件中的程序。按本次提交下载唯一控制程序，核对工作流固定的 SHA-256 后使用 Python 隔离模式执行。仅 SDK 签名步骤接收四项机密，临时目录限制权限并在退出时清理。签名包只进草稿。每次仅运行一条正式流水线，master 前进时需在最新提交重新触发。

## 2. 所有者先保护仓库

**Environment 无法限定只有一个工作流能访问。** 取消部署审批后，master 上其他工作流也可能请求 production。必须保护工作流目录、CODEOWNERS 本身、签名与验包程序，限制可合入这些文件的人。不要给外部 PR 或任意分支开放环境。

1. 先核对敏感路径和必需 CI 检查，再启用免审批发行。新工作流需要进入默认分支才能手动触发。旧版仍检查审批记录，不要重跑旧版任务。
2. **Settings → Rules → Rulesets → Tellev master review and CI**。目标 master，Active，保留 Require a pull request before merging，普通必需批准数设 0，关闭 Require approval of the most recent reviewable push。保留 Require review from Code Owners、撤销过期审查、阻止强推和删除。必需状态检查为 GitHub Actions 的 `Android Build & Tests`，要求分支保持最新，不将手动发行设为必需检查。
3. [.github/CODEOWNERS](../.github/CODEOWNERS) 保留工作流、密钥处理、构建脚本、发行检查等敏感路径的所有者审查。普通版本只改 [app/version.properties](../app/version.properties) 中的 versionName、versionCode 和指引，不改受保护的 Gradle 文件。两人可各自提交并合并普通 PR。敏感文件变更单独审查，勿为例行发版关闭文件保护。参见 [Code Owners](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/about-code-owners)。
4. **Settings → Actions → General** 保持默认令牌只读，禁止 Actions 批准 PR。检查仓库或组织策略允许经审查的官方 Actions 和签名任务的 contents 写权限。工作流按任务申请短期权限，无需配置长期 PAT。新流程的官方 Actions 均固定完整提交，日常 CI 仍有版本标签引用，开启全库强制固定前单独审阅。
5. **Settings → Rules → Rulesets → New tag ruleset**。用包含 `v[0-9]*`、排除 `*-mnn` 和 `*-beta*` 的规则，预览命中结果，确保不覆盖 MNN 或其他非正式渠道。启用 Restrict updates、Restrict deletions，勿直接限制创建。新标签可能在点击发布时才创建，Restrict creations 会阻止没有绕过权限的发布者。若必须限定创建者，须先设计登记审批和最小绕过名单并验证发布权限。参见[规则差异](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets)。
6. 在 **Settings → Collaborators** 确认 `4312311` 已接受邀请并有写权限，勿授予管理员。工作流仅允许 `braze-taffo` 与 `4312311`，同时校验初始发起人和重试者。用户名或账号变动时须同步审阅工作流和 release_control.py 中的用户名、用户 ID。参见[手动运行](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow)。

**剩余风险**　有写权限的人仍可手动替换草稿附件、创建标签或绕过流程另建发行。自动验签无法识别业务代码是否有害。发起人应在发布前核对提交和附件，尤其要避免在任务执行期间并发编辑草稿。

## 3. 建立 production 并固定历史证书

1. **Settings → Environments → production**，首次使用时用 New environment 新建。取消 **Required reviewers**，关闭 **Prevent self-review**，不设等待计时器，保存。保留管理员不可绕过的设置。已有四项机密和证书变量无需重新填写。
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

## 5. 一次手动触发，自动签名并生成草稿

1. 由任一维护者更新 `app/version.properties` 的两个版本号及四种语言的[更新指引](UPDATE-GUIDE.md)，合并 PR，等 **Actions → Tellev CI** 对 master 当前提交的 push 运行成功。发行时直接复用该结果，不重复跑 JVM、JS 或 Debug 测试。
2. **Actions → Tellev Release Draft → Run workflow**，选择 master，勾选 **create_draft**，点击 Run workflow。也可运行 `gh workflow run release-draft.yml -R braze-taffo/tellev --ref master -f create_draft=true`。无需预先试编译、申请签名或等待他人确认。
3. 不勾选时仅试编译，sign 跳过。试编译是可选的独立运行，不会创建草稿，也不复用为下一次正式运行的签名输入。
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

发起人在 **Releases → Draft → Edit** 填写更新日志，保留构建信息和升级说明，核实与指引一致。未验收完成只点 **Save draft**。发布前再比对本次 Summary、附件、签名、目标提交及当前 master，核对没有同名标签或并发发行，不勾选预发布。若网页将目标切回分支或提交已变，停止并重新核验。通过后人工点击 **Publish release**，回读标签指向和公开附件。不要为了替换文件而移动标签。若未来增加 MNN 发行，需要独立的工作流、环境、包名、证书、版本基准、文件规则和升级验收。

## 8. 故障、维护和停用

| 现象 | 处理 |
| --- | --- |
| 没有按钮或全跳过 | 确认工作流已合入、具备写权限、发起人和重试者都在名单内，选的是上游受保护的 master。 |
| CI 缺失、失败、取消、同名检查、master 移动 | 核对准确 SHA 的 push 运行。修复并等待绿色结果，在最新提交重新触发。不要用其他分支、手动 CI 或 PR 替代。 |
| 基准异常、重复标签或草稿 | 检查全部历史、APK 命名、摘要和 versionCode。协调处理已有草稿，已公开版本另升版。勿覆盖历史、删除或挪动标签。 |
| 构建失败、指引过期、额外文件 | 看首个失败任务，核对 SDK、四语内容及打包差异。修复来源后重新走 CI。 |
| 哈希或签名失败 | 核对保护规则、环境名称、指纹与四项机密，确保密钥库为单行 Base64。只核对是否存在，不在日志打印值。 |
| 附件上传或草稿更新失败 | 在本次运行右上角选择 **Re-run jobs → Re-run failed jobs**。不要选 Re-run all jobs，不要另开运行，也不要提前编辑草稿。 |
| API 权限不足 | 检查 Actions 和仓库策略、环境与短期令牌权限。不要改为长期个人令牌。 |

[重跑失败任务](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/re-run-workflows-and-jobs)时复用同次成功 build 的 Artifact ID 和验包输出。若仅 sign 失败，正常无需重新编译。只恢复本次运行、同一 SHA、同一未签名摘要且未被编辑的机器人草稿。已有 APK 时下载并核对摘要，重新验签和比对内容，跳过签名步骤。缺 APK 时可从原未签名产物签名。缺少的附件按草稿 ID 补传，不覆盖已有文件。未签名产物过期、分支前进、附件冲突或人工改动时停止，先人工核对，不要删除其他发行。

旧工作流产生的 `untagged-…` 草稿也可能已有完整附件。工作流按同版本标题或附件拦截重复创建，不接管旧草稿。若更新请求已成功但最后回读失败，按附件 SHA-256、证书、标签、目标和草稿状态人工复核。未验收完成不要发布。

修改控制脚本须重新审阅，按 Git 中 LF 字节用 `(Get-FileHash tools/release_control.py).Hash.ToLowerInvariant()` 或 `shasum -a 256 tools/release_control.py` 计算摘要，同一 PR 更新工作流的 CONTROL_SHA256。CI ID、关键步骤名、SDK 构建工具或依赖内容发生变化时同步审阅规则。执行 `python3 -m unittest discover -s tools -p 'test_release*.py'`、`actionlint` 及[仓库验证](../AGENTS.md)。本地构建用独立干净检出及无正式凭据的 Gradle 用户目录，确保未加载个人 local.properties。可运行 `python3 tools/release_apk.py app/build/outputs/apk/release/app-release-unsigned.apk local` 只验包。

**立即暂停**　在 Actions → Tellev Release Draft → 右上角菜单 → Disable workflow，取消进行中的任务。必要时在 production 移除四项机密，保留保护规则，勿只删除环境。疑似泄露时暂停发布并进行密钥事件处置。**回滚**通过 PR 撤销本功能改动，保留原日常 CI，复查规则和残留草稿。现有 Release、标签和签名备份不受回滚影响。
