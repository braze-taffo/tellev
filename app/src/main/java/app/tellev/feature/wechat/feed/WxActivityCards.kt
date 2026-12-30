package app.tellev.feature.wechat.feed

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import app.tellev.feature.wechat.WxDim

/**
 * 活动区的卡片与小组件（M6；设计纪要 §9；2026-12-25 卡片化改版）：
 * 活动卡 = 圆角卡片 / 标题 + 状态标签 / 地点时间发起人 /
 * 报名进度（已报名 N/M + 百分比 + 细进度条）/ 按钮分级。
 */

/** 活动状态 → 本地化标签与颜色（2026-12-28：报名中但人已齐 → 「已满员」，不再误报报名中）。 */
@Composable
internal fun activityStatus(activity: WxActivity, full: Boolean): Pair<String, Color> =
    when {
        activity.status == WechatActivityOps.STATUS_LIVE ->
            stringResource(R.string.wx_activity_live_tag) to Wx.brand
        activity.status == WechatActivityOps.STATUS_ENDED ->
            stringResource(R.string.wx_activity_ended_tag) to Wx.fg2
        full -> stringResource(R.string.wx_activity_full_tag) to Wx.brand
        else -> stringResource(R.string.wx_activity_open_tag) to Wx.orange
    }

/** 活动卡（按钮回调由页面层接模块动作；参数顺序固定，全部显式传）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WxActivityCard(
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
    /** 整卡点击 → 活动详情页（成员头像行同走这里，按钮各自吃掉点击不冒泡）。 */
    onOpenDetail: () -> Unit = {},
    /** 卡上成员名单（发起人 / 我 / 参与者，展示序）；点头像回调 [onMember]。 */
    members: List<WxActivityMember> = emptyList(),
    onMember: (WxActivityMember) -> Unit = {},
    /** 这张卡的建群请求正在跑：按钮置灰、显示「建群中…」，点过就有反馈。 */
    building: Boolean = false,
    /** 「分支」按钮（2026-12-28）：群已建且还没建过对应分支才由页面层传非空（null = 不显示）。 */
    onOpenBranch: (() -> Unit)? = null,
) {
    // 2026-12-26：人数口径统一用 joinedCount（参与者 + 发起人/用户席位）；满员后召集置灰、
    // 建活动群改成实心绿底 + 呼吸闪烁（比灰描边醒目），点击建群后置灰到请求结束。
    val capacity = activity.maxPeople.coerceAtLeast(1)
    val joined = WechatActivityOps.joinedCount(activity)
    val full = joined >= capacity
    val (statusLabel, statusColor) = activityStatus(activity, full)
    val pct = (joined * 100 / capacity).coerceIn(0, 100)
    // 召集性别要求（2026-12-26）：发布时选的，显示在 meta 行让用户记得这次的要求。
    val genderText = genderRequirementText(activity)
    val guideBlink by rememberInfiniteTransition(label = "activity-full-guide").animateFloat(
        initialValue = 1f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "activity-full-guide-alpha",
    )
    Column(
        Modifier
            .fillMaxWidth()
            .background(Wx.bg2, RoundedCornerShape(14.dp))
            // 整卡可点进详情（2026-12-28）；下面按钮/头像各自消费点击，不会误触详情。
            .clickable(onClick = onOpenDetail)
            .padding(horizontal = 14.dp, vertical = 12.dp),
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
            genderText,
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
        // 报名进度（2026-12-25 / 口径 2026-12-26）：发起人 + 用户都算席位；进度条 + 百分比。
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.wx_activity_people_count, joined, capacity),
                fontSize = 12.sp,
                color = Wx.fg2,
                modifier = Modifier.weight(1f),
            )
            Text("$pct%", fontSize = 12.sp, color = Wx.brand)
        }
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(3.dp)
                .background(Wx.bg1, RoundedCornerShape(2.dp)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(pct / 100f)
                    .fillMaxHeight()
                    .background(Wx.brand, RoundedCornerShape(2.dp)),
            )
        }
        // 成员头像行（2026-12-28）：报名了谁一眼可见，空席位画虚线框；点头像直接看人。
        if (activity.status != WechatActivityOps.STATUS_ENDED && (members.isNotEmpty() || capacity - joined > 0)) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                members.forEach { member ->
                    Box(
                        Modifier
                            .size(30.dp)
                            .clickable(enabled = !member.gone) { onMember(member) },
                    ) {
                        MemberAvatar(member = member, size = 30.dp)
                    }
                }
                repeat((capacity - joined).coerceAtLeast(0)) {
                    Box(
                        Modifier
                            .size(30.dp)
                            .border(1.dp, Wx.line, RoundedCornerShape(WxDim.AVATAR_CORNER.dp)),
                    )
                }
            }
        }
        if (activity.status != WechatActivityOps.STATUS_ENDED) {
            Spacer(Modifier.height(10.dp))
            // 按钮分级（2026-12-25）：召集 / 去现场 = 实心绿主操作；手动选人 / 建活动群 = 灰描边；
            // 结束 = 红描边终止操作。标签在英文下更长，用 FlowRow 允许换行不溢出。
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (activity.groupId.isNotBlank()) {
                    // 群已建：状态标签 + 进群入口。2026-12-28 把「结束」挪到行首、「发消息」
                    // 垫底——结束原本正落在建群按钮的位置，建完群手一滑就误触终止活动。
                    EndPill(stringResource(R.string.wx_activity_end), onClick = onEnd)
                    Text(
                        stringResource(R.string.wx_activity_group_tag),
                        fontSize = 12.sp,
                        color = Wx.brand,
                        modifier = Modifier
                            .background(Wx.brand.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    if (activity.status == WechatActivityOps.STATUS_LIVE) {
                        ActivityPill(stringResource(R.string.wx_activity_onsite), primary = true, onClick = onOnsite)
                    }
                    ActivityPill(stringResource(R.string.wx_feed_message), primary = false, onClick = onOpenGroup)
                    onOpenBranch?.let {
                        ActivityPill(stringResource(R.string.wx_branch_entry_short), primary = false, onClick = it)
                    }
                } else {
                    // 满员后召集不可点（省一次白跑的 AI 请求）；建活动群在满员时呼吸闪烁引导。
                    ActivityPill(
                        stringResource(R.string.wx_activity_recruit),
                        primary = true,
                        enabled = !full,
                        onClick = onRecruit,
                    )
                    ActivityPill(stringResource(R.string.wx_activity_pick_manual), primary = false, onClick = onPick)
                    if (activity.participantIds.isNotEmpty()) {
                        // 三态：点过建群 = 置灰「建群中…」；满员 = 实心品牌绿 + 呼吸闪烁；
                        // 其余 = 灰描边。enabled=false 时 ActivityPill 自己挡住点击。
                        ActivityPill(
                            label = stringResource(
                                if (building) R.string.wx_activity_building_group
                                else R.string.wx_activity_build_group,
                            ),
                            primary = full && !building,
                            enabled = !building,
                            onClick = onBuildGroup,
                            modifier = if (full && !building) Modifier.alpha(guideBlink) else Modifier,
                        )
                    }
                    if (activity.status == WechatActivityOps.STATUS_LIVE) {
                        ActivityPill(stringResource(R.string.wx_activity_onsite), primary = true, onClick = onOnsite)
                    }
                    EndPill(stringResource(R.string.wx_activity_end), onClick = onEnd)
                }
            }
        }
    }
}

/** 活动卡按钮：主操作（召集 / 去现场）= 实心绿；次操作 = 深灰描边；禁用 = 灰字淡底。 */
@Composable
private fun ActivityPill(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Text(
        label,
        fontSize = 13.sp,
        color = when {
            !enabled -> Wx.fg2
            primary -> Color.White
            else -> Wx.fg1
        },
        maxLines = 1,
        modifier = modifier
            .then(
                when {
                    !enabled -> Modifier.background(Wx.bg1, RoundedCornerShape(8.dp))
                    primary -> Modifier.background(Wx.brand, RoundedCornerShape(8.dp))
                    else -> Modifier.border(1.dp, Wx.fg2.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                },
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** 终止操作：低饱和红描边，和主次操作明显分开。 */
@Composable
private fun EndPill(label: String, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 13.sp,
        color = Wx.red,
        maxLines = 1,
        modifier = Modifier
            .border(1.dp, Wx.red.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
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