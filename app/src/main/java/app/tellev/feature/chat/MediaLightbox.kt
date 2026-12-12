package app.tellev.feature.chat

import android.widget.VideoView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.tellev.R
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaRecord
import coil.compose.AsyncImage
import java.io.File

/**
 * Fullscreen media viewer shared by chat bubbles, the gallery and the settings test tab:
 * image / video (looping VideoView) plus the prompt-adjacent declare and a copy-prompt
 * action (plugin gallery lightbox). Video starts muted unless [defaultSound]; the speaker
 * button toggles sound on a user gesture.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaLightbox(
    record: MediaRecord,
    dataRoot: File,
    defaultSound: Boolean,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            TopAppBar(
                title = {
                    Text(
                        text = record.prefixName?.takeIf { it.isNotBlank() } ?: record.format,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
            val file = remember(record.relativePath) {
                record.relativePath?.takeIf { it.isNotBlank() }?.let { rel ->
                    dataRoot.resolve(rel).takeIf { it.isFile }
                }
            }
            if (file == null) {
                Text(
                    text = stringResource(R.string.mediagen_media_slot_pending),
                    modifier = Modifier.padding(32.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                return@Column
            }
            if (record.mediaType == MEDIA_TYPE_VIDEO) {
                VideoPlayer(
                    file = file,
                    initiallyMuted = !defaultSound,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                AsyncImage(
                    model = file,
                    contentDescription = record.rawPrompt,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            record.declare?.takeIf { it.isNotBlank() }?.let { declare ->
                Text(
                    text = declare,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            val prompt = record.finalPrompt.ifBlank { record.rawPrompt }
            if (prompt.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 16.dp, end = 4.dp, bottom = 12.dp),
                ) {
                    Text(
                        text = prompt,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    val clipboard = LocalClipboardManager.current
                    TextButton(onClick = { clipboard.setText(AnnotatedString(prompt)) }) {
                        Text(stringResource(R.string.mediagen_copy_final_prompt))
                    }
                }
            }
            Spacer(Modifier.padding(bottom = 24.dp))
        }
    }
}

/**
 * Looping VideoView used inside the lightbox; starts playing immediately. The speaker button
 * toggles sound in-place (VideoView needs a user gesture for audible playback anyway).
 */
@Composable
fun VideoPlayer(file: File, initiallyMuted: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // VideoView exposes no volume API; the prepared MediaPlayer does the muting instead.
    var media by remember(file) { mutableStateOf<android.media.MediaPlayer?>(null) }
    val player = remember(file) {
        VideoView(context).apply {
            setVideoPath(file.absolutePath)
            setOnPreparedListener { mp ->
                mp.isLooping = true
                mp.setVolume(if (initiallyMuted) 0f else 1f, if (initiallyMuted) 0f else 1f)
                media = mp
                start()
            }
        }
    }
    var soundOn by remember(file) { mutableStateOf(!initiallyMuted) }
    Row(modifier = modifier) {
        AndroidView(factory = { player }, modifier = Modifier.weight(1f))
        IconButton(onClick = {
            soundOn = !soundOn
            media?.setVolume(if (soundOn) 1f else 0f, if (soundOn) 1f else 0f)
        }) {
            Icon(
                if (soundOn) Icons.Filled.VolumeUp else Icons.Filled.VolumeOff,
                contentDescription = null,
            )
        }
    }
}
