package app.tellev.feature.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.tellev.R
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.feature.plugins.Chips
import app.tellev.feature.plugins.Menu
import app.tellev.feature.plugins.PluginSlots
import app.tellev.core.plugin.PluginPlatformConstants.Slots
import androidx.compose.foundation.gestures.detectTapGestures
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageReasoning
import app.tellev.core.model.MessageRole
import app.tellev.core.model.generationDiagnostics
import app.tellev.core.model.reasoningParts
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.ui.CharacterAvatar
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatBubble(
    message: ChatMessage,
    slots: PluginSlots,
    pluginDisplay: ChatPluginDisplay?,
    character: CharacterCard?,
    characterAvatar: java.io.File?,
    dataRoot: java.io.File,
    preset: GenerationPreset?,
    userName: String,
    depth: Int,
    htmlPanelMaxHeight: Dp,
    bubbleAlpha: Float,
    chatFontSizeSp: Int,
    tavernRuntime: TavernMessageRuntime,
    onHtmlBoundaryDrag: (Float) -> Unit,
    onSwipeLeft: () -> Unit,
    onSwipeRight: () -> Unit,
    canRegenerate: Boolean,
    onRegenerate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    macroContext: app.tellev.core.prompt.MacroContext? = null,
    useDsh: Boolean = false,
    mediaRecords: List<app.tellev.core.media.MediaRecord> = emptyList(),
    onRegenerateMedia: (String) -> Unit = {},
    mediaTagRegexes: List<String> = listOf(app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX),
    videoDefaultSound: Boolean = false,
    /** Configured declare tag names; the display split strips them from the正文. */
    declareTagNames: List<String> = emptyList(),
    /** Record ids currently re-generating in place (old image under a spinner overlay). */
    regeneratingMediaIds: Set<String> = emptySet(),
    /** 只读楼层（微信剧情分支前缀快照）：不显示编辑/删除/重生成菜单，也不响应滑动切换。 */
    readOnly: Boolean = false,
) {
    val context = LocalContext.current
    val exportScope = rememberCoroutineScope()
    var pendingDiagnosticExport by remember { mutableStateOf("") }
    val diagnosticExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val payload = pendingDiagnosticExport
        if (uri != null) exportScope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(payload) }
                }.isSuccess
            }
            android.widget.Toast.makeText(context, if (success) context.getString(R.string.chat_exported) else context.getString(R.string.chat_export_failed), android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val isUser = message.role == MessageRole.User
    val bubbleColor = when {
        useDsh -> MaterialTheme.colorScheme.surfaceVariant
        isUser -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surface
    }
    val textBubbleModifier = if (useDsh && !isUser) Modifier.fillMaxWidth()
        else Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(if (useDsh) 20.dp else 18.dp))
            .background(bubbleColor.copy(alpha = bubbleAlpha))
    var dragAmount by remember { mutableFloatStateOf(0f) }
    var showActions by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        slots.Chips(Slots.CHAT_MESSAGE_BEFORE, message)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = if (slots.items(Slots.CHAT_MESSAGE_MENU).isEmpty()) Modifier else Modifier.pointerInput(message.id) {
                detectTapGestures(onLongPress = { showActions = true })
            },
        ) {
            if (!isUser) {
                CharacterAvatar(
                    file = characterAvatar,
                    fallbackText = message.name,
                    modifier = Modifier.size(24.dp),
                    fallbackTextStyle = MaterialTheme.typography.labelMedium,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = message.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            if (!readOnly || message.generationDiagnostics() != null) Box {
                IconButton(
                    onClick = { showActions = true },
                    modifier = Modifier.size(if (useDsh) 24.dp else 40.dp),
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.chat_actions),
                        modifier = Modifier.size(if (useDsh) 16.dp else 20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = showActions,
                    onDismissRequest = { showActions = false },
                ) {
                    if (canRegenerate && !readOnly) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_regenerate)) },
                            leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                            onClick = {
                                onRegenerate()
                                showActions = false
                            },
                        )
                    }
                    if (message.generationDiagnostics() != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_export_generation_diagnostics)) },
                            onClick = {
                                pendingDiagnosticExport = message.generationDiagnostics().toString()
                                showActions = false
                                diagnosticExport.launch("generation-diagnostics.json")
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_export_raw_response)) },
                            onClick = {
                                pendingDiagnosticExport = message.generationDiagnostics(includeResponse = true).toString()
                                showActions = false
                                diagnosticExport.launch("generation-response.json")
                            },
                        )
                    }
                    if (!readOnly) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_edit)) },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                            onClick = {
                                onEdit()
                                showActions = false
                            },
                        )
                    }
                    slots.Menu(Slots.CHAT_MESSAGE_MENU, message) { showActions = false }
                    if (!readOnly) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_bubble_delete)) },
                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                            onClick = {
                                onDelete()
                                showActions = false
                            },
                        )
                    }
                }
            }
        }

        val parts = remember(message) { message.reasoningParts() }
        // The regex pipeline (card- and preset-embedded scripts) runs off the
        // compose thread under a budget; catastrophic rules degrade to
        // regex-free text instead of freezing the chat.
        val renderInputs = remember(parts, message.role, character, preset, userName, depth, message.metadata, macroContext) {
            RenderInputs(
                parts, message.role, character, preset, userName, depth,
                includeNormal = !CharacterRegexApplier.isNormalProcessed(message),
                macroContext = macroContext,
            )
        }
        val renderState = rememberRenderedSegments(renderInputs, "${tavernRuntime.token}:${message.id}", tavernRuntime.sizes) {
            renderMessageParts(
                parts, message.role, character, preset, userName, depth,
                includeNormal = !CharacterRegexApplier.isNormalProcessed(message),
                macroContext = macroContext,
            )
        }.value
        val renderSegments = renderState.segments
        if (!isUser && parts.body.isBlank() && parts.reasoning.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.chat_no_body), modifier = Modifier.padding(8.dp))
                if (canRegenerate) TextButton(onClick = onRegenerate) { Text(stringResource(R.string.chat_retry)) }
            }
        }
        val hasFrontend = renderSegments.any { it is TavernRenderSegment.Frontend }
        // 生成图片消息：解析附件里的本地图片文件（生图结果落盘于 st-data/user/images）。
        // tellev-img 日志用于真机排查生图链路（附件→路径→文件存在性）。
        val imageFiles = remember(message.id, message.attachments, dataRoot) {
            message.attachments
                .filter { it.relativePath.isNotBlank() && it.mimeType.startsWith("image/") }
                .mapNotNull { attachment ->
                    val resolved = dataRoot.resolve(attachment.relativePath)
                    android.util.Log.i(
                        "tellev-img",
                        "attachment=${attachment.name} rel=${attachment.relativePath} resolved=${resolved.path} exists=${resolved.isFile}",
                    )
                    resolved.takeIf { it.isFile }
                }
        }
        val dragModifier = if (readOnly) Modifier else Modifier.pointerInput(message.id) {
            detectHorizontalDragGestures(
                onDragEnd = {
                    when {
                        dragAmount > 80f -> onSwipeRight()
                        dragAmount < -80f -> onSwipeLeft()
                    }
                    dragAmount = 0f
                },
                onDragCancel = { dragAmount = 0f },
                onHorizontalDrag = { _, amount ->
                    dragAmount += amount
                },
            )
        }

        // 生图消息优先走图片分支：无论正文是否前端渲染，图片都必须展示。
        if (!renderState.hasDisplay) {
            PendingMessagePanel(htmlPanelMaxHeight, tavernRuntime)
        } else if (hasFrontend && !isUser && imageFiles.isEmpty()) {
            if (message.swipes.size > 1 && !readOnly) {
                HtmlSwipeControls(
                    currentIndex = message.swipeIndex,
                    totalSwipes = message.swipes.size,
                    onPrevious = onSwipeRight,
                    onNext = onSwipeLeft,
                )
            }
            TavernMessageContent(
                segments = renderSegments,
                displayMessage = message,
                pluginDisplay = pluginDisplay,
                availableMaxHeight = htmlPanelMaxHeight,
                isUser = isUser,
                highlightDialogue = message.role != MessageRole.System,
                bubbleAlpha = bubbleAlpha,
                chatFontSizeSp = chatFontSizeSp,
                mediaRecords = mediaRecords,
                onRegenerateMedia = onRegenerateMedia,
                dataRoot = dataRoot,
                mediaTagRegexes = mediaTagRegexes, videoDefaultSound = videoDefaultSound,
                declareTagNames = declareTagNames, regeneratingMediaIds = regeneratingMediaIds,
                modifier = Modifier.fillMaxWidth(),
                tavernRuntime = tavernRuntime,
                onHtmlBoundaryDrag = onHtmlBoundaryDrag,
            )
        } else if (imageFiles.isEmpty()) {
            TavernMessageContent(
                segments = renderSegments,
                displayMessage = message,
                pluginDisplay = pluginDisplay,
                availableMaxHeight = htmlPanelMaxHeight,
                isUser = isUser,
                highlightDialogue = message.role != MessageRole.System,
                bubbleAlpha = bubbleAlpha,
                chatFontSizeSp = chatFontSizeSp,
                mediaRecords = mediaRecords,
                onRegenerateMedia = onRegenerateMedia,
                dataRoot = dataRoot,
                mediaTagRegexes = mediaTagRegexes, videoDefaultSound = videoDefaultSound,
                declareTagNames = declareTagNames, regeneratingMediaIds = regeneratingMediaIds,
                modifier = textBubbleModifier.then(dragModifier),
                tavernRuntime = tavernRuntime,
                onHtmlBoundaryDrag = onHtmlBoundaryDrag,
            )
        } else {
            // 生成图片消息：图片与简短文字同处一个气泡底板。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = bubbleAlpha))
                    .then(dragModifier),
            ) {
                imageFiles.forEach { file ->
                    ChatBubbleImage(file = file)
                }
                val imagePrompt = message.metadata["image_prompt"]?.jsonPrimitive?.contentOrNull
                if (!imagePrompt.isNullOrBlank()) {
                    var showPrompt by remember(message.id) { mutableStateOf(false) }
                    TextButton(onClick = { showPrompt = !showPrompt }) {
                        Text(if (showPrompt) stringResource(R.string.chat_hide_image_prompt) else stringResource(R.string.chat_bubble_view_image_prompt))
                    }
                    if (showPrompt) {
                        SelectionContainer {
                            Text(imagePrompt, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                        }
                    }
                }
                if (parts.body.isNotBlank()) {
                    TavernMessageContent(
                        segments = renderSegments,
                        displayMessage = message,
                        pluginDisplay = pluginDisplay,
                        availableMaxHeight = htmlPanelMaxHeight,
                        isUser = isUser,
                        highlightDialogue = message.role != MessageRole.System,
                        bubbleAlpha = bubbleAlpha,
                        chatFontSizeSp = chatFontSizeSp,
                        mediaRecords = mediaRecords,
                        onRegenerateMedia = onRegenerateMedia,
                        dataRoot = dataRoot,
                        mediaTagRegexes = mediaTagRegexes, videoDefaultSound = videoDefaultSound,
                        declareTagNames = declareTagNames, regeneratingMediaIds = regeneratingMediaIds,
                        modifier = Modifier.fillMaxWidth(),
                        tavernRuntime = tavernRuntime,
                        onHtmlBoundaryDrag = onHtmlBoundaryDrag,
                    )
                }
            }
        }

        if (message.swipes.size > 1 && (!hasFrontend || isUser)) {
            HtmlSwipeControls(
                currentIndex = message.swipeIndex,
                totalSwipes = message.swipes.size,
                onPrevious = onSwipeRight,
                onNext = onSwipeLeft,
            )
        }
        slots.Chips(Slots.CHAT_MESSAGE_AFTER, message)
    }
}

@Composable
internal fun TavernMessageContent(
    segments: List<TavernRenderSegment>,
    availableMaxHeight: Dp,
    isUser: Boolean,
    highlightDialogue: Boolean,
    bubbleAlpha: Float,
    chatFontSizeSp: Int,
    modifier: Modifier = Modifier,
    tavernRuntime: TavernMessageRuntime,
    onHtmlBoundaryDrag: (Float) -> Unit,
    mediaRecords: List<app.tellev.core.media.MediaRecord> = emptyList(),
    onRegenerateMedia: (String) -> Unit = {},
    dataRoot: java.io.File? = null,
    mediaTagRegexes: List<String> = listOf(app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX),
    videoDefaultSound: Boolean = false,
    declareTagNames: List<String> = emptyList(),
    regeneratingMediaIds: Set<String> = emptySet(),
    displayMessage: ChatMessage? = null,
    pluginDisplay: ChatPluginDisplay? = null,
) {
    val dialogueColor = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    val displayEntries = remember(segments, mediaRecords, mediaTagRegexes, declareTagNames) {
        splitMediaEntries(
            segments = segments,
            messageRole = if (isUser) app.tellev.core.model.MessageRole.User else app.tellev.core.model.MessageRole.Assistant,
            messageId = tavernRuntime.messageId,
            records = mediaRecords,
            regexSources = mediaTagRegexes,
            declareTagNames = declareTagNames,
        )
    }
    Column(modifier = modifier.onSizeChanged {
        tavernRuntime.sizes?.record(PanelSizeKey("bubble:${tavernRuntime.messageId}", "estimate", 0,
            density.density, density.fontScale, ""), it.height)
    }) {
        displayEntries.forEachIndexed { index, entry ->
            when (entry) {
                is ChatDisplayEntry.MediaEntry -> {
                    val root = dataRoot
                    if (root != null) {
                        MediaSlotCard(
                            record = entry.record,
                            dataRoot = root,
                            onRegenerate = onRegenerateMedia,
                            videoDefaultSound = videoDefaultSound,
                            regenerating = entry.record?.id in regeneratingMediaIds,
                        )
                    }
                }
                is ChatDisplayEntry.Passthrough -> {
                    when (val segment = entry.segment) {
                        is TavernRenderSegment.Reasoning -> ReasoningBlock(
                            content = segment.content,
                            highlightDialogue = highlightDialogue,
                            bubbleAlpha = bubbleAlpha,
                            chatFontSizeSp = chatFontSizeSp,
                        )
                        is TavernRenderSegment.Frontend -> TavernHtmlPanel(
                            html = segment.html,
                            availableMaxHeight = availableMaxHeight,
                            tavernRuntime = tavernRuntime.copy(segmentIndex = index),
                            onBoundaryDrag = onHtmlBoundaryDrag,
                        )
                        else -> Unit
                    }
                }
                is ChatDisplayEntry.TextEntry -> {
                    val source = entry.segment.text
                    val text = if (displayMessage == null || pluginDisplay == null) source
                        else pluginDisplay.text(displayMessage, source)
                    // Plugin display text must never become executable card markup.
                    // AI messages with Markdown syntax render via the WebView (commonmark -> HTML),
                    // reusing TavernHtmlPanel. Plain text (user messages, short replies) stays on
                    // the cheap native Text() to avoid spinning up a WebView per bubble.
                    if (text == source && !isUser && MarkdownRenderer.looksLikeMarkdown(text)) {
                        TavernHtmlPanel(
                            html = remember(text, highlightDialogue) {
                                MarkdownRenderer.render(text, highlightDialogue = highlightDialogue)
                            },
                            availableMaxHeight = availableMaxHeight,
                            dialogueQuoteColor = if (highlightDialogue) dialogueColor.toCssHex() else null,
                            baseFontSizePx = chatFontSizeSp,
                            tavernRuntime = tavernRuntime.copy(segmentIndex = index),
                            onBoundaryDrag = onHtmlBoundaryDrag,
                        )
                    } else {
                        SelectionContainer {
                            Text(
                                text = dialogueAnnotatedString(text, dialogueColor, highlightDialogue),
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = MaterialTheme.typography.bodyLarge.fontSize * (chatFontSizeSp / 16f),
                                    lineHeight = MaterialTheme.typography.bodyLarge.lineHeight * (chatFontSizeSp / 16f),
                                ),
                                modifier = Modifier.padding(
                                    start = 12.dp,
                                    top = if (index == 0) 12.dp else 8.dp,
                                    end = 12.dp,
                                    bottom = 8.dp,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReasoningBlock(content: String, highlightDialogue: Boolean, bubbleAlpha: Float, chatFontSizeSp: Int) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = bubbleAlpha)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowDown
                else Icons.Default.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (expanded) stringResource(R.string.chat_reasoning) else stringResource(R.string.chat_reasoning_expand_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            SelectionContainer {
                Text(
                    text = dialogueAnnotatedString(
                        content,
                        MaterialTheme.colorScheme.primary,
                        highlightDialogue,
                    ),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = MaterialTheme.typography.bodySmall.fontSize * (chatFontSizeSp / 16f),
                        lineHeight = MaterialTheme.typography.bodySmall.lineHeight * (chatFontSizeSp / 16f),
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(
                        start = 10.dp,
                        end = 10.dp,
                        bottom = 10.dp,
                    ),
                )
            }
        }
    }
}

@Composable
internal fun StreamingBubble(
    text: String,
    reasoning: String,
    characterName: String,
    character: CharacterCard?,
    preset: GenerationPreset?,
    bubbleAlpha: Float,
    chatFontSizeSp: Int,
    userName: String,
    availableMaxHeight: Dp,
    tavernRuntime: TavernMessageRuntime,
    onHtmlBoundaryDrag: (Float) -> Unit,
    macroContext: app.tellev.core.prompt.MacroContext? = null,
    mediaRecords: List<app.tellev.core.media.MediaRecord> = emptyList(),
    onRegenerateMedia: (String) -> Unit = {},
    mediaTagRegexes: List<String> = listOf(app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX),
    videoDefaultSound: Boolean = false,
    dataRoot: java.io.File? = null,
    declareTagNames: List<String> = emptyList(),
) {
    val streamingInputs = remember(text, reasoning, character, preset, userName, macroContext) {
        RenderInputs(
            MessageReasoning.fromResponse(text, reasoning), MessageRole.Character,
            character, preset, userName, 0, includeNormal = true,
            macroContext = macroContext,
        )
    }
    val renderState = rememberStreamingRenderedSegments(
        streamingInputs, "${tavernRuntime.token}:streaming", tavernRuntime.sizes,
    ).value
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = characterName,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
        )
        if (!renderState.hasDisplay) PendingMessagePanel(availableMaxHeight, tavernRuntime)
        else TavernMessageContent(
            segments = renderState.segments,
            availableMaxHeight = availableMaxHeight,
            isUser = false,
            highlightDialogue = true,
            bubbleAlpha = bubbleAlpha,
            chatFontSizeSp = chatFontSizeSp,
            mediaRecords = mediaRecords,
            onRegenerateMedia = onRegenerateMedia,
            mediaTagRegexes = mediaTagRegexes,
            videoDefaultSound = videoDefaultSound,
            dataRoot = dataRoot,
            declareTagNames = declareTagNames,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = bubbleAlpha)),
            tavernRuntime = tavernRuntime,
            onHtmlBoundaryDrag = onHtmlBoundaryDrag,
        )
    }
}

internal fun dialogueAnnotatedString(
    text: String,
    color: androidx.compose.ui.graphics.Color,
    enabled: Boolean,
): AnnotatedString = buildAnnotatedString {
    append(text)
    if (!enabled) return@buildAnnotatedString
    DialogueQuoteHighlighter.findRanges(text).forEach { range ->
        addStyle(SpanStyle(color = color), range.first, range.last + 1)
    }
}

@Composable
internal fun EditMessageCard(
    initialText: String,
    onConfirm: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var text by remember { mutableStateOf(initialText) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 10,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onCancel) {
                    Text(stringResource(R.string.chat_bubble_cancel))
                }
                Spacer(modifier = Modifier.width(8.dp))
                TextButton(onClick = { onConfirm(text) }) {
                    Text(stringResource(R.string.chat_bubble_save))
                }
            }
        }
    }
}

/** A chat image file inside a bubble (generated or uploaded); tap to view full-screen. */
@Composable
internal fun ChatBubbleImage(file: java.io.File) {
    var showFull by remember(file) { mutableStateOf(false) }
    // 解码预算：宽=屏宽、高=两倍屏宽。Coil 的 size(Int) 是正方形预算，
    // 竖图会被压进宽×宽的框里再上采样显示；宽高分开给才能保住竖图清晰度，
    // 同时仍约束住 1024² 大图的内存。
    val context = LocalContext.current
    val decodeWidth = context.resources.displayMetrics.widthPixels
    val decodeBudget = coil.size.Size(decodeWidth, decodeWidth * 2)
    AsyncImage(
        model = ImageRequest.Builder(context)
            .data(file)
            .size(coil.size.SizeResolver(decodeBudget))
            .build(),
        contentDescription = stringResource(R.string.chat_image_content_desc),
        contentScale = ContentScale.FillWidth,
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { showFull = true },
    )
    if (showFull) {
        // 全屏查看不做解码预算：捏合放大后按预算解码的小图会糊，按原始尺寸解码。
        FullscreenImageViewer(
            imageRequest = ImageRequest.Builder(context).data(file).build(),
            contentDescription = null,
            onDismiss = { showFull = false },
        )
    }
}
