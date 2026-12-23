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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Visibility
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
import app.tellev.core.wechat.WxCustomApiProfile
import app.tellev.core.wechat.WechatGreetingOps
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
import app.tellev.core.model.WorldBookEntry
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WechatPromptPreset
import app.tellev.core.wechat.WechatPromptSlot
import app.tellev.core.wechat.promptText
import app.tellev.core.wechat.newPromptPresetId
import app.tellev.core.wechat.WechatSessionSettings
import app.tellev.core.wechat.WechatSettings
import app.tellev.core.wechat.WechatWalletOps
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
internal fun WechatDiscoverPage(
    viewModel: WechatViewModel,
    onOpenMoments: () -> Unit,
    onOpenMediaLibrary: () -> Unit = {},
    onOpenMap: () -> Unit = {},
    onOpenNearby: () -> Unit = {},
) {
    val data by viewModel.data.collectAsState()
    // 入口的计数只算当前会话（媒体库打开后再汇总跨会话头像）。
    val media = remember(data) { app.tellev.core.wechat.WechatMediaLibrary.collectSession(data) }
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
                )
                WxCell(
                    title = stringResource(R.string.wx_media_library_title),
                    desc = if (media.isNotEmpty()) {
                        stringResource(
                            R.string.wx_media_library_entry_desc,
                            media.count { !it.isVideo },
                            media.count { it.isVideo },
                        )
                    } else {
                        null
                    },
                    onClick = onOpenMediaLibrary,
                    leading = { WxIconChip(WxIcFolder, Wx.blue) },
                )
            }
        }
        // 地图 / 附近的人（设计纪要 §15）：同层入口；附近的人带未读红点（主动敲门等）。
        item(key = "map_nearby") {
            WxCellsGroup {
                WxCell(
                    title = stringResource(R.string.wx_discover_map_entry),
                    onClick = onOpenMap,
                    leading = { WxIconChip(WxIcMap, Wx.blue) },
                )
                WxCell(
                    title = stringResource(R.string.wx_discover_nearby_entry),
                    onClick = onOpenNearby,
                    leading = { WxIconChip(WxIcNearby, Wx.brand) },
                    trailing = {
                        WxBadge(data.nearbyUnread, dot = true)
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
                item(key = "gap-wallet") { Spacer(Modifier.height(8.dp)) }
                item(key = "wallet") {
                    WxCellsGroup {
                        WxCell(
                            title = stringResource(R.string.wx_wallet_entry),
                            desc = if (data.wallet == null) {
                                stringResource(R.string.wx_wallet_entry_uninit)
                            } else {
                                stringResource(
                                    R.string.wx_wallet_balance_short,
                                    WechatWalletOps.format(WechatWalletOps.balanceCents(data) ?: 0L),
                                )
                            },
                            onClick = { page = "wallet" },
                            leading = { WxIconChip(WxIcWallet, Wx.orange) },
                            showDivider = false,
                        )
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
                                generating -> stringResource(R.string.wx_avatar_contacts_busy)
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
                            title = stringResource(R.string.wx_settings_inject),
                            onClick = { page = "inject" },
                            leading = { WxIconChip(WxIcInner, Wx.blue) },
                        )
                        WxCell(
                            title = stringResource(R.string.wx_settings_story),
                            onClick = { page = "story" },
                            leading = { WxIconChip(WxIcTime, Wx.coral) },
                            // 「附近的人」设置入口随功能屏蔽暂时隐藏（nearby 子页保留，恢复时加回）。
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
    WxSlideOver(visible = page == "wallet") {
        WechatWalletPage(viewModel, data, onBack = { page = "" })
    }
    WxSlideOver(visible = page == "prompts") {
        WechatPromptSettingsPage(viewModel, settings, onBack = { page = "" })
    }
    WxSlideOver(visible = page == "inject") {
        WechatInjectSettingsPage(viewModel, settings, onBack = { page = "" })
    }
    WxSlideOver(visible = page == "worlds") {
        WechatWorldSettingsPage(viewModel, settings, data, sessionInfo, onBack = { page = "" })
    }
    WxSlideOver(visible = page == "story") {
        WechatStorySettingsPage(viewModel, settings, data, onBack = { page = "" })
    }
    WxSlideOver(visible = page == "nearby") {
        WechatNearbySettingsPage(viewModel, settings, onBack = { page = "" })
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
                onPickBuiltin = { id ->
                    viewModel.setMeAvatar("$WX_AVATAR_BUILTIN_PREFIX$id")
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
 * background (rules: the AI-contact prompt slot). Nothing is touched when the request fails.
 *
 * 打开时先查同角色卡有没有更早的会话生成过 AI 联系人（一路往前找，直到找到为止）：
 * 有就先弹继承询问——继承（不调接口，资料和头像直接搬过来）、AI 生成（落到下面的
 * 原有流程）、关闭；没有才直接进原有弹窗。已有联系人（含手动添加）时弹窗给
 * 「增量添加 / 全量替换」两个选项。
 */
@Composable
private fun AiContactsDialog(
    viewModel: WechatViewModel,
    data: WechatData,
    onGoWorlds: () -> Unit,
    onDismiss: () -> Unit,
) {
    var inheritable by remember { mutableStateOf<List<app.tellev.core.wechat.WxContact>?>(null) }
    var inheritLookupDone by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf<List<WechatViewModel.WorldBookOption>>(emptyList()) }
    var optionsLoaded by remember { mutableStateOf(false) }
    LaunchedEffectCompat {
        inheritable = viewModel.findInheritableContacts()
        inheritLookupDone = true
    }
    LaunchedEffectCompat {
        viewModel.listWorldBookOptions { options = it; optionsLoaded = true }
    }
    if (!inheritLookupDone || !optionsLoaded) return
    inheritable?.let { from ->
        WxDialog(
            onDismiss = onDismiss,
            title = stringResource(R.string.wx_ai_inherit_title),
            text = stringResource(R.string.wx_ai_inherit_text, from.size),
            confirmText = stringResource(R.string.wx_ai_inherit),
            onConfirm = {
                onDismiss()
                viewModel.inheritContacts(from)
            },
            middleText = stringResource(R.string.wx_ai_inherit_generate),
            onMiddle = { inheritable = null },
            dismissText = stringResource(R.string.wx_close),
        )
        return
    }
    val existingCount = data.contacts.size
    // 这个会话勾选的世界书里还有没有可用条目（启用的未被逐条取消，书里停用的被单独勾上）：
    // 一本都没有就生成不出联系人，先把用户引到世界书设置页。
    val own = data.sessionSettings ?: WechatSessionSettings()
    val excluded = own.worldBookExcludedEntries
    val extra = own.worldBookExtraEntries
    val hasUsableWorld = options.any {
        it.id in own.worldBookIds && it.entries.any { e ->
            val checked = if (e.enabled) e.id !in excluded[it.id].orEmpty() else e.id in extra[it.id].orEmpty()
            checked && e.content.isNotBlank()
        }
    }

    when {
        !hasUsableWorld -> WxDialog(
            onDismiss = onDismiss,
            title = stringResource(R.string.wx_menu_ai_contacts),
            content = {
                Column {
                    Text(stringResource(R.string.wx_ai_intro), fontSize = 14.sp, lineHeight = 22.sp, color = Wx.fg1)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.wx_ai_no_worlds),
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = Wx.orange,
                    )
                }
            },
            confirmText = stringResource(R.string.wx_ai_go_worlds),
            onConfirm = {
                onDismiss()
                onGoWorlds()
            },
            dismissText = stringResource(R.string.wx_close),
        )
        existingCount > 0 -> WxDialog(
            onDismiss = onDismiss,
            title = stringResource(R.string.wx_menu_ai_contacts),
            content = {
                Column {
                    Text(stringResource(R.string.wx_ai_intro), fontSize = 14.sp, lineHeight = 22.sp, color = Wx.fg1)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.wx_ai_mode_prompt, existingCount),
                        fontSize = 14.sp,
                        color = Wx.fg1,
                    )
                    Spacer(Modifier.height(10.dp))
                    AiModeOption(
                        title = stringResource(R.string.wx_ai_mode_append),
                        desc = stringResource(R.string.wx_ai_mode_append_desc),
                        onClick = {
                            onDismiss()
                            viewModel.regenerateContacts(WechatViewModel.ContactGenMode.APPEND_NEW)
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    AiModeOption(
                        title = stringResource(R.string.wx_ai_mode_replace),
                        desc = stringResource(R.string.wx_ai_mode_replace_desc),
                        onClick = {
                            onDismiss()
                            viewModel.regenerateContacts(WechatViewModel.ContactGenMode.REPLACE_ALL)
                        },
                    )
                }
            },
            dismissText = stringResource(R.string.wx_cancel),
        )
        else -> WxDialog(
            onDismiss = onDismiss,
            title = stringResource(R.string.wx_menu_ai_contacts),
            content = {
                Column {
                    Text(stringResource(R.string.wx_ai_intro), fontSize = 14.sp, lineHeight = 22.sp, color = Wx.fg1)
                }
            },
            confirmText = stringResource(R.string.wx_ai_generate),
            onConfirm = {
                onDismiss()
                viewModel.regenerateContacts(WechatViewModel.ContactGenMode.APPEND_NEW)
            },
            dismissText = stringResource(R.string.wx_close),
        )
    }
}

/** 「AI 生成联系人」已有联系人时的生成方式选项行：标题 + 灰色说明，整块可点。 */
@Composable
private fun AiModeOption(title: String, desc: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Wx.bg1, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Wx.fg0)
        Spacer(Modifier.height(2.dp))
        Text(desc, fontSize = 12.sp, lineHeight = 18.sp, color = Wx.fg2)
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
    // 本次弹窗内每人随机分配的镜头（AVATAR_POSES 下标）：进弹窗第一次取用时随机，
    // 之后取消勾选再勾选会换一个（换时避开当前值，保证肉眼可见地变）。
    val poseOf = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    fun poseIndexFor(contactId: String): Int =
        poseOf.getOrPut(contactId) { kotlin.random.Random.nextInt(WechatPromptKit.AVATAR_POSES.size) }
    fun reshufflePose(contactId: String) {
        val n = WechatPromptKit.AVATAR_POSES.size
        val current = poseIndexFor(contactId)
        poseOf[contactId] = (current + 1 + kotlin.random.Random.nextInt(n - 1)) % n
    }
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
                // 本轮镜头的小字标签：key → 本地化文案（发给 AI 的机位指示在 WechatPromptKit）。
                val poseLabels = WechatPromptKit.AVATAR_POSES.associate { pose ->
                    pose.key to when (pose.key) {
                        "closeup_front" -> stringResource(R.string.wx_avatar_pose_closeup_front)
                        "closeup_side" -> stringResource(R.string.wx_avatar_pose_closeup_side)
                        "half_front" -> stringResource(R.string.wx_avatar_pose_half_front)
                        else -> stringResource(R.string.wx_avatar_pose_half_side)
                    }
                }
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
                                    if (contact.id in checked) reshufflePose(contact.id)
                                }
                                .padding(vertical = 2.dp),
                        ) {
                            Checkbox(
                                checked = contact.id in checked,
                                onCheckedChange = {
                                    checked = if (it) checked + contact.id else checked - contact.id
                                    if (it) reshufflePose(contact.id)
                                },
                            )
                            WxContactAvatar(data = data, contactId = contact.id, size = 36.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(contact.displayName().ifBlank { "?" }, fontSize = 15.sp, color = Wx.fg0, maxLines = 1)
                                if (contact.id in checked) {
                                    // 本次镜头：批量按弹窗随机分配的机位让 AI 写进提示词（小字标出）。
                                    Text(
                                        stringResource(
                                            R.string.wx_avatar_pose_this,
                                            poseLabels[WechatPromptKit.avatarPose(poseIndexFor(contact.id)).key].orEmpty(),
                                        ),
                                        fontSize = 12.sp,
                                        color = Wx.brand,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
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
            viewModel.generateAvatarsBatch(
                checked.toList(),
                checked.associate { it to WechatPromptKit.AVATAR_POSES[poseIndexFor(it)].instruction },
            )
        },
        dismissText = stringResource(R.string.wx_cancel),
    )
}

/** 子页骨架：44dp 顶栏 + bg0 内容列。 */
@Composable
internal fun WechatSubPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        WxTopBar(title = title, onBack = onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            content()
        }
    }
}

/** 即时保存后的提示：复用全局「已保存」文案。 */
@Composable
internal fun rememberSavedToast(): () -> Unit {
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
internal fun DebouncedAutoSaveEffect(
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

/** 「我」的头像弹层：上传（相册 → 裁剪）或选一个内置纯色头像（仅「我」可用，明→暗排布）。 */
@Composable
private fun WechatMeAvatarSheet(
    current: String,
    onPickImage: () -> Unit,
    onPickBuiltin: (String) -> Unit,
    onBack: () -> Unit,
) {
    // 旧版按序号存的选中态映射到规范 id 再比对，避免换版后选中框错位。
    val selectedId = wxBuiltinAvatarId(current)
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
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                WX_DEFAULT_AVATARS.chunked(columns).forEach { rowAvatars ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        rowAvatars.forEach { avatar ->
                            val selected = selectedId == avatar.id
                            androidx.compose.foundation.Image(
                                androidx.compose.ui.res.painterResource(avatar.res),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(WxDim.AVATAR_CORNER.dp))
                                    .then(
                                        if (selected) Modifier.border(2.dp, Wx.brand, RoundedCornerShape(WxDim.AVATAR_CORNER.dp))
                                        else Modifier,
                                    )
                                    .clickable { onPickBuiltin(avatar.id) },
                            )
                        }
                        repeat(columns - rowAvatars.size) { Spacer(Modifier.size(64.dp)) }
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

/**
 * 「附近的人」设置：主动敲门频率（每个刷新段最多几人来敲门，0~3 可选，0 = 关闭）。
 * 选择立即存进 [WechatSettings.knockMaxPerSegment]，下次懒刷新生效。
 */
@Composable
private fun WechatNearbySettingsPage(
    viewModel: WechatViewModel,
    settings: WechatSettings,
    onBack: () -> Unit,
) {
    val toast = rememberSavedToast()
    val current = WechatGreetingOps.clampKnocksPerSegment(settings.knockMaxPerSegment)
    WechatSubPage(stringResource(R.string.wx_settings_nearby), onBack) {
        Column(Modifier.padding(16.dp)) {
            WxSectionTitle(stringResource(R.string.wx_nearby_knock_setting))
            WxCellsGroup {
                (0..WechatGreetingOps.KNOCK_SETTING_MAX).forEachIndexed { index, value ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                viewModel.saveSettings(viewModel.settings.value.copy(knockMaxPerSegment = value))
                                toast()
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = current == value,
                                onClick = {
                                    viewModel.saveSettings(viewModel.settings.value.copy(knockMaxPerSegment = value))
                                    toast()
                                },
                            )
                            Text(
                                stringResource(R.string.wx_nearby_knock_option, value),
                                fontSize = 17.sp,
                                color = Wx.fg0,
                            )
                        }
                        if (index < WechatGreetingOps.KNOCK_SETTING_MAX) {
                            Box(
                                Modifier
                                    .padding(start = 40.dp)
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(Wx.line),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.wx_nearby_knock_setting_hint),
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = Wx.fg1,
            )
        }
    }
}

@Composable
private fun WechatApiSettingsPage(viewModel: WechatViewModel, settings: WechatSettings, onBack: () -> Unit) {
    val toast = rememberSavedToast()
    // 独立 API 支持多份配置：下拉切换激活配置，字段直接绑定激活配置。
    // 密钥单独存 SecretStore（按配置 id 分开），不进设置 json。
    // 编辑态说明：DebouncedAutoSaveEffect 的 LaunchedEffect(Unit) 只捕获首帧闭包，
    // 所以这里的所有编辑状态必须用「进页时初始化一次」的稳定 delegate——不能按
    // activeProfileId 换 key 重挂（否则切换后闭包读到的是已冻结的旧 delegate，
    // 落盘会把旧值写回去，表现为改名/改字段全部失效）。配置表整份放在本地
    // [profilesEdit]，落盘时整表写回，不再反读 viewModel.settings.value，
    // 新建/删除与异步落盘之间也就没有竞态。
    var apiMode by rememberSaveable { mutableStateOf(settings.apiMode) }
    var profilesEdit by remember { mutableStateOf(settings.customApiProfiles) }
    var activeProfileId by remember {
        mutableStateOf(
            settings.customApiProfiles.firstOrNull { it.id == settings.customActiveProfileId }?.id
                ?: settings.customApiProfiles.firstOrNull()?.id.orEmpty(),
        )
    }
    val activeProfile = profilesEdit.firstOrNull { it.id == activeProfileId }
    var maxTokens by rememberSaveable { mutableStateOf(settings.maxTokens.toString()) }
    var temperature by rememberSaveable { mutableStateOf(settings.temperature.toString()) }
    var topP by rememberSaveable { mutableStateOf(settings.topP?.toString().orEmpty()) }
    var customKey by remember { mutableStateOf("") }
    // 密钥按配置异步读取：读到之前不允许回写（否则切换瞬间会把上一个配置的
    // 密钥写进新配置的槽位）。keyLoadedFor 记录当前 customKey 属于哪个配置。
    var keyLoadedFor by remember { mutableStateOf<String?>(null) }
    var profileMenuOpen by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }
    var fetchedModels by remember(activeProfileId) { mutableStateOf<List<String>>(emptyList()) }
    val context = LocalContext.current
    // 切配置时重读该配置的密钥（密钥按配置 id 存 SecretStore）。
    LaunchedEffect(activeProfileId) {
        if (activeProfileId.isEmpty()) {
            customKey = ""
            keyLoadedFor = ""
            return@LaunchedEffect
        }
        val target = activeProfileId
        customKey = ""
        keyLoadedFor = null
        viewModel.loadCustomApiKey(target) {
            if (activeProfileId == target) {
                customKey = it
                keyLoadedFor = target
            }
        }
    }
    DebouncedAutoSaveEffect(
        values = { listOf(apiMode, activeProfileId, profilesEdit, maxTokens, temperature, topP, customKey, keyLoadedFor) },
        save = {
            val active = profilesEdit.firstOrNull { it.id == activeProfileId }
            viewModel.saveSettings(
                viewModel.settings.value.copy(
                    apiMode = apiMode,
                    maxTokens = maxTokens.trim().toIntOrNull()?.coerceIn(256, 65536) ?: viewModel.settings.value.maxTokens,
                    temperature = temperature.trim().toDoubleOrNull()?.coerceIn(0.0, 2.0) ?: viewModel.settings.value.temperature,
                    // top_p：留空 = 不发送（走服务端默认）；填了非法值则保留旧值。
                    topP = run {
                        val t = topP.trim()
                        when {
                            t.isEmpty() -> null
                            else -> t.toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: viewModel.settings.value.topP
                        }
                    },
                    customActiveProfileId = activeProfileId,
                    customApiProfiles = profilesEdit.map { profile ->
                        if (profile.id == activeProfileId) profile.copy(
                            name = profile.name.trim().ifBlank {
                                UiStrings.get(S.wx_api_profile_default, profilesEdit.indexOf(profile) + 1)
                            },
                        ) else profile
                    },
                    // 旧版单字段镜像激活配置：降级回旧版仍能读到同一份配置。
                    customBaseUrl = active?.baseUrl ?: viewModel.settings.value.customBaseUrl,
                    customModel = active?.model ?: viewModel.settings.value.customModel,
                    customModelsPath = active?.modelsPath ?: viewModel.settings.value.customModelsPath,
                    customChatPath = active?.chatPath ?: viewModel.settings.value.customChatPath,
                )
            )
            if (keyLoadedFor == activeProfileId && activeProfileId.isNotEmpty()) {
                viewModel.saveCustomApiKey(activeProfileId, customKey)
            }
        },
    )
    fun updateActive(transform: (WxCustomApiProfile) -> WxCustomApiProfile) {
        if (activeProfileId.isEmpty()) return
        profilesEdit = profilesEdit.map { if (it.id == activeProfileId) transform(it) else it }
    }
    fun addProfile() {
        val id = java.util.UUID.randomUUID().toString().substring(0, 8)
        profilesEdit = profilesEdit + WxCustomApiProfile(
            id = id,
            name = UiStrings.get(S.wx_api_profile_default, profilesEdit.size + 1),
        )
        activeProfileId = id
        testResult = null
        fetchedModels = emptyList()
    }
    fun deleteActiveProfile() {
        val target = activeProfileId.takeIf { it.isNotEmpty() } ?: return
        viewModel.saveCustomApiKey(target, "") // 密钥随配置一起删
        val remaining = profilesEdit.filterNot { it.id == target }
        profilesEdit = remaining
        activeProfileId = remaining.firstOrNull()?.id.orEmpty()
        testResult = null
        fetchedModels = emptyList()
        Toast.makeText(context, context.getString(R.string.wx_api_profile_deleted), Toast.LENGTH_SHORT).show()
    }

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
                        // 配置下拉：列出全部配置（激活项打勾），点切换；底部「新建配置」。
                        WxSectionTitle(stringResource(R.string.wx_api_profile_label), modifier = Modifier.padding(top = 0.dp))
                        Box(Modifier.padding(top = 4.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Wx.bg1)
                                    .clickable { profileMenuOpen = true }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    activeProfile?.name?.ifBlank { null }
                                        ?: stringResource(R.string.wx_api_profile_none),
                                    fontSize = 15.sp,
                                    color = Wx.fg0,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = Wx.fg1)
                            }
                            DropdownMenu(expanded = profileMenuOpen, onDismissRequest = { profileMenuOpen = false }) {
                                profilesEdit.forEach { profile ->
                                    DropdownMenuItem(
                                        text = { Text(profile.name.ifBlank { stringResource(R.string.wx_api_profile_none) }) },
                                        leadingIcon = {
                                            if (profile.id == activeProfileId) {
                                                Icon(Icons.Default.Check, contentDescription = null)
                                            }
                                        },
                                        onClick = {
                                            profileMenuOpen = false
                                            if (activeProfileId != profile.id) {
                                                testResult = null
                                                fetchedModels = emptyList()
                                                activeProfileId = profile.id
                                            }
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.wx_api_profile_add)) },
                                    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                                    onClick = {
                                        profileMenuOpen = false
                                        addProfile()
                                    },
                                )
                            }
                        }
                        // 删除当前配置：紧挨下拉，动作就近；密钥随配置一起清，点完有提示。
                        if (activeProfileId.isNotEmpty()) {
                            Text(
                                stringResource(R.string.wx_api_profile_delete),
                                fontSize = 14.sp,
                                color = Wx.red,
                                modifier = Modifier
                                    .padding(top = 8.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { deleteActiveProfile() }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                        // 配置名称：留空时按默认名落盘。
                        if (activeProfileId.isNotEmpty()) {
                            WxSectionTitle(stringResource(R.string.wx_api_profile_name))
                            WxTextField(
                                activeProfile?.name.orEmpty(), { newName -> updateActive { profile -> profile.copy(name = newName) } },
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                singleLine = true,
                            )
                        }
                        WxSectionTitle(stringResource(R.string.wx_api_custom_url))
                        WxTextField(
                            activeProfile?.baseUrl.orEmpty(), { url -> updateActive { it.copy(baseUrl = url) } },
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
                            activeProfile?.model.orEmpty(), { model -> updateActive { it.copy(model = model) } },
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
                                                updateActive { profile -> profile.copy(model = id) }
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
                            activeProfile?.modelsPath.orEmpty(), { path -> updateActive { profile -> profile.copy(modelsPath = path) } },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            singleLine = true,
                        )
                        WxSectionTitle(stringResource(R.string.wx_api_custom_chat_path))
                        WxTextField(
                            activeProfile?.chatPath.orEmpty(), { path -> updateActive { profile -> profile.copy(chatPath = path) } },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            singleLine = true,
                        )
                        // 附加请求体（JSON）：随请求并入 body 末尾，可覆盖 temperature 等同名参数；空/非法则不发。
                        WxSectionTitle(stringResource(R.string.wx_api_custom_extra_body))
                        WxTextField(
                            activeProfile?.extraBodyJson.orEmpty(), { text -> updateActive { profile -> profile.copy(extraBodyJson = text) } },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                        Text(
                            stringResource(R.string.wx_api_custom_extra_body_hint),
                            fontSize = 14.sp,
                            color = Wx.fg1,
                            modifier = Modifier.padding(top = 4.dp),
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
                                        activeProfile?.baseUrl.orEmpty().trim(), customKey.trim(), activeProfile?.model.orEmpty().trim(),
                                        activeProfile?.modelsPath.orEmpty().trim(), activeProfile?.chatPath.orEmpty().trim(),
                                        activeProfile?.extraBodyJson.orEmpty().trim(),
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
                                        activeProfile?.baseUrl.orEmpty().trim(), customKey.trim(), activeProfile?.modelsPath.orEmpty().trim(),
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
            WxSectionTitle(stringResource(R.string.wx_gen_top_p))
            WxTextField(
                topP, { topP = it },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Text(
                stringResource(R.string.wx_gen_top_p_hint), fontSize = 14.sp, color = Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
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
        // 只换支持这一档的槽位：视频通话提示词只有文字版 / 生图版，选视频版时它留在原档。
        val tieredIds = WechatPromptSlot.entries.filter { t in it.tierChoices }.map { it.id }.toSet()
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
private fun WechatPromptSettingsPage(viewModel: WechatViewModel, settings: WechatSettings, onBack: () -> Unit) {
    // 即改即存：draft 只在进页时初始化一次，每次修改由 DebouncedAutoSaveEffect 落盘。
    // 不再以 settings 作 rememberSaveable key——否则落盘后 settings 更新会重建
    // 输入框，正在打字时丢焦点。
    var draft by rememberSaveable(stateSaver = PromptDraftSaver) { mutableStateOf(PromptDraft(settings)) }
    // The preset whose deletion is being confirmed: "slot id|preset id", blank = no dialog.
    var deleting by rememberSaveable { mutableStateOf("") }
    val askDelete: (WechatPromptSlot, String) -> Unit = { slot, id -> deleting = "${slot.id}|$id" }
    val presetCtx = LocalContext.current
    val presetEntries = remember(settings.presetModePresetJson) {
        WechatPromptKit.presetPromptEntries(settings.presetModePresetJson)
    }
    var showPresetPicker by remember { mutableStateOf(false) }
    var showPresetEntries by remember { mutableStateOf(false) }
    var presetOptions by remember { mutableStateOf<List<WechatViewModel.PresetOption>?>(null) }
    // 注入量配置（正文 / 朋友圈注入条数等）已拆到独立的注入量设置页（WechatInjectSettingsPage）。
    DebouncedAutoSaveEffect(
        values = { listOf(draft) },
        save = { viewModel.saveSettings(draft.toSettings(viewModel.settings.value)) },
    )

    WechatSubPage(stringResource(R.string.wx_settings_prompts), onBack) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.wx_prompt_slots_note), fontSize = 14.sp, color = Wx.fg1)
            Spacer(Modifier.height(16.dp))
            // 强力破限模式：聊天回复改走预设副本（正文同款管线）。开关关着时与现状完全一致；
            // 预设是从主预设库选来的一份独立副本，条目开关也只改这份副本。
            WxCellsGroup {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.wx_preset_mode_switch), fontSize = 17.sp, color = Wx.fg0)
                        Text(
                            stringResource(R.string.wx_preset_mode_switch_hint),
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = Wx.fg1,
                        )
                    }
                    Switch(
                        checked = settings.presetMode,
                        onCheckedChange = { viewModel.saveSettings(settings.copy(presetMode = it)) },
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .background(Wx.brand.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                        .clickable {
                            showPresetPicker = true
                            presetOptions = null
                            viewModel.listPresetModePresetOptions { presetOptions = it }
                        }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(stringResource(R.string.wx_preset_mode_choose_preset), fontSize = 15.sp, color = Wx.brand)
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    if (settings.presetModePresetName.isNotBlank()) {
                        stringResource(R.string.wx_preset_mode_current, settings.presetModePresetName)
                    } else {
                        stringResource(R.string.wx_preset_mode_none)
                    },
                    fontSize = 13.sp,
                    color = Wx.fg1,
                )
            }
            if (settings.presetModePresetName.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .background(Wx.brand.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                            .clickable { showPresetEntries = true }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(stringResource(R.string.wx_preset_mode_choose_entries), fontSize = 15.sp, color = Wx.brand)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        stringResource(
                            R.string.wx_preset_mode_entries_count,
                            presetEntries.count { it.enabled },
                            presetEntries.size,
                        ),
                        fontSize = 13.sp,
                        color = Wx.fg1,
                    )
                }
            }
            Text(
                stringResource(R.string.wx_preset_mode_picker_hint),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = Wx.fg1,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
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
                WechatPromptSlot.CALL, R.string.wx_prompt_call_label, draft, maxLines = 10,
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
            PromptSlot(
                WechatPromptSlot.PROXY_SEND, R.string.wx_prompt_proxy_send_label, draft, maxLines = 6,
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
    if (showPresetPicker) {
        WxDialog(
            onDismiss = { showPresetPicker = false },
            title = stringResource(R.string.wx_preset_mode_picker_title),
            content = {
                Column {
                    val options = presetOptions
                    when {
                        options == null -> Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = Wx.brand,
                            )
                        }
                        options.isEmpty() -> Text(
                            stringResource(R.string.wx_preset_mode_picker_empty),
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            color = Wx.fg1,
                        )
                        else -> options.forEach { option ->
                            val selected = settings.presetModePresetName == option.id
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showPresetPicker = false
                                        viewModel.selectPresetModePreset(option.id) { ok ->
                                            Toast.makeText(
                                                presetCtx,
                                                if (ok) {
                                                    presetCtx.getString(R.string.wx_preset_mode_select_ok, option.name)
                                                } else {
                                                    presetCtx.getString(R.string.wx_preset_mode_select_fail)
                                                },
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                    .padding(vertical = 10.dp),
                            ) {
                                Text(
                                    option.name,
                                    fontSize = 15.sp,
                                    color = Wx.fg0,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (selected) {
                                    Icon(Icons.Filled.Check, contentDescription = null, tint = Wx.brand)
                                }
                            }
                        }
                    }
                }
            },
            confirmText = stringResource(R.string.wx_close),
            onConfirm = { showPresetPicker = false },
        )
    }
    if (showPresetEntries) {
        WxDialog(
            onDismiss = { showPresetEntries = false },
            title = stringResource(R.string.wx_preset_mode_entries_title),
            content = {
                Column {
                    Text(
                        stringResource(R.string.wx_preset_mode_entries_note),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = Wx.fg1,
                    )
                    Spacer(Modifier.height(8.dp))
                    if (presetEntries.isEmpty()) {
                        Text(
                            stringResource(R.string.wx_preset_mode_entries_empty),
                            fontSize = 14.sp,
                            color = Wx.fg1,
                        )
                    } else {
                        presetEntries.forEach { entry ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.togglePresetModePrompt(entry.identifier, !entry.enabled)
                                    }
                                    .padding(vertical = 4.dp),
                            ) {
                                Text(
                                    entry.name,
                                    fontSize = 14.sp,
                                    color = Wx.fg0,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Switch(
                                    checked = entry.enabled,
                                    onCheckedChange = { viewModel.togglePresetModePrompt(entry.identifier, it) },
                                )
                            }
                        }
                    }
                }
            },
            confirmText = stringResource(R.string.wx_close),
            onConfirm = { showPresetEntries = false },
        )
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
 * 注入量设置页：所有「往上下文里带多少条 / 带哪个时间范围」的配置集中在这里——
 * 私聊（聊天窗口 + 描边卡片里的「TA 所在的群聊」）、群聊（聊天窗口 + 「群内成员的私聊」）、
 * 朋友圈（时间范围滚轮 + 每窗口条数）、微信 → 正文（私聊 / 群聊 / 朋友圈注入条数，
 * 含 token 估算）。条数输入即改即存，时间范围点开滚轮弹层选完落盘。
 */
@Composable
private fun WechatInjectSettingsPage(viewModel: WechatViewModel, settings: WechatSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    var singleWindow by rememberSaveable { mutableStateOf(settings.historyMessageLimit.toString()) }
    var groupWindow by rememberSaveable { mutableStateOf(settings.groupHistoryMessageLimit.toString()) }
    var injectMax by rememberSaveable { mutableStateOf(settings.storyInjectMaxMessages.toString()) }
    var injectMaxGroup by rememberSaveable { mutableStateOf(settings.storyInjectMaxGroupMessages.toString()) }
    var injectMaxMoments by rememberSaveable { mutableStateOf(settings.storyInjectMaxMoments.toString()) }
    var momentsLimit by rememberSaveable { mutableStateOf(settings.momentsHistoryMaxPerChat.toString()) }
    var peerLimit by rememberSaveable { mutableStateOf(settings.peerGroupHistoryLimit.toString()) }
    var peerChats by rememberSaveable { mutableStateOf(settings.peerGroupHistoryMaxChats.toString()) }
    var peerBudget by rememberSaveable { mutableStateOf(settings.peerGroupHistoryCharBudget.toString()) }
    var memberLimit by rememberSaveable { mutableStateOf(settings.groupMemberPrivateLimit.toString()) }
    var mediaEnabled by rememberSaveable { mutableStateOf(settings.mediaPromptFullEnabled) }
    var mediaFull by rememberSaveable { mutableStateOf(settings.mediaPromptFullCount.toString()) }
    var showWheel by rememberSaveable { mutableStateOf(false) }
    var showPeerWheel by rememberSaveable { mutableStateOf(false) }
    var showMemberWheel by rememberSaveable { mutableStateOf(false) }
    var showStoryWheel by rememberSaveable { mutableStateOf(false) }
    DebouncedAutoSaveEffect(
        values = { listOf(singleWindow, groupWindow, injectMax, injectMaxGroup, injectMaxMoments, momentsLimit, peerLimit, peerChats, peerBudget, memberLimit, mediaEnabled, mediaFull) },
        save = {
            val latest = viewModel.settings.value
            viewModel.saveSettings(
                latest.copy(
                    historyMessageLimit = singleWindow.toIntOrNull()?.coerceIn(1, 2000) ?: latest.historyMessageLimit,
                    groupHistoryMessageLimit = groupWindow.toIntOrNull()?.coerceIn(1, 2000) ?: latest.groupHistoryMessageLimit,
                    storyInjectMaxMessages = injectMax.toIntOrNull()?.coerceIn(1, 5000) ?: latest.storyInjectMaxMessages,
                    storyInjectMaxGroupMessages = injectMaxGroup.toIntOrNull()?.coerceIn(1, 5000) ?: latest.storyInjectMaxGroupMessages,
                    storyInjectMaxMoments = injectMaxMoments.toIntOrNull()?.coerceIn(1, 200) ?: latest.storyInjectMaxMoments,
                    momentsHistoryMaxPerChat = momentsLimit.toIntOrNull()?.coerceIn(1, 2000) ?: latest.momentsHistoryMaxPerChat,
                    peerGroupHistoryLimit = peerLimit.toIntOrNull()?.coerceIn(0, 2000) ?: latest.peerGroupHistoryLimit,
                    peerGroupHistoryMaxChats = peerChats.toIntOrNull()?.coerceIn(1, 100) ?: latest.peerGroupHistoryMaxChats,
                    peerGroupHistoryCharBudget = peerBudget.toIntOrNull()?.coerceIn(0, 1_000_000) ?: latest.peerGroupHistoryCharBudget,
                    groupMemberPrivateLimit = memberLimit.toIntOrNull()?.coerceIn(0, 2000) ?: latest.groupMemberPrivateLimit,
                    mediaPromptFullEnabled = mediaEnabled,
                    mediaPromptFullCount = mediaFull.toIntOrNull()?.coerceIn(1, 50) ?: latest.mediaPromptFullCount.coerceIn(1, 50),
                ),
            )
        },
    )

    // 时间范围的展示文案：不限 / 纯小时 / 纯天 / 天 + 小时。
    val timeSummary = when {
        settings.momentsHistoryDays < 0 -> stringResource(R.string.wx_inject_time_unlimited)
        settings.momentsHistoryDays == 0 -> stringResource(R.string.wx_inject_time_hours, settings.momentsHistoryHours)
        settings.momentsHistoryHours == 0 -> stringResource(R.string.wx_inject_time_days, settings.momentsHistoryDays)
        else -> stringResource(R.string.wx_inject_time_days_hours, settings.momentsHistoryDays, settings.momentsHistoryHours)
    }
    val peerTimeSummary = when {
        settings.peerGroupHistoryDays < 0 -> stringResource(R.string.wx_inject_time_unlimited)
        settings.peerGroupHistoryDays == 0 -> stringResource(R.string.wx_inject_time_hours, settings.peerGroupHistoryHours)
        settings.peerGroupHistoryHours == 0 -> stringResource(R.string.wx_inject_time_days, settings.peerGroupHistoryDays)
        else -> stringResource(R.string.wx_inject_time_days_hours, settings.peerGroupHistoryDays, settings.peerGroupHistoryHours)
    }
    val memberTimeSummary = when {
        settings.groupMemberPrivateDays < 0 -> stringResource(R.string.wx_inject_time_unlimited)
        settings.groupMemberPrivateDays == 0 -> stringResource(R.string.wx_inject_time_hours, settings.groupMemberPrivateHours)
        settings.groupMemberPrivateHours == 0 -> stringResource(R.string.wx_inject_time_days, settings.groupMemberPrivateDays)
        else -> stringResource(R.string.wx_inject_time_days_hours, settings.groupMemberPrivateDays, settings.groupMemberPrivateHours)
    }
    val storyTimeSummary = when {
        settings.storyInjectDays < 0 -> stringResource(R.string.wx_inject_time_unlimited)
        settings.storyInjectDays == 0 -> stringResource(R.string.wx_inject_time_hours, settings.storyInjectHours)
        settings.storyInjectHours == 0 -> stringResource(R.string.wx_inject_time_days, settings.storyInjectDays)
        else -> stringResource(R.string.wx_inject_time_days_hours, settings.storyInjectDays, settings.storyInjectHours)
    }

    WechatSubPage(stringResource(R.string.wx_settings_inject), onBack) {
        Column(Modifier.padding(16.dp)) {
            // 私聊：聊天窗口历史条数 + 描边卡片里的「TA 所在的群聊」（群聊 → 私聊的背景注入）。
            WxSectionTitle(stringResource(R.string.wx_inject_single_section))
            WxSectionTitle(stringResource(R.string.wx_inject_single_window))
            WxTextField(
                singleWindow, { singleWindow = it.filter(Char::isDigit).take(4) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Text(
                stringResource(R.string.wx_inject_single_window_hint), fontSize = 14.sp, lineHeight = 20.sp,
                color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))

            // TA 所在群聊：私聊请求里对方参加的群聊记录（背景材料）。此前这些量只有默认值
            // 没有入口；时间窗口与朋友圈同款滚轮。
            WxBorderedCard(modifier = Modifier.padding(horizontal = 8.dp)) {
                WxSectionTitle(stringResource(R.string.wx_inject_peer_section))
                WxCellsGroup {
                    WxCell(
                        title = stringResource(R.string.wx_inject_peer_window),
                        desc = peerTimeSummary,
                        onClick = { showPeerWheel = true },
                        showDivider = false,
                    )
                }
                Text(
                    stringResource(R.string.wx_inject_peer_window_hint), fontSize = 14.sp, lineHeight = 20.sp,
                    color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Spacer(Modifier.height(12.dp))
                WxSectionTitle(stringResource(R.string.wx_inject_peer_limit))
                WxTextField(
                    peerLimit, { peerLimit = it.filter(Char::isDigit).take(4) },
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    singleLine = true,
                )
                Text(
                    stringResource(R.string.wx_inject_peer_limit_hint), fontSize = 14.sp, lineHeight = 20.sp,
                    color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Spacer(Modifier.height(12.dp))
                WxSectionTitle(stringResource(R.string.wx_inject_peer_chats))
                WxTextField(
                    peerChats, { peerChats = it.filter(Char::isDigit).take(3) },
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    singleLine = true,
                )
                Text(
                    stringResource(R.string.wx_inject_peer_chats_hint), fontSize = 14.sp, lineHeight = 20.sp,
                    color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Spacer(Modifier.height(12.dp))
                WxSectionTitle(stringResource(R.string.wx_inject_peer_budget))
                WxTextField(
                    peerBudget, { peerBudget = it.filter(Char::isDigit).take(7) },
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    singleLine = true,
                )
                Text(
                    stringResource(R.string.wx_inject_peer_budget_hint), fontSize = 14.sp, lineHeight = 20.sp,
                    color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(4.dp))
            // 大类分割线：私聊｜群聊｜朋友圈｜微信 → 正文。
            WxSectionDivider()

            // 群聊：聊天窗口历史条数 + 描边卡片里的「群内成员的私聊」（私聊 → 群聊的背景注入）。
            WxSectionTitle(stringResource(R.string.wx_inject_group_section))
            WxSectionTitle(stringResource(R.string.wx_inject_group_window))
            WxTextField(
                groupWindow, { groupWindow = it.filter(Char::isDigit).take(4) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Text(
                stringResource(R.string.wx_inject_group_window_hint), fontSize = 14.sp, lineHeight = 20.sp,
                color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))

            // 群内成员的私聊：群聊请求里各群成员与用户的私聊记录（背景材料），与上面的
            // 「TA 所在群聊」互为镜像——私聊窗口带群记录，群聊窗口带成员私聊记录。
            WxBorderedCard(modifier = Modifier.padding(horizontal = 8.dp)) {
                WxSectionTitle(stringResource(R.string.wx_inject_member_section))
                WxCellsGroup {
                    WxCell(
                        title = stringResource(R.string.wx_inject_member_window),
                        desc = memberTimeSummary,
                        onClick = { showMemberWheel = true },
                        showDivider = false,
                    )
                }
                Text(
                    stringResource(R.string.wx_inject_member_window_hint), fontSize = 14.sp, lineHeight = 20.sp,
                    color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Spacer(Modifier.height(12.dp))
                WxSectionTitle(stringResource(R.string.wx_inject_member_limit))
                WxTextField(
                    memberLimit, { memberLimit = it.filter(Char::isDigit).take(4) },
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    singleLine = true,
                )
                Text(
                    stringResource(R.string.wx_inject_member_limit_hint), fontSize = 14.sp, lineHeight = 20.sp,
                    color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(4.dp))
            WxSectionDivider()

            WxSectionTitle(stringResource(R.string.wx_inject_moments_section))
            WxCellsGroup {
                WxCell(
                    title = stringResource(R.string.wx_inject_moments_window),
                    desc = timeSummary,
                    onClick = { showWheel = true },
                    showDivider = false,
                )
            }
            Text(
                stringResource(R.string.wx_inject_moments_window_hint), fontSize = 14.sp, lineHeight = 20.sp,
                color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            WxSectionTitle(stringResource(R.string.wx_inject_moments_limit))
            WxTextField(
                momentsLimit, { momentsLimit = it.filter(Char::isDigit).take(4) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Text(
                stringResource(R.string.wx_inject_moments_limit_hint), fontSize = 14.sp, lineHeight = 20.sp,
                color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            WxSectionDivider()

            WxSectionTitle(stringResource(R.string.wx_inject_story_section))
            // 微信 → 正文 的时间窗口：私聊、群聊、朋友圈共用，先按时间过滤再按条数截断。
            WxCellsGroup {
                WxCell(
                    title = stringResource(R.string.wx_inject_story_window),
                    desc = storyTimeSummary,
                    onClick = { showStoryWheel = true },
                    showDivider = false,
                )
            }
            Text(
                stringResource(R.string.wx_inject_story_window_hint), fontSize = 14.sp, lineHeight = 20.sp,
                color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            WxSectionTitle(stringResource(R.string.wx_prompt_inject_max))
            WxTextField(
                injectMax, { injectMax = it.filter(Char::isDigit).take(4) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Text(
                stringResource(R.string.wx_prompt_inject_hint), fontSize = 14.sp, lineHeight = 20.sp,
                color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            WxSectionTitle(stringResource(R.string.wx_prompt_inject_max_group))
            WxTextField(
                injectMaxGroup, { injectMaxGroup = it.filter(Char::isDigit).take(4) },
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true,
            )
            Text(
                stringResource(R.string.wx_prompt_inject_hint), fontSize = 14.sp, lineHeight = 20.sp,
                color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            // What the story is given for the phone, in tokens, against the world-book budget it is
            // counted in. Red once it outgrows the budget: it goes in regardless, and being first
            // in the budget's order it leaves none of it to the other entries.
            val phone by viewModel.data.collectAsState()
            val maxNow = injectMax.toIntOrNull()?.coerceIn(1, 5000) ?: settings.storyInjectMaxMessages
            val maxGroupNow = injectMaxGroup.toIntOrNull()?.coerceIn(1, 5000) ?: settings.storyInjectMaxGroupMessages
            val injectTokens = remember(phone, settings, maxNow, maxGroupNow) {
                WechatPromptKit.storyEntryContent(
                    settings.promptText(WechatPromptSlot.STORY), phone, maxNow,
                    injectMaxMoments.toIntOrNull()?.coerceIn(1, 200) ?: settings.storyInjectMaxMoments,
                    maxGroupMessages = maxGroupNow,
                    mediaFullCount = settings.effectiveMediaPromptFullCount,
                    days = settings.storyInjectDays,
                    hours = settings.storyInjectHours,
                )?.let { TokenBudget.estimateTokens(it) } ?: 0
            }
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
                stringResource(R.string.wx_prompt_inject_moments_hint), fontSize = 14.sp, lineHeight = 20.sp,
                color = Wx.fg1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            WxSectionDivider()

            // 图片 / 视频提示词：开关打开 = 每个聊天窗口只保留最近 N 条完整提示词、更早的
            // 只留开头一小段（省 token）；关闭 = 不限制、全部全文。条数只在打开时显示。
            WxSectionTitle(stringResource(R.string.wx_inject_media_section))
            WxCellsGroup {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.wx_inject_media_switch), fontSize = 17.sp, color = Wx.fg0)
                        Text(
                            stringResource(R.string.wx_inject_media_switch_hint),
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = Wx.fg1,
                        )
                    }
                    Switch(checked = mediaEnabled, onCheckedChange = { mediaEnabled = it })
                }
            }
            if (mediaEnabled) {
                WxSectionTitle(stringResource(R.string.wx_inject_media_count))
                WxTextField(
                    mediaFull, { mediaFull = it.filter(Char::isDigit).take(2) },
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    singleLine = true,
                )
                Text(
                    stringResource(R.string.wx_inject_media_count_hint),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = Wx.fg1,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }
    }
    if (showWheel) {
        WxTimeWheelDialog(
            title = stringResource(R.string.wx_inject_moments_window),
            days = settings.momentsHistoryDays,
            hours = settings.momentsHistoryHours,
            unlimited = stringResource(R.string.wx_inject_time_unlimited),
            dayLabel = { ctx -> context.getString(R.string.wx_inject_time_days, ctx) },
            hourLabel = { ctx -> context.getString(R.string.wx_inject_time_hours, ctx) },
            done = stringResource(R.string.wx_inject_done),
            onConfirm = { days, hours ->
                viewModel.saveSettings(settings.copy(momentsHistoryDays = days, momentsHistoryHours = hours))
                showWheel = false
            },
            onDismiss = { showWheel = false },
        )
    }
    if (showPeerWheel) {
        WxTimeWheelDialog(
            title = stringResource(R.string.wx_inject_peer_window),
            days = settings.peerGroupHistoryDays,
            hours = settings.peerGroupHistoryHours,
            unlimited = stringResource(R.string.wx_inject_time_unlimited),
            dayLabel = { ctx -> context.getString(R.string.wx_inject_time_days, ctx) },
            hourLabel = { ctx -> context.getString(R.string.wx_inject_time_hours, ctx) },
            done = stringResource(R.string.wx_inject_done),
            onConfirm = { days, hours ->
                viewModel.saveSettings(settings.copy(peerGroupHistoryDays = days, peerGroupHistoryHours = hours))
                showPeerWheel = false
            },
            onDismiss = { showPeerWheel = false },
        )
    }
    if (showMemberWheel) {
        WxTimeWheelDialog(
            title = stringResource(R.string.wx_inject_member_window),
            days = settings.groupMemberPrivateDays,
            hours = settings.groupMemberPrivateHours,
            unlimited = stringResource(R.string.wx_inject_time_unlimited),
            dayLabel = { ctx -> context.getString(R.string.wx_inject_time_days, ctx) },
            hourLabel = { ctx -> context.getString(R.string.wx_inject_time_hours, ctx) },
            done = stringResource(R.string.wx_inject_done),
            onConfirm = { days, hours ->
                viewModel.saveSettings(settings.copy(groupMemberPrivateDays = days, groupMemberPrivateHours = hours))
                showMemberWheel = false
            },
            onDismiss = { showMemberWheel = false },
        )
    }
    if (showStoryWheel) {
        WxTimeWheelDialog(
            title = stringResource(R.string.wx_inject_story_window),
            days = settings.storyInjectDays,
            hours = settings.storyInjectHours,
            unlimited = stringResource(R.string.wx_inject_time_unlimited),
            dayLabel = { ctx -> context.getString(R.string.wx_inject_time_days, ctx) },
            hourLabel = { ctx -> context.getString(R.string.wx_inject_time_hours, ctx) },
            done = stringResource(R.string.wx_inject_done),
            onConfirm = { days, hours ->
                viewModel.saveSettings(settings.copy(storyInjectDays = days, storyInjectHours = hours))
                showStoryWheel = false
            },
            onDismiss = { showStoryWheel = false },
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
                    slot.tierChoices.forEach { tier ->
                        add(
                            Choice(
                                WxActionSheetItem(
                                    label = tierLabel(tier),
                                    note = if (slot == WechatPromptSlot.CALL) callTierNote(tier) else tierNote(tier),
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

/** 「视频通话提示词」格的版本说明：文字版无画面通话，生图版画面由生图生成。 */
@Composable
private fun callTierNote(tier: String): String = when (normalizeTier(tier)) {
    WX_TIER_IMAGE -> stringResource(R.string.wx_call_tier_image_note)
    else -> stringResource(R.string.wx_call_tier_text_note)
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
    // 关键词模式算「已生效」要扫正文楼层；没有正文会话时楼层为空，关键词条目按不命中算（与请求一致）。
    var scan by remember { mutableStateOf<WechatViewModel.StoryScan?>(null) }
    LaunchedEffectCompat { viewModel.listStoryScan { scan = it } }
    val toast = rememberSavedToast()
    // Books and entry picks belong to this conversation; the character budget is phone-wide.
    val own = data.sessionSettings ?: WechatSessionSettings()
    val selected = own.worldBookIds.toSet()
    val keyedMode = !own.worldBookAlwaysInject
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

    // Characters a book contributes. 全部注入模式 = 勾选的条目全算；关键词模式 = 常驻 + 扫描
    // 正文楼层命中的（[WechatPromptKit.keyedWorldEntries]，深度跟请求侧一致）。
    fun effectiveEntries(book: WechatViewModel.WorldBookOption): List<WorldBookEntry> {
        val excluded = own.worldBookExcludedEntries[book.id].orEmpty().toSet()
        val extra = own.worldBookExtraEntries[book.id].orEmpty().toSet()
        val material = scan
        if (!keyedMode || material == null) {
            return WechatPromptKit.activeWorldEntries(book.entries, excluded, extra)
        }
        return WechatPromptKit.keyedWorldEntries(
            book.entries, excluded, extra,
            entrySearchText = WechatPromptKit.depthScanText(material.messages, material.scanDepth),
        )
    }
    fun picked(book: WechatViewModel.WorldBookOption): Int = effectiveEntries(book).sumOf { it.content.length }
    val charsByBook = remember(options, scan, own, keyedMode) {
        options.associate { it.id to picked(it) }
    }

    // 勾选合计超过上限：弹一次窗说明后果，确认后不再重复弹，直到回到限内再次超限。
    val total = options.filter { it.id in selected }.sumOf { charsByBook.getValue(it.id) }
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
            Spacer(Modifier.height(4.dp))
            WxCellsGroup {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.wx_worlds_inject_all), fontSize = 17.sp, color = Wx.fg0)
                        Text(stringResource(R.string.wx_worlds_inject_all_hint), fontSize = 12.sp, color = Wx.fg1)
                    }
                    Switch(
                        checked = own.worldBookAlwaysInject,
                        onCheckedChange = {
                            viewModel.updateSessionSettings { s -> s.copy(worldBookAlwaysInject = it) }
                            toast()
                        },
                    )
                }
            }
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
                            // 名字独占一行自由换行；标记挪到小字行行首，长书名不再把它挤成竖排。
                            Column(Modifier.weight(1f)) {
                                Text(option.name, fontSize = 17.sp, color = Wx.fg0)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (option.id == linkedId) {
                                        Text(
                                            stringResource(R.string.wx_worlds_linked_badge),
                                            fontSize = 11.sp,
                                            color = Wx.orange,
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(
                                        stringResource(R.string.wx_worlds_picked_chars, charsByBook[option.id] ?: 0),
                                        fontSize = 11.sp,
                                        color = Wx.fg1,
                                    )
                                }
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
                    stringResource(R.string.wx_worlds_picked_total, total),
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
            WechatWorldEntriesPage(
                viewModel = viewModel, own = own, book = book,
                keyedMode = keyedMode, scan = scan,
                onBack = { pickingBookId = "" },
            )
        }
    }
}

@Composable
private fun WechatWorldEntriesPage(
    viewModel: WechatViewModel,
    own: WechatSessionSettings,
    book: WechatViewModel.WorldBookOption,
    keyedMode: Boolean,
    scan: WechatViewModel.StoryScan?,
    onBack: () -> Unit,
) {
    val excluded = own.worldBookExcludedEntries[book.id].orEmpty().toSet()
    val extra = own.worldBookExtraEntries[book.id].orEmpty().toSet()
    // 微信的勾选是唯一开关：启用的默认勾、书里停用的默认不勾，勾了就每次进上下文。
    fun checked(entry: WorldBookEntry) = if (entry.enabled) entry.id !in excluded else entry.id in extra
    // 关键词模式下「微信里生效」按扫描正文命中的算（勾选只是资格），字数同理。
    val effectiveEntries = if (keyedMode && scan != null) {
        WechatPromptKit.keyedWorldEntries(
            book.entries, excluded, extra,
            entrySearchText = WechatPromptKit.depthScanText(scan.messages, scan.scanDepth),
        )
    } else {
        book.entries.filter { checked(it) && it.content.isNotBlank() }
    }
    val effective = effectiveEntries.size
    val untitled = stringResource(R.string.wx_world_entry_untitled)
    val constantLabel = stringResource(R.string.wx_world_entry_constant)
    val keyedLabel = stringResource(R.string.wx_world_entry_keyed)
    val disabledLabel = stringResource(R.string.wx_world_entry_disabled)
    val viewContentCd = stringResource(R.string.wx_world_entry_view_cd)
    val closeLabel = stringResource(R.string.wx_close)
    var preview by remember { mutableStateOf<WorldBookEntry?>(null) }
    fun kindOf(entry: WorldBookEntry) = when {
        !entry.enabled -> disabledLabel
        entry.constant -> constantLabel
        else -> keyedLabel
    }
    fun titleOf(entry: WorldBookEntry) = entry.comment.ifBlank { entry.content.lineSequence().firstOrNull().orEmpty() }
        .trim().take(40).ifBlank { untitled }

    WechatSubPage(book.name, onBack) {
        Column(Modifier.padding(16.dp)) {
            Text(
                stringResource(
                    R.string.wx_worlds_entries_summary,
                    effective,
                    book.entries.size,
                    effectiveEntries.sumOf { it.content.length },
                ),
                fontSize = 14.sp,
                color = Wx.fg1,
            )
            Spacer(Modifier.height(4.dp))
            WxCellsGroup {
                book.entries.forEachIndexed { index, entry ->
                    val inBook = entry.enabled
                    val isChecked = checked(entry)
                    val title = titleOf(entry)
                    val kind = kindOf(entry)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.setWorldEntryChecked(book.id, entry, !isChecked) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Checkbox(checked = isChecked, onCheckedChange = null)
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
                        IconButton(onClick = { preview = entry }) {
                            Icon(
                                Icons.Filled.Visibility,
                                contentDescription = viewContentCd,
                                tint = Wx.fg1,
                            )
                        }
                    }
                    if (index != book.entries.lastIndex) {
                        Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(1.dp).background(Wx.line))
                    }
                }
            }
        }
    }
    preview?.let { entry ->
        WxDialog(
            onDismiss = { preview = null },
            title = titleOf(entry),
            content = {
                Column {
                    Text(kindOf(entry), fontSize = 12.sp, color = Wx.fg1)
                    if (entry.keys.isNotEmpty()) {
                        Text(
                            entry.keys.joinToString("、"),
                            fontSize = 12.sp,
                            color = Wx.fg1,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Text(
                        entry.content,
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = Wx.fg0,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmText = closeLabel,
            onConfirm = { preview = null },
        )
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
