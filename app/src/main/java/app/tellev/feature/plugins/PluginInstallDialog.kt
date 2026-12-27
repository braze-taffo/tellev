package app.tellev.feature.plugins

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.core.plugin.*
import kotlinx.coroutines.*

internal fun PluginStatusSnapshot.isApplied(
    granted: Set<PluginPermission>,
    profile: PluginProfile?,
): Boolean = enabled && !degraded && state != PluginState.FAILED &&
    granted.containsAll(manifest.permissions) && manifest.resolvedServices().all {
        it.name !in PluginHub.CORE_REPLACEABLE_SERVICES || profile?.globalConnections?.get(it.name) == id
    }

internal class PluginInstallActions(
    val pick: () -> Unit,
    val download: (MarketPlugin) -> Unit,
    val applyInstalled: (String) -> Unit,
)

private class InstallDecision(val application: PluginApplication) {
    val accepted = CompletableDeferred<Boolean>()
}

/** Both file import and the market review the verified package before activating any of its code. */
@Composable
internal fun rememberPluginInstallActions(
    manager: PluginManager,
    report: suspend (String) -> Unit,
): PluginInstallActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var decision by remember { mutableStateOf<InstallDecision?>(null) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var applying by remember { mutableStateOf(false) }

    suspend fun confirm(application: PluginApplication) = withContext(Dispatchers.Main.immediate) {
        val choice = InstallDecision(application)
        decision = choice
        try {
            choice.accepted.await().also { applying = it }
        } finally {
            decision = null
        }
    }

    fun start(market: Boolean = false, action: suspend () -> String?) {
        if (operation != null) return
        operation = scope.launch {
            val message = try {
                withContext(Dispatchers.IO) { action() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when {
                    e is PluginException && e.code == "MARKET_CONFLICT" -> context.getString(R.string.market_conflict)
                    e is PluginException && e.code == "PLUGIN_NOT_READY" -> context.getString(R.string.market_inactive)
                    market -> context.getString(R.string.market_install_error)
                    else -> context.getString(R.string.plugins_install_failed, e.message.orEmpty())
                }
            } finally {
                operation = null
                applying = false
            }
            if (message != null) report(message)
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) start {
            val input = context.contentResolver.openInputStream(uri)
                ?: return@start context.getString(R.string.plugins_install_cannot_open)
            val result = input.use { manager.installAndApply(it, confirm = ::confirm) }
            result?.message(context)
        }
    }

    val review = decision
    if (review != null) {
        PluginInstallDialog(review.application, manager) { review.accepted.complete(it) }
    } else if (operation != null) {
        AlertDialog(
            onDismissRequest = { if (!applying) operation?.cancel() },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {
                if (!applying) TextButton(onClick = { operation?.cancel() }) {
                    Text(stringResource(R.string.plugins_cancel))
                }
            },
        )
    }
    return PluginInstallActions(
        pick = { launcher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
        download = { item ->
            start(market = true) {
                manager.installFromMarket(item, PluginMarket.download(item), ::confirm)
                    ?.let { context.getString(R.string.market_done) }
            }
        },
        applyInstalled = { id ->
            start {
                if (manager.applyInstalled(id, ::confirm)) context.getString(R.string.plugins_applied) else null
            }
        },
    )
}

private fun PluginInstallResult.message(context: Context): String = if (isUpgrade) {
    context.getString(R.string.plugins_install_updated, manifest.name, previousVersion.orEmpty(), manifest.version)
} else {
    context.getString(R.string.plugins_install_success, manifest.name)
}

@Composable
private fun PluginInstallDialog(
    request: PluginApplication,
    manager: PluginManager,
    accept: (Boolean) -> Unit,
) {
    val plugin = request.manifest
    AlertDialog(
        onDismissRequest = { accept(false) },
        title = { Text(plugin.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${plugin.id}  ·  v${plugin.version}", style = MaterialTheme.typography.labelMedium)
                if (request.replacements.isNotEmpty()) {
                    Text(stringResource(R.string.plugins_apply_services), style = MaterialTheme.typography.titleSmall)
                    for ((service, current) in request.providers) {
                        val title = serviceTitles[service]?.let { stringResource(it) } ?: service
                        val old = current?.takeUnless { it == plugin.id }?.let(manager::getPluginManifest)?.name
                        Text(if (old == null) "• $title" else stringResource(R.string.plugins_replace_previous, title, old))
                    }
                }
                if (request.missing.isNotEmpty()) {
                    Text(stringResource(R.string.plugins_apply_permissions), style = MaterialTheme.typography.titleSmall)
                    for (permission in request.missing.sortedByDescending { it.highRisk }) {
                        Text("• " + permissionFriendlyLabel(permission),
                            color = if (permission.highRisk) MaterialTheme.colorScheme.error else LocalContentColor.current)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { accept(true) }) {
                Text(stringResource(if (request.missing.isEmpty()) R.string.plugins_apply else R.string.plugins_grant_and_apply))
            }
        },
        dismissButton = { TextButton(onClick = { accept(false) }) { Text(stringResource(R.string.plugins_cancel)) } },
    )
}
