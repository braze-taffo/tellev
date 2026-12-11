package app.tellev.feature.wechat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.wechat.WX_CHAT_GROUP
import app.tellev.core.wechat.WX_GENDER_FEMALE
import app.tellev.core.wechat.WX_GENDER_MALE
import app.tellev.core.wechat.WX_GENDER_UNKNOWN
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Contacts tab: search bar, two feature entries, then group and contact sections in
 * white cell groups with hairline dividers. The header "+" menu offers the same flows.
 */
@Composable
internal fun WechatContactsPage(
    viewModel: WechatViewModel,
    data: WechatData,
    onOpen: (String) -> Unit,
) {
    var editContact by remember { mutableStateOf<WxContact?>(null) }
    var editGroup by remember { mutableStateOf<WxChat?>(null) }
    var groupDialog by rememberSaveable { mutableStateOf(false) }
    var newContact by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }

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
                    onClick = { newContact = true },
                    leading = { WxIconChip(WxIcAddFriends, Wx.orange) },
                    showDivider = true,
                )
                WxCell(
                    title = stringResource(R.string.wx_menu_new_group),
                    onClick = { groupDialog = true },
                    leading = { WxIconChip(WxIcGroup, Wx.green) },
                    showDivider = false,
                )
            }
        }
        if (groups.isNotEmpty()) {
            item(key = "groups-title") { WxSectionTitle(stringResource(R.string.wx_section_groups)) }
            item(key = "groups") {
                WxCellsGroup {
                    groups.forEachIndexed { index, chat ->
                        WxCell(
                            title = chat.groupName.ifBlank { stringResource(R.string.wx_chat_unnamed) },
                            onClick = { editGroup = chat },
                            leading = { WxAvatarBox(data = data, chat = chat, size = 40.dp) },
                            showDivider = index != groups.lastIndex,
                            dividerInset = 16.dp + 40.dp + 12.dp,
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
                        WxCell(
                            title = contact.displayName(),
                            desc = contact.relation.ifBlank { null },
                            onClick = { editContact = contact },
                            leading = { WxContactAvatar(data = data, contactId = contact.id, size = 40.dp) },
                            trailing = if (contact.blocked) {
                                {
                                    Text(
                                        stringResource(R.string.wx_contact_blocked),
                                        fontSize = 11.sp,
                                        color = Wx.red,
                                    )
                                }
                            } else null,
                            showDivider = index != contacts.lastIndex,
                            dividerInset = 16.dp + 40.dp + 12.dp,
                        )
                    }
                }
            }
        }
    }

    if (newContact) {
        val newId = newContactId()
        ContactEditDialog(
            initial = WxContact(id = newId, nickname = ""),
            onDismiss = { newContact = false },
            onSave = { contact ->
                viewModel.saveContact(contact)
                newContact = false
                // WeChat-like flow: saving a new contact opens the conversation.
                viewModel.openSingleChat(contact.id) { onOpen(it) }
            },
            onDelete = null,
            onSaveAvatar = { bytes, onSaved -> viewModel.saveContactAvatar(newId, bytes, onSaved) },
        )
    }
    editContact?.let { contact ->
        ContactEditDialog(
            initial = contact,
            onDismiss = { editContact = null },
            onSave = { viewModel.saveContact(it); editContact = null },
            onDelete = {
                viewModel.deleteContact(contact.id)
                editContact = null
            },
            onOpenChat = {
                viewModel.openSingleChat(contact.id) { chatId ->
                    editContact = null
                    onOpen(chatId)
                }
            },
            onSaveAvatar = { bytes, onSaved -> viewModel.saveContactAvatar(contact.id, bytes, onSaved) },
            onGenerateAvatar = { prompt, onDone ->
                viewModel.generateContactAvatar(contact.id, prompt.trim().ifBlank { null }) { ok, avatarRel, originalRel ->
                    onDone(ok, avatarRel, originalRel)
                }
            },
            generatingAvatar = contact.id in viewModel.generatingAvatarIds.collectAsState().value,
        )
    }
    editGroup?.let { chat ->
        GroupEditDialog(
            initial = chat,
            data = data,
            onDismiss = { editGroup = null },
            onSave = { viewModel.saveGroup(it); editGroup = null },
            onDelete = {
                viewModel.deleteChat(chat.id)
                editGroup = null
            },
            onOpenChat = {
                viewModel.openChat(chat.id)
                editGroup = null
                onOpen(chat.id)
            },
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

/** Header "+" actions of the contacts tab reuse the chat list menu (same flows). */

@Composable
internal fun WechatChatListMenu(viewModel: WechatViewModel, data: WechatData, onOpenChat: (String) -> Unit = {}) {
    var expanded by remember { mutableStateOf(false) }
    var newContact by remember { mutableStateOf(false) }
    var groupDialog by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { expanded = true }) {
        WxIcon(WxIcAdd, contentDescription = stringResource(R.string.wx_menu_add), tint = Wx.fg0)
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wx_menu_add_contact)) },
            onClick = { expanded = false; newContact = true },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wx_menu_new_group)) },
            onClick = { expanded = false; groupDialog = true },
        )
    }
    if (newContact) {
        val newId = newContactId()
        ContactEditDialog(
            initial = WxContact(id = newId, nickname = ""),
            onDismiss = { newContact = false },
            onSave = { contact ->
                viewModel.saveContact(contact)
                newContact = false
                // WeChat-like flow: saving a new contact opens the conversation.
                viewModel.openSingleChat(contact.id) { onOpenChat(it) }
            },
            onDelete = null,
            onSaveAvatar = { bytes, onSaved -> viewModel.saveContactAvatar(newId, bytes, onSaved) },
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
// Contact editor
// ----------------------------------------------------------------------

/**
 * 联系人资料。头像区在 [onSaveAvatar] 非空时可上传本地图片（选择后先进裁剪框）；
 * AI 头像点头像可直接裁原图。提示词框（角色特征提示词）为空时「AI 生成头像」先写
 * 提示词再出图，有内容时「重新生成」按框里的内容出图——提示词与头像立即落档，
 * 其它字段仍要点保存。删除需要二次确认；发消息是右侧的绿色实心按钮。
 */
@Composable
internal fun ContactEditDialog(
    initial: WxContact,
    onDismiss: () -> Unit,
    onSave: (WxContact) -> Unit,
    onDelete: (() -> Unit)?,
    onOpenChat: (() -> Unit)? = null,
    onSaveAvatar: ((ByteArray, onSaved: (String) -> Unit) -> Unit)? = null,
    onGenerateAvatar: ((prompt: String, onDone: (ok: Boolean, avatarPath: String, originalPath: String) -> Unit) -> Unit)? = null,
    generatingAvatar: Boolean = false,
) {
    val context = LocalContext.current
    val graph = LocalTellevGraph.current
    var nickname by remember { mutableStateOf(initial.nickname) }
    var remark by remember { mutableStateOf(initial.remark) }
    var relation by remember { mutableStateOf(initial.relation) }
    var persona by remember { mutableStateOf(initial.persona) }
    var gender by remember { mutableStateOf(initial.gender) }
    var avatarPath by remember(initial.id) { mutableStateOf(initial.avatarPath) }
    var avatarPrompt by remember(initial.id) { mutableStateOf(initial.avatarPrompt) }
    var originalPath by remember(initial.id) { mutableStateOf(initial.avatarOriginalPath) }
    var confirmDelete by remember { mutableStateOf(false) }
    var cropSource by remember { mutableStateOf<android.net.Uri?>(null) }
    val genders = listOf(
        WX_GENDER_UNKNOWN to stringResource(R.string.wx_gender_unknown),
        WX_GENDER_MALE to stringResource(R.string.wx_gender_male),
        WX_GENDER_FEMALE to stringResource(R.string.wx_gender_female),
    )
    val avatarFile = avatarPath.takeIf { it.isNotBlank() }?.let {
        java.io.File(graph.dataStore.layout.root.toFile(), it).takeIf { f -> f.isFile }
    } ?: rememberWxAvatarFile(initial)
    // AI 头像的原图还在：点头像直接进裁剪框重新裁，不用重新选图。
    val originalFile = originalPath.takeIf { it.isNotBlank() }?.let {
        java.io.File(graph.dataStore.layout.root.toFile(), it).takeIf { f -> f.isFile }
    }
    val pickAvatar = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri -> if (uri != null) cropSource = uri }

    WxDialog(
        onDismiss = onDismiss,
        title = if (initial.nickname.isBlank()) stringResource(R.string.wx_contact_new) else stringResource(R.string.wx_contact_edit),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // 头像区：点头像上传（AI 头像则裁原图）；裁完落盘后即时预览。
                if (onSaveAvatar != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable {
                                    if (originalFile != null) {
                                        cropSource = android.net.Uri.fromFile(originalFile)
                                    } else {
                                        pickAvatar.launch("image/*")
                                    }
                                },
                        ) {
                            WxAvatar(file = avatarFile, name = initial.displayName().ifBlank { "?" }, size = 64.dp)
                        }
                        Text(
                            stringResource(R.string.wx_avatar_change),
                            fontSize = 12.sp,
                            color = Wx.link,
                            modifier = Modifier
                                .clickable { pickAvatar.launch("image/*") }
                                .padding(top = 4.dp),
                        )
                        if (onGenerateAvatar != null) {
                            Text(
                                stringResource(
                                    when {
                                        generatingAvatar -> R.string.wx_avatar_generating_one
                                        avatarPrompt.isBlank() -> R.string.wx_avatar_generate
                                        else -> R.string.wx_avatar_regen
                                    },
                                ),
                                fontSize = 12.sp,
                                color = if (generatingAvatar) Wx.fg2 else Wx.link,
                                modifier = Modifier
                                    .clickable(enabled = !generatingAvatar) {
                                        onGenerateAvatar.invoke(avatarPrompt) { ok, avatarRel, originalRel ->
                                            if (ok) {
                                                avatarPath = avatarRel
                                                originalPath = originalRel
                                            }
                                        }
                                    }
                                    .padding(top = 4.dp),
                            )
                        }
                    }
                }
                WxTextField(nickname, { nickname = it }, placeholder = stringResource(R.string.wx_field_nickname), singleLine = true)
                WxTextField(remark, { remark = it }, placeholder = stringResource(R.string.wx_field_remark), singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.wx_field_gender), fontSize = 14.sp, color = Wx.fg1)
                    Spacer(Modifier.width(8.dp))
                    genders.forEach { (value, label) ->
                        RadioButton(selected = gender == value, onClick = { gender = value })
                        Text(label, fontSize = 13.sp, color = Wx.fg0)
                    }
                }
                WxTextField(relation, { relation = it }, placeholder = stringResource(R.string.wx_field_relation), singleLine = true)
                WxTextField(persona, { persona = it }, placeholder = stringResource(R.string.wx_field_persona), minLines = 2, maxLines = 4)
                WxTextField(avatarPrompt, { avatarPrompt = it }, placeholder = stringResource(R.string.wx_avatar_prompt_hint), minLines = 2, maxLines = 4)
            }
        },
        confirmText = stringResource(R.string.wx_save),
        onConfirm = {
            onSave(initial.copy(
                nickname = nickname.trim(),
                remark = remark.trim(),
                relation = relation.trim(),
                persona = persona.trim(),
                gender = gender,
                avatarPath = avatarPath,
                avatarPrompt = avatarPrompt.trim(),
            ))
        },
        dismissText = if (onDelete != null) stringResource(R.string.wx_delete) else stringResource(R.string.wx_cancel),
        onDismissConfirm = onDelete?.let { { confirmDelete = true } },
        dismissDestructive = onDelete != null,
        // 发消息进底栏中间：和删除/保存同一套按钮语言，绿色够醒目又不突兀。
        middleText = if (onOpenChat != null && initial.nickname.isNotBlank()) stringResource(R.string.wx_send_message) else null,
        onMiddle = onOpenChat,
    )
    // 删除二次确认：联系人的窗口和朋友圈互动会一并清掉，不能一点就没。
    if (confirmDelete && onDelete != null) {
        WxDialog(
            onDismiss = { confirmDelete = false },
            text = stringResource(R.string.wx_contact_delete_confirm, initial.displayName().ifBlank { nickname }),
            confirmText = stringResource(R.string.wx_delete),
            destructive = true,
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    cropSource?.let { uri ->
        AvatarCropDialog(
            uri = uri,
            context = context,
            onDismiss = { cropSource = null },
            onCropped = { bytes ->
                cropSource = null
                onSaveAvatar?.invoke(bytes) { rel -> avatarPath = rel }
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
    var frame by remember { mutableStateOf(0f) }
    var container by remember { mutableStateOf(android.util.Size(0, 0)) }
    val framePadding = with(LocalDensity.current) { 16.dp.toPx() }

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
                        frame = minOf(it.width, it.height).toFloat() - framePadding * 2
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, gestureZoom, _ ->
                            zoom = (zoom * gestureZoom).coerceIn(0.5f, 6f)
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

/** 成员选择列表：头像 + 名字 + 行尾勾选，选中的行名字变绿。 */
@Composable
private fun WxMemberPicker(data: WechatData, selected: Set<String>, onToggle: (String) -> Unit, modifier: Modifier = Modifier) {
    if (data.contacts.isEmpty()) {
        Text(stringResource(R.string.wx_empty_contacts), fontSize = 13.sp, color = Wx.fg1, modifier = modifier)
        return
    }
    LazyColumn(modifier = modifier.height(264.dp)) {
        items(data.contacts, key = { it.id }) { c ->
            val picked = c.id in selected
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle(c.id) }
                    .padding(horizontal = 4.dp, vertical = 7.dp),
            ) {
                WxContactAvatar(data = data, contactId = c.id, size = 36.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    c.displayName(),
                    fontSize = 15.sp,
                    color = if (picked) Wx.brand else Wx.fg0,
                    fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.weight(1f),
                )
                Checkbox(checked = picked, onCheckedChange = null)
            }
        }
    }
}

/** Edit an existing group: name, member checkboxes, plus open-chat and delete actions. */
@Composable
internal fun GroupEditDialog(
    initial: WxChat,
    data: WechatData,
    onDismiss: () -> Unit,
    onSave: (WxChat) -> Unit,
    onDelete: () -> Unit,
    onOpenChat: (() -> Unit)? = null,
) {
    var name by remember { mutableStateOf(initial.groupName) }
    val selected = remember { mutableStateOf(initial.memberIds.toSet()) }
    val canSave = name.isNotBlank()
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
        confirmText = stringResource(R.string.wx_save),
        confirmEnabled = canSave,
        onConfirm = { onSave(initial.copy(groupName = name.trim(), memberIds = selected.value.toList())) },
        dismissText = stringResource(R.string.wx_delete),
        onDismissConfirm = onDelete,
        dismissDestructive = true,
        middleText = onOpenChat?.let { stringResource(R.string.wx_send_message) },
        onMiddle = onOpenChat,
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
