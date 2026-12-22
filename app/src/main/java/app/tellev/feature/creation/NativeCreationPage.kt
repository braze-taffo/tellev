package app.tellev.feature.creation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.tellev.LocalTellevGraph
import app.tellev.core.plugin.builtin.CreationPlugin

@Composable
internal fun NativeCreationPage(
    owner: ViewModelStoreOwner,
    path: String,
    sourceId: String?,
    onBack: () -> Unit,
    onOpenEditor: () -> Unit,
    onSaved: (Boolean) -> Unit,
    actingPluginId: String = CreationPlugin.ID,
    actingChain: List<String> = emptyList(),
) {
    val graph = LocalTellevGraph.current
    val vm: CreationViewModel = viewModel(
        viewModelStoreOwner = owner,
        factory = CreationViewModelFactory(
            LocalContext.current.filesDir.resolve("ai-creation"), graph.dataStore,
            graph.secretStore, graph.providerRegistry, graph.pluginHub, actingPluginId, actingChain,
        ),
    )
    if (path == "creation/home") {
        CreationHomeScreen(viewModel = vm, onBack = onBack, onOpenEditor = onOpenEditor)
        return
    }
    LaunchedEffect(path, sourceId) {
        if (!sourceId.isNullOrBlank()) when (path) {
            "creation/edit/character" -> vm.startFromCharacter(sourceId)
            "creation/edit/world" -> vm.startFromWorldBook(sourceId)
            "creation/from-character/world" -> vm.startWorldBookFromCharacter(sourceId)
        }
    }
    CreationEditorScreen(
        viewModel = vm, onBack = onBack,
        onSaved = { kind, _ -> onSaved(kind == CreationKind.Character) },
    )
}
