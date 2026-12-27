package app.tellev.core.plugin

/** Only explicitly declared host replacements can become defaults. Dependencies are consumers. */
internal data class PluginApplication(
    val manifest: PluginManifest,
    val profileId: String,
    val previous: PluginManifest?,
    val providers: Map<String, String?>,
    val missing: Set<PluginPermission>,
) {
    val replacements get() = providers.keys

    companion object {
        fun review(manifest: PluginManifest, previous: PluginManifest?, hub: PluginHub): PluginApplication {
            val services = manifest.resolvedServices().map { it.name }
                .filter { it in PluginHub.CORE_REPLACEABLE_SERVICES }
            for (service in services) {
                if (!manifest.permissions.containsAll(PluginHub.requiredProviderGrants(service)) ||
                    service in PluginHub.PAGE_SERVICES && manifest.ui.isNullOrBlank()
                ) throw PluginException("INVALID_MANIFEST", service)
            }
            val profile = hub.profileStore.activeProfile()
            return PluginApplication(
                manifest, profile.id, previous,
                services.associateWith { profile.globalConnections[it] },
                manifest.permissions.toSet() - hub.permissionStore.getRecord(manifest.id).granted,
            )
        }
    }
}
