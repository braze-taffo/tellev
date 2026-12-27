package app.tellev.core.plugin

import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.stream.Collectors
import java.util.zip.ZipInputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * 插件包安装结果，包含升级/权限变化审计与回滚信息。
 */
data class PluginInstallResult(
    val manifest: PluginManifest,
    val installDir: Path,
    val isUpgrade: Boolean,
    val previousVersion: String? = null,
    val addedPermissions: Set<PluginPermission> = emptySet(),
    val warnings: List<ManifestDiagnostic> = emptyList(),
)

/**
 * 本地第三方插件包安全安装器。
 *
 * 支持：
 * - 从 ZIP / `.tvplugin` 流或本地解压目录安装到 `<pluginsRoot>/installed/<pluginId>/`
 * - ZIP Slip 路径穿越拦截、符号链接/绝对路径拦截、包体积上限保护（默认 32MB、最多 500 个文件）
 * - `manifest.json` 严格校验（ID 合法性、SemVer、minHostVersion、相对入口文件存在性）
 * - ID 冲突检查（禁止用第三方包覆盖官方内置插件 ID）
 * - 原子更新与失败自动回滚（先解包校验到 staging 目录，备份旧版后再原子切换，失败自动还原旧版）
 * - 权限变更审计（新版本新增的高风险权限不会静默继承，标记为新增待授权）
 * - 完整卸载（支持 `keepData` 保留或删除插件私有数据）
 */
class PluginPackageInstaller(
    private val installedRoot: Path,
    private val stagingRoot: Path,
    private val permissionStore: PluginPermissionStore,
    private val storageManager: PluginStorageManager,
    private val officialPluginIdsProvider: () -> Set<String> = { emptySet() },
    private val hostVersion: String = PluginPlatformConstants.HOST_VERSION,
) {
    fun installFromZip(zipStream: InputStream): PluginInstallResult = installFromZip(zipStream, null)

    internal fun installFromZip(zipStream: InputStream, market: MarketPlugin?): PluginInstallResult =
        prepareZip(zipStream, market).use { it.commit() }

    // Keep the exact checked files private until the user accepts. Dismissing the dialog
    // discards the staging directory without touching an installed version or its grants.
    internal class PreparedZip(
        val manifest: PluginManifest,
        private val stage: Path,
        val commit: () -> PluginInstallResult,
    ) : java.io.Closeable {
        override fun close() { stage.toFile().deleteRecursively() }
    }

    internal fun prepareZip(zipStream: InputStream, market: MarketPlugin?): PreparedZip {
        Files.createDirectories(installedRoot)
        Files.createDirectories(stagingRoot)
        val stageDir = Files.createTempDirectory(stagingRoot, "stage-")
        try {
            extractZipSafely(zipStream, stageDir)
            val packageRoot = resolvePackageRoot(stageDir)
            val (manifest, warnings) = validatePackage(packageRoot, market)
            return PreparedZip(manifest, stageDir) {
                commitFromVerifiedDir(packageRoot, manifest, warnings, market)
            }
        } catch (e: Throwable) {
            stageDir.toFile().deleteRecursively()
            throw e
        }
    }

    fun installFromDirectory(sourceDir: Path): PluginInstallResult {
        require(Files.isDirectory(sourceDir)) { "插件源目录不存在: $sourceDir" }
        Files.createDirectories(installedRoot)
        Files.createDirectories(stagingRoot)
        val stageDir = Files.createTempDirectory(stagingRoot, "stage-dir-")
        try {
            copyDirectorySafely(sourceDir, stageDir)
            val packageRoot = resolvePackageRoot(stageDir)
            val (manifest, warnings) = validatePackage(packageRoot, null)
            return commitFromVerifiedDir(packageRoot, manifest, warnings, null)
        } finally {
            stageDir.toFile().deleteRecursively()
        }
    }

    fun scanInstalled(): List<Pair<PluginManifest, Path>> {
        if (!Files.isDirectory(installedRoot)) return emptyList()
        val results = mutableListOf<Pair<PluginManifest, Path>>()
        Files.list(installedRoot).use { stream ->
            for (dir in stream) {
                if (!Files.isDirectory(dir)) continue
                val manifestFile = dir.resolve("manifest.json")
                if (!Files.isRegularFile(manifestFile)) continue
                val raw = runCatching { manifestFile.readText() }.getOrNull() ?: continue
                val (manifest, validation) = PluginManifestValidator.parseAndValidate(raw, hostVersion, installed = true)
                if (manifest != null && validation.valid && manifest.id == dir.fileName.toString() &&
                    !manifest.id.startsWith("tellev.") && manifest.id !in officialPluginIdsProvider()
                ) {
                    // 第三方外部安装目录一律强制 official = false，避免伪造官方身份
                    results += manifest.copy(official = false) to dir
                }
            }
        }
        return results.sortedBy { it.first.id }
    }

    fun uninstall(pluginId: String, keepData: Boolean = true): Boolean {
        val target = installedRoot.resolve(pluginId).normalize()
        require(target.startsWith(installedRoot.normalize())) { "非法插件卸载路径: $pluginId" }
        val existed = Files.exists(target)
        if (existed) {
            target.toFile().deleteRecursively()
        }
        if (!keepData) {
            storageManager.deleteAllPluginData(pluginId)
        }
        // Keeping private documents does not authorize the next installation.
        permissionStore.removePlugin(pluginId)
        return existed
    }

    private fun validatePackage(
        packageRoot: Path,
        market: MarketPlugin?,
    ): Pair<PluginManifest, List<ManifestDiagnostic>> {
        val manifestFile = packageRoot.resolve("manifest.json")
        if (!Files.isRegularFile(manifestFile)) {
            throw PluginException("INVALID_PACKAGE", "插件包根目录缺少 manifest.json")
        }
        val rawManifest = manifestFile.readText()
        val (parsed, validation) = PluginManifestValidator.parseAndValidate(rawManifest, hostVersion)
        if (parsed == null || !validation.valid) {
            val detail = validation.errors.joinToString("; ") { "${it.pointer}: ${it.message}" }
            throw PluginException("INVALID_MANIFEST", "插件清单校验失败: $detail")
        }

        // 第三方安装包绝不能伪装为 official 或占用官方 tellev.* 命名空间
        if (parsed.id in officialPluginIdsProvider() || parsed.id.startsWith("tellev.")) {
            throw PluginException("ID_CONFLICT", "插件 ID '${parsed.id}' 与官方内置插件命名空间冲突，禁止覆盖")
        }
        val manifest = parsed.copy(official = false)

        // 校验声明的 main / ui 入口文件真实存在于插件包内
        manifest.main?.let { rel ->
            val file = resolveSafeInside(packageRoot, rel)
            if (!Files.isRegularFile(file)) {
                throw PluginException("MISSING_ENTRY", "清单声明的逻辑入口不存在: $rel")
            }
        }
        manifest.ui?.let { rel ->
            val file = resolveSafeInside(packageRoot, rel)
            if (!Files.isRegularFile(file)) {
                throw PluginException("MISSING_ENTRY", "清单声明的 UI 入口不存在: $rel")
            }
        }

        for (slot in manifest.uiContributions) {
            if (slot.action != "open_ui") continue
            val path = slot.target.ifBlank { manifest.ui.orEmpty() }
            if (!Files.isRegularFile(resolveSafeInside(packageRoot, path))) {
                throw PluginException("MISSING_ENTRY", "清单声明的 UI 入口不存在: $path")
            }
        }

        if (Files.exists(packageRoot.resolve(RECEIPT))) throw PluginException("RESERVED_PATH", RECEIPT)
        if (market != null && !market.matches(parsed)) throw PluginException("MARKET_MISMATCH", manifest.id)
        return manifest to validation.warnings
    }

    private fun commitFromVerifiedDir(
        packageRoot: Path,
        manifest: PluginManifest,
        warnings: List<ManifestDiagnostic>,
        market: MarketPlugin?,
    ): PluginInstallResult {
        val targetDir = installedRoot.resolve(manifest.id).normalize()
        require(targetDir.startsWith(installedRoot.normalize())) { "安装目录越界" }

        var previousVersion: String? = null
        var previousPermissions: Set<PluginPermission> = emptySet()
        var backupDir: Path? = null
        val isUpgrade = Files.isDirectory(targetDir)

        // Receipts are written by the host only. A local ZIP must never supply one.
        if (market != null && isUpgrade) {
            val origin = targetDir.resolve(RECEIPT)
            if (!Files.isRegularFile(origin) || origin.readText() != market.owner) {
                throw PluginException("MARKET_CONFLICT", manifest.id)
            }
        }

        if (isUpgrade) {
            val oldManifestRaw = runCatching { targetDir.resolve("manifest.json").readText() }.getOrNull()
            val oldManifest = oldManifestRaw?.let { PluginManifestValidator.parseAndValidate(it, hostVersion).first }
            previousVersion = oldManifest?.version
            if (market != null && (previousVersion == null ||
                    !market.isNewerThan(previousVersion))
            ) throw PluginException("MARKET_CONFLICT", manifest.id)
            previousPermissions = oldManifest?.permissions?.toSet().orEmpty()
            backupDir = Files.createTempDirectory(stagingRoot, "backup-${manifest.id}-")
            backupDir.toFile().deleteRecursively()
            Files.move(targetDir, backupDir, StandardCopyOption.REPLACE_EXISTING)
        }

        try {
            Files.createDirectories(targetDir.parent)
            copyDirectorySafely(packageRoot, targetDir)
            // 落盘覆盖 sanitized manifest（确保 official=false）
            targetDir.resolve("manifest.json").writeText(
                PluginManifestValidator.json.encodeToString(PluginManifest.serializer(), manifest),
            )
            if (market != null) targetDir.resolve(RECEIPT).writeText(market.owner)
            backupDir?.toFile()?.deleteRecursively()
        } catch (e: Throwable) {
            // 更新失败时回滚旧版本
            runCatching { targetDir.toFile().deleteRecursively() }
            if (backupDir != null && Files.exists(backupDir)) {
                runCatching { Files.move(backupDir, targetDir, StandardCopyOption.REPLACE_EXISTING) }
            }
            throw PluginException("INSTALL_FAILED", "安装插件 '${manifest.id}' 失败并已回滚: ${e.message}", e)
        }

        val addedPermissions = manifest.permissions.toSet() - previousPermissions
        if (!isUpgrade) {
            permissionStore.ensureInitialized(manifest)
        } else {
            // 升级时若有新增高风险权限，确保处于未授权状态等待用户确认
            for (perm in addedPermissions) {
                if (perm.highRisk) {
                    permissionStore.revoke(manifest.id, perm)
                }
            }
        }

        return PluginInstallResult(
            manifest = manifest,
            installDir = targetDir,
            isUpgrade = isUpgrade,
            previousVersion = previousVersion,
            addedPermissions = addedPermissions,
            warnings = warnings,
        )
    }

    private fun extractZipSafely(input: InputStream, destination: Path) {
        val destNorm = destination.normalize()
        var totalBytes = 0L
        var fileCount = 0
        val buffer = ByteArray(8192)
        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                if (name.startsWith("/") || name.contains("..") || name.contains(":")) {
                    throw PluginException("UNSAFE_PATH", "压缩包包含非法路径: ${entry.name}")
                }
                val target = destNorm.resolve(name).normalize()
                if (!target.startsWith(destNorm)) {
                    throw PluginException("UNSAFE_PATH", "压缩包路径穿越越界: ${entry.name}")
                }
                if (entry.isDirectory) {
                    Files.createDirectories(target)
                } else {
                    fileCount++
                    if (fileCount > MAX_FILES) {
                        throw PluginException("PACKAGE_TOO_LARGE", "插件包文件数量超出上限 ($MAX_FILES)")
                    }
                    Files.createDirectories(target.parent)
                    Files.newOutputStream(target).use { out ->
                        while (true) {
                            val read = zis.read(buffer)
                            if (read <= 0) break
                            totalBytes += read
                            if (totalBytes > MAX_TOTAL_BYTES) {
                                throw PluginException("PACKAGE_TOO_LARGE", "插件包解压体积超出上限 (${MAX_TOTAL_BYTES / (1024 * 1024)}MB)")
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                }
                zis.closeEntry()
            }
        }
    }

    private fun copyDirectorySafely(src: Path, dst: Path) {
        val srcNorm = src.normalize()
        val dstNorm = dst.normalize()
        Files.walk(srcNorm).use { stream ->
            stream.forEach { current ->
                if (Files.isSymbolicLink(current)) {
                    throw PluginException("UNSAFE_SYMLINK", "插件包禁止包含符号链接: ${current.fileName}")
                }
                val rel = srcNorm.relativize(current)
                val target = dstNorm.resolve(rel).normalize()
                if (!target.startsWith(dstNorm)) {
                    throw PluginException("UNSAFE_PATH", "复制插件目录发生越界: $rel")
                }
                if (Files.isDirectory(current)) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    Files.copy(current, target, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    /** 兼容根目录直放 manifest.json 或包内单层子目录包裹 manifest.json 两种 ZIP 结构。 */
    private fun resolvePackageRoot(stageDir: Path): Path {
        if (Files.isRegularFile(stageDir.resolve("manifest.json"))) return stageDir
        val children = Files.list(stageDir).use { it.collect(Collectors.toList()) }
            .filter { !it.fileName.toString().startsWith(".") && it.fileName.toString() != "__MACOSX" }
        if (children.size == 1 && Files.isDirectory(children[0]) &&
            Files.isRegularFile(children[0].resolve("manifest.json"))
        ) {
            return children[0]
        }
        return stageDir
    }

    private fun resolveSafeInside(root: Path, relative: String): Path {
        val rootNorm = root.normalize()
        val resolved = rootNorm.resolve(relative).normalize()
        if (!resolved.startsWith(rootNorm)) {
            throw PluginException("UNSAFE_PATH", "路径越界: $relative")
        }
        return resolved
    }

    companion object {
        private const val RECEIPT = ".tellev-market-owner"
        const val MAX_TOTAL_BYTES = 32L * 1024L * 1024L
        const val MAX_FILES = 500
    }
}
