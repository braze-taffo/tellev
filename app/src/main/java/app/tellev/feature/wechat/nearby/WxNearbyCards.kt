package app.tellev.feature.wechat.nearby

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxCardActionButton
import app.tellev.feature.wechat.WxGenderBadge
import app.tellev.feature.wechat.WxIcon
import app.tellev.feature.wechat.WxIcMap
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.wxMapColors
import java.io.File

/**
 * 附近的人的卡片与小组件（M4；设计纪要 §15.4）。
 * 档案卡：圆角卡面；头像 / 名字 + 性别小签 / 标签 / 当前地点 / 档案摘要（身份 · 样貌 · 身材）/
 * 心情 chip / 近况；底部只留主操作（打招呼 / 回复 / 发消息）。点卡片 = 看档案，
 * 长按 = 改名 / 删除菜单（2026-12-25 去掉了与点卡重复的「看档案」按钮）。
 */

/** [WxNearbyPerson.mood]（中文存档值）→ 心情小色点同源的色。 */
@Composable
internal fun nearbyMoodColor(mood: String): Color {
    val colors = wxMapColors()
    return when (mood) {
        "愉悦" -> colors.moodJoy
        "低落" -> colors.moodLow
        "烦躁" -> colors.moodAnnoy
        "戒备" -> colors.moodGuard
        else -> colors.moodCalm
    }
}

/** 档案年龄：有具体年龄显示「X 岁」，旧档没有就回落到年龄段（不崩、不留白）。 */
@Composable
internal fun nearbyAgeText(profile: app.tellev.core.wechat.WxNearbyProfile): String =
    if (profile.age > 0) stringResource(R.string.wx_person_age_value, profile.age) else profile.ageBand

/** [WxNearbyPerson.mood]（中文存档值）→ 本地化的心情名（存档里的中文与界面语言解耦）。 */
@Composable
internal fun nearbyMoodLabel(mood: String): String = when (mood) {
    "愉悦" -> stringResource(R.string.wx_nearby_mood_joy)
    "平静" -> stringResource(R.string.wx_nearby_mood_calm)
    "低落" -> stringResource(R.string.wx_nearby_mood_low)
    "烦躁" -> stringResource(R.string.wx_nearby_mood_annoy)
    "戒备" -> stringResource(R.string.wx_nearby_mood_guard)
    else -> mood
}

/** [WxNearbyHidden.intent]（英文存档值）→ 本地化来意名；带具体说明时拼在后面。 */
@Composable
internal fun nearbyIntentLabel(intent: String, detail: String): String {
    val base = when (intent) {
        app.tellev.core.wechat.WX_INTENT_CHAT -> stringResource(R.string.wx_intent_chat)
        app.tellev.core.wechat.WX_INTENT_DATING -> stringResource(R.string.wx_intent_dating)
        app.tellev.core.wechat.WX_INTENT_SALES -> stringResource(R.string.wx_intent_sales)
        app.tellev.core.wechat.WX_INTENT_RECRUIT -> stringResource(R.string.wx_intent_recruit)
        app.tellev.core.wechat.WX_INTENT_SEEK_HELP -> stringResource(R.string.wx_intent_seek_help)
        app.tellev.core.wechat.WX_INTENT_NETWORK -> stringResource(R.string.wx_intent_network)
        app.tellev.core.wechat.WX_INTENT_CURIOSITY -> stringResource(R.string.wx_intent_curiosity)
        else -> intent
    }
    return if (detail.isBlank()) base else "$base（$detail）"
}

/** 头像文件：档案里存的是数据目录相对路径（转正沿用，不重生成）。 */
@Composable
internal fun rememberNearbyAvatarFile(person: WxNearbyPerson): File? {
    val graph = LocalTellevGraph.current
    return remember(person.id, person.avatarPath) {
        person.avatarPath?.takeIf { it.isNotBlank() }?.let {
            File(graph.dataStore.layout.root.toFile(), it).takeIf { file -> file.isFile }
        }
    }
}

/** 档案点开看大图用：优先 AI 头像原图（与联系人头像同口径），旧档 / 借来的头像回落到裁剪图。
 *  按「文件真的存在」逐个回退——原图路径残留但文件被删时仍能用裁剪图预览。 */
@Composable
internal fun rememberNearbyAvatarPreviewFile(person: WxNearbyPerson): File? {
    val graph = LocalTellevGraph.current
    val root = graph.dataStore.layout.root.toFile()
    return remember(person.id, person.avatarOriginalPath, person.avatarPath) {
        listOf(person.avatarOriginalPath, person.avatarPath.orEmpty())
            .firstNotNullOfOrNull { relative ->
                relative.takeIf { it.isNotBlank() }
                    ?.let { File(root, it).takeIf { file -> file.isFile } }
            }
    }
}

/**
 * 一张附近的人的档案卡（长按弹菜单：改名 / 删除；点卡片看档案；底部按钮打招呼 / 回复）。
 * 已转正的联系人显示「发消息」，由 [onOpenChat] 进入正式私聊。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun WxNearbyPersonCard(
    person: WxNearbyPerson,
    placeName: String,
    greetedMe: Boolean,
    /** 状态标签（好友 / 新招呼 / 新回复 / 待回复 / 聊过 / 世界书 / 新朋友圈，2026-12-28 单源）。 */
    tags: WxNearbyTagState = WxNearbyTagState(),
    /**
     * 展示用的近况行（V4 §2.3：作息回落时与地点一起换；null = 直读存档 [WxNearbyPerson.statusText]）。
     * 提示词组装不受影响——AI 始终拿真实存档值。
     */
    statusText: String? = null,
    /** 打招呼会话里还没看过的对方消息条数 → 「回复」按钮上的数字角标（0 = 不显示）。 */
    unreadMessages: Int = 0,
    /** 敲门还没看过（打开会话即算已读）→ 与未读消息一起点亮「回复」按钮的呼吸光圈。 */
    knockUnseen: Boolean = false,
    /** 会话里已有消息（用户先开口的也算）→ 按钮文案用「回复」而不是「打招呼」。 */
    hasConversation: Boolean = false,
    /** 未看的刷新变化（V6 §5.6：旧心情→新心情 / 旧地点→新地点 / 新朋友圈 ×N）；null = 无。 */
    changeMark: app.tellev.core.wechat.WxPersonChangeMark? = null,
    onOpenProfile: () -> Unit,
    onGreet: () -> Unit,
    onMenu: () -> Unit,
    onOpenChat: (() -> Unit)? = null,
    /** 点地点行跳到地图上 TA 的位置（null = 不可点，老入口不变）。 */
    onOpenLocation: (() -> Unit)? = null,
    /** 点「保留」标签上的 × 删掉它（2026-12-28；null = 不可删）。 */
    onRemoveKeep: (() -> Unit)? = null,
) {
    val mood = person.mood
    val promoted = tags.promoted
    // 卡片摘要：签名优先（V2 §5.2），没有再用身份。
    val excerpt = when {
        person.profile.signature.isNotBlank() -> person.profile.signature
        else -> person.profile.identity
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Wx.bg2, RoundedCornerShape(14.dp))
            .combinedClickable(onClick = onOpenProfile, onLongClick = onMenu)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 新人（本批新刷出来、还没看过档案 / 会话）：常驻循环扩散波（与地图画布同款），
            // 点过档案 / 进过会话即停。未读消息 / 未看敲门：QQ 式头像弹跳，弹跳优先、新人波暂停
            // （未读数字角标仍在「回复」按钮上，两者分开）。
            val unreadNow = unreadMessages > 0 || knockUnseen
            val red = Wx.red
            Box(contentAlignment = Alignment.TopEnd) {
                // 变化光环（V6 §5.6）：卡片带标记第一次出现在屏幕上时播一次两波光环（1.5s，
                // key = atMillis）。动画优先级沿用现有规则：未读弹跳 > 新人波 > 变化光环。
                if (changeMark != null && !unreadNow && !person.isNew) {
                    val wave = remember(changeMark.atMillis) { androidx.compose.animation.core.Animatable(0f) }
                    LaunchedEffect(changeMark.atMillis) {
                        wave.snapTo(0f)
                        wave.animateTo(1f, androidx.compose.animation.core.tween(1500, easing = LinearEasing))
                    }
                    val haloColor = nearbyMoodColor(mood?.mood ?: "")
                    Box(
                        Modifier
                            .size(50.dp)
                            .drawBehind {
                                if (wave.value >= 1f) return@drawBehind
                                val frac = (wave.value * 2f) % 1f
                                drawCircle(haloColor, radius = size.minDimension / 2f + 12.dp.toPx() * frac, alpha = (1f - frac) * 0.75f)
                            },
                    )
                }
                if (person.isNew && !unreadNow) {
                    // 新人标记（2026-12-26 用户要求，复核后修正）：与私聊语音播放同形态的
                    // 「光环」——贴着头像外沿的一明一暗呼吸 + 柔色底，不向外扩散。光环必须
                    // 画在头像包围盒**之外**（画在同一 50dp 内会被后绘制的头像整块盖住，描边
                    // 也会被自身 clip 裁掉一半），所以用 drawBehind 在头像外侧画外扩圆角环；
                    // pulse 只在绘制 lambda 里读取，避免无限动画每帧触发重组。
                    val pulse by rememberInfiniteTransition(label = "wx-nearby-new").animateFloat(
                        initialValue = 0.15f,
                        targetValue = 0.95f,
                        animationSpec = infiniteRepeatable(
                            tween(600, easing = LinearEasing),
                            RepeatMode.Reverse,
                        ),
                        label = "wx-nearby-new-alpha",
                    )
                    Box(
                        Modifier
                            .size(50.dp)
                            .drawBehind {
                                val p = pulse
                                val expand = 4.dp.toPx()
                                val ringTopLeft = Offset(-expand, -expand)
                                val ringSize = Size(size.width + expand * 2, size.height + expand * 2)
                                val ringCorner = CornerRadius(13.dp.toPx())
                                drawRoundRect(
                                    color = red.copy(alpha = p * 0.22f),
                                    topLeft = ringTopLeft,
                                    size = ringSize,
                                    cornerRadius = ringCorner,
                                )
                                drawRoundRect(
                                    color = red.copy(alpha = p),
                                    topLeft = ringTopLeft,
                                    size = ringSize,
                                    cornerRadius = ringCorner,
                                    style = Stroke(3.dp.toPx()),
                                )
                            },
                    )
                }
                if (unreadNow) {
                    // 弹跳：500ms 上跳 4dp 再落回，停 1.2s 再跳，循环。
                    val bounce by rememberInfiniteTransition(label = "wx-nearby-bounce").animateFloat(
                        initialValue = 0f,
                        targetValue = 0f,
                        animationSpec = infiniteRepeatable(
                            keyframes {
                                durationMillis = 1700
                                0f at 0
                                -1f at 250 using FastOutSlowInEasing
                                0f at 500
                            },
                        ),
                        label = "wx-nearby-bounce-frac",
                    )
                    WxAvatar(
                        file = rememberNearbyAvatarFile(person),
                        name = person.name,
                        size = 50.dp,
                        corner = 9.dp,
                        modifier = Modifier.graphicsLayer { translationY = 4.dp.toPx() * bounce },
                    )
                } else {
                    WxAvatar(
                        file = rememberNearbyAvatarFile(person),
                        name = person.name,
                        size = 50.dp,
                        corner = 9.dp,
                    )
                }
            }
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                // 名称行改 FlowRow（2026-12-28）：标签多 / 名字长时换行完整显示，不再被挤出屏幕
                // 宽度裁掉（「新朋友圈 ×N」此前真机不可见）。
                FlowRow(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        person.name,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Wx.fg0,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    WxGenderBadge(person.gender)
                    nearbyTagItems(tags).forEach { item ->
                        if (item.removable && onRemoveKeep != null) {
                            NearbyKeepTag(text = item.text, color = item.color, onRemove = onRemoveKeep)
                        } else {
                            NearbyTag(text = item.text, color = item.color, leadingGap = false)
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                // 地点行（V6 §5.6；2026-12-26 强化）：换过地点的人显示「旧地点 → 新地点」，
                // 两个值都做成实底小胶囊（旧值灰、新值蓝），与「新朋友圈」标签同款观感。
                // 2026-12-27：整行可点 → 跳到地图上 TA 的位置；带小地图图标 + 品牌色文字，
                // 让「这里能点」看得出来（原来只是一行淡灰文字）。
                val fromPlace = changeMark?.fromPlace.orEmpty()
                val placeText = placeName.ifBlank { stringResource(R.string.wx_nearby_unknown_place) }
                val placeRow: @Composable () -> Unit = {
                    if (fromPlace.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            NearbyChangeTag(fromPlace, Wx.fg2)
                            Text("→", fontSize = 11.sp, color = Wx.fg2)
                            NearbyChangeTag(placeText, Wx.blue)
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                placeText,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = if (onOpenLocation != null) Wx.brand else Wx.fg1,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (onOpenLocation != null) {
                                Spacer(Modifier.width(4.dp))
                                WxIcon(WxIcMap, contentDescription = null, tint = Wx.brand, modifier = Modifier.size(12.dp))
                            }
                        }
                    }
                }
                if (onOpenLocation != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onOpenLocation)
                            .padding(vertical = 2.dp),
                    ) {
                        placeRow()
                    }
                } else {
                    placeRow()
                }
                if (excerpt.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        excerpt,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = Wx.fg2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // 我的标签 chips（V2 §9.2）；「保留」已挪到名称行状态标签里（2026-12-28），这里不再重复。
                val customTags = person.tags.filter { it != WX_NEARBY_KEEP_TAG }
                if (customTags.isNotEmpty()) {
                    Spacer(Modifier.height(3.dp))
                    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                        customTags.take(3).forEach { tag ->
                            NearbyTag(text = tag, color = Wx.brand)
                        }
                    }
                }
            }
        }
        if (mood != null && mood.mood.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            // 心情 chip（V6 §5.6；2026-12-26 强化）：带心情标记时显示「旧心情 → 新心情」，
            // 两个值都做成实底小胶囊（旧值灰、新值用心情色），与「新朋友圈」标签同款观感。
            val fromMood = changeMark?.fromMood.orEmpty()
            if (fromMood.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    NearbyChangeTag(nearbyMoodLabel(fromMood), Wx.fg2)
                    Text("→", fontSize = 11.sp, color = Wx.fg2)
                    NearbyChangeTag(nearbyMoodLabel(mood.mood), nearbyMoodColor(mood.mood))
                    if (mood.reason.isNotBlank()) {
                        Text(
                            "· ${mood.reason}",
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = Wx.fg1,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            } else {
                NearbyMoodChip(mood = mood.mood, reason = mood.reason)
            }
        }
        val shownStatus = statusText ?: person.statusText
        if (shownStatus.isNotBlank()) {
            Spacer(Modifier.height(5.dp))
            Text(
                shownStatus,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Wx.fg1,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            // 原独立一行的「点卡片查看完整档案」提示改放按钮行左侧空白（2026-12-25 紧凑化后补回可发现性）。
            Text(
                stringResource(R.string.wx_nearby_profile_hint),
                fontSize = 11.sp,
                color = Wx.fg2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenProfile)
                    .padding(vertical = 2.dp),
            )
            // 按钮顺序（2026-12-28 用户拍板）：分支在左，主操作（回复/打招呼 或 发消息）在右。
            if (promoted) {
                if (onOpenChat != null) {
                    // 已转正卡片的「发消息」补未读角标（2026-12-28：与地图个人卡的联系人按钮同口径）。
                    Box(Modifier.padding(3.dp)) {
                        WxCardActionButton(
                            text = stringResource(R.string.wx_map_send_message),
                            primary = true,
                            onClick = onOpenChat,
                            modifier = Modifier.height(30.dp),
                        )
                        if (tags.newReplyCount > 0) {
                            WxUnreadCountBadge(tags.newReplyCount, Modifier.align(Alignment.TopEnd))
                        }
                    }
                }
            } else {
                // 有未读回复 / 没看过的敲门：整个按钮外围红色呼吸光圈，进会话即灭。
                val hasNews = unreadMessages > 0 || (greetedMe && knockUnseen)
                val glowPulse by rememberInfiniteTransition(label = "nearby-glow").animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Reverse),
                    label = "nearby-glow-frac",
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.padding(3.dp)) {
                        // Wx.red 是 @Composable 取色：先 hoist 进组合，再进 drawBehind。
                        val glowRed = Wx.red
                        Box {
                            if (hasNews) {
                                Box(
                                    Modifier
                                        .matchParentSize()
                                        .drawBehind {
                                            drawRoundRect(
                                                color = glowRed,
                                                cornerRadius = CornerRadius(10.dp.toPx()),
                                                alpha = 0.3f + 0.5f * glowPulse,
                                                style = Stroke(2.dp.toPx()),
                                            )
                                        },
                                )
                            }
                            WxCardActionButton(
                                text = stringResource(
                                    if (greetedMe || hasConversation || unreadMessages > 0) {
                                        R.string.wx_nearby_reply
                                    } else {
                                        R.string.wx_nearby_greet
                                    },
                                ),
                                primary = true,
                                onClick = onGreet,
                                modifier = Modifier.height(30.dp),
                            )
                            if (unreadMessages > 0) {
                                WxUnreadCountBadge(unreadMessages, Modifier.align(Alignment.TopEnd))
                            }
                        }
                    }
                    }
            }
        }
    }
}

/**
 * 「回复」按钮右上角的微信式数字角标：红底白字的**横向小胶囊**（宽度随位数自适应、
 * 高度锁在 15dp 附近），外圈用卡片底色描边，位置微微溢出按钮边缘。
 * 2026-12-26：旧实现没锁高度，被行高撑成竖长条，用户反馈「又高又窄」。
 */
@Composable
internal fun WxUnreadCountBadge(count: Int, modifier: Modifier = Modifier) {
    Box(
        modifier
            .offset(x = 5.dp, y = (-3).dp)
            .background(Wx.bg2, RoundedCornerShape(8.dp))
            .padding(1.dp)
            .background(Wx.red, RoundedCornerShape(7.dp))
            .defaultMinSize(minWidth = 17.dp, minHeight = 15.dp)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) "99+" else "$count",
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = 1,
        )
    }
}

/** 「给你打过招呼」置顶区的小标头（§15.4）：点一下全部标已读。 */
@Composable
internal fun WxNearbyGreetedHeader(count: Int, onClick: () -> Unit = {}) {
    Text(
        stringResource(R.string.wx_nearby_greeted_me_header, count),
        fontSize = 13.sp,
        color = Wx.orange,
        modifier = Modifier
            .fillMaxWidth()
            .background(Wx.orange.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

/**
 * 附近页刷新变化汇总条（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §5.5）：绿色 10% 底（区别于橙色
 * 敲门条）。点击**只隐藏本条**（nearbyChangeBarDismissed = true），不动任何人的卡片标记。
 * 文案由 [app.tellev.core.wechat.WechatNearbyGenerator.changeSummaryText] 出（缺项短句变体）。
 */
@Composable
internal fun WxNearbyChangeSummaryBar(text: String, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = Wx.brand,
        modifier = Modifier
            .fillMaxWidth()
            .background(Wx.brand.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

/** 名字旁边的灰 / 彩色小标记（聊过、好友、世界书、我的标签）。 */
@Composable
internal fun NearbyTag(text: String, color: Color, leadingGap: Boolean = true) {
    // FlowRow 用 spacedBy 统一间距，不再各带前导 spacer（否则第一个标签也会缩进）。
    if (leadingGap) Spacer(Modifier.width(6.dp))
    Text(
        text,
        fontSize = 10.sp,
        color = color,
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

/** 一个状态标签；[removable] = 「保留」：点一下出 ×，再点 × 删除（2026-12-28）。 */
internal data class NearbyTagItem(val text: String, val color: Color, val removable: Boolean = false)

/** 状态标签 → 列表（渲染顺序由 [WxNearbyTagState] 固定，2026-12-28 单源）。 */
@Composable
internal fun nearbyTagItems(tags: WxNearbyTagState): List<NearbyTagItem> = buildList {
    if (tags.promoted) add(NearbyTagItem(stringResource(R.string.wx_nearby_tag_friend), Wx.brand))
    if (tags.newGreetingCount > 0) {
        // 还没看过的新招呼：直接报条数（看过即归「待回复」，回了归「聊过」）。
        add(NearbyTagItem(stringResource(R.string.wx_nearby_tag_new_greetings, tags.newGreetingCount), Wx.red))
    }
    if (tags.newReplyCount > 0) {
        // 回过 / 已转正的人再发来的消息：新回复（蓝标，2026-12-28）。
        add(NearbyTagItem(stringResource(R.string.wx_nearby_tag_new_replies, tags.newReplyCount), Wx.blue))
    }
    if (tags.awaitingReply) {
        // 看过招呼但还没来得及回：灰色提醒标签（2026-12-27 口径；2026-12-28 起也是过滤分类）。
        add(NearbyTagItem(stringResource(R.string.wx_nearby_tag_pending_reply), Wx.fg1))
    }
    if (tags.hasReplied) add(NearbyTagItem(stringResource(R.string.wx_nearby_tag_chatted), Wx.fg1))
    if (tags.worldBook) add(NearbyTagItem(stringResource(R.string.wx_nearby_tag_worldbook), Wx.purple))
    // 「保留」从「我的标签」行挪进状态标签行（2026-12-28），点一下出 × 可删。
    if (tags.keep) add(NearbyTagItem(WX_NEARBY_KEEP_TAG, Wx.brand, removable = true))
    // 新朋友圈标签（V6 §5.6）：refresh 追加的新帖数，看过 TA 的朋友圈即清。
    if (tags.newPosts > 0) add(NearbyTagItem(stringResource(R.string.wx_nearby_new_moments, tags.newPosts), Wx.moments))
}

/** 档案面板 / 联系人资料页用的一排状态标签（与卡片同一份计算与顺序）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WxNearbyTagFlow(
    tags: WxNearbyTagState,
    modifier: Modifier = Modifier,
    /** 点「保留」的 × 删除（null = 不可删）。 */
    onRemoveKeep: (() -> Unit)? = null,
) {
    val items = nearbyTagItems(tags)
    if (items.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier,
    ) {
        items.forEach { item ->
            if (item.removable && onRemoveKeep != null) {
                NearbyKeepTag(text = item.text, color = item.color, onRemove = onRemoveKeep)
            } else {
                NearbyTag(text = item.text, color = item.color, leadingGap = false)
            }
        }
    }
}

/**
 * 可删的「保留」标签（2026-12-28）：点一下右上角冒出小 ×，再点 × 调 [onRemove]；
 * 再点标签本身收回 ×。删完标签即刻从数据里消失。
 */
@Composable
internal fun NearbyKeepTag(text: String, color: Color, onRemove: () -> Unit) {
    var armed by remember { mutableStateOf(false) }
    Box {
        Text(
            text,
            fontSize = 10.sp,
            color = color,
            modifier = Modifier
                .clip(RoundedCornerShape(4.dp))
                .background(color.copy(alpha = 0.12f))
                .clickable { armed = !armed }
                .padding(horizontal = 5.dp, vertical = 1.dp),
        )
        if (armed) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 6.dp, y = (-6).dp)
                    .size(14.dp)
                    .background(Wx.red, CircleShape)
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Text("×", fontSize = 10.sp, lineHeight = 10.sp, color = Color.White)
            }
        }
    }
}

/**
 * 变化标记的实底小胶囊（2026-12-26 强化）：心情 / 地点的「旧 → 新」改用与「新朋友圈」
 * 标签同款的观感——纯灰字箭头太不显眼，实底胶囊一眼能看出谁变了。
 * 与 [NearbyTag] 的差别：不带前置 spacer，可独立成行排列。
 */
@Composable
private fun NearbyChangeTag(text: String, color: Color) {
    Text(
        text,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** 心情 chip：色点 + 本地化心情名 + 一句原因（§15.1 的心情小色点规格）。 */
@Composable
internal fun NearbyMoodChip(mood: String, reason: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Start) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(nearbyMoodColor(mood), CircleShape),
        )
        Spacer(Modifier.width(5.dp))
        val label = nearbyMoodLabel(mood)
        Text(
            if (reason.isBlank()) label else "$label · $reason",
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = Wx.fg1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 刷新段 key（`yyyyMMdd#段`）的段部分 → 本地化的时段名（凌晨 / 上午 / 下午 / 晚上）。 */
@Composable
internal fun nearbyPartLabel(segmentKey: String): String =
    when (app.tellev.core.wechat.WechatTimeFormat.nearbySegmentPart(segmentKey)) {
        "dawn" -> stringResource(R.string.wx_nearby_part_dawn)
        "morning" -> stringResource(R.string.wx_nearby_part_morning)
        "afternoon" -> stringResource(R.string.wx_nearby_part_afternoon)
        "evening" -> stringResource(R.string.wx_nearby_part_evening)
        else -> ""
    }