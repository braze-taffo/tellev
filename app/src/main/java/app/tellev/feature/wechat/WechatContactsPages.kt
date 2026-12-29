package app.tellev.feature.wechat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.tellev.R
import app.tellev.core.wechat.WX_CHAT_GROUP
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatGreetingOps
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WechatRelationshipOps
import app.tellev.core.wechat.overall
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Contacts tab: search bar, two feature entries, then group and contact sections in
 * white cell groups with hairline dividers. The header "+" menu offers the same flows.
 * 微信的行交互：点整行进聊天，点头像进资料（联系人进资料页，群聊弹群信息），长按在行上方
 * 弹深色小菜单（联系人「设置朋友资料」，群聊「删除」）。
 */
@Composable
internal fun WechatContactsPage(
    viewModel: WechatViewModel,
    data: WechatData,
    onOpen: (String) -> Unit,
    onOpenOverview: () -> Unit = {},
    onOpenRelationship: (String) -> Unit = {},
    /** 进联系人资料页：点头像 / 长按「设置朋友资料」/ 顶栏「＋」的新建联系人。 */
    onOpenProfile: (String) -> Unit = {},
) {
    var editGroup by remember { mutableStateOf<WxChat?>(null) }
    var deleteGroup by remember { mutableStateOf<WxChat?>(null) }
    var groupDialog by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val floorCount by viewModel.storyFloorCount.collectAsState()

    val groups = data.chats.filter { it.type == WX_CHAT_GROUP }
    val contacts = data.contacts
        .filter { query.isBlank() || it.displayName().contains(query.trim(), ignoreCase = true) }

    LazyColumn(Modifier.fillMaxSize().background(Wx.bg0)) {
        item(key = "search") {
            WxSearchBar(query, { query = it }, placeholder = stringResource(R.string.wx_search))
        }
        item(key = "entries") {
            WxCellsGroup {
                WxCell(
                    title = stringResource(R.string.wx_menu_add_contact),
                    onClick = { onOpenProfile(newContactId()) },
                    leading = { WxIconChip(WxIcAddFriends, Wx.orange) },
                    showDivider = true,
                )
                WxCell(
                    title = stringResource(R.string.wx_menu_new_group),
                    onClick = { groupDialog = true },
                    leading = { WxIconChip(WxIcGroup, Wx.green) },
                    showDivider = true,
                )
                WxCell(
                    title = stringResource(R.string.wx_rel_overview_entry),
                    onClick = onOpenOverview,
                    leading = { WxIconChip(WxIcLikeFilled, Wx.heart) },
                    showDivider = false,
                )
            }
        }
        if (groups.isNotEmpty()) {
            item(key = "groups-title") { WxSectionTitle(stringResource(R.string.wx_section_groups)) }
            item(key = "groups") {
                WxCellsGroup {
                    groups.forEachIndexed { index, chat ->
                        val deleteLabel = stringResource(R.string.wx_delete)
                        ContactListRow(
                            title = chat.groupName.ifBlank { stringResource(R.string.wx_chat_unnamed) },
                            desc = null,
                            avatar = { WxAvatarBox(data = data, chat = chat, size = 40.dp) },
                            trailing = null,
                            onClick = { onOpen(chat.id) },
                            onAvatarClick = { editGroup = chat },
                            longPress = listOf(ContactRowAction(deleteLabel, dangerous = true) { deleteGroup = chat }),
                            showDivider = index != groups.lastIndex,
                        )
                    }
                }
            }
        }
        item(key = "contacts-title") { WxSectionTitle(stringResource(R.string.wx_section_contacts)) }
        if (contacts.isEmpty()) {
            item(key = "contacts-empty") { EmptyHint(stringResource(R.string.wx_empty_contacts)) }
        } else {
            item(key = "contacts") {
                WxCellsGroup {
                    contacts.forEachIndexed { index, contact ->
                        val rel = data.relationships[contact.id]
                        val chat = data.chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == contact.id }
                        val stale = rel != null &&
                            WechatRelationshipOps.isStale(rel, chat?.messages?.size ?: 0, floorCount)
                        val setProfile = stringResource(R.string.wx_contact_set_profile)
                        ContactListRow(
                            title = contact.displayName(),
desc = WechatGreetingOps.contactRelationText(data, contact).ifBlank { null },
                            avatar = { WxContactAvatar(data = data, contactId = contact.id, size = 40.dp) },
                            trailing = when {
                                contact.blocked -> {
                                    {
                                        Text(
                                            stringResource(R.string.wx_contact_blocked),
                                            fontSize = 11.sp,
                                            color = Wx.red,
                                        )
                                    }
                                }
                                rel != null -> {
                                    {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            WxIcon(WxIcLikeFilled, tint = Wx.heart, modifier = Modifier.size(12.dp))
                                            Spacer(Modifier.width(3.dp))
                                            Text(
                                                "${rel.overall}%",
                                                fontSize = 13.sp,
                                                color = if (stale) Wx.orange else Wx.fg1,
                                            )
                                        }
                                    }
                                }
                                else -> null
                            },
                            // 点行进聊天（没有私聊窗口就建一个，微信的流程）；点头像 / 长按进资料页。
                            onClick = { viewModel.openSingleChat(contact.id) { onOpen(it) } },
                            onAvatarClick = { onOpenProfile(contact.id) },
                            longPress = listOf(ContactRowAction(setProfile) { onOpenProfile(contact.id) }),
                            showDivider = index != contacts.lastIndex,
                        )
                    }
                }
            }
        }
    }

    editGroup?.let { chat ->
        GroupEditDialog(
            initial = chat,
            data = data,
            onDismiss = { editGroup = null },
            onSave = { viewModel.saveGroup(it); editGroup = null },
            onDelete = {
                editGroup = null
                deleteGroup = chat
            },
        )
    }
    // 群聊长按「删除」/ 群信息的删除钮：二次确认（删的是整段聊天记录）。
    deleteGroup?.let { chat ->
        WxDialog(
            onDismiss = { deleteGroup = null },
            text = stringResource(
                R.string.wx_delete_chat_confirm,
                chat.groupName.ifBlank { stringResource(R.string.wx_chat_unnamed) },
            ),
            confirmText = stringResource(R.string.wx_delete),
            onConfirm = {
                deleteGroup = null
                viewModel.deleteChat(chat.id)
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }
    if (groupDialog) {
        NewGroupDialog(
            data = data,
            onDismiss = { groupDialog = false },
            onCreate = { name, members ->
                viewModel.createGroup(name, members)
                groupDialog = false
            },
        )
    }
}

/** 通讯录行长按菜单里的一项。 */
private data class ContactRowAction(val text: String, val dangerous: Boolean = false, val onClick: () -> Unit)

/**
 * 通讯录的一行（联系人 / 群聊通用）：40dp 头像 + 名字 + 说明 + 行尾附加；头像自己吃掉点击
 * （进资料），整行点击进聊天，长按在该行上方弹深色小菜单（[WxBubbleMenu]）。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ContactListRow(
    title: String,
    desc: String?,
    avatar: @Composable () -> Unit,
    trailing: (@Composable () -> Unit)?,
    onClick: () -> Unit,
    onAvatarClick: () -> Unit,
    longPress: List<ContactRowAction> = emptyList(),
    showDivider: Boolean = true,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var rowBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    // 长按菜单贴着手指：pointerInput 记下按下点的横坐标（不消费事件，不影响点击/滚动）。
    var pressX by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    // 按压态：整行灰底（正版的按压反馈），不用 ripple 叠加。
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { rowBounds = it.boundsInRoot() }
            .heightIn(min = WxDim.CELL_MIN_HEIGHT.dp)
            .background(if (pressed) Wx.active else Wx.bg2)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    pressX = down.position.x
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.all { !it.pressed }) break
                    }
                }
            }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = { if (longPress.isNotEmpty()) menuOpen = true },
            )
            .padding(start = 16.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.clickable(onClick = onAvatarClick)) { avatar() }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp, lineHeight = 22.sp, color = Wx.fg0, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!desc.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(desc, fontSize = 14.sp, lineHeight = 20.sp, color = Wx.fg1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(16.dp))
            trailing()
        }
        // 菜单挂在行内（Popup 以所在布局为锚），定位用行首一段宽度的矩形：菜单贴在名字上方靠左。
        // 锚点取手指按下点附近的一小段：菜单出现在指尖上方，左右按手指在屏幕哪半边对齐。
        WxBubbleMenu(
            expanded = menuOpen,
            anchor = rowBounds?.let {
                with(density) {
                    androidx.compose.ui.geometry.Rect(
                        it.left + pressX - 12.dp.toPx(), it.top, it.left + pressX + 12.dp.toPx(), it.bottom,
                    )
                }
            },
            mine = false,
            onDismiss = { menuOpen = false },
        ) {
            longPress.forEach { action ->
                WxBubbleMenuItem(action.text, dangerous = action.dangerous) {
                    menuOpen = false
                    action.onClick()
                }
            }
        }
    }
    // 分割线从头像右缘开始，只在行与行之间。
    if (showDivider) {
        Box(
            Modifier
                .padding(start = 16.dp + 40.dp + 12.dp)
                .fillMaxWidth()
                .height(1.dp)
                .background(Wx.line),
        )
    }
}

/** Header "+" actions of the contacts tab reuse the chat list menu (same flows). */

@Composable
internal fun WechatChatListMenu(
    viewModel: WechatViewModel,
    data: WechatData,
    onOpenChat: (String) -> Unit = {},
    /** 「添加联系人」进资料页新建（保存后进私聊，由资料页自己处理）。 */
    onOpenProfile: (String) -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    var groupDialog by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { expanded = true }) {
        WxIcon(WxIcAdd, contentDescription = stringResource(R.string.wx_menu_add), tint = Wx.fg0)
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wx_menu_add_contact)) },
            onClick = { expanded = false; onOpenProfile(newContactId()) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wx_menu_new_group)) },
            onClick = { expanded = false; groupDialog = true },
        )
    }
    if (groupDialog) {
        NewGroupDialog(
            data = data,
            onDismiss = { groupDialog = false },
            onCreate = { name, members ->
                viewModel.createGroup(name, members)
                groupDialog = false
            },
        )
    }
}

// ----------------------------------------------------------------------
// Avatar crop
// ----------------------------------------------------------------------

/** 头像裁剪：双指/拖动调整取景，方形框内即为头像；保存输出 256×256 PNG。 */
@Composable
internal fun AvatarCropDialog(
    uri: android.net.Uri,
    context: android.content.Context,
    onDismiss: () -> Unit,
    onCropped: (ByteArray) -> Unit,
) {
    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(uri) {
        bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }.getOrNull()
        }
    }
    var zoom by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var container by remember { mutableStateOf(android.util.Size(0, 0)) }
    // 取景框取「图片按 Fit 显示后的短边」：竖图时框宽正好等于图片宽度、横图时框高等于
    // 图片高度，框四边与画面贴齐，不用再手动缩放去对齐留白。
    val frame = remember(container, bitmap) {
        val bmp = bitmap
        if (bmp == null || container.width <= 0 || container.height <= 0) {
            0f
        } else {
            val fit = minOf(
                container.width.toFloat() / bmp.width,
                container.height.toFloat() / bmp.height,
            )
            fit * minOf(bmp.width, bmp.height)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().background(Color(0xFF2B2B2B))) {
            Text(
                stringResource(R.string.wx_avatar_crop),
                fontSize = 16.sp,
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(420.dp)
                    .onSizeChanged {
                        container = android.util.Size(it.width, it.height)
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, gestureZoom, _ ->
                            // 不能缩到 1x 以下：框已经贴着画面短边，再缩框里就会露底。
                            zoom = (zoom * gestureZoom).coerceIn(1f, 6f)
                            offset += pan
                        }
                    },
            ) {
                bitmap?.let { bmp ->
                    Image(
                        bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = zoom,
                                scaleY = zoom,
                                translationX = offset.x,
                                translationY = offset.y,
                            ),
                    )
                }
                // 方形取景框：框外压暗、框上白描边。
                Canvas(Modifier.fillMaxSize()) {
                    if (frame > 0f) {
                        val left = (size.width - frame) / 2f
                        val top = (size.height - frame) / 2f
                        val hole = androidx.compose.ui.geometry.Rect(left, top, left + frame, top + frame)
                        val path = androidx.compose.ui.graphics.Path().apply {
                            fillType = PathFillType.EvenOdd
                            addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
                            addRect(hole)
                        }
                        drawPath(path, Color(0x88000000))
                        drawRect(
                            color = Color.White,
                            topLeft = hole.topLeft,
                            size = hole.size,
                            style = Stroke(1.dp.toPx()),
                        )
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                WxPrimaryButton(
                    text = stringResource(R.string.wx_cancel),
                    modifier = Modifier.weight(1f),
                    onClick = onDismiss,
                )
                WxPrimaryButton(
                    text = stringResource(R.string.wx_save),
                    modifier = Modifier.weight(1f),
                    enabled = bitmap != null && container.width > 0,
                ) {
                    val bmp = bitmap ?: return@WxPrimaryButton
                    if (container.width == 0 || frame <= 0f) return@WxPrimaryButton
                    // Fit 展示 + 手势变换 → 方框映射回位图坐标，裁出并缩到 256。
                    val total = minOf(
                        container.width.toFloat() / bmp.width,
                        container.height.toFloat() / bmp.height,
                    ) * zoom
                    val dispW = bmp.width * total
                    val dispH = bmp.height * total
                    val originX = (container.width - dispW) / 2f + offset.x
                    val originY = (container.height - dispH) / 2f + offset.y
                    val fx = (container.width - frame) / 2f
                    val fy = (container.height - frame) / 2f
                    val x = ((fx - originX) / total).roundToInt().coerceIn(0, bmp.width - 1)
                    val y = ((fy - originY) / total).roundToInt().coerceIn(0, bmp.height - 1)
                    val w = (frame / total).roundToInt().coerceAtMost(bmp.width - x).coerceAtLeast(2)
                    val h = (frame / total).roundToInt().coerceAtMost(bmp.height - y).coerceAtLeast(2)
                    val square = android.graphics.Bitmap.createScaledBitmap(
                        android.graphics.Bitmap.createBitmap(bmp, x, y, w, h), 256, 256, true,
                    )
                    val out = java.io.ByteArrayOutputStream()
                    square.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                    onCropped(out.toByteArray())
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// Group dialogs (new / edit share the member picker)
// ----------------------------------------------------------------------

/**
 * 成员选择列表：头像 + 名字 + 行尾勾选，选中的行名字变绿。
 * 两节（拍板 #9 群成员支持附近的人）：联系人一节 + 本地未转正的附近的人一节
 * （雾团 / 已转正的不列——转正者就是联系人，是同一个人）。
 */
@Composable
private fun WxMemberPicker(
    data: WechatData,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** 可选成员总数上限（活动群 = 活动人数 - 1，用户占一席）；null = 普通群不限制。 */
    maxSelected: Int? = null,
) {
    val nearbyCandidates = data.nearbyPeople.filter { it.region.isBlank() && it.promotedContactId == null }
    if (data.contacts.isEmpty() && nearbyCandidates.isEmpty()) {
        Text(stringResource(R.string.wx_empty_contacts), fontSize = 13.sp, color = Wx.fg1, modifier = modifier)
        return
    }
    // 已勾选的人排各自分段最前（2026-12-26 用户要求）；满员后未勾选的不可再点。
    val contactsSorted = data.contacts.sortedByDescending { if (it.id in selected) 1 else 0 }
    val nearbySorted = nearbyCandidates.sortedByDescending { if (it.id in selected) 1 else 0 }
    val atCap = maxSelected != null && selected.size >= maxSelected
    LazyColumn(modifier = modifier.height(264.dp)) {
        if (contactsSorted.isNotEmpty()) {
            item(key = "header-contacts") {
                Text(
                    stringResource(R.string.wx_tab_contacts),
                    fontSize = 12.sp, color = Wx.fg1,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
            items(contactsSorted, key = { "c-${it.id}" }) { c ->
                val picked = c.id in selected
                val blocked = !picked && atCap
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !blocked) { onToggle(c.id) }
                        .padding(horizontal = 4.dp, vertical = 7.dp),
                ) {
                    WxContactAvatar(data = data, contactId = c.id, size = 36.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        c.displayName(),
                        fontSize = 15.sp,
                        color = when {
                            picked -> Wx.brand
                            blocked -> Wx.fg2
                            else -> Wx.fg0
                        },
                        fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.weight(1f),
                    )
                    Checkbox(checked = picked, onCheckedChange = null, enabled = !blocked)
                }
            }
        }
        if (nearbySorted.isNotEmpty()) {
            item(key = "header-nearby") {
                Text(
                    stringResource(R.string.wx_nearby_title),
                    fontSize = 12.sp, color = Wx.fg1,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
            items(nearbySorted, key = { "n-${it.id}" }) { p ->
                val picked = p.id in selected
                val blocked = !picked && atCap
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !blocked) { onToggle(p.id) }
                        .padding(horizontal = 4.dp, vertical = 7.dp),
                ) {
                    // 附近成员头像走档案投影（与联系人同一套回退）。
                    WxAvatar(
                        file = rememberWxAvatarFile(data.groupMember(p.id)),
                        name = p.name,
                        size = 36.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        p.name,
                        fontSize = 15.sp,
                        color = when {
                            picked -> Wx.brand
                            blocked -> Wx.fg2
                            else -> Wx.fg0
                        },
                        fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.weight(1f),
                    )
                    Checkbox(checked = picked, onCheckedChange = null, enabled = !blocked)
                }
            }
        }
    }
}

/** Edit an existing group: name and member checkboxes, plus delete (confirmed by the caller). */
@Composable
internal fun GroupEditDialog(
    initial: WxChat,
    data: WechatData,
    onDismiss: () -> Unit,
    onSave: (WxChat) -> Unit,
    /** 「删除」钮：通讯录传的是打开二次确认，不直接删。 */
    onDelete: () -> Unit,
) {
    var name by remember { mutableStateOf(initial.groupName) }
    val selected = remember { mutableStateOf(initial.memberIds.toSet()) }
    val canSave = name.isNotBlank()
    // 活动群（该群对应某活动）锁人数：群成员上限 = 活动人数 - 1（用户占一席）；普通群不限制。
    val activity = data.activities.firstOrNull { it.groupId == initial.id }
    val maxMembers = activity?.let { (it.maxPeople - 1).coerceAtLeast(0) }
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_group_info),
        content = {
            Column {
                WxTextField(
                    name, { name = it },
                    placeholder = stringResource(R.string.wx_group_name),
                    singleLine = true,
                )
                Text(
                    if (maxMembers != null) {
                        stringResource(R.string.wx_group_members_count_cap, selected.value.size, maxMembers)
                    } else {
                        stringResource(R.string.wx_group_members_count, selected.value.size)
                    },
                    fontSize = 12.sp,
                    color = Wx.fg1,
                    modifier = Modifier.padding(top = 6.dp),
                )
                WxMemberPicker(
                    data = data,
                    selected = selected.value,
                    onToggle = { id -> selected.value = if (id in selected.value) selected.value - id else selected.value + id },
                    modifier = Modifier.padding(top = 6.dp),
                    maxSelected = maxMembers,
                )
            }
        },
        confirmText = stringResource(R.string.wx_save),
        confirmEnabled = canSave,
        onConfirm = { onSave(initial.copy(groupName = name.trim(), memberIds = selected.value.toList())) },
        dismissText = stringResource(R.string.wx_delete),
        onDismissConfirm = onDelete,
        dismissDestructive = true,
    )
}

// ----------------------------------------------------------------------
// New group
// ----------------------------------------------------------------------

@Composable
internal fun NewGroupDialog(
    data: WechatData,
    onDismiss: () -> Unit,
    onCreate: (String, List<String>) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    val selected = remember { mutableStateOf(setOf<String>()) }
    // 群名必填、成员至少一个：不满足时创建钮置灰（之前是点了没反应）。
    val canCreate = name.isNotBlank() && selected.value.isNotEmpty()
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_menu_new_group),
        content = {
            Column {
                WxTextField(
                    name, { name = it },
                    placeholder = stringResource(R.string.wx_group_name),
                    singleLine = true,
                )
                Text(
                    stringResource(R.string.wx_group_members_count, selected.value.size),
                    fontSize = 12.sp,
                    color = Wx.fg1,
                    modifier = Modifier.padding(top = 6.dp),
                )
                WxMemberPicker(
                    data = data,
                    selected = selected.value,
                    onToggle = { id -> selected.value = if (id in selected.value) selected.value - id else selected.value + id },
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        },
        confirmText = stringResource(R.string.wx_create),
        confirmEnabled = canCreate,
        onConfirm = { onCreate(name.trim(), selected.value.toList()) },
        dismissText = stringResource(R.string.wx_cancel),
    )
}

private fun newContactId(): String = "wxc-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"
