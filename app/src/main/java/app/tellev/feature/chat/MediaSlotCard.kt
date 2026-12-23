package app.tellev.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import coil.compose.AsyncImage
import java.io.File

/**
 * In-bubble media slot: pending/queued/generating placeholder, generated image with prompt
 * caption, or retryable error card. Video records render the first-frame poster with a play
 * badge; tapping opens the fullscreen [MediaLightbox]. Mirrors the plugin's mag-placeholder/
 * mag-media states.
 */
@Composable
internal fun MediaSlotCard(
    record: MediaRecord?,
    dataRoot: File,
    onRegenerate: (String) -> Unit,
    videoDefaultSound: Boolean = false,
    /** In-place regeneration of a DONE record: old image stays under a spinner overlay. */
    regenerating: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var showLightbox by remember { mutableStateOf(false) }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        ),
    ) {
        when (record?.status) {
            MediaGenStatus.DONE, null -> GeneratedMediaContent(
                record = record,
                dataRoot = dataRoot,
                onRegenerate = onRegenerate,
                videoDefaultSound = videoDefaultSound,
                regenerating = regenerating,
                onOpen = { showLightbox = true },
            )
            MediaGenStatus.QUEUED, MediaGenStatus.IDLE -> PendingMediaContent(
                text = stringResource(R.string.mediagen_status_queued),
                prompt = record?.finalPrompt?.ifBlank { record.rawPrompt }.orEmpty(),
            )
            MediaGenStatus.GENERATING -> PendingMediaContent(
                text = stringResource(R.string.mediagen_media_slot_loading),
                prompt = record?.finalPrompt?.ifBlank { record.rawPrompt }.orEmpty(),
                loading = true,
            )
            MediaGenStatus.ERROR -> ErrorMediaContent(record, onRegenerate)
        }
    }
    if (showLightbox && record != null) {
        MediaLightbox(
            record = record,
            dataRoot = dataRoot,
            defaultSound = videoDefaultSound,
            onDismiss = { showLightbox = false },
        )
    }
}

@Composable
private fun GeneratedMediaContent(
    record: MediaRecord?,
    dataRoot: File,
    onRegenerate: (String) -> Unit,
    videoDefaultSound: Boolean,
    regenerating: Boolean,
    onOpen: () -> Unit,
) {
    val prompt = record?.finalPrompt?.ifBlank { record.rawPrompt }.orEmpty()
    val file = remember(record?.relativePath, dataRoot) {
        record?.relativePath?.takeIf { it.isNotBlank() }?.let { rel ->
            dataRoot.resolve(rel).takeIf { it.isFile }
        }
    }
    if (file == null) {
        PendingMediaContent(stringResource(R.string.mediagen_media_slot_pending), prompt)
        return
    }
    val isVideo = record?.mediaType == MEDIA_TYPE_VIDEO
    val poster = remember(record?.posterPath, dataRoot) {
        record?.posterPath?.takeIf { it.isNotBlank() }?.let { rel ->
            dataRoot.resolve(rel).takeIf { it.isFile }
        }
    }
    Column {
        // 描述在图上方（卡片里唯一显示处，正文已剥离），不截断。
        record?.declare?.takeIf { it.isNotBlank() }?.let { declare ->
            Text(
                text = declare,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 8.dp),
            )
        }
        if (isVideo) {
            // Poster-first playback (plugin buildMediaWrap): tap the first frame to watch.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !regenerating, onClick = onOpen),
            ) {
                AsyncImage(
                    model = poster ?: file,
                    contentDescription = record?.rawPrompt,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                )
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.align(Alignment.Center).size(48.dp),
                )
                if (regenerating) RegenOverlay()
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !regenerating, onClick = onOpen),
            ) {
                ChatBubbleImage(file = file)
                if (regenerating) RegenOverlay()
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, bottom = 4.dp),
        ) {
            Text(
                text = prompt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            CopyPromptButton(
                prompt = prompt,
                contentDescription = stringResource(R.string.mediagen_copy_prompt),
                enabled = !regenerating,
            )
            TextButton(
                onClick = { record?.let { onRegenerate(it.id) } },
                enabled = !regenerating,
            ) {
                Text(stringResource(R.string.mediagen_regenerate))
            }
        }
    }
}

@Composable
private fun PendingMediaContent(text: String, prompt: String, loading: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(12.dp),
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Icon(
                Icons.Filled.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
            if (prompt.isNotBlank()) {
                Text(
                    text = prompt,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ErrorMediaContent(record: MediaRecord, onRegenerate: (String) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(12.dp),
    ) {
        Icon(
            Icons.Filled.BrokenImage,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.mediagen_status_error),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            val message = record.error.orEmpty()
            if (message.isNotBlank()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val prompt = record.finalPrompt.ifBlank { record.rawPrompt }
            if (prompt.isNotBlank()) {
                Text(
                    text = prompt,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        CopyPromptButton(
            prompt = record.finalPrompt.ifBlank { record.rawPrompt },
            contentDescription = stringResource(R.string.mediagen_copy_prompt),
        )
        TextButton(onClick = { onRegenerate(record.id) }) {
            Text(stringResource(R.string.mediagen_retry))
        }
    }
}

@Composable
private fun CopyPromptButton(prompt: String, contentDescription: String, enabled: Boolean = true) {
    val clipboard = LocalClipboardManager.current
    TextButton(
        onClick = { clipboard.setText(AnnotatedString(prompt)) },
        enabled = enabled && prompt.isNotBlank(),
    ) {
        Text(contentDescription, maxLines = 1)
    }
}

/** Scrim + spinner over the old image while an in-place regeneration runs. */
@Composable
internal fun RegenOverlay() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(30.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.mediagen_regen_running),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
            )
        }
    }
}
