package app.tellev.feature.wechat.greeting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.NearbyChatStore
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MSG_VOICE
import app.tellev.core.wechat.wxTimeKnown
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.WxDialog
import app.tellev.feature.wechat.ChatExtras
import app.tellev.feature.wechat.WechatChatWindow
import app.tellev.feature.wechat.WxIcAddFriends
import app.tellev.feature.wechat.WxIcon
import app.tellev.feature.wechat.WxInputBar
import app.tellev.feature.wechat.WxNoticeBar
import app.tellev.feature.wechat.nearby.WxNearbyProfileSheet
import app.tellev.feature.wechat.nearby.wxNearbyTagState
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.WxTextField
import app.tellev.feature.wechat.WxTopBar
import app.tellev.feature.wechat.formatPhoneClockWithWeekday

/**
 * 陌生人临时会话窗口：与正式聊天**同一套** [WechatChatWindow]，差异全部走 [ChatExtras]
 * （顶栏「加好友」、输入上方说明行、关掉联系人功能；发送走打招呼模块只落库，「生成回复」
 * /「重新生成」由打招呼模块按攒下的消息取一轮——与正式聊天同节奏）。
 * 数据仍是同一条 `chats` 里的临时会话（`nearbyPersonId` 标记），转正后原地变正式私聊。
 */
@Composable
internal fun WxGreetingWindow(
    viewModel: WechatViewModel,
    personId: String,
    onBack: () -> Unit,
    /** ⋯ 菜单「剧情分支」出口：转交宿主打开分支创建页（陌生人临时会话也能开分支）。
     *  不给默认值——漏传 = 菜单点了没反应（WechatChatWindow 同款教训）。 */
    onOpenStoryBranch: (String, String) -> Unit,
    /** 「剧情分支进行中」横幅「查看」出口：转交宿主打开指定分支窗口（不进创建页）。 */
    onOpenBranchWindow: (String) -> Unit,
    /** 位置气泡点击（2026-12-30）：已规划地点 → 宿主打开/聚焦地图（同正式聊天回调签名）。 */
    onOpenLocationInMap: (String, String, String?) -> Unit,
    /** 位置提示弹窗「去地图」出口：宿主裸开地图（不聚焦）。 */
    onOpenChatMap: () -> Unit,
) {
    val data by viewModel.data.collectAsState()
    val timeSync by viewModel.timeSync.collectAsState()
    val friendDenied by viewModel.greetingModule.friendDenied.collectAsState()
    val notice by viewModel.greetingModule.notice.collectAsState()
    val friendBusy by viewModel.greetingModule.friendBusy.collectAsState()
    val busyChats by viewModel.busyChats.collectAsState()
    val person = data.nearbyPeople.firstOrNull { it.id == personId }
    val promoted = person?.promotedContactId != null
    val chat = NearbyChatStore.chat(data, personId)
    val greeting = NearbyChatStore.view(data, personId)
    val ended = greeting?.ended == true
    val incomingFriendRequest = greeting?.pendingFriendRequest == true && !promoted
    var showFriendDialog by remember { mutableStateOf(false) }
    // 点对方头像 → 档案面板（与附近页 / 地图同一个面板；打开即算看过，「新人」标记熄灭）。
    var profileOpen by rememberSaveable { mutableStateOf(false) }

    // 顶栏副标题（2026-12-28）：「临时会话」标记 + 微信时间与星期；时间未同步时只留标记
    // （这里没有正文会话可同步，点了也没处可设）。星期由毫秒现算，不落任何存档。
    val tempChatSubtitle = if (
        timeSync.state != WechatViewModel.TimeSyncState.UNSYNCED && wxTimeKnown(timeSync.clockMillis)
    ) {
        stringResource(R.string.wx_hi_subtitle_time, formatPhoneClockWithWeekday(timeSync.clockMillis))
    } else {
        stringResource(R.string.wx_hi_subtitle)
    }

    // 空会话先建出来（窗口按 chat 渲染；发送落库 / 已读游标都依赖它）。
    LaunchedEffect(personId) {
        if (person != null && person.promotedContactId == null) viewModel.ensureNearbyChat(personId)
    }
    // 进了会话 / 新消息落下 = 已读：地图徽章熄灭、回复按钮角标清零。
    LaunchedEffect(personId, greeting?.messages?.size) { viewModel.greetingModule.markKnockSeen(personId) }
    LaunchedEffect(profileOpen) { if (profileOpen) viewModel.nearbyModule.markNearbyPersonSeen(personId) }

    if (chat == null) {
        // ensureNearbyChat 是异步的：第一帧先画空壳，避免闪到别的会话。
        Column(Modifier.fillMaxSize().background(Wx.bg0)) {
            WxTopBar(
                title = person?.name.orEmpty().ifBlank { stringResource(R.string.wx_hi_title) },
                subtitle = tempChatSubtitle,
                onBack = onBack,
            )
            Box(Modifier.fillMaxSize().weight(1f)) { WxEmptyHint() }
        }
    } else {
        WechatChatWindow(
            viewModel = viewModel,
            data = data,
            chat = chat,
            // 加好友裁决期间也转圈（输入框 / 生成回复照常可用，两者互不阻塞）。
            generating = busyChats.containsKey(chat.id) || friendBusy,
            onBack = onBack,
            onOpenStoryBranch = onOpenStoryBranch,
            onOpenBranchWindow = onOpenBranchWindow,
            onOpenLocationInMap = onOpenLocationInMap,
            onOpenChatMap = onOpenChatMap,
            extras = ChatExtras(
                subtitle = { tempChatSubtitle },
                topActions = {
                    if (!promoted && person != null) {
                        // 图标式「加好友」：比文字按钮轻，和顶栏其他图标同规格。
                        androidx.compose.material3.IconButton(
                            onClick = { showFriendDialog = true },
                            enabled = !friendBusy,
                        ) {
                            WxIcon(
                                WxIcAddFriends,
                                contentDescription = stringResource(R.string.wx_hi_add_friend),
                                tint = Wx.fg0,
                            )
                        }
                    }
                },
                // 陌生人没有联系人资料页：点对方头像开附近档案面板（此前点了没反应）。
                onAvatarTap = if (promoted) {
                    null
                } else {
                    { target -> if (target.senderId != WX_ME) profileOpen = true }
                },
                aboveInput = {
                    when {
                        promoted -> WxNoteLine(stringResource(R.string.wx_hi_promoted_note))
                        ended -> WxNoteLine(stringResource(R.string.wx_hi_ended_note))
                        friendDenied != null -> WxNoteLine(friendDenied.orEmpty())
                    }
                    },
                emptyState = { WxEmptyHint() },
                // 发送只落库（生成中也能继续发）；「生成回复」按钮统一触发一轮（含引用内容）。
                sendText = { text, quote ->
                    viewModel.greetingModule.sendGreetingMessage(personId, text.trim(), quote = quote)
                },
                sendVoice = { text ->
                    viewModel.greetingModule.sendGreetingMessage(personId, text, WX_MSG_VOICE)
                },
                autoReply = false,
                generateReply = { viewModel.greetingModule.generateGreetingReply(personId) },
                regenerateReply = { ids -> viewModel.greetingModule.regenerateGreetingReply(personId, ids, chat.id) },
                contactFeatures = false,
                inputEnabled = !ended && !promoted,
            ),
        )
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

    // 对方的完整档案面板（盖在会话之上；关掉回到会话）。
    if (profileOpen && person != null) {
        androidx.activity.compose.BackHandler(enabled = true) { profileOpen = false }
        WxNearbyProfileSheet(
            person = person,
            // 显示兜底（2026-12-28）：档案没地点时，已关联联系人回落 contactDefaults 作息。
            placeName = app.tellev.core.wechat.WechatRoutine.displayNearbyPlaceName(data, person, data.nowMillis),
            tags = app.tellev.feature.wechat.nearby.wxNearbyTagState(data, person),
            knockReason = greeting?.knockReason.orEmpty(),
            knockFallback = greeting?.knockFallback == true,
            onDismiss = { profileOpen = false },
            onGreet = { profileOpen = false },
        )
    }

    // 对方主动加你为好友：同意 → 原地转正；婉拒 → 标记处理过，之后不再提。
    if (incomingFriendRequest) {
        WxDialog(
            onDismiss = {},
            title = stringResource(R.string.wx_hi_incoming_title, person?.name.orEmpty()),
            text = greeting?.friendRequestReason.orEmpty()
                .ifBlank { stringResource(R.string.wx_hi_incoming_text_no_reason) },
            confirmText = stringResource(R.string.wx_hi_incoming_accept),
            onConfirm = { viewModel.greetingModule.acceptIncomingFriendRequest(personId) },
            dismissText = stringResource(R.string.wx_hi_incoming_decline),
            onDismissConfirm = { viewModel.greetingModule.rejectIncomingFriendRequest(personId) },
        )
    }

    // 好友申请结果的一次性提示（同意 / 婉拒都有）：转正后回退到附近页，婉拒留在会话里。
    notice?.let { text ->
        val dismissNotice = {
            viewModel.greetingModule.clearNotice()
            if (promoted) onBack()
        }
        WxDialog(
            onDismiss = dismissNotice,
            title = stringResource(R.string.wx_hi_friend_notice_title),
            text = text,
            confirmText = stringResource(R.string.wx_ok),
            onConfirm = dismissNotice,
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
