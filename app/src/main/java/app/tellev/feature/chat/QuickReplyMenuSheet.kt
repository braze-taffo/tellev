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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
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
import app.tellev.core.quickreply.QuickReplyInsert
import app.tellev.core.quickreply.QuickReplyNode
import app.tellev.core.quickreply.QuickReplyTree

/**
 * Multi-level quick reply menu (plugin-free, native take on SillyTavern Quick Reply):
 * drill into submenus inside the sheet; a type-1 leaf returns its fixed content, a type-2
 * leaf opens the input dialog and returns fixed content + entered text. The host writes the
 * result into the chat input box.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickReplyMenuSheet(
    root: List<QuickReplyNode>,
    initialPath: List<QuickReplyNode> = emptyList(),
    onDismiss: () -> Unit,
    onInsert: (String) -> Unit,
) {
    var path by remember { mutableStateOf(initialPath) }
    // Type-2 pending node; the dialog lives outside the sheet so it survives dismissal.
    var pendingPrompt by remember { mutableStateOf<QuickReplyNode?>(null) }

    val current = path.lastOrNull()?.children ?: root
    val title = path.lastOrNull()?.name ?: stringResource(R.string.qr_title)

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (path.isNotEmpty()) {
                IconButton(onClick = { path = path.dropLast(1) }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.qr_back_parent))
                }
            }
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        if (current.isEmpty()) {
            Text(
                stringResource(R.string.qr_menu_empty),
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().height(360.dp)) {
                items(current, key = { it.id }) { node ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                when {
                                    node.isFolder -> path = path + node
                                    node.promptInput -> {
                                        pendingPrompt = node
                                        onDismiss()
                                    }
                                    else -> {
                                        onInsert(node.fixedContent)
                                        onDismiss()
                                    }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(node.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        if (node.isFolder) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    pendingPrompt?.let { node ->
        QuickReplyPromptDialog(
            node = node,
            onConfirm = { text ->
                onInsert(text)
                pendingPrompt = null
            },
            onDismiss = { pendingPrompt = null },
        )
    }
}

/** Type-2 input dialog: returns the combined fixed + entered text via [onConfirm]. */
@Composable
internal fun QuickReplyPromptDialog(
    node: QuickReplyNode,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember(node.id) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(node.name) },
        text = {
            OutlinedTextField(
                input,
                { input = it },
                label = { Text(stringResource(R.string.qr_prompt_input_hint)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(QuickReplyInsert.buildPromptResult(node.fixedContent, input)) },
                enabled = input.isNotBlank(),
            ) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
