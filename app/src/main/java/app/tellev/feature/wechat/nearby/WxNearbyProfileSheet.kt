package app.tellev.feature.wechat.nearby

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.feature.chat.FullscreenImageViewer
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxGenderBadge
import app.tellev.feature.wechat.WxProfileFieldRow
import app.tellev.feature.wechat.WxSheetActionButton
import app.tellev.feature.wechat.WxTextButton
import coil.request.ImageRequest

/**
 * 附近的人的完整档案面板（地图卡片 / 附近页共用）：头像、性别、地点、心情近况，
 * 以及生成档案的每一栏（身份 / 外貌 / 身材 / 性格 / 说话方式 / 关系 / 背景 / 最近动态）。
 * 底部动作：未转正 = 打招呼（或回复）；已转正 = 发消息（走 [onOpenChat]）。
 */
@Composable
internal fun WxNearbyProfileSheet(
    person: WxNearbyPerson,
    placeName: String,
    onDismiss: () -> Unit,
    onGreet: () -> Unit,
    onOpenChat: (() -> Unit)? = null,
    /** TA 当时主动找你的原因（敲门的 reason；转正后显示）。 */
    knockReason: String = "",
    /** 那次敲门是程序补的本地兜底（不是 AI 写的）：原因行旁标注出来。 */
    knockFallback: Boolean = false,
    onOpenMoments: (() -> Unit)? = null,
    /** 未看的新朋友圈条数（V6 §5.6）：> 0 时入口变「看朋友圈（N 条新帖）」并带红点。 */
    newPosts: Int = 0,
    /** 展示用的状态行（V4 §2.3：作息回落时与地点一起换；null = 直读存档值）。 */
    statusText: String? = null,
    /** 状态标签（与列表卡片同一套 [WxNearbyTagState]，2026-12-28）。 */
    tags: WxNearbyTagState = WxNearbyTagState(),
    /** 点「保留」标签上的 × 删掉它（2026-12-28；null = 不可删）。 */
    onRemoveKeep: (() -> Unit)? = null,
) {
    val promoted = person.promotedContactId != null
    val profile = person.profile
    val shownStatus = statusText ?: person.statusText
    val avatarFile = rememberNearbyAvatarFile(person)
    // 看大图优先原图（AI 头像原图 / 裁剪图兜底），与联系人头像同口径。
    val avatarPreviewFile = rememberNearbyAvatarPreviewFile(person)
    val context = LocalContext.current
    // 档案头像点开看大图（与聊天图 / 朋友圈图共用同一个全屏缩放查看器）。
    var avatarPreview by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Wx.fg0.copy(alpha = 0.28f))
                .clickable(onClick = onDismiss),
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                .background(Wx.bg0)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .navigationBarsPadding(),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .background(Wx.line, RoundedCornerShape(2.dp)),
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp),
            ) {
                // 头部：大头像 + 姓名 / 性别 / 地点 / 状态。
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    WxAvatar(
                        file = avatarFile,
                        name = person.name,
                        size = 64.dp,
                        corner = 12.dp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = avatarPreviewFile != null) { avatarPreview = true },
                    )
                    Column(Modifier.padding(start = 14.dp).weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                person.name,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Wx.fg0,
                                maxLines = 1,
                            )
                            WxGenderBadge(person.gender, Modifier.padding(start = 8.dp))
                        }
                        // 名称 + 性别行后渲染同一排状态标签（2026-12-28：面板此前没有任何标签）。
                        WxNearbyTagFlow(tags, Modifier.padding(top = 4.dp), onRemoveKeep = onRemoveKeep)
                        Text(
                            placeName.ifBlank { stringResource(R.string.wx_nearby_unknown_place) },
                            fontSize = 13.sp,
                            color = Wx.fg1,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        if (shownStatus.isNotBlank()) {
                            Text(
                                shownStatus,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                color = Wx.fg1,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
                val mood = person.mood
                if (mood != null && mood.mood.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(top = 10.dp)
                            .background(Wx.bg2, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                            .fillMaxWidth(),
                    ) {
                        NearbyMoodChip(mood = mood.mood, reason = mood.reason)
                    }
                }
                // 最近动态（V6 §4.3：V3 §6 移除后加回，位置在心情 chip 之后、「档案」之前；
                // recentNotes 每次心情刷新整批覆盖，是流动的近况，与朋友圈不重复）。空整块不出现。
                if (person.recentNotes.isNotEmpty()) {
                    Column(Modifier.padding(top = 12.dp)) {
                        Text(
                            stringResource(R.string.wx_person_field_notes),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Wx.fg1,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                        person.recentNotes.take(3).forEach { note ->
                            Text(
                                "· $note",
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = Wx.fg0,
                                modifier = Modifier.padding(vertical = 1.dp),
                            )
                        }
                    }
                }
                // 档案字段（V2 §5.2）：加好友前 = 明面（签名 / 年龄段 / 身份 / 外貌 / 身材）+
                // 印象标签 + 我的标签；加好友后 = + 隐藏层全部字段 + 「TA 当时主动找你的原因」。
                val identity = profile.identity
                val appearance = profile.appearance
                val figure = profile.figure
                val ageText = nearbyAgeText(profile)
                val hasSurface = listOf(profile.signature, ageText, identity, profile.relationToMe, appearance, figure)
                    .any { it.isNotBlank() }
                Column(Modifier.padding(top = 12.dp)) {
                    Text(
                        stringResource(R.string.wx_person_profile_title),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Wx.fg1,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                    if (!hasSurface) {
                        Text(
                            stringResource(R.string.wx_person_unknown),
                            fontSize = 13.sp,
                            color = Wx.fg2,
                        )
                    }
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_signature), profile.signature)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_age), ageText)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_identity), identity)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_relation_to_me), profile.relationToMe)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_appearance), appearance)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_figure), figure)
                    // 说话风格不做栏（V2 §5.2：靠聊）。
                }
                // 隐藏层：调试期长期放开（不做转正门槛，V3 §6）。
                val hidden = profile.hidden
                val hasHidden = listOf(
                    hidden.jobReal, hidden.economy, hidden.hobbies, hidden.loveStatus,
                    hidden.schedule, hidden.socialClass, hidden.intentDetail, hidden.secret, hidden.weakness,
                    profile.personality, profile.relations, profile.bio,
                ).any { it.isNotBlank() }
                if (hasHidden) {
                    Column(Modifier.padding(top = 12.dp)) {
                        Text(
                            stringResource(R.string.wx_person_hidden_title),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Wx.fg1,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_job_real), hidden.jobReal)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_economy), hidden.economy)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_hobbies), hidden.hobbies)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_love_status), hidden.loveStatus)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_schedule), hidden.schedule)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_social_class), hidden.socialClass)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_intent), nearbyIntentLabel(hidden.intent, hidden.intentDetail))
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_secret), hidden.secret)
                        // 弱点（2026-12-28 用户拍板）：从「只给 AI 用」改为档案隐藏层也可见——方便查看设定。
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_weakness), hidden.weakness)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_personality), profile.personality)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_relations), profile.relations)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_bio), profile.bio)
                    }
                }
                // TA 当时主动找你的原因（敲门 reason；V2 §8.3 / V3 §6：非空即显示，含未加好友）。
                if (knockReason.isNotBlank()) {
                    Column(Modifier.padding(top = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
                            Text(
                                stringResource(R.string.wx_person_field_knock_reason),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Wx.fg1,
                            )
                            // 本地兜底的敲门（AI 没写 / 名字绑不上时程序补的）不冒充 AI 文案。
                            if (knockFallback) {
                                NearbyTag(text = stringResource(R.string.wx_person_knock_fallback), color = Wx.fg1)
                            }
                        }
                        Text(
                            knockReason,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = Wx.fg0,
                        )
                    }
                }
                // 我的标签（「保留」在名称行状态标签里，不在这里重复，2026-12-28）。
                val customTags = person.tags.filter { it != WX_NEARBY_KEEP_TAG }
                if (customTags.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        customTags.forEach { tag -> NearbyTag(text = tag, color = Wx.brand) }
                    }
                }
                // 「看朋友圈」入口（V2 §7.3；V6 §5.6：有新帖时变「看朋友圈（N 条新帖）」并带红点；
                // 转正者的帖在主流，person.moments 为空但入口照常给）。
                if (onOpenMoments != null && (person.moments.isNotEmpty() || promoted)) {
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth()) {
                        WxTextButton(
                            text = if (newPosts > 0) {
                                stringResource(R.string.wx_nearby_new_moments_entry, newPosts)
                            } else {
                                stringResource(R.string.wx_person_moments_entry)
                            },
                            onClick = { onOpenMoments?.invoke() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (newPosts > 0) {
                            Box(
                                Modifier
                                    .align(Alignment.CenterEnd)
                                    .padding(end = 20.dp)
                                    .size(8.dp)
                                    .background(Wx.red, RoundedCornerShape(4.dp)),
                            )
                        }
                    }
                }
                // V3 §6：档案面板不再展示最近小动态（数据保留，心情刷新 / 敲门提示词仍用）；
                // 列表卡片的 statusText（此刻在干什么）保留不动。
                if (person.impressions.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        person.impressions.joinToString(" · "),
                        fontSize = 12.sp,
                        color = Wx.fg2,
                    )
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Wx.bg2)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    WxSheetActionButton(
                        text = if (promoted) {
                            stringResource(R.string.wx_map_send_message)
                        } else if (person.greetedMe) {
                            stringResource(R.string.wx_nearby_reply)
                        } else {
                            stringResource(R.string.wx_nearby_greet)
                        },
                        primary = true,
                        onClick = {
                            if (promoted && onOpenChat != null) onOpenChat() else onGreet()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                WxTextButton(
                    text = stringResource(R.string.wx_close),
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (avatarPreview && avatarPreviewFile != null) {
            FullscreenImageViewer(
                imageRequest = remember(avatarPreviewFile) {
                    ImageRequest.Builder(context).data(avatarPreviewFile).build()
                },
                contentDescription = person.name,
                onDismiss = { avatarPreview = false },
            )
        }
    }
}

