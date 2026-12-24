package app.tellev.core.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class GrantProposal(val manifest: PluginManifest, val permissions: Set<PluginPermission>)

/** No persisted grant is written before the user confirms. Process death simply reopens the review. */
open class PluginGrantReview {
    private val choice = CompletableDeferred<Map<String, Set<PluginPermission>>>()
    private val requests = MutableStateFlow<List<GrantProposal>>(emptyList())
    private val initialized = MutableStateFlow(false)
    internal val pending = requests.asStateFlow()
    internal val ready = initialized.asStateFlow()

    internal open suspend fun decide(proposals: List<GrantProposal>): Map<String, Set<PluginPermission>> {
        if (proposals.isEmpty()) return emptyMap()
        requests.value = proposals
        return try {
            choice.await()
        } finally {
            requests.value = emptyList()
        }
    }

    internal fun submit(selected: Map<String, Set<PluginPermission>>) {
        val current = requests.value
        if (current.isEmpty()) return
        choice.complete(current.associate { item ->
            item.manifest.id to (selected[item.manifest.id].orEmpty() intersect item.permissions)
        })
    }

    internal fun finish() { initialized.value = true }
}

/** The built-in Kotlin descriptors are assembled here, just as packages declare permissions in JSON. */
internal fun PluginManifest.withServiceDeclarations(): PluginManifest {
    val services = resolvedServices().map { it.name }
    val required = buildSet {
        addAll(permissions)
        if (services.any { it in PluginHub.CORE_REPLACEABLE_SERVICES }) add(PluginPermission.SERVICE_REPLACE)
        if (services.any { it in PluginHub.PAGE_SERVICES }) add(PluginPermission.UI_REGISTER)
    }
    return copy(permissions = required.toList())
}
