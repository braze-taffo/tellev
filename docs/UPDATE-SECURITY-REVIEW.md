# Tellev 正式版客户端更新安全审查

审查基线为 `master` 提交 `3537761795e80bba490026eb0f0f5a4f0d89f6b1`，应用版本 1.7.2.3（56）。本次只审查客户端，未改动 Kotlin、下载或安装逻辑。发行侧措施见[操作手册](RELEASE-AUTOMATION.md)。

## 结论

错误签名的 APK **可以触发更新提示**。例如发布普通标签 `v1.8.0` 并附加 `other.apk`，即使签名、包名或实际版本完全不同，当前 1.7.2.3 客户端仍可能选中它。应用在用户点击下载后才取得文件，也没有在移交系统安装程序前验证这些属性。

| 环节 | 源码与实际行为 | 风险 |
| --- | --- | --- |
| 元数据 | [UpdateChecker.fetchLatest](../app/src/main/java/app/tellev/core/update/UpdateChecker.kt#L129) 匿名读取最近 100 条，直连失败会尝试社区代理。`parseLatestChannelRelease` 取列表中第一个符合条件的版本。 | 依赖返回顺序。代理能影响标签、说明、URL、大小和摘要。没有要求下载 URL 一定属于该仓库。 |
| 渠道 | [matchesTag 与 matchesApkAsset](../app/src/main/java/app/tellev/core/update/UpdateChecker.kt#L67) 接受可选小写 v 加 2 至 4 段纯数字。正式渠道取首个以 .apk 结尾且名称不含 -mnn 的附件。MNN 要求标签后缀和附件标记。 | 文件名没有精确匹配版本。将生图包改名可能绕过渠道筛选。`.apk.sha256` 不会被选成安装包。 |
| 发布状态 | [isChannelRelease](../app/src/main/java/app/tellev/core/update/UpdateChecker.kt#L179) 未检查 `prerelease` 或 `draft`。正常 GitHub 匿名列表不返回草稿。 | 普通数字标签即使被勾选预发布，仍可能推送给正式用户。代理返回的伪造记录也会参与筛选。 |
| 发现更新 | [UpdateViewModel.checkNow](../app/src/main/java/app/tellev/feature/update/UpdateViewModel.kt#L80) 用标签版本和当前版本比较，缺段补零。 | 没有实际 APK 的 versionCode、包名或证书。错误更新可反复提示。 |
| 下载 | [downloadApk](../app/src/main/java/app/tellev/core/update/UpdateChecker.kt#L240) 检查非空、可用的长度信息，有 `sha256:` 摘要才做文件 SHA-256 比对。未读取旁挂校验文件。 | 能发现与已知摘要不一致的文件。上传者或镜像同时替换文件和元数据时，摘要仍可通过。 |
| 安装 | [downloadAndInstall](../app/src/main/java/app/tellev/feature/update/UpdateViewModel.kt#L103) 通过 FileProvider 和 ACTION_VIEW 打开系统安装页。 | 未预检实际证书、签名者数量、applicationId、versionName 和 versionCode。`installStarted` 只表示已发出 Intent。 |

Android 正常会拒绝同包名、签名不兼容的覆盖安装，也通常拒绝降级。不同包名则有可能被当作另一个应用安装。出现冲突时应停止升级，保留旧应用和数据，切勿引导用户卸载重装。参见 [Android 应用签名](https://developer.android.com/studio/publish/app-signing)。

## 权限边界与后续优先级

具备写权限的协作者仍可替换草稿附件、另建 Release 或手动发布。Environment 能限制正式私钥使用，不能让 GitHub 只接受本工作流生成的附件。合入的恶意代码也可能得到真实签名。保留敏感路径的代码所有者审查，发起人在发布前复核附件和目标提交。可评估[发行不可变性](https://docs.github.com/en/code-security/supply-chain-security/understanding-your-software-supply-chain/immutable-releases)对发布后的保护和现有渠道的影响。

1. 优先在移交安装程序前读取归档包及当前安装包的 SigningInfo。校验完整签名、唯一签名者、预期证书、相同 applicationId、严格更高的 longVersionCode 和标签对应的 versionName。为密钥轮换制定独立审核策略。失败删除下载文件并提示用户保留旧版。覆盖同包异签、异包同名、旧版重放、多签、截断和篡改测试。
2. 正式渠道过滤 draft 和 prerelease，精确匹配唯一附件名与仓库 HTTPS URL。对镜像和重定向限制来源。处理历史命名兼容时分渠道回归，避免误伤 MNN 预发布。
3. 若要在弹窗出现前验证发布者，应增加客户端可以离线验证的签名版本清单，绑定渠道、包名、版本、APK 摘要、长度及证书。客户端需对历史清单重放和镜像不一致作出明确处理。

以上为后续建议，本 PR 不改变现有用户行为。
