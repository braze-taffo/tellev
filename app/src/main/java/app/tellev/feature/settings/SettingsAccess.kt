package app.tellev.feature.settings

import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services

/** The system renders the controls. No credential, picker URI or backup bytes go back to JS. */
internal class SettingsAccess(
    private val hub: PluginHub?,
    val actor: String,
    chain: List<String>,
) {
    val ancestors = chain.distinct()
    private val profile = hub?.profileStore?.activeProfile()?.id
    fun allows(vararg requested: PluginPermission): Boolean {
        val active = hub ?: return true
        if (profile != active.profileStore.activeProfile().id ||
            (actor == SettingsPlugin.ID && active.resolveProviderId(Services.SETTINGS_UI) != actor)
        ) return false
        return (ancestors + actor).all { id ->
            active.isPluginEnabled(id) &&
                (requested.toList() + listOf(UI_REGISTER, SERVICE_CALL, STORAGE)).all {
                    active.permissionStore.isGranted(id, it)
                }
        }
    }
    val providers get() = allows(PROVIDER_MANAGE, SECRETS_MANAGE)
    val media get() = allows(MEDIA_MANAGE, MEDIA, SECRETS_MANAGE, NETWORK)
    val tts get() = allows(SETTINGS_MANAGE, PROVIDER_MANAGE, SECRETS_MANAGE, MEDIA, NETWORK)
    val presets get() = allows(PRESET_READ, PRESET_WRITE)
    val secrets get() = allows(SECRETS_MANAGE)
    val personas get() = allows(PERSONA_MANAGE)
    val backup get() = allows(BACKUP_MANAGE, FILES)
    val appearance get() = allows(SETTINGS_READ, SETTINGS_WRITE)
    val preferences get() = allows(SETTINGS_MANAGE)
    val network get() = allows(NETWORK)
    val files get() = allows(FILES)
}
