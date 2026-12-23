package app.tellev.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.ui.theme.ThemeAccent
import app.tellev.ui.theme.ThemeMode
import app.tellev.ui.theme.darkColors
import app.tellev.ui.theme.isDarkTheme
import app.tellev.ui.theme.lightColors
import kotlin.math.roundToInt

@Composable
internal fun ThemeOption(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected,
                onClick = onClick,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

/** Full-palette preview card: mini chat bubbles over the theme's own
 *  background, so the whole look (not just the accent) is visible at a glance. */
@Composable
internal fun ThemeCard(
    accent: ThemeAccent,
    label: String,
    selected: Boolean,
    dark: Boolean,
    onClick: () -> Unit,
) {
    val scheme = if (dark) accent.darkColors() else accent.lightColors()
    val borderColor = if (selected) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.outlineVariant
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .height(88.dp)
            .clip(shape)
            .background(scheme.background)
            .border(if (selected) 2.dp else 1.dp, borderColor, shape)
            .selectable(selected = selected, onClick = onClick),
    ) {
        // 迷你预览：对方气泡（左上）/ 我的气泡（右下），高低错开
        Box(
            modifier = Modifier
                .padding(start = 8.dp, top = 8.dp)
                .width(40.dp)
                .height(14.dp)
                .background(scheme.surfaceVariant, RoundedCornerShape(4.dp)),
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 8.dp, top = 12.dp)
                .width(40.dp)
                .height(14.dp)
                .background(scheme.primaryContainer, RoundedCornerShape(4.dp)),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onBackground,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 6.dp),
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(16.dp)
                    .background(scheme.background, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = scheme.primary,
                )
            }
        }
    }
}

internal fun LazyListScope.appearanceSectionItems(
    state: SettingsUiState,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetThemeAccent: (ThemeAccent) -> Unit,
    onSetChatBubbleAlpha: (Float) -> Unit,
    onSetChatFontSizeSp: (Int) -> Unit,
    onSetChatImmersive: (Boolean) -> Unit,
    onSetInterfaceStyle: (app.tellev.ui.theme.InterfaceStyle) -> Unit,
) {
    item(key = "theme_header") {
        SectionHeader(
            icon = Icons.Default.DarkMode,
            title = stringResource(R.string.setapp_title),
        )
    }

    item(key = "interface_options") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.interface_style_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.interface_style_hint), style = MaterialTheme.typography.bodySmall)
            ThemeOption(
                icon = Icons.Default.PhoneAndroid,
                label = stringResource(R.string.interface_style_classic),
                selected = state.interfaceStyle == app.tellev.ui.theme.InterfaceStyle.Classic,
                onClick = { onSetInterfaceStyle(app.tellev.ui.theme.InterfaceStyle.Classic) },
            )
            ThemeOption(
                icon = Icons.Default.PhoneAndroid,
                label = stringResource(R.string.interface_style_dsh),
                selected = state.interfaceStyle == app.tellev.ui.theme.InterfaceStyle.Dsh,
                onClick = { onSetInterfaceStyle(app.tellev.ui.theme.InterfaceStyle.Dsh) },
            )
        }
    }

    item(key = "theme_options") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ThemeOption(
                icon = Icons.Default.LightMode,
                label = stringResource(R.string.setapp_theme_light),
                selected = state.themeMode == ThemeMode.Light,
                onClick = { onSetThemeMode(ThemeMode.Light) },
            )
            ThemeOption(
                icon = Icons.Default.DarkMode,
                label = stringResource(R.string.setapp_theme_dark),
                selected = state.themeMode == ThemeMode.Dark,
                onClick = { onSetThemeMode(ThemeMode.Dark) },
            )
            ThemeOption(
                icon = Icons.Default.PhoneAndroid,
                label = stringResource(R.string.setapp_theme_system),
                selected = state.themeMode == ThemeMode.System,
                onClick = { onSetThemeMode(ThemeMode.System) },
            )
        }
    }

    if (state.interfaceStyle == app.tellev.ui.theme.InterfaceStyle.Classic) {
    item(key = "accent_label") {
        Text(
            text = stringResource(R.string.setapp_accent_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 8.dp),
        )
    }

    item(key = "accent_options") {
        val dark = state.themeMode.isDarkTheme(isSystemInDarkTheme())
        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemeAccent.entries.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { accent ->
                        Box(modifier = Modifier.weight(1f)) {
                            ThemeCard(
                                accent = accent,
                                label = accentCardLabel(accent),
                                selected = state.themeAccent == accent,
                                dark = dark,
                                onClick = { onSetThemeAccent(accent) },
                            )
                        }
                    }
                    // 不足 3 个的最后一行补空位，保证每张卡等宽
                    repeat(3 - row.size) {
                        Box(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }

    }

    item(key = "chat_immersive") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.setapp_immersive_chat),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(R.string.setapp_immersive_chat_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = state.chatImmersive,
                onCheckedChange = onSetChatImmersive,
            )
        }
    }

    item(key = "bubble_alpha") {
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            Text(
                text = stringResource(R.string.setapp_bubble_alpha, (state.chatBubbleAlpha * 100).toInt()),
                style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
                value = state.chatBubbleAlpha,
                onValueChange = onSetChatBubbleAlpha,
                valueRange = 0f..1f,
            )
        }
    }

    item(key = "chat_font_size") {
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.setapp_font_size, state.chatFontSizeSp), style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = state.chatFontSizeSp.toFloat(),
                onValueChange = { onSetChatFontSizeSp((it / 2).roundToInt() * 2) },
                valueRange = 14f..20f,
                steps = 2,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf(14, 16, 18, 20).forEach { Text("$it", style = MaterialTheme.typography.labelSmall) }
            }
            Text(
                stringResource(R.string.setapp_preview_text),
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = MaterialTheme.typography.bodyLarge.fontSize * (state.chatFontSizeSp / 16f),
                    lineHeight = MaterialTheme.typography.bodyLarge.lineHeight * (state.chatFontSizeSp / 16f),
                ),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    item(key = "divider_4") {
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    }
}

@Composable
private fun accentCardLabel(accent: ThemeAccent): String = stringResource(
    when (accent) {
        ThemeAccent.Warm -> R.string.setapp_accent_warm
        ThemeAccent.Classic -> R.string.setapp_accent_classic
        ThemeAccent.Mono -> R.string.setapp_accent_mono
        ThemeAccent.Sakura -> R.string.setapp_accent_sakura
        ThemeAccent.Forest -> R.string.setapp_accent_forest
        ThemeAccent.Ocean -> R.string.setapp_accent_ocean
        ThemeAccent.Lavender -> R.string.setapp_accent_lavender
        ThemeAccent.Amber -> R.string.setapp_accent_amber
        ThemeAccent.Midnight -> R.string.setapp_accent_midnight
    }
)
