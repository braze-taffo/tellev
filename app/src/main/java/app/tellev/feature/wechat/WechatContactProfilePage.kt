package app.tellev.feature.wechat

import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.tts.TtsPlayPhase
import app.tellev.core.tts.ttsVoiceLabel
import app.tellev.core.wechat.WX_GENDER_FEMALE
import app.tellev.core.wechat.WX_GENDER_MALE
import app.tellev.core.wechat.WX_GENDER_UNKNOWN
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatGreetingOps
import app.tellev.core.wechat.WechatRoutine
import app.tellev.feature.wechat.nearby.NearbyMoodChip
import app.tellev.feature.wechat.nearby.NearbyTag
import app.tellev.feature.wechat.nearby.WxNearbyTagFlow
import app.tellev.feature.wechat.nearby.wxNearbyTagState
import app.tellev.core.wechat.overall
import app.tellev.core.wechat.WxContact
import app.tellev.feature.tts.TtsEmotionSlider
import app.tellev.feature.tts.TtsVoiceTreeMenu
import app.tellev.feature.tts.TtsVoxCpm2Sliders
import app.tellev.feature.tts.TtsWaveBars
import app.tellev.feature.tts.ttsErrorMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 联系人资料页（屏幕级推入层，WechatScreen 根层挂载）：通讯录点头像 / 长按「设置朋友资料」、
 * 聊天窗口 ⋯「联系人资料」、顶栏「＋」添加联系人都进这里，不再是弹框。
 *
 * 就地编辑：每个输入框都有常驻标题（不再拿 placeholder 当标题，输入后看不出是哪一栏）。
 * 右上角「保存」只在有改动时出现；删除收在 ⋯ 菜单里（二次确认）；有未保存改动时返回先问
 * 「放弃修改？」。头像沿用即时落档（选图 / 裁剪 / AI 生成是异步流程，出图会回写头像路径，
 * 走「保存」草稿会被回写互相覆盖）；语音设置（音色 / 试听文本 / 情绪与 VoxCPM2 参数 /
 * 回复后自动生成语音）已纳入「保存」草稿。
 * 新建联系人（[WechatData.contact] 查不到）保存后直接进聊天。
 */
@Composable
internal fun WechatContactProfilePage(
    viewModel: WechatViewModel,
    data: WechatData,
    contactId: String,
    onBack: () -> Unit,
    /** 新建联系人保存后进它的私聊（微信的流程）。 */
    onOpenChat: (String) -> Unit,
    /** 攻略进度页（屏幕级推入层，盖在本页上）。 */
    onOpenRelationship: (String) -> Unit,
    /** 「TA 的朋友圈」（V2 §7.3 / §13.5：放在攻略进度旁边，屏幕级推入层）。 */
    onOpenMoments: (String) -> Unit = {},
    /** 盖在本页上的层（攻略页）开着时为 false：back 让给它们，不然会被本页的 BackHandler 抢走。 */
    backEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val graph = LocalTellevGraph.current
    val scope = rememberCoroutineScope()
    val stored = data.contact(contactId)
    val isNew = stored == null
    // 打开时的存档快照：改动检测以它为底；保存时以存档最新值为底，未动的字段不被快照回滚
    // （重新生成 / 批量出图落档后，头像路径等字段以落档为准）。
    val initial = remember(contactId) { stored ?: WxContact(id = contactId, nickname = "") }
    val latest = stored ?: initial
    val linkedPerson = WechatGreetingOps.linkedNearbyPerson(data, latest)
    val linkedProfile = linkedPerson?.profile
    // 状态标签（2026-12-28 单源）：与附近卡片 / 档案面板同一套 wxNearbyTagState。
    val contactTags = linkedPerson?.let { wxNearbyTagState(data, it) }
    // 统一档案（2026-12-24）：转正者读附近档案；AI 生成 / 世界书联系人的档案挂在联系人自己身上，
    // 资料页一并只读展示（隐藏层折叠，点开可看）。旧档 / 手动添加的空档案不显示这一区。
    val ownProfile = latest.profile.takeIf { it.hasContent() }
    val archiveProfile = linkedProfile ?: ownProfile
    /** 档案区展示的是附近档案（转正者）还是联系人自带档案；自带档案的关系 / 背景由上面的编辑框负责。 */
    val archiveIsLinked = linkedProfile != null
    // 详细档案的隐藏层默认折叠。
    var archiveHiddenExpanded by rememberSaveable(contactId) { mutableStateOf(false) }
    val relationship = data.relationships[contactId]

    var nickname by remember(contactId) { mutableStateOf(initial.nickname) }
    var remark by remember(contactId) { mutableStateOf(initial.remark) }
    // 统一档案：关系 / 人设编辑框读写 profile.relationToMe / profile.bio；旧档联系人的
    // relation / persona 文本回落显示（编辑后写进档案，旧字段同步保留）。
    var relation by remember(contactId) { mutableStateOf(initial.profile.relationToMe.ifBlank { initial.relation }) }
    var persona by remember(contactId) { mutableStateOf(initial.profile.bio.ifBlank { initial.persona }) }
    var gender by remember(contactId) { mutableStateOf(initial.gender) }
    var avatarPath by remember(contactId) { mutableStateOf(initial.avatarPath) }
    var avatarPrompt by remember(contactId) { mutableStateOf(initial.avatarPrompt) }
    var originalPath by remember(contactId) { mutableStateOf(initial.avatarOriginalPath) }
    var ttsVoice by remember(contactId) { mutableStateOf(initial.ttsVoice) }
    // VoxCPM2 联系人覆盖值：null = 跟随 App 设置的全局值（滑块上显示的就是全局当前值）。
    var ttsCfg by remember(contactId) { mutableStateOf(initial.ttsCfg) }
    var ttsTimesteps by remember(contactId) { mutableStateOf(initial.ttsTimesteps) }
    // IndexTTS 情绪的联系人覆盖值：与私聊 ⋯ 菜单的滑块读写同一份存档。
    var ttsEmotion by remember(contactId) { mutableStateOf(initial.ttsEmotion) }
    // 音色收藏是联系人级的（每个联系人各存一份，不跟 App 设置的全局收藏混用）。
    var ttsFavoriteVoices by remember(contactId) { mutableStateOf(initial.ttsFavoriteVoices) }
    // 回复后自动生成语音（联系人级开关）：每次回复落地后自动逐条合成新语音消息。
    var ttsAutoGenerate by remember(contactId) { mutableStateOf(initial.ttsAutoGenerate) }
    // 生成完自动播放（联系人级开关）：自动合成的语音完成后自动播一次。
    var ttsAutoPlay by remember(contactId) { mutableStateOf(initial.ttsAutoPlay) }
    val defaultPreviewText = stringResource(R.string.tts_preview_default_text)
    var ttsPreviewText by remember(contactId) {
        mutableStateOf(initial.ttsPreviewText.ifBlank { defaultPreviewText })
    }
    var ttsExpanded by rememberSaveable(contactId) { mutableStateOf(false) }
    var ttsVoiceMenu by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var cropSource by remember { mutableStateOf<android.net.Uri?>(null) }

    val genders = listOf(
        WX_GENDER_UNKNOWN to stringResource(R.string.wx_gender_unknown),
        WX_GENDER_MALE to stringResource(R.string.wx_gender_male),
        WX_GENDER_FEMALE to stringResource(R.string.wx_gender_female),
    )
    val ttsSettings by graph.ttsRuntime.settings.collectAsState()
    val ttsPlayback by graph.ttsPlayer.state.collectAsState()
    val generatingAvatar = contactId in viewModel.generatingAvatarIds.collectAsState().value

    fun draft(base: WxContact) = base.copy(
        nickname = nickname.trim(),
        remark = remark.trim(),
        // 有详细档案的联系人（转正者）：关系 / 人设 / 性别展示走链接档案，不在这里改（保留存档原值）。
        // 其余联系人：编辑框写进自带档案的 relationToMe / bio，旧字段同步（兼容直读方）。
        relation = if (linkedProfile != null) base.relation else relation.trim(),
        persona = if (linkedProfile != null) base.persona else persona.trim(),
        profile = if (linkedProfile != null) base.profile else base.profile.copy(
            relationToMe = relation.trim(),
            bio = persona.trim(),
        ),
        gender = if (linkedProfile != null) base.gender else gender,
        avatarPath = avatarPath,
        avatarOriginalPath = originalPath,
        avatarPrompt = avatarPrompt.trim(),
        ttsVoice = ttsVoice,
        ttsPreviewText = ttsPreviewText.trim(),
        ttsCfg = ttsCfg,
        ttsTimesteps = ttsTimesteps,
        ttsEmotion = ttsEmotion,
        ttsFavoriteVoices = ttsFavoriteVoices,
        ttsAutoGenerate = ttsAutoGenerate,
        ttsAutoPlay = ttsAutoPlay,
    )
    // 有改动 = 文本字段（含语音设置的全部字段：音色 / 试听文本 / cfg / steps）和打开时的快照
    // 不一样，或者选图 / 裁剪换了头像（选图不即时落档，AI 生成的落了——所以头像路径以存档
    // 最新值为底比）。昵称为空没有可保存的。
    val dirty = nickname.trim() != initial.nickname || remark.trim() != initial.remark ||
        relation.trim() != initial.profile.relationToMe.ifBlank { initial.relation } ||
        persona.trim() != initial.profile.bio.ifBlank { initial.persona } ||
        gender != initial.gender || avatarPrompt.trim() != initial.avatarPrompt ||
        avatarPath != latest.avatarPath || originalPath != latest.avatarOriginalPath ||
        ttsVoice != initial.ttsVoice ||
        // 试听文本输入框预填默认文本（存档为空时），dirty 也按同一基线比——直接比存档原值
        // 会把「预填的默认文本」误判成改动，一进页面保存按钮就出来（2026-12-24 实测）。
        ttsPreviewText.trim() != initial.ttsPreviewText.ifBlank { defaultPreviewText }.trim() ||
        ttsCfg != initial.ttsCfg || ttsTimesteps != initial.ttsTimesteps ||
        ttsEmotion != initial.ttsEmotion || ttsFavoriteVoices != initial.ttsFavoriteVoices ||
        ttsAutoGenerate != initial.ttsAutoGenerate ||
        ttsAutoPlay != initial.ttsAutoPlay
    val canSave = dirty && nickname.isNotBlank()

    fun requestBack() {
        if (dirty) confirmDiscard = true else onBack()
    }
    // 本页的返回键先于微信根层的各层 BackHandler（后组合优先）：有改动先确认，不改动就退出，
    // 绝不漏到底下的聊天窗口把它关了。
    BackHandler(enabled = backEnabled) { requestBack() }

    // 头像兜底（V5 §4.5）：联系人头像空时读关联附近档案的（陌生人出图回写前的展示口径）。
    val linkedAvatarPath = linkedPerson?.avatarPath?.takeIf { it.isNotBlank() }
    val avatarFile = avatarPath.takeIf { it.isNotBlank() }?.let {
        java.io.File(graph.dataStore.layout.root.toFile(), it).takeIf { f -> f.isFile }
    } ?: linkedAvatarPath?.let {
        java.io.File(graph.dataStore.layout.root.toFile(), it).takeIf { f -> f.isFile }
    } ?: rememberWxAvatarFile(initial)
    // AI 头像的原图还在：点头像直接进裁剪框重新裁，不用重新选图。
    val originalFile = originalPath.takeIf { it.isNotBlank() }?.let {
        java.io.File(graph.dataStore.layout.root.toFile(), it).takeIf { f -> f.isFile }
    }
    val pickAvatar = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            // 先把整张图存成原图（异步，通常赶在裁剪保存之前完成）；再进裁剪框。
            scope.launch {
                val bytes = withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                }
                if (bytes != null) {
                    viewModel.saveContactAvatarOriginal(contactId, bytes, avatarOriginalExtension(context, uri)) { rel ->
                        originalPath = rel
                    }
                }
            }
            cropSource = uri
        }
    }

    // 语音设置卡片（提前到基本信息里、备注下面）：收起时只有一行当前音色，展开后是
    // 音色下拉、试听文本和试听按钮。语音即时落档，不计入「保存」。新建联系人没有存档
    // 可写，整块不显示。
    @Composable
    fun ContactVoiceSettings() {
        if (!viewModel.canUseVoice()) return
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            // 展开态：整块（含标题行）套一个中性细线圆角框 + 内边距，和收起态一眼可辨；
            // 不用品牌绿粗框（太扎眼），内部四边留白避免滑块/开关贴边（2026-12-22 用户要求）。
            val cardShape = RoundedCornerShape(10.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(if (ttsExpanded) Modifier.border(1.dp, Wx.lineStrong, cardShape) else Modifier)
                    .padding(
                        horizontal = if (ttsExpanded) 12.dp else 0.dp,
                        vertical = if (ttsExpanded) 10.dp else 0.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .then(if (ttsExpanded) Modifier else Modifier.background(Wx.bg1))
                        .clickable {
                            if (!ttsSettings.isReady()) {
                                Toast.makeText(context, context.getString(R.string.tts_not_ready_contact), Toast.LENGTH_SHORT).show()
                            } else {
                                ttsExpanded = !ttsExpanded
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    WxIconChip(WxIcVoice, Wx.brand, size = 24.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.wx_tts_settings), fontSize = 15.sp, color = Wx.fg0)
                        if (ttsVoice.isNotBlank()) {
                            // 已选音色：整块高亮（微信绿实底+白字），收起态一眼能看出当前选了什么。
                            Text(
                                ttsVoiceLabel(ttsVoice),
                                fontSize = 12.sp,
                                color = Color.White,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Wx.brand)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        } else {
                            Text(
                                stringResource(R.string.wx_tts_settings_hint),
                                fontSize = 12.sp,
                                color = Wx.fg2,
                            )
                        }
                    }
                }
                if (ttsExpanded && ttsSettings.isReady()) {
                val voices = ttsSettings.conn().voices
                // IndexTTS 情绪对该联系人独立生效：显示存档覆盖值，没存过就显示 App 全局当前
                // 值；改动进草稿，点右上角「保存」才落档（缓存按 联系人+情绪 区分）。与私聊
                // ⋯ 菜单的滑块是同一份存档（那边动了这边保存时以存档最新值为底，不回滚）。
                if (ttsSettings.supportsEmotion()) {
                    TtsEmotionSlider(
                        emotion = ttsEmotion ?: ttsSettings.emotion,
                        onEmotionChange = { next -> ttsEmotion = next },
                        activeColor = Wx.brand,
                        inactiveColor = Wx.fg1,
                    )
                }
                // VoxCPM2 的两个引擎参数对该联系人独立生效：显示存档覆盖值，没存过就显示 App
                // 全局当前值；改动进草稿，点右上角「保存」才落档（缓存按 联系人+音色+参数+文本 区分）。
                if (ttsSettings.supportsVoxCpm2Params()) {
                    TtsVoxCpm2Sliders(
                        cfgValue = ttsCfg ?: ttsSettings.cfgValue,
                        timesteps = ttsTimesteps ?: ttsSettings.inferenceTimesteps,
                        onCfgChange = { next -> ttsCfg = next },
                        onTimestepsChange = { next -> ttsTimesteps = next },
                        activeColor = Wx.brand,
                        inactiveColor = Wx.fg1,
                    )
                    Text(stringResource(R.string.wx_tts_params_hint), fontSize = 11.sp, color = Wx.fg2)
                }
                ProfileFieldRow(stringResource(R.string.wx_tts_voice_label)) {
                    // 音色下拉用目录树弹层（与设置页同一组件，微信配色）：层级一目了然，
                    // 打开自动定位到当前选中项，长列表不用从头翻。
                    var voiceAnchorPx by remember { mutableIntStateOf(0) }
                    val density = LocalDensity.current
                    Box(Modifier.onSizeChanged { voiceAnchorPx = it.width }) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .background(Wx.bg2)
                                .border(1.dp, Wx.line, RoundedCornerShape(4.dp))
                                .clickable { ttsVoiceMenu = true }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (ttsVoice.isBlank()) stringResource(R.string.wx_tts_voice_placeholder) else ttsVoiceLabel(ttsVoice),
                                fontSize = 15.sp,
                                color = if (ttsVoice.isBlank()) Wx.fg2 else Wx.fg0,
                                modifier = Modifier.weight(1f),
                            )
                            Text("▾", fontSize = 12.sp, color = Wx.fg2)
                        }
                        if (ttsVoiceMenu) {
                            TtsVoiceTreeMenu(
                                voices = voices,
                                selected = ttsVoice,
                                anchorWidth = with(density) { voiceAnchorPx.toDp() },
                                onDismiss = { ttsVoiceMenu = false },
                                onSelect = { voice ->
                                    ttsVoice = voice
                                    ttsVoiceMenu = false
                                },
                                favorites = ttsFavoriteVoices,
                                onToggleFavorite = { voice ->
                                    val target = voice.trim().replace('\\', '/')
                                    if (target.isNotEmpty()) {
                                        ttsFavoriteVoices =
                                            if (ttsFavoriteVoices.any { it.trim().replace('\\', '/') == target }) {
                                                ttsFavoriteVoices.filterNot { it.trim().replace('\\', '/') == target }
                                            } else {
                                                ttsFavoriteVoices + target
                                            }
                                    }
                                },
                                bg = Wx.bg1,
                                fg0 = Wx.fg0,
                                fg2 = Wx.fg2,
                                line = Wx.line,
                                accent = Wx.brand,
                            )
                        }
                    }
                }
                ProfileFieldBlock(label = stringResource(R.string.wx_tts_preview_text)) {
                    WxTextField(ttsPreviewText, { ttsPreviewText = it }, minLines = 2, maxLines = 4)
                }
                val previewKey = "contact-preview-$contactId"
                val synthesizing = ttsPlayback.key == previewKey && ttsPlayback.phase == TtsPlayPhase.SYNTHESIZING
                val playing = ttsPlayback.key == previewKey && ttsPlayback.phase == TtsPlayPhase.PLAYING
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(WxDim.BUTTON_HEIGHT.dp)
                        .background(
                            Wx.brand.copy(alpha = if (ttsVoice.isBlank()) 0.4f else 1f),
                            RoundedCornerShape(WxDim.BUTTON_CORNER.dp),
                        )
                        .clickable {
                            when {
                                ttsVoice.isBlank() -> Toast.makeText(
                                    context,
                                    context.getString(R.string.wx_tts_no_voice),
                                    Toast.LENGTH_SHORT,
                                ).show()
                                ttsPreviewText.isBlank() -> Toast.makeText(
                                    context,
                                    context.getString(R.string.tts_preview_need_text),
                                    Toast.LENGTH_SHORT,
                                ).show()
                                else -> {
                                    val voice = ttsVoice
                                    val text = ttsPreviewText
                                    // 试听按当前草稿值来（所见即所得），不再即时写回存档；
                                    // 联系人覆盖的情绪 / cfg / steps 一并传给合成与缓存。
                                    graph.ttsPlayer.play(
                                        key = previewKey,
                                        synthesize = {
                                            check(viewModel.canUseVoice())
                                            graph.ttsRuntime.synthesizeInteractive(
                                                context = viewModel.voiceCaller,
                                                key = previewKey,
                                                voice = voice,
                                                rawText = text,
                                                contactId = contactId,
                                                cfgValue = ttsCfg,
                                                inferenceTimesteps = ttsTimesteps,
                                                emotionOverride = ttsEmotion,
                                            )
                                        },
                                        onError = { error ->
                                            Toast.makeText(context, ttsErrorMessage(context, error), Toast.LENGTH_SHORT).show()
                                        },
                                    )
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        when {
                            synthesizing -> {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(R.string.tts_preview_synthesizing),
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            playing -> {
                                TtsWaveBars(color = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(R.string.tts_preview_playing),
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            else -> Text(
                                stringResource(R.string.wx_tts_preview_button),
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                Text(stringResource(R.string.wx_tts_preview_hint), fontSize = 11.sp, color = Wx.fg2)
                // 回复后自动生成语音：开关进草稿，点右上角「保存」落档（与其余语音参数一致）。
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.wx_tts_auto_generate), fontSize = 15.sp, color = Wx.fg0)
                        Text(
                            stringResource(R.string.wx_tts_auto_generate_hint),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = Wx.fg2,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = ttsAutoGenerate,
                        onCheckedChange = { ttsAutoGenerate = it },
                    )
                }
                // 生成完自动播放：开关进草稿，点右上角「保存」落档。
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.wx_tts_auto_play), fontSize = 15.sp, color = Wx.fg0)
                        Text(
                            stringResource(R.string.wx_tts_auto_play_hint),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = Wx.fg2,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = ttsAutoPlay,
                        onCheckedChange = { ttsAutoPlay = it },
                    )
                }
            }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        WxTopBar(
            title = stringResource(if (isNew) R.string.wx_contact_new else R.string.wx_contact_edit),
            onBack = { requestBack() },
            actions = {
                // 有改动才出现「保存」（微信的「完成」位置）。
                if (canSave) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Wx.brand)
                            .clickable {
                                viewModel.saveContact(draft(latest))
                                if (isNew) viewModel.openSingleChat(contactId) { onOpenChat(it) }
                                onBack()
                            }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            stringResource(R.string.wx_save),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                }
                // 删除收在 ⋯ 里（新建的没有可删的）。
                if (!isNew) {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            WxIcon(WxIcMore, contentDescription = null, tint = Wx.fg0)
                        }
                        // 用 M3 的 DropdownMenuItem（按内容定宽）：WxMenuItem 的 fillMaxWidth 在这里
                        // 顶着右边界的锚点上会撑成整屏宽、伸到屏幕外。
                        WxDarkMenu(expanded = menuOpen, onDismiss = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wx_contact_delete_menu), color = Wx.red) },
                                onClick = {
                                    menuOpen = false
                                    confirmDelete = true
                                },
                            )
                        }
                    }
                }
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, bottom = 24.dp),
        ) {
            // ── 头像 ──
            WxCellsGroup {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box {
                        // 裁圆只作用在头像上：外层不裁，右下角的相机标才不会被圆切掉。
                        Box(
                            Modifier
                                .clip(CircleShape)
                                .clickable {
                                    if (originalFile != null) {
                                        cropSource = android.net.Uri.fromFile(originalFile)
                                    } else {
                                        pickAvatar.launch("image/*")
                                    }
                                },
                        ) {
                            WxAvatar(file = avatarFile, name = initial.displayName().ifBlank { "?" }, size = 76.dp, corner = 38.dp)
                        }
                        // 右下角的小相机标：提示头像可以点。
                        Box(
                            Modifier
                                .align(Alignment.BottomEnd)
                                .size(24.dp)
                                .background(Color.White, CircleShape)
                                .border(1.dp, Wx.line, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            WxIcon(WxIcCamera, contentDescription = null, tint = Color(0xFF2B2B2B), modifier = Modifier.size(15.dp))
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(
                            stringResource(R.string.wx_avatar_change),
                            fontSize = 13.sp,
                            color = Wx.link,
                            modifier = Modifier
                                .clickable { pickAvatar.launch("image/*") }
                                .padding(vertical = 4.dp),
                        )
                        // AI 生成头像写进联系人的存档：新建的还没存档，存了再来。
                        if (!isNew) Text(
                            stringResource(
                                when {
                                    generatingAvatar -> R.string.wx_avatar_generating_one
                                    avatarPrompt.isBlank() -> R.string.wx_avatar_generate
                                    else -> R.string.wx_avatar_regen
                                },
                            ),
                            fontSize = 13.sp,
                            color = if (generatingAvatar) Wx.fg2 else Wx.link,
                            modifier = Modifier
                                .clickable(enabled = !generatingAvatar) {
                                    viewModel.generateContactAvatar(contactId, avatarPrompt.trim().ifBlank { null }) { ok, avatarRel, originalRel ->
                                        if (ok) {
                                            avatarPath = avatarRel
                                            originalPath = originalRel
                                        }
                                    }
                                }
                                .padding(vertical = 4.dp),
                        )
                    }
                    // 头像下方的状态标签（2026-12-28）：世界书 / 新回复 N / 保留 / 新朋友圈 +N。
                    // 好友标签在本页冗余，新招呼 / 待回复 / 聊过归联系人流程，不在这里重复。
                    contactTags?.let { tags ->
                        if (tags.worldBook || tags.newReplyCount > 0 || tags.keep || tags.newPosts > 0) {
                            Spacer(Modifier.height(10.dp))
                            WxNearbyTagFlow(
                                tags.copy(
                                    promoted = false,
                                    newGreetingCount = 0,
                                    awaitingReply = false,
                                    hasReplied = false,
                                ),
                                onRemoveKeep = linkedPerson?.let { person ->
                                    { viewModel.nearbyModule.dismissKeepTag(person.id) }
                                },
                            )
                        }
                    }
                }
            }

            // ── 攻略进度 + TA 的朋友圈（放在头像下面：攻略进度自带「攻略进度」四个字，不加节标题） ──
            if (!isNew) {
                WxCellsGroup {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenRelationship(contactId) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        WxIconChip(WxIcLikeFilled, Wx.heart, size = 24.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            stringResource(R.string.wx_rel_entry),
                            fontSize = 15.sp,
                            color = Wx.fg0,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            if (relationship != null) "${relationship.overall}%" else stringResource(R.string.wx_rel_unanalyzed),
                            fontSize = 13.sp,
                            color = if (relationship != null) Wx.heart else Wx.fg2,
                        )
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = Wx.fg2,
                            modifier = Modifier.size(width = 12.dp, height = 24.dp),
                        )
                    }
                    // TA 的朋友圈（V2 §13.5：完整互动，与主朋友圈一致）。
                    ProfileDivider()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenMoments(contactId) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        WxIconChip(WxIcCamera, Wx.brand, size = 24.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            stringResource(R.string.wx_profile_entry_moments),
                            fontSize = 15.sp,
                            color = Wx.fg0,
                            modifier = Modifier.weight(1f),
                        )
                        // 新朋友圈红点 + 条数（2026-12-28：与档案面板同口径，changeMark.newPosts）。
                        val newPosts = linkedPerson?.changeMark?.newPosts ?: 0
                        if (newPosts > 0) {
                            NearbyTag(
                                text = stringResource(R.string.wx_nearby_new_moments, newPosts),
                                color = Wx.moments,
                            )
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = Wx.fg2,
                            modifier = Modifier.size(width = 12.dp, height = 24.dp),
                        )
                    }
                }
            }

            // ── TA 的近况（2026-12-28）：有动态档案的联系人才显示，实时读存档、不进保存草稿。──
            if (linkedPerson != null && !isNew) {
                val effective = WechatRoutine.effectiveNearby(data, linkedPerson, data.nowMillis)
                // 显示兜底（2026-12-28）：档案没地点时，联系人的位置链（contactDefaults）兜底。
                val dynamicPlace = WechatRoutine.displayNearbyPlaceName(data, linkedPerson, data.nowMillis)
                val shownPlace = data.map?.places?.firstOrNull { it.name == dynamicPlace }?.displayName
                    ?: dynamicPlace
                val dynamicStatus = effective?.second ?: linkedPerson.statusText
                val hasDynamic = linkedPerson.mood?.mood?.isNotBlank() == true ||
                    dynamicStatus.isNotBlank() || shownPlace.isNotBlank() || linkedPerson.recentNotes.isNotEmpty()
                if (hasDynamic) {
                    WxSectionTitle(stringResource(R.string.wx_person_dynamic_title))
                    WxCellsGroup {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            linkedPerson.mood?.takeIf { it.mood.isNotBlank() }?.let { mood ->
                                NearbyMoodChip(mood = mood.mood, reason = mood.reason)
                                Spacer(Modifier.height(6.dp))
                            }
                            if (shownPlace.isNotBlank()) {
                                ProfileReadRow(stringResource(R.string.wx_activity_place_label), shownPlace)
                            }
                            if (dynamicStatus.isNotBlank()) {
                                ProfileReadRow(stringResource(R.string.wx_person_field_status), dynamicStatus)
                            }
                            if (linkedPerson.recentNotes.isNotEmpty()) {
                                Text(
                                    stringResource(R.string.wx_person_field_notes),
                                    fontSize = 13.sp,
                                    color = Wx.fg2,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                                linkedPerson.recentNotes.take(3).forEach { note ->
                                    Text("· $note", fontSize = 14.sp, lineHeight = 20.sp, color = Wx.fg0)
                                }
                            }
                        }
                    }
                }
            }

            // ── 基本信息 ──
            WxSectionTitle(stringResource(R.string.wx_profile_section_basic))
            WxCellsGroup {
                ProfileFieldRow(stringResource(R.string.wx_field_nickname), required = true) {
                    WxTextField(nickname, { nickname = it }, placeholder = stringResource(R.string.wx_field_nickname_required), singleLine = true)
                }
                ProfileDivider()
                ProfileFieldRow(stringResource(R.string.wx_field_remark), hint = stringResource(R.string.wx_field_remark_hint)) {
                    WxTextField(remark, { remark = it }, singleLine = true)
                }
                // ── 语音设置（提前到备注下面；新建的还没存档，即时落档无处可写：不显示） ──
                if (!isNew) {
                    ProfileDivider()
                    ContactVoiceSettings()
                }
                if (linkedProfile == null) {
                    ProfileDivider()
                    ProfileFieldRow(stringResource(R.string.wx_field_relation), hint = stringResource(R.string.wx_field_relation_hint)) {
                        WxTextField(relation, { relation = it }, singleLine = true)
                    }
                    ProfileDivider()
                    ProfileFieldRow(stringResource(R.string.wx_field_gender)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            genders.forEach { (value, label) ->
                                RadioButton(selected = gender == value, onClick = { gender = value })
                                Text(label, fontSize = 14.sp, color = Wx.fg0)
                            }
                        }
                    }
                    ProfileDivider()
                    ProfileFieldBlock(
                        label = stringResource(R.string.wx_field_persona),
                        hint = stringResource(R.string.wx_field_persona_hint),
                    ) {
                        WxTextField(persona, { persona = it }, minLines = 3, maxLines = 8)
                    }
                }
            }

            // ── 详细档案（统一档案，只读）：转正者读附近档案，AI 生成 / 世界书联系人读自带档案。 ──
            // 自带档案的「与我的关系 / 背景」由上面的编辑框负责，不在这里重复；隐藏层默认折叠，
            // 点标题展开——联系人已经是好友，不做陌生人的隐藏门槛。
            if (archiveProfile != null) {
                val profile = archiveProfile
                WxSectionTitle(stringResource(R.string.wx_person_profile_title))
                WxCellsGroup {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_signature), profile.signature)
                        WxProfileFieldRow(
                            stringResource(R.string.wx_person_field_age),
                            if (profile.age > 0) {
                                stringResource(R.string.wx_person_age_value, profile.age)
                            } else {
                                profile.ageBand
                            },
                        )
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_identity), profile.identity)
                        if (archiveIsLinked) WxProfileFieldRow(stringResource(R.string.wx_person_field_relation_to_me), profile.relationToMe)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_appearance), profile.appearance)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_figure), profile.figure)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_speech), profile.speechStyle)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_catchphrase), profile.catchphrase)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_addressing), profile.addressing)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_reply_rhythm), profile.replyRhythm)
                        WxProfileFieldRow(stringResource(R.string.wx_person_field_text_habit), profile.textHabit)
                    }
                }
                val hidden = profile.hidden
                val hasHidden = listOf(
                    hidden.jobReal, hidden.economy, hidden.hobbies, hidden.loveStatus,
                    hidden.schedule, hidden.socialClass, hidden.intentDetail, hidden.secret, hidden.weakness,
                    profile.personality, profile.relations,
                    if (archiveIsLinked) profile.bio else "",
                ).any { it.isNotBlank() }
                if (hasHidden) {
                    WxCellsGroup {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { archiveHiddenExpanded = !archiveHiddenExpanded }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Text(
                                stringResource(R.string.wx_person_hidden_title),
                                fontSize = 14.sp,
                                color = Wx.fg0,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                stringResource(
                                    if (archiveHiddenExpanded) R.string.wx_profile_hidden_collapse
                                    else R.string.wx_profile_hidden_expand
                                ),
                                fontSize = 13.sp,
                                color = Wx.fg2,
                            )
                        }
                        if (archiveHiddenExpanded) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 6.dp)) {
                                WxProfileFieldRow(stringResource(R.string.wx_person_field_job_real), hidden.jobReal)
                                WxProfileFieldRow(stringResource(R.string.wx_person_field_economy), hidden.economy)
                                WxProfileFieldRow(stringResource(R.string.wx_person_field_hobbies), hidden.hobbies)
                                WxProfileFieldRow(stringResource(R.string.wx_person_field_love_status), hidden.loveStatus)
                                WxProfileFieldRow(stringResource(R.string.wx_person_field_schedule), hidden.schedule)
                                WxProfileFieldRow(stringResource(R.string.wx_person_field_social_class), hidden.socialClass)
                                WxProfileFieldRow(
                                    stringResource(R.string.wx_person_field_intent),
                                    hidden.intentDetail.ifBlank {
                                        if (hidden.intent == app.tellev.core.wechat.WX_INTENT_CHAT) "" else hidden.intent
                                    },
                                )
                                WxProfileFieldRow(stringResource(R.string.wx_person_field_secret), hidden.secret)
                                // 弱点（2026-12-28 用户拍板）：档案隐藏层也展示。
                                WxProfileFieldRow(stringResource(R.string.wx_person_field_weakness), hidden.weakness)
                                WxProfileFieldRow(stringResource(R.string.wx_person_field_personality), profile.personality)
                                WxProfileFieldRow(stringResource(R.string.wx_person_field_relations), profile.relations)
                                if (archiveIsLinked) WxProfileFieldRow(stringResource(R.string.wx_person_field_bio), profile.bio)
                            }
                        }
                    }
                }
            }


            // ── AI 头像提示词 ──
            WxSectionTitle(stringResource(R.string.wx_profile_section_avatar_prompt))
            WxCellsGroup {
                ProfileFieldBlock(hint = stringResource(R.string.wx_avatar_prompt_hint)) {
                    WxTextField(avatarPrompt, { avatarPrompt = it }, minLines = 3, maxLines = 8)
                }
            }
        }
    }

    // 删除二次确认：联系人的窗口和朋友圈互动会一并清掉，不能一点就没。
    if (confirmDelete) {
        WxDialog(
            onDismiss = { confirmDelete = false },
            text = stringResource(R.string.wx_contact_delete_confirm, initial.displayName().ifBlank { nickname }),
            confirmText = stringResource(R.string.wx_delete),
            destructive = true,
            onConfirm = {
                confirmDelete = false
                graph.ttsPlayer.stop()
                graph.ttsCache.clearContact(contactId)
                viewModel.deleteContact(contactId)
                onBack()
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
    // 有未保存的改动就返回：先问一句（真正的微信改完备注不保存也会拦）。
    if (confirmDiscard) {
        WxDialog(
            onDismiss = { confirmDiscard = false },
            title = stringResource(R.string.wx_profile_discard_title),
            text = stringResource(R.string.wx_profile_discard_text),
            confirmText = stringResource(R.string.wx_discard),
            destructive = true,
            onConfirm = {
                confirmDiscard = false
                onBack()
            },
            dismissText = stringResource(R.string.wx_profile_keep_editing),
        )
    }
    cropSource?.let { uri ->
        AvatarCropDialog(
            uri = uri,
            context = context,
            onDismiss = { cropSource = null },
            onCropped = { bytes ->
                cropSource = null
                viewModel.saveContactAvatar(contactId, bytes) { rel -> avatarPath = rel }
            },
        )
    }
}

/** 另存原图时的扩展名：按内容类型挑，认不出就当 png（BitmapFactory 按内容解码，扩展名只影响命名）。 */
private fun avatarOriginalExtension(context: android.content.Context, uri: android.net.Uri): String =
    when (context.contentResolver.getType(uri)) {
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/heic", "image/heif" -> "heic"
        else -> "png"
    }

// ----------------------------------------------------------------------
// 版式零件
// ----------------------------------------------------------------------

/** 资料页卡片内的 hairline：从标签右缘（输入框起点）画到卡片右边。 */
@Composable
private fun ProfileDivider() {
    Box(
        Modifier
            .padding(start = 16.dp + 68.dp + 12.dp)
            .fillMaxWidth()
            .height(1.dp)
            .background(Wx.line),
    )
}

/** 只读展示行（TA 的近况组用）：左侧标签固定宽度，右侧值自动换行。 */
@Composable
private fun ProfileReadRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Text(label, fontSize = 14.sp, color = Wx.fg2, modifier = Modifier.width(68.dp))
        Spacer(Modifier.width(12.dp))
        Text(value, fontSize = 14.sp, lineHeight = 20.sp, color = Wx.fg0, modifier = Modifier.weight(1f))
    }
}

/**
 * 资料页的一行：左侧常驻标签（15sp，必填带红星、选填带灰色说明），右侧输入区。
 * 标签固定 68dp 宽，输入后也看得出这一栏是什么。
 */
@Composable
private fun ProfileFieldRow(
    label: String,
    required: Boolean = false,
    hint: String? = null,
    field: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(68.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = 15.sp, color = Wx.fg1)
                if (required) {
                    Spacer(Modifier.width(2.dp))
                    Text("*", fontSize = 13.sp, color = Wx.red)
                }
            }
            if (hint != null) {
                Text(hint, fontSize = 10.sp, lineHeight = 13.sp, color = Wx.fg2)
            }
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f)) { field() }
    }
}

/** 资料页的一块：多行输入用——标题（与可选说明）单独一行压在输入框上方。 */
@Composable
private fun ProfileFieldBlock(
    label: String? = null,
    hint: String? = null,
    field: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (label != null) {
            Text(label, fontSize = 15.sp, color = Wx.fg1)
            if (hint != null) Text(hint, fontSize = 11.sp, lineHeight = 15.sp, color = Wx.fg2, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.height(8.dp))
        } else if (hint != null) {
            Text(hint, fontSize = 11.sp, lineHeight = 15.sp, color = Wx.fg2)
            Spacer(Modifier.height(8.dp))
        }
        field()
    }
}
