package app.tellev.feature.creation

import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.CreationPlugin

/** Native editor opened by a plugin keeps that plugin's identity and upstream grants. */
internal class CreationAccess(
    private val hub: PluginHub?,
    val actor: String,
    chain: List<String>,
) {
    val ancestors = chain.distinct()
    private val profile = hub?.profileStore?.activeProfile()?.id

    fun requireAccess(vararg additional: PluginPermission) {
        val active = hub ?: return // Standalone editor tests without a plugin platform.
        val grants = active.permissionStore
        fun check(permission: PluginPermission) = grants.requireCallChainPermission(actor, ancestors, permission)
        check(PluginPermission.SERVICE_CALL)
        check(PluginPermission.UI_REGISTER)
        check(PluginPermission.CREATION_READ)
        additional.forEach(::check)
        val current = active.profileStore.activeProfile()
        if (current.id != profile || !active.isPluginEnabled(actor) ||
            ancestors.any { !active.isPluginEnabled(it) } ||
            (actor == CreationPlugin.ID && active.resolveProviderId(Services.CREATION_UI) != actor)
        ) throw PluginException("UNAVAILABLE", Services.CREATION_UI)
    }

    fun checkDraft(writing: Boolean) {
        if (writing) requireAccess(PluginPermission.CREATION_WRITE) else requireAccess()
    }
}
