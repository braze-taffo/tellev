package app.tellev.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.core.quickreply.QuickReplyConfig
import app.tellev.core.quickreply.QuickReplyNode
import app.tellev.core.quickreply.QuickReplyTree
import java.util.UUID

/**
 * Management sheet for the quick reply tree: drill into submenus, add/edit/delete/reorder
 * nodes at the current level. Every change is reported via [onChange]; the host persists it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickReplyEditSheet(
    config: QuickReplyConfig,
    onDismiss: () -> Unit,
    onChange: (QuickReplyConfig) -> Unit,
) {
    var path by remember { mutableStateOf<List<QuickReplyNode>>(emptyList()) }
    // Dialog buffer; target == null means "append a new node at the current layer".
    var editorName by remember { mutableStateOf("") }
    var editorFolder by remember { mutableStateOf(false) }
    var editorPrompt by remember { mutableStateOf(false) }
    var editorFixed by remember { mutableStateOf("") }
    var editorTarget by remember { mutableStateOf<QuickReplyNode?>(null) }
    var editorOpen by remember { mutableStateOf(false) }

    val parentIdPath = path.map { it.id }
    val current = path.lastOrNull()?.children ?: config.root

    fun mutate(transform: (List<QuickReplyNode>) -> List<QuickReplyNode>) {
        onChange(config.copy(root = QuickReplyTree.updateChildren(config.root, parentIdPath, transform)))
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (path.isNotEmpty()) {
                IconButton(onClick = { path = path.dropLast(1) }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.qr_back_parent))
                }
            }
            Text(
                path.lastOrNull()?.name ?: stringResource(R.string.qr_title),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
            )
            IconButton(onClick = {
                editorName = ""
                editorFolder = false
                editorPrompt = false
                editorFixed = ""
                editorTarget = null
                editorOpen = true
            }) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.qr_add_item))
            }
            IconButton(onClick = {
                editorName = ""
                editorFolder = true
                editorPrompt = false
                editorFixed = ""
                editorTarget = null
                editorOpen = true
            }) {
                Icon(Icons.Default.Folder, contentDescription = stringResource(R.string.qr_add_folder))
            }
        }

        if (current.isEmpty()) {
            Text(
                stringResource(R.string.qr_menu_empty),
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().height(400.dp)) {
                items(current, key = { it.id }) { node ->
                    val index = current.indexOf(node)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = node.isFolder) { path = path + node }
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (node.isFolder) {
                            Icon(
                                Icons.Default.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Text(node.name, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                when {
                                    node.isFolder -> stringResource(R.string.qr_folder_type)
                                    node.promptInput -> stringResource(R.string.qr_prompt_type)
                                    else -> stringResource(R.string.qr_insert_type)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = {
                            editorName = node.name
                            editorFolder = node.isFolder
                            editorPrompt = node.promptInput
                            editorFixed = node.fixedContent
                            editorTarget = node
                            editorOpen = true
                        }) {
                            Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.qr_edit), modifier = Modifier.height(18.dp))
                        }
                        IconButton(
                            onClick = { mutate { list -> list.swap(index, index - 1) } },
                            enabled = index > 0,
                        ) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.qr_move_up), modifier = Modifier.height(18.dp))
                        }
                        IconButton(
                            onClick = { mutate { list -> list.swap(index, index + 1) } },
                            enabled = index < current.size - 1,
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.qr_move_down), modifier = Modifier.height(18.dp))
                        }
                        IconButton(onClick = {
                            mutate { list -> list.filterNot { it.id == node.id } }
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.qr_delete), modifier = Modifier.height(18.dp))
                        }
                    }
                }
            }
        }
    }

    if (editorOpen) {
        val target = editorTarget
        AlertDialog(
            onDismissRequest = { editorOpen = false },
            title = {
                Text(
                    when {
                        target != null && target.isFolder -> stringResource(R.string.qr_edit_folder_title)
                        target != null -> stringResource(R.string.qr_edit_item_title)
                        editorFolder -> stringResource(R.string.qr_add_folder)
                        else -> stringResource(R.string.qr_add_item)
                    },
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        editorName,
                        { editorName = it },
                        label = { Text(stringResource(R.string.qr_edit_name)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    // Folder type is fixed while editing; leaves switch between the two behaviors.
                    if (target?.isFolder != true) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !editorFolder && !editorPrompt,
                                onClick = { editorFolder = false; editorPrompt = false },
                                label = { Text(stringResource(R.string.qr_insert_type)) },
                            )
                            FilterChip(
                                selected = !editorFolder && editorPrompt,
                                onClick = { editorFolder = false; editorPrompt = true },
                                label = { Text(stringResource(R.string.qr_prompt_type)) },
                            )
                            FilterChip(
                                selected = editorFolder,
                                onClick = { editorFolder = true },
                                label = { Text(stringResource(R.string.qr_folder_type)) },
                            )
                        }
                    }
                    if (!editorFolder) {
                        OutlinedTextField(
                            editorFixed,
                            { editorFixed = it },
                            label = { Text(stringResource(R.string.qr_edit_fixed)) },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 3,
                        )
                        Text(
                            stringResource(R.string.qr_prompt_placeholder_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val folder = editorFolder
                        val node = if (target != null) {
                            // Existing node: keep identity + children.
                            target.copy(name = editorName.trim(), folder = folder, promptInput = !folder && editorPrompt, fixedContent = if (folder) "" else editorFixed)
                        } else {
                            QuickReplyNode(
                                id = UUID.randomUUID().toString(),
                                name = editorName.trim(),
                                folder = folder,
                                promptInput = !folder && editorPrompt,
                                fixedContent = if (folder) "" else editorFixed,
                            )
                        }
                        mutate { list ->
                            if (target != null) list.map { if (it.id == target.id) node else it }
                            else list + node
                        }
                        editorOpen = false
                    },
                    enabled = editorName.isNotBlank(),
                ) { Text(stringResource(R.string.qr_save)) }
            },
            dismissButton = {
                TextButton(onClick = { editorOpen = false }) { Text(stringResource(R.string.qr_cancel)) }
            },
        )
    }
}

private fun <T> List<T>.swap(from: Int, to: Int): List<T> {
    if (from !in indices || to !in indices) return this
    val mutable = toMutableList()
    val item = mutable.removeAt(from)
    mutable.add(to, item)
    return mutable
}
