package app.tellev.feature.plugins

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.guide.GuideKind
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.feature.guide.GuideOverlay
import app.tellev.feature.update.UpdateViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal class LaunchState(
    private val pending: MutableState<List<String>?>,
    private val manual: MutableState<GuideKind?>,
) {
    val route get() = manual.value?.assetDir ?: pending.value?.firstOrNull()
    val busy get() = route != null || pending.value == null
    val replay get() = manual.value != null
    fun open(kind: GuideKind) { manual.value = kind }
    fun close() {
        if (replay) manual.value = null else pending.value = pending.value.orEmpty().drop(1)
    }
}

@Composable
internal fun rememberLaunchState(version: String, recovery: Boolean): LaunchState {
    val hub = LocalTellevGraph.current.pluginHub
    val pending = rememberSaveable(version) { mutableStateOf<List<String>?>(null) }
    val manual = rememberSaveable { mutableStateOf<GuideKind?>(null) }
    LaunchedEffect(version, recovery) {
        if (!recovery && pending.value == null) {
            val caller = PluginPermissionStore.HOST_SYSTEM_CALLER
            val service = Services.APP_STARTUP
            pending.value = try {
                val target = hub.resolveProviderId(service, caller) ?: throw PluginServiceNotFoundException(service, caller)
                val result = hub.call(caller, service, buildJsonObject { put("currentVersion", version) },
                    explicitProviderPluginId = target, timeoutMs = 4_000L) as? JsonObject
                if (result == null || target != hub.resolveProviderId(service, caller)) emptyList()
                else launchRoutes(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PluginException) {
                emptyList()
            }
        }
    }
    return remember(pending, manual) { LaunchState(pending, manual) }
}

@Composable
internal fun LaunchSurface(state: LaunchState, version: String, onPresets: () -> Unit) {
    val route = state.route ?: return
    val graph = LocalTellevGraph.current
    val hub = graph.pluginHub
    val navigation = LocalModuleNavigation.current ?: return
    val provider = hub.resolveProviderId(Services.APP_GUIDE_UI)
    if (provider == null && !state.replay) {
        LaunchedEffect(route) { state.close() }
        return
    }
    fun dismiss() {
        if (state.route != route) return
        if (!state.replay && provider != null && hub.resolveProviderId(Services.APP_GUIDE_UI) == provider &&
            hub.permissionStore.isGranted(provider, PluginPermission.SETTINGS_WRITE)
        ) {
            when (route) {
                GuideKind.Onboarding.assetDir -> graph.appPreferences.markOnboardingShown(version)
                GuideKind.Update.assetDir -> graph.appPreferences.markUpdateGuideShown(version)
                PRESET_NOTICE -> graph.appPreferences.markPresetLimitUpgradeNoticeHandled()
                COMMUNITY_NOTICE -> graph.appPreferences.markQqGroupNoticeHandled()
            }
        }
        state.close()
    }
    key(route) {
        ModulePage(
            Services.APP_GUIDE_UI, route, navigation.stores, ::dismiss,
            onHost = { dismiss(); navigation.host(it) },
            onPlugin = { id, page -> dismiss(); navigation.plugin(id, page) },
        ) {
            when (route) {
                PRESET_NOTICE, COMMUNITY_NOTICE -> LaunchNotice(
                    route, ::dismiss, onPresets,
                    provider != null && hub.permissionStore.isGranted(provider, PluginPermission.CLIPBOARD),
                )
                else -> GuideOverlay(
                    GuideKind.entries.firstOrNull { it.assetDir == route } ?: GuideKind.Onboarding,
                    onDismiss = ::dismiss,
                )
            }
        }
    }
}

@Composable
private fun LaunchNotice(route: String, close: () -> Unit, onPresets: () -> Unit, canCopy: Boolean) {
    val activityContext = LocalContext.current
    fun closeNotice() = close()
    if (route == PRESET_NOTICE) {
        AlertDialog(
            onDismissRequest = ::closeNotice,
            title = { Text(stringResource(R.string.nav_preset_limit_title)) },
            text = {
                Text(
                    stringResource(R.string.nav_preset_limit_message),
                )
            },
            dismissButton = {
                TextButton(onClick = ::closeNotice) { Text(stringResource(R.string.nav_later)) }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        closeNotice()
                        onPresets()
                    },
                ) { Text(stringResource(R.string.nav_go_to_preset_settings)) }
            },
        )
    } else {
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = ::closeNotice,
            title = { Text(stringResource(R.string.nav_qq_group_title)) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(
                        painter = painterResource(R.drawable.qq_group_qrcode),
                        contentDescription = stringResource(R.string.nav_qq_qrcode_desc),
                        modifier = Modifier
                            .size(216.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.nav_qq_group_name),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.nav_qq_group_number),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.nav_qq_group_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = ::closeNotice) { Text(stringResource(R.string.nav_got_it)) }
            },
            confirmButton = {
                if (canCopy) TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString("754350480"))
                        Toast.makeText(activityContext, activityContext.getString(R.string.nav_group_number_copied), Toast.LENGTH_SHORT).show()
                        closeNotice()
                    },
                ) { Text(stringResource(R.string.nav_copy_group_number)) }
            },
        )
    }
}

/** Installing an APK always requires an explicit confirmation for a known release. */
@Composable
internal fun ReleaseDialog(updateViewModel: UpdateViewModel, currentVersion: String) {
    val activityContext = LocalContext.current
    val offers = LocalTellevGraph.current.releases
    val request by offers.requested.collectAsState()
    val updateState by updateViewModel.uiState.collectAsState()
    var dismissedUpdateVersion by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingUpdate = request?.info ?: updateState.pendingUpdate
    if (pendingUpdate != null && (request != null || dismissedUpdateVersion != pendingUpdate.version)) {
        fun dismiss() {
            dismissedUpdateVersion = pendingUpdate.version
            request?.let { offers.requested.compareAndSet(it, null) }
        }
        AlertDialog(
            onDismissRequest = { dismiss() },
            title = { Text(stringResource(R.string.nav_update_title)) },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.nav_update_message, pendingUpdate.tagName, currentVersion),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (pendingUpdate.apkSize > 0) {
                        val apkSizeText = "%.1f".format(pendingUpdate.apkSize / 1024f / 1024f)
                        Text(
                            text = stringResource(R.string.nav_update_apk_size, apkSizeText),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (pendingUpdate.releaseNotes.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = pendingUpdate.releaseNotes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { dismiss() }) {
                    Text(stringResource(R.string.nav_later))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        dismiss()
                        updateViewModel.downloadAndInstall(pendingUpdate)
                        Toast.makeText(activityContext, activityContext.getString(R.string.nav_update_download_started), Toast.LENGTH_SHORT).show()
                    },
                ) { Text(stringResource(R.string.nav_update_now)) }
            },
        )
    }
}
