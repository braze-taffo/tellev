package app.tellev.feature.wechat

import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import app.tellev.LocalTellevGraph
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.storage.StDataStore
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.WX_API_CUSTOM
import app.tellev.core.wechat.WX_API_MAIN
import app.tellev.core.wechat.WX_AVATAR_FORMAT_EN
import app.tellev.core.wechat.WX_AVATAR_FORMAT_TAGS
import app.tellev.core.wechat.WX_AVATAR_FORMAT_ZH
import app.tellev.core.wechat.WX_WX_THEME_CLASSIC
import app.tellev.core.wechat.WX_WX_THEME_FOLLOW_APP
import app.tellev.core.wechat.WX_WX_THEME_NIGHT
import app.tellev.core.wechat.WX_GENDER_FEMALE
import app.tellev.core.wechat.WX_GENDER_MALE
import app.tellev.core.wechat.WX_GENDER_UNKNOWN
import app.tellev.core.wechat.WechatData
import app.tellev.core.prompt.TokenBudget
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WechatPromptPreset
import app.tellev.core.wechat.WechatPromptSlot
import app.tellev.core.wechat.newPromptPresetId
import app.tellev.core.wechat.WechatSessionSettings
import app.tellev.core.wechat.WechatSettings
import app.tellev.core.wechat.WX_STORY_FILTER_ALL
import app.tellev.core.wechat.WX_STORY_FILTER_INSIDE
import app.tellev.core.wechat.WX_STORY_FILTER_OUTSIDE
import app.tellev.core.wechat.WX_TIERS
import app.tellev.core.wechat.WX_TIER_IMAGE
import app.tellev.core.wechat.WX_TIER_TEXT
import app.tellev.core.wechat.WX_TIER_VIDEO
import app.tellev.core.wechat.normalizeTier
import app.tellev.core.wechat.WxContact
import app.tellev.feature.chat.ChatSessionAssets
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 发现 tab (moments pages-only entry) and 我 tab (phone settings): API source, the six prompt
 * slots, phone-only world books and story-context options.
 */
@Composable
internal fun WechatDiscoverPage(viewModel: WechatViewModel, onOpenMoments: () -> Unit) {
    val data by viewModel.data.collectAsState()
    LazyColumn(Modifier.fillMaxSize().background(Wx.bg0)) {
        item(key = "moments") {
            WxCellsGroup {
                WxCell(
                    title = stringResource(R.string.wx_moments_entry),
                    onClick = onOpenMoments,
                    leading = { WxIconChip(WxIcMoments, Wx.moments) },
                    trailing = {
                        // Unread moments the story added: the same red dot the bottom tab would show.
                        WxBadge(data.momentsUnread, dot = true)
                    },
                    showDivider = false,
                )
            }
        }
    }
}

// ----------------------------------------------------------------------
// Avatar helper
// ----------------------------------------------------------------------

/** Resolve a contact avatar: the uploaded avatar file first, then the linked character card. */
@Composable
internal fun rememberWxAvatarFile(contact: WxContact?): File? {
    val graph = LocalTellevGraph.current
    return remember(contact?.id, contact?.characterId, contact?.avatarPath) {
        contact?.avatarPath?.takeIf { it.isNotBlank() }?.let {
            File(graph.dataStore.layout.root.toFile(), it).takeIf { f -> f.isFile }
        } ?: contact?.characterId?.takeIf { it.isNotBlank() }?.let {
            ChatSessionAssets.characterCardFile(it, graph.dataStore.layout)
        }
    }
}

// ----------------------------------------------------------------------
// 我 tab
// ----------------------------------------------------------------------

@Composable
internal fun WechatMePage(viewModel: WechatViewModel, pageState: androidx.compose.runtime.MutableState<String>) {
    // 子页状态提在 WechatScreen（pageState）：它据此隐藏外层顶栏、暂停 pager 手势。
    val settings by viewModel.settings.collectAsState()
    val sessionInfo by viewModel.sessionInfo.collectAsState()
    val data by viewModel.data.collectAsState()
    var page by pageState
    // 个人信息（头像/昵称/描述）合并在一个编辑层里改；头像点进去仍是原来的选图弹层。
    var avatarSheet by rememberSaveable { mutableStateOf(false) }
    var aiDialog by rememberSaveable { mutableStateOf(false) }
    var avatarDialog by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    // 正文身份与微信存档不一致的询问：进页时检查一次，选择「保持」会弹二次警告。
    val personaMismatch by viewModel.personaMismatch.collectAsState()
    var keepWarning by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { viewModel.onMePageEntered() }
    // 「我」的头像上传：选图 → 裁剪（复用联系人的 AvatarCropDialog）→ 存 av-me-*.png。
    var cropSource by remember { mutableStateOf<android.net.Uri?>(null) }
    val pickMeAvatar = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri -> if (uri != null) cropSource = uri }

    // System back leaves one settings level at a time; it must not drop out of the phone.
    // Declared before the sub pages so that a page's own BackHandler (deeper level) wins.
    BackHandler(enabled = page.isNotEmpty()) { page = "" }

    // 子页是推入层（右侧滑入/滑出），不是整页替换——退场动画期间页面还得挂着。
    // 底层「我」主页只在 page 为空时画（when 的 else 分支原样保留）。
    Box(Modifier.fillMaxSize()) {
    if (page.isEmpty()) {
    when (page) {
        else -> {
            LazyColumn(Modifier.fillMaxSize().background(Wx.bg0)) {
                item(key = "profile") {
                    WxCellsGroup {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(Wx.bg2)
                                .clickable { page = "profile" }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WxMeAvatar(
                                data = data,
                                sessionCharacterId = sessionInfo?.characterId,
                                size = WxDim.AVATAR_ME_PROFILE.dp,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    data.userInfo.nickname.ifBlank { stringResource(R.string.wx_me_default_nickname) },
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Wx.fg0,
                                )
                                Text(
                                    meSessionSubtitle(sessionInfo)
                                        ?: stringResource(R.string.wx_me_no_session),
                                    fontSize = 14.sp,
                                    color = Wx.fg1,
                                )
                            }
                            WxIcon(WxIcQrCode, contentDescription = null, tint = Wx.fg2, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                item(key = "gap-ai") { Spacer(Modifier.height(8.dp)) }
                item(key = "ai") {
                    val generating by viewModel.generatingContacts.collectAsState()
                    val batch = viewModel.generatingAvatars.collectAsState().value
                    WxCellsGroup {
                        WxCell(
                            title = stringResource(R.string.wx_menu_ai_contacts),
                            desc = if (generating) {
                                stringResource(R.string.wx_ai_generating)
                            } else {
                                stringResource(R.string.wx_me_ai_contacts_desc)
                            },
                            onClick = if (generating || batch != null) null else ({ aiDialog = true }),
                            leading = { WxIconChip(WxIcAddFriends, Wx.orange) },
                            trailing = if (generating) {
                                {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = Wx.brand,
                                    )
                                }
                            } else null,
                            showDivider = true,
                        )
                        WxCell(
                            title = stringResource(R.string.wx_menu_ai_avatars),
                            desc = when {
                                batch != null -> stringResource(R.string.wx_avatar_generating_progress, batch.done + 1, batch.total)
                                generating -> stringResource(R.string.wx_ai_generating)
                                !data.contacts.any { it.source == "ai" } -> stringResource(R.string.wx_avatar_need_contacts)
                                else -> stringResource(R.string.wx_me_ai_avatars_desc)
                            },
                            onClick = if (generating || batch != null || data.contacts.none { it.source == "ai" }) {
                                null
                            } else {
                                ({ avatarDialog = true })
                            },
                            leading = { WxIconChip(WxIcCamera, Wx.blue) },
                            trailing = if (batch != null) {
                                {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = Wx.brand,
                                    )
                                }
                            } else null,
                            showDivider = false,
                        )
                    }
                }
                item(key = "gap-settings") { Spacer(Modifier.height(8.dp)) }
                item(key = "settings") {
                    WxCellsGroup {
                        WxCell(
                            title = stringResource(R.string.wx_settings_appearance),
                            onClick = { page = "appearance" },
                            leading = { WxIconChip(WxIcSetting, Wx.coral) },
                        )
                        WxCell(
                            title = stringResource(R.string.wx_settings_api),
                            onClick = { page = "api" },
                            leading = { WxIconChip(WxIcLink, Wx.blue) },
                        )
                        WxCell(
                            title = stringResource(R.string.wx_settings_prompts),
                            onClick = { page = "prompts" },
                            leading = { WxIconChip(WxIcNote, Wx.purple) },
                        )
                        WxCell(
                            title = stringResource(R.string.wx_settings_worlds),
                            onClick = { page = "worlds" },
                            leading = { WxIconChip(WxIcFolder, Wx.green) },
                        )
                        WxCell(
                            title = stringResource(R.string.wx_settings_story),
                            onClick = { page = "story" },
                            leading = { WxIconChip(WxIcTime, Wx.coral) },
                            showDivider = false,
                        )
                    }
                }
                item(key = "note") {
                    Text(
                        stringResource(R.string.wx_settings_note),
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = Wx.fg2,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
    }
    WxSlideOver(visible = page == "api") {
        WechatApiSettingsPage(viewModel, settings, onBack = { page = "" })
    }
    WxSlideOver(visible = page == "appearance") {
        WechatAppearanceSettingsPage(viewModel, settings, onBack = { page = "" })
    }
    WxSlideOver(visible = page == "prompts") {
        WechatPromptSettingsPage(viewModel, settings, onBack = { page = "" })
    }
    WxSlideOver(visible = page == "worlds") {
        WechatWorldSettingsPage(viewModel, settings, data, sessionInfo, onBack = { page = "" })
    }
    WxSlideOver(visible = page == "story") {
        WechatStorySettingsPage(viewModel, settings, data, onBack = { page = "" })
    }

    // 资料编辑层与头像弹层：必须留在上面这个 Box 里——Pager 页内容只摆放第一个
    // 根布局节点，放在 Box 外的层（旧写法 if (editMe) { WxSlideOver(visible=true) }）
    // 从来就显示不出来，表现为点「资料」行毫无反应。
    if (page == "profile") {
        Box(Modifier.fillMaxSize().background(Wx.bg0)) {
        if (avatarSheet) {
            WechatMeAvatarSheet(
                current = data.userInfo.avatarPath,
                onPickImage = {
                    avatarSheet = false
                    pickMeAvatar.launch("image/*")
                },
                onPickBuiltin = { index ->
                    viewModel.setMeAvatar("$WX_AVATAR_BUILTIN_PREFIX$index")
                    avatarSheet = false
                },
                onBack = { avatarSheet = false },
            )
        } else {
            WechatMeProfileSheet(
                data = data,
                sessionCharacterId = sessionInfo?.characterId,
                onOpenAvatar = { avatarSheet = true },
                onSave = { name, desc ->
                    viewModel.setNickname(name)
                    viewModel.setUserDescription(desc)
                    page = ""
                    avatarSheet = false
                },
                onBack = { page = ""; avatarSheet = false },
            )
        }
        }
    }
    }

    cropSource?.let { uri ->
        AvatarCropDialog(
            uri = uri,
            context = context,
            onDismiss = { cropSource = null },
            onCropped = { bytes ->
                viewModel.saveMeAvatar(bytes)
                cropSource = null
            },
        )
    }
    if (aiDialog) {
        AiContactsDialog(viewModel = viewModel, data = data, onGoWorlds = { page = "worlds" }, onDismiss = { aiDialog = false })
    }
    if (avatarDialog) {
        AiAvatarsDialog(viewModel = viewModel, data = data, onDismiss = { avatarDialog = false })
    }
    // 正文身份与微信存档不一致：先问是否跟随；选「保持」再警告一次后果。
    personaMismatch?.let {
        WxDialog(
            onDismiss = { keepWarning = true },
            title = stringResource(R.string.wx_me_mismatch_title),
            text = stringResource(R.string.wx_me_mismatch_text),
            confirmText = stringResource(R.string.wx_me_mismatch_follow),
            onConfirm = { viewModel.followChatPersona() },
            dismissText = stringResource(R.string.wx_me_mismatch_keep),
        )
    }
    if (keepWarning) {
        WxDialog(
            onDismiss = { keepWarning = false },
            title = stringResource(R.string.wx_me_mismatch_keep_title),
            text = stringResource(R.string.wx_me_mismatch_keep_text),
            confirmText = stringResource(R.string.wx_ok),
            onConfirm = {
                keepWarning = false
                viewModel.keepChatPersona()
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
    }
}

/** 「我」行副标题：角色卡名称-创建时间；没有会话（或时间未知）时退回单值。 */
private fun meSessionSubtitle(sessionInfo: WechatViewModel.SessionInfo?): String? {
    val title = sessionInfo?.title?.takeIf { it.isNotBlank() } ?: return null
    val created = sessionInfo.createdAtMillis.takeIf { it > 0L }?.let {
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")
            .format(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()))
    }
    return if (created != null) "$title-$created" else title
}

/**
 * 个人信息编辑层：头像（点开选图弹层）、昵称、描述一次改完。用户信息是微信自有
 * 存档——这里保存的就是最终注入 prompt 的值；「跟随正文身份」的弹窗会整体覆盖。
 */
@Composable
private fun WechatMeProfileSheet(
    data: WechatData,
    sessionCharacterId: String?,
    onOpenAvatar: () -> Unit,
    onSave: (String, String) -> Unit,
    onBack: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(data.userInfo.nickname) }
    var desc by rememberSaveable { mutableStateOf(data.userInfo.description) }
    WechatSubPage(stringResource(R.string.wx_me_profile_edit), onBack) {
        Column(Modifier.padding(16.dp)) {
            WxMeAvatar(
                data = data,
                sessionCharacterId = sessionCharacterId,
                size = 72.dp,
                modifier = Modifier.clickable(onClick = onOpenAvatar),
            )
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.wx_field_nickname),
                fontSize = WxDim.SECTION_TITLE.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            WxTextField(
                name, { name = it },
                placeholder = stringResource(R.string.wx_field_nickname),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.wx_me_description),
                fontSize = WxDim.SECTION_TITLE.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            WxTextField(
                desc, { desc = it },
                placeholder = stringResource(R.string.wx_me_description_hint),
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
            )
            Spacer(Modifier.height(20.dp))
            WxPrimaryButton(stringResource(R.string.wx_save)) { onSave(name.trim(), desc.trim()) }
        }
    }
}

/**
 * AI contact generation in one click. The request reads the attached world books and the story
 * background (rules: the AI-contact prompt slot). When AI contacts already exist, regenerating
 * asks first, because the ones the model no longer names leave together with their chats.
 * Nothing is touched when the request fails.
 */
@Composable
private fun AiContactsDialog(
    viewModel: WechatViewModel,
    data: WechatData,
    onGoWorlds: () -> Unit,
    onDismiss: () -> Unit,
) {
    val generating by viewModel.generatingContacts.collectAsState()
    var confirmReplace by rememberSaveable { mutableStateOf(false) }
    val aiCount = data.contacts.count { it.source == "ai" }
    // 这个会话勾选的世界书里还有没有可用条目（启用且未被逐条取消）：一本都没有
    // 就生成不出联系人，先把用户引到世界书设置页。
    var options by remember { mutableStateOf<List<WechatViewModel.WorldBookOption>>(emptyList()) }
    LaunchedEffectCompat { viewModel.listWorldBookOptions { options = it } }
    val own = data.sessionSettings ?: WechatSessionSettings()
    val excluded = own.worldBookExcludedEntries
    val hasUsableWorld = options.any {
        it.id in own.worldBookIds && it.entries.any { e -> e.enabled && e.id !in excluded[it.id].orEmpty() }
    }

    when {
        confirmReplace -> WxDialog(
            onDismiss = { confirmReplace = false },
            title = stringResource(R.string.wx_ai_regenerate),
            text = stringResource(R.string.wx_ai_replace_confirm, aiCount),
            confirmText = stringResource(R.string.wx_ai_regenerate),
            onConfirm = {
                confirmReplace = false
                onDismiss()
                viewModel.regenerateContacts()
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
        else -> WxDialog(
            onDismiss = onDismiss,
            title = stringResource(R.string.wx_menu_ai_contacts),
            content = {
                Column {
                    Text(stringResource(R.string.wx_ai_intro), fontSize = 14.sp, lineHeight = 22.sp, color = Wx.fg1)
                    if (!hasUsableWorld) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.wx_ai_no_worlds),
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = Wx.orange,
                        )
                    }
                    if (aiCount > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.wx_ai_existing, aiCount),
                            fontSize = 12.sp,
                            color = Wx.fg1,
                        )
                    }
                }
            },
            confirmText = stringResource(if (hasUsableWorld) R.string.wx_ai_generate else R.string.wx_ai_go_worlds),
            onConfirm = {
                if (!hasUsableWorld) {
                    onDismiss()
                    onGoWorlds()
                } else if (aiCount > 0) {
                    confirmReplace = true
                } else {
                    onDismiss()
                    viewModel.regenerateContacts()
                }
            },
            dismissText = stringResource(R.string.wx_close),
        )
    }
}

/**
 * 头像批量弹窗：联系人勾选列表（已有提示词的默认不选，行尾带状态小标签），底部实时
 * 人数。生图没启用或没配预设时给出引导并禁用确认；确认后交给 ViewModel，弹层关闭，
 * 进度在「我」页入口行上转圈。
 */
@Composable
private fun AiAvatarsDialog(
    viewModel: WechatViewModel,
    data: WechatData,
    onDismiss: () -> Unit,
) {
    val mediaReady by viewModel.avatarMediaReady.collectAsState()
    LaunchedEffectCompat { viewModel.refreshAvatarMediaReady() }
    var checked by rememberSaveable {
        mutableStateOf(data.contacts.filter { it.avatarPrompt.isBlank() }.map { it.id }.toSet())
    }
    val contacts = data.contacts
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_menu_ai_avatars),
        content = {
            Column {
                Text(stringResource(R.string.wx_avatar_intro), fontSize = 14.sp, lineHeight = 22.sp, color = Wx.fg1)
                if (!mediaReady) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.wx_avatar_media_off),
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = Wx.orange,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    contacts.forEach { contact ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    checked = if (contact.id in checked) checked - contact.id else checked + contact.id
                                }
                                .padding(vertical = 2.dp),
                        ) {
                            Checkbox(
                                checked = contact.id in checked,
                                onCheckedChange = {
                                    checked = if (it) checked + contact.id else checked - contact.id
                                },
                            )
                            WxContactAvatar(data = data, contactId = contact.id, size = 36.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(contact.displayName().ifBlank { "?" }, fontSize = 15.sp, color = Wx.fg0, maxLines = 1)
                                val tags = buildList {
                                    if (contact.avatarPrompt.isNotBlank()) add(stringResource(R.string.wx_avatar_tag_has_prompt))
                                    if (contact.avatarPath.isNotBlank()) {
                                        add(stringResource(R.string.wx_avatar_tag_has_avatar))
                                    } else if (contact.avatarPrompt.isNotBlank()) {
                                        add(stringResource(R.string.wx_avatar_tag_no_image))
                                    }
                                }
                                if (tags.isNotEmpty()) {
                                    Text(tags.joinToString(" · "), fontSize = 12.sp, color = Wx.fg2, maxLines = 1)
                                }
                            }
                        }
                    }
                    if (contacts.isEmpty()) {
                        Text(stringResource(R.string.wx_empty_contacts), fontSize = 14.sp, color = Wx.fg2)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.wx_avatar_batch_count, checked.size),
                    fontSize = 13.sp,
                    color = Wx.fg1,
                )
            }
        },
        confirmText = stringResource(R.string.wx_ai_generate),
        confirmEnabled = mediaReady && checked.isNotEmpty(),
        onConfirm = {
            onDismiss()
            viewModel.generateAvatarsBatch(checked.toList())
        },
        dismissText = stringResource(R.string.wx_cancel),
    )
}

/** 子页骨架：44dp 顶栏 + bg0 内容列。 */
@Composable
private fun WechatSubPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        WxTopBar(title = title, onBack = onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            content()
        }
    }
}

/** 即时保存后的提示：复用全局「已保存」文案。 */
@Composable
private fun rememberSavedToast(): () -> Unit {
    val ctx = LocalContext.current
    return remember(ctx) {
        {
            Toast.makeText(ctx, ctx.getString(R.string.wx_saved), Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * 文本类修改的防抖即时保存：屏幕上的值停顿 [delayMs] 后落盘并提示。设置子页没有
 * 「保存」按钮，修改即生效。页面滑出（退场动画结束、组合卸载）时把尚未落盘的
 * 最后一笔立即补存——退场期间协程会被取消，靠这里兜底；补存不弹提示。
 */
@Composable
private fun DebouncedAutoSaveEffect(
    values: () -> List<Any?>,
    save: () -> Unit,
    delayMs: Long = 400,
) {
    val toast = rememberSavedToast()
    LaunchedEffect(Unit) {
        snapshotFlow(values)
            .drop(1)
            .collectLatest {
                delay(delayMs)
                save()
                toast()
            }
    }
    DisposableEffect(Unit) {
        onDispose { save() }
    }
}

/** 「我」的头像弹层：上传（相册 → 裁剪）或选一个内置默认头像（仅「我」可用）。 */
@Composable
private fun WechatMeAvatarSheet(
    current: String,
    onPickImage: () -> Unit,
    onPickBuiltin: (Int) -> Unit,
    onBack: () -> Unit,
) {
    WechatSubPage(stringResource(R.string.wx_me_avatar_title), onBack) {
        Column(Modifier.padding(16.dp)) {
            WxPrimaryButton(stringResource(R.string.wx_me_avatar_upload), tonal = true, onClick = onPickImage)
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.wx_me_avatar_defaults),
                fontSize = WxDim.SECTION_TITLE.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            val columns = 4
            val rows = (WX_DEFAULT_AVATARS.size + columns - 1) / columns
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(rows) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        repeat(columns) { col ->
                            val index = row * columns + col + 1
                            if (index <= WX_DEFAULT_AVATARS.size) {
                                val selected = current == "$WX_AVATAR_BUILTIN_PREFIX$index"
                                val painter = androidx.compose.ui.res.painterResource(WX_DEFAULT_AVATARS[index - 1])
                                androidx.compose.foundation.Image(
                                    painter,
                                    contentDescription = stringResource(R.string.wx_me_avatar_default_cd, index),
                                    modifier = Modifier
                                        .size(64.dp)
                                        .clip(RoundedCornerShape(WxDim.AVATAR_CORNER.dp))
                                        .then(
                                            if (selected) Modifier.border(2.dp, Wx.brand, RoundedCornerShape(WxDim.AVATAR_CORNER.dp))
                                            else Modifier,
                                        )
                                        .clickable { onPickBuiltin(index) },
                                )
                            } else {
                                Spacer(Modifier.size(64.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// API source page
// ----------------------------------------------------------------------

@Composable
/**
 * 微信页皮肤三选一：跟随 App 主题（品牌色随 App 配色、明暗跟随 App 模式）/ 经典微信
 * （官方浅色）/ 夜间模式（官方深色）。切换立即生效——色板在 WechatScreen 根部解析。
 */
private fun WechatAppearanceSettingsPage(
    viewModel: WechatViewModel,
    settings: WechatSettings,
    onBack: () -> Unit,
) {
    val toast = rememberSavedToast()
    WechatSubPage(stringResource(R.string.wx_settings_appearance), onBack) {
        Column(Modifier.padding(16.dp)) {
            val options = listOf(
                Triple(WX_WX_THEME_FOLLOW_APP, stringResource(R.string.wx_theme_follow), stringResource(R.string.wx_theme_follow_desc)),
                Triple(WX_WX_THEME_CLASSIC, stringResource(R.string.wx_theme_classic), stringResource(R.string.wx_theme_classic_desc)),
                Triple(WX_WX_THEME_NIGHT, stringResource(R.string.wx_theme_night), stringResource(R.string.wx_theme_night_desc)),
            )
            options.forEachIndexed { index, (value, label, desc) ->
                if (index > 0) Spacer(Modifier.height(8.dp))
                WxCellsGroup {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = settings.wxTheme == value, onClick = {
                                viewModel.saveSettings(viewModel.settings.value.copy(wxTheme = value))
                                toast()
                            })
                            Text(label, fontSize = 17.sp, color = Wx.fg0)
                        }
                        Text(
                            desc,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            color = Wx.fg1,
                            modifier = Modifier.padding(start = 40.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.wx_theme_note),
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = Wx.fg2,
            )
        }
    }
}

@Composable
private fun WechatApiSettingsPage(viewModel: WechatViewModel, settings: WechatSettings, onBack: () -> Unit) {
    val toast = rememberSavedToast()
    // 独立 API 的字段 + 密钥（密钥单独存 SecretStore，不进设置 json）。
    // 即时保存：字段只在进页时初始化一次，不再跟 settings 重挂（否则每次落盘
    // 都会重建输入框、丢焦点）。落盘用 viewModel.settings.value 取最新值合并。
    var apiMode by rememberSaveable { mutableStateOf(settings.apiMode) }
    var customBaseUrl by rememberSaveable { mutableStateOf(settings.customBaseUrl) }
    var customModel by rememberSaveable { mutableStateOf(settings.customModel) }
    var customModelsPath by rememberSaveable { mutableStateOf(settings.customModelsPath) }
    var customChatPath by rememberSaveable { mutableStateOf(settings.customChatPath) }
    var maxTokens by rememberSaveable { mutableStateOf(settings.maxTokens.toString()) }
    var temperature by rememberSaveable { mutableStateOf(settings.temperature.toString()) }
    var customKey by rememberSaveable { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffectCompat { viewModel.loadCustomApiKey { customKey = it } }
    DebouncedAutoSaveEffect(
        values = { listOf(apiMode, customBaseUrl, customModel, customModelsPath, customChatPath, maxTokens, temperature, customKey) },
        save = {
            viewModel.saveSettings(
                viewModel.settings.value.copy(
                    apiMode = apiMode,
                    maxTokens = maxTokens.trim().toIntOrNull()?.coerceIn(256, 65536) ?: viewModel.settings.value.maxTokens,
                    temperature = temperature.trim().toDoubleOrNull()?.coerceIn(0.0, 2.0) ?: viewModel.settings.value.temperature,
                    customBaseUrl = customBaseUrl.trim(),
                    customModel = customModel.trim(),
                    customModelsPath = customModelsPath.trim(),
                    customChatPath = customChatPath.trim(),
                )
            )
            viewModel.saveCustomApiKey(customKey)
        },
    )

    WechatSubPage(stringResource(R.string.wx_settings_api), onBack) {
        Column(Modifier.padding(16.dp)) {
            WxCellsGroup {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = apiMode == WX_API_MAIN, onClick = { apiMode = WX_API_MAIN })
                        Text(stringResource(R.string.wx_api_main), fontSize = 17.sp, color = Wx.fg0)
                    }
                    Text(
                        stringResource(R.string.wx_api_main_desc),
                        fontSize = 14.sp,
                        color = Wx.fg1,
                        modifier = Modifier.padding(start = 40.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            WxCellsGroup {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = apiMode == WX_API_CUSTOM, onClick = { apiMode = WX_API_CUSTOM })
                        Text(stringResource(R.string.wx_api_custom), fontSize = 17.sp, color = Wx.fg0)
                    }
                    Text(
                        stringResource(R.string.wx_api_custom_desc),
                        fontSize = 14.sp,
                        color = Wx.fg1,
                        modifier = Modifier.padding(start = 40.dp),
                    )
                    if (apiMode == WX_API_CUSTOM) {
                        Spacer(Modifier.height(10.dp))
                        WxSectionTitle(stringResource(R.string.wx_api_custom_url), modifier = Modifier.padding(top = 0.dp))
                        WxTextField(
                            customBaseUrl, { customBaseUrl = it },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            singleLine = true,
                        )
                        WxSectionTitle(stringResource(R.string.wx_api_custom_key))
                        WxTextField(
                            customKey, { customKey = it },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            singleLine = true,
                        )
                        WxSectionTitle(stringResource(R.string.wx_api_custom_model))
                        WxTextField(
                            customModel, { customModel = it },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            singleLine = true,
                        )
                        // 拉取到的模型候选：点一条直接填进模型名。
                        if (fetchedModels.isNotEmpty()) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Wx.bg1),
                            ) {
                                Text(
                                    stringResource(R.string.wx_api_models_found, fetchedModels.size),
                                    fontSize = 12.sp,
                                    color = Wx.fg1,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                                fetchedModels.take(12).forEach { id ->
                                    Text(
                                        id,
                                        fontSize = 14.sp,
                                        color = Wx.fg0,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                customModel = id
                                                // 选完收起列表，模型名已在上方字段里可见。
                                                fetchedModels = emptyList()
                                            }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                        // 两条接口路径：不同中转的拼接习惯不同（/v1/chat/completions vs /chat/completions）。
                        WxSectionTitle(stringResource(R.string.wx_api_custom_models_path))
                        WxTextField(
                            customModelsPath, { customModelsPath = it },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            singleLine = true,
                        )
                        WxSectionTitle(stringResource(R.string.wx_api_custom_chat_path))
                        WxTextField(
                            customChatPath, { customChatPath = it },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            singleLine = true,
                        )
                        // 测试连接 / 拉取模型：用页面当前值，不必先保存。
                        Row(
                            Modifier.fillMaxWidth().padding(top = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WxPrimaryButton(
                                text = if (testing) stringResource(R.string.wx_api_testing) else stringResource(R.string.wx_api_test),
                                modifier = Modifier.weight(1f),
                                enabled = !testing,
                                onClick = {
                                    testing = true
                                    testResult = null
                                    viewModel.testCustomApi(
                                        customBaseUrl.trim(), customKey.trim(), customModel.trim(),
                                        customModelsPath.trim(), customChatPath.trim(),
                                    ) { status ->
                                        testing = false
                                        testOk = status.available
                                        testResult = if (status.available) {
                                            UiStrings.get(S.wx_api_test_ok)
                                        } else {
                                            UiStrings.get(S.wx_api_test_failed, status.message)
                                        }
                                    }
                                },
                            )
                            WxPrimaryButton(
                                text = stringResource(R.string.wx_api_fetch_models),
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    viewModel.fetchCustomModels(
                                        customBaseUrl.trim(), customKey.trim(), customModelsPath.trim(),
                                    ) { result ->
                                        result.onSuccess { fetchedModels = it }
                                        result.onFailure { testResult = UiStrings.get(S.wx_api_test_failed, it.message ?: "") }
                                    }
                                },
                            )
                        }
                        testResult?.let {
                            Text(
                                it,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                color = if (testOk) Wx.brand else Wx.red,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
            }

            // Sampling parameters of phone requests. Reasoning models spend this budget on
            // their hidden reasoning first, so it has to leave room for the reply itself.
            Spacer(Modifier.height(16.dp))
            WxSectionTitle(stringResource(R.string.wx_gen_max_tokens))
            WxTextField(
                maxTokens, { maxTokens = it },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Text(
                stringResource(R.string.wx_gen_max_tokens_hint), fontSize = 14.sp, color = Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            WxSectionTitle(stringResource(R.string.wx_gen_temperature))
            WxTextField(
                temperature, { temperature = it },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
        }
    }
}

@Composable
private fun LaunchedEffectCompat(block: suspend () -> Unit) {
    androidx.compose.runtime.LaunchedEffect(Unit) { block() }
}

// ----------------------------------------------------------------------
// Prompts page (six slots)
// ----------------------------------------------------------------------

/**
 * What the prompts page shows, saved or not: every slot's presets, which one it has picked and
 * which content tier its built-in text is read in, plus the 「内容版本」 the top selector last
 * switched to. The edits each return the changed copy, the way a text field's value is set.
 */
private data class PromptDraft(
    val presets: Map<String, List<WechatPromptPreset>> = emptyMap(),
    val picked: Map<String, String> = emptyMap(),
    val tiers: Map<String, String> = emptyMap(),
    val contentTier: String = WX_TIER_TEXT,
) {
    constructor(settings: WechatSettings) : this(
        settings.promptPresets, settings.promptSelection, settings.promptTiers, settings.contentTier,
    )

    fun list(slot: WechatPromptSlot): List<WechatPromptPreset> = presets[slot.id].orEmpty()

    /** Null while the slot is on its built-in text. */
    fun selection(slot: WechatPromptSlot): WechatPromptPreset? = list(slot).firstOrNull { it.id == picked[slot.id] }

    /** The tier a slot's built-in text is read in; a picked preset is shown regardless of it. */
    fun tier(slot: WechatPromptSlot): String = normalizeTier(tiers[slot.id])

    /** A picked preset shows its own text, blank included (it is being written); a request still falls back. */
    fun text(slot: WechatPromptSlot): String = selection(slot)?.text ?: slot.defaultText(tier(slot))

    private fun setList(slot: WechatPromptSlot, list: List<WechatPromptPreset>) =
        copy(presets = if (list.isEmpty()) presets - slot.id else presets + (slot.id to list))

    fun use(slot: WechatPromptSlot, id: String?) =
        copy(picked = if (id == null) picked - slot.id else picked + (slot.id to id))

    /** Switch one slot's built-in text to [tier]; the pick (if any) stays picked. */
    fun useTier(slot: WechatPromptSlot, tier: String) = copy(tiers = tiers + (slot.id to normalizeTier(tier)))

    /** 「内容版本」: all four tiered slots switch to [tier]; user presets are deselected, not deleted. */
    fun useContentTier(tier: String): PromptDraft {
        val t = normalizeTier(tier)
        val tieredIds = WechatPromptSlot.entries.filter { it.tiered }.map { it.id }.toSet()
        return copy(
            contentTier = t,
            tiers = tiers + tieredIds.associateWith { t },
            picked = picked - tieredIds,
        )
    }

    fun add(slot: WechatPromptSlot, name: String, text: String): PromptDraft {
        val preset = WechatPromptPreset(newPromptPresetId(), name, text)
        return setList(slot, list(slot) + preset).use(slot, preset.id)
    }

    fun remove(slot: WechatPromptSlot, id: String): PromptDraft =
        setList(slot, list(slot).filterNot { it.id == id }).use(slot, picked[slot.id]?.takeIf { it != id })

    fun rename(slot: WechatPromptSlot, id: String, name: String) =
        setList(slot, list(slot).map { if (it.id == id) it.copy(name = name) else it })

    fun rewrite(slot: WechatPromptSlot, id: String, text: String) =
        setList(slot, list(slot).map { if (it.id == id) it.copy(text = text) else it })

    fun toSettings(settings: WechatSettings) = settings.copy(
        promptPresets = presets,
        promptSelection = picked,
        promptTiers = tiers,
        contentTier = contentTier,
    )
}

private val promptDraftJson = Json { ignoreUnknownKeys = true }
private val promptPresetListSerializer = ListSerializer(WechatPromptPreset.serializer())

/** [PromptDraft] for `rememberSaveable`: each slot's presets as JSON, each pick and tier as its id. */
private val PromptDraftSaver = mapSaver(
    save = { draft ->
        buildMap {
            draft.presets.forEach { (slot, list) -> put(slot, promptDraftJson.encodeToString(promptPresetListSerializer, list)) }
            draft.picked.forEach { (slot, id) -> put("$slot#picked", id) }
            draft.tiers.forEach { (slot, tier) -> put("$slot#tier", tier) }
            put("contentTier", draft.contentTier)
        }
    },
    restore = { map ->
        PromptDraft(
            presets = WechatPromptSlot.entries.associate { slot ->
                slot.id to (map[slot.id] as? String)?.let { text ->
                    runCatching { promptDraftJson.decodeFromString(promptPresetListSerializer, text) }.getOrNull()
                }.orEmpty()
            }.filterValues { it.isNotEmpty() },
            picked = WechatPromptSlot.entries.mapNotNull { slot ->
                (map["${slot.id}#picked"] as? String)?.let { slot.id to it }
            }.toMap(),
            tiers = WechatPromptSlot.entries.mapNotNull { slot ->
                (map["${slot.id}#tier"] as? String)?.let { slot.id to it }
            }.toMap(),
            contentTier = (map["contentTier"] as? String) ?: WX_TIER_TEXT,
        )
    },
)

@Composable
internal fun rememberStoryInjectionTokens(
    phone: WechatData,
    rules: String,
    injectMax: String,
    injectMaxMoments: String,
    settings: WechatSettings,
): Int {
    val maxNow = injectMax.toIntOrNull()?.coerceIn(1, 5000) ?: settings.storyInjectMaxMessages
    val momentsNow = injectMaxMoments.toIntOrNull()?.coerceIn(1, 200) ?: settings.storyInjectMaxMoments
    return remember(phone, rules, maxNow, momentsNow) {
        WechatPromptKit.storyEntryContent(rules, phone, maxNow, momentsNow)
            ?.let { TokenBudget.estimateTokens(it) } ?: 0
    }
}

@Composable
private fun WechatPromptSettingsPage(viewModel: WechatViewModel, settings: WechatSettings, onBack: () -> Unit) {
    // 即改即存：draft 只在进页时初始化一次，每次修改由 DebouncedAutoSaveEffect 落盘。
    // 不再以 settings 作 rememberSaveable key——否则落盘后 settings 更新会重建
    // 输入框，正在打字时丢焦点。
    var draft by rememberSaveable(stateSaver = PromptDraftSaver) { mutableStateOf(PromptDraft(settings)) }
    // The preset whose deletion is being confirmed: "slot id|preset id", blank = no dialog.
    var deleting by rememberSaveable { mutableStateOf("") }
    val askDelete: (WechatPromptSlot, String) -> Unit = { slot, id -> deleting = "${slot.id}|$id" }
    var injectMax by rememberSaveable { mutableStateOf(settings.storyInjectMaxMessages.toString()) }
    var injectMaxMoments by rememberSaveable { mutableStateOf(settings.storyInjectMaxMoments.toString()) }
    DebouncedAutoSaveEffect(
        values = { listOf(draft, injectMax, injectMaxMoments) },
        save = {
            val latest = viewModel.settings.value
            viewModel.saveSettings(
                draft.toSettings(latest).copy(
                    storyInjectMaxMessages = injectMax.toIntOrNull()?.coerceIn(1, 5000) ?: latest.storyInjectMaxMessages,
                    storyInjectMaxMoments = injectMaxMoments.toIntOrNull()?.coerceIn(1, 200) ?: latest.storyInjectMaxMoments,
                )
            )
        },
    )

    WechatSubPage(stringResource(R.string.wx_settings_prompts), onBack) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.wx_prompt_slots_note), fontSize = 14.sp, color = Wx.fg1)
            Spacer(Modifier.height(16.dp))
            // 内容版本：一键把四个带档位的槽位一起换版；每格的选择框里也能单独换。
            WxSectionTitle(stringResource(R.string.wx_prompt_tier_section))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WX_TIERS.forEach { tier ->
                    val selected = draft.contentTier == tier
                    Box(
                        modifier = Modifier
                            .background(
                                if (selected) Wx.brand.copy(alpha = 0.12f) else Wx.bg1,
                                RoundedCornerShape(6.dp),
                            )
                            .clickable { draft = draft.useContentTier(tier) }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(
                            tierLabel(tier),
                            fontSize = 15.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) Wx.brand else Wx.fg0,
                        )
                    }
                }
            }
            Text(
                stringResource(R.string.wx_prompt_tier_hint),
                fontSize = 14.sp,
                color = Wx.fg1,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            PromptSlot(
                WechatPromptSlot.JAILBREAK, R.string.wx_prompt_jailbreak_label, draft, maxLines = 6,
                onDeleteRequest = askDelete, onChange = { draft = it },
            )
            PromptSlot(
                WechatPromptSlot.SINGLE, R.string.wx_prompt_single_label, draft, maxLines = 10,
                onDeleteRequest = askDelete, onChange = { draft = it },
            )
            PromptSlot(
                WechatPromptSlot.GROUP, R.string.wx_prompt_group_label, draft, maxLines = 10,
                onDeleteRequest = askDelete, onChange = { draft = it },
            )
            PromptSlot(
                WechatPromptSlot.STORY, R.string.wx_prompt_story_label, draft, maxLines = 10,
                note = R.string.wx_prompt_story_vars,
                onDeleteRequest = askDelete, onChange = { draft = it },
            )
            PromptSlot(
                WechatPromptSlot.AI_CONTACTS, R.string.wx_prompt_ai_contacts_label, draft, maxLines = 6,
                onDeleteRequest = askDelete, onChange = { draft = it },
            )
            PromptSlot(
                WechatPromptSlot.CONTACT_AVATAR, R.string.wx_prompt_contact_avatar_label, draft, maxLines = 8,
                onDeleteRequest = askDelete, onChange = { draft = it },
            )
            // 生成结果写法：AI 写出的提示词是中文描述、英文描述还是 danbooru 标签。
            // 即点即存；槽位规则文案始终中文，写法要求由请求组装时追加。
            WxSectionTitle(stringResource(R.string.wx_avatar_format_section))
            val formats = listOf(
                WX_AVATAR_FORMAT_ZH to stringResource(R.string.wx_avatar_format_zh),
                WX_AVATAR_FORMAT_EN to stringResource(R.string.wx_avatar_format_en),
                WX_AVATAR_FORMAT_TAGS to stringResource(R.string.wx_avatar_format_tags),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                // 三项等分宽度：窄屏/大字体下「danbooru 标签」最长，不均分会被挤成一列竖排。
                formats.forEach { (value, label) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        RadioButton(
                            selected = settings.avatarPromptFormat == value,
                            onClick = { viewModel.saveSettings(settings.copy(avatarPromptFormat = value)) },
                        )
                        Text(label, fontSize = 13.sp, lineHeight = 17.sp, color = Wx.fg0, maxLines = 2)
                    }
                }
            }
            Text(
                stringResource(R.string.wx_avatar_format_hint),
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            WxSectionTitle(stringResource(R.string.wx_prompt_inject_max))
            WxTextField(
                injectMax, { injectMax = it.filter(Char::isDigit).take(4) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Text(
                stringResource(R.string.wx_prompt_inject_hint), fontSize = 14.sp, color = Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            // What the story is given for the phone, in tokens, against the world-book budget it is
            // counted in. Red once it outgrows the budget: it goes in regardless, and being first
            // in the budget's order it leaves none of it to the other entries.
            val phone by viewModel.data.collectAsState()
            val injectTokens = rememberStoryInjectionTokens(
                phone, draft.text(WechatPromptSlot.STORY), injectMax, injectMaxMoments, settings,
            )
            val budget = viewModel.storyWorldInfoBudget()
            val over = budget != null && injectTokens > budget
            Text(
                when {
                    budget == null -> stringResource(R.string.wx_prompt_inject_size, injectTokens)
                    over -> stringResource(R.string.wx_prompt_inject_over, injectTokens, budget)
                    else -> stringResource(R.string.wx_prompt_inject_budget, injectTokens, budget)
                },
                fontSize = 14.sp,
                fontWeight = if (over) FontWeight.Bold else FontWeight.Normal,
                color = if (over) Wx.red else Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(12.dp))
            WxSectionTitle(stringResource(R.string.wx_prompt_inject_max_moments))
            WxTextField(
                injectMaxMoments, { injectMaxMoments = it.filter(Char::isDigit).take(3) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Text(
                stringResource(R.string.wx_prompt_inject_moments_hint), fontSize = 14.sp, color = Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            PromptSlot(
                WechatPromptSlot.MOMENTS, R.string.wx_prompt_moments_label, draft, maxLines = 10,
                note = R.string.wx_prompt_moments_vars,
                onDeleteRequest = askDelete, onChange = { draft = it },
            )
            PromptSlot(
                WechatPromptSlot.TIME_TAG, R.string.wx_prompt_timetag_label, draft, maxLines = 10,
                note = R.string.wx_prompt_timetag_note,
                onDeleteRequest = askDelete, onChange = { draft = it },
            )
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.wx_prompt_note),
                fontSize = 14.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
    // Deleting a preset asks first: a long hand-written text should not go on one mis-tap.
    val untitled = stringResource(R.string.wx_prompt_preset_untitled)
    WechatPromptSlot.entries.firstOrNull { it.id == deleting.substringBefore('|') }?.let { slot ->
        val id = deleting.substringAfter('|')
        val name = draft.selection(slot)?.takeIf { it.id == id }?.name.orEmpty().ifBlank { untitled }
        WxDialog(
            onDismiss = { deleting = "" },
            title = stringResource(R.string.wx_prompt_preset_delete_title, name),
            text = stringResource(R.string.wx_prompt_preset_delete_text),
            dismissText = stringResource(R.string.wx_cancel),
            confirmText = stringResource(R.string.wx_delete),
            destructive = true,
            onConfirm = { draft = draft.remove(slot, id) },
        )
    }
}

/**
 * One prompt slot. The picker says which text it uses: the built-in one, read-only and the same
 * on every phone, or a preset the user added or copied. The title and the text edit the picked
 * preset; the built-in text has neither, and is never deleted. As everywhere on the page, the
 * change takes effect immediately.
 */
@Composable
private fun PromptSlot(
    slot: WechatPromptSlot,
    label: Int,
    draft: PromptDraft,
    maxLines: Int,
    onDeleteRequest: (WechatPromptSlot, String) -> Unit,
    onChange: (PromptDraft) -> Unit,
    note: Int? = null,
) {
    val picked = draft.selection(slot)
    val defaultName = stringResource(R.string.wx_prompt_preset_default)
    val untitled = stringResource(R.string.wx_prompt_preset_untitled)
    val copyName = stringResource(R.string.wx_prompt_preset_copy_name, picked?.name?.ifBlank { untitled } ?: builtInName(slot, draft))
    val newName = stringResource(R.string.wx_prompt_preset_new_name)
    val blankNote = stringResource(R.string.wx_prompt_preset_blank)
    val readonlyNote = stringResource(R.string.wx_prompt_preset_readonly)
    val cancelText = stringResource(R.string.wx_cancel)
    var menuOpen by rememberSaveable { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        WxSectionTitle(stringResource(label), modifier = Modifier.weight(1f))
        // A copy starts from what the slot shows now: the built-in text or the picked preset.
        WxTextButton(stringResource(R.string.wx_prompt_preset_copy), onClick = {
            onChange(draft.add(slot, copyName, draft.text(slot)))
        })
        WxTextButton(stringResource(R.string.wx_prompt_preset_add), onClick = {
            onChange(draft.add(slot, newName, ""))
        })
        WxTextButton(
            stringResource(R.string.wx_delete),
            onClick = { picked?.let { onDeleteRequest(slot, it.id) } },
            color = if (picked == null) Wx.fg3 else Wx.red,
        )
    }
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .fillMaxWidth()
                .height(44.dp)
                .background(Wx.bg2, RoundedCornerShape(4.dp))
                .clickable { menuOpen = true }
                .padding(horizontal = 12.dp),
        ) {
            Text(
                picked?.name?.ifBlank { untitled } ?: builtInName(slot, draft),
                fontSize = 17.sp,
                color = Wx.fg0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = Wx.fg2,
                modifier = Modifier.size(width = 16.dp, height = 24.dp),
            )
        }
        if (menuOpen) {
            // 微信式底部选择单：内置的在前（带档位说明），自己的提示词在后。
            data class Choice(val item: WxActionSheetItem, val select: () -> Unit)
            val choices = buildList {
                if (slot.tiered) {
                    WX_TIERS.forEach { tier ->
                        add(
                            Choice(
                                WxActionSheetItem(
                                    label = tierLabel(tier),
                                    note = tierNote(tier),
                                    selected = picked == null && draft.tier(slot) == tier,
                                ),
                            ) { onChange(draft.useTier(slot, tier)) },
                        )
                    }
                } else {
                    add(Choice(WxActionSheetItem(label = defaultName, selected = picked == null)) { onChange(draft.use(slot, null)) })
                }
                draft.list(slot).forEach { preset ->
                    add(Choice(WxActionSheetItem(label = preset.name.ifBlank { untitled }, selected = picked?.id == preset.id)) {
                        onChange(draft.use(slot, preset.id))
                    })
                }
            }
            WxActionSheet(
                onDismiss = { menuOpen = false },
                items = choices.map { it.item },
                cancelText = cancelText,
                onSelectItem = { index ->
                    menuOpen = false
                    choices.getOrNull(index)?.select?.invoke()
                },
            )
        }
    }
    if (picked != null) {
        Text(
            stringResource(R.string.wx_prompt_preset_name), fontSize = 14.sp, color = Wx.fg1,
            modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
        )
        WxTextField(
            picked.name, { onChange(draft.rename(slot, picked.id, it)) },
            modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
            placeholder = untitled,
            singleLine = true,
        )
    }
    Spacer(Modifier.height(8.dp))
    WxTextField(
        draft.text(slot), { onChange(draft.rewrite(slot, picked?.id.orEmpty(), it)) },
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
        placeholder = if (picked == null) null else blankNote,
        minLines = 2, maxLines = maxLines,
        readOnly = picked == null,
    )
    if (picked == null) {
        Text(readonlyNote, fontSize = 13.sp, color = Wx.fg2, modifier = Modifier.padding(start = 16.dp, top = 4.dp))
    }
    if (note != null) {
        Text(
            stringResource(note), fontSize = 14.sp, color = Wx.fg1,
            modifier = Modifier.padding(start = 16.dp, top = 4.dp),
        )
    }
    Spacer(Modifier.height(12.dp))
}

/** 选择框在槽位回到内置文本时显示的名字：带档位的显示版本名，其余是「默认」。 */
@Composable
private fun builtInName(slot: WechatPromptSlot, draft: PromptDraft): String =
    if (slot.tiered) tierLabel(draft.tier(slot)) else stringResource(R.string.wx_prompt_preset_default)

/** 「文字版」「生图版」「视频版」——版本单选和每格选择框共用。 */
@Composable
private fun tierLabel(tier: String): String = when (normalizeTier(tier)) {
    WX_TIER_IMAGE -> stringResource(R.string.wx_prompt_tier_image)
    WX_TIER_VIDEO -> stringResource(R.string.wx_prompt_tier_video)
    else -> stringResource(R.string.wx_prompt_tier_text)
}

/** 版本差别的一行小字，选择单里放在版本名下面。 */
@Composable
private fun tierNote(tier: String): String = when (normalizeTier(tier)) {
    WX_TIER_IMAGE -> stringResource(R.string.wx_prompt_tier_image_note)
    WX_TIER_VIDEO -> stringResource(R.string.wx_prompt_tier_video_note)
    else -> stringResource(R.string.wx_prompt_tier_text_note)
}

// ----------------------------------------------------------------------
// World books page
// ----------------------------------------------------------------------

@Composable
private fun WechatWorldSettingsPage(
    viewModel: WechatViewModel,
    settings: WechatSettings,
    data: WechatData,
    sessionInfo: WechatViewModel.SessionInfo?,
    onBack: () -> Unit,
) {
    var options by remember { mutableStateOf<List<WechatViewModel.WorldBookOption>>(emptyList()) }
    LaunchedEffectCompat { viewModel.listWorldBookOptions { options = it } }
    val toast = rememberSavedToast()
    // Books and entry picks belong to this conversation; the character budget is phone-wide.
    val own = data.sessionSettings ?: WechatSessionSettings()
    val selected = own.worldBookIds.toSet()
    var budget by rememberSaveable { mutableStateOf(settings.worldBookCharLimit.toString()) }
    DebouncedAutoSaveEffect(
        values = { listOf(budget) },
        save = {
            viewModel.saveSettings(
                viewModel.settings.value.copy(
                    worldBookCharLimit = budget.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0,
                )
            )
        },
    )
    // The entry picker of one attached book; an id ("" = closed) so it survives recomposition.
    var pickingBookId by rememberSaveable { mutableStateOf("") }
    BackHandler(enabled = pickingBookId.isNotEmpty()) { pickingBookId = "" }
    // 条目页是推入层：退场动画期间 pickingBookId 已清空，用最后一次的书撑住内容。
    var lastPickedBook by remember { mutableStateOf<WechatViewModel.WorldBookOption?>(null) }
    options.firstOrNull { it.id == pickingBookId }?.let { lastPickedBook = it }
    // 名称过滤：搜索只影响显示，勾选状态与排序不受它影响。
    var query by rememberSaveable { mutableStateOf("") }

    // 当前角色卡内嵌的世界书排最前（带标记，不自动勾选），已勾选的排在未勾选之前。
    val linkedId = sessionInfo?.characterId?.takeIf { it.isNotBlank() }
        ?.let(StDataStore::embeddedCharacterBookId)
    val ordered = remember(options, selected, linkedId) {
        options.sortedWith(
            compareByDescending<WechatViewModel.WorldBookOption> { it.id == linkedId }
                .thenByDescending { it.id in selected },
        )
    }
    val visible = query.trim().let { q ->
        if (q.isEmpty()) ordered else ordered.filter { it.name.contains(q, ignoreCase = true) }
    }

    // Always-on characters a book still contributes: its constant entries minus the unchecked ones.
    fun alwaysOn(book: WechatViewModel.WorldBookOption): Int =
        WechatPromptKit.alwaysOnChars(book.entries, own.worldBookExcludedEntries[book.id].orEmpty().toSet())

    // 常驻合计超过上限：弹一次窗说明后果，确认后不再重复弹，直到回到限内再次超限。
    val total = options.filter { it.id in selected }.sumOf { alwaysOn(it) }
    val budgetValue = budget.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
    val overLimit = total > budgetValue
    var overLimitAcked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(total, budgetValue) { if (!overLimit) overLimitAcked = false }
    if (overLimit && !overLimitAcked) {
        WxDialog(
            onDismiss = { overLimitAcked = true },
            title = stringResource(R.string.wx_worlds_over_limit_title),
            text = stringResource(R.string.wx_worlds_over_limit_body, total, budgetValue),
            confirmText = stringResource(R.string.wx_worlds_over_limit_ok),
            onConfirm = { overLimitAcked = true },
        )
    }

    WechatSubPage(stringResource(R.string.wx_settings_worlds), onBack) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.wx_worlds_desc), fontSize = 14.sp, color = Wx.fg1)
            Text(stringResource(R.string.wx_session_settings_note), fontSize = 14.sp, color = Wx.fg1)
            Spacer(Modifier.height(8.dp))
            WxSearchBar(query, { query = it }, placeholder = stringResource(R.string.wx_search))
            Spacer(Modifier.height(4.dp))
            if (options.isEmpty()) {
                Text(stringResource(R.string.wx_worlds_empty), fontSize = 13.sp, color = Wx.fg1)
            } else if (visible.isEmpty()) {
                Text(stringResource(R.string.wx_worlds_search_empty), fontSize = 13.sp, color = Wx.fg1)
            } else {
                WxCellsGroup {
                    visible.forEach { option ->
                        val attached = option.id in selected
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val next = if (attached) selected - option.id else selected + option.id
                                    viewModel.updateSessionSettings { it.copy(worldBookIds = next.toList()) }
                                    toast()
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Checkbox(checked = attached, onCheckedChange = null)
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(option.name, fontSize = 17.sp, color = Wx.fg0)
                                    if (option.id == linkedId) {
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            stringResource(R.string.wx_worlds_linked_badge),
                                            fontSize = 11.sp,
                                            color = Wx.orange,
                                        )
                                    }
                                }
                                Text(
                                    stringResource(R.string.wx_worlds_always_on, alwaysOn(option)),
                                    fontSize = 11.sp,
                                    color = Wx.fg1,
                                )
                            }
                            if (attached) {
                                Text(
                                    stringResource(R.string.wx_worlds_pick_entries),
                                    fontSize = 16.sp,
                                    color = Wx.link,
                                    modifier = Modifier.clickable { pickingBookId = option.id },
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                // What every request will carry before keyed entries fire, against the budget.
                Text(
                    stringResource(R.string.wx_worlds_always_on_total, total),
                    fontSize = 14.sp,
                    color = if (overLimit) Wx.red else Wx.fg1,
                )
            }
            Spacer(Modifier.height(12.dp))
            WxSectionTitle(stringResource(R.string.wx_worlds_budget_label))
            WxTextField(
                budget, { budget = it },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Text(
                stringResource(R.string.wx_worlds_budget_hint), fontSize = 14.sp, color = Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }
    WxSlideOver(visible = pickingBookId.isNotEmpty()) {
        (options.firstOrNull { it.id == pickingBookId } ?: lastPickedBook)?.let { book ->
            WechatWorldEntriesPage(viewModel = viewModel, own = own, book = book, onBack = { pickingBookId = "" })
        }
    }
}

@Composable
private fun WechatWorldEntriesPage(
    viewModel: WechatViewModel,
    own: WechatSessionSettings,
    book: WechatViewModel.WorldBookOption,
    onBack: () -> Unit,
) {
    val excluded = own.worldBookExcludedEntries[book.id].orEmpty().toSet()
    val effective = book.entries.count { it.enabled && it.id !in excluded }
    val untitled = stringResource(R.string.wx_world_entry_untitled)
    val constantLabel = stringResource(R.string.wx_world_entry_constant)
    val keyedLabel = stringResource(R.string.wx_world_entry_keyed)
    val disabledLabel = stringResource(R.string.wx_world_entry_disabled)

    WechatSubPage(book.name, onBack) {
        Column(Modifier.padding(16.dp)) {
            Text(
                stringResource(
                    R.string.wx_worlds_entries_summary,
                    effective,
                    book.entries.size,
                    WechatPromptKit.alwaysOnChars(book.entries, excluded),
                ),
                fontSize = 14.sp,
                color = Wx.fg1,
            )
            Spacer(Modifier.height(4.dp))
            WxCellsGroup {
                book.entries.forEachIndexed { index, entry ->
                    val inBook = entry.enabled
                    val checked = inBook && entry.id !in excluded
                    val title = entry.comment.ifBlank { entry.content.lineSequence().firstOrNull().orEmpty() }
                        .trim().take(40).ifBlank { untitled }
                    val kind = when {
                        !inBook -> disabledLabel
                        entry.constant -> constantLabel
                        else -> keyedLabel
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = inBook) {
                                viewModel.setWorldEntryExcluded(book.id, entry.id, checked)
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null, enabled = inBook)
                        Column(Modifier.weight(1f)) {
                            Text(
                                title,
                                fontSize = 14.sp,
                                color = if (inBook) Wx.fg0 else Wx.fg3,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "$kind · ${entry.content.length}",
                                fontSize = 11.sp,
                                color = Wx.fg1,
                                maxLines = 1,
                            )
                            if (entry.keys.isNotEmpty()) {
                                Text(
                                    entry.keys.joinToString("、"),
                                    fontSize = 11.sp,
                                    color = Wx.fg1,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (index != book.entries.lastIndex) {
                        Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(1.dp).background(Wx.line))
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// Story context page
// ----------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WechatStorySettingsPage(viewModel: WechatViewModel, settings: WechatSettings, data: WechatData, onBack: () -> Unit) {
    // Floor count and filter belong to this conversation; whether to carry the story at all is
    // phone-wide. 即改即存：各字段只在进页时初始化一次，修改由即时保存（开关）和
    // DebouncedAutoSaveEffect（文本）落盘，不再以设置值作 rememberSaveable key。
    val own = data.sessionSettings ?: WechatSessionSettings()
    val toast = rememberSavedToast()
    var include by rememberSaveable { mutableStateOf(settings.includeStoryContext) }
    var floors by rememberSaveable { mutableStateOf(own.storyContextFloors.toString()) }
    var filter by rememberSaveable { mutableStateOf(own.storyContextFilter) }
    var filterTags by rememberSaveable { mutableStateOf(own.storyContextFilterTags) }
    var sizes by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var preview by rememberSaveable { mutableStateOf(false) }
    // Closed tags the latest AI floor carries, offered as taps instead of typing.
    var suggestedTags by remember { mutableStateOf<List<String>>(emptyList()) }

    // Live count of what the story context would carry under the values on screen (saved or not).
    LaunchedEffect(floors, filter, filterTags) {
        sizes = viewModel.storyContextSizes(floors.toIntOrNull() ?: 0, filter, filterTags)
    }
    LaunchedEffect(Unit) {
        suggestedTags = viewModel.storySuggestedTags()
    }
    DebouncedAutoSaveEffect(
        values = { listOf(floors, filter, filterTags) },
        save = {
            viewModel.updateSessionSettings {
                it.copy(
                    storyContextFloors = floors.toIntOrNull() ?: it.storyContextFloors,
                    storyContextFilter = filter,
                    storyContextFilterTags = filterTags.trim(),
                )
            }
        },
    )

    // System back closes the preview before it leaves the page.
    BackHandler(enabled = preview) { preview = false }

    WechatSubPage(stringResource(R.string.wx_settings_story), onBack) {
        Column(Modifier.padding(16.dp)) {
            WxCellsGroup {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.wx_story_include), fontSize = 17.sp, color = Wx.fg0, modifier = Modifier.weight(1f))
                    Switch(checked = include, onCheckedChange = {
                        include = it
                        viewModel.saveSettings(viewModel.settings.value.copy(includeStoryContext = it))
                        toast()
                    })
                }
            }
            Text(
                stringResource(R.string.wx_story_include_desc), fontSize = 14.sp, color = Wx.fg1,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(stringResource(R.string.wx_session_settings_note), fontSize = 14.sp, color = Wx.fg1)
            Spacer(Modifier.height(12.dp))
            WxSectionTitle(stringResource(R.string.wx_story_floors))
            WxTextField(
                floors, { floors = it.filter(Char::isDigit).take(2) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Spacer(Modifier.height(12.dp))
            WxSectionTitle(stringResource(R.string.wx_story_filter_label))
            Column(Modifier.padding(horizontal = 16.dp)) {
                listOf(
                    WX_STORY_FILTER_ALL to R.string.wx_story_filter_all,
                    WX_STORY_FILTER_INSIDE to R.string.wx_story_filter_inside,
                    WX_STORY_FILTER_OUTSIDE to R.string.wx_story_filter_outside,
                ).forEach { (value, label) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clickable { filter = value },
                    ) {
                        RadioButton(selected = filter == value, onClick = null)
                        Text(stringResource(label), fontSize = 17.sp, color = Wx.fg0)
                    }
                }
            }
            if (filter != WX_STORY_FILTER_ALL) {
                if (suggestedTags.isNotEmpty()) {
                    WxSectionTitle(stringResource(R.string.wx_story_filter_tags_found))
                    val selectedTags = remember(filterTags) { WechatPromptKit.parseStoryFilterTags(filterTags) }
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        suggestedTags.forEach { tag ->
                            StoryFilterTagChip(
                                tag = tag,
                                // Selection follows the filter's own case-insensitive matching.
                                selected = selectedTags.any { it.equals(tag, ignoreCase = true) },
                                onClick = {
                                    val kept = selectedTags.filterNot { it.equals(tag, ignoreCase = true) }
                                    filterTags =
                                        if (kept.size != selectedTags.size) kept.joinToString(", ")
                                        else (selectedTags + tag).joinToString(", ")
                                },
                            )
                        }
                    }
                }
                WxSectionTitle(stringResource(R.string.wx_story_filter_tag))
                WxTextField(
                    filterTags, { filterTags = it },
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    singleLine = true,
                )
                Text(
                    stringResource(R.string.wx_story_filter_hint), fontSize = 14.sp, color = Wx.fg1,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            sizes?.let { (before, after) ->
                Text(
                    storyEstimateText(floors.toIntOrNull() ?: 0, before, after),
                    fontSize = 14.sp,
                    color = Wx.fg1,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            // The filtered text itself, exactly as a request would carry it.
            WxPrimaryButton(
                text = stringResource(R.string.wx_story_preview_button),
                tonal = true,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                onClick = { preview = true },
            )
            Spacer(Modifier.height(8.dp))
        }
    }
    WxSlideOver(visible = preview) {
        StoryPreviewPage(
            viewModel = viewModel,
            floors = floors.toIntOrNull() ?: 0,
            mode = filter,
            tagsRaw = filterTags,
            onBack = { preview = false },
        )
    }
}

/**
 * 预估行：过滤前/后两个数字换成主题色加粗，其余保持灰字。数字经 « » 哨兵占位符传进
 * 文案（占位符是 %2$s/%3$s），拼好后按哨兵拆开定位加粗区间。
 */
@Composable
private fun storyEstimateText(floors: Int, before: Int, after: Int): AnnotatedString {
    val marked = stringResource(
        R.string.wx_story_estimate, floors,
        "«$before", "»$after",
    )
    return buildAnnotatedString {
        var i = 0
        while (i < marked.length) {
            val c = marked[i]
            if (c == '«' || c == '»') {
                i++
                val start = i
                while (i < marked.length && marked[i].isDigit()) i++
                withStyle(SpanStyle(color = Wx.brand, fontWeight = FontWeight.SemiBold)) {
                    append(marked.substring(start, i))
                }
            } else {
                append(c)
                i++
            }
        }
    }
}

/** One suggested filter tag, tapped in or out; the tag text is the written form (`<content>`). */
@Composable
private fun StoryFilterTagChip(tag: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        tag,
        fontSize = 14.sp,
        color = if (selected) Color.White else Wx.fg0,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Wx.green else Wx.bg1)
            .border(1.dp, if (selected) Wx.green else Wx.lineStrong, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/**
 * The story context a phone request would carry, under the values set on the story page (saved
 * or not): the full 【最近剧情】 text, with its line and character count on top.
 */
@Composable
private fun StoryPreviewPage(
    viewModel: WechatViewModel,
    floors: Int,
    mode: String,
    tagsRaw: String,
    onBack: () -> Unit,
) {
    var lines by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(floors, mode, tagsRaw) {
        lines = viewModel.storyPreview(floors, mode, tagsRaw)
    }

    WechatSubPage(stringResource(R.string.wx_story_preview_title), onBack) {
        Column(Modifier.padding(16.dp)) {
            val shown = lines
            when {
                shown == null -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                shown.isEmpty() -> Text(stringResource(R.string.wx_story_preview_empty), fontSize = 13.sp, color = Wx.fg1)
                else -> {
                    Text(
                        stringResource(R.string.wx_story_preview_count, shown.size, shown.sumOf { it.length }),
                        fontSize = 14.sp,
                        color = Wx.fg1,
                    )
                    Spacer(Modifier.height(8.dp))
                    SelectionContainer {
                        Text(
                            text = shown.joinToString("\n"),
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Wx.fg0,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, Wx.lineStrong, RoundedCornerShape(6.dp))
                                .padding(8.dp),
                        )
                    }
                }
            }
        }
    }
}
