package app.tellev.feature.settings

import app.tellev.TellevGraph
import app.tellev.core.plugin.BuiltinNativePlugin
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginManifest
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.feature.settings.controller.AppearanceSettingsController
import app.tellev.ui.theme.InterfaceStyle
import app.tellev.ui.theme.ThemeAccent
import app.tellev.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The replaceable settings.read/write contract stays compatible with round four. */
internal data class Appearance(
    val themeMode: ThemeMode,
    val themeAccent: ThemeAccent,
    val interfaceStyle: InterfaceStyle,
    val chatBubbleAlpha: Float,
    val chatFontSizeSp: Int,
    val chatImmersive: Boolean,
) {
    fun json() = buildJsonObject {
        put("themeMode", themeMode.name)
        put("themeAccent", themeAccent.name)
        put("interfaceStyle", interfaceStyle.name)
        put("chatBubbleAlpha", chatBubbleAlpha)
        put("chatFontSizeSp", chatFontSizeSp)
        put("chatImmersive", chatImmersive)
    }

    fun withValue(key: String, value: JsonPrimitive): Appearance {
        fun invalid(): Nothing = throw PluginException("INVALID_PARAMS", Services.SETTINGS_WRITE)
        return when (key) {
            "themeMode" -> copy(themeMode = ThemeMode.entries.find { it.name == value.content } ?: invalid())
            "themeAccent" -> copy(themeAccent = ThemeAccent.entries.find { it.name == value.content } ?: invalid())
            "interfaceStyle" -> copy(interfaceStyle = InterfaceStyle.entries.find { it.name == value.content } ?: invalid())
            "chatBubbleAlpha" -> copy(chatBubbleAlpha = value.floatOrNull?.takeIf { !value.isString && it in 0f..1f } ?: invalid())
            "chatFontSizeSp" -> copy(chatFontSizeSp = value.intOrNull?.takeIf { !value.isString && it in 14..20 } ?: invalid())
            "chatImmersive" -> copy(chatImmersive = value.booleanOrNull?.takeUnless { value.isString } ?: invalid())
            else -> invalid()
        }
    }
}

internal class SettingsPlugin(
    private val read: () -> Appearance,
    private val editLock: Any = Any(),
    private val apply: (String, Appearance) -> Unit,
) : BuiltinNativePlugin {
    override val manifest = PluginManifest(
        id = ID, name = "设置中心", version = "1.0.0", official = true, category = "system",
        description = "管理外观、模型供应商、媒体、人设、预设和备份。每个分区遵循用户授权。",
        permissions = listOf(
            PluginPermission.UI_REGISTER, PluginPermission.SERVICE_CALL, PluginPermission.STORAGE,
            PluginPermission.SETTINGS_READ, PluginPermission.SETTINGS_WRITE,
            PluginPermission.SETTINGS_MANAGE, PluginPermission.PROVIDER_MANAGE, PluginPermission.MEDIA_MANAGE,
            PluginPermission.PERSONA_MANAGE, PluginPermission.PRESET_READ, PluginPermission.PRESET_WRITE, PluginPermission.SECRETS_MANAGE,
            PluginPermission.BACKUP_MANAGE, PluginPermission.FILES, PluginPermission.MEDIA, PluginPermission.NETWORK,
            PluginPermission.CLIPBOARD,
        ),
        provides = listOf(Services.SETTINGS_UI, Services.SETTINGS_READ, Services.SETTINGS_WRITE),
        optional = listOf(
            Services.SETTINGS_WRITE, Services.LLM_MODELS, Services.AUDIO_TTS,
            Services.MEDIA_CONNECT, Services.MEDIA_GENERATE, Services.IMAGE_GENERATE, Services.PRESET_LIST,
        ),
    )

    override suspend fun activate(hub: PluginHub) {
        hub.provideService(ID, Services.SETTINGS_UI, "设置主页和详情页") { _, _ ->
            buildJsonObject { put("pluginId", ID); put("mode", "compose") }
        }
        hub.provideService(ID, Services.SETTINGS_READ, "读取外观偏好") { _, _ -> readAppearance() }
        hub.provideService(ID, Services.SETTINGS_WRITE, "更新单项外观偏好") { _, params -> writeAppearance(params) }
    }

    internal fun readAppearance(): JsonObject = read().json()

    internal fun writeAppearance(params: JsonObject): JsonObject = synchronized(editLock) {
        val key = params.textField("key")
        val next = read().withValue(key, params.field("value"))
        apply(key, next)
        // A write grant alone must not reveal any other preferences.
        buildJsonObject { put("key", key); put("value", next.json().getValue(key)) }
    }

    companion object { const val ID = "tellev.settings" }
}

internal fun settingsPlugin(graph: TellevGraph): SettingsPlugin {
    val controller = AppearanceSettingsController(
        graph.appPreferences, graph.themeModeFlow, graph.themeAccentFlow,
        graph.chatBubbleAlphaFlow, graph.chatFontSizeSpFlow, graph.chatImmersiveFlow,
        graph.interfaceStyleFlow, MutableStateFlow(SettingsUiState()),
    )
    return SettingsPlugin(editLock = graph.appPreferences, read = {
        Appearance(
            graph.themeModeFlow.value, graph.themeAccentFlow.value, graph.interfaceStyleFlow.value,
            graph.chatBubbleAlphaFlow.value, graph.chatFontSizeSpFlow.value, graph.chatImmersiveFlow.value,
        )
    }, apply = { key, settings ->
        when (key) {
            "themeMode" -> controller.setThemeMode(settings.themeMode)
            "themeAccent" -> controller.setThemeAccent(settings.themeAccent)
            "interfaceStyle" -> controller.setInterfaceStyle(settings.interfaceStyle)
            "chatBubbleAlpha" -> controller.setChatBubbleAlpha(settings.chatBubbleAlpha)
            "chatFontSizeSp" -> controller.setChatFontSizeSp(settings.chatFontSizeSp)
            "chatImmersive" -> controller.setChatImmersive(settings.chatImmersive)
        }
        graph.pluginHub.postConfigChange(SettingsPlugin.ID, key)
    })
}
