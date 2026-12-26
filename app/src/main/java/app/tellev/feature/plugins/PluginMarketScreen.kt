package app.tellev.feature.plugins

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.ui.PageEmptyState
import app.tellev.ui.PageMargin
import app.tellev.ui.PageSearchField
import app.tellev.ui.PageToolbar
import app.tellev.ui.pageWidth
import app.tellev.core.plugin.*
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PluginMarketScreen(
    manager: PluginManager,
    onBack: () -> Unit,
    onOpen: (String, String) -> Unit,
    onReview: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val plugins by manager.plugins.collectAsState()
    val grants by manager.hub.permissionStore.state.collectAsState()
    val installed = remember(plugins) { plugins.associateBy { it.id } }
    val urls = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var catalog by remember { mutableStateOf<MarketPage?>(null) }
    // At most one page (24 thumbnails). The detail dialog reuses the list's bitmap.
    val covers = remember(catalog) { mutableMapOf<String, ImageBitmap>() }
    var loading by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf<MarketPlugin?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    var done by remember { mutableStateOf(false) }
    BackHandler { if (!busy) onBack() }
    LaunchedEffect(query, page, retry) {
        loading = true
        catalog = null
        try {
            if (query.isNotEmpty()) delay(350)
            catalog = PluginMarket.list(query.trim(), page)
            loading = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loading = false
        }
    }
    Scaffold(modifier = modifier, topBar = {
        PageToolbar(
            title = stringResource(R.string.market_title),
            backLabel = stringResource(R.string.market_back), onBack = onBack,
            actions = {
                TextButton(onClick = { urls.openUri(PluginMarket.WEB + "#publish") }) {
                    Text(stringResource(R.string.market_publish))
                }
            },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).pageWidth().padding(horizontal = PageMargin)) {
            PageSearchField(
                value = query, onValueChange = { query = it.take(80); page = 1 },
                placeholder = stringResource(R.string.market_search),
            ) {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = ""; page = 1 }) {
                        Icon(Icons.Default.Close, stringResource(R.string.plugins_conn_clear))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            val result = catalog
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                result == null -> PageEmptyState(
                    Icons.Outlined.CloudOff, stringResource(R.string.market_fetch_error), null,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    Button(onClick = { retry++ }) { Text(stringResource(R.string.market_retry)) }
                }
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)) {
                    if (result.items.isEmpty()) item {
                        PageEmptyState(Icons.Outlined.Search, stringResource(R.string.market_empty), null)
                    }
                    items(result.items, key = { it.id }) { item ->
                        Card(
                            onClick = { selected = item; done = false; error = 0 }, modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                MarketHeading(item, covers)
                                if (item.description.isNotBlank()) {
                                    Text(item.description, maxLines = 3, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(
                                    stringResource(actionLabel(item, installed[item.id]), item.minHostVersion),
                                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                    item {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { page-- }, enabled = page > 1) { Text(stringResource(R.string.market_prev)) }
                            TextButton(onClick = { retry++ }) { Text(stringResource(R.string.market_refresh)) }
                            TextButton(onClick = { page++ }, enabled = result.more) { Text(stringResource(R.string.market_next)) }
                        }
                    }
                }
            }
        }
    }
    selected?.let { item ->
        val local = installed[item.id]
        val label = actionLabel(item, local)
        val permissions = grants[item.id]?.granted.orEmpty()
        val active = local?.enabled == true && !local.degraded && local.state != PluginState.FAILED
        val canOpen = active && !local?.manifest?.ui.isNullOrBlank() && PluginPermission.UI_REGISTER in permissions
        val canInstall = label == R.string.market_install || label == R.string.market_update
        AlertDialog(
            onDismissRequest = { if (!busy) selected = null },
            title = { MarketHeading(item, covers, dialog = true) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("@${item.owner}  ·  v${item.version}  ·  ${(item.size + 1023) / 1024} KiB")
                    Text(item.id, style = MaterialTheme.typography.labelMedium)
                    Text(item.description)
                    Text(stringResource(R.string.market_perms), style = MaterialTheme.typography.titleSmall)
                    if (item.permissions.isEmpty()) Text(stringResource(R.string.market_none))
                    item.permissions.forEach { wire ->
                        val perm = PluginPermission.fromWire(wire)
                        Text("• " + if (perm == null) wire else permissionFriendlyLabel(perm),
                            color = if (perm?.highRisk == true) MaterialTheme.colorScheme.error else LocalContentColor.current)
                    }
                    when {
                        busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        error != 0 -> Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                        done && !active -> Text(stringResource(R.string.market_inactive), color = MaterialTheme.colorScheme.error)
                        done -> Text(stringResource(R.string.market_done), color = MaterialTheme.colorScheme.primary)
                        canInstall -> Text(stringResource(R.string.market_notice))
                        label == R.string.market_incompatible -> Text(stringResource(label, item.minHostVersion))
                        else -> Text(stringResource(label))
                    }
                }
            },
            confirmButton = {
                if (!busy && canInstall && !done) {
                    Button(onClick = {
                        busy = true
                        error = 0
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    manager.installMarket(item, PluginMarket.download(item))
                                }
                                done = true
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = if (e is PluginException && e.code == "MARKET_CONFLICT") {
                                    R.string.market_conflict
                                } else R.string.market_install_error
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text(stringResource(label)) }
                } else if (!busy && local != null) {
                    if (canOpen) TextButton(onClick = { selected = null; onOpen(item.id, local.manifest.ui.orEmpty()) }) {
                        Text(stringResource(R.string.plugins_open_page))
                    }
                    TextButton(onClick = { selected = null; onReview(item.id) }) {
                        Text(stringResource(R.string.plugins_tab_permissions))
                    }
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { selected = null }) { Text(stringResource(R.string.market_close)) }
            },
        )
    }
}

private suspend fun loadMarketCover(item: MarketPlugin): ImageBitmap? = withContext(Dispatchers.IO) {
    val data = try {
        PluginMarket.cover(item)
    } catch (_: IOException) {
        // An unavailable cover shouldn't interrupt browsing or installation.
        null
    } ?: return@withContext null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    if (options.outMimeType != "image/webp" || options.outWidth != 384 || options.outHeight != 384) {
        return@withContext null
    }
    options.inJustDecodeBounds = false
    options.inSampleSize = 2
    BitmapFactory.decodeByteArray(data, 0, data.size, options)?.asImageBitmap()
}

@Composable
private fun MarketHeading(item: MarketPlugin, covers: MutableMap<String, ImageBitmap>, dialog: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val shape = RoundedCornerShape(14.dp)
        if (item.coverUrl == null) {
            Surface(Modifier.size(52.dp), shape = shape, color = MaterialTheme.colorScheme.primaryContainer) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Extension, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        item.coverUrl?.let { url ->
            key(url) {
                val artwork by produceState(covers[url], url, covers) {
                    if (value == null) {
                        value = loadMarketCover(item)?.also { covers[url] = it }
                    }
                }
                val thumbnail = artwork
                if (thumbnail != null) {
                    Image(thumbnail, contentDescription = null, modifier = Modifier.size(52.dp).clip(shape))
                } else {
                    Surface(Modifier.size(52.dp), shape = shape, color = MaterialTheme.colorScheme.surfaceVariant) {
                        Box(contentAlignment = Alignment.Center) { Text(item.id.take(1).uppercase()) }
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (dialog) {
                Text(item.name, maxLines = 2)
            } else {
                Text(item.name, style = MaterialTheme.typography.titleMedium)
                Text("@${item.owner}  ·  v${item.version}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun actionLabel(item: MarketPlugin, local: PluginStatusSnapshot?): Int = when {
    PluginManifestValidator.compareSemver(item.minHostVersion, PluginPlatformConstants.HOST_VERSION) > 0 ->
        R.string.market_incompatible
    local == null -> R.string.market_install
    item.isNewerThan(local.manifest.version) -> R.string.market_update
    else -> R.string.market_installed
}
