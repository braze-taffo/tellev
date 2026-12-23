package app.tellev.feature.wechat.map

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMapIssue
import app.tellev.core.wechat.WxPlace
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.WxDialog
import app.tellev.feature.wechat.WxIcon
import app.tellev.feature.wechat.WxIcMore
import app.tellev.feature.wechat.WxPrimaryButton
import app.tellev.feature.wechat.WxSlideOver
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.WxTextField
import app.tellev.feature.wechat.WxTopBar
import app.tellev.feature.wechat.greeting.WxGreetingWindow
import app.tellev.feature.wechat.nearby.WechatNearbyPage
import app.tellev.feature.wechat.nearby.WxNearbyProfileSheet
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
) {
    val data by viewModel.data.collectAsState()
    val busy by viewModel.mapModule.busy.collectAsState()
    val validationText by viewModel.mapModule.lastValidationText.collectAsState()
    val map = data.map

    var selection by remember { mutableStateOf<WxMapSelection?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var showFeedback by remember { mutableStateOf(false) }
    var showValidation by remember { mutableStateOf(false) }
    var renamingMap by remember { mutableStateOf(false) }
    var renamingPlace by remember { mutableStateOf<WxPlace?>(null) }
    var encounterPlace by remember { mutableStateOf<WxPlace?>(null) }
    var encounterBusy by remember { mutableStateOf(false) }
    var showNearby by remember { mutableStateOf(false) }
    var nearbyProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    var greetingPersonId by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(enabled = nearbyProfileId != null) { nearbyProfileId = null }
    BackHandler(enabled = greetingPersonId != null) { greetingPersonId = null }
    BackHandler(enabled = showNearby) { showNearby = false }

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

    val graph = LocalTellevGraph.current
    // 地图上的人：联系人经作息回落（WechatRoutine.effectivePlace）解析；附近的人直读字段。
    val people = remember(data, graph) {
        wxMapResolvePeople(data, graph.dataStore.layout.root.toFile())
    }
    // 底图几何：同图缓存，AI 重生成 / 坐标变化才重算（设计纪要 §14.5）。
    val layout = remember(map) { map?.let { viewModel.mapModule.engine.layout(it) } }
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
            actions = {
                WxTextButton(text = stringResource(R.string.wx_discover_nearby_entry), onClick = { showNearby = true })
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
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_map_regen)) },
                            enabled = !busy && map != null,
                            onClick = {
                                showMenu = false
                                viewModel.mapModule.regenerateWithFeedback("")
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_map_menu_feedback)) },
                            enabled = !busy && map != null,
                            onClick = {
                                showMenu = false
                                showFeedback = true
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
                WxMapCanvas(
                    map = map,
                    layout = layout,
                    people = people,
                    onPlaceTap = { selection = WxMapSelection.Place(it) },
                    onFogTap = { region ->
                        map.fogRegions.firstOrNull { it.name == region }?.let {
                            selection = WxMapSelection.Fog(it)
                        }
                    },
                    onPersonTap = { selection = WxMapSelection.Person(it) },
                    onBlankTap = { selection = null },
                )
            }
        }
    }

    // 底部卡片：地点 / 雾团 / 个人卡。
    selection?.let { current ->
        val here = when (current) {
            is WxMapSelection.Place -> wxMapPeopleAtPlace(people, current.place.id)
            is WxMapSelection.Fog -> wxMapPeopleInRegion(people, current.region.name)
            is WxMapSelection.Person -> emptyList()
        }
        WxMapBottomCard(
            selection = current,
            peopleHere = here,
            onDismiss = { selection = null },
            onPersonTap = { selection = WxMapSelection.Person(it) },
            onEncounter = { place ->
                selection = null
                encounterPlace = place
            },
            onRenamePlace = { renamingPlace = it },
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
                people = wxMapPeopleAtPlace(people, place.id),
                nowMillis = data.nowMillis,
                busy = encounterBusy,
                onDismiss = { encounterPlace = null },
                onOpening = { onEncounterOpening(it) },
                generate = ::runEncounterGeneration,
            )
        }
    }

    // 校验未通过：列错误 + 重新生成 / 告诉 AI 哪里有问题。
    if (showValidation && map != null && map.lastValidation?.ok == false) {
        WxMapValidationSheet(
            issues = map.lastValidation.errors,
            moduleText = validationText,
            busy = busy,
            onDismiss = { showValidation = false },
            onRegenerate = { viewModel.mapModule.regenerateWithFeedback("") },
            onFeedback = { text -> viewModel.mapModule.regenerateWithFeedback(text) },
        )
    }

    // 「告诉 AI 哪里有问题」对话框（菜单入口）。
    if (showFeedback) {
        WxMapFeedbackDialog(
            busy = busy,
            onDismiss = { showFeedback = false },
            onSubmit = { text ->
                showFeedback = false
                viewModel.mapModule.regenerateWithFeedback(text)
            },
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
                viewModel.mapModule.renamePlace(place.id, it)
                renamingPlace = null
            },
        )
    }

    // 附近的人：全屏推入层盖在地图上（模块层内自推，不碰 WechatScreen）。
    WxSlideOver(visible = showNearby) {
        WechatNearbyPage(
            viewModel,
            onBack = { showNearby = false },
            onStoryInput = onEncounterOpening,
            onOpenChat = onOpenChat,
        )
    }

    // 附近的人的打招呼临时会话：地图个人卡「发消息」直接进来。
    WxSlideOver(visible = greetingPersonId != null) {
        val personId = greetingPersonId
        if (personId != null) {
            WxGreetingWindow(viewModel, personId, onBack = { greetingPersonId = null })
        }
    }

    // 附近的人的完整档案面板（地图个人卡「看档案」）。
    nearbyProfileId?.let { personId ->
        val person = data.nearbyPeople.firstOrNull { it.id == personId }
        if (person != null) {
            WxNearbyProfileSheet(
                person = person,
                placeName = map?.places?.firstOrNull { it.id == person.placeId }?.displayName.orEmpty(),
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
            )
        } else {
            LaunchedEffect(personId) { nearbyProfileId = null }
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
