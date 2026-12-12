package app.tellev.feature.wechat

import app.tellev.core.wechat.WechatPromptKit

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.random.Random
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.LocalTellevGraph
import app.tellev.core.media.MediaRecord
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MEDIA_DONE
import app.tellev.core.wechat.WX_MEDIA_ERROR
import app.tellev.core.wechat.WX_MEDIA_GENERATING
import app.tellev.core.wechat.WX_MEDIA_PENDING
import app.tellev.core.wechat.WX_ACTION_ACCEPTED
import app.tellev.core.wechat.WX_ACTION_CLAIMED
import app.tellev.core.wechat.WX_ACTION_RETURNED
import app.tellev.core.wechat.WX_CHAT_GROUP
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_SYSTEM
import app.tellev.core.wechat.WX_MSG_LOCATION
import app.tellev.core.wechat.WX_MSG_QUOTE
import app.tellev.core.wechat.WX_MSG_REDPACKET
import app.tellev.core.wechat.WX_MSG_TRANSFER
import app.tellev.core.wechat.WX_MSG_VOICE
import app.tellev.core.wechat.WX_MSG_TEXT
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxMessage
import coil.compose.SubcomposeAsyncImage
import java.io.File
import java.util.Locale

/** Minimum gap between two messages before a centered time divider is shown. */
private const val TIME_DIVIDER_GAP_MS = 5L * 60_000L

/**
 * One WeChat chat window: WeChat-style bubbles (green = me, white = peers, both with tails),
 * an explicit send button that triggers the silent generation, media slots driven by the shared
 * ComfyUI pipeline and a typing indicator while the reply is being generated.
 */
@Composable
internal fun WechatChatWindow(
    viewModel: WechatViewModel,
    data: WechatData,
    chat: WxChat,
    generating: Boolean,
    onBack: () -> Unit,
    onSetTime: () -> Unit = {},
    /** 从资料页「发消息」跳到另一个窗口（群成员 → 单聊）时切窗口用。 */
    onOpenChat: (String) -> Unit = {},
) {
    val graph = LocalTellevGraph.current
    val dataRoot = remember { graph.dataStore.layout.root.toFile() }
    val context = LocalContext.current
    var input by rememberSaveable { mutableStateOf("") }
    val timeSync by viewModel.timeSync.collectAsState()
    val sessionInfo by viewModel.sessionInfo.collectAsState()
    // Before the clock is synced (S0) the window is read-only: nothing may be sent or generated.
    val synced = timeSync.state != WechatViewModel.TimeSyncState.UNSYNCED
    val nowMillis = timeSync.clockMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
    val locale = Locale.getDefault()
    val yesterday = stringResource(R.string.wx_time_yesterday)
    val listState = rememberLazyListState()
    var lightboxRecord by remember { mutableStateOf<MediaRecord?>(null) }
    // Long-press on a bubble: its menu (quote / edit / delete), then the edit dialog, the delete
    // confirmation, or the message being answered with a quote. These hold message IDS, not
    // instances: every store write re-parses the document from disk, so all WxMessage objects
    // are replaced — a captured instance would go stale: the long-press menu would silently
    // stop matching (and dialogs would hold dead objects). Ids survive every re-parse.
    var menuForId by remember(chat.id) { mutableStateOf<String?>(null) }
    var editingId by remember(chat.id) { mutableStateOf<String?>(null) }
    var deletingId by remember(chat.id) { mutableStateOf<String?>(null) }
    var quotingId by remember(chat.id) { mutableStateOf<String?>(null) }
    // 内心描写展开的消息 id：默认折叠（默认不展示），点带内心的气泡切换；离开窗口即重置。
    var innerOpenId by remember(chat.id) { mutableStateOf<String?>(null) }
    fun messageById(id: String?): WxMessage? = id?.let { want -> chat.messages.firstOrNull { it.id == want } }
    var topMenuOpen by remember(chat.id) { mutableStateOf(false) }
    // 多选删除模式：勾选若干条后整批删除（逐条走 deleteMessage，导入记录同步清理）。
    var selecting by rememberSaveable(chat.id) { mutableStateOf(false) }
    val selectedIds = remember(chat.id) { androidx.compose.runtime.mutableStateListOf<String>() }
    var multiDeleteConfirm by remember(chat.id) { mutableStateOf(false) }
    fun exitSelecting() {
        selecting = false
        selectedIds.clear()
    }
    BackHandler(enabled = selecting) { exitSelecting() }
    // 正在看资料的联系人（⋯ 菜单「联系人资料」或点头像进来）；null = 关着。
    var profileContact by remember(chat.id) { mutableStateOf<WxContact?>(null) }
    var groupInfo by remember(chat.id) { mutableStateOf(false) }
    var deleteChatConfirm by remember(chat.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // A quote names who said what earlier; scroll back to the newest matching message.
    fun jumpToQuote(from: WxMessage, quoteText: String, quoteSenderName: String) {
        if (quoteText.isBlank()) return
        val index = chat.messages.indexOfLast { candidate ->
            candidate !== from && candidate.text == quoteText &&
                (quoteSenderName.isBlank() || senderDisplayName(data, chat, candidate) == quoteSenderName)
        }
        if (index >= 0) scope.launch { listState.animateScrollToItem(index) }
    }

    // 新消息一条条揭示：进窗口带着未读时，从「总数 - 未读」开始逐条放出；
    // 看着窗口时新到达的也并入同一循环。间隔 0.9~1.5s 随机，纯显示层——数据始终是完整一批。
    var revealed by remember(chat.id) { mutableStateOf(chat.messages.size) }
    // chat 参数在长驻协程里会过期（每次落地都是新对象，旧对象 size 永远不变）：
    // 把当前条数和「最后一条是谁发的」镜像进快照状态，下面的循环只观察它们。
    var liveCount by remember(chat.id) { mutableStateOf(chat.messages.size) }
    var lastMine by remember(chat.id) { mutableStateOf(false) }
    LaunchedEffect(chat.messages.size) {
        liveCount = chat.messages.size
        lastMine = chat.messages.lastOrNull()?.senderId == WX_ME
    }
    LaunchedEffect(chat.id) {
        val pending = viewModel.takePendingReveal(chat.id) ?: 0
        if (pending > 0) {
            var visible = liveCount - pending
            revealed = visible
            // 批次第一条立即上屏，第二条起才逐条延迟。
            if (visible < liveCount) {
                visible++
                revealed = visible
            }
            while (visible < liveCount) {
                delay(Random.nextLong(900, 1501))
                visible++
                revealed = visible
            }
        }
        // 放完进场批次后挂上观察：新消息落地接着逐条放——
        // 最后一条是用户自己发的（发送即时上屏）直接显示，不进播放队列；每批第一条也立即上屏。
        snapshotFlow { liveCount }.collectLatest { count ->
            if (lastMine) {
                revealed = count
            } else {
                if (revealed < count) revealed++
                while (revealed < count) {
                    delay(Random.nextLong(900, 1501))
                    revealed++
                }
            }
        }
    }

    // 自上次回复以来用户发的条数：待回复条出现/消失会改变列表视口，滚到底时要算上它。
    val pendingCount = WechatPromptKit.latestUserMessages(chat).size

    LaunchedEffect(chat.messages.size, generating, revealed, pendingCount) {
        val count = minOf(revealed, chat.messages.size)
        // 生成中滚到「输入中」气泡那一项（下标 = 已揭示数），其余时候滚到最后一条已揭示的。
        if (generating) {
            listState.animateScrollToItem(count)
        } else if (count > 0) {
            listState.animateScrollToItem(count - 1)
        }
    }

    // 输入框聚焦期间，键盘弹出/收起、待回复条出现等改变视口时把最后一条带回可见区。
    var inputFocused by remember(chat.id) { mutableStateOf(false) }
    LaunchedEffect(inputFocused) {
        if (!inputFocused) return@LaunchedEffect
        var lastHeight = listState.layoutInfo.viewportSize.height
        snapshotFlow { listState.layoutInfo.viewportSize.height }
            .collectLatest { height ->
                if (height == lastHeight) return@collectLatest
                lastHeight = height
                if (listState.canScrollForward) {
                    val count = minOf(revealed, chat.messages.size)
                    listState.animateScrollToItem(if (generating) count else count - 1)
                }
            }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Wx.bg0)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        WxTopBar(
            title = if (selecting) {
                if (selectedIds.isEmpty()) stringResource(R.string.wx_msg_multiselect)
                else stringResource(R.string.wx_multi_selected, selectedIds.size)
            } else {
                data.chatDisplayName(chat).ifBlank { stringResource(R.string.wx_chat_unnamed) }
            },
            subtitle = if (selecting || synced) {
                if (!selecting) stringResource(R.string.wx_chat_time_label, formatPhoneClock(timeSync.clockMillis)) else null
            } else {
                stringResource(R.string.wx_time_unsynced_hint)
            },
            onBack = if (selecting) ({ exitSelecting() }) else onBack,
            actions = {
                if (selecting) return@WxTopBar
                // ⋯ 菜单：联系人资料（单聊）/ 设置手机时间 / 删除该聊天。
                Box {
                    IconButton(onClick = { topMenuOpen = true }) {
                        WxIcon(WxIcMore, contentDescription = stringResource(R.string.wx_more), tint = Wx.fg0)
                    }
                    androidx.compose.material3.DropdownMenu(expanded = topMenuOpen, onDismissRequest = { topMenuOpen = false }) {
                        if (chat.type != WX_CHAT_GROUP && data.contact(chat.contactId) != null) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_contact_edit)) },
                                onClick = {
                                    topMenuOpen = false
                                    data.contact(chat.contactId)?.let { profileContact = it }
                                },
                            )
                        }
                        if (chat.type == WX_CHAT_GROUP) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_group_info)) },
                                onClick = {
                                    topMenuOpen = false
                                    groupInfo = true
                                },
                            )
                        }
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_time_set_manually)) },
                            onClick = {
                                topMenuOpen = false
                                onSetTime()
                            },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.wx_menu_delete_chat)) },
                            onClick = {
                                topMenuOpen = false
                                deleteChatConfirm = true
                            },
                        )
                    }
                }
            },
        )

        Box(Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
            ) {
                // 只放到「已揭示」为止：未揭示的消息还在文档里，只是还没显示。
                val shownMessages = chat.messages.take(minOf(revealed, chat.messages.size))
                itemsIndexed(shownMessages, key = { _, msg -> msg.id }) { index, msg ->
                    // A contact's reply is a run of their messages between two of the user's.
                    val prev = shownMessages.getOrNull(index - 1)
                    val next = shownMessages.getOrNull(index + 1)
                    fun theirs(m: WxMessage?) = m != null && m.type != WX_MSG_SYSTEM && m.senderId != WX_ME
                    fun mineMsg(m: WxMessage?) = m != null && m.type != WX_MSG_SYSTEM && m.senderId == WX_ME
                    val replyStart = theirs(msg) && !theirs(prev)
                    val replyEnd = theirs(msg) && !theirs(next)
                    // Centered time label: the first message, or a ≥5 min gap since the previous
                    // one — except above a reply, which carries its time below it.
                    val showTime = msg.createdAtMillis > 0L && !replyStart &&
                        (prev == null || prev.createdAtMillis <= 0L ||
                            msg.createdAtMillis - prev.createdAtMillis >= TIME_DIVIDER_GAP_MS)
                    if (showTime) {
                        Text(
                            WechatTimeFormat.separator(msg.createdAtMillis, nowMillis, locale, yesterday),
                            fontSize = 12.sp,
                            color = Wx.fg2,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        )
                    }
                    // 消息间距：与上一条同一侧 4dp，换侧 12dp。
                    val gap = when {
                        prev == null || prev.type == WX_MSG_SYSTEM -> 6.dp
                        (theirs(prev) && theirs(msg)) || (mineMsg(prev) && mineMsg(msg)) -> 4.dp
                        else -> 12.dp
                    }
                    Box(Modifier.padding(top = if (showTime) 0.dp else gap)) {
                        WechatMessageRow(
                            data = data,
                            chat = chat,
                            message = msg,
                            dataRoot = dataRoot,
                            sessionCharacterId = sessionInfo?.characterId,
                            innerOpen = innerOpenId == msg.id,
                            onToggleInner = {
                                // 展开是把内心接到这条消息下面：展开的是靠后的消息时滚过去，别被裁掉。
                                val opening = innerOpenId != msg.id
                                innerOpenId = if (opening) msg.id else null
                                if (opening) scope.launch {
                                    val index = chat.messages.indexOfFirst { it.id == msg.id }
                                    if (index >= 0) listState.animateScrollToItem(index)
                                }
                            },
                            onMediaClick = { record -> lightboxRecord = record },
                            onRetryMedia = { viewModel.retryMedia(chat.id, msg.id) },
                            onClaimRedpacket = { viewModel.claimRedpacket(chat.id, msg.id) },
                            onAnswerTransfer = { accept -> viewModel.answerTransfer(chat.id, msg.id, accept) },
                            onJumpToQuote = { quoteText, quoteSenderName -> jumpToQuote(msg, quoteText, quoteSenderName) },
                            onAvatarTap = { target -> data.contact(target.senderId)?.let { profileContact = it } },
                            menuOpen = menuForId == msg.id,
                            onOpenMenu = { menuForId = msg.id },
                            onDismissMenu = { menuForId = null },
                            onQuote = {
                                menuForId = null
                                quotingId = msg.id
                            },
                            onEdit = {
                                menuForId = null
                                editingId = msg.id
                            },
                            onDelete = {
                                menuForId = null
                                deletingId = msg.id
                            },
                            selecting = selecting,
                            selected = msg.id in selectedIds,
                            onToggleSelect = {
                                if (msg.id in selectedIds) selectedIds.remove(msg.id) else selectedIds.add(msg.id)
                            },
                            onEnterSelecting = {
                                menuForId = null
                                selecting = true
                                selectedIds.add(msg.id)
                            },
                        )
                    }
                    if (replyEnd) {
                        // Every reply says when it came in — year, month, day, hour and minute.
                        var first = index
                        while (first > 0 && theirs(chat.messages.getOrNull(first - 1))) first--
                        Text(
                            formatPhoneClock(chat.messages[first].createdAtMillis),
                            fontSize = 12.sp,
                            color = Wx.fg2,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 56.dp, top = 2.dp),
                        )
                    }
                }
                if (generating) {
                    // 微信式「输入中」：对方侧头像 + 气泡里的三个跳动小点，替代居中小字。
                    item(key = "typing") { WechatTypingRow(data = data, chat = chat) }
                }
            }
        }

        // What the user sent since the last reply waits here until they ask for one (or the
        // story answers it): sending does not request anything by itself. Unsynced there is
        // nothing to answer with — the bar and its button stay hidden. ([pendingCount] itself
        // is computed above, where the auto-scroll effect keys on it.)
        if (pendingCount > 0 && synced) {
            // 生成中：文字换「对方正在输入…」、按钮位换转圈——点没点上，一眼可见，也无法再点。
            WxNoticeBar(
                text = if (generating) {
                    stringResource(R.string.wx_typing_indicator)
                } else {
                    stringResource(R.string.wx_pending_bar, pendingCount)
                },
                actionText = if (!generating) stringResource(R.string.wx_generate_reply) else null,
                onAction = if (!generating) ({ viewModel.generateReply(chat.id) }) else null,
                busy = generating,
            )
        }
        // Answering with a quote: the message being answered sits above the input until it is
        // sent or dropped.
        messageById(quotingId)?.takeIf { !selecting }?.let { target ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Wx.bg1)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.wx_quote_bar, senderDisplayName(data, chat, target), quotedExcerpt(context, target)),
                    fontSize = 12.sp,
                    color = Wx.fg1,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { quotingId = null }) {
                    WxIcon(WxIcClose, contentDescription = stringResource(R.string.wx_cancel), tint = Wx.fg1)
                }
            }
        }
        if (selecting) {
            // 多选模式：输入条换成「删除」操作条，0 项置灰。
            Box(Modifier.fillMaxWidth().background(Wx.bg1)) {
                WxPrimaryButton(
                    stringResource(R.string.wx_msg_delete),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    enabled = selectedIds.isNotEmpty(),
                    destructive = true,
                ) { multiDeleteConfirm = true }
            }
        } else WxInputBar(
            value = input,
            onValueChange = { input = it },
            enabled = synced,
            placeholder = stringResource(if (synced) R.string.wx_input_hint else R.string.wx_time_input_disabled),
            sendLabel = stringResource(R.string.wx_send),
            onSend = {
                val quoteTarget = messageById(quotingId)
                viewModel.sendMessage(chat.id, input, quoteTarget, quoteTarget?.let { quotedExcerpt(context, it) }.orEmpty())
                input = ""
                quotingId = null
            },
            onVoiceTap = { viewModel.reportError(context.getString(R.string.wx_voice_unsupported)) },
            onPlusTap = { viewModel.reportError(context.getString(R.string.wx_plus_unsupported)) },
            onInputFocus = {
                inputFocused = true
                // 滑在前面的消息时点输入框：带动画滚回最后一条，不要瞬跳。
                if (listState.canScrollForward) {
                    val count = minOf(revealed, chat.messages.size)
                    scope.launch { listState.animateScrollToItem(if (generating) count else count - 1) }
                }
            },
        )
    }

    profileContact?.let { contact ->
        ContactEditDialog(
            initial = contact,
            onDismiss = { profileContact = null },
            onSave = { viewModel.saveContact(it); profileContact = null },
            onDelete = {
                viewModel.deleteContact(contact.id)
                profileContact = null
            },
            onOpenChat = {
                viewModel.openSingleChat(contact.id) { chatId ->
                    profileContact = null
                    // 从群成员资料跳过去：当前窗口跟着切到那个单聊。
                    onOpenChat(chatId)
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
    if (groupInfo) {
        GroupEditDialog(
            initial = chat,
            data = data,
            onDismiss = { groupInfo = false },
            onSave = { viewModel.saveGroup(it); groupInfo = false },
            onDelete = {
                groupInfo = false
                viewModel.deleteChat(chat.id)
                onBack()
            },
        )
    }
    if (deleteChatConfirm) {
        WxDialog(
            onDismiss = { deleteChatConfirm = false },
            text = stringResource(R.string.wx_delete_chat_confirm, data.chatDisplayName(chat).ifBlank { stringResource(R.string.wx_chat_unnamed) }),
            confirmText = stringResource(R.string.wx_delete),
            onConfirm = {
                deleteChatConfirm = false
                viewModel.deleteChat(chat.id)
                onBack()
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }

    // What the message menu started: the edit dialog, or the delete confirmation. Resolved from
    // the id against the current document, so a stale id (message already gone) shows nothing.
    messageById(editingId)?.let { target ->
        var text by remember(target.id) { mutableStateOf(target.text) }
        // 文本消息多一个选填的内心栏：填什么存什么，清空即删掉内心。
        var inner by remember(target.id) { mutableStateOf(target.inner) }
        WxDialog(
            onDismiss = { editingId = null },
            title = stringResource(R.string.wx_msg_edit_title),
            content = {
                androidx.compose.foundation.layout.Column {
                    WxTextField(
                        text, { text = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2, maxLines = 6,
                    )
                    if (target.type == WX_MSG_TEXT) {
                        Spacer(Modifier.height(10.dp))
                        WxTextField(
                            inner, { inner = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = stringResource(R.string.wx_inner_edit_hint),
                            minLines = 1, maxLines = 4,
                        )
                    }
                }
            },
            confirmText = stringResource(R.string.wx_save),
            onConfirm = {
                viewModel.editMessage(
                    chat.id, target.id, text,
                    if (target.type == WX_MSG_TEXT) inner else null,
                )
                editingId = null
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    messageById(deletingId)?.let { target ->
        WxDialog(
            onDismiss = { deletingId = null },
            text = stringResource(R.string.wx_msg_delete_confirm),
            confirmText = stringResource(R.string.wx_msg_delete),
            onConfirm = {
                viewModel.deleteMessage(chat.id, target.id)
                deletingId = null
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }

    if (multiDeleteConfirm) {
        WxDialog(
            onDismiss = { multiDeleteConfirm = false },
            text = stringResource(R.string.wx_multi_delete_confirm, selectedIds.size),
            confirmText = stringResource(R.string.wx_msg_delete),
            onConfirm = {
                // 逐条走 deleteMessage：导入来的消息同步从 storyImports 记录里移除，不会导回。
                selectedIds.forEach { viewModel.deleteMessage(chat.id, it) }
                multiDeleteConfirm = false
                exitSelecting()
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }

    lightboxRecord?.let { record ->
        app.tellev.feature.chat.MediaLightbox(
            record = record,
            dataRoot = dataRoot,
            defaultSound = false,
            onDismiss = { lightboxRecord = null },
        )
    }
}

/** The shared clock as the window header shows it: 年-月-日 时:分. */
internal fun formatPhoneClock(millis: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(millis))

/**
 * Takes a long-press — no ripple, taps still go to the bubble's own controls.
 * 气泡内的 clickable（点图、点语音、展开内心，enabled = false 也一样）在 Main pass 先拿到 down/up 并
 * 消费掉，外层的 combinedClickable 等不到未消费的 down，所以手写检测：down 照收，超时靠 withTimeoutOrNull
 * 计时——手指不动时 Press 与 Release 之间没有任何事件，按「事件到达」计时的写法永远不会触发；
 * 等待期间列表滚动接管（move 被消费）即取消；长按触发后吃掉剩余的 up，气泡内不再当成一次点击。
 */
private fun Modifier.messageLongPress(onLongPress: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // Final pass：气泡内 clickable 和列表滚动在这一轮有没有接管，这时都已见分晓。
        // null = 等到超时，是长按；非 null = 已抬起或被滚动接管。
        val timedOut = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (event.type == PointerEventType.Release) break
                // Press 在 Final pass 会再派发一次且已被气泡内 clickable 消费，不算接管。
                if (event.type != PointerEventType.Press && change.isConsumed) break // 列表滚动接管了这次手势
            }
        } == null
        if (!timedOut) return@awaitEachGesture
        down.consume()
        onLongPress()
        // 长按已开菜单：这次手势剩下的事件（尤其 up）在 Initial pass 先吃掉，气泡内的
        // clickable 就不会再把它当成一次点击。
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach { it.consume() }
            if (event.changes.all { !it.pressed }) break
        }
    }
}

/** How a message without text (a picture, a transfer…) is cited: its kind or its place. */
private fun quotedExcerpt(context: android.content.Context, message: WxMessage): String = when (message.type) {
    WX_MSG_IMAGE -> context.getString(R.string.wx_preview_image)
    WX_MSG_VIDEO -> context.getString(R.string.wx_preview_video)
    WX_MSG_VOICE -> message.text.ifBlank { context.getString(R.string.wx_preview_voice) }
    WX_MSG_REDPACKET -> message.note.ifBlank { context.getString(R.string.wx_preview_redpacket) }
    WX_MSG_TRANSFER -> message.note.ifBlank { context.getString(R.string.wx_preview_transfer) }
    WX_MSG_LOCATION -> listOf(message.targetName, message.note).filter { it.isNotBlank() }.joinToString(" ")
    else -> message.text
}

@Composable
private fun WechatMessageRow(
    data: WechatData,
    chat: WxChat,
    message: WxMessage,
    dataRoot: File,
    sessionCharacterId: String?,
    /** 内心描写展开与否，及点气泡切换（仅文本气泡带内心时生效）。 */
    innerOpen: Boolean = false,
    onToggleInner: () -> Unit = {},
    onMediaClick: (MediaRecord) -> Unit,
    onRetryMedia: () -> Unit,
    onClaimRedpacket: () -> Unit,
    onAnswerTransfer: (accept: Boolean) -> Unit,
    onJumpToQuote: (quoteText: String, quoteSenderName: String) -> Unit,
    onAvatarTap: (WxMessage) -> Unit = {},
    menuOpen: Boolean,
    onOpenMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onQuote: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    selecting: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onEnterSelecting: () -> Unit = {},
) {
    when (message.type) {
        WX_MSG_SYSTEM -> WxSystemNotice(message.text)
        else -> {
            val mine = message.senderId == WX_ME
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
            ) {
                // 多选时勾选框在头像的对侧：自己的在气泡左，对方的在气泡右。
                if (mine && selecting) {
                    WxSelectCircle(selected = selected)
                    Spacer(Modifier.width(10.dp))
                }
                if (!mine) {
                    // 点联系人头像直接打开资料（群成员同名册里的也行）。
                    Box(
                        Modifier.clickable(
                            enabled = !selecting && message.senderId != WX_ME && message.senderId.isNotBlank(),
                        ) { onAvatarTap(message) },
                    ) {
                        WxMessageAvatar(data, chat, message)
                    }
                    Spacer(Modifier.width(8.dp))
                }
                // 气泡 bounds（窗口坐标），长按菜单贴它定位。
                var bubbleAnchor by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
                Column(
                    modifier = Modifier
                        .onGloballyPositioned { bubbleAnchor = it.boundsInRoot() }
                        .then(
                            if (selecting) Modifier.clickable { onToggleSelect() }
                            else Modifier.messageLongPress(onOpenMenu)
                        ),
                    horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
                ) {
                    // Group chat shows the sender nickname above the bubble.
                    if (chat.type == WX_CHAT_GROUP && !mine) {
                        Text(
                            senderDisplayName(data, chat, message),
                            fontSize = 12.sp,
                            color = Wx.fg1,
                        )
                    }
                    Box {
                        when (message.type) {
                            WX_MSG_IMAGE, WX_MSG_VIDEO -> WechatMediaBubble(message, dataRoot, onMediaClick, onRetryMedia)
                            WX_MSG_VOICE -> WxVoiceBubble(message, mine)
                            WX_MSG_REDPACKET -> WxRedpacketBubble(message, mine, onClaimRedpacket)
                            WX_MSG_TRANSFER -> WxTransferBubble(message, mine, onAnswerTransfer)
                            WX_MSG_LOCATION -> WxLocationBubble(message, mine)
                            WX_MSG_QUOTE -> WxQuoteBubble(data, message, mine) {
                                onJumpToQuote(message.quoteText, message.quoteSenderName)
                            }
                            else -> WechatTextBubble(message.text, message.inner, mine, innerOpen, onToggleInner)
                        }
                        // 菜单打开期间气泡加深（微信的选中态）。
                        if (menuOpen && !selecting) {
                            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.15f)))
                        }
                    }
                    // The menu the long-press opens: WeChat's own dark bubble bar.
                    WxBubbleMenu(
                        expanded = menuOpen && !selecting,
                        anchor = bubbleAnchor,
                        mine = mine,
                        onDismiss = onDismissMenu,
                    ) {
                        WxBubbleMenuItem(stringResource(R.string.wx_msg_quote), onClick = onQuote)
                        // Only what says something can be reworded.
                        if (message.type == WX_MSG_TEXT || message.type == WX_MSG_VOICE || message.type == WX_MSG_QUOTE) {
                            WxBubbleMenuItem(stringResource(R.string.wx_msg_edit), onClick = onEdit)
                        }
                        WxBubbleMenuItem(stringResource(R.string.wx_msg_multiselect), onClick = onEnterSelecting)
                        WxBubbleMenuItem(stringResource(R.string.wx_msg_delete), dangerous = true, onClick = onDelete)
                    }
                }
                if (mine && !selecting) {
                    Spacer(Modifier.width(8.dp))
                    // 「我」这一侧的头像：绑定的角色卡图，否则品牌绿底首字。
                    WxMeAvatar(data = data, sessionCharacterId = sessionCharacterId, size = WxDim.AVATAR_MESSAGE.dp)
                }
                // 多选时头像换成勾选框放对侧：对方的在气泡右。
                if (!mine && selecting) {
                    Spacer(Modifier.width(10.dp))
                    WxSelectCircle(selected = selected)
                }
            }
        }
    }
}

/** System notice ("你领取了…的红包"): plain grey text, centred, the same on both sides. */
@Composable
private fun WxSystemNotice(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            text,
            fontSize = 12.sp,
            color = Wx.fg1,
            textAlign = TextAlign.Center,
        )
    }
}

private fun senderDisplayName(data: WechatData, chat: WxChat, message: WxMessage): String =
    when {
        message.senderId == WX_ME -> data.userInfo.nickname
        message.senderId.isNotBlank() -> data.contact(message.senderId)?.displayName() ?: message.senderName
        else -> message.senderName.ifBlank { "?" }
    }

@Composable
private fun WxMessageAvatar(data: WechatData, chat: WxChat, message: WxMessage) {
    WxContactAvatar(data = data, contactId = message.senderId, size = WxDim.AVATAR_MESSAGE.dp)
}

/** 气泡正文的最大宽：屏宽（减去两侧头像与间距）× 72%。 */
@Composable
private fun bubbleMaxWidth(): androidx.compose.ui.unit.Dp {
    val screenWidth = LocalConfiguration.current.screenWidthDp
    return ((screenWidth - 24).dp) * 0.72f
}

/**
 * 气泡内文内边距：正文 12dp，尾巴一侧再加 6dp（尾巴贴在主体外，12dp 的 padding 落在
 * 整个气泡上，尾巴侧实际只剩 6dp）。
 */
private fun bubbleInset(mine: Boolean, horizontal: androidx.compose.ui.unit.Dp, vertical: androidx.compose.ui.unit.Dp) =
    androidx.compose.foundation.layout.PaddingValues(
        start = horizontal + (if (!mine) WxDim.BUBBLE_TAIL.dp else 0.dp),
        top = vertical,
        end = horizontal + (if (mine) WxDim.BUBBLE_TAIL.dp else 0.dp),
        bottom = vertical,
    )

/** 纯 emoji（无文字数字、不超过 4 个）：按正版习惯放大字号、收紧内边距。 */
private fun isEmojiOnly(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.length > 8) return false
    return trimmed.all { !it.isLetterOrDigit() }
}

/**
 * 文本气泡。带内心描写（[inner] 非空）时默认只显示说出口的话，下面一行灰色「内心」折叠标记；
 * 点气泡展开——虚线之下是没说出口的那句话（淡色斜体），再点收起。长按菜单、多选不受影响。
 */
@Composable
private fun WechatTextBubble(text: String, inner: String, mine: Boolean, expanded: Boolean, onToggleInner: () -> Unit) {
    val emojiOnly = inner.isBlank() && isEmojiOnly(text)
    val hasInner = inner.isNotBlank()
    Box(
        modifier = Modifier
            .widthIn(max = bubbleMaxWidth())
            .clickable(enabled = hasInner, onClick = onToggleInner)
            .background(if (mine) Wx.bubbleMine else Wx.bg2, remember(mine) { wxBubbleShape(mine) })
            .padding(bubbleInset(mine, 12.dp, if (emojiOnly) 5.dp else 9.dp)),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(Modifier.animateContentSize(animationSpec = tween(180))) {
            Text(
                text,
                fontSize = if (emojiOnly) 28.sp else WxDim.BUBBLE_TEXT.sp,
                lineHeight = if (emojiOnly) 32.sp else 22.sp,
                color = Wx.fg0,
                style = androidx.compose.ui.text.TextStyle(
                    platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                ),
            )
            if (hasInner) {
                val ink = Wx.fg0.copy(alpha = 0.45f)
                if (expanded) {
                    Spacer(Modifier.height(6.dp))
                    WxDashedDivider(ink.copy(alpha = 0.5f))
                    Spacer(Modifier.height(6.dp))
                    Text(
                        inner,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        fontStyle = FontStyle.Italic,
                        color = Wx.fg0.copy(alpha = 0.6f),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(stringResource(R.string.wx_inner_collapse), fontSize = 11.sp, color = ink)
                } else {
                    Spacer(Modifier.height(5.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WxIcon(WxIcInner, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.wx_inner_label), fontSize = 12.sp, color = ink)
                    }
                }
            }
        }
    }
}

/** 1dp 虚线：内心描写展开态与说出口的话之间的分隔。 */
@Composable
private fun WxDashedDivider(color: Color) {
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(1.dp)) {
        drawLine(
            color = color,
            start = androidx.compose.ui.geometry.Offset(0f, size.height / 2),
            end = androidx.compose.ui.geometry.Offset(size.width, size.height / 2),
            strokeWidth = size.height,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                floatArrayOf(3.dp.toPx(), 3.dp.toPx()),
            ),
        )
    }
}

/** 对方侧头像：单聊用联系人头像，群聊用群盒子（群成员谁在打字模型没说，不指名）。 */
@Composable
private fun WechatTypingRow(data: WechatData, chat: WxChat) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (chat.type == WX_CHAT_GROUP) {
            WxAvatarBox(data = data, chat = chat, size = WxDim.AVATAR_MESSAGE.dp)
        } else {
            WxContactAvatar(data = data, contactId = chat.contactId, size = WxDim.AVATAR_MESSAGE.dp)
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .background(Wx.bg2, remember { wxBubbleShape(mine = false) })
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                val wave = rememberInfiniteTransition(label = "typing")
                val progress by wave.animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing)),
                    label = "typing-wave",
                )
                for (dot in 0..2) {
                    // 一条 0→1 的波扫过三个点：点 i 在波峰处最实，其余半透明。
                    val phase = (progress * 3f - dot).coerceIn(0f, 1f)
                    val alpha = 0.3f + 0.7f * (1f - kotlin.math.abs(phase * 2f - 1f))
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Wx.fg2.copy(alpha = alpha))
                    )
                }
            }
        }
    }
}

@Composable
private fun WechatMediaBubble(
    message: WxMessage,
    dataRoot: File,
    onMediaClick: (MediaRecord) -> Unit,
    onRetryMedia: () -> Unit,
) {
    // 宽度固定 180dp，高度按图片真实比例自适应（读不出比例时退回原来的 180×140）。
    val width = 180.dp
    val height = 140.dp
    // 文字气泡的可见主体比布局列缩进一个尾巴的宽度（尾巴凸向头像），图片贴列边就显得偏左；
    // 尾巴一侧补同样的缩进，图片外缘与白气泡的外缘对齐。
    val mine = message.senderId == WX_ME
    val alignWithBubbles = Modifier.padding(
        start = if (!mine) WxDim.BUBBLE_TAIL.dp else 0.dp,
        end = if (mine) WxDim.BUBBLE_TAIL.dp else 0.dp,
    )
    Box(alignWithBubbles) {
        when (message.mediaStatus) {
            WX_MEDIA_DONE -> {
                val file = remember(message.mediaPath) { File(dataRoot, message.mediaPath) }
                if (message.type == WX_MSG_VIDEO) {
                    // 视频是封面 + ▶，封面不随比例变高。
                    WxMediaSlot(width, height, message.declare, onOpen = { onMediaClick(message.toMediaRecord()) }) {
                    val poster = message.posterPath.takeIf { it.isNotBlank() }?.let { File(dataRoot, it) }
                    if (poster != null && poster.isFile) {
                        SubcomposeAsyncImage(
                            model = poster,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(Modifier.fillMaxSize().background(Wx.videoPosterBg))
                    }
                    Text(
                        "▶",
                        color = Color.White,
                        fontSize = 32.sp,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            } else {
                WxMediaSlot(
                    width, height, message.declare,
                    onOpen = { onMediaClick(message.toMediaRecord()) },
                    adaptTo = file,
                ) {
                    SubcomposeAsyncImage(
                        model = file,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        // 图没生成出来，简述还能告诉用户这本该是一张什么图（角标原地看）。
        WX_MEDIA_ERROR -> WxMediaSlot(width, height, message.declare, onOpen = onRetryMedia) {
            Column(
                modifier = Modifier.fillMaxSize().background(Wx.bg1).padding(8.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                WxIcon(WxIcRefresh, contentDescription = null, tint = Wx.fg1)
                Text(
                    stringResource(R.string.wx_media_failed),
                    fontSize = 12.sp,
                    color = Wx.fg1,
                )
            }
        }
        else -> Box(
            modifier = Modifier.size(width, height).wxMediaFrame().background(Wx.bg1),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = if (message.mediaStatus == WX_MEDIA_GENERATING) Wx.brand else Wx.fg2,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(
                        if (message.mediaStatus == WX_MEDIA_GENERATING) R.string.wx_media_generating
                        else R.string.wx_media_queued
                    ),
                    fontSize = 11.sp,
                    color = Wx.fg1,
                )
            }
        }
        }
    }
}

// ----------------------------------------------------------------------
// Typed bubbles: voice, red packet, transfer, location, quote
// ----------------------------------------------------------------------

/** The text bubble's shape, for the bubbles composed of several parts. */
@Composable
private fun WxBubble(mine: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .widthIn(max = bubbleMaxWidth())
            .background(if (mine) Wx.bubbleMine else Wx.bg2, remember(mine) { wxBubbleShape(mine) })
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(bubbleInset(mine, 12.dp, 9.dp)),
        content = content,
    )
}

/**
 * Voice message. There is no speech synthesis in the app, so the bubble cannot play anything:
 * it shows a length (derived from the words) and tapping it reveals what was said, like
 * WeChat's "voice to text".
 */
@Composable
private fun WxVoiceBubble(message: WxMessage, mine: Boolean) {
    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
    // The bar's width encodes the duration. The revealed transcript sits below it and widens
    // the bubble up to the text limit — wrapping inside the bar's width turned it into a
    // narrow column with the icon drawn over the first line. The bar itself keeps its fixed
    // width (a fillMaxWidth row here would stretch the whole bubble to the limit).
    val barWidth = (60 + 6 * message.durationSec).dp.coerceIn(60.dp, 160.dp)
    Column(
        modifier = Modifier
            .widthIn(min = barWidth, max = bubbleMaxWidth())
            .background(if (mine) Wx.bubbleMine else Wx.bg2, remember(mine) { wxBubbleShape(mine) })
            .clickable { expanded = !expanded }
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
            modifier = Modifier
                .width(barWidth)
                .align(if (mine) Alignment.End else Alignment.Start),
        ) {
            if (mine) {
                Text("${message.durationSec}″", fontSize = 17.sp, color = Wx.fg0)
                Spacer(Modifier.width(4.dp))
            }
            WxIcon(
                WxIcVoice,
                contentDescription = null,
                tint = Wx.fg0,
                // 「我」的声波图标镜像翻转，指向气泡内侧。
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer(scaleX = if (mine) -1f else 1f),
            )
            if (!mine) {
                Spacer(Modifier.width(4.dp))
                Text("${message.durationSec}″", fontSize = 17.sp, color = Wx.fg0)
            }
        }
        if (expanded && message.text.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(message.text, fontSize = 14.sp, lineHeight = 20.sp, color = Wx.fg0)
        }
    }
}

/** Red packet: orange envelope. The amount only shows after it has been opened. */
@Composable
private fun WxRedpacketBubble(message: WxMessage, mine: Boolean, onClaim: () -> Unit) {
    val opened = message.actionState == WX_ACTION_CLAIMED
    Column(
        modifier = Modifier
            .width(200.dp)
            .shadow(1.dp, RoundedCornerShape(WxDim.BUTTON_CORNER.dp))
            .background(
                Brush.horizontalGradient(listOf(Wx.redpacketTop, Wx.redpacketBottom)),
                RoundedCornerShape(WxDim.BUTTON_CORNER.dp),
            )
            .clickable(enabled = !mine && !opened, onClick = onClaim)
            .padding(14.dp),
    ) {
        Text(
            message.note.ifBlank { stringResource(R.string.wx_redpacket_default_note) },
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(22.dp))
        Text(
            if (mine || opened) stringResource(R.string.wx_redpacket_opened_amount, message.amount.ifBlank { "?" })
            else stringResource(R.string.wx_redpacket_open),
            color = Color.White,
            fontSize = 12.sp,
        )
    }
}

/** Transfer: yellow card with the amount. The recipient accepts or returns it once. */
@Composable
private fun WxTransferBubble(message: WxMessage, mine: Boolean, onAnswer: (Boolean) -> Unit) {
    Column(
        modifier = Modifier
            .width(230.dp)
            .shadow(1.dp, RoundedCornerShape(WxDim.BUTTON_CORNER.dp))
            .background(Wx.transferBg, RoundedCornerShape(WxDim.BUTTON_CORNER.dp))
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .padding(top = 1.dp)
                    .size(34.dp)
                    .background(Wx.transferCoin, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("¥", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("¥${message.amount.ifBlank { "?" }}", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Wx.fg0)
                Text(
                    if (message.targetName.isBlank()) stringResource(R.string.wx_transfer_to_you)
                    else stringResource(R.string.wx_transfer_to, message.targetName),
                    fontSize = 11.sp,
                    color = Wx.transferInk,
                )
                if (message.note.isNotBlank()) {
                    Text(message.note, fontSize = 11.sp, color = Wx.transferInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        // Only a transfer made out to the user waits for an answer: one the user sent, or one
        // addressed to somebody else in a group, is simply shown.
        if (!mine && message.targetName.isBlank() && message.actionState.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.transferDivider))
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.wx_transfer_return),
                    fontSize = 13.sp,
                    color = Wx.transferInk,
                    modifier = Modifier.clickable { onAnswer(false) },
                )
                Text(
                    stringResource(R.string.wx_transfer_accept),
                    fontSize = 13.sp,
                    color = Wx.transferInk,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { onAnswer(true) },
                )
            }
        } else if (message.actionState == WX_ACTION_ACCEPTED || message.actionState == WX_ACTION_RETURNED) {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(if (message.actionState == WX_ACTION_ACCEPTED) R.string.wx_transfer_accepted else R.string.wx_transfer_returned),
                fontSize = 13.sp,
                color = Wx.transferInk,
            )
        }
    }
}

/** Shared location: place and address. Tapping hands the address to a maps app. */
@Composable
private fun WxLocationBubble(message: WxMessage, mine: Boolean) {
    val context = LocalContext.current
    val noMap = stringResource(R.string.wx_location_no_app)
    WxBubble(
        mine,
        modifier = Modifier.width(230.dp),
        onClick = {
            val query = listOf(message.targetName, message.note).filter { it.isNotBlank() }.joinToString(" ")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(query)))
            if (intent.resolveActivity(context.packageManager) == null) {
                Toast.makeText(context, noMap, Toast.LENGTH_SHORT).show()
            } else {
                context.startActivity(intent)
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WxIcon(WxIcLocation, contentDescription = null, tint = Wx.brand, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    message.targetName.ifBlank { message.note },
                    fontSize = 17.sp,
                    lineHeight = 24.sp,
                    color = Wx.fg0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (message.targetName.isNotBlank() && message.note.isNotBlank()) {
                    Text(message.note, fontSize = 12.sp, color = Wx.fg1, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.wx_location_view), fontSize = 11.sp, color = Wx.fg1)
    }
}

/** Reply to an earlier message: the quoted line on top, the answer right below it. */
@Composable
private fun WxQuoteBubble(data: WechatData, message: WxMessage, mine: Boolean, onJump: () -> Unit) {
    val quotedName = message.quoteSenderName.ifBlank {
        when {
            message.quoteSenderId == WX_ME -> data.userInfo.nickname
            message.quoteSenderId.isNotBlank() -> data.contact(message.quoteSenderId)?.displayName() ?: "?"
            else -> "?"
        }
    }
    // Both parts take the width of the wider one, so the header sits flush on the reply.
    Column(
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
        modifier = Modifier.widthIn(max = bubbleMaxWidth()).width(IntrinsicSize.Max),
    ) {
        val hasQuote = message.quoteText.isNotBlank()
        if (hasQuote) {
            Text(
                "$quotedName: ${message.quoteText}",
                fontSize = 12.sp,
                color = Wx.fg1,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Wx.bg1, RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                    .clickable(onClick = onJump)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        Text(
            message.text,
            fontSize = WxDim.BUBBLE_TEXT.sp,
            lineHeight = 22.sp,
            color = Wx.fg0,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (mine) Wx.bubbleMine else Wx.bg2,
                    remember(mine, hasQuote) { quoteTailShape(mine, hasQuote) },
                )
                .padding(bubbleInset(mine, 12.dp, 9.dp)),
        )
    }
}

/** 引用气泡的尾巴：上半截被引用条压住，只有下半截是圆角；mine 时右侧带尾巴。 */
private fun quoteTailShape(mine: Boolean, hasQuote: Boolean): androidx.compose.ui.graphics.Shape =
    if (hasQuote) {
        androidx.compose.foundation.shape.RoundedCornerShape(
            topStart = 0.dp, topEnd = 0.dp, bottomStart = WxDim.BUBBLE_CORNER.dp, bottomEnd = WxDim.BUBBLE_CORNER.dp,
        )
    } else {
        wxBubbleShape(mine)
    }

/** Synthesize a lightbox record from a phone message (same viewer as the chat floors). */
private fun WxMessage.toMediaRecord(): MediaRecord = MediaRecord(
    id = id,
    sessionId = "",
    messageId = id,
    occurrence = 0,
    promptHash = "",
    // The viewer shows and copies the prompt itself, not the tag around it.
    rawPrompt = WechatPromptKit.mediaPrompt(text).ifBlank { text },
    status = app.tellev.core.media.MediaGenStatus.DONE,
    relativePath = mediaPath,
    mediaType = if (type == WX_MSG_VIDEO) app.tellev.core.media.MEDIA_TYPE_VIDEO else app.tellev.core.media.MEDIA_TYPE_IMAGE,
    format = mediaFormat,
    posterPath = posterPath.takeIf { it.isNotBlank() },
    // 简述在气泡的图片位上原地看（「简述」角标），大图查看器里不再重复。
    declare = null,
)
