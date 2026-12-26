package app.tellev.feature.plugins

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.ui.PageMargin
import app.tellev.ui.PageSearchField
import app.tellev.core.plugin.PluginPlatformConstants
import app.tellev.core.plugin.PluginStatusSnapshot
import app.tellev.core.plugin.RegisteredServiceInfo

@Composable
internal fun ServiceConnectionsTab(
    query: String,
    onQuery: (String) -> Unit,
    onReview: (String) -> Unit,
    plugins: List<PluginStatusSnapshot>,
    services: List<RegisteredServiceInfo>,
    globalConnections: Map<String, String>,
    consumerConnections: Map<String, Map<String, String>>,
    onSetGlobal: (service: String, providerPluginId: String?) -> Unit,
    onSetConsumer: (consumerPluginId: String, service: String, providerPluginId: String?) -> Unit,
) {
    val grouped = remember(services, globalConnections, consumerConnections) {
        val providers = services.groupBy { it.serviceName }.toMutableMap()
        // Missing providers must still allow a user to remove a stale binding.
        for (name in globalConnections.keys + consumerConnections.values.flatMap { it.keys }) {
            providers.putIfAbsent(name, emptyList())
        }
        providers.toSortedMap(
            compareBy<String> {
                when (it) {
                    PluginPlatformConstants.Services.APP_HOME -> 0
                    PluginPlatformConstants.Services.CHAT_UI -> 1
                    PluginPlatformConstants.Services.WECHAT_UI -> 2
                    PluginPlatformConstants.Services.CREATION_UI -> 3
                    PluginPlatformConstants.Services.SETTINGS_UI -> 4
                    PluginPlatformConstants.Services.PROMPT_BUILD -> 5
                    PluginPlatformConstants.Services.LLM_GENERATE -> 6
                    PluginPlatformConstants.Services.IMAGE_GENERATE -> 7
                    else -> 10
                }
            }.thenBy { it },
        )
    }

    val context = LocalContext.current
    val titles = remember(context, grouped) {
        grouped.keys.associateWith { name -> serviceTitles[name]?.let { context.getString(it) } ?: name }
    }
    val term = query.trim()
    val visible = remember(grouped, titles, term) {
        grouped.entries.filter { (name, providers) ->
            term.isEmpty() || name.contains(term, ignoreCase = true) ||
                titles.getValue(name).contains(term, ignoreCase = true) ||
                providers.any { it.pluginName.contains(term, true) || it.pluginId.contains(term, true) }
        }
    }
    val scroll = rememberLazyListState()
    LaunchedEffect(term) { scroll.scrollToItem(0) }
    Column(Modifier.fillMaxSize()) {
        PageSearchField(
            value = query,
            onValueChange = onQuery,
            placeholder = stringResource(R.string.plugins_conn_search),
            modifier = Modifier.padding(start = PageMargin, end = PageMargin, top = 6.dp),
        ) {
            if (query.isNotEmpty()) {
                TextButton(onClick = { onQuery("") }) { Text(stringResource(R.string.plugins_conn_clear)) }
            }
        }
        LazyColumn(
            state = scroll,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = PageMargin, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Text(
                        text = stringResource(R.string.plugins_connections_hint),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            if (visible.isEmpty()) item {
                Text(stringResource(R.string.plugins_conn_empty), style = MaterialTheme.typography.bodyMedium)
            }
            items(visible, key = { it.key }) { (serviceName, providers) ->
                val currentGlobal = globalConnections[serviceName]
                var expanded by remember(serviceName) { mutableStateOf(false) }
                val distinctProviders = providers.distinctBy { it.pluginId }
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = titles.getValue(serviceName),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.plugins_service_meta, serviceName, distinctProviders.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))

                        Box {
                            val autoLabel = stringResource(R.string.plugins_auto_select)
                            val selected = distinctProviders.firstOrNull { it.pluginId == currentGlobal }
                            val selectedLabel = when {
                                currentGlobal == null -> autoLabel
                                selected?.eligible == true -> selected.pluginName
                                else -> stringResource(R.string.plugins_provider_unavailable, selected?.pluginName ?: currentGlobal)
                            }
                            OutlinedButton(onClick = { expanded = true }) {
                                Text(stringResource(R.string.plugins_global_default, selectedLabel))
                            }
                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                DropdownMenuItem(
                                    text = { Text(autoLabel) },
                                    onClick = {
                                        expanded = false
                                        onSetGlobal(serviceName, null)
                                    },
                                )
                                distinctProviders.forEach { prov ->
                                    DropdownMenuItem(
                                        text = { Text("${prov.pluginName} (${prov.pluginId})") },
                                        onClick = {
                                            expanded = false
                                            onSetGlobal(serviceName, prov.pluginId)
                                        },
                                    )
                                }
                            }
                        }

                        ProviderRequirements(distinctProviders.firstOrNull { it.pluginId == currentGlobal }, onReview)

                        val consumerCandidates = remember(plugins, serviceName, consumerConnections) {
                            plugins.filter { consumer ->
                                val m = consumer.manifest
                                val saved = consumerConnections[consumer.id]?.containsKey(serviceName) == true
                                val declared = serviceName in m.requires || serviceName in m.optional
                                saved || (consumer.enabled && declared)
                            }
                        }
                        if (consumerCandidates.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            HorizontalDivider()
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.plugins_consumer_binding),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val followGlobalLabel = stringResource(R.string.plugins_follow_global)
                            consumerCandidates.forEach { consumer ->
                                var cExpanded by remember(serviceName, consumer.id) { mutableStateOf(false) }
                                val boundId = consumerConnections[consumer.id]?.get(serviceName)
                                val bound = distinctProviders.firstOrNull { it.pluginId == boundId }
                                val boundLabel = when {
                                    boundId == null -> followGlobalLabel
                                    bound?.eligible == true -> bound.pluginName
                                    else -> stringResource(R.string.plugins_provider_unavailable, bound?.pluginName ?: boundId)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(consumer.manifest.name, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                                        TextButton(onClick = { cExpanded = true }) { Text(boundLabel) }
                                        DropdownMenu(expanded = cExpanded, onDismissRequest = { cExpanded = false }) {
                                            DropdownMenuItem(
                                                text = { Text(followGlobalLabel) },
                                                onClick = {
                                                    cExpanded = false
                                                    onSetConsumer(consumer.id, serviceName, null)
                                                },
                                            )
                                            distinctProviders.forEach { prov ->
                                                DropdownMenuItem(
                                                    text = { Text(prov.pluginName) },
                                                    onClick = {
                                                        cExpanded = false
                                                        onSetConsumer(consumer.id, serviceName, prov.pluginId)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                                ProviderRequirements(bound, onReview)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderRequirements(provider: RegisteredServiceInfo?, onReview: (String) -> Unit) {
    if (provider == null || provider.missingPermissions.isEmpty()) return
    val labels = provider.missingPermissions.map { permissionFriendlyLabel(it) }
    Text(
        stringResource(R.string.plugins_conn_missing, labels.joinToString(" · ")),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
    TextButton(onClick = { onReview(provider.pluginId) }) {
        Text(stringResource(R.string.plugins_conn_check))
    }
}
