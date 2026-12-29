package app.tellev.feature.chat

import android.net.Uri
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.tellev.ui.dsh.DshComposer
import app.tellev.R
import app.tellev.core.model.Attachment
import app.tellev.core.model.AttachmentSource
import app.tellev.util.UriUtils
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatInputBar(
    text: TextFieldValue,
    onTextChange: (TextFieldValue) -> Unit,
    isGenerating: Boolean,
    attachments: List<Attachment>,
    bubbleAlpha: Float,
    dataRoot: java.io.File,
    imageGenAvailable: Boolean = false,
    isGeneratingImage: Boolean = false,
    imageGenStatus: String? = null,
    onGenerateImage: () -> Unit = {},
    onPickImage: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onStopImage: () -> Unit = {},
    useDsh: Boolean = false,
    compact: Boolean = false,
    /** 加号菜单是否含「添加图片」：分支窗口等不支持聊天附件的宿主关掉它，只留媒体预览。 */
    showImagePicker: Boolean = true,
    onOpenModelSettings: () -> Unit = {},
    onOpenMediaPreview: () -> Unit = {},
    quickReplies: List<app.tellev.core.quickreply.QuickReplyNode> = emptyList(),
    onQuickReplyTap: (app.tellev.core.quickreply.QuickReplyNode) -> Unit = {},
    onRegenerateLast: () -> Unit = {},
) {
    val context = LocalContext.current
    val canSend = text.text.isNotBlank() || attachments.isNotEmpty()
    // 快速回复不常驻：点输入框（聚焦）时才在上方弹出 chips 行，焦点离开即收起。
    // 键盘收起时 Compose 文本框仍持有焦点（isFocused 不会变 false），所以收起条件
    // 必须同时看 IME 可见性，否则键盘关了 chips 行还挂着。
    var inputFocused by remember { mutableStateOf(false) }
    val imeVisible = WindowInsets.isImeVisible

    // 沉浸模式的紧凑尺寸：只减内外留白，输入框/按钮本体尺寸不动，保证好按。
    val outerVertical = if (compact) 6.dp else 10.dp
    val outerHorizontal = if (compact) 10.dp else 14.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (useDsh) Modifier.padding(vertical = outerVertical) else Modifier
                .padding(horizontal = outerHorizontal, vertical = outerVertical)
                .clip(RoundedCornerShape(28.dp))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = bubbleAlpha))
                .padding(4.dp)),
    ) {
        // 快速回复按钮行：输入框聚焦时展开，folder 尾部带 › 表示下级菜单；
        // 平时（未聚焦）不占可视面积。
        AnimatedVisibility(
            visible = inputFocused && imeVisible && quickReplies.isNotEmpty(),
            enter = expandVertically(animationSpec = tween(150)) + fadeIn(tween(150)),
            exit = shrinkVertically(animationSpec = tween(150)) + fadeOut(tween(150)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                quickReplies.forEach { node ->
                    androidx.compose.material3.FilterChip(
                        selected = false,
                        onClick = { onQuickReplyTap(node) },
                        label = { Text(if (node.isFolder) node.name + " ›" else node.name, maxLines = 1) },
                    )
                }
            }
        }
        // 生图进行中的状态行（可随时用 Stop 按钮取消）。
        if (isGeneratingImage) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    modifier = Modifier.weight(1f),
                    text = imageGenStatus ?: stringResource(R.string.chat_generating_image),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onStopImage) { Text(stringResource(R.string.chat_cancel_image_gen)) }
            }
        }
        if (attachments.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                attachments.forEach { attachment ->
                    val base64 = attachment.metadata["base64"]
                        ?.takeIf { it !is kotlinx.serialization.json.JsonNull }
                        ?.jsonPrimitive?.content
                    val previewModel: Any? = base64?.let { "data:${attachment.mimeType};base64,$it" }
                        ?: attachment.relativePath.takeIf { it.isNotBlank() }
                            ?.let { java.io.File(dataRoot, it).takeIf { file -> file.isFile } }
                    Box(modifier = Modifier.size(72.dp)) {
                        if (previewModel != null) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(previewModel)
                                    .build(),
                                contentDescription = attachment.name,
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop,
                            )
                        }
                        IconButton(
                            onClick = { onRemoveAttachment(attachment.id) },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surface),
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.chat_remove_attachment),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        if (useDsh) {
            DshComposer(
                text = text,
                onTextChange = onTextChange,
                isGenerating = isGenerating,
                canSend = canSend,
                contextRatio = null,
                onSend = onSend,
                onSendLongPress = onRegenerateLast,
                onStop = onStop,
                onPickFile = onPickImage,
                onGenerateImage = if (imageGenAvailable && !isGenerating && !isGeneratingImage) onGenerateImage else null,
                onEditorFocusChanged = { inputFocused = it },
                onOpenModelMenu = onOpenModelSettings,
                onOpenContext = {},
                onLongPressVoice = {},
                listening = false,
                onCancelVoice = {},
                statsLeft = null,
                statsRight = null,
                onStatsLeft = {},
                onStatsRight = {},
            )
        } else Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 添加图片 / 媒体预览 / 生成图片合并成一个「+」入口：点开才列出，输入框
            // 左边不再被三个按钮占满。各项的可用规则与原来并列时一致。
            var toolsOpen by rememberSaveable { mutableStateOf(false) }
            Box {
                IconButton(
                    onClick = { toolsOpen = true },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = bubbleAlpha)),
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = stringResource(R.string.chat_more_tools),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = toolsOpen,
                    offset = DpOffset(0.dp, (-8).dp),
                    onDismissRequest = { toolsOpen = false },
                ) {
                    if (showImagePicker) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_add_image)) },
                            leadingIcon = {
                                Icon(Icons.Default.AddPhotoAlternate, contentDescription = null)
                            },
                            enabled = !isGenerating,
                            onClick = {
                                toolsOpen = false
                                onPickImage()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.mediagen_preview)) },
                        leadingIcon = {
                            Icon(Icons.Default.Collections, contentDescription = null)
                        },
                        onClick = {
                            toolsOpen = false
                            onOpenMediaPreview()
                        },
                    )
                    // 生图一项：仅在生图模型已配置时出现，未配置不占位。
                    if (imageGenAvailable) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_generate_image)) },
                            leadingIcon = {
                                Icon(Icons.Default.Palette, contentDescription = null)
                            },
                            enabled = !isGenerating && !isGeneratingImage,
                            onClick = {
                                toolsOpen = false
                                onGenerateImage()
                            },
                        )
                    }
                }
            }

            // Keep the editable node's own semantics. Overriding its description hides the
            // selection range from accessibility services and breaks insertion at the cursor.
            val hint = stringResource(R.string.chat_input_hint)
            BasicTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier.weight(1f)
                    .onFocusChanged { inputFocused = it.isFocused },
                minLines = 1,
                maxLines = 6,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            ) { edit ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (text.text.isEmpty()) {
                        Text(hint, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    edit()
                }
            }

            if (isGenerating) {
                IconButton(
                    onClick = onStop,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = bubbleAlpha)),
                ) {
                    Icon(
                        Icons.Default.Stop,
                        contentDescription = stringResource(R.string.chat_stop_generation),
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            } else {
                // 发送键：点按发送（需有内容）；长按 = 重新生成最近回复，
                // 不依赖输入框内容，输入框空着也能长按触发确认弹窗。
                @OptIn(ExperimentalFoundationApi::class)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(
                            if (canSend) MaterialTheme.colorScheme.primary.copy(alpha = bubbleAlpha)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = bubbleAlpha),
                        )
                        .combinedClickable(
                            role = Role.Button,
                            onLongClickLabel = stringResource(R.string.chat_regen_last_title),
                            onClick = { if (canSend) onSend() },
                            onLongClick = onRegenerateLast,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.ArrowUpward,
                        contentDescription = stringResource(R.string.chat_send_message),
                        tint = if (canSend) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Build a vision attachment from a picked image URI: downsample to JPEG and store under
 * the data root instead of inlining base64 into the chat JSONL. The request adapters
 * read the file back at send time.
 */
internal suspend fun buildAttachmentFromUri(
    context: android.content.Context,
    uri: Uri,
    dataRoot: java.io.File,
): Attachment? {
    val mimeType = UriUtils.resolveMimeType(context, uri) ?: "image/jpeg"
    if (!mimeType.startsWith("image/")) return null
    val name = UriUtils.resolveDisplayName(context, uri) ?: "image.jpg"
    val bytes = UriUtils.readAndDownsample(context.contentResolver, uri) ?: return null
    val attachmentId = java.util.UUID.randomUUID().toString().substring(0, 8)
    val imageFileName = "att-${System.currentTimeMillis()}-$attachmentId.jpg"
    val relativePath = "user/images/$imageFileName"
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val imagesDir = java.io.File(dataRoot, "user/images")
        imagesDir.mkdirs()
        // 与 journal 同纪律的落盘（temp+fsync+原子改名+目录同步）：
        // 消息持久化引用此文件前先确保字节完整到盘，且中途被杀不留半文件。
        app.tellev.core.storage.DurableFileOps.write(
            java.io.File(imagesDir, imageFileName).toPath(),
            bytes,
        )
    }
    return Attachment(
        id = "att-$attachmentId",
        name = name,
        // The downsampled bytes are always JPEG regardless of the source format.
        mimeType = "image/jpeg",
        relativePath = relativePath,
        source = AttachmentSource.Chat,
        metadata = buildJsonObject {
            put("detail", JsonPrimitive("auto"))
        },
    )
}
