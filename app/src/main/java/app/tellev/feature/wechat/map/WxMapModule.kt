package app.tellev.feature.wechat.map

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMapValidation
import app.tellev.core.wechat.map.WxMapEngine
import app.tellev.core.wechat.map.WxMapEngineReal
import app.tellev.core.wechat.map.WxMapGenerator
import app.tellev.feature.wechat.WxModuleHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 地图模块状态与动作宿主（M1 实现体；设计纪要 §1 / §14 / §17.2）。
 * 负责：首次初始化（AI）、反馈重生成的 prompt 与解析、坐标校验调度、改名（编辑模型只留改名）。
 * 引擎只经 [WxMapEngine] 接口调用（M3 不感知实现）；AI 调用一律走 [WxModuleHost.comms] 的
 * `runModuleGeneration`。地图 id = sessionId（底图随机种子来源，同会话同图稳定）。
 */
internal class WxMapModule(private val host: WxModuleHost) {

    /** 地图引擎（UI 经此取用，不自己 new）。 */
    internal val engine: WxMapEngine = WxMapEngineReal()

    /** 初始化中 / 重生成中的 busy 态（驱动地图页 loading 与按钮禁用）。 */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    /** 最近一次校验结果透传（UI 弹「重新生成」层用；存档里也有一份 lastValidation）。 */
    private val _lastValidationText = MutableStateFlow<String?>(null)
    val lastValidationText: StateFlow<String?> = _lastValidationText

    // ------------------------------------------------------------------
    // 初始化
    // ------------------------------------------------------------------

    /** 首次初始化：data.map == null 时调一次 AI 生成世界 / 地点词典并落档；失败回落保底模板。 */
    fun initializeMap() {
        if (_busy.value) return
        val sessionId = host.sessionId.value
        val snapshot = host.data.value
        if (snapshot.map != null) return
        if (sessionId == null || !snapshot.timeSynced) {
            host.reportError(UiStrings.get(S.wx_map_need_story_time))
            return
        }
        _busy.value = true
        host.scope.launch {
            try {
                val input = collectInitInput(sessionId, snapshot)
                val result = host.comms.runModuleGeneration(
                    WxMapGenerator.SYSTEM_PROMPT,
                    WxMapGenerator.buildInitPrompt(input),
                )
                val parsed = if (result.ok) {
                    WxMapGenerator.parseInitReply(result.text, sessionId, snapshot.nowMillis)
                } else {
                    null
                }
                if (parsed == null || parsed.places.isEmpty()) {
                    // 无 provider / 解析失败 / AI 失败 → 报错 + 保底模板（§14.2：兜底只作保底）。
                    host.reportError(
                        UiStrings.get(
                            S.wx_map_init_failed,
                            result.error ?: UiStrings.get(S.wx_map_init_invalid),
                        ),
                    )
                    saveFallbackMap(sessionId, snapshot.nowMillis)
                    return@launch
                }
                val validation = engine.validate(parsed)
                val saved = host.updatePhone {
                    it.copy(map = parsed.copy(id = sessionId, lastValidation = validation))
                }
                if (saved) publishValidation(parsed, validation)
            } finally {
                _busy.value = false
            }
        }
    }

    // ------------------------------------------------------------------
    // 反馈重生成
    // ------------------------------------------------------------------

    /**
     * 反馈重生成（空串 = 按当前校验错误清单重试 / 无错误时重算 AI 产出布局）。
     * 重新生成时重新采集共享上下文（角色卡 + 会话世界书 + 正文），避免只拿旧地图 JSON 盲改；
     * 用户改过的 manualName 保留。
     */
    fun regenerateWithFeedback(userText: String) {
        if (_busy.value) return
        val snapshot = host.data.value
        val current = snapshot.map
        if (current == null) {
            initializeMap()
            return
        }
        val sessionId = host.sessionId.value
        _busy.value = true
        host.scope.launch {
            try {
                val shared = sessionId?.let {
                    runCatching { host.comms.sharedContext(it, snapshot) }.getOrNull()
                }
                val validation = current.lastValidation ?: engine.validate(current)
                val errorsText = validation.errors.joinToString("\n") { issue ->
                    val place = current.places.firstOrNull { it.id == issue.placeId }?.displayName
                    val codeLabel = when (issue.code) {
                        WxMapEngineReal.CODE_MISSING_COORD -> UiStrings.get(S.wx_map_issue_missing_coord)
                        WxMapEngineReal.CODE_OUT_OF_BOUNDS -> UiStrings.get(S.wx_map_issue_out_of_bounds)
                        WxMapEngineReal.CODE_OVERLAP -> UiStrings.get(S.wx_map_issue_overlap)
                        WxMapEngineReal.CODE_TOO_MANY -> UiStrings.get(S.wx_map_issue_too_many)
                        else -> issue.message
                    }
                    buildString {
                        if (!place.isNullOrBlank()) append(place).append("：")
                        append(codeLabel)
                    }
                }
                val effective = userText.trim().ifBlank {
                    if (errorsText.isNotBlank()) {
                        "上一次生成没通过校验，请修正下面这些问题后重新输出完整地图：\n$errorsText"
                    } else {
                        "请基于世界观材料重新规划这张地图的坐标、道路、片区与环境布局，让结构更合理；" +
                            "检查并清理旧地图：去掉走廊、房间等建筑内部空间；同一栋公寓 / 小区里的多位住户合并为一个公寓地点" +
                            "（如「XX公寓」），相关 contactDefaults.home 指向同一个公寓地点，不要把邻居各建成「XX家」；" +
                            "材料里明确写到的地方和已有地点名保持一致，本地地点少于 8 个时按世界观合理扩展片区与日常场所；" +
                            "用户改过的名字保留。"
                    }
                }
                val result = host.comms.runModuleGeneration(
                    WxMapGenerator.SYSTEM_PROMPT,
                    WxMapGenerator.buildFeedbackPrompt(
                        currentMapJson = WxMapGenerator.mapToJson(current),
                        userText = effective,
                        characterBackground = shared?.characterContext.orEmpty(),
                        worldBookText = shared?.worldText.orEmpty(),
                        storyContext = shared?.storyContext.orEmpty(),
                    ),
                )
                val parsed = if (result.ok) {
                    WxMapGenerator.parseFeedbackReply(result.text, current, snapshot.nowMillis)
                } else {
                    null
                }
                if (parsed == null || parsed.places.isEmpty()) {
                    host.reportError(
                        UiStrings.get(
                            S.wx_map_regen_failed,
                            result.error ?: UiStrings.get(S.wx_map_feedback_invalid),
                        ),
                    )
                    return@launch
                }
                val nextValidation = engine.validate(parsed)
                val saved = host.updatePhone { it.copy(map = parsed.copy(lastValidation = nextValidation)) }
                if (saved) publishValidation(parsed, nextValidation)
            } finally {
                _busy.value = false
            }
        }
    }

    // ------------------------------------------------------------------
    // 改名（编辑模型只留改名，其余问题走 regenerateWithFeedback）
    // ------------------------------------------------------------------

    /** 改地图名（写 worldName；地图没有单独的 manualName 字段）。 */
    fun renameMap(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        host.scope.launch {
            host.updatePhone { data ->
                data.map?.let { map -> data.copy(map = map.copy(worldName = trimmed)) } ?: data
            }
        }
    }

    /** 改地点名：写 [WxPlace.manualName]，AI 重生成不覆盖。 */
    fun renamePlace(placeId: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        host.scope.launch {
            host.updatePhone { data ->
                val map = data.map ?: return@updatePhone data
                data.copy(
                    map = map.copy(
                        places = map.places.map { place ->
                            if (place.id == placeId) place.copy(manualName = trimmed) else place
                        },
                    ),
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private suspend fun saveFallbackMap(sessionId: String, nowMillis: Long) {
        val fallback = WxMapGenerator.fallbackMap(sessionId, nowMillis)
        host.updatePhone { it.copy(map = fallback) }
    }

    /** 校验结果落 _lastValidationText（UI 弹层）；不 ok 时横幅提示可再点重新生成。 */
    private fun publishValidation(map: WxMapData, validation: WxMapValidation) {
        _lastValidationText.value = if (validation.ok) {
            null
        } else {
            validation.errors.joinToString("\n") { issue ->
                val place = map.places.firstOrNull { it.id == issue.placeId }?.displayName
                val label = when (issue.code) {
                    WxMapEngineReal.CODE_MISSING_COORD -> UiStrings.get(S.wx_map_issue_missing_coord)
                    WxMapEngineReal.CODE_OUT_OF_BOUNDS -> UiStrings.get(S.wx_map_issue_out_of_bounds)
                    WxMapEngineReal.CODE_OVERLAP -> UiStrings.get(S.wx_map_issue_overlap)
                    WxMapEngineReal.CODE_TOO_MANY -> UiStrings.get(S.wx_map_issue_too_many)
                    else -> issue.message
                }
                buildString {
                    append("・")
                    if (!place.isNullOrBlank()) append(place).append("：")
                    append(label)
                }
            }
        }
        if (!validation.ok) {
            host.reportError(UiStrings.get(S.wx_map_validation_failed, validation.errors.size))
        }
    }

    /** 采集初始化输入：全部走聊天同源的共享上下文（会话世界书设置 / 宏展开 / 正文过滤），只额外补联系人、定位与身份。 */
    private suspend fun collectInitInput(sessionId: String, snapshot: WechatData): WxMapGenerator.WxMapInitInput {
        val shared = runCatching { host.comms.sharedContext(sessionId, snapshot) }
            .getOrElse { app.tellev.core.wechat.WxSharedContext(userName = snapshot.userInfo.nickname.ifBlank { "User" }) }
        return WxMapGenerator.WxMapInitInput(
            characterBackground = shared.characterContext,
            worldBookText = shared.worldText,
            storyContext = shared.storyContext,
            contacts = snapshot.contacts.take(MAX_CONTACTS).map { contact ->
                buildString {
                    append(contact.id).append("｜").append(contact.displayName())
                    if (contact.relation.isNotBlank()) append("｜关系：").append(shared.expand(contact.relation).take(80))
                    if (contact.persona.isNotBlank()) append("｜").append(shared.expand(contact.persona).take(160))
                }
            },
            momentLocations = snapshot.moments.mapNotNull { it.location?.takeIf { loc -> loc.isNotBlank() } }
                .distinct()
                .take(MAX_MOMENT_LOCATIONS),
            userInfo = buildString {
                append(snapshot.userInfo.nickname)
                if (snapshot.userInfo.description.isNotBlank()) {
                    append("：").append(shared.expand(snapshot.userInfo.description).take(160))
                }
            },
            existingFogRegions = buildList {
                addAll(snapshot.map?.fogRegions?.map { it.name }.orEmpty())
                addAll(snapshot.nearbyPeople.map { it.region }.filter { it.isNotBlank() })
            }.distinct(),
        )
    }

    private companion object {
        const val MAX_CONTACTS = 20
        const val MAX_MOMENT_LOCATIONS = 20
    }
}
