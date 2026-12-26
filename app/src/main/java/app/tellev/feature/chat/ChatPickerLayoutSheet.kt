package app.tellev.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.ui.pageWidth

/**
 * 由聊天页布局按钮或长按底栏「聊天」打开。选角网格每行卡数（1~5，带迷你列数预览）
 * 与排序规则。所有选项点选即写入依赖图镜像流并持久化，页面即时重排，
 * 因此没有「应用」确认按钮；点空白处或按返回键即收起。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPickerLayoutSheet(
    actor: String,
    onDismiss: () -> Unit,
) {
    val graph = LocalTellevGraph.current
    val update = app.tellev.feature.settings.rememberPickerUpdate(actor)
    val columns by graph.chatPickerColumnsFlow.collectAsState()
    val sort by graph.chatPickerSortFlow.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .pageWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.chat_picker_layout_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Row(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                (1..5).forEach { count ->
                    ColumnPreviewOption(
                        count = count,
                        selected = columns == count,
                        onClick = { update("columns", kotlinx.serialization.json.JsonPrimitive(count)) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Text(
                stringResource(R.string.chat_picker_sort_title),
                style = MaterialTheme.typography.titleMedium,
            )
            val options = listOf(
                ChatPickerSort.IMPORT_NEWEST to R.string.chat_picker_sort_import_newest,
                ChatPickerSort.IMPORT_OLDEST to R.string.chat_picker_sort_import_oldest,
                ChatPickerSort.NAME_ASC to R.string.chat_picker_sort_name_asc,
                ChatPickerSort.NAME_DESC to R.string.chat_picker_sort_name_desc,
            )
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.background) {
                Column(Modifier.selectableGroup()) {
                    options.forEach { (option, res) ->
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(selected = sort == option, role = Role.RadioButton) {
                                    update("sort", kotlinx.serialization.json.JsonPrimitive(option.name))
                                }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(res), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            if (sort == option) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

/** 一列 = 一个竖条；选中态整卡高亮，点选即改列数。 */
@Composable
private fun ColumnPreviewOption(
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        // The preview and the text below it form a single accessible target.
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = if (selected) 0.dp else 1.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.62f)
                    .padding(8.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.fillMaxHeight(),
                ) {
                    repeat(count) {
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(3.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.outlineVariant,
                                ),
                        )
                    }
                }
            }
        }
        Text(
            stringResource(R.string.chat_picker_columns_label, count),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
