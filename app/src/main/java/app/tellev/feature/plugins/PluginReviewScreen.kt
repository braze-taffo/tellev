package app.tellev.feature.plugins

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.tellev.R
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

@Composable
internal fun GrantSelection(
    requests: List<GrantProposal>,
    restoring: Boolean = false,
    submit: (Map<String, Set<PluginPermission>>) -> Unit,
) {
    val recommended = remember(requests) { requests.associate { it.manifest.id to it.permissions } }
    var selected by remember(requests) { mutableStateOf(if (restoring) emptyMap() else recommended) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = 18.dp)) {
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.plugins_grant_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(if (restoring) R.string.plugins_grant_restore_intro else R.string.plugins_grant_intro), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 8.dp))
            Row {
                TextButton(onClick = { selected = recommended }) { Text(stringResource(R.string.plugins_grant_recommended)) }
                TextButton(onClick = { selected = emptyMap() }) { Text(stringResource(R.string.plugins_grant_clear)) }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(requests, key = { it.manifest.id }) { proposal ->
                    val id = proposal.manifest.id
                    val chosen = selected[id].orEmpty()
                    var expanded by remember { mutableStateOf(false) }
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            TriStateCheckbox(
                                state = when {
                                    chosen.isEmpty() -> androidx.compose.ui.state.ToggleableState.Off
                                    chosen == proposal.permissions -> androidx.compose.ui.state.ToggleableState.On
                                    else -> androidx.compose.ui.state.ToggleableState.Indeterminate
                                },
                                onClick = {
                                    selected = selected + (id to if (chosen.isEmpty()) proposal.permissions else emptySet())
                                },
                            )
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text(proposal.manifest.name, fontWeight = FontWeight.Medium)
                                Text(id, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { expanded = !expanded }) {
                                Text(stringResource(R.string.plugins_grant_details, chosen.size, proposal.permissions.size))
                            }
                        }
                        if (expanded) for (permission in proposal.permissions) {
                            val checked = permission in chosen
                            Row(
                                Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                                    selected = selected + (id to if (it) chosen + permission else chosen - permission)
                                }.padding(start = 16.dp, end = 12.dp).heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked, onCheckedChange = null)
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(permissionFriendlyLabel(permission), style = MaterialTheme.typography.bodyMedium)
                                    Text(permission.wireName, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
            Button(
                onClick = { submit(selected) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            ) {
                Text(stringResource(if (selected.values.all { it.isEmpty() }) R.string.plugins_grant_basic else R.string.plugins_grant_apply))
            }
        }
    }
}
