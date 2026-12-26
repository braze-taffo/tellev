package app.tellev.feature.plugins

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.ui.PageMargin
import app.tellev.ui.pageWidth
import app.tellev.core.plugin.PluginGrantReview
import app.tellev.core.plugin.GrantProposal
import app.tellev.core.plugin.PluginPermission

/** Keep business pages and their ViewModels out of composition until the user decides. */
@Composable
internal fun PluginStartup(review: PluginGrantReview, content: @Composable () -> Unit) {
    val ready by review.ready.collectAsState()
    val requests by review.pending.collectAsState()
    if (ready) {
        content()
        return
    }
    if (requests.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    GrantSelection(requests, submit = review::submit)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GrantSelection(
    requests: List<GrantProposal>,
    restoring: Boolean = false,
    submit: (Map<String, Set<PluginPermission>>) -> Unit,
) {
    val recommended = remember(requests) { requests.associate { it.manifest.id to it.permissions } }
    var selected by remember(requests) { mutableStateOf(if (restoring) emptyMap() else recommended) }
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Column(Modifier.safeDrawingPadding().pageWidth().padding(horizontal = PageMargin)) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(top = 16.dp, bottom = 4.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(painterResource(R.drawable.ic_tellev_mark), contentDescription = null,
                            modifier = Modifier.size(40.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.plugins_grant_title),
                            style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                    }
                    Text(
                        stringResource(if (restoring) R.string.plugins_grant_restore_intro else R.string.plugins_grant_intro),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                    )
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { selected = recommended }) { Text(stringResource(R.string.plugins_grant_recommended)) }
                        TextButton(onClick = { selected = emptyMap() }) { Text(stringResource(R.string.plugins_grant_clear)) }
                    }
                }
                items(requests, key = { it.manifest.id }) { proposal ->
                    val id = proposal.manifest.id
                    val chosen = selected[id].orEmpty()
                    var expanded by remember { mutableStateOf(false) }
                    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = colors.surface)) {
                        Row(Modifier.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            TriStateCheckbox(
                                modifier = Modifier.semantics { contentDescription = proposal.manifest.name },
                                state = when {
                                    chosen.isEmpty() -> androidx.compose.ui.state.ToggleableState.Off
                                    chosen == proposal.permissions -> androidx.compose.ui.state.ToggleableState.On
                                    else -> androidx.compose.ui.state.ToggleableState.Indeterminate
                                },
                                onClick = {
                                    selected = selected + (id to if (chosen.isEmpty()) proposal.permissions else emptySet())
                                },
                            )
                            Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                                Text(proposal.manifest.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(id, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.widthIn(max = 132.dp)) {
                                Text(stringResource(R.string.plugins_grant_details, chosen.size, proposal.permissions.size))
                            }
                        }
                        if (expanded) for (permission in proposal.permissions) {
                            val checked = permission in chosen
                            Row(
                                Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                                    selected = selected + (id to if (it) chosen + permission else chosen - permission)
                                }.padding(horizontal = 16.dp, vertical = 5.dp).heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked, onCheckedChange = null)
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(permissionFriendlyLabel(permission), style = MaterialTheme.typography.bodyMedium)
                                    Text(permission.wireName, style = MaterialTheme.typography.labelSmall,
                                        color = if (permission.highRisk) colors.error else colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            Button(
                onClick = { submit(selected) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).heightIn(min = 50.dp),
            ) {
                Text(stringResource(if (selected.values.all { it.isEmpty() }) R.string.plugins_grant_basic else R.string.plugins_grant_apply))
            }
        }
    }
}
