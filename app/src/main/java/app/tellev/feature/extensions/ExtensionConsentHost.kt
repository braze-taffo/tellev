package app.tellev.feature.extensions

import android.widget.Toast
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.extension.ExtensionEvent
import app.tellev.core.extension.ExtensionPermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

internal fun ExtensionEvent.pendingPermission(): PendingExtensionPermission? {
    if (name != "permission_requested" || extensionId == null) return null
    val request = (payload["requestId"] as? JsonPrimitive)?.content ?: return null
    val value = (payload["permission"] as? JsonPrimitive)?.content ?: return null
    val permission = ExtensionPermission.entries.singleOrNull { it.name == value } ?: return null
    return PendingExtensionPermission(request, extensionId, permission)
}

/** The user can answer even if extensions.ui is replaced, closed or disabled. No approval RPC exists. */
@Composable
internal fun ExtensionConsentHost() {
    val graph = LocalTellevGraph.current
    val context = LocalContext.current
    val host = graph.extensionHost
    val scope = rememberCoroutineScope()
    var pending by remember(host) { mutableStateOf<List<PendingExtensionPermission>>(emptyList()) }
    fun requests() = host.snapshotHostEvents().mapNotNull { it.pendingPermission() }.distinctBy { it.requestId }
    LaunchedEffect(host) {
        host.events.filter { it.name == "permission_requested" || it.name == "permission_resolved" }
            .onStart { pending = requests() }
            .collect { pending = requests() }
    }
    val request = pending.firstOrNull() ?: return
    fun respond(approved: Boolean) {
        if (request !in pending) return
        pending = pending - request
        scope.launch {
            if (request !in requests()) return@launch
            try {
                if (approved) graph.permissionManager.grantPermission(request.extensionId, request.permission)
                host.deliverPermissionResult(request.requestId, approved)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                host.deliverPermissionResult(request.requestId, false)
                Toast.makeText(context, context.getString(R.string.extvm_permission_request_failed,
                    error.javaClass.simpleName), Toast.LENGTH_SHORT).show()
            }
        }
    }
    AlertDialog(
        onDismissRequest = { respond(false) },
        title = { Text(stringResource(R.string.ext_permission_dialog_title)) },
        text = { Text(stringResource(R.string.ext_permission_dialog_body, request.extensionId, request.permission.name)) },
        confirmButton = { TextButton(onClick = { respond(true) }) { Text(stringResource(R.string.ext_permission_allow)) } },
        dismissButton = { TextButton(onClick = { respond(false) }) { Text(stringResource(R.string.ext_permission_deny)) } },
    )
}
