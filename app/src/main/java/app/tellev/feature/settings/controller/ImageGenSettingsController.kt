package app.tellev.feature.settings.controller

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.provider.NovelAiImageSettings
import app.tellev.core.provider.NovelAiImageRelay
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import app.tellev.feature.settings.MediaDirectory
import app.tellev.feature.settings.SettingsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ImageGenSettingsController(
    private val secretStore: SecretStore,
    private val providerRegistry: ProviderRegistry,
    private val scope: CoroutineScope,
    private val stateFlow: MutableStateFlow<SettingsUiState>,
    private val directory: MediaDirectory = MediaDirectory(),
) {
    fun selectImageEngine(engine: String) {
        stateFlow.update { it.copy(imageEngine = engine) }
        scope.launch {
            runCatching { ProviderConfigPersistence.saveImageEngine(secretStore, engine) }
        }
    }

    fun updateNovelAiToken(value: String) {
        stateFlow.update { it.copy(novelAiToken = value, novelAiStatus = null) }
    }

    fun updateNovelAiRelayToken(value: String) {
        stateFlow.update { it.copy(novelAiRelayToken = value, novelAiStatus = null) }
    }

    fun updateNovelAiSettings(transform: (NovelAiImageSettings) -> NovelAiImageSettings) {
        stateFlow.update { state -> state.copy(novelAiSettings = transform(state.novelAiSettings), novelAiStatus = null) }
    }

    fun testNovelAiImage() {
        val state = stateFlow.value
        val config = ProviderConfigPersistence.novelAiImageConfig(state.novelAiSettings, state.novelAiToken, state.novelAiRelayToken)
        scope.launch {
            stateFlow.update { it.copy(isTestingNovelAi = true, novelAiStatus = null, error = null) }
            try {
                val status = withContext(Dispatchers.IO) { directory.test(config, providerRegistry) }
                stateFlow.update { current ->
                    current.copy(isTestingNovelAi = false,
                        novelAiStatus = status.takeIf { state.novelAiSettings == current.novelAiSettings &&
                            state.novelAiToken == current.novelAiToken && state.novelAiRelayToken == current.novelAiRelayToken })
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                stateFlow.update { it.copy(isTestingNovelAi = false) }
                throw cancelled
            } catch (e: Exception) {
                stateFlow.update {
                    it.copy(isTestingNovelAi = false, error = UiStrings.get(S.imgctl_novelai_test_failed, e.message))
                }
            }
        }
    }

    fun saveNovelAiImageConfig() {
        val state = stateFlow.value
        scope.launch {
            stateFlow.update { it.copy(isLoading = true, error = null) }
            try {
                NovelAiImageRelay.validate(state.novelAiSettings)
                val token = (if (state.novelAiSettings.useRelay) state.novelAiRelayToken else state.novelAiToken).trim()
                val tokenId = if (state.novelAiSettings.useRelay) NovelAiImageSettings.RELAY_TOKEN_SECRET_ID
                    else "provider-${ProviderCatalog.NOVELAI_IMAGE}-apikey"
                if (token.isNotBlank()) {
                    secretStore.putSecret(tokenId, token)
                } else {
                    secretStore.deleteSecret(tokenId)
                }
                ProviderConfigPersistence.saveNovelAiImageSettings(secretStore, state.novelAiSettings)
                stateFlow.update {
                    it.copy(isLoading = false, info = UiStrings.get(S.imgctl_novelai_saved))
                }
            } catch (e: Exception) {
                stateFlow.update {
                    it.copy(isLoading = false, error = UiStrings.get(S.imgctl_novelai_save_failed, e.message))
                }
            }
        }
    }
}
