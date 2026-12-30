package app.tellev.feature.wechat.map

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import android.widget.Toast
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.wechat.NearbyChatStore
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WechatGreetingOps
import app.tellev.core.wechat.WechatRoutine
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMapIssue
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.map.WxMapEngineReal
import app.tellev.core.wechat.map.WxMapLayout
import app.tellev.core.wechat.map.WxMapTheme
import app.tellev.feature.wechat.LocalWxPalette
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxBadge
import app.tellev.feature.wechat.WxFixedContextSection
import app.tellev.feature.wechat.WxModuleContextSettingsPage
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.WxDialog
import app.tellev.feature.wechat.WxIcon
import app.tellev.feature.wechat.WxIcMore
import app.tellev.feature.wechat.WxIcNearby
import app.tellev.feature.wechat.WxPrimaryButton
import app.tellev.feature.wechat.WxSlideOver
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.WxTextField
import app.tellev.feature.wechat.WxTopBar
import app.tellev.feature.wechat.greeting.WxGreetingWindow
import app.tellev.feature.wechat.nearby.NEARBY_CAT_ALL
import app.tellev.feature.wechat.nearby.WechatNearbyPage
import app.tellev.feature.wechat.nearby.WxNearbyProfileSheet
import app.tellev.feature.wechat.nearby.WxPersonMomentsPage
import app.tellev.feature.wechat.nearby.nearbyCategoryCounts
import app.tellev.feature.wechat.nearby.wxNearbyTagState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 微信地图页（M3；设计纪要 §15.1 / §15.2 / §13 迷雾）：
 * 顶栏（附近的人入口 + 菜单）→ Canvas 底图与图钉三层 → 底部卡片 → 偶遇弹层 →
 * 校验弹层与「告诉 AI 哪里有问题」→ 改名对话框。
 * [onEncounterOpening] 把偶遇开场交给正文输入框（合并阶段接线；默认空实现保证独立编译）。
 */
@Composable
internal fun WechatMapPage(
    viewModel: WechatViewModel,
    onBack: () -> Unit,
    onEncounterOpening: (String) -> Unit = {},
    onOpenChat: (String) -> Unit = {},
    /** 点联系人「看档案」：交给宿主打开正式联系人资料页（盖在地图层之上）。 */
    onOpenProfile: (String) -> Unit = {},
    /** 敲门窗口 ⋯ 菜单「剧情分支」出口：转交宿主打开分支创建页（陌生人也能开分支）。 */
    onOpenStoryBranch: (String, String) -> Unit = { _, _ -> },
    /** 敲门窗口「剧情分支进行中」横幅「查看」出口：转交宿主打开指定分支窗口。 */
    onOpenBranchWindow: (String) -> Unit = {},
    /** 内嵌附近页「看位置」：关掉内嵌页并由宿主以 focusPersonId/nonce 触发本图聚焦（2026-12-28）。 */
    onFocusPerson: (String) -> Unit = {},
    /** 聊天窗口盖在本页上（本页在它下面还活着）：内嵌附近页的返回键/错误条让给聊天窗口（2026-12-28）。 */
    chatOpen: Boolean = false,
    /** 打开地图后要聚焦的附近档案 id（附近卡片「看位置」跳入）；null = 不聚焦。 */
    focusPersonId: String? = null,
    /**
     * 打开地图后要聚焦的地点名（2026-12-29，聊天位置气泡跳入）：已规划本地地点 → 图钉，
     * 远方区域地点 → 雾团锚点；与 [focusPersonId] 共用 [focusNonce] / [onFocusConsumed]。
     */
    focusPlaceName: String? = null,
    /** [focusPlaceName] 跳入时同播头像光圈的发送者 key（`contact:` / `nearby:`）；null = 只亮图章。 */
    focusPersonKey: String? = null,
    /** [focusPlaceName] 跳入的顶部浮条文案（「发送人 · 地点」）；空 = 只显示地点名。 */
    focusLabel: String? = null,
    /** 聚焦请求的 nonce：同一个人再次跳入也能重新触发飞行。 */
    focusNonce: Int = 0,
    /** 聚焦请求已被消费（2026-12-28）：宿主清掉 focusPersonId，下次进图不再定点到上一次的人。 */
    onFocusConsumed: () -> Unit,
) {
    val data by viewModel.data.collectAsState()
    val sessionInfo by viewModel.sessionInfo.collectAsState()
    val busy by viewModel.mapModule.busy.collectAsState()
    val validationText by viewModel.mapModule.lastValidationText.collectAsState()
    val map = data.map

    var selection by remember { mutableStateOf<WxMapSelection?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var showFeedback by remember { mutableStateOf(false) }
    // 地图上下文注入设置（2026-12-24）：⋯ 菜单进入，编辑 mapContext（附近的人的那份在
    // 「地图与附近的人」设置页）。
    var showContextSettings by remember { mutableStateOf(false) }
    // 聊天窗口盖在本页上时全部返回键让路（2026-12-28 叠层改序：本页会留在聊天窗口下面）。
    BackHandler(enabled = !chatOpen && showContextSettings) { showContextSettings = false }
    var showValidation by remember { mutableStateOf(false) }
    var showRegenConfirm by remember { mutableStateOf(false) }
    var renamingMap by remember { mutableStateOf(false) }
    var renamingPlace by remember { mutableStateOf<WxPlace?>(null) }
    var encounterPlace by remember { mutableStateOf<WxPlace?>(null) }
    var encounterBusy by remember { mutableStateOf(false) }
    var showNearby by remember { mutableStateOf(false) }
    var nearbyProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    var greetingPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    // 统一朋友圈个人页（V6 §4.3：地图入口也补「看朋友圈」）：陌生人读 person.moments；
    // 转正者读主流。承载层与附近页同一套 WxSlideOver + WxPersonMomentsPage。
    var momentsPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var momentsContactId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingRemoveNames by viewModel.mapModule.pendingRemoveNames.collectAsState()
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current

    BackHandler(enabled = !chatOpen && nearbyProfileId != null) { nearbyProfileId = null }
    BackHandler(enabled = !chatOpen && greetingPersonId != null) { greetingPersonId = null }
    BackHandler(enabled = !chatOpen && (momentsPersonId != null || momentsContactId != null)) {
        momentsPersonId = null
        momentsContactId = null
    }
    BackHandler(enabled = !chatOpen && showNearby) { showNearby = false }

    // 在地图上看过档案 / 打开打招呼会话：清该人的「新人」状态，附近列表 / 发现页红点同步熄灭（同一套状态源）。
    // V6 §5.4 + §5.6：档案面板**关掉时**才清该人的刷新变化标记——开着时保留，
    // 「看朋友圈（N 条新帖）」的红点才有东西可显示。
    var lastProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(nearbyProfileId) {
        val openId = nearbyProfileId
        if (openId != null) {
            lastProfileId = openId
            viewModel.nearbyModule.markNearbyPersonSeen(openId)
        } else {
            lastProfileId?.let { viewModel.nearbyModule.markChangeSeen(it) }
            lastProfileId = null
        }
    }
    LaunchedEffect(greetingPersonId) {
        greetingPersonId?.let(viewModel.nearbyModule::markNearbyPersonSeen)
    }
    LaunchedEffect(momentsPersonId, momentsContactId) {
        if (momentsPersonId != null || momentsContactId != null) {
            viewModel.nearbyModule.markMomentsSeen(personId = momentsPersonId, contactId = momentsContactId)
        }
    }

    // 地图上的「发消息」：已是联系人 / 已转正 → 正式私聊；未转正附近的人 → 打招呼临时会话。
    fun messagePerson(person: WxMapPerson) {
        val contactId = person.contactId
        if (contactId != null) {
            viewModel.openSingleChat(contactId) { chatId -> onOpenChat(chatId) }
        } else {
            person.nearbyId?.let { greetingPersonId = it }
        }
        selection = null
    }

    // 地图上的「看档案」：附近的人 → 完整档案面板；正式联系人 → 联系人资料页。
    fun openPersonProfile(person: WxMapPerson) {
        val nearbyId = person.nearbyId
        if (nearbyId != null) nearbyProfileId = nearbyId else person.contactId?.let(onOpenProfile)
    }

    // 点头像（2026-12-28 用户拍板）：有附近档案的人一律直接开完整档案面板（联系人/陌生人同规则），
    // 只有「没有附近档案的普通联系人」才落地图小卡。开面板时清 selection——关掉面板回地图，
    // 不落在小卡上。
    fun openPersonOrCard(person: WxMapPerson) {
        // 点一下头像就算看过：「新人」光环当场熄灭，不必非点进档案（2026-12-25）。
        // 关联了档案的联系人头像（转正 / 世界书匹配）同样算看过（2026-12-28 修）。
        (person.nearbyId ?: person.archivePersonId)?.let(viewModel.nearbyModule::markNearbyPersonSeen)
        val archiveId = person.archivePersonId
        if (archiveId != null) {
            nearbyProfileId = archiveId
            selection = null
        } else {
            selection = WxMapSelection.Person(person)
        }
    }

    val graph = LocalTellevGraph.current
    // 地图上的人：联系人经作息回落（WechatRoutine.effectivePlace）解析；附近的人直读字段。
    val people = remember(data, graph) {
        wxMapResolvePeople(data, graph.dataStore.layout.root.toFile())
    }
    // 底图几何：同图缓存，AI 重生成 / 坐标变化才重算（设计纪要 §14.5）。
    val layout = remember(map) { map?.let { viewModel.mapModule.engine.layout(it) } }
    // 「我」在地图上的地点（myPlace → myHomes → 住宅类地点回落）；画布标记、住客行、「我」卡共用。
    val mePlaceName = remember(map, layout) {
        if (map != null && layout != null) wxMapMePlaceName(map, layout) else ""
    }
    val meDisplayName = data.userInfo.nickname.ifBlank { stringResource(R.string.wx_me_default_nickname) }
    // 附近卡片「看位置」的聚焦目标：未转正对 nearby pin，已转正对联系人 pin；都没有（远方）
    // 飞到 region 的雾团锚点。算成 WxMapFocusTarget 交给画布，画布自己量尺寸后飞。
    val focusTarget = remember(map, layout, people, focusPersonId, focusNonce) {
        val pid = focusPersonId
        if (map == null || layout == null || pid == null) {
            null
        } else {
            val archive = data.nearbyPeople.firstOrNull { it.id == pid }
            val onMap = if (archive?.promotedContactId != null) {
                people.firstOrNull { it.contactId == archive.promotedContactId }
            } else {
                people.firstOrNull { it.nearbyId == pid }
            }
            val pin = onMap?.let { p -> layout.places.firstOrNull { it.placeName == p.placeName } }
            // 顶部浮条文案（2026-12-28）：名字 · 地点（远方雾团用区域名）。
            val who = onMap?.name ?: archive?.name.orEmpty()
            val where = pin?.placeName ?: archive?.region.orEmpty()
            val label = listOf(who, where).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { null }
            when {
                pin != null -> WxMapFocusTarget(
                    key = "$pid#$focusNonce", nx = pin.x, ny = pin.y,
                    personKey = onMap?.key, placeName = pin.placeName, label = label,
                )
                archive?.region?.isNotBlank() == true ->
                    layout.fogAnchors.firstOrNull { it.region == archive.region }?.let { anchor ->
                        WxMapFocusTarget(
                            key = "$pid#$focusNonce", nx = anchor.cx, ny = anchor.cy,
                            personKey = onMap?.key, placeName = null, label = label,
                        )
                    }
                else -> null
            }
        }
    }
    // 聊天位置气泡「点击跳地图」的聚焦目标（2026-12-29）：按地点名找图钉（本地已规划）
    // 或雾团锚点（远方区域地点）；发送者在图上时带上头像 key 同播光圈，浮条 =「发送人 · 地点」。
    val placeFocusTarget = remember(map, layout, focusPlaceName, focusPersonKey, focusLabel, focusNonce) {
        wxMapPlaceFocusTarget(
            map = map, layout = layout, placeName = focusPlaceName, personKey = focusPersonKey,
            labelText = focusLabel, key = "place:${focusPlaceName?.trim().orEmpty()}#$focusNonce",
        )
    }
    // 一次性聚焦（2026-12-28）：这次请求留在本页内存里继续生效（飞行 / 光圈 / 浮条 / 筛选
    // 强留图），同时通知宿主清掉 focusPersonId——否则关掉地图再从任何入口进来，都会被
    // 再次定点到上一次的人。
    var consumedFocus by remember { mutableStateOf<WxMapFocusTarget?>(null) }
    LaunchedEffect(focusTarget, focusPersonId, map, layout) {
        if (focusPersonId == null || map == null || layout == null) return@LaunchedEffect
        // 找不到人也照样消费：否则坏目标会一直粘着，下次进图还带着旧请求。
        focusTarget?.let { consumedFocus = it }
        onFocusConsumed()
    }
    // 地点跳入的同一套消费口径（2026-12-29）：找不到地点也照样消费，坏目标不粘着。
    LaunchedEffect(placeFocusTarget, focusPlaceName, map, layout) {
        if (focusPlaceName == null || map == null || layout == null) return@LaunchedEffect
        placeFocusTarget?.let { consumedFocus = it }
        onFocusConsumed()
    }
    // 本图内嵌附近页 / 打招呼窗口里的位置气泡点击（2026-12-30）：本来就在地图上，
    // 不另开地图——直接收起上层并在本图聚焦该地点（key 用 local 前缀，不撞外部 nonce）。
    var localPlaceFocusNonce by remember { mutableStateOf(0) }
    fun focusLocalPlace(placeName: String, label: String, personKey: String?) {
        localPlaceFocusNonce++
        val name = placeName.trim()
        val target = wxMapPlaceFocusTarget(
            map = map, layout = layout, placeName = name, personKey = personKey,
            labelText = label, key = "place:$name#local#$localPlaceFocusNonce",
        ) ?: return
        consumedFocus = target
    }
    val activeFocus = consumedFocus ?: focusTarget ?: placeFocusTarget
    // 附近的人筛选（2026-12-28）：分类 + 用户标签。选中值只影响地图上的人（图章 / 雾团 / 头像），
    // 没有附近档案的普通联系人恒显示。计数 / 标签从「在地图上有附近档案的人」现算。
    var mapNearbyCategory by rememberSaveable { mutableStateOf(NEARBY_CAT_ALL) }
    var mapNearbyTag by rememberSaveable { mutableStateOf("") }
    val nearbyById = remember(data.nearbyPeople) { data.nearbyPeople.associateBy { it.id } }
    val mapNearbyPeople = remember(people, nearbyById) {
        people.mapNotNull { p -> p.archivePersonId?.let { nearbyById[it] } }.distinctBy { it.id }
    }
    val nearbyFilterCounts = remember(data, mapNearbyPeople) { nearbyCategoryCounts(data, mapNearbyPeople) }
    val nearbyFilterTags = remember(mapNearbyPeople) {
        mapNearbyPeople.flatMap { it.tags }.distinct()
    }
    val filteredPeople = remember(people, data, mapNearbyCategory, mapNearbyTag, activeFocus) {
        wxMapFilterPeople(data, people, mapNearbyCategory, mapNearbyTag, activeFocus?.personKey)
    }
    // 定位浮条（2026-12-28）：跳到地图后顶部显示「名字 · 地点」约 4 秒。
    var focusLabelVisible by remember { mutableStateOf(false) }
    LaunchedEffect(activeFocus?.key) {
        if (activeFocus?.label != null) {
            focusLabelVisible = true
            delay(4000)
            focusLabelVisible = false
        }
    }
    // 导出地图数据用：底图色板按微信当前明暗取，导出的颜色才和屏幕上看到的一致。
    val isDark = LocalWxPalette.current.isDark
    // 联系人私聊有未读 → 琥珀扩散圈（保留现状口径）。
    val unreadKeys = remember(data.chats) {
        data.chats
            .filter { it.type == WX_CHAT_SINGLE && it.nearbyPersonId.isBlank() && it.unread > 0 }
            .mapTo(HashSet()) { wxMapHitKey("contact", it.contactId) }
    }
    // 附近的人有新回复 / 未看敲门 → 心情色原地呼吸描边环（与附近列表同一套状态）。
    val replyKeys = remember(data.chats) {
        NearbyChatStore.views(data)
            .filter { !it.knockSeen || WechatGreetingOps.unreadGreetingCount(data, it.personId) > 0 }
            .mapTo(HashSet()) { wxMapNearbyPersonKey(it.personId) }
    }
    // 未读回复的一句话预览（V8 §4A.1）：头像上方冒漫画气泡，点气泡直接进打招呼会话。
    val replyPreviews = remember(data.chats) {
        wxMapReplyPreviews(NearbyChatStore.views(data)) { WechatGreetingOps.unreadGreetingCount(data, it) }
    }
    // 本批新刷出来、还没看过的人 → 心情色扩散水波（看过档案 / 进过会话即熄，落盘重启仍在）。
    val newKeys = remember(data.nearbyPeople) {
        data.nearbyPeople.filter { it.isNew }.mapTo(HashSet()) { wxMapNearbyPersonKey(it.id) }
    }
    // 心情快照对比：变了的人播光环，所有新心情都写回存档（重启后照样能比）。
    // 附近的人 / 打招呼 / 档案面板盖在地图上时先不对比——否则刷新后的动画在遮挡下播完，
    // 用户回到地图就看不到了；关掉遮罩时再对比一次。
    var animatedMoodKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(data.nearbyPeople, showNearby, greetingPersonId, nearbyProfileId) {
        if (showNearby || greetingPersonId != null || nearbyProfileId != null) return@LaunchedEffect
        val updates = LinkedHashMap<String, String>()
        val animate = HashSet<String>()
        for (p in data.nearbyPeople) {
            val mood = p.mood?.mood?.takeIf { it.isNotBlank() } ?: continue
            if (p.moodSeen == mood) continue
            updates[p.id] = mood
            // 第一次在地图上见到这个人（没有旧值）不播动画，只记快照。
            if (p.moodSeen.isNotBlank()) animate += wxMapNearbyPersonKey(p.id)
        }
        if (updates.isNotEmpty()) viewModel.mapModule.markMoodsSeen(updates)
        if (animate.isNotEmpty()) animatedMoodKeys = animate
    }
    LaunchedEffect(animatedMoodKeys) {
        if (animatedMoodKeys.isNotEmpty()) {
            delay(WX_MAP_MOOD_WAVE_MS + 200L)
            animatedMoodKeys = emptySet()
        }
    }

    // 地点卡的住客行：我（当前所在地 / myHomes 命中）+ 保底作息 home 指向这里的联系人 + 住在这里的陌生人（V4 §2.3④）。
    fun residentsOf(placeName: String): List<String> {
        val m = map ?: return emptyList()
        return buildList {
            if (placeName == mePlaceName || placeName in m.myHomes) add(meDisplayName)
            for (c in data.contacts) {
                if (m.contactDefaults[c.id]?.home == placeName) add(c.displayName())
            }
            for (p in data.nearbyPeople) {
                if (p.promotedContactId != null) continue // 转正者由联系人那条住客行覆盖，不重复列。
                if (p.routine?.home == placeName) add(p.name)
            }
        }
    }
    // 待规划地点：不画在地图上（引擎已滤掉），只在下方列表里展示，点击进地点卡（V2 §4.2）。
    val plannedPlaces = remember(map) { map?.places?.filter { !it.planned && it.region.isBlank() }.orEmpty() }
    // 校验没过就自动弹层（用户关掉后不再自动弹，菜单里可再开）。
    LaunchedEffect(map?.lastValidation) {
        if (map?.lastValidation?.ok == false) showValidation = true
    }

    val scope = rememberCoroutineScope()
    fun runEncounterGeneration(systemPrompt: String, userTurn: String, onResult: (String?) -> Unit) {
        encounterBusy = true
        scope.launch {
            val result = viewModel.comms.runModuleGeneration(systemPrompt, userTurn)
            encounterBusy = false
            if (result.ok) {
                onResult(result.text)
            } else {
                viewModel.reportError(result.error ?: result.text)
                onResult(null)
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        val subtitle = map?.worldName?.takeIf { it.isNotBlank() }
        val onRenameSubtitle: (() -> Unit)? = if (subtitle != null) {
            { renamingMap = true }
        } else {
            null
        }
        WxTopBar(
            title = stringResource(R.string.wx_map_title),
            subtitle = subtitle,
            onSubtitleClick = onRenameSubtitle,
            onBack = onBack,
            // V8 §3.5a：世界名副标题避让右侧「附近的人」按钮，不再撞在一起。
            avoidActions = true,
            actions = {
                // 右上角「附近的人」胶囊：圆角描边 + 小图标；首次 / 完全重新生成地图成功后
                // 持续闪烁引导进附近页（openNearby 清除 nearbyHint）。
                val hintBlink by rememberInfiniteTransition(label = "wx-map-hint").animateFloat(
                    initialValue = 1f,
                    targetValue = 0.35f,
                    animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
                    label = "wx-map-hint-alpha",
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .alpha(if (data.nearbyHint) hintBlink else 1f)
                        .border(1.dp, Wx.brand.copy(alpha = 0.45f), RoundedCornerShape(50))
                        .clickable { showNearby = true }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    WxIcon(WxIcNearby, contentDescription = null, tint = Wx.brand, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(R.string.wx_discover_nearby_entry),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Wx.brand,
                    )
                }
                // 规划新地点（N）：N = 待规划地名数；为 0 置灰（§4.1 / §4.2）。
                // N > 0 时 ⋮ 图标与菜单项都挂红点：正文 / 微信 <location> 声明新增的
                // 生地名在等规划，提醒进来办（2026-12-24）。
                val plannedCount = map?.places?.count { !it.planned && it.region.isBlank() } ?: 0
                Box {
                    WxIcon(
                        WxIcMore,
                        contentDescription = null,
                        tint = Wx.fg1,
                        modifier = Modifier
                            .size(44.dp)
                            .clickable { showMenu = true }
                            .padding(12.dp),
                    )
                    if (plannedCount > 0) {
                        WxBadge(1, dot = true, modifier = Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp))
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_map_menu_feedback)) },
                            enabled = !busy && map != null,
                            onClick = {
                                showMenu = false
                                showFeedback = true
                            },
                        )
                        // 地图上下文注入设置：与附近的人的那份拆开（2026-12-24）。
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_map_menu_context)) },
                            onClick = {
                                showMenu = false
                                showContextSettings = true
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (plannedCount > 0) {
                                        stringResource(R.string.wx_map_menu_plan_count, plannedCount)
                                    } else {
                                        stringResource(R.string.wx_map_menu_plan)
                                    },
                                )
                            },
                            trailingIcon = {
                                if (plannedCount > 0) WxBadge(1, dot = true)
                            },
                            enabled = !busy && map != null && plannedCount > 0,
                            onClick = {
                                showMenu = false
                                viewModel.mapModule.planNewPlaces()
                            },
                        )
                        // 复制地图与人物信息（完整 JSON → 剪贴板：存档数据 + 底图几何 + 人物 + 画法，
                        // 贴给别的 AI 照着重画用）。
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_map_menu_copy)) },
                            enabled = map != null,
                            onClick = {
                                showMenu = false
                                map?.let { m ->
                                    clipboard.setText(
                                        AnnotatedString(
                                            wxMapExportJson(data, m, layout, people, mePlaceName, meDisplayName, isDark),
                                        ),
                                    )
                                    Toast.makeText(
                                        ctx,
                                        ctx.getString(R.string.runlog_copied),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_map_regen)) },
                            enabled = !busy && map != null,
                            onClick = {
                                showMenu = false
                                showRegenConfirm = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_map_rename_map)) },
                            enabled = !busy && map != null,
                            onClick = {
                                showMenu = false
                                renamingMap = true
                            },
                        )
                    }
                }
            },
        )
        if (busy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp), color = Wx.brand)
        }
        Box(Modifier.fillMaxSize()) {
            if (map == null || layout == null) {
                // 空态：还没画过地图 → 说明文案 + 「开始绘制地图」。
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = Wx.brand)
                        Text(
                            stringResource(R.string.wx_map_drawing),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Wx.fg1,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    } else {
                        Text(
                            stringResource(R.string.wx_map_empty_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Wx.fg1,
                        )
                        WxPrimaryButton(
                            text = stringResource(R.string.wx_map_draw),
                            modifier = Modifier
                                .padding(top = 20.dp)
                                .fillMaxWidth(),
                            onClick = { viewModel.mapModule.initializeMap() },
                        )
                    }
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                    WxMapCanvas(
                        map = map,
                        layout = layout,
                        people = filteredPeople,
                        me = data,
                        meCharacterId = sessionInfo?.characterId,
                        mePlaceName = mePlaceName,
                        animatedMoodKeys = animatedMoodKeys,
                        unreadKeys = unreadKeys,
                        newKeys = newKeys,
                        replyKeys = replyKeys,
                        replyPreviews = replyPreviews,
                        focusTarget = activeFocus,
                        nearbyFilterCounts = nearbyFilterCounts,
                        nearbyFilterTags = nearbyFilterTags,
                        nearbyFilterCategory = mapNearbyCategory,
                        nearbyFilterTag = mapNearbyTag,
                        onNearbyFilterChange = { category, tag ->
                            mapNearbyCategory = category
                            mapNearbyTag = tag
                        },
                        onPlaceTap = { selection = WxMapSelection.Place(it) },
                        onFogTap = { region ->
                            map.fogRegions.firstOrNull { it.name == region }?.let {
                                selection = WxMapSelection.Fog(it)
                            }
                        },
                        onPersonTap = { person -> openPersonOrCard(person) },
                        // 点未读回复气泡：直接进打招呼会话，不看档案卡（V8 §0.8）。
                        onReplyTap = { person ->
                            person.nearbyId?.let { greetingPersonId = it }
                            selection = null
                        },
                        onMeTap = {
                            if (mePlaceName.isNotBlank() || map.myFogRegion.isNotBlank()) {
                                selection = WxMapSelection.Me(mePlaceName.ifBlank { map.myFogRegion }, map.myHomes)
                            }
                        },
                        onBlankTap = { selection = null },
                    )
                    // 定位浮条（2026-12-28）：从附近卡片跳过来时顶部短暂显示「名字 · 地点」。
                    if (focusLabelVisible) {
                        activeFocus?.label?.let { label ->
                            Text(
                                label,
                                fontSize = 13.sp,
                                color = Wx.fg0,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 64.dp, start = 16.dp, end = 16.dp)
                                    .background(Wx.bg2.copy(alpha = 0.92f), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                    if (plannedPlaces.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(start = 16.dp, end = 16.dp, bottom = 46.dp),
                        ) {
                            plannedPlaces.forEach { place ->
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(15.dp))
                                        .background(Wx.bg2.copy(alpha = 0.92f))
                                        .clickable { selection = WxMapSelection.Place(place) }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        place.name + " · " + stringResource(R.string.wx_map_planned_tag),
                                        fontSize = 12.sp,
                                        color = Wx.fg1,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 底部卡片：地点 / 雾团 / 个人卡。
    selection?.let { current ->
        val here = when (current) {
            is WxMapSelection.Place -> wxMapPeopleAtPlace(people, current.place.name)
            is WxMapSelection.Fog -> wxMapPeopleInRegion(people, current.region.name)
            is WxMapSelection.Person -> emptyList()
            is WxMapSelection.Me -> emptyList()
        }
        val residents = if (current is WxMapSelection.Place) residentsOf(current.place.name) else emptyList()
        // 个人卡「打招呼 / 回复 / 发消息」按钮的未读口径（2026-12-27，与附近的人同一套）：
        // 未转正 = 打招呼会话未读数；已转正 = 正式私聊未读数；「回复」文案还看有没有聊过 / 对方打过招呼。
        val personCard = (current as? WxMapSelection.Person)?.person
        val personNearby = personCard?.nearbyId?.let { id -> data.nearbyPeople.firstOrNull { it.id == id } }
        val personUnread = when {
            personCard?.contactId != null -> data.chats
                .firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == personCard.contactId }
                ?.unread ?: 0
            personCard?.nearbyId != null -> WechatGreetingOps.unreadGreetingCount(data, personCard.nearbyId)
            else -> 0
        }
        val personHasConversation = personCard?.nearbyId?.let { id ->
            NearbyChatStore.views(data).any { it.personId == id && it.messages.isNotEmpty() }
        } == true
        val personKnockUnseen = personCard?.nearbyId?.let { id ->
            NearbyChatStore.view(data, id)?.knockSeen == false
        } == true
        // 地点卡距离行（V7 §5.8）：离「我」多远 + 步行时间；古代主题用里 / 刻钟。
        val placeDistance = if (current is WxMapSelection.Place && layout != null && map != null) {
            wxMapDistanceBetween(
                layout = layout,
                mePlaceName = mePlaceName,
                placeName = current.place.name,
                scale = map.scale,
            )
        } else {
            null
        }
        WxMapBottomCard(
            selection = current,
            peopleHere = here,
            residents = residents,
            isHome = current is WxMapSelection.Place && map != null && current.place.name in map.myHomes,
            placeDistance = placeDistance,
            ancientTheme = map != null && WxMapTheme.isAncient(map.theme),
            me = data,
            meCharacterId = sessionInfo?.characterId,
            onDismiss = { selection = null },
            onPersonTap = { person -> openPersonOrCard(person) },
            personUnread = personUnread,
            personGreetedMe = personNearby?.greetedMe == true,
            personHasConversation = personHasConversation,
            personKnockUnseen = personKnockUnseen,
            onEncounter = { place ->
                selection = null
                encounterPlace = place
            },
            onRenamePlace = { renamingPlace = it },
            onRemovePlace = {
                selection = null
                viewModel.mapModule.removePlace(it.name)
            },
            onOpenProfile = { openPersonProfile(it) },
            onMessage = { messagePerson(it) },
        )
    }

    // 偶遇流程弹层。
    encounterPlace?.let { place ->
        map?.let { currentMap ->
            WxMapEncounterSheet(
                map = currentMap,
                place = place,
                people = wxMapPeopleAtPlace(people, place.name),
                nowMillis = data.nowMillis,
                busy = encounterBusy,
                onDismiss = { encounterPlace = null },
                onOpening = { onEncounterOpening(it) },
                generate = ::runEncounterGeneration,
            )
        }
    }

    // 校验未通过：列错误 + 重新生成（错误清单当反馈走增量）/ 告诉 AI 哪里有问题（§4.1）。
    if (showValidation && map != null && map.lastValidation?.ok == false) {
        WxMapValidationSheet(
            issues = map.lastValidation.errors,
            moduleText = validationText,
            busy = busy,
            onDismiss = { showValidation = false },
            onRegenerate = {
                val errorsText = map.lastValidation.errors.joinToString("\n") { issue ->
                    val label = when (issue.code) {
                        WxMapEngineReal.CODE_MISSING_COORD -> ctx.getString(R.string.wx_map_issue_missing_coord)
                        WxMapEngineReal.CODE_OUT_OF_BOUNDS -> ctx.getString(R.string.wx_map_issue_out_of_bounds)
                        WxMapEngineReal.CODE_OVERLAP -> ctx.getString(R.string.wx_map_issue_overlap)
                        WxMapEngineReal.CODE_TOO_MANY -> ctx.getString(R.string.wx_map_issue_too_many)
                        else -> issue.message
                    }
                    buildString {
                        if (issue.placeName.isNotBlank()) append(issue.placeName).append("：")
                        append(label)
                    }
                }
                viewModel.mapModule.feedbackIncremental(errorsText)
            },
            onFeedback = { text -> viewModel.mapModule.feedbackIncremental(text) },
        )
    }

    // 「告诉 AI 哪里有问题」对话框（菜单入口）：走增量（§4.1）。
    if (showFeedback) {
        WxMapFeedbackDialog(
            busy = busy,
            onDismiss = { showFeedback = false },
            onSubmit = { text ->
                showFeedback = false
                viewModel.mapModule.feedbackIncremental(text)
            },
        )
    }

    // 地图上下文注入设置页：编辑 mapContext（附近的人的 nearbyContext / refreshContext 在
    // 附近的人页 ⋯ 菜单；正文层数跟剧情上下文走，这里不再有独立层数）。骨架共用
    // WxModuleContextSettingsPage（2026-12-25 抽并，与附近页两页同款）。
    if (showContextSettings) {
        val mapSettings by viewModel.settings.collectAsState()
        WxModuleContextSettingsPage(
            titleRes = R.string.wx_map_ctx_title,
            hintRes = R.string.wx_map_ctx_hint,
            ctx = mapSettings.mapContext,
            onContext = { next ->
                // 读 viewModel.settings.value 再改：连点不丢改动（capture 的 mapSettings 会过期）。
                viewModel.saveSettings(viewModel.settings.value.copy(mapContext = next))
            },
            // 固定必带节（2026-12-26，参照剧情分支口径）：任务输入 / 出图协议 / 来源控制点。
            fixedSections = mapFixedSections(),
            onDismiss = { showContextSettings = false },
        )
    }

    // 重新生成地图确认层（§4.1）：全量替换，未互动的附近的人会一并换掉。
    if (showRegenConfirm) {
        WxDialog(
            onDismiss = { showRegenConfirm = false },
            title = stringResource(R.string.wx_map_regen),
            text = stringResource(R.string.wx_map_regen_confirm_text),
            confirmText = stringResource(R.string.wx_map_regen_confirm_ok),
            onConfirm = {
                showRegenConfirm = false
                viewModel.mapModule.regenerateFull()
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }

    // 删地点确认层：有人住 / 常去的地点要先确认（§4.4 规则 3）。
    pendingRemoveNames?.let { names ->
        WxDialog(
            onDismiss = { viewModel.mapModule.cancelRemove() },
            title = stringResource(R.string.wx_map_menu_remove),
            text = stringResource(R.string.wx_map_remove_confirm_text, names.joinToString("、")),
            confirmText = stringResource(R.string.wx_map_remove_confirm_ok),
            onConfirm = { viewModel.mapModule.confirmRemove() },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }

    // 改名：地图名 / 地点名（manualName，AI 重生成不覆盖）。
    if (renamingMap) {
        WxMapRenameDialog(
            title = stringResource(R.string.wx_map_rename_map),
            initial = map?.worldName.orEmpty(),
            onDismiss = { renamingMap = false },
            onConfirm = {
                viewModel.mapModule.renameMap(it)
                renamingMap = false
            },
        )
    }
    renamingPlace?.let { place ->
        WxMapRenameDialog(
            title = stringResource(R.string.wx_map_rename),
            initial = place.displayName,
            onDismiss = { renamingPlace = null },
            onConfirm = {
                viewModel.mapModule.renamePlace(place.name, it)
                renamingPlace = null
            },
        )
    }

    // 附近的人：全屏推入层盖在地图上（模块层内自推，不碰 WechatScreen）。
    // 2026-12-28 接线补齐：以前只接了 4 个回调，从这里进来的附近页卡片地址点不动、
    // 好友资料 / 敲门窗口的剧情分支入口全无反应；「看位置」也不该再开一层地图——
    // 我们就在地图里，正确行为是收起本层 + 本图聚焦（onFocusPerson）。
    WxSlideOver(visible = showNearby) {
        WechatNearbyPage(
            viewModel,
            onBack = { showNearby = false },
            chatOpen = chatOpen,
            onStoryInput = onEncounterOpening,
            onOpenChat = onOpenChat,
            onOpenStoryBranch = onOpenStoryBranch,
            onOpenBranchWindow = onOpenBranchWindow,
            onOpenContactProfile = onOpenProfile,
            onOpenLocation = { personId ->
                showNearby = false
                onFocusPerson(personId)
            },
            // 已经在地图里：「去地图」就是收起本层。
            onOpenMap = { showNearby = false },
            // 内嵌附近页的临时会话里点位置（2026-12-30）：已在地图上，收掉本层并在本图聚焦。
            onOpenLocationInMap = { placeName, label, personKey ->
                showNearby = false
                greetingPersonId = null
                focusLocalPlace(placeName, label, personKey)
            },
            onOpenChatMap = { showNearby = false },
        )
    }

    // 附近的人的打招呼临时会话：地图个人卡「发消息」直接进来。
    WxSlideOver(visible = greetingPersonId != null) {
        val personId = greetingPersonId
        if (personId != null) {
            WxGreetingWindow(
                viewModel, personId,
                onBack = { greetingPersonId = null },
                onOpenStoryBranch = onOpenStoryBranch,
                onOpenBranchWindow = onOpenBranchWindow,
                // 已在地图上：收掉会话并本图聚焦地点；「去地图」只需收掉会话（地图就在下面）。
                onOpenLocationInMap = { placeName, label, personKey ->
                    greetingPersonId = null
                    focusLocalPlace(placeName, label, personKey)
                },
                onOpenChatMap = { greetingPersonId = null },
            )
        }
    }

    // 附近的人的完整档案面板（地图个人卡「看档案」）。
    nearbyProfileId?.let { personId ->
        val person = data.nearbyPeople.firstOrNull { it.id == personId }
        if (person != null) {
            // V4 §2.3：作息回落只影响 UI 呈现（提示词组装直读存档值）。
            val effective = WechatRoutine.effectiveNearby(data, person, data.nowMillis)
            // 显示兜底（2026-12-28）：档案没地点时，已关联联系人回落 contactDefaults 作息。
            val shownPlace = WechatRoutine.displayNearbyPlaceName(data, person, data.nowMillis)
            WxNearbyProfileSheet(
                person = person,
                placeName = map?.places?.firstOrNull { it.name == shownPlace }?.displayName.orEmpty(),
                statusText = effective?.second,
                tags = wxNearbyTagState(data, person),
                knockReason = NearbyChatStore.view(data, person.id)?.knockReason.orEmpty(),
                knockFallback = NearbyChatStore.view(data, person.id)?.knockFallback == true,
                newPosts = person.changeMark?.newPosts ?: 0,
                onRemoveKeep = { viewModel.nearbyModule.dismissKeepTag(person.id) },
                onDismiss = { nearbyProfileId = null },
                onGreet = {
                    nearbyProfileId = null
                    greetingPersonId = person.id
                },
                onOpenChat = if (person.promotedContactId != null) {
                    {
                        nearbyProfileId = null
                        person.promotedContactId?.let { contactId ->
                            viewModel.openSingleChat(contactId) { chatId -> onOpenChat(chatId) }
                        }
                    }
                } else {
                    null
                },
                // 「看朋友圈」（V6 §4.3：地图入口与附近页同一分支）：转正者读主流；
                // 陌生人且有帖读 TA 的 moments。
                onOpenMoments = when {
                    person.promotedContactId != null -> {
                        {
                            nearbyProfileId = null
                            momentsContactId = person.promotedContactId
                        }
                    }
                    person.moments.isNotEmpty() -> {
                        {
                            nearbyProfileId = null
                            momentsPersonId = person.id
                        }
                    }
                    else -> null
                },
            )
        } else {
            LaunchedEffect(personId) { nearbyProfileId = null }
        }
    }

    // TA 的朋友圈（V6 §4.3：地图入口的统一朋友圈个人页，与附近页同一套承载层）。
    WxSlideOver(
        visible = momentsPersonId != null || momentsContactId != null,
        swipeBack = {
            momentsPersonId = null
            momentsContactId = null
        },
    ) {
        val shownPersonId = momentsPersonId
        val shownContactId = momentsContactId
        if (shownPersonId != null || shownContactId != null) {
            WxPersonMomentsPage(
                viewModel = viewModel,
                data = data,
                personId = shownPersonId,
                contactId = shownContactId,
                onBack = {
                    momentsPersonId = null
                    momentsContactId = null
                },
            )
        }
    }
}

/** 校验弹层：错误清单 + 重新生成（空串 = 按错误清单重试）+ 文本反馈入口。 */
@Composable
private fun WxMapValidationSheet(
    issues: List<WxMapIssue>,
    moduleText: String?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onRegenerate: () -> Unit,
    onFeedback: (String) -> Unit,
) {
    var showInput by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Wx.fg0.copy(alpha = 0.24f))
                .clickable(onClick = onDismiss),
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .background(Wx.bg2)
                .navigationBarsPadding()
                .padding(16.dp),
        ) {
            Text(
                stringResource(R.string.wx_map_errors_title),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = Wx.fg0,
            )
            if (!moduleText.isNullOrBlank()) {
                Text(
                    moduleText,
                    fontSize = 12.sp,
                    color = Wx.fg2,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .heightIn(max = 160.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                issues.forEach { issue ->
                    Text(
                        issue.message.ifBlank { issue.code },
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = Wx.fg1,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
            }
            Text(
                stringResource(R.string.wx_map_errors_hint),
                fontSize = 12.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (showInput) {
                WxTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = stringResource(R.string.wx_map_feedback_hint),
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                )
                WxPrimaryButton(
                    text = stringResource(R.string.wx_map_feedback_submit),
                    enabled = text.isNotBlank() && !busy,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .fillMaxWidth(),
                    onClick = { onFeedback(text) },
                )
            } else {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    WxPrimaryButton(
                        text = stringResource(R.string.wx_map_regen),
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        onClick = onRegenerate,
                    )
                    Spacer(Modifier.size(8.dp))
                    WxPrimaryButton(
                        text = stringResource(R.string.wx_map_menu_feedback),
                        tonal = true,
                        modifier = Modifier.weight(1f),
                        onClick = { showInput = true },
                    )
                }
            }
            WxTextButton(text = stringResource(R.string.wx_close), onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** 「告诉 AI 哪里有问题」对话框。 */
@Composable
private fun WxMapFeedbackDialog(busy: Boolean, onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_map_menu_feedback),
        content = {
            WxTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = stringResource(R.string.wx_map_feedback_hint),
                minLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
            )
        },
        confirmText = stringResource(R.string.wx_map_feedback_submit),
        onConfirm = { onSubmit(text) },
        confirmEnabled = text.isNotBlank() && !busy,
        dismissText = stringResource(R.string.wx_cancel),
    )
}

/** 改名对话框（地图名 / 地点名共用）。 */
@Composable
private fun WxMapRenameDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember(initial) { mutableStateOf(initial) }
    WxDialog(
        onDismiss = onDismiss,
        title = title,
        content = {
            WxTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = stringResource(R.string.wx_map_rename_hint),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
            )
        },
        confirmText = stringResource(R.string.wx_save),
        onConfirm = { if (text.isNotBlank()) onConfirm(text.trim()) },
        confirmEnabled = text.isNotBlank(),
        dismissText = stringResource(R.string.wx_cancel),
    )
}

/**
 * 位置气泡跳到地图的聚焦目标（2026-12-29，2026-12-30 提成独立函数给外部跳入与本图内跳入共用）：
 * 按地点名找本地已规划图钉或远方区域雾团锚点；找不到（未规划 / 不在词典 / 雾团不存在）返回 null。
 * [key] 区分同地点的多次跳入——key 变了画布才重新飞一次并重播光圈。
 */
private fun wxMapPlaceFocusTarget(
    map: WxMapData?,
    layout: WxMapLayout?,
    placeName: String?,
    personKey: String?,
    labelText: String?,
    key: String,
): WxMapFocusTarget? {
    val name = placeName?.trim().orEmpty()
    if (map == null || layout == null || name.isEmpty()) return null
    val place = map.places.firstOrNull { it.name.trim() == name } ?: return null
    val label = labelText?.takeIf { it.isNotBlank() } ?: name
    return when {
        // 远方区域的地点没有图钉：飞到那片雾团的锚点（placeName 置空，不亮图章）。
        place.region.isNotBlank() ->
            layout.fogAnchors.firstOrNull { it.region == place.region }?.let { anchor ->
                WxMapFocusTarget(
                    key = key, nx = anchor.cx, ny = anchor.cy,
                    personKey = personKey, placeName = null, label = label,
                )
            }
        else -> layout.places.firstOrNull { it.placeName == place.name }?.let { pin ->
            WxMapFocusTarget(
                key = key, nx = pin.x, ny = pin.y,
                personKey = personKey, placeName = pin.placeName, label = label,
            )
        }
    }
}

/**
 * 地图上下文页的固定必带节（2026-12-26，参照剧情分支的上下文面板口径）：初始化 / 全量 /
 * 增量三种请求各自的本地输入、写死在提示词里的出图协议，以及世界书 / 正文真正的控制点。
 * 这些都没有开关，只列出来让用户知道请求里恒有什么、去哪里管。
 */
private fun mapFixedSections(): List<WxFixedContextSection> = listOf(
    WxFixedContextSection(
        "mapInputs",
        R.string.wx_map_ctx_fixed_inputs,
        R.string.wx_map_ctx_fixed_inputs_desc,
    ),
    WxFixedContextSection(
        "mapProtocol",
        R.string.wx_map_ctx_fixed_protocol,
        R.string.wx_map_ctx_fixed_protocol_desc,
    ),
    WxFixedContextSection(
        "mapSources",
        R.string.wx_map_ctx_fixed_sources,
        R.string.wx_map_ctx_fixed_sources_desc,
    ),
)
