package app.tellev.feature.chat

import app.tellev.core.plugin.builtin.LibraryChoices
import app.tellev.feature.plugins.visibleTo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.shape.CircleShape
import app.tellev.ui.PageHeader
import app.tellev.ui.PageMargin
import app.tellev.ui.PageEmptyState
import app.tellev.ui.LibraryWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.ui.CharacterPortraitCard

@Composable
internal fun CharacterPickerScreen(
    characters: List<app.tellev.core.model.CharacterSummary>,
    avatarFiles: Map<String, java.io.File?>,
    isLoading: Boolean,
    onCharacterSelected: (String) -> Unit,
    columns: Int,
    sort: ChatPickerSort,
    pinnedIds: Set<String>,
    onTogglePinned: (String) -> Unit,
    actor: String,
    onLayout: () -> Unit,
    onOpenCharacters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sorted = remember(characters, pinnedIds, sort) {
        sortChatPickerCharacters(characters, pinnedIds, sort)
    }
    val ordered = LibraryChoices.characters.visibleTo(actor, sorted)
    // A user-selected one- or two-column layout should not turn into a wall of enlarged images on tablets.
    val count = columns.coerceIn(1, 5)
    val gridWidth = if (count == 1) 448.dp else (300.dp * count + PageMargin * 2).coerceAtMost(LibraryWidth)
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeader(stringResource(R.string.nav_tab_chat), modifier = Modifier.widthIn(max = gridWidth), library = true) {
            IconButton(onClick = onLayout) {
                Icon(Icons.Outlined.GridView, contentDescription = stringResource(R.string.chat_picker_change_layout))
            }
        }
        if (ordered.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                if (isLoading) CircularProgressIndicator()
                else PageEmptyState(
                    icon = Icons.Outlined.ChatBubbleOutline,
                    title = stringResource(R.string.chat_no_characters),
                    detail = stringResource(R.string.chat_import_hint),
                ) {
                    Button(onClick = onOpenCharacters, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.chat_open_library))
                    }
                }
            }
        } else {
            val gap = if (count >= 4) 8.dp else 14.dp
            LazyVerticalGrid(
                columns = GridCells.Fixed(count),
                modifier = Modifier.widthIn(max = gridWidth).fillMaxSize(),
                contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = 12.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(ordered, key = { it.id }) { character ->
                    CharacterCardWithOptions(
                        character = character,
                        pinned = character.id in pinnedIds,
                        avatarFile = avatarFiles[character.id],
                        onClick = { onCharacterSelected(character.id) },
                        onTogglePinned = { onTogglePinned(character.id) },
                    )
                }
            }
        }
    }
}

/**
 * 单张角色卡：长按在卡片上方浮出「置顶/取消置顶」小菜单；置顶的卡右上角
 * 常驻图钉角标。菜单锚点对齐卡片顶边并整体上移一个菜单条目高度，视觉上
 * 悬浮在卡片上方（贴近系统桌面长按图标弹菜单的形态）；屏幕顶边由弹层自动
 * 收进屏内。
 */
@Composable
private fun CharacterCardWithOptions(
    character: app.tellev.core.model.CharacterSummary,
    pinned: Boolean,
    avatarFile: java.io.File?,
    onClick: () -> Unit,
    onTogglePinned: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    // 卡片高度 → 菜单弹到卡片上方所需的上移量；菜单条目约 48dp。
    var cardHeightDp by remember { mutableStateOf(0.dp) }
    Box(
        modifier = Modifier
            .onSizeChanged { cardHeightDp = with(density) { it.height.toDp() } },
    ) {
        CharacterPortraitCard(
            name = character.name,
            tags = character.tags,
            file = avatarFile,
            onClick = onClick,
            onLongClick = { menuOpen = true },
            trailing = if (pinned) {
                @Composable {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
                        Icon(
                            Icons.Default.PushPin,
                            contentDescription = stringResource(R.string.chat_picker_pinned_badge),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(5.dp).size(16.dp),
                        )
                    }
                }
            } else {
                @Composable {}
            },
        )
        Box(Modifier.align(Alignment.TopCenter)) {
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                offset = DpOffset(0.dp, -cardHeightDp - 52.dp),
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(if (pinned) R.string.chat_picker_unpin else R.string.chat_picker_pin)) },
                    leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onTogglePinned()
                    },
                )
            }
        }
    }
}
