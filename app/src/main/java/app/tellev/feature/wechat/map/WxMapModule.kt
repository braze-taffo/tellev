package app.tellev.feature.wechat.map

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.wechat.WxModuleContext
import app.tellev.core.wechat.WxModuleGeneration
import app.tellev.core.wechat.WxModuleTask
import app.tellev.core.wechat.WxModulePrompt
import app.tellev.core.wechat.WxModuleTaskKinds
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMapValidation
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.moduleTaskMaterials
import app.tellev.core.wechat.map.WxMapEngine
import app.tellev.core.wechat.map.WxMapEngineReal
import app.tellev.core.wechat.map.WxMapGenerator
import app.tellev.core.wechat.map.WechatMapOps
import app.tellev.feature.wechat.WxModuleHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 地图模块状态与动作宿主（M1 实现体；V2 docs/WECHAT_NEARBY_V2_DESIGN.md §4）。
 * 负责：初始化（mapInit）、全量替换（mapFull，§4.3：先生成成功再删）、增量（mapInc，§4.4：
 * 「告诉 AI 哪里有问题」/ 校验错误清单 / 规划新地点都走它）、删地点（级联置空引用）、
 * 改名（级联）。AI 调用一律走 [WxModuleHost.comms] 的 `runModuleTask`（跟随强力破限开关）。
 * 地图 id = sessionId（底图随机种子来源，同会话同图稳定）。
 */
internal class WxMapModule(private val host: WxModuleHost) {

    /** 地图引擎（UI 经此取用，不自己 new）。 */
    internal val engine: WxMapEngine = WxMapEngineReal()

    /** 初始化中 / 全量 / 增量生成中的 busy 态（驱动地图页 loading 与按钮禁用）。 */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    /** 最近一次校验结果透传（UI 弹「重新生成」层用；存档里也有一份 lastValidation）。 */
    private val _lastValidationText = MutableStateFlow<String?>(null)
    val lastValidationText: StateFlow<String?> = _lastValidationText

    /** 待确认的删除：涉及这些地点名的合并结果等用户确认后再落盘（§4.4 规则 3）。 */
    private val _pendingRemoveNames = MutableStateFlow<List<String>?>(null)
    val pendingRemoveNames: StateFlow<List<String>?> = _pendingRemoveNames

    /** 与 [_pendingRemoveNames] 配对的增量结果（确认后带 allowRemove=true 重跑合并）。 */
    private var pendingInc: WxMapGenerator.WxMapIncResult? = null

    // ------------------------------------------------------------------
    // 初始化（mapInit）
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
                val context = collectContext(WxModuleTaskKinds.MAP_INIT, sessionId, snapshot)
                val input = WxMapGenerator.WxMapInitInput(
                    context = context,
                    existingFogRegions = fogRegionsOf(snapshot),
                )
                val result = runTask(
                    sessionId = sessionId,
                    snapshot = snapshot,
                    context = context,
                    kind = WxModuleTaskKinds.MAP_INIT,
                    prompt = WxMapGenerator.buildInitPrompt(input),
                    userTurn = "请生成地图 JSON。",
                    validate = { text ->
                        WxMapGenerator.parseInitReply(text, sessionId, 0L)?.places?.isEmpty() == false
                    },
                )
                val parsed = if (result.ok) {
                    WxMapGenerator.parseInitReply(result.text, sessionId, snapshot.nowMillis)
                } else {
                    null
                }
                if (parsed == null || parsed.places.isEmpty()) {
                    // 无 provider / 解析失败 / AI 失败 → 报错 + 保底模板（兜底只作保底）。
                    host.reportError(
                        UiStrings.get(
                            S.wx_map_init_failed,
                            result.error ?: UiStrings.get(S.wx_map_init_invalid),
                        ),
                    )
                    saveFallbackMap(sessionId, snapshot.nowMillis)
                    return@launch
                }
                saveMap(parsed)
                // 首次生成成功：只做地图右上角胶囊闪烁引导（进附近页清除）。
                // 发现页灯不再在这里点：底部/行灯由内容现算（2026-12-28 单源化）。
                host.updatePhone { it.copy(nearbyHint = true) }
            } finally {
                _busy.value = false
            }
        }
    }

    // ------------------------------------------------------------------
    // 全量替换（mapFull，§4.3）
    // ------------------------------------------------------------------

    /**
     * 重新生成地图（⋯ 菜单确认后）：上下文重出整图；先生成成功（validate 过、解析出非空
     * places）才 [WechatMapOps.applyFullMapReplace] 落盘——未互动的附近的人一并删掉
     * （连打招呼记录），失败一个不动。成功提示 wx_map_full_done。
     */
    fun regenerateFull() {
        if (_busy.value) return
        val sessionId = host.sessionId.value
        val snapshot = host.data.value
        val current = snapshot.map
        if (current == null) {
            initializeMap()
            return
        }
        if (sessionId == null) return
        _busy.value = true
        host.scope.launch {
            try {
                val context = collectContext(WxModuleTaskKinds.MAP_FULL, sessionId, snapshot)
                val input = WxMapGenerator.WxMapInitInput(
                    context = context,
                    existingPlaces = current.places,
                    existingFogRegions = fogRegionsOf(snapshot),
                )
                val result = runTask(
                    sessionId = sessionId,
                    snapshot = snapshot,
                    context = context,
                    kind = WxModuleTaskKinds.MAP_FULL,
                    prompt = WxMapGenerator.buildFullPrompt(input),
                    userTurn = "请生成地图 JSON。",
                    validate = { text ->
                        WxMapGenerator.parseInitReply(text, sessionId, 0L)?.places?.isEmpty() == false
                    },
                )
                val parsed = if (result.ok) {
                    WxMapGenerator.parseInitReply(result.text, current.id, snapshot.nowMillis)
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
                // 先生成成功再删：合并（删未互动的人）+ 落盘一步完成。
                val merged = WechatMapOps.applyFullMapReplace(current, parsed, host.data.value)
                saveMap(merged.map!!, merged)
                // 完全重新生成成功：同样只做右上角胶囊闪烁引导（发现页灯由内容现算）。
                host.updatePhone { it.copy(nearbyHint = true) }
                host.reportError(UiStrings.get(S.wx_map_full_done))
            } finally {
                _busy.value = false
            }
        }
    }

    // ------------------------------------------------------------------
    // 增量（mapInc，§4.4）
    // ------------------------------------------------------------------

    /**
     * 增量修改：「告诉 AI 哪里有问题」、校验弹层的错误清单、规划新地点都走这里。
     * [userText] 为空 → 用默认指令（[WxMapGenerator.DEFAULT_INC_FEEDBACK]，规划待规划地名 +
     * 结构检查）；非空本身即「用户说了话」，AI 给出的 newName（改名）被接受并级联。
     */
    fun feedbackIncremental(userText: String) {
        if (_busy.value) return
        val snapshot = host.data.value
        val current = snapshot.map
        if (current == null) {
            initializeMap()
            return
        }
        val sessionId = host.sessionId.value
        if (sessionId == null) return
        _busy.value = true
        host.scope.launch {
            try {
                val effective = userText.trim().ifBlank { WxMapGenerator.DEFAULT_INC_FEEDBACK }
                val context = collectContext(WxModuleTaskKinds.MAP_INC, sessionId, snapshot)
                val result = runTask(
                    sessionId = sessionId,
                    snapshot = snapshot,
                    context = context,
                    kind = WxModuleTaskKinds.MAP_INC,
                    prompt = WxMapGenerator.buildIncrementalPrompt(
                        context = context,
                        placesTable = WxMapGenerator.placeTableRows(current),
                        userFeedback = effective,
                    ),
                    userTurn = "请输出增量修改 JSON。",
                    validate = { text -> WxMapGenerator.parseIncrementReply(text) != null },
                )
                val parsed = if (result.ok) WxMapGenerator.parseIncrementReply(result.text) else null
                if (parsed == null) {
                    host.reportError(
                        UiStrings.get(
                            S.wx_map_regen_failed,
                            result.error ?: UiStrings.get(S.wx_map_feedback_invalid),
                        ),
                    )
                    return@launch
                }
                applyInc(parsed, allowRename = userText.isNotBlank())
            } finally {
                _busy.value = false
            }
        }
    }

    /** 「规划新地点（N）」：把所有待规划地名一次补齐——就是空反馈的默认增量指令（§4.2）。 */
    fun planNewPlaces() {
        feedbackIncremental("")
    }

    /** 删地点：有人住 / 常去 → 先弹确认（[pendingRemoveNames]）；没人引用直接删 + 引用置空。 */
    fun removePlace(placeName: String) {
        if (_busy.value) return
        val snapshot = host.data.value
        val current = snapshot.map ?: return
        val result = WxMapGenerator.WxMapIncResult(remove = listOf(placeName))
        val outcome = WechatMapOps.applyIncrementalChanges(current, snapshot, result, allowRemove = false)
        if (outcome.blockedRemovals.isNotEmpty()) {
            pendingInc = result
            _pendingRemoveNames.value = outcome.blockedRemovals
            return
        }
        outcome.data?.let { merged ->
            host.scope.launch { saveMap(merged.map!!, merged) }
        }
    }

    /** 确认删除：带 allowRemove=true 重跑合并（纯本地，不再调 AI）。 */
    fun confirmRemove() {
        val inc = pendingInc ?: run {
            _pendingRemoveNames.value = null
            return
        }
        pendingInc = null
        _pendingRemoveNames.value = null
        val snapshot = host.data.value
        val current = snapshot.map ?: return
        val outcome = WechatMapOps.applyIncrementalChanges(current, snapshot, inc, allowRemove = true)
        outcome.data?.let { merged ->
            host.scope.launch {
                saveMap(merged.map!!, merged)
                host.reportError(UiStrings.get(S.wx_map_inc_done, outcome.note.ifBlank { "…" }))
            }
        }
    }

    /** 取消删除确认。 */
    fun cancelRemove() {
        pendingInc = null
        _pendingRemoveNames.value = null
    }

    /** 合并 + 落盘；被引用的删除拦下来转确认弹层。 */
    private suspend fun applyInc(parsed: WxMapGenerator.WxMapIncResult, allowRename: Boolean) {
        val current = host.data.value.map ?: return
        val outcome = WechatMapOps.applyIncrementalChanges(
            current, host.data.value, parsed, allowRemove = false, allowRename = allowRename,
        )
        if (outcome.blockedRemovals.isNotEmpty()) {
            pendingInc = parsed
            _pendingRemoveNames.value = outcome.blockedRemovals
            return
        }
        outcome.data?.let {
            saveMap(it.map!!, it)
            host.reportError(UiStrings.get(S.wx_map_inc_done, outcome.note.ifBlank { "…" }))
        }
    }

    // ------------------------------------------------------------------
    // 改名（编辑模型只留改名，其余问题走增量）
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

    /** 改地点名：名称即 ID，改的是 [WxPlace.name]，同一次落盘里全部引用级联换名（V2 §3.3）。 */
    fun renamePlace(placeName: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        host.scope.launch {
            host.updatePhone { data ->
                WechatMapOps.renamePlaceCascade(data, placeName, trimmed) ?: data
            }
        }
    }

    // ------------------------------------------------------------------
    // 地图上的「已看到」快照
    // ------------------------------------------------------------------

    /**
     * 地图上看到的心情写回 [app.tellev.core.wechat.WxNearbyPerson.moodSeen]：下一次对比的旧值。
     * 一批一次落盘；空表直接跳过（避免无意义写盘）。
     */
    fun markMoodsSeen(seen: Map<String, String>) {
        if (seen.isEmpty()) return
        host.scope.launch {
            host.updatePhone { data ->
                data.copy(
                    nearbyPeople = data.nearbyPeople.map { p ->
                        seen[p.id]?.let { mood -> p.copy(moodSeen = mood) } ?: p
                    },
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /** 落盘一张图（[saveMap]）：校验结果落档并透传给 UI。 */
    private suspend fun saveMap(map: WxMapData, replaceData: WechatData? = null) {
        val validation = engine.validate(map)
        val next = map.copy(lastValidation = validation)
        val saved = host.updatePhone { latest ->
            if (replaceData != null) {
                // 全量替换 / 增量合并的整份数据（含删人 / 引用置空）以合并结果为准，校验与时间戳补最新。
                replaceData.copy(map = next.copy(updatedAtMillis = latest.nowMillis))
            } else {
                latest.copy(map = next.copy(updatedAtMillis = latest.nowMillis))
            }
        }
        if (saved) publishValidation(next, validation)
    }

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
                val place = map.places.firstOrNull { it.name == issue.placeName }?.displayName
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

    /** 采集模块材料：走 `collectModuleContext`（§2.4 总开关 × §2.5 各调用取交集），失败回落空材料。 */
    private suspend fun collectContext(kind: String, sessionId: String, snapshot: WechatData): WxModuleContext {
        return runCatching {
            host.comms.collectModuleContext(sessionId, snapshot, moduleTaskMaterials(kind), kind)
        }.getOrElse {
            WxModuleContext(me = snapshot.userInfo.nickname.ifBlank { "User" })
        }
    }

    private suspend fun runTask(
        sessionId: String,
        snapshot: WechatData,
        context: WxModuleContext,
        kind: String,
        prompt: WxModulePrompt,
        userTurn: String,
        validate: (String) -> Boolean,
    ): WxModuleGeneration = host.comms.runModuleTask(
        sessionId,
        snapshot,
        WxModuleTask(kind = kind, prompt = prompt, userTurn = userTurn, context = context, validate = validate),
    )

    private fun fogRegionsOf(snapshot: WechatData): List<String> = buildList {
        addAll(snapshot.map?.fogRegions?.map { it.name }.orEmpty())
        addAll(snapshot.nearbyPeople.map { it.region }.filter { it.isNotBlank() })
    }.distinct()
}
