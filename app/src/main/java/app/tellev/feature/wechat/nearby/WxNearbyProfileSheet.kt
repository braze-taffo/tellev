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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxGenderBadge
import app.tellev.feature.wechat.WxProfileFieldRow
import app.tellev.feature.wechat.WxSheetActionButton
import app.tellev.feature.wechat.WxTextButton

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
) {
    val promoted = person.promotedContactId != null
    val profile = person.profile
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
                val worldEntryText = rememberWorldEntryText(person)
                // 头部：大头像 + 姓名 / 性别 / 地点 / 状态。
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    WxAvatar(file = rememberNearbyAvatarFile(person), name = person.name, size = 64.dp, corner = 12.dp)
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
                        Text(
                            placeName.ifBlank { stringResource(R.string.wx_nearby_unknown_place) },
                            fontSize = 13.sp,
                            color = Wx.fg1,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        if (person.statusText.isNotBlank()) {
                            Text(
                                person.statusText,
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
                // 档案字段。
                val identity = profile.identity
                val appearance = profile.appearance
                val figure = profile.figure
                val personality = profile.personality
                val speech = profile.speechStyle
                val relations = profile.relations
                val bio = profile.bio
                val hasProfile = listOf(identity, appearance, figure, personality, speech, relations, bio).any { it.isNotBlank() }
                Column(Modifier.padding(top = 12.dp)) {
                    Text(
                        stringResource(R.string.wx_person_profile_title),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Wx.fg1,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                    if (!hasProfile) {
                        if (worldEntryText.isNotBlank()) {
                            Text(
                                stringResource(R.string.wx_person_worldbook_profile),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Wx.fg2,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                            Text(
                                worldEntryText,
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                                color = Wx.fg0,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        } else {
                            Text(
                                stringResource(R.string.wx_person_unknown),
                                fontSize = 13.sp,
                                color = Wx.fg2,
                            )
                        }
                    }
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_identity), identity)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_appearance), appearance)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_figure), figure)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_personality), personality)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_speech), speech)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_relations), relations)
                    WxProfileFieldRow(stringResource(R.string.wx_person_field_bio), bio)
                }
                if (person.recentNotes.isNotEmpty()) {
                    Text(
                        stringResource(R.string.wx_person_field_notes),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Wx.fg1,
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                    )
                    person.recentNotes.take(4).forEach { note ->
                        Text(
                            "· $note",
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = Wx.fg0,
                            modifier = Modifier.padding(vertical = 1.dp),
                        )
                    }
                }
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
    }
}

/** 世界书角色（第 2 类）实时读条目正文当档案（条目被改跟着变）。 */
@Composable
private fun rememberWorldEntryText(person: WxNearbyPerson): String {
    val ref = person.worldBookRef
    val graph = LocalTellevGraph.current
    var text by remember(ref?.bookId, ref?.entryId) { mutableStateOf("") }
    LaunchedEffect(ref?.bookId, ref?.entryId) {
        if (ref == null || ref.bookId.isBlank() || ref.entryId.isBlank()) {
            text = ""
            return@LaunchedEffect
        }
        text = runCatching {
            graph.dataStore.readWorldBook(ref.bookId).entries.firstOrNull { it.id == ref.entryId }?.content.orEmpty()
        }.getOrDefault("").trim()
    }
    return text
}