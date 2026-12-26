package app.tellev.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.ui.PageSegments
import app.tellev.ui.theme.InterfaceStyle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import app.tellev.ui.theme.ThemeAccent
import app.tellev.ui.theme.ThemeMode
import app.tellev.ui.theme.darkColors
import app.tellev.ui.theme.isDarkTheme
import app.tellev.ui.theme.lightColors
import kotlin.math.roundToInt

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
    Column(
        modifier = Modifier.fillMaxWidth()
            .clip(shape)
            .background(scheme.background)
            .border(if (selected) 2.dp else 1.dp, borderColor, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(48.dp)) {
            Box(Modifier.align(Alignment.TopStart).padding(top = 2.dp)
                .fillMaxWidth(.55f).height(15.dp).background(scheme.surfaceVariant, RoundedCornerShape(8.dp)))
            Box(Modifier.align(Alignment.BottomEnd).padding(bottom = 8.dp)
                .fillMaxWidth(.55f).height(15.dp).background(scheme.primaryContainer, RoundedCornerShape(8.dp)))
            if (selected) {
                Box(Modifier.align(Alignment.TopEnd).size(18.dp).background(scheme.primary, CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp), tint = scheme.onPrimary)
                }
            }
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onBackground, textAlign = TextAlign.Center)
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

    item(key = "theme_options") {
        val modes = listOf(ThemeMode.Light, ThemeMode.Dark, ThemeMode.System)
        PageSegments(
            labels = listOf(stringResource(R.string.setapp_theme_light), stringResource(R.string.setapp_theme_dark),
                stringResource(R.string.setapp_theme_system)),
            selected = modes.indexOf(state.themeMode),
            onSelect = { onSetThemeMode(modes[it]) },
            role = Role.RadioButton,
        )
    }

    item(key = "interface_options") {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.interface_style_title), style = MaterialTheme.typography.titleMedium)
                PageSegments(
                    labels = listOf(stringResource(R.string.interface_style_classic), stringResource(R.string.interface_style_dsh)),
                    selected = if (state.interfaceStyle == InterfaceStyle.Classic) 0 else 1,
                    onSelect = { onSetInterfaceStyle(if (it == 0) InterfaceStyle.Classic else InterfaceStyle.Dsh) },
                    role = Role.RadioButton,
                )
                Text(stringResource(R.string.interface_style_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (state.interfaceStyle == InterfaceStyle.Classic) {
        item(key = "accent_label") {
            Text(stringResource(R.string.setapp_accent_label), style = MaterialTheme.typography.titleMedium)
        }
        item(key = "accent_options") {
            val dark = state.themeMode.isDarkTheme(isSystemInDarkTheme())
            val config = LocalConfiguration.current
            val columns = if (config.screenWidthDp < 350 || config.fontScale > 1.25f) 2 else 3
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ThemeAccent.entries.chunked(columns).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { accent ->
                            Box(modifier = Modifier.weight(1f)) {
                                ThemeCard(
                                    accent = accent, label = accentCardLabel(accent),
                                    selected = state.themeAccent == accent, dark = dark,
                                    onClick = { onSetThemeAccent(accent) },
                                )
                            }
                        }
                        repeat(columns - row.size) { Box(modifier = Modifier.weight(1f)) }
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
