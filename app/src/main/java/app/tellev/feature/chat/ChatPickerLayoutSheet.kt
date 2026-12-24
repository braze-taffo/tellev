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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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

/**
 * 长按底栏「聊天」弹出的快捷设置：选角网格每行卡数（1~5，带迷你列数预览）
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
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.chat_picker_layout_title),
                style = MaterialTheme.typography.titleMedium,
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortOption(
                    label = stringResource(R.string.chat_picker_sort_import_newest),
                    selected = sort == ChatPickerSort.IMPORT_NEWEST,
                    onClick = { update("sort", kotlinx.serialization.json.JsonPrimitive(ChatPickerSort.IMPORT_NEWEST.name)) },
                    modifier = Modifier.weight(1f),
                )
                SortOption(
                    label = stringResource(R.string.chat_picker_sort_import_oldest),
                    selected = sort == ChatPickerSort.IMPORT_OLDEST,
                    onClick = { update("sort", kotlinx.serialization.json.JsonPrimitive(ChatPickerSort.IMPORT_OLDEST.name)) },
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortOption(
                    label = stringResource(R.string.chat_picker_sort_name_asc),
                    selected = sort == ChatPickerSort.NAME_ASC,
                    onClick = { update("sort", kotlinx.serialization.json.JsonPrimitive(ChatPickerSort.NAME_ASC.name)) },
                    modifier = Modifier.weight(1f),
                )
                SortOption(
                    label = stringResource(R.string.chat_picker_sort_name_desc),
                    selected = sort == ChatPickerSort.NAME_DESC,
                    onClick = { update("sort", kotlinx.serialization.json.JsonPrimitive(ChatPickerSort.NAME_DESC.name)) },
                    modifier = Modifier.weight(1f),
                )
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

/** 排序规则分段选项。 */
@Composable
private fun SortOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        },
        modifier = modifier,
    )
}
