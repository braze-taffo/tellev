package app.tellev.feature.wechat.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WechatActivityOps
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxActivity
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxTopBar
import app.tellev.feature.wechat.nearby.rememberNearbyAvatarFile
import app.tellev.feature.wechat.rememberWxAvatarFile

/**
 * 活动详情页（2026-12-28）：卡上点整卡推入。标题 / 状态 / 完整说明 / 地点时间 /
 * 报名进度 + 参与人头像卡片网格（发起人 / 我 / 已报名），点头像看人：
 * 有附近档案的开档案面板，纯好友联系人开联系人资料页（由页面层接线）。
 * 纯展示层：所有动作按钮仍留在活动卡上。
 */

/** 活动里一个人位的展示模型：附近档案 / 联系人 / 我 / 已注销，卡片头像行与详情网格共用。 */
internal data class WxActivityMember(
    val id: String,
    val name: String,
    val isHost: Boolean,
    val isMe: Boolean,
    /** 有附近档案的人（含已转正）：头像用档案图，点击开档案面板。 */
    val person: WxNearbyPerson?,
    /** 纯联系人（附近档案不在档）：点击开联系人资料页。 */
    val contact: WxContact?,
) {
    /** 已注销 / 删档的人：显示「已注销」，头像不可点。 */
    val gone: Boolean get() = person == null && contact == null && !isMe
}

private fun resolveMember(data: WechatData, id: String, isHost: Boolean): WxActivityMember {
    val person = data.nearbyPeople.firstOrNull { it.id == id }
    val contact = data.contact(id)
    // 显示名与群名单同口径：联系人优先（备注改名生效），附近人回落档案名。
    val name = contact?.displayName()?.takeIf { it.isNotBlank() } ?: person?.name.orEmpty()
    return WxActivityMember(id = id, name = name, isHost = isHost, isMe = false, person = person, contact = contact)
}

private fun meMember(data: WechatData, isHost: Boolean): WxActivityMember = WxActivityMember(
    id = WX_ME,
    name = data.userInfo.nickname,
    isHost = isHost,
    isMe = true,
    person = null,
    contact = null,
)

/**
 * 活动名单（展示序：发起人 → 我（非我发起时用户也占一席）→ 参与者，去重）。
 * 空席位不在名单里，由调用方按 `maxPeople - joinedCount` 画占位。
 */
internal fun activityMembers(data: WechatData, activity: WxActivity): List<WxActivityMember> =
    buildList {
        if (activity.organizerKind == WechatActivityOps.ORGANIZER_ME || activity.organizerId == WX_ME) {
            add(meMember(data, isHost = true))
        } else if (activity.organizerId.isNotBlank()) {
            add(resolveMember(data, activity.organizerId, isHost = true))
            add(meMember(data, isHost = false))
        }
        for (id in activity.participantIds) {
            if (none { it.id == id }) add(resolveMember(data, id, isHost = false))
        }
    }

/** 活动详情页。 */
@Composable
internal fun WxActivityDetailPage(
    data: WechatData,
    activity: WxActivity,
    onBack: () -> Unit,
    /** 点成员头像（[WxActivityMember.gone] 不会回调）。 */
    onMember: (WxActivityMember) -> Unit,
) {
    val capacity = activity.maxPeople.coerceAtLeast(1)
    val joined = WechatActivityOps.joinedCount(activity)
    val (statusLabel, statusColor) = activityStatus(activity, joined >= capacity)
    val members = activityMembers(data, activity)
    val openSeats = (capacity - joined).coerceAtLeast(0)
    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        WxTopBar(title = activity.title, onBack = onBack)
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    statusLabel,
                    fontSize = 12.sp,
                    color = statusColor,
                    modifier = Modifier
                        .background(statusColor.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (activity.description.isNotBlank()) {
                Text(
                    activity.description,
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    color = Wx.fg1,
                )
            }
            // 信息栏：地点 / 时间 / 性别要求 / 发起人，一行一项，比卡片上的压缩 meta 行易读。
            val place = activity.placeName.takeIf { it.isNotBlank() }
                ?.let { name -> data.map?.places?.firstOrNull { it.name == name }?.displayName ?: name }
            val genderText = genderRequirementText(activity)
            listOfNotNull(
                stringResource(R.string.wx_activity_place_label) to place,
                stringResource(R.string.wx_activity_time_label) to activityTimeText(data, activity).takeIf { it.isNotBlank() },
                stringResource(R.string.wx_activity_gender_label) to genderText,
            ).forEach { (label, value) ->
                if (!value.isNullOrBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, fontSize = 13.sp, color = Wx.fg2, modifier = Modifier.width(64.dp))
                        Text(value, fontSize = 14.sp, color = Wx.fg0, modifier = Modifier.weight(1f))
                    }
                }
            }
            // 报名进度（与活动卡同一口径）。
            val pct = (joined * 100 / capacity).coerceIn(0, 100)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.wx_activity_people_count, joined, capacity),
                    fontSize = 13.sp,
                    color = Wx.fg2,
                    modifier = Modifier.weight(1f),
                )
                Text("$pct%", fontSize = 13.sp, color = Wx.brand)
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(Wx.bg1, RoundedCornerShape(2.dp)),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(pct / 100f)
                        .fillMaxHeight()
                        .background(Wx.brand, RoundedCornerShape(2.dp)),
                )
            }
            // 参与名单：头像卡片网格（每行 3 个）+ 空席位占位。
            Text(
                stringResource(R.string.wx_activity_members_title),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = Wx.fg0,
            )
            val cells: List<WxActivityMember?> = members + List(openSeats) { null }
            cells.chunked(3).forEach { row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.forEach { member ->
                        Box(Modifier.weight(1f)) {
                            if (member == null) {
                                EmptySeatCell()
                            } else {
                                MemberCell(member, onClick = { onMember(member) })
                            }
                        }
                    }
                    // 末行不满 3 个时补空白占位，让前面的格子均分宽度。
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

/** 详情页里的一个成员格：大头像 + 名字 + 身份小标（发起人 / 我 / 已报名）。 */
@Composable
private fun MemberCell(member: WxActivityMember, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Wx.bg2, RoundedCornerShape(12.dp))
            .clickable(enabled = !member.gone, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MemberAvatar(member = member, size = 56.dp)
        Spacer(Modifier.height(6.dp))
        Text(
            member.name.ifBlank { stringResource(R.string.wx_feed_muted_note) },
            fontSize = 12.sp,
            color = if (member.gone) Wx.fg2 else Wx.fg0,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val roleLabel = when {
            member.isHost -> stringResource(R.string.wx_activity_role_host)
            member.isMe -> stringResource(R.string.wx_activity_role_me)
            else -> stringResource(R.string.wx_activity_role_joined)
        }
        Spacer(Modifier.height(2.dp))
        Text(
            roleLabel,
            fontSize = 10.sp,
            color = if (member.isHost) Wx.brand else Wx.fg2,
            modifier = Modifier
                .background(
                    (if (member.isHost) Wx.brand else Wx.fg2).copy(alpha = 0.10f),
                    RoundedCornerShape(4.dp),
                )
                .padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

/** 空席位：虚位灰圈。 */
@Composable
private fun EmptySeatCell() {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(56.dp)
                .border(1.dp, Wx.line, RoundedCornerShape(12.dp)),
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .size(width = 34.dp, height = 14.dp)
                .background(Wx.bg1, RoundedCornerShape(4.dp)),
        )
    }
}

/** 成员头像：附近档案图 → 联系人头像（卡上小头像与详情大头像共用）。 */
@Composable
internal fun MemberAvatar(member: WxActivityMember, size: Dp) {
    val file = member.person?.let { person -> rememberNearbyAvatarFile(person) }
        ?: member.contact?.let { contact -> rememberWxAvatarFile(contact) }
    WxAvatar(file = file, name = member.name, size = size)
}

/** 性别要求的一行说明（与卡片 meta 共用；不限返回 null 不显示）。 */
@Composable
internal fun genderRequirementText(activity: WxActivity): String? =
    when (WechatActivityOps.normalizeGenderFilter(activity.genderFilter)) {
        WechatActivityOps.GENDER_MALE_ONLY -> stringResource(R.string.wx_activity_gender_male)
        WechatActivityOps.GENDER_FEMALE_ONLY -> stringResource(R.string.wx_activity_gender_female)
        WechatActivityOps.GENDER_RATIO -> {
            val (male, female) = WechatActivityOps.genderRatio(activity)
            stringResource(R.string.wx_activity_gender_ratio_fmt, male, female)
        }
        else -> null
    }
