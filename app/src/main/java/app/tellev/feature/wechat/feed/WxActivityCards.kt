package app.tellev.feature.wechat.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.WechatActivityOps
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WxActivity
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.rememberWxAvatarFile

/**
 * 活动区的卡片与小组件（M6；设计纪要 §9）：
 * 活动卡 = 标题 / 状态标签 / 地点 / 时间 / 人数与参与者头像堆 / 按钮组
 * （召集 · 手动选人 · 建活动群 · 去现场 · 结束，按状态出现）。
 */

/** 活动状态 → 本地化标签与颜色。 */
@Composable
private fun activityStatus(activity: WxActivity): Pair<String, androidx.compose.ui.graphics.Color> =
    when (activity.status) {
        WechatActivityOps.STATUS_LIVE -> stringResource(R.string.wx_activity_live_tag) to Wx.brand
        WechatActivityOps.STATUS_ENDED -> stringResource(R.string.wx_activity_ended_tag) to Wx.fg2
        else -> stringResource(R.string.wx_activity_open_tag) to Wx.orange
    }

/** 活动卡（按钮回调由页面层接模块动作；参数顺序固定，全部显式传）。 */
@Composable
internal fun WxActivityCard(
    data: WechatData,
    activity: WxActivity,
    placeName: String,
    timeText: String,
    organizerName: String,
    onRecruit: () -> Unit,
    onPick: () -> Unit,
    onBuildGroup: () -> Unit,
    onOnsite: () -> Unit,
    onOpenGroup: () -> Unit,
    onEnd: () -> Unit,
) {
    val (statusLabel, statusColor) = activityStatus(activity)
    Column(
        Modifier
            .fillMaxWidth()
            .background(Wx.bg2)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                activity.title,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = Wx.fg0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                statusLabel,
                fontSize = 11.sp,
                color = statusColor,
                modifier = Modifier
                    .background(statusColor.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
        if (activity.description.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                activity.description,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Wx.fg1,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(6.dp))
        val meta = listOfNotNull(
            placeName.takeIf { it.isNotBlank() },
            timeText.takeIf { it.isNotBlank() },
            organizerName.takeIf { it.isNotBlank() },
        )
        if (meta.isNotEmpty()) {
            Text(
                meta.joinToString(" · "),
                fontSize = 12.sp,
                color = Wx.fg2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            ParticipantStack(data = data, activity = activity)
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(
                    R.string.wx_activity_people_count,
                    activity.participantIds.size + 1,
                    activity.maxPeople,
                ),
                fontSize = 12.sp,
                color = Wx.fg2,
            )
            Spacer(Modifier.weight(1f))
        }
        if (activity.status != WechatActivityOps.STATUS_ENDED) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (activity.groupId.isNotBlank()) {
                    // 群已建：状态标签 + 进群入口（打开活动群聊窗口）。
                    Text(
                        stringResource(R.string.wx_activity_group_tag),
                        fontSize = 12.sp,
                        color = Wx.brand,
                        modifier = Modifier
                            .background(Wx.brand.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    ActivityButton(stringResource(R.string.wx_feed_message), onOpenGroup)
                } else {
                    ActivityButton(stringResource(R.string.wx_activity_recruit), onRecruit)
                    ActivityButton(stringResource(R.string.wx_activity_pick_manual), onPick)
                    if (activity.participantIds.isNotEmpty()) {
                        ActivityButton(stringResource(R.string.wx_activity_build_group), onBuildGroup)
                    }
                }
                if (activity.status == WechatActivityOps.STATUS_LIVE) {
                    ActivityButton(stringResource(R.string.wx_activity_onsite), onOnsite, emphasized = true)
                }
                ActivityButton(stringResource(R.string.wx_activity_end), onEnd)
            }
        }
    }
}

/** 参与者头像堆（联系人 / 转正后的用头像文件，还没转正的用首字占位；最多叠 5 个）。 */
@Composable
private fun ParticipantStack(data: WechatData, activity: WxActivity) {
    Row {
        activity.participantIds.take(5).forEachIndexed { index, participantId ->
            val person = data.nearbyPeople.firstOrNull { it.id == participantId }
            val contact = data.contact(person?.promotedContactId ?: participantId)
            val file = rememberWxAvatarFile(contact)
            val name = contact?.displayName() ?: person?.name ?: participantId
            Box(
                Modifier
                    .padding(start = if (index == 0) 0.dp else (-6).dp)
                    .size(24.dp)
                    .background(Wx.bg2, CircleShape)
                    .padding(1.dp),
            ) {
                WxAvatar(file = file, name = name, size = 22.dp, corner = 11.dp)
            }
        }
    }
}

/** 活动卡上的小文字按钮（[emphasized] 的「去现场」用品牌色）。 */
@Composable
private fun ActivityButton(label: String, onClick: () -> Unit, emphasized: Boolean = false) {
    Text(
        label,
        fontSize = 13.sp,
        color = if (emphasized) Wx.brand else Wx.fg1,
        modifier = Modifier
            .background(
                (if (emphasized) Wx.brand else Wx.fg1).copy(alpha = 0.08f),
                RoundedCornerShape(6.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/** 活动时间（照会话列表的分级时间；跨天的活动日期一目了然）。 */
@Composable
internal fun activityTimeText(data: WechatData, activity: WxActivity): String =
    WechatTimeFormat.separator(
        millis = activity.startMillis,
        nowMillis = data.nowMillis,
        locale = java.util.Locale.getDefault(),
        yesterdayLabel = stringResource(R.string.wx_time_yesterday),
    )
