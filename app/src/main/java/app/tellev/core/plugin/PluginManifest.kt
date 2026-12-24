package app.tellev.core.plugin

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 统一插件权限枚举（对应架构需求 8.1）。
 * 所有权限默认需由用户显式审阅，且可随时授予或撤销。
 */
@Serializable
enum class PluginPermission(val wireName: String, val highRisk: Boolean) {
    @SerialName("character.read")
    CHARACTER_READ("character.read", false),

    @SerialName("chat.read")
    CHAT_READ("chat.read", false),

    @SerialName("chat.write")
    CHAT_WRITE("chat.write", true),

    @SerialName("prompt.modify")
    PROMPT_MODIFY("prompt.modify", true),

    @SerialName("llm.invoke")
    LLM_INVOKE("llm.invoke", true),

    @SerialName("network")
    NETWORK("network", true),

    @SerialName("files")
    FILES("files", true),

    @SerialName("media")
    MEDIA("media", false),

    @SerialName("clipboard")
    CLIPBOARD("clipboard", true),

    @SerialName("microphone")
    MICROPHONE("microphone", true),

    @SerialName("storage")
    STORAGE("storage", false),

    @SerialName("events")
    EVENTS("events", false),

    @SerialName("service.call")
    SERVICE_CALL("service.call", false),

    @SerialName("ui.register")
    UI_REGISTER("ui.register", false),

    @SerialName("settings.read")
    SETTINGS_READ("settings.read", false),

    @SerialName("settings.write")
    SETTINGS_WRITE("settings.write", true),

    @SerialName("character.write")
    CHARACTER_WRITE("character.write", true),

    @SerialName("worldbook.read")
    WORLDBOOK_READ("worldbook.read", true),

    @SerialName("worldbook.write")
    WORLDBOOK_WRITE("worldbook.write", true),

    @SerialName("preset.read")
    PRESET_READ("preset.read", true),

    @SerialName("preset.write")
    PRESET_WRITE("preset.write", true),

    @SerialName("creation.read")
    CREATION_READ("creation.read", true),

    @SerialName("creation.write")
    CREATION_WRITE("creation.write", true),

    @SerialName("wechat.read")
    WECHAT_READ("wechat.read", true),

    @SerialName("wechat.write")
    WECHAT_WRITE("wechat.write", true),

    @SerialName("settings.manage")
    SETTINGS_MANAGE("settings.manage", true),

    @SerialName("provider.manage")
    PROVIDER_MANAGE("provider.manage", true),

    @SerialName("media.manage")
    MEDIA_MANAGE("media.manage", true),

    @SerialName("persona.manage")
    PERSONA_MANAGE("persona.manage", true),

    @SerialName("secrets.manage")
    SECRETS_MANAGE("secrets.manage", true),

    @SerialName("backup.manage")
    BACKUP_MANAGE("backup.manage", true),

    @SerialName("compat.invoke")
    COMPAT_INVOKE("compat.invoke", true),

    @SerialName("service.replace")
    SERVICE_REPLACE("service.replace", true);

    companion object {
        fun fromWire(value: String): PluginPermission? = entries.firstOrNull { it.wireName == value }
    }
}

/**
 * 插件生命周期加载策略。
 */
@Serializable
enum class PluginLifecyclePolicy {
    @SerialName("on_demand")
    ON_DEMAND,

    @SerialName("eager")
    EAGER,

    @SerialName("background_events")
    BACKGROUND_EVENTS,
}

/**
 * 插件提供的服务声明。允许任意自定义命名空间，无官方白名单限制。
 */
@Serializable
data class ServiceDeclaration(
    val name: String,
    val version: String = "1.0.0",
    val description: String = "",
    val streaming: Boolean = false,
    val replaceable: Boolean = true,
)

/**
 * 声明式 UI 插槽贡献描述。
 */
@Serializable
data class UiSlotContribution(
    val id: String,
    val slot: String,
    val type: String = "button", // button | menu_item | nav_item | setting | status_bar | banner | page_entry | widget
    val label: String,
    val icon: String = "",
    val order: Int = 100,
    val action: String = "", // open_ui | invoke_action | emit_event
    val target: String = "", // 页面路径 / 动作名 / 事件名
    val description: String = "",
    val badge: String = "",
    val metadata: JsonObject = JsonObject(emptyMap()),
)

/**
 * 通用内容归属声明（例如 `<wechat>`, `<moments>`, `[image]`, `<inventory>`）。
 * 解决微信块与正文生图等跨插件内容冲突，避免在宿主或其它插件中硬编码解析特判。
 */
@Serializable
data class ContentRegionDeclaration(
    val id: String,
    val tag: String,
    val openPattern: String = "",
    val closePattern: String = "",
    val exclusive: Boolean = true,
    val priority: Int = 100,
    val description: String = "",
)

/**
 * 统一插件清单（manifest.json）。官方自带插件与第三方插件完全使用同一结构。
 */
@Serializable
data class PluginManifest(
    val id: String,
    val name: String,
    val version: String,
    val author: String = "",
    val description: String = "",
    val icon: String = "",
    val minHostVersion: String = "1.7.0",
    val official: Boolean = false,
    val category: String = "general",
    val main: String? = null,
    val ui: String? = null,
    val provides: List<String> = emptyList(),
    val serviceSpecs: List<ServiceDeclaration> = emptyList(),
    val requires: List<String> = emptyList(),
    val optional: List<String> = emptyList(),
    val publishes: List<String> = emptyList(),
    val listens: List<String> = emptyList(),
    val uiContributions: List<UiSlotContribution> = emptyList(),
    val contentRegions: List<ContentRegionDeclaration> = emptyList(),
    val permissions: List<PluginPermission> = emptyList(),
    val lifecycle: PluginLifecyclePolicy = PluginLifecyclePolicy.ON_DEMAND,
    val extra: Map<String, JsonElement> = emptyMap(),
) {
    /** 合并简洁字符串列表 `provides` 与详细 `serviceSpecs` 后的完整服务声明列表。 */
    fun resolvedServices(): List<ServiceDeclaration> {
        val byName = linkedMapOf<String, ServiceDeclaration>()
        for (spec in serviceSpecs) {
            if (spec.name.isNotBlank()) byName[spec.name] = spec
        }
        for (name in provides) {
            if (name.isNotBlank() && name !in byName) {
                byName[name] = ServiceDeclaration(name = name)
            }
        }
        return byName.values.toList()
    }
}

/**
 * 清单校验诊断条目，携带 JSON Pointer 路径，方便在插件详情页和 CLI 中精确展示问题。
 */
@Serializable
data class ManifestDiagnostic(
    val pointer: String,
    val severity: String, // "error" | "warning"
    val message: String,
)

data class ManifestValidationResult(
    val valid: Boolean,
    val diagnostics: List<ManifestDiagnostic>,
) {
    val errors: List<ManifestDiagnostic> get() = diagnostics.filter { it.severity == "error" }
    val warnings: List<ManifestDiagnostic> get() = diagnostics.filter { it.severity == "warning" }
}

/**
 * 插件清单严格校验器（纯 Kotlin，可在 Android 与 JVM 单测共用）。
 */
object PluginManifestValidator {
    private val ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")
    private val SERVICE_NAME_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{1,79}$")
    private val SEMVER_REGEX = Regex("^\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z.-]+)?$")
    private val VALID_UI_TYPES = setOf(
        "button", "menu_item", "nav_item", "setting", "status_bar", "banner", "page_entry", "widget",
    )

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        isLenient = false
    }

    fun parseAndValidate(
        rawJson: String,
        hostVersion: String = PluginPlatformConstants.HOST_VERSION,
        installed: Boolean = false,
    ): Pair<PluginManifest?, ManifestValidationResult> {
        val manifest = try {
            json.decodeFromString(PluginManifest.serializer(), rawJson)
        } catch (e: Exception) {
            return null to ManifestValidationResult(
                valid = false,
                diagnostics = listOf(
                    ManifestDiagnostic("/", "error", "manifest.json 解析失败: ${e.message ?: "格式无效"}"),
                ),
            )
        }
        return manifest to validate(manifest, hostVersion, installed)
    }

    fun validate(
        manifest: PluginManifest,
        hostVersion: String = PluginPlatformConstants.HOST_VERSION,
        installed: Boolean = false,
    ): ManifestValidationResult {
        val diagnostics = mutableListOf<ManifestDiagnostic>()

        if (!ID_REGEX.matches(manifest.id)) {
            diagnostics += ManifestDiagnostic(
                "/id",
                "error",
                "插件 ID '${manifest.id}' 不合法，须为 2-64 位小写字母、数字、点、短横线或下划线",
            )
        }
        if (manifest.name.isBlank() || manifest.name.length > 64) {
            diagnostics += ManifestDiagnostic("/name", "error", "插件名称不能为空且不超过 64 个字符")
        }
        if (!SEMVER_REGEX.matches(manifest.version)) {
            diagnostics += ManifestDiagnostic("/version", "error", "版本号 '${manifest.version}' 必须遵循 SemVer (x.y.z)")
        }
        if (manifest.minHostVersion.isNotBlank()) {
            if (!SEMVER_REGEX.matches(manifest.minHostVersion)) {
                diagnostics += ManifestDiagnostic("/minHostVersion", "error", "minHostVersion 格式无效")
            } else if (compareSemver(hostVersion, manifest.minHostVersion) < 0) {
                diagnostics += ManifestDiagnostic(
                    "/minHostVersion",
                    "error",
                    "需要宿主版本 >= ${manifest.minHostVersion}，当前宿主版本为 $hostVersion",
                )
            }
        }

        validateRelativePath(manifest.main, "/main", diagnostics)
        validateRelativePath(manifest.ui, "/ui", diagnostics)
        validateRelativePath(manifest.icon.takeIf { it.contains('/') || it.contains('.') }, "/icon", diagnostics)

        manifest.resolvedServices().forEachIndexed { idx, spec ->
            if (!SERVICE_NAME_REGEX.matches(spec.name) || spec.name.startsWith("host.")) {
                diagnostics += ManifestDiagnostic(
                    "/provides/$idx",
                    "error",
                    "服务名 '${spec.name}' 格式不合法",
                )
            }
        }
        manifest.requires.forEachIndexed { idx, dep ->
            if (!SERVICE_NAME_REGEX.matches(dep)) {
                diagnostics += ManifestDiagnostic("/requires/$idx", "error", "依赖服务名 '$dep' 格式不合法")
            }
        }
        manifest.optional.forEachIndexed { idx, dep ->
            if (!SERVICE_NAME_REGEX.matches(dep)) {
                diagnostics += ManifestDiagnostic("/optional/$idx", "error", "可选依赖服务名 '$dep' 格式不合法")
            }
        }

        val seenUiIds = mutableSetOf<String>()
        manifest.uiContributions.forEachIndexed { idx, ui ->
            if (ui.id.isBlank() || !seenUiIds.add(ui.id)) {
                diagnostics += ManifestDiagnostic("/uiContributions/$idx/id", "error", "UI 贡献 ID 不能为空或重复: '${ui.id}'")
            }
            // A previously installed plugin must stay visible for update/removal. Keep the old
            // structural checks and report newly diagnosed declaration mistakes as warnings there.
            if (installed && (ui.slot.isBlank() || ui.label.isBlank())) {
                diagnostics += ManifestDiagnostic("/uiContributions/$idx", "error", "UI 插槽和标签不能为空")
            }
            val issues = validateSlot(ui, manifest, "/uiContributions/$idx")
            diagnostics += if (installed) issues.map { it.copy(severity = "warning") } else issues
            if (ui.type !in VALID_UI_TYPES) {
                diagnostics += ManifestDiagnostic("/uiContributions/$idx/type", "warning", "未知 UI 贡献类型 '${ui.type}'，将按 button 降级")
            }
        }

        val seenRegionIds = mutableSetOf<String>()
        manifest.contentRegions.forEachIndexed { idx, region ->
            if (region.id.isBlank() || !seenRegionIds.add(region.id)) {
                diagnostics += ManifestDiagnostic("/contentRegions/$idx/id", "error", "内容区域 ID 不能为空或重复")
            }
            if (region.tag.isBlank() && region.openPattern.isBlank()) {
                diagnostics += ManifestDiagnostic("/contentRegions/$idx/tag", "error", "内容区域必须提供 tag 或 openPattern")
            }
        }

        val subscriptionSeverity = if (installed) "warning" else "error"
        if (manifest.listens.any { it.isBlank() }) {
            diagnostics += ManifestDiagnostic("/listens", subscriptionSeverity, "事件名称不能为空")
        }
        fun checkSubscription(required: PluginPermission) {
            if (required !in manifest.permissions) {
                diagnostics += ManifestDiagnostic("/permissions", subscriptionSeverity, "使用所列事件需要声明 " + required.wireName)
            }
        }
        if (manifest.publishes.any { it.isBlank() || it == "*" || it in PluginPlatformConstants.Events.hostOnly }) {
            diagnostics += ManifestDiagnostic("/publishes", subscriptionSeverity, "请声明可发布的自定义事件")
        }
        if (manifest.listens.isNotEmpty() || manifest.publishes.isNotEmpty()) checkSubscription(PluginPermission.EVENTS)
        if (manifest.listens.any { it in PluginPlatformConstants.Events.chat }) checkSubscription(PluginPermission.CHAT_READ)
        if (manifest.listens.any { it in PluginPlatformConstants.Events.phone }) checkSubscription(PluginPermission.WECHAT_READ)
        if (manifest.listens.any { it == PluginPlatformConstants.Events.MEDIA_LIBRARY_CHANGED ||
                it == PluginPlatformConstants.Events.AUDIO_TTS_CHANGED }) checkSubscription(PluginPermission.MEDIA)
        if (PluginPlatformConstants.Events.CHARACTER_CHANGED in manifest.listens) checkSubscription(PluginPermission.CHARACTER_READ)

        return ManifestValidationResult(
            valid = diagnostics.none { it.severity == "error" },
            diagnostics = diagnostics,
        )
    }

    internal fun validateSlot(ui: UiSlotContribution, manifest: PluginManifest, path: String): List<ManifestDiagnostic> =
        buildList {
            fun invalid(field: String, reason: String) {
                add(ManifestDiagnostic(path + "/" + field, "error", reason))
            }
            if (ui.slot !in PluginPlatformConstants.Slots.all) invalid("slot", "宿主没有此插槽 " + ui.slot)
            if (ui.label.isBlank()) invalid("label", "请输入显示文字")
            if (ui.type == "widget") {
                if (ui.action != "open_ui") invalid("action", "widget requires open_ui")
                if (ui.slot in setOf(PluginPlatformConstants.Slots.CHAT_MESSAGE_MENU, PluginPlatformConstants.Slots.CHAT_BACKGROUND)) {
                    invalid("slot", "widget requires an inline or overlay slot")
                }
            }
            if (PluginPermission.UI_REGISTER !in manifest.permissions) {
                add(ManifestDiagnostic("/permissions", "error", "使用插槽需要声明 ui.register"))
            }
            when (ui.action) {
                "open_ui" -> {
                    val target = ui.target.ifBlank { manifest.ui.orEmpty() }
                    validateRelativePath(target, path + "/target", this)
                }
                "emit_event" -> {
                    if (ui.target.isBlank() || ui.target == "*" || ui.target in PluginPlatformConstants.Events.hostOnly) {
                        invalid("target", "请选择可发布的自定义事件")
                    }
                    if (PluginPermission.EVENTS !in manifest.permissions) invalid("action", "发布事件需要声明 events")
                }
                "", "invoke_action" -> if (manifest.main == null) invalid("action", "注册点击动作需要 main 脚本")
                else -> invalid("action", "未知插槽动作 " + ui.action)
            }
        }

    private fun validateRelativePath(path: String?, pointer: String, out: MutableList<ManifestDiagnostic>) {
        if (path == null) return
        if (path.isBlank()) {
            out += ManifestDiagnostic(pointer, "error", "入口路径不能为空白")
            return
        }
        if (path.startsWith("/") || path.startsWith("\\") || path.contains(":")) {
            out += ManifestDiagnostic(pointer, "error", "路径 '$path' 必须为相对插件目录的相对路径")
            return
        }
        val segments = path.replace('\\', '/').split('/')
        if (segments.any { it == ".." || it == "." }) {
            out += ManifestDiagnostic(pointer, "error", "路径 '$path' 禁止包含 '..' 或 '.' 越界段")
        }
    }

    internal fun compareSemver(a: String, b: String): Int {
        val pa = a.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        val pb = b.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        for (i in 0 until 3) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
