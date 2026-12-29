package app.tellev.feature.wechat.map

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import app.tellev.R
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxPlace
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxCardActionButton
import app.tellev.feature.wechat.WxGenderBadge
import app.tellev.feature.wechat.WxIcon
import app.tellev.feature.wechat.WxMeAvatar
import app.tellev.feature.wechat.WxProfileFieldRow
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.nearby.WxUnreadCountBadge
import app.tellev.feature.wechat.wxMapColors

// ----------------------------------------------------------------------
// 底部卡片（设计纪要 §15.2）：自制浮层（WxActionSheet 只能放动作项，展示不了富内容）
// ----------------------------------------------------------------------

/** 底部卡片当前展示的对象：地点 / 雾团 / 个人卡 / 「我」。 */
internal sealed interface WxMapSelection {
    data class Place(val place: WxPlace) : WxMapSelection
    data class Fog(val region: WxFogRegion) : WxMapSelection
    data class Person(val person: WxMapPerson) : WxMapSelection
    /** 「我」的资料卡：[placeName] = 当前所在地（空 = 不在本地图上），[homes] = 住处地名。 */
    data class Me(val placeName: String, val homes: List<String> = emptyList()) : WxMapSelection
}

/**
 * 地点类型 → 名称。取值见 [app.tellev.core.wechat.map.WxMapPlaceTypes]；
 * home / road 只为反序列化未迁移的老档保留。
 */
internal fun wxMapTypeLabelRes(type: String): Int = when (type) {
    "house" -> R.string.wx_map_type_house
    "apartment" -> R.string.wx_map_type_apartment
    "work" -> R.string.wx_map_type_work
    "school" -> R.string.wx_map_type_school
    "cafe" -> R.string.wx_map_type_cafe
    "restaurant" -> R.string.wx_map_type_restaurant
    "bar" -> R.string.wx_map_type_bar
    "shop" -> R.string.wx_map_type_shop
    "park" -> R.string.wx_map_type_park
    "hospital" -> R.string.wx_map_type_hospital
    "cinema" -> R.string.wx_map_type_cinema
    "gym" -> R.string.wx_map_type_gym
    "station" -> R.string.wx_map_type_station
    "hotel" -> R.string.wx_map_type_hotel
    "square" -> R.string.wx_map_type_square
    "market" -> R.string.wx_map_type_market
    "courtyard" -> R.string.wx_map_type_courtyard
    "inn" -> R.string.wx_map_type_inn
    "teahouse" -> R.string.wx_map_type_teahouse
    "yamen" -> R.string.wx_map_type_yamen
    "temple" -> R.string.wx_map_type_temple
    "clinic" -> R.string.wx_map_type_clinic
    "stage" -> R.string.wx_map_type_stage
    "sect" -> R.string.wx_map_type_sect
    "cave" -> R.string.wx_map_type_cave
    "alchemy" -> R.string.wx_map_type_alchemy
    "arena" -> R.string.wx_map_type_arena
    "pavilion" -> R.string.wx_map_type_pavilion
    "spring" -> R.string.wx_map_type_spring
    "home" -> R.string.wx_map_type_home
    "road" -> R.string.wx_map_type_road
    else -> R.string.wx_map_type_other
}

/**
 * 点图钉 / 雾团 / 头像弹出的底部卡片：scrim 吃掉点击关卡片，卡片圆角浮在底部、
 * 内容超出滚动。地点卡有「去这里·偶遇」「改名」「删除地点」（有人住 / 常去会先弹确认）；
 * 个人卡有「看档案」「发消息」。
 */
@Composable
internal fun WxMapBottomCard(
    selection: WxMapSelection,
    peopleHere: List<WxMapPerson>,
    modifier: Modifier = Modifier,
    /** 地点卡的住客行（我 + 把 home 指向这里联系人的显示名）；其它卡片忽略。 */
    residents: List<String> = emptyList(),
    /** 地点卡是不是我的家（placeName ∈ myHomes，V6 §2.4：标题加黄色「家」小签）。 */
    isHome: Boolean = false,
    /** 地点卡距离行（V7 §5.8）：离「我」多远 + 步行时间；null = 不显示。 */
    placeDistance: WxMapDistanceInfo? = null,
    /** 古代/修仙主题：距离用里 / 刻钟（V7 §4.6）。 */
    ancientTheme: Boolean = false,
    /** 微信「我」的手机资料（「我」卡的头像 / 名字 / 身份）；null = 只显示地名信息。 */
    me: WechatData? = null,
    /** 正文会话的角色卡 id（「我」没上传头像时回落角色卡图）。 */
    meCharacterId: String? = null,
    onDismiss: () -> Unit,
    onPersonTap: (WxMapPerson) -> Unit,
    onEncounter: (WxPlace) -> Unit,
    onRenamePlace: (WxPlace) -> Unit,
    onRemovePlace: (WxPlace) -> Unit,
    onOpenProfile: (WxMapPerson) -> Unit,
    onMessage: (WxMapPerson) -> Unit,
    /** 个人卡「打招呼 / 回复 / 发消息」按钮：未读数（与附近的人同口径：打招呼会话 / 正式私聊）。 */
    personUnread: Int = 0,
    /** 对方给我打过招呼（附近的人档案）。 */
    personGreetedMe: Boolean = false,
    /** 打招呼会话里有消息（聊过 → 按钮文案「回复」）。 */
    personHasConversation: Boolean = false,
    /** 有没看过的敲门（配合 greetedMe 触发按钮外圈红环，与附近的人一致）。 */
    personKnockUnseen: Boolean = false,
) {
    Box(modifier.fillMaxSize()) {
        // scrim：点空白关卡片。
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
                .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                .background(Wx.bg2)
                // 吃掉卡片自身的点击，不让它漏到下面的 scrim 上把卡片关掉。
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .navigationBarsPadding()
                .padding(bottom = 10.dp),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .background(Wx.line, RoundedCornerShape(2.dp)),
                )
            }
            when (selection) {
                is WxMapSelection.Place -> PlaceCard(
                    selection.place, peopleHere, residents, onPersonTap, onEncounter, onRenamePlace, onRemovePlace, onOpenProfile, onMessage,
                    isHome = isHome,
                    placeDistance = placeDistance,
                    ancientTheme = ancientTheme,
                )
                is WxMapSelection.Fog -> FogCard(selection.region, peopleHere, onPersonTap)
                is WxMapSelection.Person -> PersonCard(
                    person = selection.person,
                    unreadCount = personUnread,
                    greetedMe = personGreetedMe,
                    hasConversation = personHasConversation,
                    knockUnseen = personKnockUnseen,
                    onOpenProfile = onOpenProfile,
                    onMessage = onMessage,
                )
                is WxMapSelection.Me -> MeCard(me, meCharacterId, selection.placeName, selection.homes)
            }
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Wx.line),
            )
            WxTextButton(text = stringResource(R.string.wx_close), onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** 卡片标题行：名字 + 类型小签 / 性别小签（[homeTag] = 我的家：类型前加黄色「家」小签，V6 §2.4）。 */
@Composable
private fun CardTitle(
    name: String,
    tag: String?,
    trailing: (@Composable () -> Unit)? = null,
    homeTag: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Wx.fg0, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (tag != null || homeTag) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                    if (homeTag) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .background(wxMapColors().pinHomeMark, RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            wxMapTypeIcon("house")?.let { icon ->
                                WxIcon(icon, tint = Color.White, modifier = Modifier.size(9.dp))
                            }
                            Text(
                                stringResource(R.string.wx_map_home_tag),
                                fontSize = 10.sp,
                                color = Color.White,
                                modifier = Modifier.padding(start = 2.dp),
                            )
                        }
                    }
                    if (tag != null) {
                        Text(
                            tag,
                            fontSize = 12.sp,
                            color = Wx.fg1,
                            modifier = Modifier.padding(start = if (homeTag) 6.dp else 0.dp),
                        )
                    }
                }
            }
        }
        if (trailing != null) {
            trailing()
        }
    }
}

/** 本地地点卡：名（待规划地名带徽章）/ 类型 / 描述 / 谁在这里 / 看档案 · 发消息（单人时） · 偶遇 · 删除。 */
@Composable
private fun PlaceCard(
    place: WxPlace,
    people: List<WxMapPerson>,
    residents: List<String>,
    onPersonTap: (WxMapPerson) -> Unit,
    onEncounter: (WxPlace) -> Unit,
    onRenamePlace: (WxPlace) -> Unit,
    onRemovePlace: (WxPlace) -> Unit,
    onOpenProfile: (WxMapPerson) -> Unit,
    onMessage: (WxMapPerson) -> Unit,
    isHome: Boolean = false,
    placeDistance: WxMapDistanceInfo? = null,
    ancientTheme: Boolean = false,
) {
    Column(Modifier.fillMaxWidth()) {
        CardTitle(
            name = place.displayName,
            tag = if (!place.planned) {
                stringResource(R.string.wx_map_planned_tag) + " · " + stringResource(wxMapTypeLabelRes(place.type))
            } else {
                stringResource(wxMapTypeLabelRes(place.type))
            },
            homeTag = isHome,
            trailing = {
                Row {
                    WxTextButton(
                        text = stringResource(R.string.wx_map_rename),
                        onClick = { onRenamePlace(place) },
                        modifier = Modifier.height(36.dp),
                    )
                    WxTextButton(
                        text = stringResource(R.string.wx_map_menu_remove),
                        onClick = { onRemovePlace(place) },
                        modifier = Modifier.height(36.dp),
                    )
                }
            },
        )
        if (place.description.isNotBlank()) {
            Text(
                place.description,
                fontSize = 14.sp,
                lineHeight = 22.sp,
                color = Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        // 距离行（V7 §5.8）：现代「离我约 1.2 km · 步行 15 分钟」，古代「离我约 2 里 · 步行 1 刻钟」。
        if (placeDistance != null) {
            Text(
                wxMapDistanceText(placeDistance, ancientTheme),
                fontSize = 12.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
        if (residents.isNotEmpty()) {
            Text(
                stringResource(R.string.wx_map_residents, residents.joinToString("、")),
                fontSize = 12.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
        WxMapPeopleList(people, onPersonTap, modifier = Modifier.padding(top = 8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            if (people.size == 1) {
                val only = people.first()
                WxCardActionButton(
                    text = stringResource(R.string.wx_map_view_profile),
                    onClick = { onOpenProfile(only) },
                    modifier = Modifier.height(36.dp),
                )
                WxCardActionButton(
                    text = stringResource(R.string.wx_map_send_message),
                    primary = true,
                    onClick = { onMessage(only) },
                    modifier = Modifier.height(36.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            if (people.isNotEmpty()) {
                WxCardActionButton(
                    text = stringResource(R.string.wx_map_encounter),
                    primary = true,
                    onClick = { onEncounter(place) },
                    modifier = Modifier.height(36.dp).weight(1f, fill = false),
                )
            }
        }
        Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(Wx.line))
    }
}

/** 远方雾团卡：区域描述 + 谁在这里；点人进个人卡（雾团没有偶遇，§13）。 */
@Composable
private fun FogCard(region: WxFogRegion, people: List<WxMapPerson>, onPersonTap: (WxMapPerson) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        CardTitle(
            name = region.name,
            tag = stringResource(R.string.wx_map_far_tag),
        )
        if (region.description.isNotBlank()) {
            Text(
                region.description,
                fontSize = 14.sp,
                lineHeight = 22.sp,
                color = Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        WxMapPeopleList(people, onPersonTap, modifier = Modifier.padding(top = 8.dp))
        Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp).fillMaxWidth().height(1.dp).background(Wx.line))
    }
}

/** 个人卡：头像 / 性别 / 心情 / 近况 / 完整档案字段 / 最近小动态 + 看档案 · 发消息。 */
@Composable
private fun PersonCard(
    person: WxMapPerson,
    unreadCount: Int = 0,
    greetedMe: Boolean = false,
    hasConversation: Boolean = false,
    knockUnseen: Boolean = false,
    onOpenProfile: (WxMapPerson) -> Unit,
    onMessage: (WxMapPerson) -> Unit,
) {
    val mc = wxMapColors()
    Column(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            WxAvatar(file = person.avatarFile, name = person.name, size = 52.dp, corner = 10.dp)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(person.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Wx.fg0, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    WxGenderBadge(person.gender, Modifier.padding(start = 6.dp))
                }
                if (person.mood != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .background(wxMapMoodColor(person.mood, mc), CircleShape),
                        )
                        Text(person.mood, fontSize = 12.sp, color = Wx.fg1, modifier = Modifier.padding(start = 4.dp))
                    }
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Text(
                person.statusText.ifBlank { stringResource(R.string.wx_map_status_none) },
                fontSize = 14.sp,
                lineHeight = 22.sp,
                color = Wx.fg1,
            )
            val hasSurface = listOf(person.relationToMe, person.identity, person.appearance, person.figure)
                .any { it.isNotBlank() }
            // 隐藏层（性格 / 说话方式 / 社会关系 / 背景）：调试期长期放开（V3 §6，不做转正门槛）。
            val hasHidden = listOf(
                person.personality, person.speechStyle, person.relations, person.bio,
            ).any { it.isNotBlank() }
            if (hasSurface) {
                Column(Modifier.padding(top = 8.dp)) {
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_relation_to_me), person.relationToMe)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_identity), person.identity)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_appearance), person.appearance)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_figure), person.figure)
                }
            }
            if (hasHidden) {
                Column(Modifier.padding(top = 8.dp)) {
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_personality), person.personality)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_speech), person.speechStyle)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_relations), person.relations)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_bio), person.bio)
                }
            }
            if (!hasSurface && !hasHidden && person.profile.isNotBlank()) {
                Text(
                    person.profile,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = Wx.fg2,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (person.recentNotes.isNotEmpty()) {
                Text(
                    stringResource(R.string.wx_person_field_notes),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Wx.fg1,
                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                )
                person.recentNotes.take(3).forEach { note ->
                    Text(
                        "· $note",
                        fontSize = 12.sp,
                        color = Wx.fg2,
                        modifier = Modifier.padding(vertical = 1.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            WxCardActionButton(
                text = stringResource(R.string.wx_map_view_profile),
                onClick = { onOpenProfile(person) },
                modifier = Modifier.height(38.dp).weight(1f),
            )
            if (person.contactId != null) {
                // 正式联系人：发消息 + 未读数字角标（有未读时才出现）。
                Box(Modifier.weight(1f).padding(3.dp)) {
                    WxCardActionButton(
                        text = stringResource(R.string.wx_map_send_message),
                        primary = true,
                        onClick = { onMessage(person) },
                        modifier = Modifier.height(38.dp).fillMaxWidth(),
                    )
                    if (unreadCount > 0) {
                        WxUnreadCountBadge(unreadCount, Modifier.align(Alignment.TopEnd))
                    }
                }
            } else {
                // 附近的人：与「附近的人」列表卡同一套——打招呼 / 回复文案、未读数字角标、
                // 有未读或没看过的敲门时按钮外圈红色呼吸环（进会话即灭）。
                val canReply = greetedMe || hasConversation || unreadCount > 0
                val hasNews = unreadCount > 0 || (greetedMe && knockUnseen)
                val glowPulse by rememberInfiniteTransition(label = "map-person-glow").animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Reverse),
                    label = "map-person-glow-frac",
                )
                Box(Modifier.weight(1f).padding(3.dp)) {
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
                                if (canReply) R.string.wx_nearby_reply else R.string.wx_nearby_greet,
                            ),
                            primary = true,
                            onClick = { onMessage(person) },
                            modifier = Modifier.height(38.dp).fillMaxWidth(),
                        )
                        if (unreadCount > 0) {
                            WxUnreadCountBadge(unreadCount, Modifier.align(Alignment.TopEnd))
                        }
                    }
                }
            }
        }
        Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(Wx.line))
    }
}

/**
 * 「我」的资料卡：微信「我」的头像 + 昵称 + 身份描述 + 当前在地点 / 住处。
 * 身份还是出厂占位（「默认用户人设。」）时不显示那一行，只留名字与位置。
 */
@Composable
private fun MeCard(
    me: WechatData?,
    characterId: String?,
    placeName: String,
    homes: List<String>,
) {
    val mc = wxMapColors()
    val name = me?.userInfo?.nickname?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.wx_me_default_nickname)
    // 身份描述是正文人设的拷贝，写的是 {{user}}：展示时展开成微信昵称（{{char}} 不属于
    // 「我」的描述，保留原文不吞）。
    val identity = me?.userInfo?.description.orEmpty()
        .takeIf { it.isNotBlank() && it != app.tellev.core.storage.repository.PersonaRepository.DEFAULT_DESCRIPTION }
        .orEmpty()
        .replace(Regex("""\{\{\s*user\s*\}\}""", RegexOption.IGNORE_CASE), name)
    Column(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            if (me != null) {
                WxMeAvatar(me, characterId, 52.dp)
            } else {
                Box(Modifier.size(52.dp).clip(CircleShape).background(mc.meDot))
            }
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Wx.fg0, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        stringResource(R.string.wx_map_me_label),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .background(mc.meDot, RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
                if (identity.isNotBlank()) {
                    Text(
                        identity,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = Wx.fg1,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            WxProfileFieldRow(
                label = stringResource(R.string.wx_map_me_field_location),
                value = placeName.ifBlank { stringResource(R.string.wx_map_me_location_unknown) },
            )
            WxProfileFieldRow(
                label = stringResource(R.string.wx_map_me_field_homes),
                value = homes.joinToString("、"),
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(Wx.line))
    }
}

/** 地点卡距离行文案：现代 m/km + 分钟；古代里 + 刻钟（V7 §5.8）。 */
@Composable
private fun wxMapDistanceText(info: WxMapDistanceInfo, ancient: Boolean): String {
    return if (ancient) {
        stringResource(
            R.string.wx_map_distance_ancient,
            stringResource(R.string.wx_map_unit_li, wxMapFormatAmount(info.meters / 500f)),
            wxMapQuarterHours(info.minutes),
        )
    } else {
        val amount = if (info.meters < 1000f) {
            stringResource(R.string.wx_map_unit_m, info.meters.roundToInt())
        } else {
            stringResource(R.string.wx_map_unit_km, wxMapFormatAmount(info.meters / 1000f))
        }
        stringResource(R.string.wx_map_distance_modern, amount, info.minutes)
    }
}

/** 「谁在这里」列表：头像 + 名 + 性别 + 近况；点行进个人卡。 */
@Composable
private fun WxMapPeopleList(people: List<WxMapPerson>, onPersonTap: (WxMapPerson) -> Unit, modifier: Modifier = Modifier) {
    val mc = wxMapColors()
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.wx_map_who_here),
            fontSize = 12.sp,
            color = Wx.fg2,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (people.isEmpty()) {
            Text(
                stringResource(R.string.wx_map_no_one),
                fontSize = 14.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        } else {
            Column(
                Modifier
                    .heightIn(max = 200.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                people.forEachIndexed { i, person ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPersonTap(person) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        WxAvatar(file = person.avatarFile, name = person.name, size = 38.dp, corner = 8.dp)
                        Column(Modifier.padding(start = 10.dp).weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(person.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Wx.fg0, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                WxGenderBadge(person.gender, Modifier.padding(start = 5.dp))
                            }
                            val moodText = person.statusText.ifBlank { person.profile }
                            if (moodText.isNotBlank()) {
                                Text(moodText, fontSize = 12.sp, color = Wx.fg2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (person.mood != null) {
                            Spacer(Modifier.width(6.dp))
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .background(wxMapMoodColor(person.mood, mc), CircleShape),
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text("›", fontSize = 18.sp, color = Wx.fg3)
                    }
                    if (i < people.lastIndex) {
                        Box(
                            Modifier
                                .padding(start = 64.dp)
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(Wx.line),
                        )
                    }
                }
            }
        }
    }
}