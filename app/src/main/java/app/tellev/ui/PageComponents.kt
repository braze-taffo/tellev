package app.tellev.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val PageMargin = 20.dp
internal val ReadingWidth = 760.dp
internal val LibraryWidth = 1040.dp

internal fun Modifier.pageWidth(library: Boolean = false) = fillMaxWidth()
    .wrapContentWidth(Alignment.CenterHorizontally)
    .widthIn(max = if (library) LibraryWidth else ReadingWidth)
    .fillMaxWidth()

/** Leading labels and trailing actions share a baseline. Long translations can take a second row. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PageHeader(
    title: String,
    modifier: Modifier = Modifier,
    library: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    Box(modifier.fillMaxWidth().statusBarsPadding(), contentAlignment = Alignment.Center) {
        val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
        FlowRow(
            modifier = Modifier.widthIn(max = if (library) LibraryWidth else ReadingWidth)
                .fillMaxWidth().padding(start = PageMargin, end = 12.dp, top = if (compact) 0.dp else 8.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                title, modifier = Modifier.align(Alignment.CenterVertically).heightIn(min = 40.dp)
                    .semantics { heading() }.padding(end = 8.dp),
                style = if (compact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineLarge,
            )
            if (actions != null) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                    Row(
                        modifier = Modifier.align(Alignment.CenterVertically).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions,
                    )
                }
            }
        }
    }
}

/** Secondary pages keep the platform back action and wrap long translated actions below the title. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PageToolbar(
    title: String,
    backLabel: String,
    onBack: (() -> Unit)?,
    backIcon: ImageVector = Icons.AutoMirrored.Filled.ArrowBack,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    FlowRow(
        modifier = Modifier.statusBarsPadding().pageWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            Modifier.align(Alignment.CenterVertically).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(backIcon, backLabel, tint = MaterialTheme.colorScheme.primary)
                }
            } else {
                Spacer(Modifier.width(PageMargin - 8.dp))
            }
            Text(title, style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 8.dp).semantics { heading() })
        }
        if (actions != null) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                Row(Modifier.align(Alignment.CenterVertically).horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically, content = actions)
            }
        }
    }
}

@Composable
internal fun PageEmptyState(
    icon: ImageVector,
    title: String,
    detail: String?,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f))
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (!detail.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(detail, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

/** Leave short landscape windows room for the actual page. In portrait all four destinations stay visible. */
internal fun segmentRowSize(widths: List<Dp>, available: Dp, compactHeight: Boolean): Int =
    if (!compactHeight && widths.size >= 4 && widths.fold(0.dp) { a, b -> a + b } > available) {
        (widths.size + 1) / 2
    } else widths.size.coerceAtLeast(1)

@Composable
internal fun PageSegments(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    role: Role = Role.Tab,
) {
    if (labels.isEmpty()) return
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val natural = remember(labels, density, measurer, style) {
        labels.map { label ->
            val width = measurer.measure(label, style, softWrap = false).size.width
            with(density) { (width.toDp() + 20.dp).coerceAtLeast(54.dp) }
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        val space = maxWidth - 6.dp
        val spare = (space - natural.fold(0.dp) { a, b -> a + b }).coerceAtLeast(0.dp)
        val widths = natural.map { it + spare / labels.size.coerceAtLeast(1) }
        val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
        val rowSize = segmentRowSize(natural, space, compact)
        val wrapped = rowSize < labels.size
        val radius = RoundedCornerShape(14.dp)
        val colors = MaterialTheme.colorScheme
        val selectionColor = if (colors.surface.luminance() < .3f) {
            colors.onSurface.copy(alpha = .19f).compositeOver(colors.surfaceVariant)
        } else colors.surface
        LaunchedEffect(selected, widths, space, wrapped) {
            if (wrapped || selected !in widths.indices) return@LaunchedEffect
            val start = widths.take(selected).fold(0.dp) { a, b -> a + b }
            val target = with(density) { (start + (widths[selected] - space) / 2).roundToPx() }
            scroll.animateScrollTo(target.coerceAtLeast(0))
        }
        Column(Modifier.fillMaxWidth().clip(radius).background(colors.surfaceVariant).selectableGroup().padding(3.dp)) {
            labels.indices.chunked(rowSize).forEach { row ->
                Row(
                    Modifier.fillMaxWidth().then(if (wrapped) Modifier else Modifier.horizontalScroll(scroll)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    row.forEach { i ->
                        val active = i == selected
                        Surface(
                            modifier = if (wrapped) Modifier.weight(1f) else Modifier.width(widths[i]),
                            color = if (active) selectionColor else androidx.compose.ui.graphics.Color.Transparent,
                            shadowElevation = if (active) 1.dp else 0.dp, shape = RoundedCornerShape(11.dp),
                        ) {
                            Box(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .selectable(active, role = role, onClick = { onSelect(i) })
                                    .padding(horizontal = 4.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(labels[i], style = style, textAlign = TextAlign.Center,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (active) colors.onSurface else colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PageSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = value, onValueChange = onValueChange, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        modifier = modifier.fillMaxWidth(),
    ) { edit ->
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .background(colors.surfaceVariant, RoundedCornerShape(15.dp))
            .padding(start = 13.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Search, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(9.dp))
            Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
                if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                edit()
            }
            trailing()
        }
    }
}
