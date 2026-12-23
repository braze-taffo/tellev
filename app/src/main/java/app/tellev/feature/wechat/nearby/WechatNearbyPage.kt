package app.tellev.feature.wechat.nearby

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxActionSheet
import app.tellev.feature.wechat.WxActionSheetItem
import app.tellev.feature.wechat.WxCell
import app.tellev.feature.wechat.WxCellsGroup
import app.tellev.feature.wechat.WxDialog
import app.tellev.feature.wechat.WxSlideOver
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.WxTextField
import app.tellev.feature.wechat.WxTopBar
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.feed.WxLocalFeedTab
import app.tellev.feature.wechat.greeting.WxGreetingWindow

/**
 * 附近的人页（M4；设计纪要 §15.4 / §16）：
 * 顶栏「换一批」；头部 = 当前位置 / 微信时段 / 人数统计；两段 tab（附近的人 | 附近动态）；
 * 「给你打过招呼」置顶区；圆角档案卡列表 + 点卡片看完整档案；创建入口与重新扫描世界书。
 * 打招呼推 WxGreetingWindow；档案面板 WxNearbyProfileSheet；转正后「发消息」进正式私聊。
 */
@Composable
internal fun WechatNearbyPage(
    viewModel: WechatViewModel,
    onBack: () -> Unit,
    /** 「去现场」等开场文本出口：转交宿主关微信层、切正文并预填输入框（M7 接线）。 */
    onStoryInput: (String) -> Unit = {},
    /** 动态卡「发消息」/ 活动群入口：交给宿主关掉本层并打开聊天窗口。 */
    onOpenChat: (String) -> Unit = {},
) {
    val module = viewModel.nearbyModule
    val data by viewModel.data.collectAsState()
    val busy by module.busy.collectAsState()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var greetingPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var profilePersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var createDialog by rememberSaveable { mutableStateOf(false) }
    var menuPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletePersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var renamePersonId by rememberSaveable { mutableStateOf<String?>(null) }

    // 层叠返回：档案面板在上、打招呼层在下；内层先关。
    BackHandler(enabled = profilePersonId != null) { profilePersonId = null }
    BackHandler(enabled = greetingPersonId != null) { greetingPersonId = null }

    // 进页：生成首批（池空时）/ 懒刷新过期者心情，并把发现页的红点清掉。
    LaunchedEffect(Unit) {
        module.openNearby()
        module.markNearbySeen()
    }

    val localPeople = data.nearbyPeople.filter { it.region.isBlank() }
    val greetedMePeople = localPeople.filter { it.greetedMe && !it.greetedByMe }
    val restPeople = localPeople.filterNot { it.greetedMe && !it.greetedByMe }
    val segment = WechatTimeFormat.nearbySegmentKey(data.nowMillis)
    val map = data.map

    fun openChatFor(person: WxNearbyPerson) {
        val contactId = person.promotedContactId ?: return
        viewModel.openSingleChat(contactId) { chatId -> onOpenChat(chatId) }
    }

    Box(Modifier.fillMaxSize().background(Wx.bg0)) {
        Column(Modifier.fillMaxSize()) {
            WxTopBar(
                title = stringResource(R.string.wx_nearby_title),
                onBack = onBack,
                actions = {
                    WxTextButton(text = stringResource(R.string.wx_nearby_refresh_batch), onClick = module::refreshBatch)
                },
            )
            if (busy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = Wx.brand,
                    trackColor = Wx.bg1,
                )
            }
            NearbyHeroHeader(data = data, segmentKey = segment, people = localPeople)
            NearbyTabs(selected = tab, onSelect = { tab = it })
            if (tab == 1) {
                WxLocalFeedTab(viewModel, onEncounterOpening = onStoryInput, onOpenChat = onOpenChat)
            } else if (localPeople.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.wx_nearby_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Wx.fg1,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "hint") {
                        Text(
                            stringResource(R.string.wx_nearby_profile_hint),
                            fontSize = 11.sp,
                            color = Wx.fg2,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                    if (greetedMePeople.isNotEmpty()) {
                        item(key = "greeted-header") { WxNearbyGreetedHeader(greetedMePeople.size) }
                        items(greetedMePeople, key = { "greeted-" + it.id }) { person ->
                            PersonRow(
                                person = person,
                                map = map,
                                onOpenProfile = { profilePersonId = person.id },
                                greetingPersonId = { greetingPersonId = it },
                                onOpenChat = { openChatFor(person) },
                                menuPersonId = { menuPersonId = it },
                            )
                        }
                    }
                    items(restPeople, key = { it.id }) { person ->
                        PersonRow(
                            person = person,
                            map = map,
                            onOpenProfile = { profilePersonId = person.id },
                            greetingPersonId = { greetingPersonId = it },
                            onOpenChat = { openChatFor(person) },
                            menuPersonId = { menuPersonId = it },
                        )
                    }
                    item(key = "entries") {
                        Spacer(Modifier.height(4.dp))
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(Wx.bg2, RoundedCornerShape(14.dp))
                                .padding(vertical = 4.dp),
                        ) {
                            WxCellsGroup {
                                WxCell(
                                    title = stringResource(R.string.wx_nearby_create_entry),
                                    onClick = { createDialog = true },
                                    showDivider = true,
                                )
                                WxCell(
                                    title = stringResource(R.string.wx_nearby_rescan),
                                    onClick = module::rescanWorldBooks,
                                    showDivider = false,
                                )
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
        }
    }

    // 打招呼临时会话（M5 的窗口；层内再推一层 SlideOver，不碰 WechatScreen）。
    WxSlideOver(visible = greetingPersonId != null) {
        val personId = greetingPersonId
        if (personId != null) {
            WxGreetingWindow(viewModel, personId, onBack = { greetingPersonId = null })
        }
    }

    // 完整档案面板（盖在附近页 / 打招呼层之上）。
    profilePersonId?.let { personId ->
        val person = data.nearbyPeople.firstOrNull { it.id == personId }
        if (person != null) {
            WxNearbyProfileSheet(
                person = person,
                placeName = map?.places?.firstOrNull { it.id == person.placeId }?.displayName.orEmpty(),
                onDismiss = { profilePersonId = null },
                onGreet = {
                    profilePersonId = null
                    greetingPersonId = person.id
                },
                onOpenChat = if (person.promotedContactId != null) {
                    {
                        profilePersonId = null
                        openChatFor(person)
                    }
                } else {
                    null
                },
            )
        } else {
            LaunchedEffect(personId) { profilePersonId = null }
        }
    }

    if (menuPersonId != null) {
        WxActionSheet(
            onDismiss = { menuPersonId = null },
            items = listOf(
                WxActionSheetItem(label = stringResource(R.string.wx_nearby_menu_view)),
                WxActionSheetItem(label = stringResource(R.string.wx_nearby_menu_rename)),
                WxActionSheetItem(label = stringResource(R.string.wx_nearby_menu_delete)),
            ),
            cancelText = stringResource(R.string.wx_nearby_cancel),
            onSelectItem = { index ->
                val id = menuPersonId
                menuPersonId = null
                if (id != null) {
                    when (index) {
                        0 -> profilePersonId = id
                        1 -> renamePersonId = id
                        2 -> deletePersonId = id
                    }
                }
            },
        )
    }

    if (deletePersonId != null) {
        val person = data.nearbyPeople.firstOrNull { it.id == deletePersonId }
        WxDialog(
            onDismiss = { deletePersonId = null },
            title = stringResource(R.string.wx_nearby_delete_title),
            text = person?.let { stringResource(R.string.wx_nearby_delete_text, it.name) },
            confirmText = stringResource(R.string.wx_nearby_delete_confirm),
            destructive = true,
            dismissText = stringResource(R.string.wx_nearby_cancel),
            onConfirm = {
                deletePersonId?.let(module::deleteNearbyPerson)
                deletePersonId = null
            },
        )
    }

    if (renamePersonId != null) {
        val person = data.nearbyPeople.firstOrNull { it.id == renamePersonId }
        var name by rememberSaveable(renamePersonId) { mutableStateOf(person?.name.orEmpty()) }
        WxDialog(
            onDismiss = { renamePersonId = null },
            title = stringResource(R.string.wx_nearby_rename_title),
            content = {
                WxTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = stringResource(R.string.wx_nearby_rename_hint),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmText = stringResource(R.string.wx_nearby_confirm),
            dismissText = stringResource(R.string.wx_nearby_cancel),
            confirmEnabled = name.isNotBlank() && name != person?.name,
            onConfirm = {
                val id = renamePersonId
                val trimmed = name.trim()
                if (id != null && trimmed.isNotEmpty()) module.renameNearbyPerson(id, trimmed)
                renamePersonId = null
            },
        )
    }

    if (createDialog) {
        NearbyCreateDialog(
            onDismiss = { createDialog = false },
            onCreate = { prompt, count ->
                module.createNearby(prompt, count)
                createDialog = false
            },
        )
    }
}

/** 卡片回调胶水：地点名解析 + 回调上抛。 */
@Composable
private fun PersonRow(
    person: WxNearbyPerson,
    map: app.tellev.core.wechat.WxMapData?,
    onOpenProfile: () -> Unit,
    greetingPersonId: (String) -> Unit,
    onOpenChat: () -> Unit,
    menuPersonId: (String) -> Unit,
) {
    WxNearbyPersonCard(
        person = person,
        placeName = map?.places?.firstOrNull { it.id == person.placeId }?.displayName.orEmpty(),
        greetedMe = person.greetedMe,
        onOpenProfile = onOpenProfile,
        onGreet = { greetingPersonId(person.id) },
        onMenu = { menuPersonId(person.id) },
        onOpenChat = onOpenChat,
    )
}

/** 头部：当前位置（我的地点名 / 雾团区域名 / 世界名）+ 微信时段 + 人数 / 性别统计。 */
@Composable
private fun NearbyHeroHeader(
    data: app.tellev.core.wechat.WechatData,
    segmentKey: String,
    people: List<WxNearbyPerson>,
) {
    val map = data.map
    val place = map?.places?.firstOrNull { it.id == map.myPlaceId }
    val where = place?.displayName
        ?: map?.myFogRegion?.takeIf { it.isNotBlank() }
        ?: map?.worldName?.takeIf { it.isNotBlank() }
    val part = nearbyPartLabel(segmentKey)
    val female = people.count { it.gender == "女" }
    val male = people.count { it.gender == "男" }
    val brand = Wx.brand
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .background(
                Brush.linearGradient(
                    listOf(brand.copy(alpha = 0.18f), brand.copy(alpha = 0.05f)),
                ),
                RoundedCornerShape(16.dp),
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.wx_nearby_title),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = Wx.fg0,
            )
            if (part.isNotBlank()) {
                Text(
                    " · $part",
                    fontSize = 13.sp,
                    color = Wx.fg1,
                )
            }
            Spacer(Modifier.weight(1f))
            if (where != null) {
                Text(
                    where,
                    fontSize = 12.sp,
                    color = Wx.fg1,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (female + male > 0) {
                stringResource(R.string.wx_nearby_stats, people.size, female, male)
            } else {
                stringResource(R.string.wx_nearby_stats_plain, people.size)
            },
            fontSize = 13.sp,
            color = Wx.fg1,
        )
    }
}

/** 两段 tab：分段药丸式切换（附近的人 | 附近动态）。 */
@Composable
private fun NearbyTabs(selected: Int, onSelect: (Int) -> Unit) {
    val labels = listOf(
        stringResource(R.string.wx_nearby_tab_people),
        stringResource(R.string.wx_nearby_tab_feed),
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .background(Wx.bg1, RoundedCornerShape(12.dp))
            .padding(4.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val active = index == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .background(
                        if (active) Wx.bg2 else Wx.bg1,
                        RoundedCornerShape(9.dp),
                    )
                    .clickable { onSelect(index) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    fontSize = 14.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) Wx.brand else Wx.fg2,
                )
            }
        }
    }
    Spacer(Modifier.height(2.dp))
}

/** 「＋ 想让附近有谁？」弹层：提示词 + 人数（1~5）→ createNearby（第 3 类，创建即持久）。 */
@Composable
private fun NearbyCreateDialog(onDismiss: () -> Unit, onCreate: (String, Int) -> Unit) {
    var prompt by rememberSaveable { mutableStateOf("") }
    var count by rememberSaveable { mutableIntStateOf(2) }
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_nearby_create_entry),
        content = {
            Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                WxTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    placeholder = stringResource(R.string.wx_nearby_create_hint),
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.wx_nearby_create_count),
                        fontSize = 15.sp,
                        color = Wx.fg1,
                    )
                    Spacer(Modifier.width(16.dp))
                    WxTextButton(text = "−", onClick = { if (count > 1) count -= 1 })
                    Text("$count", fontSize = 17.sp, color = Wx.fg0, modifier = Modifier.padding(horizontal = 8.dp))
                    WxTextButton(text = "＋", onClick = { if (count < NEARBY_CREATE_MAX) count += 1 })
                }
            }
        },
        confirmText = stringResource(R.string.wx_nearby_create_confirm),
        dismissText = stringResource(R.string.wx_nearby_cancel),
        confirmEnabled = prompt.isNotBlank(),
        onConfirm = { onCreate(prompt.trim(), count) },
    )
}

/** 用户一次最多创建的附近人数（表单 1~5；与 core 常量一致）。 */
private const val NEARBY_CREATE_MAX = 5