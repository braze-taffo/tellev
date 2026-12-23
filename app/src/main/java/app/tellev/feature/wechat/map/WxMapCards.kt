package app.tellev.feature.wechat.map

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxPlace
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxCardActionButton
import app.tellev.feature.wechat.WxGenderBadge
import app.tellev.feature.wechat.WxProfileFieldRow
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.wxMapColors

// ----------------------------------------------------------------------
// 底部卡片（设计纪要 §15.2）：自制浮层（WxActionSheet 只能放动作项，展示不了富内容）
// ----------------------------------------------------------------------

/** 底部卡片当前展示的对象：地点 / 雾团 / 个人卡。 */
internal sealed interface WxMapSelection {
    data class Place(val place: WxPlace) : WxMapSelection
    data class Fog(val region: WxFogRegion) : WxMapSelection
    data class Person(val person: WxMapPerson) : WxMapSelection
}

/** 地点类型 → 名称（type ∈ home|work|school|cafe|park|hospital|shop|road|other）。 */
internal fun wxMapTypeLabelRes(type: String): Int = when (type) {
    "home" -> R.string.wx_map_type_home
    "work" -> R.string.wx_map_type_work
    "school" -> R.string.wx_map_type_school
    "cafe" -> R.string.wx_map_type_cafe
    "park" -> R.string.wx_map_type_park
    "hospital" -> R.string.wx_map_type_hospital
    "shop" -> R.string.wx_map_type_shop
    "road" -> R.string.wx_map_type_road
    else -> R.string.wx_map_type_other
}

/**
 * 点图钉 / 雾团 / 头像弹出的底部卡片：scrim 吃掉点击关卡片，卡片圆角浮在底部、
 * 内容超出滚动。地点卡有「去这里·偶遇」与「改名」；个人卡有「看档案」「发消息」。
 */
@Composable
internal fun WxMapBottomCard(
    selection: WxMapSelection,
    peopleHere: List<WxMapPerson>,
    onDismiss: () -> Unit,
    onPersonTap: (WxMapPerson) -> Unit,
    onEncounter: (WxPlace) -> Unit,
    onRenamePlace: (WxPlace) -> Unit,
    onOpenProfile: (WxMapPerson) -> Unit,
    onMessage: (WxMapPerson) -> Unit,
    modifier: Modifier = Modifier,
) {
    val mc = wxMapColors()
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
                    selection.place, peopleHere, onPersonTap, onEncounter, onRenamePlace, onOpenProfile, onMessage,
                )
                is WxMapSelection.Fog -> FogCard(selection.region, peopleHere, onPersonTap)
                is WxMapSelection.Person -> PersonCard(selection.person, onOpenProfile, onMessage)
            }
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(mc.blockLine),
            )
            WxTextButton(text = stringResource(R.string.wx_close), onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** 卡片标题行：名字 + 类型小签 / 性别小签。 */
@Composable
private fun CardTitle(
    name: String,
    tag: String?,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Wx.fg0, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (tag != null) {
                Text(tag, fontSize = 12.sp, color = Wx.fg1, modifier = Modifier.padding(top = 2.dp))
            }
        }
        if (trailing != null) {
            trailing()
        }
    }
}

/** 本地地点卡：名 / 类型 / 描述 / 谁在这里 / 看档案 · 发消息（单人时） · 偶遇。 */
@Composable
private fun PlaceCard(
    place: WxPlace,
    people: List<WxMapPerson>,
    onPersonTap: (WxMapPerson) -> Unit,
    onEncounter: (WxPlace) -> Unit,
    onRenamePlace: (WxPlace) -> Unit,
    onOpenProfile: (WxMapPerson) -> Unit,
    onMessage: (WxMapPerson) -> Unit,
) {
    val mc = wxMapColors()
    Column(Modifier.fillMaxWidth()) {
        CardTitle(
            name = place.displayName,
            tag = stringResource(wxMapTypeLabelRes(place.type)),
            trailing = {
                WxTextButton(
                    text = stringResource(R.string.wx_map_rename),
                    onClick = { onRenamePlace(place) },
                    modifier = Modifier.height(36.dp),
                )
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
        Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(mc.blockLine))
    }
}

/** 远方雾团卡：区域描述 + 谁在这里；点人进个人卡（雾团没有偶遇，§13）。 */
@Composable
private fun FogCard(region: WxFogRegion, people: List<WxMapPerson>, onPersonTap: (WxMapPerson) -> Unit) {
    val mc = wxMapColors()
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
        Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp).fillMaxWidth().height(1.dp).background(mc.blockLine))
    }
}

/** 个人卡：头像 / 性别 / 心情 / 近况 / 完整档案字段 / 最近小动态 + 看档案 · 发消息。 */
@Composable
private fun PersonCard(
    person: WxMapPerson,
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
            val hasProfile = listOf(
                person.identity, person.appearance, person.figure, person.personality,
                person.speechStyle, person.relations, person.bio,
            ).any { it.isNotBlank() }
            if (hasProfile) {
                Column(Modifier.padding(top = 8.dp)) {
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_identity), person.identity)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_appearance), person.appearance)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_figure), person.figure)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_personality), person.personality)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_speech), person.speechStyle)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_relations), person.relations)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_bio), person.bio)
                }
            } else if (person.profile.isNotBlank()) {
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
            WxCardActionButton(
                text = stringResource(R.string.wx_map_send_message),
                primary = true,
                onClick = { onMessage(person) },
                modifier = Modifier.height(38.dp).weight(1f),
            )
        }
        Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(mc.blockLine))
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