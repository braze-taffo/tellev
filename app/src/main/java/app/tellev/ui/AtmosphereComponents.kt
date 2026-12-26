package app.tellev.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.io.File

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CharacterPortraitCard(
    name: String,
    tags: List<String>,
    file: File?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val compact = maxWidth < 116.dp
        val type = MaterialTheme.typography
        val captionHeight = with(LocalDensity.current) {
            if (compact) type.titleSmall.lineHeight.toDp()
            else type.titleMedium.lineHeight.toDp() + type.bodySmall.lineHeight.toDp() + 3.dp
        }
        val subtitle = tags.filter(String::isNotBlank).take(2).joinToString(" · ")
        Column(Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(if (compact) 13.dp else 19.dp))
            .background(MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
            Box(Modifier.fillMaxWidth().heightIn(max = 430.dp).aspectRatio(.88f)) {
                CharacterCover(file, name, Modifier.fillMaxSize())
                Box(Modifier.align(Alignment.TopEnd).padding(if (compact) 3.dp else 6.dp)) { trailing() }
            }
            Column(
                Modifier.padding(horizontal = if (compact) 6.dp else 13.dp, vertical = if (compact) 8.dp else 12.dp)
                    .heightIn(min = captionHeight),
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
            ) {
                Text(name, style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                    maxLines = if (compact || subtitle.isNotEmpty()) 1 else 2, overflow = TextOverflow.Ellipsis)
                if (!compact && subtitle.isNotEmpty()) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private val coverTints = listOf(
    Color(0xFF5183BA), Color(0xFF498D88), Color(0xFF886FAD),
    Color(0xFFB36D5C), Color(0xFF5A75BE), Color(0xFF9E6287),
)

/** Presentation only: covers reuse the card image and never write to the card. */
@Composable
fun CharacterCover(file: File?, name: String, modifier: Modifier = Modifier) {
    val tint = coverTints[(name.hashCode() and Int.MAX_VALUE) % coverTints.size]
    val top = androidx.compose.ui.graphics.lerp(tint, Color.White, .38f)
    val bottom = androidx.compose.ui.graphics.lerp(tint, Color.Black, .14f)
    Box(
        modifier = modifier.background(Brush.linearGradient(listOf(top, bottom))).clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        val first = characterInitial(name)
        Text(
            first, style = MaterialTheme.typography.displayMedium, maxLines = 1,
            fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = .9f),
        )
        // The gradient/initial stays visible for JSON cards and failed image decodes.
        if (file != null) {
            AsyncImage(
                model = file,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun AtmosphereIntro(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Surface(shape = RoundedCornerShape(14.dp), color = colors.primaryContainer) {
            Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.padding(11.dp).size(24.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (label != null) Text(label, style = MaterialTheme.typography.labelMedium, color = colors.primary)
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
fun QuietTag(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Text(text, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
