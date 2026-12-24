package app.tellev.feature.settings

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.tellev.LocalTellevGraph
import app.tellev.core.guide.GuideKind
import app.tellev.feature.update.UpdateViewModel

@Composable
internal fun NativeSettingsPage(
    owner: ViewModelStoreOwner,
    path: String,
    updates: UpdateViewModel,
    focus: Int,
    onOpenGuide: (GuideKind) -> Unit,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
    actingPluginId: String = SettingsPlugin.ID,
    actingChain: List<String> = emptyList(),
) {
    val graph = LocalTellevGraph.current
    val vm: SettingsViewModel = viewModel(
        viewModelStoreOwner = owner,
        factory = SettingsViewModelFactory(
            graph.dataStore, graph.providerRegistry, graph.secretStore, graph.appPreferences,
            graph.themeModeFlow, graph.themeAccentFlow, graph.chatBubbleAlphaFlow,
            graph.chatFontSizeSpFlow, graph.chatImmersiveFlow, graph.interfaceStyleFlow, graph.pluginHub, actingPluginId, actingChain,
        ),
    )
    SettingsScreen(
        viewModel = vm,
        updateViewModel = updates,
        imageGenDetailsOnly = path == "settings/imagegen",
        ttsDetailsOnly = path == "settings/tts",
        providerDetailsOnly = path == "settings/providers",
        presetFocusRequest = if (path == "settings") focus else 0,
        onOpenGuide = onOpenGuide,
        onOpenProviderSettings = { onNavigate("settings/providers") },
        onOpenTtsSettings = { onNavigate("settings/tts") },
        onOpenImageGenSettings = { onNavigate("settings/imagegen") },
        onBack = onBack,
        onManagePlugins = { onNavigate("plugins") },
    )
}
