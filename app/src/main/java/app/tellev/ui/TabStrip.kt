package app.tellev.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Type size must not force the last standard destination offscreen. Extra tabs may still scroll. */
internal fun tabItemWidth(available: Dp, count: Int): Dp =
    (available / count.coerceAtLeast(1)).coerceAtLeast(48.dp)

/** A compact bar with room for provider-owned tabs, including seven destinations on a narrow phone. */
@Composable
internal fun TabStrip(
    count: Int,
    selectedIndex: Int,
    compact: Boolean,
    slots: @Composable () -> Unit,
    content: @Composable RowScope.(Dp) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        slots()
        if (count > 0) {
            BoxWithConstraints(
                Modifier.widthIn(max = 660.dp).fillMaxWidth()
                    .padding(horizontal = if (count > 6) 6.dp else 10.dp, vertical = if (compact) 3.dp else 7.dp),
            ) {
                val density = LocalDensity.current
                val available = maxWidth - 8.dp
                val itemWidth = tabItemWidth(available, count)
                val scroll = rememberScrollState()
                LaunchedEffect(selectedIndex, itemWidth, available, count, density) {
                    if (selectedIndex !in 0 until count) return@LaunchedEffect
                    val target = itemWidth * selectedIndex + (itemWidth - available) / 2
                    scroll.animateScrollTo(with(density) { target.roundToPx() }.coerceAtLeast(0))
                }
                Surface(
                    shape = RoundedCornerShape(32.dp),
                    color = colors.surface,
                    shadowElevation = 3.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.horizontalScroll(scroll).selectableGroup().padding(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { content(itemWidth) }
                }
            }
        }
    }
}

@Composable
internal fun TabDestination(
    label: String,
    icon: ImageVector,
    width: Dp,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showBadge: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val tint = if (selected) colors.primary else colors.onSurfaceVariant
    val smallLabel = width < 54.dp || LocalDensity.current.fontScale > 1.15f
    Column(
        modifier.width(width).clip(RoundedCornerShape(26.dp))
            .background(if (selected) colors.primary.copy(alpha = .12f) else Color.Transparent)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = if (compact) 48.dp else 54.dp)
            .padding(vertical = 3.dp, horizontal = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BadgedBox(badge = { if (showBadge) Badge() }) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(if (compact) 21.dp else 23.dp))
        }
        Text(
            label, color = tint, style = MaterialTheme.typography.labelSmall,
            fontSize = if (smallLabel) 10.sp else 11.sp, lineHeight = 15.sp,
            letterSpacing = if (smallLabel) (-.2).sp else 0.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
