package app.tellev.feature.wechat.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.wxTimeKnown
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxPrimaryButton
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.WxTextField
import java.util.Calendar

// ----------------------------------------------------------------------
// 纯函数（JVM 可测）：本地模板开场 / AI 提示词与解析（设计纪要 §15.3 / §18.7）
// ----------------------------------------------------------------------

/** 微信时间段词（0–6 凌晨 / 6–12 上午 / 12–18 午后 / 18–24 夜里），与 nearbySegmentKey 的四段一致。 */
internal fun wxMapDayWord(hourOfDay: Int): String = when (hourOfDay) {
    in 0..5 -> "凌晨"
    in 6..11 -> "上午"
    in 12..17 -> "午后"
    else -> "夜里"
}

internal fun wxMapDayWord(nowMillis: Long): String {
    if (!wxTimeKnown(nowMillis)) return "午后"
    val cal = Calendar.getInstance()
    cal.timeInMillis = nowMillis
    return wxMapDayWord(cal.get(Calendar.HOUR_OF_DAY))
}

/** 地点类型 → 中文（提示词与本地模板用）。home / road 只为未迁移的老档保留。 */
internal fun wxMapTypeZh(type: String): String = when (type) {
    "house" -> "住宅"
    "apartment" -> "公寓楼"
    "work" -> "公司"
    "school" -> "学校"
    "cafe" -> "咖啡店"
    "restaurant" -> "餐厅"
    "bar" -> "酒吧"
    "shop" -> "商店"
    "park" -> "公园"
    "hospital" -> "医院"
    "cinema" -> "影院"
    "gym" -> "健身房"
    "station" -> "车站"
    "hotel" -> "酒店"
    "square" -> "广场"
    "market" -> "集市"
    "courtyard" -> "宅院"
    "inn" -> "客栈"
    "teahouse" -> "茶楼"
    "yamen" -> "衙门"
    "temple" -> "寺庙"
    "clinic" -> "医馆"
    "stage" -> "戏台"
    "sect" -> "宗门"
    "cave" -> "洞府"
    "alchemy" -> "丹房"
    "arena" -> "演武场"
    "pavilion" -> "楼阁"
    "spring" -> "灵泉"
    "home" -> "家"
    "road" -> "路口"
    else -> "其他"
}

/**
 * 本地模板开场：零 AI 调用，按地点类型出句式、填时间段与地点名，末尾点出碰见谁。
 * 只写用户（「我」）这一侧的动作，不替对方写台词。
 */
internal fun localTemplateOpening(place: WxPlace, personName: String, nowMillis: Long): String {
    val t = wxMapDayWord(nowMillis)
    val name = place.displayName.ifBlank { wxMapTypeZh(place.type) }
    val body = when (place.type) {
        "house", "home" -> "$t，我拎着刚买的零食，在「$name」门口停了停，抬手敲了敲门。"
        "apartment" -> "$t，我进了「$name」的单元门，在楼道口停了停。"
        "courtyard" -> "$t，我在「$name」的院门前站定，抬手叩了叩门环。"
        "cave" -> "$t，我循着石阶走到「$name」的洞门前，往里探了探。"
        "work" -> "$t，我抱着一摞文件走进「$name」，在工位间穿行时放慢了脚步。"
        "school" -> "$t，我沿着「$name」的走廊往前走，顺手翻了翻手里的册子。"
        "cafe" -> "$t，我推开「$name」的门，挑了个靠窗的位子坐下，点了杯手冲。"
        "restaurant" -> "$t，我在「$name」里找了个位子坐下，翻了翻菜单。"
        "bar" -> "$t，我推开「$name」的门，吧台的灯还亮着。"
        "teahouse" -> "$t，我上了「$name」的二楼，挑了个靠窗的茶座。"
        "inn" -> "$t，我掀开「$name」的门帘，在靠门的桌子坐下。"
        "hotel" -> "$t，我走进「$name」的大堂，在前台附近等着。"
        "park" -> "$t，我沿着「$name」的小径慢慢走，在长椅边停下来歇脚。"
        "square" -> "$t，我走到「$name」中央，四周人来人往。"
        "hospital" -> "$t，我在「$name」的大厅取了号，找了个角落的位子坐下等。"
        "clinic" -> "$t，我在「$name」的候诊区找了个位子坐下。"
        "shop" -> "$t，我逛进「$name」，在货架间来回走了两趟。"
        "market" -> "$t，我在「$name」的摊位间逛了一圈，随手挑起货来。"
        "cinema" -> "$t，我在「$name」的取票机前停下，抬头看排片。"
        "gym" -> "$t，我在「$name」的器械区放下包，活动了一下手腕。"
        "station" -> "$t，我在「$name」的候车区站定，看着班次屏。"
        "yamen" -> "$t，我在「$name」的堂前站定，等里面的人出来。"
        "temple" -> "$t，我踏进「$name」的山门，香火味扑面而来。"
        "stage" -> "$t，我在「$name」的台下找了个位置，看台上正在走戏。"
        "sect" -> "$t，我沿着山道登上「$name」，在牌坊前停步。"
        "alchemy" -> "$t，我在「$name」外候着，炉火气从门缝里透出来。"
        "arena" -> "$t，我站在「$name」的场边，看台上正在过招。"
        "pavilion" -> "$t，我登上「$name」的顶层，凭栏望了望远处的街景。"
        "spring" -> "$t，我走到「$name」边，蹲下身掬了捧水。"
        "road" -> "$t，我在「$name」的路边站定，等着红绿灯跳转。"
        else -> "$t，我走到「$name」，环顾了一下四周。"
    }
    return "$body 碰巧，$personName 也在附近。"
}

/**
 * 偶遇开场的系统提示词：交代角色与硬性要求——只写用户侧动作 + 碰见谁 / 氛围钩子，
 * 不替对方写台词，只输出正文。
 */
internal fun buildEncounterSystemPrompt(): String = buildString {
    append("你在为微信「地图」的「去这里·偶遇」功能写一段开场白。")
    append("这份开场白以第一人称「我」（用户自己）的视角写成，之后会放进聊天输入框，由用户修改后自己发送。")
    append("硬性要求：只写「我」的动作、所见与处境；可以点出撞见了谁、现场的氛围钩子；")
    append("绝不要替对方说话、不要写对方的反应与决定，也不要替「我」发出对话式提问以外的台词。")
    append("篇幅两三句话，直接输出正文，不要解释、不要引号、不要小标题。")
}

/** 偶遇开场的用户侧输入：世界观 + 地点 + 在场的人 + 对方档案/心情 + 用户点题。 */
internal fun buildEncounterUserTurn(
    map: WxMapData,
    place: WxPlace,
    personName: String,
    personProfile: String,
    personMood: String?,
    personStatus: String,
    presentNames: List<String>,
    userHint: String,
): String = buildString {
    if (map.worldName.isNotBlank()) {
        append("世界观：${map.worldName}")
        if (map.style.isNotBlank()) append("（${map.style}）")
        appendLine()
    }
    append("地点：${place.displayName}")
    if (place.description.isNotBlank()) append("——${place.description}")
    appendLine()
    if (presentNames.isNotEmpty()) {
        append("此刻在场：${presentNames.joinToString("、")}")
        appendLine()
    }
    append("偶遇对象：$personName")
    val meta = buildList {
        if (!personMood.isNullOrBlank()) add("心情：$personMood")
        if (personStatus.isNotBlank()) add("近况：$personStatus")
    }
    if (meta.isNotEmpty()) append("（${meta.joinToString("；")}）")
    appendLine()
    if (personProfile.isNotBlank()) {
        append("对方档案：$personProfile")
        appendLine()
    }
    if (userHint.isNotBlank()) {
        append("用户点题：$userHint")
        appendLine()
    }
    append("请写「我」到这个地点、碰见对方的开场白。")
}

/** 解析模型输出：剥代码围栏 / 「开场白：」一类前缀 / 整段引号。 */
internal fun parseEncounterOpening(text: String): String {
    var s = text.trim()
    if (s.isEmpty()) return ""
    if (s.contains("```")) {
        s = s.lines().filterNot { it.trimStart().startsWith("```") }.joinToString("\n").trim()
    }
    for (p in listOf("开场白：", "开场白:", "【开场白】", "开场：", "开场:")) {
        if (s.startsWith(p)) {
            s = s.removePrefix(p).trim()
            break
        }
    }
    if (s.length >= 2) {
        val f = s.first()
        val l = s.last()
        if ((f == '「' && l == '」') || (f == '"' && l == '"') || (f == '『' && l == '』')) {
            s = s.substring(1, s.length - 1).trim()
        }
    }
    return s
}

// ----------------------------------------------------------------------
// 偶遇弹层（地点卡「去这里·偶遇」→ 选人 → 三选一 → 结果）
// ----------------------------------------------------------------------

private enum class WxEncounterStage { Pick, Choose, Hint, Result }

/**
 * 偶遇流程弹层（设计纪要 §15.3）：本地模板 / AI 设计 / 我来点题三档；AI 两档共用
 * [generate]（页面层包 runModuleGeneration + parse），结果先在弹层里预览，
 * 可「重新生成」，点「写进正文」回调 [onOpening]（由页面转正文输入框）。
 */
@Composable
internal fun WxMapEncounterSheet(
    map: WxMapData,
    place: WxPlace,
    people: List<WxMapPerson>,
    nowMillis: Long,
    busy: Boolean,
    onDismiss: () -> Unit,
    onOpening: (String) -> Unit,
    generate: (systemPrompt: String, userTurn: String, onResult: (String?) -> Unit) -> Unit,
) {
    var stage by remember { mutableStateOf(if (people.size > 1) WxEncounterStage.Pick else WxEncounterStage.Choose) }
    var person by remember { mutableStateOf(people.firstOrNull()) }
    var opening by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf("") }
    var regenerate by remember { mutableStateOf<(() -> Unit)?>(null) }

    // AI 两档共用：组装提示词 → 页面层 runModuleGeneration → 成功进结果页；
    // 失败由页面 reportError，留在当前档让用户重试。
    fun startAi(hintText: String) {
        val picked = person
        regenerate = { startAi(hintText) }
        runAi(
            map = map,
            place = place,
            person = picked,
            presentNames = people.mapNotNull { it.name.takeIf { n -> n.isNotBlank() } },
            hint = hintText,
            generate = generate,
        ) { text ->
            if (text != null) {
                opening = text
                stage = WxEncounterStage.Result
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Wx.fg0.copy(alpha = 0.24f))
                .clickable(onClick = onDismiss),
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .background(Wx.bg2)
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
                    .fillMaxWidth()
                    .padding(16.dp)
                    .height(320.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                when (stage) {
                    WxEncounterStage.Pick -> EncounterPick(people) { picked ->
                        person = picked
                        stage = WxEncounterStage.Choose
                    }
                    WxEncounterStage.Choose -> EncounterChoose(
                        place = place,
                        personName = person?.name.orEmpty(),
                        busy = busy,
                        onLocal = {
                            opening = localTemplateOpening(place, person?.name.orEmpty(), nowMillis)
                            regenerate = {
                                opening = localTemplateOpening(place, person?.name.orEmpty(), nowMillis)
                            }
                            stage = WxEncounterStage.Result
                        },
                        onAi = { startAi("") },
                        onHint = { stage = WxEncounterStage.Hint },
                    )
                    WxEncounterStage.Hint -> Column {
                        Text(
                            stringResource(R.string.wx_map_enc_hint),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Wx.fg0,
                        )
                        WxTextField(
                            value = hint,
                            onValueChange = { hint = it },
                            placeholder = stringResource(R.string.wx_map_enc_hint_ph),
                            minLines = 2,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp),
                        )
                        WxPrimaryButton(
                            text = stringResource(R.string.wx_map_enc_generate),
                            enabled = hint.isNotBlank() && !busy,
                            modifier = Modifier.padding(top = 12.dp),
                            onClick = { startAi(hint) },
                        )
                        WxTextButton(
                            text = stringResource(R.string.wx_close),
                            onClick = { stage = WxEncounterStage.Choose },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                    WxEncounterStage.Result -> Column {
                        Text(
                            place.displayName + " · " + stringResource(R.string.wx_map_enc_title),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Wx.fg0,
                        )
                        Text(
                            opening,
                            fontSize = 15.sp,
                            lineHeight = 24.sp,
                            color = Wx.fg1,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 14.dp),
                        ) {
                            WxPrimaryButton(
                                text = stringResource(R.string.wx_map_enc_use),
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    if (opening.isNotBlank()) onOpening(opening)
                                    onDismiss()
                                },
                            )
                            WxPrimaryButton(
                                text = stringResource(R.string.wx_map_enc_regen),
                                tonal = true,
                                enabled = !busy && regenerate != null,
                                modifier = Modifier.weight(1f),
                                onClick = { regenerate?.invoke() },
                            )
                        }
                        WxTextButton(
                            text = stringResource(R.string.wx_close),
                            onClick = { stage = WxEncounterStage.Choose },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                }
                if (busy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text(
                            stringResource(R.string.wx_map_enc_generating),
                            fontSize = 12.sp,
                            color = Wx.fg2,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
            WxTextButton(text = stringResource(R.string.wx_cancel), onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** 三选一：本地模板（零调用）/ AI 设计 / 我来点题。 */
@Composable
private fun EncounterChoose(
    place: WxPlace,
    personName: String,
    busy: Boolean,
    onLocal: () -> Unit,
    onAi: () -> Unit,
    onHint: () -> Unit,
) {
    Column {
        Text(
            stringResource(R.string.wx_map_enc_title) + " · " + place.displayName + (if (personName.isNotBlank()) " · $personName" else ""),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = Wx.fg0,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        EncounterOption(
            title = stringResource(R.string.wx_map_enc_local),
            desc = stringResource(R.string.wx_map_enc_local_desc),
            onClick = onLocal,
        )
        EncounterOption(
            title = stringResource(R.string.wx_map_enc_ai),
            desc = stringResource(R.string.wx_map_enc_ai_desc),
            enabled = !busy,
            onClick = onAi,
        )
        EncounterOption(
            title = stringResource(R.string.wx_map_enc_hint),
            desc = stringResource(R.string.wx_map_enc_hint_desc),
            enabled = !busy,
            onClick = onHint,
        )
    }
}

/** 单个选项行：标题 + 描述，整行可点。 */
@Composable
private fun EncounterOption(title: String, desc: String, enabled: Boolean = true, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Wx.bg1)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (enabled) Wx.fg0 else Wx.fg2)
        Text(desc, fontSize = 12.sp, color = Wx.fg2, modifier = Modifier.padding(top = 2.dp))
    }
}

/** 多人时先选一位偶遇对象。 */
@Composable
private fun EncounterPick(people: List<WxMapPerson>, onPick: (WxMapPerson) -> Unit) {
    Column {
        Text(
            stringResource(R.string.wx_map_enc_pick),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = Wx.fg0,
        )
        people.forEach { person ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Wx.bg1)
                    .clickable { onPick(person) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                WxAvatar(file = person.avatarFile, name = person.name, size = 32.dp, corner = 16.dp)
                Column(Modifier.padding(start = 10.dp)) {
                    Text(person.name, fontSize = 15.sp, color = Wx.fg0, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (person.statusText.isNotBlank()) {
                        Text(person.statusText, fontSize = 12.sp, color = Wx.fg2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** 组装提示词并交给页面层生成；结果回来先 parse，null = 失败（页面已 reportError）。 */
private fun runAi(
    map: WxMapData,
    place: WxPlace,
    person: WxMapPerson?,
    presentNames: List<String>,
    hint: String,
    generate: (systemPrompt: String, userTurn: String, onResult: (String?) -> Unit) -> Unit,
    onDone: (String?) -> Unit,
) {
    generate(
        buildEncounterSystemPrompt(),
        buildEncounterUserTurn(
            map = map,
            place = place,
            personName = person?.name.orEmpty(),
            personProfile = person?.profile.orEmpty(),
            personMood = person?.mood,
            personStatus = person?.statusText.orEmpty(),
            presentNames = presentNames,
            userHint = hint,
        ),
    ) { raw ->
        onDone(parseEncounterOpening(raw ?: ""))
    }
}
