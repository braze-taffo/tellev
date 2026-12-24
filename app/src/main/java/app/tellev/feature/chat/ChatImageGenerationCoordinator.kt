package app.tellev.feature.chat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.Attachment
import app.tellev.core.model.AttachmentSource
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatSession
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageReasoning
import app.tellev.core.model.MessageRole
import app.tellev.core.model.Persona
import app.tellev.core.model.TellevError
import app.tellev.core.model.reasoningParts
import app.tellev.core.media.ComfyWorkflowSurgery
import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.builtin.PluginAwareLlmBridge
import app.tellev.core.plugin.capabilities.RoutedMediaGenerator
import app.tellev.core.media.MediaPromptPipeline
import app.tellev.core.media.toComfyUiSettings
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.provider.ComfyUiSettings
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.NovelAiImageSettings
import app.tellev.core.provider.ProviderAdapter
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.supportsChatGeneration
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.GeneratedImage
import app.tellev.core.storage.GeneratedImageStore
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Coordinates image generation requests, scene prompt summarization,
 * engine resolution, and image persistence.
 */
internal class ChatImageGenerationCoordinator(
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val secretStore: SecretStore,
    private val generatedImageStore: GeneratedImageStore,
    private val mediaSettingsStore: MediaGenSettingsStore,
    private val pluginHub: PluginHub? = null,
) {
    private val media = RoutedMediaGenerator(pluginHub, RoutedMediaGenerator.CHAT_CALLER, dataStore.layout)

    fun mediaSelection() = media.selection()

    private var imageGenerationJob: Job? = null

    val isJobActive: Boolean
        get() = imageGenerationJob?.isActive == true

    // 在途生图所属会话：删除任意会话（不限于当前）前据此判定是否需要停掉。
    @Volatile
    private var activeImageSessionId: String? = null

    // 单调令牌区分「当前登记」与「已停/已完结的旧 job」：同会话 stop 后立即重开时，
    // 旧 job 的 finally 按 sessionId 比对会误清新登记，令牌比对不会。
    private val imageGenToken = java.util.concurrent.atomic.AtomicLong(0)

    fun activeImageSessionId(): String? = activeImageSessionId

    suspend fun refreshImageGenAvailability(
        onAvailabilityUpdated: (available: Boolean, configured: Set<String>, engine: String?) -> Unit,
    ) {
        val configured = configuredImageEngines()
        val engine = configured.singleOrNull()?.takeIf { it.startsWith("plugin:") }
            ?: ProviderConfigPersistence.availableImageEngine(secretStore, configured)
        onAvailabilityUpdated(configured.isNotEmpty(), configured, engine)
    }

    /**
     * ComfyUI counts as configured when the active media preset carries a workflow — the
     * merged settings surface backs the manual button with the media preset system.
     */
    private suspend fun configuredImageEngines(): Set<String> = buildSet {
        val selected = mediaSelection() ?: return@buildSet
        if (!selected.builtIn) {
            add("plugin:${selected.provider}")
            return@buildSet
        }
        if (mediaSettingsStore.load().comfyGenerationReady()) add(ProviderCatalog.COMFYUI)
        if (ProviderConfigPersistence.isNovelAiImageConfigured(secretStore)) add(ProviderCatalog.NOVELAI_IMAGE)
    }

    suspend fun refreshGeneratedImages(
        sessionId: String,
        onImagesLoaded: (sessionId: String, List<GeneratedImage>) -> Unit,
    ) {
        val images = withContext(Dispatchers.IO) { generatedImageStore.read(sessionId) }
        onImagesLoaded(sessionId, images)
    }

    fun stopImageGeneration(onStopped: () -> Unit) {
        // 先递增令牌：旧 job 的 finally 因令牌不匹配而不再触碰登记。
        imageGenToken.incrementAndGet()
        imageGenerationJob?.cancel()
        imageGenerationJob = null
        activeImageSessionId = null
        onStopped()
    }

    fun generateImage(
        prompt: String,
        negativePrompt: String,
        summarizeScene: Boolean,
        selectedEngine: String? = null,
        state: ChatUiState,
        scope: CoroutineScope,
        isTextGenerating: Boolean,
        onStatusUpdated: (isGenerating: Boolean, status: String?, diagnostic: String?, error: String?) -> Unit,
        onEngineUpdated: (engine: String, configured: Set<String>) -> Unit,
        onImagesLoaded: (sessionId: String, List<GeneratedImage>) -> Unit,
        onDiagnosticRecorded: (String) -> Unit,
    ) {
        if (!state.imageGenAvailable) {
            onStatusUpdated(false, null, null, UiStrings.get(S.chatimgco_engine_not_configured))
            return
        }
        if (state.isGenerating || isTextGenerating) {
            onStatusUpdated(false, null, null, UiStrings.get(S.chatimgco_busy_generating_text))
            return
        }
        if (state.isGeneratingImage || isJobActive) return

        val character = state.selectedCharacter
        if (character == null) {
            onStatusUpdated(false, null, null, UiStrings.get(S.chatimgco_select_character_first))
            return
        }
        val session = state.currentSession
        if (session == null) {
            onStatusUpdated(false, null, null, UiStrings.get(S.chatimgco_no_session))
            return
        }
        val userPrompt = prompt.trim()
        if (!summarizeScene && userPrompt.isBlank()) {
            onStatusUpdated(false, null, null, UiStrings.get(S.chatimgco_prompt_required))
            return
        }

        // 在 launch 外同步登记（含令牌）：协程体内的赋值可能晚于上一个 job 的
        // finally 清理；令牌保证旧 job 永远不会抹掉新登记。
        val route = mediaSelection()
        val jobSessionId = session.id
        val jobToken = imageGenToken.incrementAndGet()
        activeImageSessionId = jobSessionId
        imageGenerationJob = scope.launch {
            try {
                onStatusUpdated(true, UiStrings.get(S.chatimgco_status_preparing), null, null)

                val engineId = selectedEngine ?: state.imageEngine ?: error(UiStrings.get(S.chatimgco_select_engine))
                // Reject obsolete engine ids before a configuration lookup or any scene summary.
                // External providers use the plain-language summary and keep the user's native choice.
                val engine = when {
                    route == null -> error(UiStrings.get(S.chatimgco_engine_not_configured))
                    route.builtIn -> ChatImageEngine.fromProviderId(engineId)
                        ?: error(UiStrings.get(S.chatimgco_select_engine))
                    engineId == "plugin:${route.provider}" -> ChatImageEngine.ComfyUi
                    else -> error(UiStrings.get(S.chatimgco_select_engine))
                }
                val configured = configuredImageEngines()
                check(route == mediaSelection() && engineId in configured) {
                    UiStrings.get(S.chatimgco_engine_unconfigured_detail, if (route.builtIn) engine.label else route.provider)
                }
                if (route.builtIn) ProviderConfigPersistence.saveImageEngine(secretStore, engineId)
                onEngineUpdated(engineId, configured)

                val useNovelAiEngine = engine == ChatImageEngine.NovelAi

                val finalPrompt = if (summarizeScene) {
                    onStatusUpdated(true, UiStrings.get(S.chatimgco_status_summarizing), null, null)
                    summarizeScenePrompt(
                        character = character,
                        session = session,
                        persona = state.selectedPersona,
                        selectedProvider = state.selectedProvider,
                        engine = engine,
                        onDiagnosticRecorded = onDiagnosticRecorded,
                    )
                } else {
                    userPrompt
                }
                var requestPrompt = finalPrompt

                onStatusUpdated(
                    true,
                    if (useNovelAiEngine) UiStrings.get(S.chatimgco_status_novelai_generating) else UiStrings.get(S.chatimgco_status_generating),
                    null,
                    null,
                )

                if (!route.builtIn) {
                    val result = media.generate(
                        session.id, finalPrompt, MEDIA_TYPE_IMAGE, negativePrompt = negativePrompt.trim(), route = route,
                    )
                    currentCoroutineContext().ensureActive()
                    val imageId = UUID.randomUUID().toString().take(8)
                    val record = GeneratedImage(
                        id = imageId,
                        createdAtMillis = System.currentTimeMillis(),
                        attachments = listOf(Attachment(
                            id = "img-$imageId",
                            name = result.relativePath.substringAfterLast('/'),
                            mimeType = if (result.format == "jpg") "image/jpeg" else "image/${result.format}",
                            relativePath = result.relativePath,
                            source = AttachmentSource.Chat,
                        )),
                        prompt = finalPrompt,
                        negativePrompt = negativePrompt.trim(),
                        engine = engineId,
                    )
                    withContext(Dispatchers.IO) { generatedImageStore.append(session.id, listOf(record)) }
                    refreshGeneratedImages(session.id, onImagesLoaded)
                    onStatusUpdated(false, null, null, null)
                    return@launch
                }
                val adapter: ProviderAdapter = providerRegistry.require(engineId)
                var config: ProviderConfig
                val metadata: kotlinx.serialization.json.JsonObject
                if (useNovelAiEngine) {
                    val novelSettings = ProviderConfigPersistence.loadNovelAiImageSettings(secretStore)
                    config = ProviderConfigPersistence.loadProviderConfig(secretStore, ProviderCatalog.NOVELAI_IMAGE)
                    val personaName = state.selectedPersona?.name
                    metadata = buildJsonObject {
                        put("negative_prompt", negativePrompt.trim())
                        put(
                            "novelai_settings",
                            Json.encodeToJsonElement(NovelAiImageSettings.serializer(), novelSettings),
                        )
                        if (!personaName.isNullOrBlank()) put("macro_user", personaName)
                        if (character.name.isNotBlank()) put("macro_char", character.name)
                    }
                } else {
                    // 手动按钮与媒体自动生成共用同一套激活预设（插件「测试生成」语义）：
                    // prompt 走完整风格/美颜管线，upscale 注入，参数取自预设。
                    val mediaSettings = mediaSettingsStore.load()
                    val preset = mediaSettings.activePreset()
                    check(preset != null && preset.workflowJson.isNotBlank()) {
                        UiStrings.get(S.chatimgco_engine_unconfigured_detail, engine.label)
                    }
                    val stylePick = MediaPromptPipeline.pickPromptStyle(preset)
                    if (stylePick.updatedPreset != preset) {
                        mediaSettingsStore.advanceStyle(preset, stylePick.updatedPreset)
                    }
                    requestPrompt = MediaPromptPipeline.buildFinalPrompt(
                        finalPrompt,
                        stylePick.style,
                        mediaSettings.effectiveBeautyPack(),
                    )
                    // Dialog negative first, then the style entry; no preset-level fallback.
                    val negative = negativePrompt.trim().ifBlank { stylePick.style.negative }
                    val workflowJson = if (preset.upscaleModel.isNotBlank()) {
                        ComfyWorkflowSurgery.injectUpscale(preset.workflowJson, preset.upscaleModel)
                    } else {
                        preset.workflowJson
                    }
                    config = ProviderConfigPersistence.loadProviderConfig(secretStore, ProviderCatalog.COMFYUI)
                    config = config.copy(
                        baseUrl = mediaSettings.comfyUrl.trim().ifBlank { config.baseUrl },
                        model = preset.model.ifBlank { config.model },
                        headers = config.headers + app.tellev.core.media.comfyAuthHeaders(preset.comfyAuth),
                    )
                    metadata = buildJsonObject {
                        put("negative_prompt", negative)
                        put(
                            "comfy_settings",
                            Json.encodeToJsonElement(
                                ComfyUiSettings.serializer(),
                                preset.toComfyUiSettings(negative, workflowJson),
                            ),
                        )
                    }
                }

                val imageRequest = GenerateRequest(
                    prompt = PromptBuildResult(
                        messages = listOf(PromptMessage(role = MessageRole.User, content = requestPrompt)),
                        stop = emptyList(),
                        maxTokens = null,
                        providerType = engineId,
                        diagnostics = PromptDiagnostics(activatedWorldEntryIds = emptyList()),
                    ),
                    preset = GenerationPreset(id = "image", name = "Image generation", providerType = engineId),
                    stream = false,
                    metadata = metadata,
                )

                var imageBase64: String? = null
                var failure: TellevError? = null
                media.whileSelected(route, MEDIA_TYPE_IMAGE) {
                    adapter.streamGenerate(config, imageRequest).collect { chunk ->
                        when (chunk) {
                            is GenerateChunk.Delta -> Unit
                            is GenerateChunk.Completed -> imageBase64 = chunk.text
                            is GenerateChunk.Failed -> failure = chunk.error
                        }
                    }
                }

                val error = failure
                if (error != null) {
                    onStatusUpdated(false, null, null, UiStrings.get(S.chatimgco_generate_failed_code, error.message, error.code))
                    return@launch
                }
                val base64 = imageBase64
                if (base64.isNullOrBlank()) {
                    onStatusUpdated(false, null, null, UiStrings.get(S.chatimgco_generate_failed_no_data))
                    return@launch
                }

                val imageFileId = UUID.randomUUID().toString().substring(0, 8)
                val imageFileName = "img-${System.currentTimeMillis()}-$imageFileId.png"
                val relativePath = "user/images/$imageFileName"
                val bytes = withContext(Dispatchers.IO) {
                    java.util.Base64.getDecoder().decode(base64)
                }
                // 会话可能在生成期间被删除并取消了本 job：取消后不再落盘，
                // 避免为已删除会话重建图片与画廊（级联清理会被撤销）。
                currentCoroutineContext().ensureActive()
                withContext(Dispatchers.IO) {
                    val dir = dataStore.layout.userImages.toFile()
                    dir.mkdirs()
                    app.tellev.core.storage.DurableFileOps.write(
                        java.io.File(dir, imageFileName).toPath(),
                        bytes,
                    )
                }

                val record = GeneratedImage(
                    id = imageFileId,
                    createdAtMillis = System.currentTimeMillis(),
                    attachments = listOf(Attachment(
                        id = "img-$imageFileId",
                        name = imageFileName,
                        mimeType = "image/png",
                        relativePath = relativePath,
                        source = AttachmentSource.Chat,
                    )),
                    prompt = requestPrompt,
                    negativePrompt = negativePrompt.trim(),
                    engine = engine.providerId,
                )
                currentCoroutineContext().ensureActive()
                withContext(Dispatchers.IO) { generatedImageStore.append(session.id, listOf(record)) }
                refreshGeneratedImages(session.id, onImagesLoaded)
                onStatusUpdated(false, null, null, null)
            } catch (e: CancellationException) {
                onStatusUpdated(false, null, null, null)
            } catch (e: Exception) {
                onStatusUpdated(false, null, null, UiStrings.get(S.chatimgco_generate_failed, e.message))
            } finally {
                // 令牌匹配才清理，避免抹掉后继 job 的归属。
                if (imageGenToken.get() == jobToken) activeImageSessionId = null
            }
        }
    }

    suspend fun summarizeScenePrompt(
        character: CharacterCard,
        session: ChatSession,
        persona: Persona?,
        selectedProvider: String,
        engine: ChatImageEngine,
        onDiagnosticRecorded: (String) -> Unit,
    ): String {
        val diagnostic = StringBuilder()
        try {
            pluginHub?.permissionStore?.let { grants ->
                grants.requirePermission(RoutedMediaGenerator.CHAT_CALLER, PluginPermission.CHAT_READ)
                grants.requirePermission(RoutedMediaGenerator.CHAT_CALLER, PluginPermission.CHARACTER_READ)
                grants.requirePermission(RoutedMediaGenerator.CHAT_CALLER, PluginPermission.LLM_INVOKE)
            }
            val config = ProviderConfigPersistence.loadProviderConfig(secretStore, selectedProvider)
            diagnostic.appendLine("对话服务商：${config.providerType}；模型：${config.model.orEmpty()}")
            val route = PluginAwareLlmBridge.route(pluginHub, config, RoutedMediaGenerator.CHAT_CALLER)
            val adapter = if (route.usesHub) null else providerRegistry.require(config.providerType).also {
                check(it.supportsChatGeneration) { "当前服务商不支持对话总结" }
            }
            val personaName = persona?.name ?: "User"
            val sceneHistory = ImagePromptTemplates.sceneHistory(session.messages)
            check(sceneHistory.any { it.reasoningParts().body.isNotBlank() }) { "当前会话没有可供总结的剧情正文" }
            var attempt = 0
            var rejectedReason = "模型未返回有效正文"
            val summary = ImagePromptTemplates.summarize(engine, onRejected = { _, reason ->
                rejectedReason = reason
                diagnostic.appendLine("校验结果：$reason")
            }) { instruction ->
                attempt++
                val template = instruction.replace("{{user}}", personaName).replace("{{char}}", character.name)
                val generateRequest = SceneSummaryRequestBuilder.build(
                    character, persona, sceneHistory, config.providerType, template,
                )
                val promptResult = generateRequest.prompt
                diagnostic.appendLine("\n第 $attempt 次请求：独立画面提取，${promptResult.messages.size} 条消息，预计 ${promptResult.diagnostics.estimatedTokenCount} tokens")
                diagnostic.appendLine("回复上限：${promptResult.maxTokens}；停止序列：${generateRequest.preset.stop + promptResult.stop}")
                diagnostic.appendLine("消息角色：${promptResult.messages.joinToString { it.role.name }}")
                val accumulated = StringBuilder()
                var completed: String? = null
                var failed: TellevError? = null
                var finishReason: String? = null
                var reasoningLength = 0
                val chunks = PluginAwareLlmBridge.dispatch(
                    pluginHub, config, generateRequest, session.id, route,
                ) ?: requireNotNull(adapter).streamGenerate(config, generateRequest)
                chunks.collect { chunk ->
                    when (chunk) {
                        is GenerateChunk.Delta -> { accumulated.append(chunk.text); reasoningLength += chunk.reasoning.length }
                        is GenerateChunk.Completed -> {
                            if (chunk.text.isNotBlank()) completed = chunk.text
                            finishReason = chunk.finishReason
                            reasoningLength = maxOf(reasoningLength, chunk.reasoning.length)
                            chunk.providerDiagnostics?.let { diagnostic.appendLine("接口原始响应样本：$it") }
                            chunk.usage?.let { diagnostic.appendLine("接口用量：$it") }
                        }
                        is GenerateChunk.Failed -> failed = chunk.error
                    }
                }
                failed?.let { error("总结接口请求失败（${it.code}）：${it.message}") }
                val raw = completed ?: accumulated.toString()
                diagnostic.appendLine("结束原因：${finishReason ?: "未提供"}；正文长度：${raw.length}；推理长度：$reasoningLength")
                diagnostic.appendLine("模型原始回复：\n${raw.take(12000).ifEmpty { "（空）" }}")
                val parts = MessageReasoning.fromResponse(raw, "")
                check(parts.body.isNotBlank()) {
                    if (reasoningLength > 0 || parts.reasoning.isNotBlank()) "总结模型只返回推理，没有正文（结束原因：$finishReason）"
                    else "总结模型没有返回正文（结束原因：$finishReason）"
                }
                parts.body
            }
            return summary ?: error("场景总结校验失败，已停止生图：$rejectedReason")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagnostic.appendLine("\n失败原因：${e.message}")
            onDiagnosticRecorded(diagnostic.toString())
            throw e
        }
    }
}
