package app.tellev.feature.wechat.greeting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.WxDialog
import app.tellev.feature.wechat.WxInputBar
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.WxTextField
import app.tellev.feature.wechat.WxTopBar

/**
 * 打招呼临时会话窗口（M5；设计纪要 §5 / §15.4）。由附近的人页（M4）在 WxSlideOver 里推入；
 * 半临时会话——不进主聊天列表、不挂未读角标、无朋友圈 / 红包 / 转账 / 语音视频通话 / 通讯录
 * 功能。消息类型支持 文字 / 语音（占位）/ 图片（占位）；顶栏「加好友」发申请走 AI 裁决，
 * 同意后转正成正式联系人并回退到附近页。
 */
@Composable
internal fun WxGreetingWindow(
    viewModel: WechatViewModel,
    personId: String,
    onBack: () -> Unit,
) {
    val data by viewModel.data.collectAsState()
    val busy by viewModel.greetingModule.busy.collectAsState()
    val friendDenied by viewModel.greetingModule.friendDenied.collectAsState()
    val notice by viewModel.greetingModule.notice.collectAsState()
    val person = data.nearbyPeople.firstOrNull { it.id == personId }
    val chat = data.greetingChats.firstOrNull { it.personId == personId }
    val promoted = person?.promotedContactId != null

    var draft by remember { mutableStateOf("") }
    var openers by remember { mutableStateOf<List<String>>(emptyList()) }
    var showFriendDialog by remember { mutableStateOf(false) }

    // 输入禁用：对方结束了（或兜底：已转正）；被拒说明行只是提示，加好友按钮仍在顶栏。
    val inputEnabled = !busy && chat?.ended != true && !promoted
    val messages = chat?.messages.orEmpty()
    val listState = rememberLazyListState()
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.scrollToItem(messages.size - 1)
    }

    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        WxTopBar(
            title = person?.name.orEmpty().ifBlank { stringResource(R.string.wx_hi_title) },
            subtitle = stringResource(R.string.wx_hi_subtitle),
            onBack = onBack,
            actions = {
                if (!promoted) {
                    WxTextButton(
                        text = stringResource(R.string.wx_hi_add_friend),
                        onClick = { showFriendDialog = true },
                    )
                }
            },
        )
        if (promoted) {
            WxNoteLine(stringResource(R.string.wx_hi_promoted_note))
        } else if (chat?.ended == true) {
            WxNoteLine(stringResource(R.string.wx_hi_ended_note))
        } else if (friendDenied != null) {
            WxNoteLine(friendDenied.orEmpty())
        }
        Box(Modifier.fillMaxSize().weight(1f)) {
            if (messages.isEmpty()) {
                WxEmptyHint()
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(messages, key = { it.id }) { message ->
                        WxGreetingBubble(
                            message = message,
                            personName = person?.name.orEmpty(),
                            myName = data.userInfo.nickname.ifBlank { "User" },
                        )
                    }
                }
            }
        }
        if (openers.isNotEmpty()) {
            WxOpenerChips(
                openers = openers,
                onPick = { draft = it },
                onClear = { openers = emptyList() },
            )
        }
        WxInputBar(
            value = draft,
            onValueChange = { draft = it },
            enabled = inputEnabled,
            placeholder = stringResource(
                if (inputEnabled) R.string.wx_hi_input_hint else R.string.wx_hi_input_disabled,
            ),
            sendLabel = stringResource(R.string.wx_send),
            onSend = {
                val text = draft.trim()
                if (text.isEmpty()) return@WxInputBar
                draft = ""
                openers = emptyList()
                viewModel.greetingModule.sendGreetingMessage(personId, text)
            },
            // 打招呼会话本期只收文字：收到的语音 / 图片气泡只做展示占位。
            onVoiceTap = {},
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Wx.bg0)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            WxTextButton(
                text = stringResource(
                    if (busy) R.string.wx_hi_openers_loading else R.string.wx_hi_openers_button,
                ),
                onClick = {
                    if (busy) return@WxTextButton
                    viewModel.greetingModule.aiOpeners(personId) { loaded -> openers = loaded }
                },
            )
        }
    }

    if (showFriendDialog && person != null) {
        WxFriendRequestDialog(
            onDismiss = { showFriendDialog = false },
            onConfirm = { verify ->
                showFriendDialog = false
                viewModel.greetingModule.requestFriend(personId, verify)
            },
        )
    }

    // 转正成功的一次性提示：确认后回退到附近页（那里能看到新联系人）。
    notice?.let { text ->
        WxDialog(
            onDismiss = {
                viewModel.greetingModule.clearNotice()
                onBack()
            },
            title = stringResource(R.string.wx_hi_promoted_title),
            text = text,
            confirmText = stringResource(R.string.wx_ok),
            onConfirm = {
                viewModel.greetingModule.clearNotice()
                onBack()
            },
        )
    }
}

/** 一行灰色说明（被拒 / 已结束 / 已转正）。 */
@Composable
private fun WxNoteLine(text: String) {
    Box(Modifier.fillMaxWidth().background(Wx.bg1)) {
        Text(
            text,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = Wx.fg1,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/** 没有消息时的占位（对方主动敲门时消息已在记录里，进来直接看得到）。 */
@Composable
private fun WxEmptyHint() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.wx_hi_empty_hint), fontSize = 14.sp, color = Wx.fg1)
    }
}

/** 「AI 帮我想开场白」的 chip 行：点选回填输入框，「×」清掉。 */
@Composable
private fun WxOpenerChips(openers: List<String>, onPick: (String) -> Unit, onClear: () -> Unit) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().background(Wx.bg0),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Box(
                modifier = Modifier
                    .background(Wx.bg1, RoundedCornerShape(6.dp))
                    .clickable(onClick = onClear)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text("×", fontSize = 14.sp, color = Wx.fg1)
            }
        }
        items(openers.size) { index ->
            Box(
                modifier = Modifier
                    .background(Wx.bg1, RoundedCornerShape(6.dp))
                    .clickable(onClick = { onPick(openers[index]) })
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .widthIn(max = 260.dp),
            ) {
                Text(openers[index], fontSize = 13.sp, lineHeight = 18.sp, color = Wx.fg0)
            }
        }
    }
}

/** 申请加好友弹层：验证语可空，确认交给 AI 裁决。 */
@Composable
private fun WxFriendRequestDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var verify by remember { mutableStateOf("") }
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_hi_add_friend),
        text = stringResource(R.string.wx_hi_add_friend_text),
        confirmText = stringResource(R.string.wx_hi_add_friend_confirm),
        onConfirm = { onConfirm(verify.trim()) },
        dismissText = stringResource(R.string.wx_cancel),
        content = {
            WxTextField(
                value = verify,
                onValueChange = { verify = it },
                placeholder = stringResource(R.string.wx_hi_verify_hint),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
        },
    )
}
